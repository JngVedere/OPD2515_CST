package dev.padhelper.fastcts;

import android.Manifest;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.util.Log;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Scoped rebind of the selected Google voice interaction service for Gemini, background preparation and manual repair.
 * Observed on OPD2515: the key stays Google but the system binding is disconnected (dumpsys
 * "mBound=true mService=null"); session requests are then accepted while no assistant window appears.
 * Clearing the key briefly and writing back the exact same value rebinds it. No other assistant is
 * ever selected, and a value this app did not clear is never overwritten. The original is journaled
 * before the system write and the journal is dropped only once the original is back (or someone else
 * chose a different assistant), so a failure or process death is finished later by recover().
 */
final class VoiceRepair {
    static final String KEY = "voice_interaction_service", PENDING = "voice_repair_original";
    /**
     * Unbound window. Device (OPD2515, 2026-11-28, app-side clear): Google's service logged onDestroy 1-6 ms after the
     * clear, then onCreate/onReady right after the restore, with a new binding every time from 5 ms up (21/21); at 0 ms
     * the restore came first and nothing was rebound (0/3). 50 ms keeps a margin for a busy system (was 350 ms).
     */
    static final long UNBOUND_MS = 50;
    /**
     * Device (2026-11-29, first press after reboot): voice_interaction_service had drifted, the press-time resync bound
     * Google cold and a request 36ms later failed inside Google ("invocation propagation failed"); its session side was
     * up ~230ms after the write. A resync at press time therefore waits this long before the request.
     */
    static final long RESYNC_SETTLE_MS = 800;
    /** Default settle after the restore (no readiness signal without polling); the user can raise it (TouchArea.SETTLE_KEY). */
    static final long SETTLE_MS = TouchArea.SETTLE;
    private static final String TAG = "PadVoice", GOOGLE = "com.google.android.googlequicksearchbox/";
    static final long MAX_WAIT_MS = UNBOUND_MS + TouchArea.MAX_SETTLE + 250;
    private static volatile CompletableFuture<Integer> running;
    private static volatile long resyncedUntil;

