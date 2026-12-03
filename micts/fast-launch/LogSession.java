package dev.padhelper.fastcts;

import android.content.Context;
import android.content.pm.PackageManager;
import android.net.LocalSocket;
import android.net.LocalSocketAddress;
import android.os.Handler;
import android.util.Log;
import java.io.InputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * Exactly one app-UID SOCK_SEQPACKET connection to logd, owned by the accessibility service.
 * No logcat child, shell agent, polling or heartbeat: a blocking read, and health is proven only by
 * entries whose logd-recorded writer is the system UID (own-UID entries never count).
 * Callbacks run on the service's main handler; raw log data never leaves the reader thread.
 */
final class LogSession {
    static final int OFF = 0, CONNECTING = 1, ACTIVE = 2;
    private static final String TAG = "PadLog";
    /** Structural candidate diagnostics per session; bounded so a noisy writer cannot flood the log. */
    private static final int MAX_DIAGNOSTICS = 64;
    interface Listener {
        void stateChanged(boolean declined);
        void trigger(int kind);
        /** 일부 앱에서 하단 영역 인식 강제 사용: an app switch, selected = the resumed app is one of touchApps. */
        void foreground(boolean selected);
        /** 화면 회전 강제 적용 per app: an app switch, mode = the value set for the resumed app (0 = none). */
        default void rotation(int mode) { }
        /** 화면 회전 강제 적용: the app that went full screen showed the status bar again itself (a real exit). */
        default void fullScreenExit() { }
    }

    /** Any forced rotation is set: app switches are followed and status bar lines are read (fullScreenExit). */
    private volatile boolean rotationWatch;
    /** The app in front when full screen began (BarService.markFullScreen), null when not in full screen. */
    private volatile String fullScreenApp;

    /** Main thread. */
    void rotationWatch(boolean on) {
        rotationWatch = on;
        if (!on && rotationApps == null) lastApp = null;
    }

    /** Main thread: full screen began (status bar hidden) in the app now in front, or ended (false). */
    void markFullScreen(boolean on) { fullScreenApp = on ? lastApp : null; }

    /** Packages for 일부 앱에서 하단 영역 인식 강제 사용; null while that option is off (no app switch is parsed). */
    private volatile java.util.Set<String> touchApps;
    void touchApps(java.util.Set<String> apps) { touchApps = apps == null || apps.isEmpty() ? null : apps; }
    /** Per-app rotation modes (package → mode); null while none is set (no app switch is parsed for it). */
    private volatile java.util.Map<String, Integer> rotationApps;
    /** The app in front as of the last resumed entry, kept only while per-app rotation is set. */
    private volatile String lastApp;

    /** Main thread. A changed setting applies to the app already in front at once, not only at the next app switch. */
    void rotationApps(java.util.Map<String, Integer> modes) {
        rotationApps = modes == null || modes.isEmpty() ? null : modes;
        if (rotationApps == null) { if (!rotationWatch) lastApp = null; return; }
        String app = lastApp;
        if (app != null && state() == ACTIVE) listener.rotation(LogTrigger.mode(rotationApps, app));
    }

    private final Handler handler;
    private final Listener listener;
    private final int systemUiUid, launcherUid, user;
    private LocalSocket socket;
    private int state = OFF;
    private long generation;

    LogSession(Handler handler, Listener listener, int systemUiUid, int launcherUid, int user) {
        this.handler = handler; this.listener = listener;
        this.systemUiUid = systemUiUid; this.launcherUid = launcherUid; this.user = user;
    }

    synchronized int state() { return state; }

    /** The ColorOS bar event is the failed start of a disabled (or absent) Breeno service. */
    static boolean breenoDisabled(Context context) {
        try {
            int state = context.getPackageManager().getApplicationEnabledSetting("com.heytap.speechassist");
            return state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED || state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
        } catch (IllegalArgumentException missing) { return true; }
    }

