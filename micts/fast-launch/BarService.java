package dev.padhelper.fastcts;

import android.Manifest;
import android.app.*;
import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.AccessibilityServiceInfo;
import android.accessibilityservice.GestureDescription;
import android.content.*;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.drawable.GradientDrawable;
import android.os.*;
import android.provider.Settings;
import android.util.Log;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;

/** Event-driven touch target and owner of the single device-log session. No polling, network, wake lock, or screen capture. */
public final class BarService extends AccessibilityService {
    static final String MODE = "trigger_mode", TOUCH = "touch", NATIVE = "coloros_log", POWER = "power_gemini";
    static final String STATE_CHANGED = "dev.padhelper.fastcts.STATE_CHANGED";
    private static final String LOG_BOOT = "log_boot", LOG_DECLINED = "log_declined";
    /** Automatic prompts used this boot (at most LogTrigger.AUTO_PROMPTS); read by the settings status. */
    static final String LOG_AUTO = "log_auto";
    private static final long BRIDGE_LIFETIME = 13000;
    private static BarService instance;
    static volatile boolean running;
    private static volatile long bridgeSince;
    private static boolean preview;
    private final Handler handler = Handler.createAsync(Looper.getMainLooper());
    /** Taskbar or navigation mode switched: the default touch-area width may change. Fires only on a change. */
    private final android.database.ContentObserver barLayout = new android.database.ContentObserver(handler) {
        @Override public void onChange(boolean selfChange) { refreshArea(); }
    };
    private final android.database.ContentObserver rot180Watch = new android.database.ContentObserver(handler) {
        @Override public void onChange(boolean selfChange) { onAccelRotationChanged(); }
    };
    private Rot180Suggestion rot180Suggestion;
    private WindowManager windows;
    private View target;
    private float downX, downY;
    private boolean moved, holdFired;
    private boolean pressActive, replayingTap;
    private SwipeTrace touchTrace;
    /** A replay the service cannot dispatch is shown as unavailable until retry or reconnection. */
    private String tapReplayFailure;
    private long tapReplayId;
    private Runnable replayDispatch;
    private ViewTreeObserver replayLayout;
    private ViewTreeObserver.OnPreDrawListener replayPreDraw;
    private boolean replaySent;
    /** Hold time of the current press: read once at ACTION_DOWN, so the timer and the release check agree. */
    private long pressHold = TouchArea.HOLD;
    private int attachAttempts;
    private LogSession logs;
    /** Main thread only. One power rebind in flight; bumping powerRequest cancels it (screen off, power off, session change, destroy). */
    private boolean powerPending;
    private long powerRequest, powerAttempt;
    /**
     * Main thread only. After a kill, the next Gemini request reaches a cold :interactor and no window appears (device:
     * 11/11 after clear all); a rebind ahead of time restarts it (3/3). Timing: LogTrigger.Warm. warmOnScreen: a kill
     * seen while the screen was off, warmed at screen on.
     */
    private final LogTrigger.Warm warmTiming = new LogTrigger.Warm();
    private boolean warmOnScreen;
    /**
     * Circle to Search around a Google kill. Device (OPD2515, 2026-11-28, recents "모두 닫기" with Google in recents):
     * ColorOS kills Google's :interactor, the system restarts the voice service by itself ~0.1 s later, and the warm-up
     * rebind follows ~0.23 s after the kill. A request sent just before the kill, or between the kill and the warm-up,
     * opened nothing (3/3); without the rebind, 0.3 s or more after the kill it opened normally (3/3), and 0.09 s after it
     * captured the half-closed recents screen. So: a request within KILL_SETTLE of a kill (or during a rebind) waits; a
     * request that a kill follows within CTS_KILL_WINDOW is sent once more after KILL_SETTLE; and the warm-up rebind
     * waits until CTS_GUARD after a request instead of cutting the session that just opened (main thread only).
     */
    private static final long KILL_SETTLE = 400, CTS_KILL_WINDOW = 1000, CTS_GUARD = 1500;
    private long googleKilledAt = Long.MIN_VALUE / 2, ctsAt = Long.MIN_VALUE / 2;
    private boolean ctsRetryArmed;
    /** The target preference of the Circle to Search request that may be retried after a Google kill. */
    private String ctsPref = MainActivity.TARGET_COMPONENT;
    private String ctsTarget;
    private String ctsRecord;
    private long ctsAttempt;
    /** Newest attempt per pathway only (StatusPolicy records); main thread only. */
    static final String LAST_BAR = "last_bar", LAST_POWER = "last_power", LAST_DOUBLE = "last_double";
    private static final String POWER_INPUT = "전원 버튼 길게 누르기 (기기 로그)";

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences("bar", MODE_PRIVATE); }

    static long attemptBegin(Context context, String key, int outcome, String source, String detail) {
        SharedPreferences bar = prefs(context);
        String next = StatusPolicy.begin(bar.getString(key, null), System.currentTimeMillis(), outcome, source, detail);
        bar.edit().putString(key, next).apply();
        return StatusPolicy.id(next);
    }

    /** Ignored when stale: a newer attempt started or this one already has its result. */
    static void attemptUpdate(Context context, String key, long id, int outcome, String detail) {
        SharedPreferences bar = prefs(context);
        String next = StatusPolicy.update(bar.getString(key, null), id, System.currentTimeMillis(), outcome, detail);
        if (next != null) bar.edit().putString(key, next).apply();
    }

    /**
     * StatusPolicy.GOOGLE_*: selection plus whether that Google service component is installed and enabled (the Google
     * package is already in the manifest's queries). The live system binding is not observable here.
     */
    static int googleVoice(Context context) {
        try {
            VoiceRepair.resync(context); // Settings showing Google while the service setting drifted: repair first
            String selected = Settings.Secure.getString(context.getContentResolver(), VoiceRepair.KEY);
            if (!VoiceRepair.googleSelected(selected)) return StatusPolicy.GOOGLE_NONE;
            ComponentName component = ComponentName.unflattenFromString(selected);
            // Flags 0: a disabled component or package is reported as not found.
            return component != null && context.getPackageManager().getServiceInfo(component, 0).isEnabled()
                ? StatusPolicy.GOOGLE_READY : StatusPolicy.GOOGLE_UNAVAILABLE;
        } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { return StatusPolicy.GOOGLE_UNAVAILABLE; }
    }

    static boolean ready(Context context) {
        if (nativeMode(context)) return instance != null && enabled(context) && logState() == LogSession.ACTIVE
            && BootRecovery.permitted(context) && Settings.Secure.getInt(context.getContentResolver(),
                BarGesture.threeButton(context) ? BarGesture.HOME_KEY : BarGesture.GESTURE_KEY, -1) == 1;
        return instance != null && enabled(context)
            && instance.target != null && instance.target.isAttachedToWindow();
    }

    static boolean nativeMode(Context context) { return NATIVE.equals(prefs(context).getString(MODE, TOUCH)); }

    /**
     * Experimental (도구 → 실험적 기능), off by default: this service runs as a plain started service with the
     * "다른 앱 위에 표시" permission instead of being bound by accessibility. Device-tested trade-offs: nothing restarts it
     * after a kill, an app overlay cannot cover the 3-button bar, and the power double press (screen off) is unavailable.
     */
    static final String OVERLAY_MODE = "overlay_mode";
    static boolean overlayMode(Context context) { return prefs(context).getBoolean(OVERLAY_MODE, false); }
    static void setOverlayMode(Context context, boolean on) {
        prefs(context).edit().putBoolean(OVERLAY_MODE, on).apply();
        if (on) BootRecovery.stop(context);
    }
    /** Main thread: true while accessibility holds this service, false while it runs as a started service (overlay mode). */
    private boolean bound;
    /** Overlay mode: windows added without the accessibility window token. */
    private WindowManager appWindows;
    /**
     * 도구 → 호환성 개선 (moved out of 실험적 기능), off by default.
     * TOUCH_APPS_ON: in the ColorOS-bar mode, the touch area replaces the bar while one of TOUCH_APPS is in front (device:
     * game mode freezes this app, so the log trigger stops in games). The app switch comes from the same system log
     * session (LogTrigger.foreground), never from accessibility events; without an active session the bar mode stays.
     * (빠른 복구, the prompt right after a lost session, was removed at the user's request: on device the session was only
     * ever lost with the process itself, where the notice and the unlock prompt already cover it.)
     */
    static final String TOUCH_APPS_ON = "touch_apps_on", TOUCH_APPS = "touch_apps";
    static boolean touchAppsOn(Context context) { return prefs(context).getBoolean(TOUCH_APPS_ON, false); }
    static java.util.Set<String> touchApps(Context context) {
        return new java.util.HashSet<>(prefs(context).getStringSet(TOUCH_APPS, java.util.Collections.emptySet()));
    }
    /** 도구 → 호환성 개선: 하단 영역 인식 also acts on the system's bar long press seen in the device log (barGesture). */
    static final String TOUCH_BAR_LOG = "touch_bar_log";
    static boolean touchBarLog(Context context) { return prefs(context).getBoolean(TOUCH_BAR_LOG, false); }
    /** Single-finger taps/swipes replay after release; disabled in the app-overlay mode. */
    static final String TOUCH_TAP_REPLAY = "touch_tap_replay";
    static boolean tapReplay(Context context) { return prefs(context).getBoolean(TOUCH_TAP_REPLAY, true); }
    static void setTapReplay(Context context, boolean wanted) {
        prefs(context).edit().putBoolean(TOUCH_TAP_REPLAY, wanted).apply();
        if (instance != null) instance.tapReplayFailure = null;
        refreshConfiguration();
    }
    /** One readiness check for both the switch and injection; a saved preference alone never means it is running. */
    static String tapReplayProblem(Context context) {
        if (overlayMode(context)) return "'접근성 없이 실행'을 끈 뒤 접근성을 켜주세요.";
        try {
            if (!accessibilityRegistered(context)) return "접근성 권한이 필요합니다.";
            BarService service = instance;
            if (service == null || !service.bound) return "접근성 연결을 기다리고 있습니다.";
            AccessibilityServiceInfo info = service.getServiceInfo();
            if (info == null || (info.getCapabilities() & AccessibilityServiceInfo.CAPABILITY_CAN_PERFORM_GESTURES) == 0)
                return "터치 전달 권한을 적용하려면 접근성을 껐다 다시 켜주세요.";
            if (!enabled(context)) return "하단 실행의 '길게 눌러 앱 열기'를 켜주세요.";
            if (service.nativeNow()) return "하단 영역 인식 방식에서 사용할 수 있습니다.";
            if (!service.unlockedScreen()) return "화면 잠금이 해제된 뒤 사용할 수 있습니다.";
            if (service.target == null || !service.target.isAttachedToWindow()) return "터치 영역을 준비하고 있습니다.";
            return service.tapReplayFailure;
        } catch (RuntimeException unavailable) { return "접근성 연결 상태를 확인하지 못했습니다. 다시 시도해주세요."; }
    }
    static boolean tapReplayActive(Context context) { return tapReplay(context) && tapReplayProblem(context) == null; }
    /** Main thread: a selected app is in front, so the touch area stands in for the ColorOS bar. */
    private boolean touchApp;
    /** The bar is read from the log right now (ColorOS-bar mode and no selected app in front). */
    private boolean nativeNow() { return nativeMode(this) && !touchApp; }

    static void setMode(Context context, String mode) {
        if (!TOUCH.equals(mode) && !NATIVE.equals(mode)) throw new IllegalArgumentException("Unknown trigger mode");
        prefs(context).edit().putString(MODE, mode).apply();
        refreshConfiguration();
    }

    /** Power long press -> small Gemini. Independent of the bottom trigger; on by default. */
    static boolean power(Context context) { return prefs(context).getBoolean(POWER, true); }
    static void setPower(Context context, boolean on) {
        prefs(context).edit().putBoolean(POWER, on).apply();
        refreshConfiguration();
    }

    /**
     * Sub-option of POWER, off by default: also request the assistant while the keyguard is locked (screen woken by the
     * power key itself). Never unlocks, dismisses or weakens the keyguard. Not before the first unlock after boot: this
     * service is not direct-boot aware and the log session needs the user's approval after unlock.
     */
    static final String POWER_LOCKED = "power_locked_assist";
    static boolean lockedAssist(Context context) { return prefs(context).getBoolean(POWER_LOCKED, false); }
    static boolean powerLockedAssist(Context context) { return GoogleAction.locked(target(context, POWER_TARGET)); }
    static void setLockedAssist(Context context, boolean on) {
        prefs(context).edit().putBoolean(POWER_LOCKED, on).apply();
        if (GoogleAction.gemini(target(context, POWER_TARGET))) {
            String selected = on ? GoogleAction.GEMINI_LOCKED : GoogleAction.GEMINI_UNLOCKED;
            prefs(context).edit().putString(POWER_TARGET, selected).putString(POWER_TARGET_LABEL, GoogleAction.label(selected)).apply();
        }
        BarService service = instance;
        if (service != null) service.powerRequest++; // Any change cancels a request made under the old policy.
        refreshConfiguration();
    }

    /** Retired experimental feature: keep its keys only to recover older installations. */
    static final String POWER_DOUBLE = "power_double", POWER_DOUBLE_TARGET = "power_double_target", POWER_DOUBLE_LABEL = "power_double_label";
    private static final String DOUBLE_INPUT = "전원 버튼 두 번 누르기 (기기 로그)";
    static boolean doublePress(Context context) { return false; }
    static boolean doubleTarget(Context context) { return prefs(context).contains(POWER_DOUBLE_TARGET); }
    static boolean doubleWanted(Context context) { return doublePress(context) && doubleTarget(context); }

    /** What the power long press opens (user request: 길게 눌러 앱 열기); absent = Gemini Assistant. */
    static final String POWER_TARGET = "power_target", POWER_TARGET_LABEL = "power_target_label";
    /**
     * 두 번 눌러 앱 열기 (user request): ColorOS's own double press, sent to the Power Bridge app and handed here by
     * PowerDoubleActivity, so no device log. BRIDGE_DOUBLE mirrors the bridge's quick-start flag (the real switch, re-read
     * whenever the settings screen opens); BRIDGE_TARGET absent = Google 검색.
     */
    static final String BRIDGE_DOUBLE = "bridge_double", BRIDGE_TARGET = "bridge_target", BRIDGE_TARGET_LABEL = "bridge_target_label";
    static boolean bridgeDouble(Context context) { return prefs(context).getBoolean(BRIDGE_DOUBLE, false); }

    /** The effective target in pref: "" = Circle to Search, a component, or a GoogleAction key (defaults per trigger). */
    static String target(Context context, String pref) {
        // Defaults (user request): long press Gemini Assistant, double press Google 검색, bottom area Circle to Search.
        String fallback = POWER_TARGET.equals(pref) ? GoogleAction.GEMINI : BRIDGE_TARGET.equals(pref) ? GoogleAction.SEARCH : "";
        String saved = prefs(context).getString(pref, fallback);
        // 지금 앱 초소형화: bottom, long press and bridge double press only, and only while its experimental switch is on.
        if (MiniWindow.KEY.equals(saved) && !(MiniWindow.on(context) && java.util.Arrays.asList(MiniWindow.PREFS).contains(pref))) saved = fallback;
        return GoogleAction.resolve(saved, lockedAssist(context));
    }
    static void setDoublePress(Context context, boolean on) {
        prefs(context).edit().putBoolean(POWER_DOUBLE, on).apply();
        refreshConfiguration();
    }

    /** Explicit recovery keeps PowerButton's journal until both system settings have been restored. */
    static boolean restoreLegacyDouble(Context context) {
        prefs(context).edit().remove(POWER_DOUBLE).remove(POWER_DOUBLE_TARGET).remove(POWER_DOUBLE_LABEL).apply();
        refreshConfiguration();
        return PowerButton.restore(context);
    }

    /**
     * Any of this app's own screens or its tile is running while the service is not: no reader, so the power key goes back
     * to the system. Device: a force stop marks the service crashed and ColorOS clears the enabled list, so the service
     * never comes back on its own and onDestroy never ran.
     */
    static void releaseOrphanedPowerKeys(Context context) { if (instance == null) PowerButton.restore(context); }

    static boolean logsPermitted(Context context) {
        return context.checkSelfPermission(Manifest.permission.READ_LOGS) == PackageManager.PERMISSION_GRANTED;
    }
    static boolean logsWanted(Context context) {
        return power(context) || doubleWanted(context) || (enabled(context) && (nativeMode(context) || touchBarLog(context)))
            || !prefs(context).getStringSet(ROTATION_APPS, java.util.Collections.emptySet()).isEmpty();
    }
    static int logState() { BarService service = instance; return service == null ? LogSession.OFF : service.logs.state(); }
    static boolean serviceRunning() { return instance != null; }

    static void bridgeShowing(boolean showing) { bridgeSince = showing ? SystemClock.elapsedRealtime() : 0; }
    /** The device-log approval bridge is up (SetupActivity holds its own first-run prompts meanwhile). */
    static boolean approvalShowing() { return bridgeShowing(); }
    private static boolean bridgeShowing() {
        long since = bridgeSince;
        return since != 0 && SystemClock.elapsedRealtime() - since < BRIDGE_LIFETIME;
    }

    /** Called only by the focused bridge activity, so the request is made while this UID is TOP. */
    static boolean openLogSession(Context context) {
        BarService service = instance;
        if (service == null || !logsPermitted(context) || !logsWanted(context)) return false;
        boolean opened = service.logs.open();
        service.notifyState();
        return opened;
    }

    /**
     * The bridge timed out without focus, so it asked nothing: the next automatic prompt follows shortly (still within the
     * per-boot AUTO_PROMPTS cap). No refusal happened, so Android's post-refusal wait does not apply.
     */
    static void logBridgeUnused() {
        BarService service = instance;
        if (service == null) return;
        // Nothing was asked, so this attempt does not count against AUTO_PROMPTS (device: ColorOS's post-boot accessibility
        // warning or "USB 사용" left unanswered for ~1.5 min used up all three, and no confirmation came that boot).
        // Bounded per boot; screen off or locked pauses the retries anyway (LogTrigger.autoPrompt).
        SharedPreferences bar = prefs(service);
        int unused = bar.getInt(LOG_UNUSED, 0), attempts = bar.getInt(LOG_AUTO, 0);
        if (unused < MAX_UNUSED_REFUNDS && attempts > 0)
            bar.edit().putInt(LOG_UNUSED, unused + 1).putInt(LOG_AUTO, attempts - 1).apply();
        service.handler.removeCallbacks(service.autoRetry);
        service.handler.postDelayed(service.autoRetry, UNUSED_BRIDGE_RETRY);
    }
    private static final long UNUSED_BRIDGE_RETRY = 2_000;
    private static final String LOG_UNUSED = "log_unused";
    private static final int MAX_UNUSED_REFUNDS = 20; // ~10 min of a covered screen (30 s focus wait + 2 s each)

    /** The bridge lost focus after its request: Android's confirmation is showing (see LogSession.dialogShown). */
    static void logDialogShown() {
        BarService service = instance;
        if (service != null) service.logs.dialogShown();
    }

    /** The bridge regained focus after its request: Android's confirmation closed (see LogSession.answered). */
    static void logAnswered() {
        BarService service = instance;
        if (service != null) service.logs.answered();
    }

    /**
     * Last refusal (wall clock, 0 = none) and refusals this boot, for the settings status. Device: after a refusal Android
     * silently refuses new requests for about a minute (DECLINE_COOLDOWN), so a retry before then shows nothing.
     */
    static final String LOG_DENIED_AT = "log_denied_at", LOG_DENIALS = "log_denials";
    /** Wall time of the last drop of a working device-log session (e.g. game mode froze this app), for diagnosis. */
    static final String LOG_LOST_AT = "log_lost_at";
    /** Device (0.4.1-patch2): requests at +64 s after a refusal were still refused silently, +73 s showed the dialog. */
    static final long DECLINE_COOLDOWN = 70_000;

    /** Time left before Android shows a confirmation again after the last refusal; 0 when a request can show now. */
    static long declineWait(Context context) {
        long at = prefs(context).getLong(LOG_DENIED_AT, 0), left = at + DECLINE_COOLDOWN - System.currentTimeMillis();
        return at > 0 && left > 0 && left <= DECLINE_COOLDOWN ? left : 0;
    }

    /**
     * A request made inside the refusal window would be refused silently (no dialog, then a timeout that looks broken).
     * The bridge defers it here instead: one request as soon as the window ends, if still needed and the screen is in use.
     */
    static void requestAfterDecline(long delay) {
        BarService service = instance;
        if (service == null) return;
        service.handler.removeCallbacks(service.declinedRetry);
        service.handler.postDelayed(service.declinedRetry, delay + 500);
    }
    private final Runnable declinedRetry = () -> {
        if (instance == this && logs.state() == LogSession.OFF && logsWanted(this) && logsPermitted(this) && unlockedScreen()
                && !bridgeShowing()) launchBridge(this);
    };

    /** Explicit user action from settings: one more standard confirmation, even after an earlier decline. */
    static void requestApproval(Context context) {
        prefs(context).edit().putBoolean(LOG_DECLINED, false).apply();
        // A connection still waiting for its answer is replaced: the user asked because no confirmation is visible, and
        // Android shows a confirmation only for a new connection (device: "확인 창에서 허용 대기 중" with no dialog).
        BarService service = instance;
        if (service != null && service.logs.state() == LogSession.CONNECTING) service.logs.close();
        launchBridge(context);
    }

    /** The bridge was stopped (Home, screen off) while waiting: no confirmation is on screen for it any more. */
    static void logDialogGone() {
        BarService service = instance;
        if (service != null) service.logs.dialogGone();
    }

    private static void launchBridge(Context context) {
        try {
            context.startActivity(new Intent(context, LogAccessActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException error) { Log.w("PadLog", "Approval bridge unavailable", error); }
    }

    static void refreshConfiguration() {
        if (instance != null) instance.configure();
    }

    static boolean enabled(Context context) {
        SharedPreferences preferences = prefs(context);
        if (preferences.contains("enabled")) return preferences.getBoolean("enabled", false);
        if (!preferences.contains("enabled_default")) {
            boolean fresh = false;
            try {
                PackageInfo install = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
                fresh = install.firstInstallTime == install.lastUpdateTime;
            } catch (PackageManager.NameNotFoundException | RuntimeException unavailable) { }
            // Remember the initial default across updates without marking Shizuku's first setup as completed.
            preferences.edit().putBoolean("enabled_default", fresh).apply();
        }
        return preferences.getBoolean("enabled", preferences.getBoolean("enabled_default", false));
    }

    static void start(Context context) {
        prefs(context).edit().putBoolean("enabled", true).remove("native_bar").apply();
        if (instance != null) { running = true; instance.configure(); }
    }

    static void stop(Context context) {
        prefs(context).edit().putBoolean("enabled", false).apply();
        BootRecovery.serviceChanged();
        running = false;
        if (instance != null) { instance.cancelPending(); instance.detach(); instance.configure(); }
        if (!BarGesture.restore(context)) android.widget.Toast.makeText(context,
            "기본 바 설정 복구를 완료하지 못했습니다.\n권한과 저장 공간을 확인한 뒤\n다시 끄기를 눌러주세요.",
            android.widget.Toast.LENGTH_LONG).show();
    }

    static int holdMs(Context context) { return TouchArea.hold(prefs(context).getInt(TouchArea.HOLD_KEY, TouchArea.HOLD)); }

    /** Touch area for the current orientation, clamped to the screen (dp). */
    static int[] area(Context context, boolean landscape, int screenWidth, int screenHeight) {
        SharedPreferences bar = prefs(context);
        String taskbar = null, nav = null; // unreadable: narrow default
        try { taskbar = Settings.System.getString(context.getContentResolver(), SetupActivity.TASKBAR); } catch (RuntimeException unreadable) { }
        try { nav = Settings.Secure.getString(context.getContentResolver(), BarGesture.NAV_KEY); } catch (RuntimeException unreadable) { }
        boolean wide = TouchArea.taskbar(taskbar, nav);
        int[] raw = new int[4];
        for (int i = 0; i < 4; i++) raw[i] = bar.getInt(TouchArea.key(landscape, TouchArea.FIELDS[i]), TouchArea.fallback(TouchArea.FIELDS[i], wide, landscape));
        return TouchArea.area(raw[0], raw[1], raw[2], raw[3], screenWidth, screenHeight);
    }

    /** Applies a changed area to the attached touch target immediately (the hold time is read at each press). */
    static void refreshArea() {
        BarService service = instance;
        if (service == null || service.target == null || !service.target.isAttachedToWindow()) return;
        try { service.windows.updateViewLayout(service.target, service.areaParams()); }
        catch (IllegalArgumentException detached) { }
    }

    private WindowManager.LayoutParams areaParams() {
        android.graphics.Rect bounds = windows.getMaximumWindowMetrics().getBounds();
        float density = getResources().getDisplayMetrics().density;
        int[] area = area(this, bounds.width() > bounds.height(),
            Math.round(bounds.width() / density), Math.round(bounds.height() / density));
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(dp(area[2]), dp(area[3]),
            bound ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL;
        p.x = dp(area[0]);
        p.y = dp(area[1]);
        p.setFitInsetsTypes(0);
        p.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS;
        p.setTitle("PadBarTouchTarget");
        if (replayingTap) {
            p.flags |= WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            p.alpha = 0;
        }
        return p;
    }

    private final Runnable tapReplayTimeout = () -> failTapReplay(tapReplayId);

    private void failTapReplay(long request) {
        if (request != tapReplayId || !replayingTap) return;
        tapReplayFailure = "터치 전달에 실패했습니다. 스위치를 눌러 다시 시도해주세요.";
        finishTapReplay(request);
        sendBroadcast(new Intent(STATE_CHANGED).setPackage(getPackageName()));
        android.widget.Toast.makeText(this, "영역 터치 전달에 실패했습니다. 설정에서 다시 켜주세요.",
            android.widget.Toast.LENGTH_SHORT).show();
    }

    private void finishTapReplay(long request) {
        if (request != tapReplayId || !replayingTap) return;
        replayingTap = false;
        tapReplayId++;
        clearReplayDispatch();
        handler.removeCallbacks(tapReplayTimeout);
        refreshArea();
    }

    private void cancelTapReplay() {
        pressActive = false;
        if (touchTrace != null) touchTrace.clear();
        finishTapReplay(tapReplayId);
    }

    private void replayTouch(boolean swipe, long duration) {
        if (!tapReplayActive(this) || replayingTap) return;
        GestureDescription[] gestures;
        try { gestures = buildReplay(swipe); }
        catch (RuntimeException invalid) {
            Log.w("PadBar", "Could not prepare touch replay", invalid);
            return;
        }
        replayingTap = true;
        long request = ++tapReplayId;
        try { windows.updateViewLayout(target, areaParams()); }
        catch (RuntimeException unavailable) { failTapReplay(request); return; }
        queueReplay(request, swipe, () -> {
            if (!tapReplayActive(this)) { finishTapReplay(request); return; }
            try {
                GestureResultCallback callback = new GestureResultCallback() {
                    @Override public void onCompleted(GestureDescription description) {
                        if (description == gestures[gestures.length - 1]) finishTapReplay(request);
                    }
                    @Override public void onCancelled(GestureDescription description) {
                        // Android can interrupt either gesture when another touch starts.
                        finishTapReplay(request);
                    }
                };
                // Queue the continuations together so the system can schedule adjoining timestamps.
                for (GestureDescription gesture : gestures) {
                    if (!dispatchGesture(gesture, callback, handler)) {
                        failTapReplay(request);
                        break;
                    }
                }
            } catch (RuntimeException unavailable) {
                Log.w("PadBar", "touch gesture replay unavailable", unavailable);
                failTapReplay(request);
            }
        });
        handler.postDelayed(tapReplayTimeout, duration + 1000);
    }

    private GestureDescription[] buildReplay(boolean swipe) {
        int display = target.getDisplay().getDisplayId();
        if (!swipe || touchTrace.size() < 2) {
            android.graphics.Path tap = new android.graphics.Path();
            tap.moveTo(downX, downY);
            return new GestureDescription[]{new GestureDescription.Builder().setDisplayId(display)
                .addStroke(new GestureDescription.StrokeDescription(tap, 0, 1)).build()};
        }
        int[] ends = touchTrace.segmentEnds();
        GestureDescription[] gestures = new GestureDescription[ends.length];
        GestureDescription.StrokeDescription stroke = null;
        int start = 0;
        for (int segment = 0; segment < ends.length; segment++) {
            int end = ends[segment];
            android.graphics.Path path = new android.graphics.Path();
            path.moveTo(touchTrace.x(start), touchTrace.y(start));
            for (int point = start + 1; point <= end; point++) {
                if (touchTrace.x(point) != touchTrace.x(point - 1) || touchTrace.y(point) != touchTrace.y(point - 1))
                    path.lineTo(touchTrace.x(point), touchTrace.y(point));
            }
            int time = touchTrace.playbackDuration(start, end);
            boolean continues = segment + 1 < ends.length;
            stroke = stroke == null ? new GestureDescription.StrokeDescription(path, 0, time, continues)
                : stroke.continueStroke(path, 0, time, continues);
            gestures[segment] = new GestureDescription.Builder().setDisplayId(display).addStroke(stroke).build();
            start = end;
        }
        return gestures;
    }

    private void queueReplay(long request, boolean swipe, Runnable inject) {
        replaySent = false;
        long scheduled = SystemClock.uptimeMillis();
        replayDispatch = () -> {
            if (request != tapReplayId || !replayingTap || replaySent) return;
            replaySent = true;
            clearReplayDispatch();
            inject.run();
        };
        handler.postDelayed(replayDispatch, 50);
        // A 1 ms tap has no later input samples and can vanish if the window transaction is still pending.
        if (!swipe) return;
        // Pre-draw follows window relayout. Leave another 16 ms for input registration and never inject
        // before 32 ms. If relayout is late or produces no pre-draw, keep the proven 50 ms path.
        ViewTreeObserver observer = target.getViewTreeObserver();
        if (!observer.isAlive()) return;
        Runnable dispatch = replayDispatch;
        replayLayout = observer;
        replayPreDraw = () -> {
            if (replayDispatch != dispatch) return true;
            clearReplayPreDraw();
            long now = SystemClock.uptimeMillis();
            long ready = Math.max(scheduled + 32, now + 16);
            if (ready < scheduled + 50) {
                handler.removeCallbacks(dispatch);
                handler.postAtTime(dispatch, ready);
            }
            return true;
        };
        observer.addOnPreDrawListener(replayPreDraw);
    }

    private void clearReplayDispatch() {
        if (replayDispatch != null) handler.removeCallbacks(replayDispatch);
        replayDispatch = null;
        clearReplayPreDraw();
    }

    private void clearReplayPreDraw() {
        if (replayLayout != null && replayLayout.isAlive() && replayPreDraw != null)
            replayLayout.removeOnPreDrawListener(replayPreDraw);
        replayLayout = null;
        replayPreDraw = null;
    }

    @Override protected void dump(java.io.FileDescriptor fd, java.io.PrintWriter out, String[] args) {
        super.dump(fd, out, args);
        out.println("Touch replay: wanted=" + tapReplay(this) + " ready=" + tapReplayActive(this)
            + " problem=" + tapReplayProblem(this));
        out.println("Touch replay: active=" + pressActive + " moving=" + moved + " holdFired=" + holdFired
            + " replaying=" + replayingTap + " sent=" + replaySent + " points=" + (touchTrace == null ? 0 : touchTrace.size()));
    }

    private void trackTouch(MotionEvent event, int slop) {
        float offsetX = event.getRawX() - event.getX(), offsetY = event.getRawY() - event.getY();
        int historySize = event.getHistorySize();
        for (int i = 0; i <= historySize; i++) {
            boolean current = i == historySize;
            float x = current ? event.getRawX() : event.getHistoricalX(i) + offsetX;
            float y = current ? event.getRawY() : event.getHistoricalY(i) + offsetY;
            float dx = x - downX, dy = y - downY;
            if (!moved && dx * dx + dy * dy > (float) slop * slop) {
                moved = true;
                handler.removeCallbacks(longPress);
            }
            if (touchTrace != null && touchTrace.size() != 0) {
                long time = current ? event.getEventTime() : event.getHistoricalEventTime(i);
                if (!touchTrace.add(x, y, time - pressDown)) touchTrace.clear();
            }
            if (moved && (touchTrace == null || touchTrace.size() == 0)) break;
        }
    }

    static void showPreview(boolean visible) {
        preview = visible;
        if (instance != null) instance.updateAppearance();
    }

    private void updateAppearance() {
        if (target == null) return;
        if (preview) {
            android.graphics.Rect bounds = windows.getMaximumWindowMetrics().getBounds();
            boolean landscape = bounds.width() > bounds.height();
            GradientDrawable area = new GradientDrawable();
            area.setColor(landscape ? 0x66F59E0B : 0x663B82F6);
            area.setStroke(dp(2), TouchArea.previewColor(landscape));
            area.setCornerRadius(dp(8));
            target.setBackground(area);
        } else target.setBackground(null);
    }

    static boolean granted(Context context) {
        if (overlayMode(context)) return Settings.canDrawOverlays(context);
        return accessibilityRegistered(context);
    }

    static boolean accessibilityRegistered(Context context) {
        // The manager's enabled-service API can omit an approved service while
        // it is being rebound. Approval and live readiness are separate states.
        return BootRecovery.containsOwn(Settings.Secure.getString(context.getContentResolver(),
            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES));
    }

    static boolean accessibilityBound() { return instance != null && instance.bound; }

    /**
     * One press never launches twice through the touch area and the bar-log fallback (touchBarLog). Log first (ColorOS
     * held the touch): the area skips a press whose down came before the log fired (review: a fixed 1.5 s window let a
     * 3 s hold, replayed on release, launch again). Area first (touches reached the area live): the log line, ~0.8 s
     * into the same hold, is skipped within AREA_LOG_GAP; the system holds the touch, so that side has no press time.
     */
    private long areaFiredAt = Long.MIN_VALUE / 2, logFiredUptime = Long.MIN_VALUE / 2;
    /** uptimeMillis of the current press's ACTION_DOWN (a replayed press keeps its real down time). */
    private long pressDown;
    private static final long AREA_LOG_GAP = 1000;

    private final Runnable longPress = () -> {
        if (holdFired || moved || target == null || nativeNow()) return;
        holdFired = true;
        if (touchTrace != null) touchTrace.clear();
        if (logFiredUptime >= pressDown) {
            Log.i("PadBar", "touch area skipped: bar log fired during this press");
            return;
        }
        areaFiredAt = SystemClock.elapsedRealtime();
        if (!maySearch()) { attemptBegin(this, LAST_BAR, StatusPolicy.CANCELLED, barInput(), searchBlocked()); return; }
        target.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
        launchSearch();
    };

    private String barInput() {
        if (!nativeNow()) return "터치 영역 길게 누르기";
        return BarGesture.threeButton(this) ? "3버튼 홈 버튼 길게 누르기 (기기 로그)" : "ColorOS 기본 바 길게 누르기 (기기 로그)";
    }

    private String searchBlocked() {
        if (!enabled(this)) return "사용 꺼짐";
        if (!granted(this)) return "접근성 승인 해제됨";
        return unlockedScreen() ? "기기 로그 연결 끊김" : "화면 꺼짐 또는 잠금 상태";
    }

    private boolean unlockedScreen() {
        return getSystemService(PowerManager.class).isInteractive()
            && !getSystemService(KeyguardManager.class).isKeyguardLocked();
    }

    private boolean maySearch() { return enabled(this) && granted(this) && unlockedScreen(); }

    /** Structural dispatch preconditions only (booleans and state), for distinguishing gate vs dispatch on device. */
    private String dispatchState() {
        PowerManager power = getSystemService(PowerManager.class);
        return "enabled=" + enabled(this) + " native=" + nativeMode(this) + " power=" + power(this) + " granted=" + granted(this)
            + " interactive=" + power.isInteractive() + " locked=" + getSystemService(KeyguardManager.class).isKeyguardLocked()
            + " lockedAssist=" + lockedAssist(this) + " double=" + doubleWanted(this) + " powerKeys=" + PowerButton.applied(this)
            + " session=" + logs.state();
    }

    /** One power policy for the press and the late finish gate (GeminiSession re-checks the same screen rule). */
    private boolean powerAllowed(boolean lockedAllowed, long age) {
        return LogTrigger.powerLaunch(power(this), granted(this), getSystemService(PowerManager.class).isInteractive(),
            getSystemService(KeyguardManager.class).isKeyguardLocked(), lockedAllowed, logs.state() == LogSession.ACTIVE, age);
    }

    private String powerBlocked(boolean lockedAllowed, long age) {
        return StatusPolicy.powerBlocked(power(this), granted(this), getSystemService(PowerManager.class).isInteractive(),
            getSystemService(KeyguardManager.class).isKeyguardLocked(), lockedAllowed, logs.state() == LogSession.ACTIVE, age);
    }

    /** home: the 3-button Home long press (LogTrigger.HOME); the 하단 영역 인식 fallback below covers the bar only. */
    private void barGesture(boolean home) {
        // 도구 → 호환성 개선 (user request): in 하단 영역 인식, also the system's own bar long press from the device log.
        // Device (2026-11-29, gesture navigation with the taskbar on): ColorOS holds every touch on the bar (input consumer
        // TYPE_CUI); after ~0.8 s it takes the long press itself (this log line), so the area never sees the touch, and a
        // shorter press reaches the area only on release. Either path is skipped when the other fired just now.
        boolean touchFallback = !nativeMode(this) && touchBarLog(this) && !home;
        if (touchFallback && SystemClock.elapsedRealtime() - areaFiredAt < AREA_LOG_GAP) {
            Log.i("PadBar", "bar log skipped: touch area fired");
            return;
        }
        if ((nativeMode(this) || touchFallback) && maySearch() && logs.state() == LogSession.ACTIVE) {
            if (touchFallback) {
                logFiredUptime = SystemClock.uptimeMillis(); // the replayed release of this press must not fire the area again
                launchTarget(LAST_BAR, attemptBegin(this, LAST_BAR, StatusPolicy.PENDING,
                    "하단 바 길게 누르기 (기기 로그 · 호환성 개선)", "입력 인식 · 실행 화면 시작 요청"), MainActivity.TARGET_COMPONENT);
            } else launchSearch();
        } else {
            Log.i("PadBar", "bar dispatch skipped " + dispatchState());
            if (nativeMode(this) && enabled(this)) attemptBegin(this, LAST_BAR, StatusPolicy.CANCELLED, barInput(), searchBlocked());
        }
    }

    private void powerGesture() {
        // Snapshot at the press: switching the option on later never widens this request to a locked screen.
        boolean lockedAllowed = powerLockedAssist(this);
        if (!powerAllowed(lockedAllowed, 0)) {
            Log.i("PadPower", "power dispatch skipped " + dispatchState());
            if (power(this)) attemptBegin(this, LAST_POWER, StatusPolicy.CANCELLED, POWER_INPUT, powerBlocked(lockedAllowed, 0));
            return;
        }
        // The in-flight attempt keeps its record; this duplicate press is only logged.
        if (powerPending) { Log.i("PadPower", "power dispatch skipped rebind-pending"); return; }
        // Another chosen target (user request: 길게 눌러 앱 열기): no rebind, the shared launch path, and only on an
        // unlocked screen (the locked-screen option covers Gemini Assistant alone).
        if (!GoogleAction.gemini(target(this, POWER_TARGET))) {
            if (!powerAllowed(false, 0)) { // the shared gate with the locked-screen option off: unlocked screen only
                attemptBegin(this, LAST_POWER, StatusPolicy.CANCELLED, POWER_INPUT, "화면 꺼짐 또는 잠금 상태 · 선택한 기능은 잠금 해제 후에만 실행");
                return;
            }
            launchTarget(LAST_POWER, attemptBegin(this, LAST_POWER, StatusPolicy.PENDING, POWER_INPUT, "입력 인식 · 실행 화면 시작 요청"), POWER_TARGET);
            return;
        }
        // Every accepted press rebinds the selected Google service first (it can go unresponsive after long idle).
        powerPending = true;
        long request = ++powerRequest, since = SystemClock.elapsedRealtime();
        powerAttempt = attemptBegin(this, LAST_POWER, StatusPolicy.PENDING, POWER_INPUT, "입력 인식 · Google 음성 연결 다시 시작 중");
        Context app = getApplicationContext();
        Log.i("PadPower", "power dispatch -> rebind request=" + request);
        try {
            new Thread(() -> {
                int rebind;
                try { rebind = VoiceRepair.prepare(app); }
                catch (RuntimeException unexpected) { rebind = VoiceRepair.ERROR; }
                int result = rebind;
                handler.post(() -> finishPower(request, since, result, lockedAllowed));
            }, "PadPowerRebind").start();
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            powerPending = false;
            Log.w("PadPower", "rebind thread unavailable: " + unavailable.getClass().getSimpleName());
            attemptUpdate(this, LAST_POWER, powerAttempt, StatusPolicy.FAILED,
                "Google 재연결 작업을 시작하지 못함 (" + unavailable.getClass().getSimpleName() + ")");
        }
    }

    /** Runs after the exact selection is restored and settled; drops the request if anything changed meanwhile. */
    private void finishPower(long request, long since, int rebind, boolean lockedSnapshot) {
        powerPending = false;
        if (rebind == VoiceRepair.REBOUND) googleTouchedAt = SystemClock.elapsedRealtime();
        long age = SystemClock.elapsedRealtime() - since;
        String rebound = VoiceRepair.describe(rebind);
        boolean lockedAllowed = lockedSnapshot && powerLockedAssist(this);
        if (instance != this || request != powerRequest || !GoogleAction.gemini(target(this, POWER_TARGET)) || !powerAllowed(lockedAllowed, age)) {
            Log.i("PadPower", "power launch dropped request=" + request + " age=" + age + "ms current=" + (request == powerRequest)
                + " instance=" + (instance == this) + " " + dispatchState());
            String reason = instance != this ? "접근성 서비스 종료" : powerBlocked(lockedAllowed, age);
            attemptUpdate(this, LAST_POWER, powerAttempt, StatusPolicy.CANCELLED, rebound + " · Gemini 요청 취소: "
                + (reason != null ? reason : "화면 꺼짐·옵션 변경·기기 로그 세션 변경"));
            return;
        }
        Log.i("PadPower", "rebind outcome=" + rebind + " age=" + age + "ms -> GeminiSession.launch");
        boolean started = VoiceRepair.ready(rebind) && GeminiSession.launch(this, lockedAllowed);
        // true = the system accepted the session request; it does not prove an assistant window appeared.
        Log.i("PadPower", "GeminiSession.launch returned " + started + " (request acceptance, window unverified)");
        // Press-to-request time in the record: if a press feels slow, the record shows whether the delay was on this side.
        if (started) attemptUpdate(this, LAST_POWER, powerAttempt, StatusPolicy.ACCEPTED,
            rebound + " · Gemini 요청을 전달됨 (누름 후 " + (SystemClock.elapsedRealtime() - since)
                + "ms) · Gemini Assistant 창 표시는 확인하지 않음");
        else attemptUpdate(this, LAST_POWER, powerAttempt, StatusPolicy.FAILED, rebound + " · " + (!VoiceRepair.ready(rebind)
            ? "Gemini 요청 안 함" : googleVoice(this) == StatusPolicy.GOOGLE_READY ? "시스템이 Gemini 세션 요청을 수락하지 않음"
            : "Google 음성 서비스 미선택 또는 사용 불가"));
        if (!started) android.widget.Toast.makeText(this, "Gemini Assistant를 열지 못했습니다.", android.widget.Toast.LENGTH_SHORT).show();
    }

    /**
     * Assistant quick settings tile (0.3.6): an explicit tap, so neither the power option nor a log session is needed.
     * Same order as a power press: rebind the selected Google service on a worker, then GeminiSession's shared screen
     * gate with the locked-screen option (snapshot at the tap, rechecked).
     */
    static void tileAssistant(Context context) {
        tileAssistant(context, null);
    }

    /** Null belongs to the independent quick-settings tile; selected targets follow their own trigger switch. */
    static boolean pathwayEnabled(Context context, String pref) {
        if (pref == null) return true;
        if (POWER_TARGET.equals(pref)) return power(context);
        if (BRIDGE_TARGET.equals(pref)) return bridgeDouble(context);
        if (POWER_DOUBLE_TARGET.equals(pref)) return doubleWanted(context);
        return MainActivity.TARGET_COMPONENT.equals(pref) && enabled(context);
    }

    /** A selected Gemini variant keeps its own lock policy through the asynchronous rebind. Null is the fixed tile. */
    static void tileAssistant(Context context, String pref) {
        Context app = context.getApplicationContext();
        if (!pathwayEnabled(app, pref)) return;
        String selected = pref == null ? null : target(app, pref);
        boolean lockedSnapshot = pref == null ? lockedAssist(app) : GoogleAction.locked(selected);
        Handler main = new Handler(Looper.getMainLooper());
        try {
            new Thread(() -> {
                int rebind;
                try { rebind = VoiceRepair.prepare(app); }
                catch (RuntimeException unexpected) { rebind = VoiceRepair.ERROR; }
                int result = rebind;
                main.post(() -> {
                    boolean sameTarget = pref == null || selected.equals(target(app, pref));
                    if (!sameTarget || !pathwayEnabled(app, pref)) return;
                    boolean lockedNow = pref == null ? lockedAssist(app) : GoogleAction.locked(target(app, pref));
                    boolean started = sameTarget && VoiceRepair.ready(result) && GeminiSession.launch(app, lockedSnapshot && lockedNow);
                    Log.i("PadTile", "assistant tile rebind=" + result + " started=" + started);
                    if (!started) android.widget.Toast.makeText(app, "Gemini Assistant를 열지 못했습니다.", android.widget.Toast.LENGTH_SHORT).show();
                });
            }, "PadTileAssistant").start();
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            Log.w("PadTile", "assistant tile thread unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

    private void launchSearch() {
        launchTarget(LAST_BAR, attemptBegin(this, LAST_BAR, StatusPolicy.PENDING, barInput(), "입력 인식 · 실행 화면 시작 요청"), MainActivity.TARGET_COMPONENT);
    }

    /**
     * Circle to Search target: the direct system call from this running service (no activity hop). Any other target, or a
     * refused direct call (MiCTS fallback), goes through MainActivity.
     */
    private void launchTarget(String record, long attempt, String pref) {
        if (!pathwayEnabled(this, pref)) {
            attemptUpdate(this, record, attempt, StatusPolicy.CANCELLED, "기능이 꺼져 실행 취소");
            return;
        }
        String selected = target(this, pref);
        // 지금 앱 초소형화 (experimental): read the app in front right here, before any activity of this app could cover it.
        if (MiniWindow.KEY.equals(selected)) { MiniWindow.trigger(this, record, attempt); return; }
        // Gemini Assistant (user request: a choice for every trigger): the tile's path, rebind then the voice session.
        if (GoogleAction.gemini(selected)) {
            tileAssistant(this, pref);
            attemptUpdate(this, record, attempt, StatusPolicy.HANDED_OFF, "Gemini 요청 전달 중 · Gemini Assistant 창 표시는 확인하지 않음");
            return;
        }
        if (MainActivity.cts(selected)) {
            long delay = googleKilledAt + KILL_SETTLE - SystemClock.elapsedRealtime();
            if (delay > 0) handler.postDelayed(() -> launchCts(record, attempt, pref, selected, false), delay);
            else launchCts(record, attempt, pref, selected, false);
            return;
        }
        launchActivity(record, attempt, pref, false);
    }

    private boolean currentCts(String record, long attempt, String pref, String selected) {
        return instance == this && unlockedScreen() && pathwayEnabled(this, pref) && selected.equals(target(this, pref))
            && StatusPolicy.id(prefs(this).getString(record, null)) == attempt;
    }

    private void launchCts(String record, long attempt, String pref, String selected, boolean retry) {
        boolean rebind = !retry && (MainActivity.TARGET_COMPONENT.equals(pref) || POWER_TARGET.equals(pref));
        CtsSession.afterPreparation(this, handler, () -> currentCts(record, attempt, pref, selected), rebind, prepared -> {
            if (!currentCts(record, attempt, pref, selected)) {
                attemptUpdate(this, record, attempt, StatusPolicy.CANCELLED, "화면 또는 실행 대상이 변경돼 실행 취소");
            } else if (!prepared) {
                attemptUpdate(this, record, attempt, StatusPolicy.FAILED, "Google 음성 연결을 준비하지 못함");
                CtsSession.showUnavailable(this);
            } else if (CtsSession.open(this)) {
                ctsAt = CtsSession.lastAcceptedAt();
                ctsRetryArmed = !retry;
                ctsRecord = record; ctsAttempt = attempt; ctsPref = pref; ctsTarget = selected;
                attemptUpdate(this, record, attempt, StatusPolicy.ACCEPTED, MainActivity.CTS_ACCEPTED);
            } else launchActivity(record, attempt, pref, true);
        });
    }

    private void launchActivity(String record, long attempt, String pref, boolean cts) {
        try {
            startActivity(new Intent(this, MainActivity.class).putExtra(MainActivity.ATTEMPT, attempt)
                .putExtra(MainActivity.DOUBLE, POWER_DOUBLE_TARGET.equals(pref)).putExtra(MainActivity.TARGET_PREF, pref)
                .putExtra(MainActivity.DIRECT_TRIED, cts).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException error) {
            Log.e("PadBar", "Search launch failed", error);
            attemptUpdate(this, record, attempt, StatusPolicy.FAILED, "실행 화면을 시작하지 못함 (" + error.getClass().getSimpleName() + ")");
        }
    }

    private void notifyState() {
        if (instance != this) return;
        BootRecovery.serviceChanged();
        configure();
        sendBroadcast(new Intent(STATE_CHANGED).setPackage(getPackageName()));
    }

    /** Main thread: the log session was ACTIVE at the last state change, so a drop to OFF is a lost connection. */
    private boolean logWasActive;

    /**
     * Shortly after the service connects, a wanted session that is still not approved. Device: after an update installed
     * while locked, no prompt could show and the unlock broadcast was skipped, so the session stayed off with no decline.
     * While the approval prompt is up the check waits for it instead (its answer, or its timeout, decides).
     */
    private final Runnable logCheck = new Runnable() {
        @Override public void run() {
            if (instance != BarService.this || !logsWanted(BarService.this) || !logsPermitted(BarService.this)
                    || logs.state() == LogSession.ACTIVE) return;
            if (bridgeShowing() || logs.state() == LogSession.CONNECTING) { handler.postDelayed(this, LOG_CHECK_DELAY); return; }
            Alerts.logMissing(BarService.this, true, "기기 로그 승인이 필요합니다", "OpdCTS의 작동이 멈췄습니다. 눌러서 승인해주세요.");
        }
    };
    /**
     * After a refusal, one automatic prompt per DECLINE_COOLDOWN (user decision), within the per-boot AUTO_PROMPTS cap and
     * only on an interactive, unlocked screen; afterwards the unlock watch takes over. The user still answers every prompt.
     * The notice follows a little later, so a running retry makes it wait instead of doubling up.
     */
    private final Runnable autoRetry = () -> maybeAutoPrompt(true);
    private static final long LOG_CHECK_DELAY = 15_000, RETRY_NOTICE_GAP = 2_000;


    private final LogSession.Listener logEvents = new LogSession.Listener() {
        @Override public void stateChanged(boolean declined) {
            powerRequest++; // A session change cancels a power request from the old session.
            SharedPreferences bar = prefs(BarService.this);
            if (declined) bar.edit().putBoolean(LOG_DECLINED, true).putLong(LOG_DENIED_AT, System.currentTimeMillis())
                .putInt(LOG_DENIALS, bar.getInt(LOG_DENIALS, 0) + 1).apply();
            int state = logs.state();
            if (state == LogSession.ACTIVE) {
                // Approved after all: an earlier (possibly timed-out) decline no longer holds back later auto prompts.
                bar.edit().putBoolean(LOG_DECLINED, false).remove(LOG_DENIED_AT).apply();
                handler.removeCallbacks(logCheck);
                handler.removeCallbacks(autoRetry);
                Alerts.logRestored(BarService.this);
            }
            else if (declined) {
                handler.removeCallbacks(autoRetry);
                handler.postDelayed(autoRetry, DECLINE_COOLDOWN);
                handler.removeCallbacks(logCheck);
                handler.postDelayed(logCheck, DECLINE_COOLDOWN + RETRY_NOTICE_GAP);
            }
            else if (logsWanted(BarService.this) && logWasActive && state == LogSession.OFF) {
                bar.edit().putLong(LOG_LOST_AT, System.currentTimeMillis()).apply(); // 최근 실행 기록 diagnosis line
                Alerts.logMissing(BarService.this, true, "기기 로그 연결이 끊겼습니다", "기기 로그를 쓰는 기능이 멈췄습니다. 눌러서 다시 승인해주세요.");
            }
            // App switches arrive only through the session: without it, nothing would take the touch area away again.
            if (state != LogSession.ACTIVE) touchApp = false;
            if (state != LogSession.ACTIVE && appRotation != ROTATION_DEFAULT) { appRotation = ROTATION_DEFAULT; rotate(); }
            logWasActive = state == LogSession.ACTIVE;
            notifyState();
        }
        @Override public void foreground(boolean selected) {
            boolean want = selected && touchAppsOn(BarService.this) && nativeMode(BarService.this);
            if (want == touchApp) return;
            touchApp = want;
            Log.i("PadBar", "selected app in front=" + want);
            configure();
        }
        /** The full-screen app showed the status bar again itself: a real exit, no FULL_SCREEN_GRACE (user request). */
        @Override public void fullScreenExit() { endFullScreen("exit"); }
        @Override public void rotation(int mode) {
            handler.removeCallbacks(appLeft); // the app came back in time: nothing turned
            if (mode == appRotation) return;
            Log.i("PadBar", "app rotation mode=" + mode);
            // Device: a taskbar swipe brings the home screen to the front for about a second; leaving an app whose
            // rotation is forced waits FULL_SCREEN_GRACE like a brief status bar does (user request).
            if (mode == ROTATION_DEFAULT && forcedMode != ROTATION_DEFAULT) { handler.postDelayed(appLeft, FULL_SCREEN_GRACE); return; }
            appRotation = mode;
            rotate();
        }
        @Override public void trigger(int kind) {
            if (kind == LogTrigger.ANY_KILL) { anyKill(); return; } // frequent and routine: not logged
            Log.i("PadLog", "trigger kind=" + kind + " instance=" + (instance == BarService.this));
            if (kind == LogTrigger.BAR) barGesture(false);
            // Home long press exists only in 3-button navigation; elsewhere a caller-1000 Breeno line is not the bar.
            else if (kind == LogTrigger.HOME) {
                if (BarGesture.threeButton(BarService.this)) barGesture(true);
                else Log.i("PadBar", "home dispatch skipped: not 3-button navigation");
            }
            else if (kind == LogTrigger.POWER) powerGesture();
            else if (kind == LogTrigger.GOOGLE_DIED) googleDied();
            else if (kind == LogTrigger.POWER_SINGLE) singlePress();
            else if (kind == LogTrigger.POWER_DOUBLE) doublePressed();
        }
    };

    /** The system no longer turns the screen off on a short press while our settings are in place; this does it instead. */
    private void singlePress() {
        if (!PowerButton.applied(this) || !getSystemService(PowerManager.class).isInteractive()) return;
        if (performGlobalAction(GLOBAL_ACTION_LOCK_SCREEN)) return;
        // Never leave a power key that does nothing: give the short press back to the system.
        Log.w("PadPowerKeys", "screen-off action refused; restoring power key settings");
        PowerButton.restore(this);
        android.widget.Toast.makeText(this, "화면을 끄지 못해 전원 버튼 설정을 원래대로 되돌렸습니다.", android.widget.Toast.LENGTH_LONG).show();
    }

    private static final String BRIDGE_INPUT = "전원 버튼 두 번 누르기 (ColorOS 지갑 단축키)";

    /**
     * PowerDoubleActivity: the Power Bridge reported ColorOS's double press (no device log). Gemini Assistant follows the
     * locked-screen option like a long press; anything else opens only on an unlocked screen.
     */
    private static boolean bridgeLocked(Context app) {
        return app.getSystemService(android.app.KeyguardManager.class).isKeyguardLocked()
            || !app.getSystemService(PowerManager.class).isInteractive();
    }

    static void bridgePressed(Context context) {
        Context app = context.getApplicationContext();
        Log.i("PadBridge", "double press: on=" + bridgeDouble(app) + " target=" + target(app, BRIDGE_TARGET) + " running=" + (instance != null));
        if (!bridgeDouble(app)) {
            attemptBegin(app, LAST_DOUBLE, StatusPolicy.CANCELLED, BRIDGE_INPUT, "두 번 눌러 앱 열기 꺼짐");
            return;
        }
        boolean locked = bridgeLocked(app);
        String selected = target(app, BRIDGE_TARGET);
        if (GoogleAction.gemini(selected)) {
            if (locked && !GoogleAction.locked(selected)) {
                attemptBegin(app, LAST_DOUBLE, StatusPolicy.CANCELLED, BRIDGE_INPUT, "잠금 상태 · 잠금 화면 호출 불가 항목이 선택됨");
                return;
            }
            tileAssistant(app, BRIDGE_TARGET);
            attemptBegin(app, LAST_DOUBLE, StatusPolicy.HANDED_OFF, BRIDGE_INPUT, "Gemini 요청 전달 중 · Gemini Assistant 창 표시는 확인하지 않음");
            return;
        }
        if (locked) {
            attemptBegin(app, LAST_DOUBLE, StatusPolicy.CANCELLED, BRIDGE_INPUT, "화면 꺼짐 또는 잠금 상태 · 선택한 기능은 잠금 해제 후에만 실행");
            return;
        }
        BarService service = instance;
        long attempt = attemptBegin(app, LAST_DOUBLE, StatusPolicy.PENDING, BRIDGE_INPUT, "입력 인식 · 실행 화면 시작 요청");
        if (MiniWindow.KEY.equals(selected)) {
            // Directly, never via MainActivity (it would cover the app). Posted so PowerDoubleActivity finishes first;
            // MiniWindow retries briefly while the bridge or this app is still in front, rechecking these gates each time.
            new Handler(Looper.getMainLooper()).post(() -> MiniWindow.trigger(app, LAST_DOUBLE, attempt,
                () -> bridgeDouble(app) && !bridgeLocked(app) && MiniWindow.KEY.equals(target(app, BRIDGE_TARGET))));
            return;
        }
        if (service != null) { service.launchTarget(LAST_DOUBLE, attempt, BRIDGE_TARGET); return; }
        try {
            app.startActivity(new Intent(app, MainActivity.class).putExtra(MainActivity.ATTEMPT, attempt).putExtra(MainActivity.TARGET_PREF, BRIDGE_TARGET)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION));
        } catch (RuntimeException error) {
            attemptUpdate(app, LAST_DOUBLE, attempt, StatusPolicy.FAILED, "실행 화면을 시작하지 못함 (" + error.getClass().getSimpleName() + ")");
        }
    }

    private void doublePressed() {
        if (!PowerButton.applied(this)) return;
        if (!doubleWanted(this) || !granted(this) || !unlockedScreen()) {
            Log.i("PadPowerKeys", "double press skipped " + dispatchState());
            attemptBegin(this, LAST_DOUBLE, StatusPolicy.CANCELLED, DOUBLE_INPUT,
                !doubleWanted(this) ? "두 번 누르기 꺼짐" : !granted(this) ? "접근성 승인 해제됨" : "화면 꺼짐 또는 잠금 상태");
            return;
        }
        launchTarget(LAST_DOUBLE, attemptBegin(this, LAST_DOUBLE, StatusPolicy.PENDING, DOUBLE_INPUT, "입력 인식 · 실행 화면 시작 요청"), POWER_DOUBLE_TARGET);
    }

    /**
     * 최근 실행 기록 diagnosis (user request): the last Google kill and what the warm-up did about it, kept in this app's
     * own storage because the device log rotates within minutes (2026-11-30: a cold Gemini after ColorOS's post-boot
     * boot_clear sweep could not be explained, the log of the kill was already gone).
     */
    static final String GOOGLE_KILL_AT = "google_kill_at", GOOGLE_WARM_AT = "google_warm_at", GOOGLE_WARM = "google_warm";

    private void googleNote(String outcome) {
        prefs(this).edit().putLong(GOOGLE_WARM_AT, System.currentTimeMillis()).putString(GOOGLE_WARM, outcome).apply();
    }

    /** Google's :interactor was killed: restart it now (or at the next screen on) so the next power press is not cold. */
    private void googleDied() {
        prefs(this).edit().putLong(GOOGLE_KILL_AT, System.currentTimeMillis()).apply();
        afterGoogleKill();
    }

    /** Also the deferred screen-on warm-up, which keeps the recorded kill time. */
    private void afterGoogleKill() {
        long now = SystemClock.elapsedRealtime();
        googleKilledAt = now;
        // The session of a request sent just before this kill died with it: ask once more after Google is back.
        if (ctsRetryArmed && now - ctsAt <= CTS_KILL_WINDOW) {
            ctsRetryArmed = false;
            String record = ctsRecord; long attempt = ctsAttempt; String pref = ctsPref; String selected = ctsTarget;
            Log.i("PadCts", "Google killed " + (now - ctsAt) + "ms after Circle to Search: asking again in " + KILL_SETTLE + "ms");
            long acceptedAt = ctsAt;
            handler.postDelayed(() -> {
                if (CtsSession.lastAcceptedAt() == acceptedAt) launchCts(record, attempt, pref, selected, true);
            }, KILL_SETTLE);
        }
        if (!getSystemService(PowerManager.class).isInteractive()) {
            warmOnScreen = true;
            googleNote("화면이 꺼져 있어 켜질 때 다시 준비 예정");
            return;
        }
        scheduleWarm(warmTiming.googleDied(SystemClock.elapsedRealtime()));
    }

    /** Let the kill sweep (clear all) finish first: each further kill pushes the warm-up back, up to the deadline. */
    private void anyKill() {
        long at = warmTiming.anyKill(SystemClock.elapsedRealtime());
        if (at >= 0) scheduleWarm(at);
    }

    /**
     * User request (2026-12-01): after a long idle Google was often gone (killed meanwhile, e.g. ColorOS cleanups or a
     * permission change, or its binding dropped), and the next press started it cold. At screen on after IDLE_WARM_MS
     * without any rebind, the same warm-up runs once ahead of the press (the power option only, like the kill warm-up).
     */
    private static final long IDLE_WARM_MS = 10 * 60_000, IDLE_WARM_DELAY = 1000;
    /** elapsedRealtime of the last Google rebind (press or warm-up); 0 = never since the service started. */
    private long googleTouchedAt;
    /** The pending warm-up is the idle one: it leaves the Google kill record alone. */
    private boolean warmForIdle;

    private void scheduleWarm(long at) {
        warmForIdle = false;
        handler.removeCallbacks(warm);
        if (at < 0) { Log.i("PadVoice", "warm-up skipped: repeated Google kill"); googleNote("건너뜀: 바로 전에 다시 준비함"); return; }
        handler.postDelayed(warm, Math.max(0, at - SystemClock.elapsedRealtime()));
    }

    private final Runnable warm = () -> {
        long sinceCts = SystemClock.elapsedRealtime() - CtsSession.lastAcceptedAt();
        if (sinceCts < CTS_GUARD) { // a rebind now would cut the Circle to Search session that just opened
            Log.i("PadVoice", "warm-up postponed " + (CTS_GUARD - sinceCts) + "ms: Circle to Search just requested");
            handler.postDelayed(this.warm, CTS_GUARD - sinceCts);
            return;
        }
        warmOnScreen = false;
        boolean idle = warmForIdle; // the idle warm-up writes no Google kill record
        warmForIdle = false;
        // Device (2026-12-01): after a "permissions revoked" kill of every Google process this said "Google 음성 설정 아님"
        // with Google selected again a moment later. Like the power press (VoiceRepair.prepare), a drifted voice service is
        // first resynced from the assistant role; the two causes are named apart.
        String skip = instance != this ? "서비스 교체 중" : !power(this) ? "전원 버튼 기능 꺼짐"
            : powerPending || VoiceRepair.busy() ? "실행 요청 처리 중" : null;
        if (skip == null) { // only then may the voice service be rewritten (review: not for a feature that is off)
            if (BootRecovery.permitted(this) && !VoiceRepair.activationWanted(this, true)) VoiceRepair.resync(this);
            skip = !BootRecovery.permitted(this) ? "보안 설정 쓰기 권한 없음"
                : !VoiceRepair.activationWanted(this, true) ? "음성 서비스가 Google이 아님" : null;
        }
        if (skip != null) {
            warmTiming.cancel();
            Log.i("PadVoice", "warm-up skipped: " + skip + (idle ? " (idle)" : ""));
            if (!idle) googleNote("건너뜀: " + skip);
            return;
        }
        warmTiming.warmed(SystemClock.elapsedRealtime());
        Context app = getApplicationContext();
        try {
            new Thread(() -> {
                boolean restored = VoiceRepair.run(app);
                Log.i("PadVoice", (idle ? "warm-up after idle" : "warm-up after Google kill") + " restored=" + restored);
                handler.post(() -> {
                    if (instance != this) return;
                    if (restored) googleTouchedAt = SystemClock.elapsedRealtime();
                    if (!idle) googleNote(restored ? "다시 준비함" : "다시 준비 실패");
                });
            }, "PadGoogleWarm").start();
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            Log.w("PadVoice", "warm-up thread unavailable");
            if (!idle) googleNote("다시 준비 실패: 스레드 없음");
        }
    };

    /**
     * First unlock after boot (or after the session was lost): at most AUTO_PROMPTS bridge windows per boot.
     * afterUnlock: a fresh unlock the user just made also retries after a "decline". Device: after boot the USB dialog
     * and ColorOS's accessibility warning took focus, the unanswered confirmation timed out and counted as declined,
     * which stopped every later prompt that boot. The per-boot cap still bounds a real refusal.
     */
    private void maybeAutoPrompt() { maybeAutoPrompt(false); }

    private void maybeAutoPrompt(boolean afterUnlock) {
        SharedPreferences bar = prefs(this);
        int boot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        if (bar.getInt(LOG_BOOT, -2) != boot)
            bar.edit().putInt(LOG_BOOT, boot).putInt(LOG_AUTO, 0).putInt(LOG_UNUSED, 0).putBoolean(LOG_DECLINED, false).remove(LOG_DENIED_AT).putInt(LOG_DENIALS, 0).apply();
        int attempts = bar.getInt(LOG_AUTO, 0);
        PowerManager power = getSystemService(PowerManager.class);
        boolean declined = !afterUnlock && bar.getBoolean(LOG_DECLINED, false);
        long deniedAt = bar.getLong(LOG_DENIED_AT, 0);
        if (declined && deniedAt > 0 && logs.state() == LogSession.OFF) {
            // The retry after a refusal lives in this process's handler; a restart (reinstall, ColorOS killing the app)
            // lost it while the settings status still promised it. Re-arm it from the stored refusal time.
            handler.removeCallbacks(autoRetry);
            handler.postDelayed(autoRetry, Math.max(0, Math.min(DECLINE_COOLDOWN, deniedAt + DECLINE_COOLDOWN - System.currentTimeMillis())));
        }
        if (!LogTrigger.autoPrompt(granted(this) && logsWanted(this), logsPermitted(this), logs.state() != LogSession.OFF,
                bridgeShowing(), power.isInteractive(), getSystemService(KeyguardManager.class).isKeyguardLocked(),
                declined, attempts)) {
            Log.i("PadLog", "auto prompt skipped: state=" + logs.state() + " declined=" + declined + " attempts=" + attempts);
            return;
        }
        // First prompt of a boot waits until GUIDE_SETTLE after this service connected. Device (ColorOS 17): at unlock
        // ColorOS clears enabled_accessibility_services, boot recovery adds this service back, and ColorOS's anti-fraud
        // check (FraudBehaviorDetectManager) then opens its accessibility warning 30 s later, with a 4 s countdown that
        // ignores every other tap. A confirmation asked before it ended up under it, so "허용 안 함" or a tap beside the
        // dialog seemed to freeze the tablet. The bridge also asks only while it has focus.
        long sinceConnect = SystemClock.elapsedRealtime() - connectedAt;
        if (bound && attempts == 0 && sinceConnect < GUIDE_SETTLE) {
            handler.removeCallbacks(bootPrompt);
            handler.postDelayed(bootPrompt, GUIDE_SETTLE - sinceConnect);
            Log.i("PadLog", "first prompt waits " + (GUIDE_SETTLE - sinceConnect) + " ms for the ColorOS accessibility warning");
            return;
        }
        bar.edit().putInt(LOG_AUTO, attempts + 1).apply();
        launchBridge(this);
    }

    /**
     * 0.4.1-patch2: was 32 s, timed to let ColorOS's post-unlock accessibility warning (device: +35 s after unlock) pass
     * first, because a confirmation it covered was lost to the 35 s activation timeout. The session now waits for the
     * answer while the confirmation is up (LogSession.dialogShown), so a covered confirmation is answered after
     * '계속 사용'; the first prompt only lets the unlock settle. The bridge still asks only with focus.
     */
    private static final long GUIDE_SETTLE = 2_000;
    /** elapsedRealtime of onServiceConnected (accessibility just enabled or re-added). */
    private long connectedAt;
    private final Runnable bootPrompt = () -> maybeAutoPrompt(true);

    private final BroadcastReceiver pkgAdded = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null || !Intent.ACTION_PACKAGE_ADDED.equals(intent.getAction())) return;
            if (intent.getBooleanExtra(Intent.EXTRA_REPLACING, false)) return; // never re-add user-disabled apps on update
            android.net.Uri data = intent.getData();
            if (data != null) Tweaks.onPackageInstalled(BarService.this, data.getSchemeSpecificPart());
        }
    };

    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            // The log session stays open across screen changes; only the touch window and OEM gesture follow the screen.
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) {
                cancelPending(); detach(); powerRequest++; handler.removeCallbacks(unlockWatch);
                if (warmForIdle) { handler.removeCallbacks(warm); warmForIdle = false; }
                followSensor(false); // review: no accelerometer while the screen is off; back at screen on if still forced
            }
            if (Intent.ACTION_SCREEN_ON.equals(intent.getAction()) && forcedMode != ROTATION_DEFAULT) followSensor(true);
            configure();
            if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) {
                String bottomTarget = target(BarService.this, MainActivity.TARGET_COMPONENT);
                if (power(BarService.this) || (enabled(BarService.this) && (MainActivity.cts(bottomTarget)
                        || GoogleAction.gemini(bottomTarget)))) VoiceRepair.resync(BarService.this);
                if (warmOnScreen) afterGoogleKill();
                // Never in place of a pending kill warm-up (review: that one keeps its Google kill record).
                else if (SystemClock.elapsedRealtime() - googleTouchedAt >= IDLE_WARM_MS && power(BarService.this) && !handler.hasCallbacks(warm)) {
                    warmForIdle = true; // see IDLE_WARM_MS
                    handler.removeCallbacks(warm);
                    handler.postDelayed(warm, IDLE_WARM_DELAY);
                }
                unlockPolls = 0;
                handler.removeCallbacks(unlockWatch);
                if (logsWanted(BarService.this) && logsPermitted(BarService.this) && logs.state() == LogSession.OFF)
                    handler.postDelayed(unlockWatch, UNLOCK_POLL);
            }
            if (Intent.ACTION_USER_PRESENT.equals(intent.getAction())) maybeAutoPrompt();
        }
    };

    /**
     * Device (ColorOS 17): USER_PRESENT to this service was skipped ("oplus skip sp"), so a session lost while the screen
     * was off never got its prompt on unlock. While the screen is on, locked and a wanted session is off, the keyguard is
     * checked once a second (at most UNLOCK_POLLS times); the first unlocked check runs the normal capped auto prompt.
     */
    private static final long UNLOCK_POLL = 1000;
    private static final int UNLOCK_POLLS = 60;
    private int unlockPolls;
    private final Runnable unlockWatch = new Runnable() {
        @Override public void run() {
            if (instance != BarService.this || !getSystemService(PowerManager.class).isInteractive()) return;
            if (!getSystemService(KeyguardManager.class).isKeyguardLocked()) {
                Log.i("PadLog", "unlock seen after screen on: auto prompt check");
                maybeAutoPrompt(true);
            } else if (++unlockPolls < UNLOCK_POLLS) handler.postDelayed(this, UNLOCK_POLL);
        }
    };

    @Override public void onCreate() {
        super.onCreate();
        windows = getSystemService(WindowManager.class);
        appWindows = getApplicationContext().getSystemService(WindowManager.class);
        rot180Suggestion = new Rot180Suggestion(this, handler, this::applyRot180Suggestion);
        restoreRotation(this); // forced while an app was in full screen, then the process died
        releaseRot180Hold(this); // held at 180° in hybrid auto-rotate, then the process died
        VoiceRepair.recover(this); // A voice rebind interrupted by process death restores the exact original selection.
        Tweaks.reapply(this); // ColorOS resets some of them (clock seconds) at boot
        Tweaks.watchRefreshRate(this);
        ShizukuSetup.watchAutoRevoke(this);
        int systemUi;
        try { systemUi = getPackageManager().getApplicationInfo("com.android.systemui", 0).uid; }
        catch (PackageManager.NameNotFoundException missing) { systemUi = -1; } // Bar events then never match.
        // With the taskbar on, the bar hold is reported by the launcher. Only this exact package counts, and only when it is
        // a preinstalled (or updated preinstalled) enabled app: never the current HOME or any other app. -1 never matches.
        int launcher = -1;
        try {
            ApplicationInfo home = getPackageManager().getApplicationInfo("com.android.launcher", 0);
            if (home.enabled && (home.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0) launcher = home.uid;
        } catch (PackageManager.NameNotFoundException missing) { }
        int uid = getApplicationInfo().uid;
        logs = new LogSession(handler, logEvents, systemUi, launcher, uid / 100000);
        IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        filter.addAction(Intent.ACTION_SCREEN_ON);
        filter.addAction(Intent.ACTION_USER_PRESENT);
        filter.addAction(Intent.ACTION_USER_UNLOCKED);
        // These are protected system broadcasts; SystemUI may use a different UID.
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen, filter, RECEIVER_EXPORTED);
        else registerReceiver(screen, filter);
        IntentFilter pkgFilter = new IntentFilter(Intent.ACTION_PACKAGE_ADDED);
        pkgFilter.addDataScheme("package");
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(pkgAdded, pkgFilter, RECEIVER_EXPORTED);
        else registerReceiver(pkgAdded, pkgFilter);
        getContentResolver().registerContentObserver(Settings.System.getUriFor(SetupActivity.TASKBAR), false, barLayout);
        getContentResolver().registerContentObserver(Settings.Secure.getUriFor(BarGesture.NAV_KEY), false, barLayout);
        getContentResolver().registerContentObserver(Settings.System.getUriFor(Settings.System.ACCELEROMETER_ROTATION), false, rot180Watch);
        getContentResolver().registerContentObserver(Settings.System.getUriFor(Settings.System.USER_ROTATION), false, rot180Watch);
    }

    @Override protected void onServiceConnected() {
        super.onServiceConnected();
        bound = true;
        tapReplayFailure = null;
        detach(); // re-added as an accessibility overlay
        prefs(this).edit().putBoolean(BootRecovery.APPROVED, true).apply();
        Alerts.accessibilityRestored(this);
        Alerts.scheduleAccessibilityCheck(this, false);
        begin();
    }

    /** Overlay mode: started by the settings screen or the boot receiver instead of the accessibility system. */
    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (!overlayMode(this)) { if (!bound) stopSelf(); return START_NOT_STICKY; }
        if (instance != this) begin(); else configure();
        return START_STICKY;
    }

    private void begin() {
        instance = this;
        connectedAt = SystemClock.elapsedRealtime();
        prefs(this).edit().remove("native_bar").apply();
        running = enabled(this);
        Alerts.scheduleUpdateCheck(this); // restores the job after a force-stop or reinstall cleared it
        // An option that reads device logs is on, but the one-time ADB grant is missing (reinstall, revoke).
        if (logsWanted(this) && !logsPermitted(this)) Alerts.logMissing(this, false, "기기 로그 권한이 없습니다",
            "켜 둔 기능에 기기 로그가 필요합니다. 눌러서 최초 ADB 설정 안내를 확인해주세요.");
        handler.removeCallbacks(logCheck);
        handler.postDelayed(logCheck, LOG_CHECK_DELAY);
        notifyState(); // configure + refresh any visible settings screen (it may predate this connection)
        maybeAutoPrompt();
    }

    private void unsubscribe() {
        AccessibilityServiceInfo info = getServiceInfo();
        if (info == null) return; // overlay mode: no accessibility connection
        // Touch events belong to our own overlay. No other apps' window events. Written only when it differs: every
        // setServiceInfo makes system_server recompute the whole accessibility state (device: 3x per screen off/on/unlock).
        if (info.eventTypes != 0 || info.packageNames != null || info.flags != 0) {
            info.eventTypes = 0;
            info.packageNames = null;
            info.flags = 0;
            setServiceInfo(info);
        }
    }

    private void configure() {
        cancelTapReplay();
        if (bound) unsubscribe();
        // Both modes (see keeper): accessibility overlay while bound, app overlay in overlay mode. Only while a feature
        // still runs (bar or the log-driven power functions); after 끄기 with nothing left, no window is kept.
        if (enabled(this) || logsWanted(this) || rotation180(this)) keep(); else unkeep();
        updateRot180();
        // The session re-reports the mode of the app already in front (rotation listener) when the map changes.
        java.util.Map<String, Integer> rotations = rotationApps(this);
        if (rotations.isEmpty()) appRotation = ROTATION_DEFAULT;
        logs.rotationWatch(!rotations.isEmpty() || forcedRotation(this) != ROTATION_DEFAULT);
        logs.rotationApps(rotations);
        rotate();
        running = enabled(this);
        handler.removeCallbacks(restoreTarget);
        handler.removeCallbacks(longPress);
        if (!power(this)) powerRequest++; // Power option off: no delayed Gemini request survives.
        if (!logsWanted(this) || !logsPermitted(this)) logs.close();
        boolean perApp = touchAppsOn(this) && nativeMode(this);
        if (!perApp) touchApp = false;
        logs.touchApps(perApp ? touchApps(this) : null);
        // The power key is handed over only while every press can be seen; any gap gives it back to the system.
        // Screen off on a short press needs the accessibility global action: never handed over in overlay mode.
        if (PowerButton.wanted(doublePress(this), doubleTarget(this), instance == this && bound && granted(this), BootRecovery.permitted(this),
                logs.state() == LogSession.ACTIVE)) {
            if (!PowerButton.apply(this)) Log.w("PadPowerKeys", "power key settings not applied");
        } else PowerButton.restore(this);
        if (!enabled(this)) detach();
        else if (nativeNow()) {
            detach();
            // The OEM gesture is on only while the session genuinely receives system logs; otherwise the original is restored.
            if (maySearch() && BootRecovery.permitted(this) && LogSession.breenoDisabled(this) && logs.state() == LogSession.ACTIVE)
                BarGesture.enableBreenoGesture(this);
            else BarGesture.restore(this);
        } else {
            attachAttempts = 0; handler.post(restoreTarget);
        }
    }

    private final Runnable restoreTarget = new Runnable() {
        @Override public void run() {
            if (instance != BarService.this || !enabled(BarService.this) || nativeNow()) return;
            attach();
            // Screen-on can arrive before unlock finishes. Retry only this transition.
            if ((target == null || !target.isAttachedToWindow()) && ++attachAttempts < 10
                    && getSystemService(PowerManager.class).isInteractive()) handler.postDelayed(this, 200);
        }
    };

    private void cancelPending() {
        handler.removeCallbacks(restoreTarget);
        handler.removeCallbacks(longPress);
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    private void attach() {
        if (target != null && !target.isAttachedToWindow()) detach();
        if (!enabled(this) || nativeNow() || !granted(this) || instance != this || !unlockedScreen()) return;
        if (target != null) { BarGesture.disableBreenoGesture(this); return; }
        View view = new View(this);
        view.setContentDescription(getApplicationInfo().loadLabel(getPackageManager()) + " 길게 누르기 영역");
        int slop = ViewConfiguration.get(this).getScaledTouchSlop();
        view.setOnTouchListener((v, event) -> {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    // If the overlay received a new press while relayout was pending, don't inject over it.
                    if (replayingTap && !replaySent) finishTapReplay(tapReplayId);
                    pressActive = true;
                    moved = false; holdFired = false;
                    pressDown = event.getDownTime();
                    downX = event.getRawX(); downY = event.getRawY();
                    if (touchTrace != null) touchTrace.clear();
                    if (event.getPointerCount() == 1 && tapReplayActive(this)) {
                        if (touchTrace == null) touchTrace = new SwipeTrace();
                        touchTrace.add(downX, downY, 0);
                    }
                    handler.removeCallbacks(longPress);
                    pressHold = holdMs(this);
                    handler.postDelayed(longPress, pressHold);
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (pressActive) trackTouch(event, slop);
                    break;
                case MotionEvent.ACTION_UP:
                    handler.removeCallbacks(longPress);
                    boolean wasActive = pressActive;
                    if (wasActive) trackTouch(event, slop);
                    pressActive = false;
                    long duration = event.getEventTime() - event.getDownTime();
                    // Device (gesture navigation + taskbar): ColorOS holds touches on the bar and replays a short press
                    // to this area only on release (down and up arrive together), so the timer never ran: fire here.
                    if (wasActive && BarGesture.releaseShouldTrigger(duration, pressHold, moved, holdFired)) longPress.run();
                    if (TouchArea.replayStroke(wasActive, moved, holdFired, event.getPointerCount(), duration,
                            pressHold, touchTrace != null && touchTrace.size() != 0, GestureDescription.getMaxGestureDuration())) {
                        if (!moved || touchTrace.size() > 1) replayTouch(moved, moved ? duration : 1);
                    }
                    if (touchTrace != null) touchTrace.clear();
                    break;
                case MotionEvent.ACTION_POINTER_DOWN:
                case MotionEvent.ACTION_CANCEL:
                    pressActive = false;
                    if (touchTrace != null) touchTrace.clear();
                    moved = true;
                    handler.removeCallbacks(longPress);
                    break;
            }
            return true;
        });
        try {
            (bound ? windows : appWindows).addView(view, areaParams());
            target = view;
            BarGesture.disableBreenoGesture(this);
            updateAppearance();
            sendBroadcast(new Intent(STATE_CHANGED).setPackage(getPackageName()));
        }
        catch (RuntimeException error) { Log.e("PadBar", "Touch target unavailable", error); }
    }

    private void detach() {
        cancelTapReplay();
        handler.removeCallbacks(longPress);
        if (target != null) {
            try { windows.removeViewImmediate(target); }
            catch (IllegalArgumentException ignored) { }
            target = null;
            sendBroadcast(new Intent(STATE_CHANGED).setPackage(getPackageName()));
        }
    }

    @Override public void onConfigurationChanged(Configuration config) {
        super.onConfigurationChanged(config);
        if (rot180Suggestion != null) rot180Suggestion.onDisplayRotationChanged();
        detach(); configure();
    }

    @Override public void onDestroy() {
        if (instance == this) instance = null;
        powerRequest++;
        boolean disconnected = bound;
        bound = false;
        if (disconnected) Alerts.checkAccessibilitySoon(this);
        BootRecovery.serviceChanged();
        handler.removeCallbacks(warm);
        handler.removeCallbacks(logCheck);
        handler.removeCallbacks(autoRetry);
        handler.removeCallbacks(bootPrompt);
        handler.removeCallbacks(unlockWatch);
        handler.removeCallbacks(declinedRetry);
        running = false;
        cancelPending();
        MiniWindow.dispose();
        detach();
        unkeep();
        stopRot180();
        releaseRot180Hold(this);
        unrotate();
        logs.close();
        PowerButton.restore(this); // No reader, no screen-off from this app: the system short press comes back first.
        if (nativeMode(this)) BarGesture.restore(this); // No reader while unbound; reapplied after the next approved session.
        unregisterReceiver(screen);
        unregisterReceiver(pkgAdded);
        getContentResolver().unregisterContentObserver(barLayout);
        getContentResolver().unregisterContentObserver(rot180Watch);
        super.onDestroy();
    }

    @Override public boolean onUnbind(Intent intent) {
        boolean disconnected = bound;
        bound = false;
        if (disconnected) Alerts.checkAccessibilitySoon(this);
        BootRecovery.serviceChanged();
        // Overlay mode keeps running as a started service: the touch area comes back as an app overlay.
        if (overlayMode(this) && instance == this) {
            handler.post(() -> { detach(); configure(); });
            return super.onUnbind(intent);
        }
        String approved = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
        if (!BootRecovery.containsOwn(approved)) BarGesture.restore(this);
        return super.onUnbind(intent);
    }

    /**
     * A 1x1 transparent, untouchable window, in both modes. Needed in the ColorOS-bar and power-only setups, which have
     * no touch area.
     * Overlay mode (app overlay, "다른 앱 위에 표시"): a background start (approval prompt, other target apps) is let
     * through only while an overlay of this app is visible, and the process stays perceptible (adj 200).
     * Accessibility mode (accessibility overlay, no permission): ColorOS Hans treats an app with a system window as
     * important (OplusHansImportance case 2, "float window"), while its accessibility-app check can be skipped at higher
     * strict-mode levels. Device: game mode froze this app in the ColorOS-bar mode (the device log dropped) but not while
     * the touch area was shown; this window gives the bar mode the same standing (not reproduced on the test tablet).
     */
    private View keeper;
    private boolean keeperBound;

    private void keep() {
        if (keeper != null && keeperBound == bound) return;
        unkeep(); // the mode changed: the window type has to follow
        if (!bound && !Settings.canDrawOverlays(this)) return;
        WindowManager.LayoutParams p = new WindowManager.LayoutParams(1, 1,
            bound ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.TOP | Gravity.LEFT;
        p.setTitle("PadKeeper");
        View view = new View(this);
        try { (bound ? windows : appWindows).addView(view, p); keeper = view; keeperBound = bound; }
        catch (RuntimeException error) { Log.w("PadBar", "keeper overlay unavailable", error); }
    }

    /**
     * 실험적 기능 → 상하 180도 자동회전 (1안 하이브리드):
     * - Auto-rotate ON: keep native auto-rotate for 0°/90°/270°; when held at 180° (150°..210° for 250ms), switch to
     *   USER_ROTATION_LOCKED + USER_ROTATION=2 (avoiding ColorOS launcher FixedRotationTransform stutter from overlays),
     *   and restore ACCELEROMETER_ROTATION=1 as soon as the tablet turns back to 0°/90°/270°.
     * - Rotation lock ON: run Rot180Suggestion for a ColorOS-identical 180° floating button.
     */
    static final String ROTATION_180 = "rotation_180";
    private static final String ROT180_HELD = "rot180_held", ROT180_RESTORE_SUGGEST = "rot180_restore_suggest";
    private static final long ROT180_ENTER_DEBOUNCE_MS = 250, ROT180_EXIT_DEBOUNCE_MS = 100;
    static boolean rotation180(Context context) { return prefs(context).getBoolean(ROTATION_180, false); }
    static void setRotation180(Context context, boolean on) {
        prefs(context).edit().putBoolean(ROTATION_180, on).apply();
        if (!on) releaseRot180Hold(context);
        refreshConfiguration();
    }

    private android.view.OrientationEventListener rot180Sensor;
    private int rot180Pending = -1;
    private boolean rot180Writing;
    private final Runnable rot180Apply = this::applyPendingRot180;

    static int angleToRotation(int degrees) {
        if (degrees < 0) return -1;
        if (degrees <= 30 || degrees >= 330) return android.view.Surface.ROTATION_0;
        if (degrees >= 240 && degrees <= 300) return android.view.Surface.ROTATION_90;
        if (degrees >= 150 && degrees <= 210) return android.view.Surface.ROTATION_180;
        if (degrees >= 60 && degrees <= 120) return android.view.Surface.ROTATION_270;
        return -1;
    }

    static boolean releaseRot180Hold(Context context) {
        SharedPreferences bar = prefs(context);
        boolean held = bar.getBoolean(ROT180_HELD, false);
        boolean restoreSuggest = bar.getBoolean(ROT180_RESTORE_SUGGEST, false);
        if (!held && !restoreSuggest) return true;
        android.content.ContentResolver resolver = context.getContentResolver();
        try {
            if (held) {
                int accel = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, -1);
                int user = Settings.System.getInt(resolver, Settings.System.USER_ROTATION, -1);
                if (accel == 0 && user == android.view.Surface.ROTATION_180) {
                    if (!Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1)) return false;
                }
            }
            if (restoreSuggest && Tweaks.secureOn(context, Tweaks.ROTATION_SUGGESTIONS, true)) {
                Settings.Secure.putInt(resolver, Tweaks.ROTATION_SUGGESTIONS, 1);
            }
        } catch (RuntimeException refused) { Log.w("PadRot180", "rot180 restore refused", refused); return false; }
        bar.edit().remove(ROT180_HELD).remove(ROT180_RESTORE_SUGGEST).commit();
        return true;
    }

    private void onAccelRotationChanged() {
        if (rot180Writing) return;
        SharedPreferences bar = prefs(this);
        if (bar.getBoolean(ROT180_HELD, false)) {
            int accel = Settings.System.getInt(getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0);
            int user = Settings.System.getInt(getContentResolver(), Settings.System.USER_ROTATION, -1);
            // User manually re-enabled auto-rotate or rotated away from 180°: drop our hold and restore suggestions.
            if (accel == 1 || user != android.view.Surface.ROTATION_180) {
                if (bar.getBoolean(ROT180_RESTORE_SUGGEST, false) && Tweaks.secureOn(this, Tweaks.ROTATION_SUGGESTIONS, true)) {
                    try { Settings.Secure.putInt(getContentResolver(), Tweaks.ROTATION_SUGGESTIONS, 1); }
                    catch (RuntimeException ignored) { }
                }
                bar.edit().remove(ROT180_HELD).remove(ROT180_RESTORE_SUGGEST).apply();
            }
        }
        updateRot180();
    }

    private void updateRot180() {
        boolean eligible = rotation180(this) && forcedMode == ROTATION_DEFAULT && unlockedScreen() && BootRecovery.permitted(this);
        if (!eligible) {
            stopRot180();
            return;
        }
        boolean held = prefs(this).getBoolean(ROT180_HELD, false);
        boolean autoRotate = held || Settings.System.getInt(getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) == 1;
        if (!autoRotate) {
            stopRot180Sensor();
            boolean suggestAllowed = Tweaks.secureOn(this, Tweaks.ROTATION_SUGGESTIONS, true) && (bound || Settings.canDrawOverlays(this));
            if (rot180Suggestion != null) rot180Suggestion.update(suggestAllowed, bound ? windows : appWindows, bound);
            return;
        }
        if (rot180Suggestion != null) rot180Suggestion.stop();
        if (rot180Sensor != null) return;
        rot180Sensor = new android.view.OrientationEventListener(this) {
            @Override public void onOrientationChanged(int degrees) {
                if (degrees == ORIENTATION_UNKNOWN) return;
                int band = angleToRotation(degrees);
                if (band < 0 || band == rot180Pending) return;
                boolean isHeld = prefs(BarService.this).getBoolean(ROT180_HELD, false);
                if ((!isHeld && band == android.view.Surface.ROTATION_180)
                        || (isHeld && band != android.view.Surface.ROTATION_180)) {
                    rot180Pending = band;
                    handler.removeCallbacks(rot180Apply);
                    handler.postDelayed(rot180Apply, isHeld ? ROT180_EXIT_DEBOUNCE_MS : ROT180_ENTER_DEBOUNCE_MS);
                } else {
                    rot180Pending = -1;
                    handler.removeCallbacks(rot180Apply);
                }
            }
        };
        if (rot180Sensor.canDetectOrientation()) rot180Sensor.enable();
        else rot180Sensor = null;
    }

    private void applyPendingRot180() {
        int targetRot = rot180Pending;
        rot180Pending = -1;
        if (targetRot < 0 || !rotation180(this) || forcedMode != ROTATION_DEFAULT || !unlockedScreen()) return;
        android.content.ContentResolver resolver = getContentResolver();
        SharedPreferences bar = prefs(this);
        boolean isHeld = bar.getBoolean(ROT180_HELD, false);
        rot180Writing = true;
        try {
            if (targetRot == android.view.Surface.ROTATION_180 && !isHeld) {
                if (Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0) != 1) return;
                boolean hideSuggest = Tweaks.secureOn(this, Tweaks.ROTATION_SUGGESTIONS, true);
                if (!bar.edit().putBoolean(ROT180_HELD, true).putBoolean(ROT180_RESTORE_SUGGEST, hideSuggest).commit()) return;
                // Suppress SystemUI's native rotation suggestion while temporarily locked at 180° in auto-rotate mode.
                if (hideSuggest) {
                    try { Settings.Secure.putInt(resolver, Tweaks.ROTATION_SUGGESTIONS, 0); }
                    catch (RuntimeException ignored) { }
                }
                boolean ok = Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0)
                    && Settings.System.putInt(resolver, Settings.System.USER_ROTATION, android.view.Surface.ROTATION_180);
                if (!ok) {
                    if (hideSuggest) {
                        try { Settings.Secure.putInt(resolver, Tweaks.ROTATION_SUGGESTIONS, 1); }
                        catch (RuntimeException ignored) { }
                    }
                    bar.edit().remove(ROT180_HELD).remove(ROT180_RESTORE_SUGGEST).commit();
                }
            } else if (targetRot != android.view.Surface.ROTATION_180 && isHeld) {
                int accel = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, -1);
                int user = Settings.System.getInt(resolver, Settings.System.USER_ROTATION, -1);
                if (accel == 0 && user == android.view.Surface.ROTATION_180) {
                    Settings.System.putInt(resolver, Settings.System.USER_ROTATION, targetRot);
                    Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 1);
                }
                if (bar.getBoolean(ROT180_RESTORE_SUGGEST, false) && Tweaks.secureOn(this, Tweaks.ROTATION_SUGGESTIONS, true)) {
                    try { Settings.Secure.putInt(resolver, Tweaks.ROTATION_SUGGESTIONS, 1); }
                    catch (RuntimeException ignored) { }
                }
                bar.edit().remove(ROT180_HELD).remove(ROT180_RESTORE_SUGGEST).commit();
            }
        } catch (RuntimeException refused) { Log.w("PadRot180", "rot180 write refused", refused); }
        finally { rot180Writing = false; }
    }

    private void applyRot180Suggestion() {
        try {
            Settings.System.putInt(getContentResolver(), Settings.System.USER_ROTATION, android.view.Surface.ROTATION_180);
        } catch (RuntimeException refused) {
            Log.w("PadRot180", "user_rotation write refused", refused);
        }
    }

    private void stopRot180Sensor() {
        rot180Pending = -1;
        handler.removeCallbacks(rot180Apply);
        if (rot180Sensor != null) { rot180Sensor.disable(); rot180Sensor = null; }
    }

    private void stopRot180() {
        stopRot180Sensor();
        if (rot180Suggestion != null) rot180Suggestion.stop();
    }

    /** 편의 기능 → 화면 회전 강제 적용 (user request): 0 기본 (off), 1 가로, 2 세로. */
    static final String ROTATION_FORCE = "rotation_force";
    static final int ROTATION_DEFAULT = 0, ROTATION_LANDSCAPE = 1, ROTATION_PORTRAIT = 2;
    static int forcedRotation(Context context) { return prefs(context).getInt(ROTATION_FORCE, ROTATION_DEFAULT); }
    /** Per app (user request): "package=mode" entries; the resumed app's entry wins over ROTATION_FORCE. Needs device logs. */
    static final String ROTATION_APPS = "rotation_apps";
    static java.util.Map<String, Integer> rotationApps(Context context) {
        java.util.Map<String, Integer> modes = new java.util.HashMap<>();
        for (String entry : prefs(context).getStringSet(ROTATION_APPS, java.util.Collections.emptySet())) {
            int split = entry.lastIndexOf('=');
            try { if (split > 0) modes.put(entry.substring(0, split), Integer.parseInt(entry.substring(split + 1))); }
            catch (NumberFormatException ignored) { }
        }
        return modes;
    }
    static void rotationApp(Context context, String pkg, int mode) {
        java.util.Set<String> entries = new java.util.HashSet<>();
        for (java.util.Map.Entry<String, Integer> e : rotationApps(context).entrySet())
            if (!e.getKey().equals(pkg)) entries.add(e.getKey() + "=" + e.getValue());
        if (mode != ROTATION_DEFAULT) entries.add(pkg + "=" + mode);
        prefs(context).edit().putStringSet(ROTATION_APPS, entries).apply();
    }

    private View fullScreenWatch;
    private int rotatorMode;
    /** The mode now written to the system rotation (0 = not forced). */
    private int forcedMode;
    /** Mode set for the app in front (0 = none or unknown: ROTATION_FORCE applies); from the log session's app switches. */
    private int appRotation;
    /** The status bar is hidden (an app in full screen): only then is the rotation forced (user request). */
    private boolean fullScreen;
    /** Journal of the user's rotation settings while forced, so a crash or reinstall still gives them back. */
    private static final String SAVED_ACCEL = "rotation_saved_accel", SAVED_USER = "rotation_saved_user";
    /** Other possible user_rotation value during an interrupted system write (including a partial restore). */
    private static final String SAVED_PREVIOUS = "rotation_saved_previous";
    /** The user_rotation value this app last wrote while forced (restoreRotation checks it is still in place). */
    private static final String SAVED_FORCED = "rotation_saved_forced";

    /**
     * 다른 앱 위에 표시 for the full-screen watch (only an app overlay sits below the status bar and so sees it), and
     * 보안 설정 쓰기 for the system rotation setting.
     */
    static boolean rotationPermitted(Context context) { return Settings.canDrawOverlays(context) && BootRecovery.permitted(context); }

    /**
     * fullScreenWatch: a 1x1 untouchable app overlay, below the status bar, so its insets follow the status bar (a window
     * receives only the insets of system bars above it: as an accessibility overlay it always read "hidden", and the
     * window metrics always read "shown"). While the status bar is hidden (full screen) the system rotation is forced.
     * Device (rotation lock on, large screen with ignoreOrientationRequest): a window's screenOrientation was ignored
     * while the full-screen app was in front (applied only at the recents gesture); user_rotation applied at once.
     */
    private void rotate() {
        int mode = appRotation != ROTATION_DEFAULT ? appRotation : forcedRotation(this);
        if (mode == ROTATION_DEFAULT || !rotationPermitted(this)) { unrotate(); return; }
        rotatorMode = mode;
        if (fullScreenWatch == null) {
            View watch = new View(this);
            watch.setOnApplyWindowInsetsListener((v, insets) -> {
                boolean full = !insets.isVisible(android.view.WindowInsets.Type.statusBars());
                // Device (2026-11-30): a taskbar swipe, an ad and a real exit all show the status and navigation bars
                // alike; only how long they stay differs, hence FULL_SCREEN_GRACE.
                handler.removeCallbacks(fullScreenEnded);
                if (full && !fullScreen) { fullScreen = true; Log.i("PadBar", "full screen=true"); logs.markFullScreen(true); orient(); }
                else if (!full && fullScreen) handler.postDelayed(fullScreenEnded, FULL_SCREEN_GRACE);
                return insets;
            });
            WindowManager.LayoutParams p = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
                    | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN, PixelFormat.TRANSLUCENT);
            p.gravity = Gravity.TOP | Gravity.LEFT;
            p.setTitle("PadFullScreen");
            try { appWindows.addView(watch, p); fullScreenWatch = watch; }
            catch (RuntimeException error) { Log.w("PadBar", "full screen watch unavailable", error); return; }
        }
        orient();
    }

    /**
     * Rotation lock on with the chosen side while in full screen; the user's own values back otherwise. The side follows
     * how the tablet is held (user request: turning it over flips the picture), from the sensor while forced.
     */
    private void orient() {
        int want = fullScreen && fullScreenWatch != null ? rotatorMode : ROTATION_DEFAULT;
        if (want == ROTATION_DEFAULT) {
            followSensor(false);
            forcedRotation = -1;
            if (restoreRotation(this)) forcedMode = ROTATION_DEFAULT;
            updateRot180();
            return;
        }
        if (want == forcedMode) return;
        android.content.ContentResolver resolver = getContentResolver();
        SharedPreferences bar = prefs(this);
        try {
            releaseRot180Hold(this); // restore ACCELEROMETER_ROTATION=1 before snapshotting SAVED_ACCEL
            if (bar.contains(SAVED_PREVIOUS) && !restoreRotation(this)) return;
            if (!bar.contains(SAVED_USER) && !bar.edit()
                .putInt(SAVED_ACCEL, Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0))
                .putInt(SAVED_USER, Settings.System.getInt(resolver, Settings.System.USER_ROTATION, 0)).commit()) return;
            if (!Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, 0)) return;
            forcedMode = want;
            updateRot180();
            forcedRotation = -1;
            if (!setForcedRotation(side(want, heldAt))) {
                forcedMode = ROTATION_DEFAULT;
                restoreRotation(this);
                return;
            }
            followSensor(true);
        } catch (RuntimeException refused) { Log.w("PadBar", "rotation setting refused", refused); }
    }

    /** The last sensor reading (degrees the tablet is turned, OrientationEventListener), -1 when unknown. */
    private int heldAt = -1;
    /** The user_rotation value now written, -1 before the first write of a forced period. */
    private int forcedRotation = -1;
    private android.view.OrientationEventListener sensor;

    /**
     * The display rotation for mode at a held angle; the angle bands leave 30° of slack on each side so the picture does
     * not flip back and forth near the diagonal. Unknown or between bands: keep the current side (the first: 90 / 0).
     */
    static int side(int mode, int degrees) {
        if (mode == ROTATION_LANDSCAPE) {
            if (degrees >= 60 && degrees <= 120) return android.view.Surface.ROTATION_270;
            if (degrees >= 240 && degrees <= 300) return android.view.Surface.ROTATION_90;
            return -1;
        }
        if (degrees >= 0 && (degrees <= 30 || degrees >= 330)) return android.view.Surface.ROTATION_0;
        if (degrees >= 150 && degrees <= 210) return android.view.Surface.ROTATION_180;
        return -1;
    }

    private boolean setForcedRotation(int rotation) {
        if (rotation < 0) rotation = forcedRotation >= 0 ? forcedRotation
            : forcedMode == ROTATION_LANDSCAPE ? android.view.Surface.ROTATION_90 : android.view.Surface.ROTATION_0;
        if (rotation == forcedRotation) return true;
        try {
            int previous = Settings.System.getInt(getContentResolver(), Settings.System.USER_ROTATION, 0);
            if (!prefs(this).edit().putInt(SAVED_FORCED, rotation).putInt(SAVED_PREVIOUS, previous).commit()) return false;
            if (!Settings.System.putInt(getContentResolver(), Settings.System.USER_ROTATION, rotation)) return false;
            forcedRotation = rotation;
            prefs(this).edit().remove(SAVED_PREVIOUS).commit();
            return true;
        } catch (RuntimeException refused) { Log.w("PadBar", "rotation setting refused", refused); }
        return false;
    }

    /** The accelerometer runs only while a rotation is forced. */
    private void followSensor(boolean on) {
        if (!on) { // keeps forcedRotation: after screen off/on the side in use stays (review: it flipped to the default)
            if (sensor != null) sensor.disable();
            sensor = null;
            return;
        }
        if (sensor != null) return;
        sensor = new android.view.OrientationEventListener(this) {
            @Override public void onOrientationChanged(int degrees) {
                if (degrees == ORIENTATION_UNKNOWN) return;
                heldAt = degrees;
                if (forcedMode != ROTATION_DEFAULT) setForcedRotation(side(forcedMode, degrees));
            }
        };
        if (sensor.canDetectOrientation()) sensor.enable(); else sensor = null;
    }

    /** Gives back the journaled rotation settings (also at service start: a crash while forced). */
    static boolean restoreRotation(Context context) {
        SharedPreferences bar = prefs(context);
        if (!bar.contains(SAVED_USER)) return true;
        android.content.ContentResolver resolver = context.getContentResolver();
        try {
            // Review: a restore that failed earlier (permission gone) leaves the journal; by now the user may have set the
            // rotation by hand. Only while the settings still hold what this app forced are the saved values written back.
            int forced = bar.getInt(SAVED_FORCED, -1);
            int current = Settings.System.getInt(resolver, Settings.System.USER_ROTATION, -1);
            boolean stillForced = Settings.System.getInt(resolver, Settings.System.ACCELEROMETER_ROTATION, -1) == 0
                && (forced < 0 || current == forced || current == bar.getInt(SAVED_PREVIOUS, forced));
            if (stillForced) {
                int original = bar.getInt(SAVED_USER, 0);
                // Either value can remain after a partial failure; keep both until both system writes succeed.
                if (!bar.edit().putInt(SAVED_FORCED, current).putInt(SAVED_PREVIOUS, original).commit()) return false;
                if (!Settings.System.putInt(resolver, Settings.System.USER_ROTATION, original)) return false;
                if (!Settings.System.putInt(resolver, Settings.System.ACCELEROMETER_ROTATION, bar.getInt(SAVED_ACCEL, 0))) return false;
            } else Log.i("PadBar", "rotation changed by the user meanwhile: saved values dropped");
        } catch (RuntimeException refused) { Log.w("PadBar", "rotation restore refused", refused); return false; }
        return bar.edit().remove(SAVED_ACCEL).remove(SAVED_USER).remove(SAVED_FORCED).remove(SAVED_PREVIOUS).commit();
    }

    /**
     * Device (user request): the status bar shows for a moment in full screen (taskbar swipe, an ad closing) and the
     * screen turned back for it; full screen counts as ended only once the bar stays shown this long. Leaving the app
     * (app switch) still restores at once through unrotate.
     */
    private static final long FULL_SCREEN_GRACE = 2500;
    /** The app with a forced rotation stayed away for FULL_SCREEN_GRACE: its rotation ends. */
    private final Runnable appLeft = () -> {
        if (instance != this) return; // review: never after this service stopped (unrotate also cancels it)
        appRotation = ROTATION_DEFAULT;
        rotate();
    };
    private final Runnable fullScreenEnded = () -> endFullScreen("grace");

    private void endFullScreen(String why) {
        handler.removeCallbacks(fullScreenEnded);
        if (!fullScreen) return;
        fullScreen = false;
        logs.markFullScreen(false);
        Log.i("PadBar", "full screen=false (" + why + ")");
        orient();
    }

    private void unrotate() {
        handler.removeCallbacks(fullScreenEnded);
        handler.removeCallbacks(appLeft);
        if (fullScreenWatch != null) {
            Log.i("PadBar", "full screen watch removed");
            try { appWindows.removeViewImmediate(fullScreenWatch); } catch (RuntimeException ignored) { }
            fullScreenWatch = null;
        }
        fullScreen = false;
        logs.markFullScreen(false);
        orient();
    }

    private void unkeep() {
        if (keeper == null) return;
        // RuntimeException: after an unbind the accessibility window may already be gone with its token.
        try { (keeperBound ? windows : appWindows).removeViewImmediate(keeper); } catch (RuntimeException ignored) { }
        keeper = null;
    }

    /**
     * The recents screen, opened only from the user's tap on "지금 잠그기" so the card can be locked there. ColorOS keeps
     * the recents lock list behind a signature permission (device: oplus.permission.OPLUS_COMPONENT_SAFE for both reading
     * and writing it), so the app can only lead the user to it. false without accessibility (overlay mode).
     */
    static boolean openRecents() {
        BarService service = instance;
        return service != null && service.bound && service.performGlobalAction(GLOBAL_ACTION_RECENTS);
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }
}