    private VoiceRepair() {}

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences("bar", Context.MODE_PRIVATE); }
    private static boolean writable(Context context) {
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED;
    }

    /** Exactly one Google component (not a list, not another package). */
    static boolean googleSelected(String value) {
        return value != null && value.startsWith(GOOGLE) && value.length() > GOOGLE.length()
            && value.indexOf(':') < 0 && value.indexOf('/', GOOGLE.length()) < 0;
    }

    /** Explicit activation (Start / power option on): only with the power option on, WSS granted and Google selected. */
    static boolean activationWanted(Context context, boolean powerOn) {
        try {
            return powerOn && writable(context) && googleSelected(Settings.Secure.getString(context.getContentResolver(), KEY));
        } catch (RuntimeException unavailable) { return false; }
    }

    static boolean busy() { return running != null; }
    static long resyncDelay() { return Math.max(0, resyncedUntil - SystemClock.elapsedRealtime()); }

    /** The assistant role's mirror (what Settings → 기본 디지털 어시스턴트 앱 shows as selected). */
    static final String ASSISTANT = "assistant";

    /**
     * Role/setting drift (reported on two tablets, 0.4.1): Settings shows Google as the digital assistant (role and
     * `assistant`) while voice_interaction_service holds another or no service, so Google cannot be reached until the
     * user picks another assistant and Google again. When the role mirror is exactly one Google component, that value
     * is written back to voice_interaction_service: the user's own choice, never another assistant. Needs WSS.
     * True when voice_interaction_service holds Google afterwards.
     */
    static synchronized boolean resync(Context context) {
        return resync(context, false);
    }

    private static synchronized boolean resync(Context context, boolean ownsRebind) {
        try {
            if (googleSelected(Settings.Secure.getString(context.getContentResolver(), KEY))) return true;
            if ((!ownsRebind && busy()) || prefs(context).contains(PENDING) || !writable(context)) return false;
            String chosen = Settings.Secure.getString(context.getContentResolver(), ASSISTANT);
            if (!googleSelected(chosen)) return false;
            boolean written = Settings.Secure.putString(context.getContentResolver(), KEY, chosen);
            Log.i(TAG, "voice service resynced from the assistant role written=" + written);
            if (!written || !chosen.equals(Settings.Secure.getString(context.getContentResolver(), KEY))) return false;
            resyncedUntil = SystemClock.elapsedRealtime() + RESYNC_SETTLE_MS;
            return true;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "voice service resync unavailable: " + unavailable.getClass().getSimpleName());
            return false;
        }
    }

    /**
     * Manual repair and warm-up, off the main thread. A foreground request can join this work.
     */
    static boolean run(Context context) {
        return execute(context, false) == REBOUND;
    }

    /** prepare() outcomes for diagnostics. Positive values permit an attempt to open a Google session. */
    static final int REBOUND = 1, NO_WSS = 2, NOT_GOOGLE = 3, BUSY = -1, RESTORE_PENDING = -2, NOT_RESTORED = -3, INTERRUPTED = -4, ERROR = -5;

    static boolean ready(int outcome) { return outcome > 0; }

    /** A refused rebind can leave the original Google selection intact. A pending restore must finish first. */
    static synchronized boolean canUseGoogleSelection(Context context) {
        try {
            return !busy() && !prefs(context).contains(PENDING)
                && googleSelected(Settings.Secure.getString(context.getContentResolver(), KEY));
        } catch (RuntimeException unavailable) { return false; }
    }

    static String describe(int outcome) {
        switch (outcome) {
            case REBOUND: return "Google 재연결 완료 (원래 값 복원)";
            case NO_WSS: return "Google 재연결 생략 (보안 설정 쓰기 권한 없음)";
            case NOT_GOOGLE: return "Google 재연결 생략 (Google 음성 서비스 미선택)";
            case BUSY: return "Google 재연결 대기 시간 초과";
            case RESTORE_PENDING: return "이전 재연결의 원래 값 복원 미완료";
            case NOT_RESTORED: return "Google 재연결 실패 (원래 값 복원 미확인)";
            case INTERRUPTED: return "Google 재연결 대기 중단";
            default: return "Google 재연결 오류";
        }
    }

    /**
     * Google session launch, off the main thread. Reuse in-flight work through its full settle interval.
     */
    static int prepare(Context context) {
        return execute(context, true);
    }

    private static int execute(Context context, boolean launch) {
        CompletableFuture<Integer> active;
        synchronized (VoiceRepair.class) {
            active = running;
            if (active == null) running = new CompletableFuture<>();
        }
        if (active != null) {
            if (!launch) return BUSY;
            try { return active.get(MAX_WAIT_MS, TimeUnit.MILLISECONDS); }
            catch (TimeoutException expired) { return BUSY; }
            catch (ExecutionException failed) { return ERROR; }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return INTERRUPTED; }
        }
        int result = ERROR;
        try {
            result = prepareOwned(context, launch);
            return result;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            result = INTERRUPTED;
            return result;
        } finally {
            synchronized (VoiceRepair.class) {
                running.complete(result);
                running = null;
            }
        }
    }

    private static int prepareOwned(Context context, boolean launch) throws InterruptedException {
        if (!finish(context)) return RESTORE_PENDING;
        if (launch) resync(context, true);
        if (!activationWanted(context, true)) return writable(context) ? NOT_GOOGLE : NO_WSS;
        long delay = resyncDelay();
        if (delay > 0) {
            Thread.sleep(delay);
            return REBOUND;
        }
        if (!begin(context)) return NOT_RESTORED;
        boolean restored;
        try { Thread.sleep(UNBOUND_MS); }
        finally { restored = finish(context); }
        Log.i(TAG, "rebind restored=" + restored);
        if (!restored) return NOT_RESTORED;
        Thread.sleep(settle(context));
        return REBOUND;
    }

    static int settle(Context context) { return TouchArea.settle(prefs(context).getInt(TouchArea.SETTLE_KEY, TouchArea.SETTLE)); }

    /** Service start: completes a repair interrupted by process death. Never runs beside an active repair. */
    static synchronized boolean recover(Context context) { return busy() || finish(context); }

    /** Journals, then clears the selected Google service. False means the selection is (again) unchanged or journaled for recover(). */
    static synchronized boolean begin(Context context) {
        try {
            finish(context);
            if (prefs(context).contains(PENDING) || !writable(context)) return false;
            String original = Settings.Secure.getString(context.getContentResolver(), KEY);
            if (!googleSelected(original) || !prefs(context).edit().putString(PENDING, original).commit()) return false;
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "rebind not started: " + unavailable.getClass().getSimpleName());
            return false;
        }
        boolean cleared;
        try { cleared = Settings.Secure.putString(context.getContentResolver(), KEY, null); }
        catch (RuntimeException rejected) { cleared = false; }
        if (!cleared) finish(context); // Whatever the write did, the journal puts back exactly the original.
        return cleared;
    }

    /**
     * Restores the journaled value if this app's clear is still in effect. A different non-empty value
     * (chosen by someone else meanwhile) is left alone and reported as not restored. On any failure the
     * journal is kept for a later retry.
     */
    static synchronized boolean finish(Context context) {
        try {
            String original = prefs(context).getString(PENDING, null);
            if (original == null) return true;
            String current = Settings.Secure.getString(context.getContentResolver(), KEY);
            boolean cleared = current == null || current.isEmpty();
            // Another service took the slot during this app's own clear while the role still names this Google value:
            // the system filled the gap, the user did not choose it (Settings would have changed the role too).
            if (!cleared && !original.equals(current) && original.equals(Settings.Secure.getString(context.getContentResolver(), ASSISTANT))) {
                Log.i(TAG, "rebind: another service filled the gap; restoring the role's Google service");
                cleared = true;
            }
            if (cleared && (!writable(context) || !Settings.Secure.putString(context.getContentResolver(), KEY, original)
                    || !original.equals(Settings.Secure.getString(context.getContentResolver(), KEY)))) return false;
            if (!prefs(context).edit().remove(PENDING).commit()) return false;
            return cleared || original.equals(current);
        } catch (RuntimeException unavailable) {
            Log.w(TAG, "rebind restore pending: " + unavailable.getClass().getSimpleName());
            return false;
        }
    }
}