    /** Opens the single connection. Call only while this app UID is TOP (focused bridge activity). */
    synchronized boolean open() {
        if (socket != null) return true;
        LocalSocket created = new LocalSocket(LocalSocket.SOCKET_SEQPACKET);
        socket = created; state = CONNECTING;
        long session = ++generation;
        Thread reader = new Thread(() -> read(created, session), "PadLogSession");
        reader.setDaemon(true);
        reader.start();
        handler.postDelayed(() -> activationTimeout(session), LogTrigger.ACTIVATION_TIMEOUT);
        Log.i(TAG, "state CONNECTING session=" + session);
        return true;
    }

    synchronized void close() { if (drop(generation)) Log.i(TAG, "state OFF reason=closed"); }

    private synchronized boolean current(long session) { return session == generation && socket != null; }

    private void read(LocalSocket created, long session) {
        byte[] packet = new byte[LogTrigger.MAX_PACKET];
        LogTrigger.Gate gate = new LogTrigger.Gate(System.currentTimeMillis());
        boolean trusted = false, coalesced = false;
        int diagnostics = 0;
        long googleKill = -1;
        try {
            created.connect(new LocalSocketAddress("logdr", LocalSocketAddress.Namespace.RESERVED));
            created.getOutputStream().write(LogTrigger.COMMAND.getBytes(StandardCharsets.US_ASCII));
            InputStream input = created.getInputStream();
            // SEQPACKET: one entry per read; 0 (EOF/EPIPE) or -1 ends the session instead of spinning.
            for (int count; (count = input.read(packet, 0, packet.length)) > 0;) {
                if (!current(session)) return;
                if (!trusted && LogTrigger.systemEntry(packet, count)) {
                    trusted = true;
                    handler.post(() -> activated(session));
                }
                if (!coalesced && LogTrigger.trailing(packet, count) > 0) {
                    coalesced = true;
                    Log.w(TAG, "coalesced read session=" + session + " bytes=" + count + " extra=" + LogTrigger.trailing(packet, count));
                }
                java.util.Set<String> apps = touchApps;
                int app = trusted && apps != null ? LogTrigger.foreground(packet, count, user, apps) : -1;
                if (app != -1) handler.post(() -> { if (current(session)) listener.foreground(app == LogTrigger.SELECTED_APP); });
                java.util.Map<String, Integer> modes = rotationApps;
                boolean watching = modes != null || rotationWatch;
                String resumed = trusted && watching ? LogTrigger.resumedApp(packet, count, user) : null;
                if (resumed != null) {
                    lastApp = resumed;
                    if (modes != null) {
                        int rotation = LogTrigger.mode(modes, resumed);
                        handler.post(() -> { if (current(session)) listener.rotation(rotation); });
                    }
                }
                String full = fullScreenApp;
                String shown = trusted && full != null ? LogTrigger.statusBarShownFor(packet, count, user) : null;
                if (shown != null && shown.equals(full)) { // its own exit; the home screen (taskbar swipe) or a popup is not
                    fullScreenApp = null;
                    handler.post(() -> { if (current(session)) listener.fullScreenExit(); });
                }
                int candidate = LogTrigger.candidate(packet, count);
                int kind = trusted ? LogTrigger.classify(packet, count, systemUiUid, launcherUid, user) : LogTrigger.NONE;
                long now = System.currentTimeMillis();
                int outcome = kind == LogTrigger.NONE ? LogTrigger.NOT_TRIGGER : gate.check(kind, LogTrigger.millis(packet), now);
                if (outcome == LogTrigger.ACCEPT && kind == LogTrigger.GOOGLE_DIED) googleKill = LogTrigger.millis(packet);
                // A kill outside a warm-up window changes nothing on the main thread: do not wake it.
                if (outcome == LogTrigger.ACCEPT && kind == LogTrigger.ANY_KILL && !LogTrigger.killUseful(LogTrigger.millis(packet), googleKill))
                    outcome = LogTrigger.NOT_TRIGGER;
                // Routine process kills never spend the diagnostics budget; a kill line that names Google's :interactor
                // but did not classify as GOOGLE_DIED (candidate GOOGLE_DIED) is still logged, so a format change shows up.
                boolean routineKill = kind == LogTrigger.ANY_KILL && candidate == LogTrigger.NONE;
                if (!routineKill && (candidate != LogTrigger.NONE || kind != LogTrigger.NONE) && diagnostics < MAX_DIAGNOSTICS) {
                    diagnostics++;
                    Log.i(TAG, LogTrigger.describe(packet, count, candidate, kind, outcome, now) + " trusted=" + trusted);
                }
                if (outcome == LogTrigger.ACCEPT) {
                    long entry = LogTrigger.millis(packet);
                    handler.post(() -> {
                        if (!current(session)) return;
                        long delivered = System.currentTimeMillis();
                        if (LogTrigger.deliverable(entry, delivered)) listener.trigger(kind);
                        else Log.w(TAG, "trigger dropped kind=" + kind + " queued age=" + (delivered - entry) + "ms");
                    });
                }
            }
        } catch (IOException ended) {
            if (current(session)) Log.w(TAG, "Log session ended: " + ended.getClass().getSimpleName());
        }
        handler.post(() -> { if (drop(session)) { Log.i(TAG, "state OFF reason=reader-ended session=" + session); listener.stateChanged(false); } });
    }

