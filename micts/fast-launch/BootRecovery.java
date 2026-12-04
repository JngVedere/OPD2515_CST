package dev.padhelper.fastcts;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.os.UserManager;
import android.provider.Settings;
import android.util.Log;

/** Bounded, opted-in accessibility recovery after the first user unlock. */
final class BootRecovery {
    static final String SERVICE = "dev.padhelper.fastcts/dev.padhelper.fastcts.BarService";
    static final String SHORT_SERVICE = "dev.padhelper.fastcts/.BarService";
    static final String OPTION = "boot_recovery";
    static final String TEMP_OPTION = "boot_watch_opt_in";
    static final String APPROVED = "accessibility_approved";
    private static final String TAG = "PadBoot";
    private static final long WINDOW_MS = 30_000;
    private static final long RETRY_MS = 1000, BIND_GRACE_MS = 8000, REBIND_GAP_MS = 250;
    private static final String WATCH_BOOT = "watch_boot", WATCH_END = "watch_end", ATTEMPTS = "watch_attempts";
    /** 0 = unused, positive = waiting to restore our own removal, -1 = already tried. */
    private static final String REBIND_AT = "watch_rebind_at";
    /** Device: OplusRiskAccessibilityController disables sideloaded services once per boot (USER_UNLOCKED + 1s). A restore
     *  that lands before that check is undone, so a second attempt restores after it. */
    static final int RESTORE_ATTEMPTS = 2;
    private static BroadcastReceiver unlockReceiver;
    private static Watch watch;

    static boolean containsOwn(String services) {
        if (services == null) return false;
        for (String entry : services.split(":"))
            if (SERVICE.equals(entry) || SHORT_SERVICE.equals(entry)) return true;
        return false;
    }

    static String withOwn(String services) {
        if (containsOwn(services)) return services;
        if (services == null || services.isEmpty()) return SERVICE;
        return services + (services.endsWith(":") ? "" : ":") + SERVICE;
    }

    /** The list without this service (experimental overlay mode); unchanged when it was not in it. */
    static String withoutOwn(String services) {
        if (!containsOwn(services)) return services;
        StringBuilder kept = new StringBuilder();
        for (String entry : services.split(":"))
            if (!entry.isEmpty() && !SERVICE.equals(entry) && !SHORT_SERVICE.equals(entry))
                kept.append(kept.length() == 0 ? "" : ":").append(entry);
        return kept.toString();
    }