    private void activated(long session) {
        synchronized (this) { if (!current(session) || state != CONNECTING) return; state = ACTIVE; }
        Log.i(TAG, "state ACTIVE reason=system-entry session=" + session);
        listener.stateChanged(false);
    }

    /**
     * The session whose confirmation is on screen and not yet answered. Device: answered after the 35 s timeout (common
     * after a reboot, when the user looks at the tablet later), "일회성 액세스 허용" approved a connection this app had
     * already closed, so nothing worked until a new approval from the settings screen. While the confirmation is open
     * the timeout waits for the answer, up to DIALOG_WAIT.
     */
    private long shownSession = -1, shownAt;
    static final long DIALOG_WAIT = 10 * 60_000, DIALOG_RECHECK = 5_000;

    /** The bridge was stopped: the wait for an answer ends, the normal activation timeout applies again. */
    synchronized void dialogGone() { shownSession = -1; }

    /** The bridge lost focus right after asking: Android's confirmation is on screen. */
    synchronized void dialogShown() {
        if (state != CONNECTING) return;
        shownSession = generation;
        shownAt = android.os.SystemClock.elapsedRealtime();
    }

    private void activationTimeout(long session) {
        synchronized (this) {
            if (session == shownSession && android.os.SystemClock.elapsedRealtime() - shownAt < DIALOG_WAIT) {
                handler.postDelayed(() -> activationTimeout(session), DIALOG_RECHECK);
                return;
            }
        }
        decline(session, "activation-timeout");
    }

    /** After the confirmation closed, an approval shows within this (device: the first system entry ~5 ms after Allow). */
    static final long ANSWER_GRACE = 1500;

    /**
     * The bridge regained focus: Android's confirmation was answered or dismissed. Android does not report a refusal, so a
     * session still CONNECTING ANSWER_GRACE later was refused; it ends then instead of at the 35 s timeout.
     */
    synchronized void answered() {
        long session = generation;
        shownSession = -1;
        if (state == CONNECTING) handler.postDelayed(() -> decline(session, "not-approved"), ANSWER_GRACE);
    }

    private void decline(long session, String reason) {
        synchronized (this) { if (!current(session) || state != CONNECTING) return; }
        // No system-UID entry: Android's confirmation was declined, dismissed or never shown.
        if (drop(session)) { Log.i(TAG, "state OFF reason=" + reason + " session=" + session); listener.stateChanged(true); }
    }

    private synchronized boolean drop(long session) {
        if (session != generation || socket == null) return false;
        LocalSocket old = socket;
        socket = null; state = OFF; ++generation;
        lastApp = null; // unknown until the next session sees an app switch
        fullScreenApp = null;
        try { old.shutdownInput(); } catch (IOException | RuntimeException ignored) { }
        try { old.close(); } catch (IOException ignored) { }
        return true;
    }
}