    static boolean permitted(Context context) {
        return context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS)
            == PackageManager.PERMISSION_GRANTED;
    }

    private static SharedPreferences bar(Context context) {
        return context.getSharedPreferences("bar", Context.MODE_PRIVATE);
    }

    private static SharedPreferences boot(Context context) {
        return context.createDeviceProtectedStorageContext().getSharedPreferences("boot", Context.MODE_PRIVATE);
    }

    static boolean wanted(Context context) {
        SharedPreferences preferences = bar(context);
        return preferences.getBoolean(TEMP_OPTION, preferences.getBoolean(OPTION, true));
    }

    static boolean active(Context context) { return wanted(context) && permitted(context); }

    static void setActive(Context context, boolean active) {
        bar(context).edit().putBoolean(OPTION, active).remove(TEMP_OPTION).apply();
        serviceChanged(); // Turning recovery off must leave independent connection alerts working.
    }

    private static boolean watchWanted(Context context) {
        return !BarService.overlayMode(context) && (BarService.enabled(context) || BarService.logsWanted(context))
            && bar(context).getBoolean(APPROVED, false)
            && (wanted(context) || Alerts.wanted(context, Alerts.ACCESSIBILITY));
    }

    /**
     * ColorOS "자동 실행" off blocks this app's boot broadcasts (device: no LOCKED_BOOT_COMPLETED capture that boot), so
     * a captured boot count behind the current one means auto-start was blocked. Unknown after an install or update
     * made since this boot, when no boot broadcast could have arrived yet.
     */
    static boolean autoStartMissed(int currentBoot, int capturedBoot, long installedAt, long bootedAt) {
        return currentBoot >= 0 && capturedBoot != currentBoot && installedAt < bootedAt;
    }

    static int capturedBoot(Context context) {
        return boot(context).getInt("count", -2);
    }

    private static int bootCount(Context context) {
        return Settings.Global.getInt(context.getContentResolver(), Settings.Global.BOOT_COUNT, -1);
    }

    static void lockedBoot(Context context) {
        Context app = context.getApplicationContext();
        boot(app).edit().putInt("count", bootCount(app)).apply();
        if (isUserUnlocked(app)) {
            unlockedBoot(app);
            return;
        }
        if (unlockReceiver != null) return;
        unlockReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context ignored, Intent intent) { unlockedBoot(app); }
        };
        try {
            IntentFilter filter = new IntentFilter(Intent.ACTION_USER_UNLOCKED);
            if (Build.VERSION.SDK_INT >= 33) app.registerReceiver(unlockReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
            else app.registerReceiver(unlockReceiver, filter);
        } catch (RuntimeException error) {
            unlockReceiver = null; // BOOT_COMPLETED can still start the check.
            Log.w(TAG, "Unable to listen for user unlock", error);
        }
    }

    private static boolean isUserUnlocked(Context context) {
        return context.getSystemService(UserManager.class).isUserUnlocked();
    }

    static void unlockedBoot(Context context) {
        if (!isUserUnlocked(context)) return;
        Context app = context.getApplicationContext();
        // Device: voice_interaction_service is not Google after a reboot (system logs no available service that early), so the
        // first press bound Google cold and failed. Rebinding it here has Google ready before the first press.
        VoiceRepair.resync(app);
        if (unlockReceiver != null) {
            app.unregisterReceiver(unlockReceiver);
            unlockReceiver = null;
        }
        openWatch(app, true);
    }

    /** A foreground launch or the boot recovery job can continue a window already started this boot. */
    static void resume(Context context) {
        if (isUserUnlocked(context)) openWatch(context.getApplicationContext(), false);
    }

    private static void openWatch(Context app, boolean bootEvent) {
        if (watch != null) return;
        int count = bootCount(app);
        if (count < 0) return;
        SharedPreferences state = boot(app);
        if (state.getInt(WATCH_BOOT, -1) != count) {
            if (!bootEvent) return;
            long end = watchWanted(app) ? SystemClock.elapsedRealtime() + WINDOW_MS : 0;
            if (!state.edit().putInt(WATCH_BOOT, count).putLong(WATCH_END, end).remove(ATTEMPTS).remove(REBIND_AT).commit()) {
                Log.w(TAG, "Unable to record boot check");
                return;
            }
            if (end > 0) Alerts.scheduleBootRecoveryCheck(app, RETRY_MS);
        }
        long end = state.getLong(WATCH_END, 0);
        if (end == 0) return;
        watch = new Watch(app, state, end);
        try {
            watch.start();
        } catch (RuntimeException error) {
            if (watch != null) watch.close("error", false);
            Log.w(TAG, "Accessibility watch unavailable", error);
        }
    }

    static void serviceChanged() {
        if (watch != null) watch.check("service");
    }

    static void stop(Context context) {
        if (watch != null) watch.close("disabled", true);
        else if (isUserUnlocked(context)) boot(context).edit().remove(WATCH_END).remove(REBIND_AT).apply();
        Alerts.accessibilityRestored(context);
    }

    private static boolean restore(Context app) {
        if (!permitted(app)) {
            Log.i(TAG, "Accessibility restore skipped: secure-settings permission missing");
            return false;
        }
        try {
            var resolver = app.getContentResolver();
            String current = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (!containsOwn(current) && !Settings.Secure.putString(resolver,
                    Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, withOwn(current))) return false;
            return Settings.Secure.getInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1
                || Settings.Secure.putInt(resolver, Settings.Secure.ACCESSIBILITY_ENABLED, 1);
        } catch (RuntimeException refused) {
            Log.w(TAG, "Accessibility restore permission unavailable", refused);
            return false;
        }
    }

    private static final class Watch {
        private final Context app;
        private final SharedPreferences state;
        private final long end;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final Runnable tick = () -> check("timer");
        private final ContentObserver observer = new ContentObserver(handler) {
            @Override public void onChange(boolean selfChange) { check("settings"); }
        };
        private long unboundSince = -1, retryAt;
        private int notified;
        private String lastState;

        Watch(Context app, SharedPreferences state, long end) { this.app = app; this.state = state; this.end = end; }

        void start() {
            for (String key : new String[]{Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, Settings.Secure.ACCESSIBILITY_ENABLED}) {
                app.getContentResolver().registerContentObserver(Settings.Secure.getUriFor(key), false, observer);
            }
            check("start");
        }

        void check(String event) {
            if (watch != this) return;
            try {
                long now = SystemClock.elapsedRealtime();
                long rebindAt = state.getLong(REBIND_AT, 0);
                int attempts = state.getInt(ATTEMPTS, 0);
                if (rebindAt > 0 && !BarService.overlayMode(app)) {
                    // Complete our own removal even if the window elapsed while this process was gone.
                    if (now < rebindAt) { schedule(rebindAt, now); return; }
                    boolean restored = (BarService.accessibilityRegistered(app) && BarService.accessibilityBound()) || restore(app);
                    if (!restored && attempts < RESTORE_ATTEMPTS && now + RETRY_MS < end
                            && state.edit().putInt(ATTEMPTS, attempts + 1).putLong(REBIND_AT, now + RETRY_MS).commit()) {
                        schedule(now + RETRY_MS, now);
                        return;
                    }
                    state.edit().putLong(REBIND_AT, -1).commit();
                    if (!restored && !BarService.accessibilityRegistered(app)) notifyMissing(false);
                }
                if (!watchWanted(app)) {
                    close("disabled", true);
                    Alerts.accessibilityRestored(app);
                    return;
                }
                boolean registered = BarService.accessibilityRegistered(app);
                boolean enabled = Settings.Secure.getInt(app.getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 0) == 1;
                boolean bound = BarService.accessibilityBound();
                String status = "registered=" + registered + " master=" + enabled + " bound=" + bound
                    + " logsWanted=" + BarService.logsWanted(app) + " logState=" + BarService.logState();
                if (now >= end || !status.equals(lastState)) {
                    Log.i(TAG, "Accessibility watch " + event + ": " + status);
                    lastState = status;
                }
                if (now >= end) {
                    if (!registered || !bound) notifyMissing(registered);
                    close("deadline", true);
                    return;
                }
                if (bound || !registered) unboundSince = -1;
                else if (unboundSince < 0) unboundSince = now;
                if (bound && registered) notified = 0;
                boolean canRestore = active(app) && attempts < RESTORE_ATTEMPTS;
                if (canRestore && retryAt > now) { schedule(retryAt, now); return; }
                boolean retry = retryAt != 0;
                retryAt = 0;
                if (canRestore && (!registered || (retry && !enabled && !bound)) && recordAttempt(attempts)) {
                    boolean submitted = restore(app);
                    Log.i(TAG, "Accessibility restore " + (attempts + 1) + "/" + RESTORE_ATTEMPTS + " submitted=" + submitted);
                    if (!submitted && attempts + 1 < RESTORE_ATTEMPTS) retryAt = Math.min(now + RETRY_MS, end);
                    if (!submitted && retryAt == 0 && !BarService.accessibilityRegistered(app)) notifyMissing(false);
                    schedule(submitted ? now + BIND_GRACE_MS : retryAt == 0 ? end : retryAt, now);
                    return;
                }
                if (canRestore && registered && !bound && rebindAt == 0) {
                    long when = unboundSince + BIND_GRACE_MS;
                    if (Math.max(now, when) + REBIND_GAP_MS + RETRY_MS < end) {
                        if (now < when) { schedule(when, now); return; }
                        if (rebind(now, attempts)) return;
                    }
                }
                if (!registered) notifyMissing(false);
                schedule(end, now);
            } catch (RuntimeException error) {
                Log.w(TAG, "Unable to check accessibility", error);
                close("error", false);
            }
        }

        private void schedule(long at, long now) {
            handler.removeCallbacks(tick);
            handler.postDelayed(tick, Math.max(0, Math.min(at, end) - now));
        }

        private boolean recordAttempt(int attempts) {
            return state.edit().putInt(ATTEMPTS, attempts + 1).commit();
        }

        private boolean rebind(long now, int attempts) {
            var resolver = app.getContentResolver();
            String current = Settings.Secure.getString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            if (!containsOwn(current) || BarService.accessibilityBound()) return false;
            long restoreAt = now + REBIND_GAP_MS;
            if (!Alerts.scheduleBootRecoveryCheck(app, RETRY_MS) || !state.edit().putInt(ATTEMPTS, attempts + 1)
                    .putLong(REBIND_AT, restoreAt).commit()) return false;
            schedule(restoreAt, now);
            // The journal and resume job exist before changing the list. Keep all other services intact.
            try { Settings.Secure.putString(resolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, withoutOwn(current)); }
            catch (RuntimeException error) { Log.w(TAG, "Accessibility rebind removal unavailable", error); }
            return true;
        }

        private void notifyMissing(boolean registered) {
            int notice = registered ? 2 : 1;
            if (notified == notice) return;
            notified = notice;
            Alerts.accessibilityMissing(app);
        }

        void close(String reason, boolean complete) {
            if (watch != this) return;
            watch = null;
            handler.removeCallbacksAndMessages(null);
            if (complete) state.edit().remove(WATCH_END).remove(REBIND_AT).commit();
            app.getContentResolver().unregisterContentObserver(observer);
            Log.i(TAG, "Accessibility watch closed: " + reason);
        }
    }
}
