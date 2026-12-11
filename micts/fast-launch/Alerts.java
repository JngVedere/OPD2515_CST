package dev.padhelper.fastcts;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;

/**
 * Device-log access, accessibility connection/recovery, and update notifications. The recovery and log notices can also
 * be posted as Live Updates when the user opts in.
 * The update check is a periodic system job (24 h), scheduled only while that alert is on, and guarded so it runs at most
 * once per StatusPolicy.UPDATE_INTERVAL. Device (ColorOS 17): an unlock broadcast to the service was skipped
 * ("oplus skip sp"), so it could not carry the check.
 */
final class Alerts {
    static final String LOG = "alert_log", UPDATE = "alert_update", ACCESSIBILITY = "alert_accessibility";
    /**
     * Opt-in: show the log and boot accessibility notices as Live Updates in the ColorOS camera capsule.
     * Device (ColorOS 17): promotion also needs the per-app "라이브 알림에 라이브 업데이트 표시" switch, off by default
     * (canPostPromotedNotifications false until the user turns it on). Android promotes only ongoing notices, so the
     * notice is ongoing only while it can actually be promoted; it is cancelled when the affected feature reconnects.
     */
    static final String ISLAND = "alert_island";
    private static final String CHECKED_AT = "update_checked_at", NOTIFIED_CODE = "update_notified_code";
    private static final String ACCESSIBILITY_NOTICE = "accessibility_notice_state";
    private static final long ACCESSIBILITY_GRACE_MS = 3_000;
    private static final int ACCESSIBILITY_WATCH_JOB = 2, ACCESSIBILITY_UPDATE_JOB = 3;
    private static final int BOOT_RECOVERY_JOB = 4;
    static final int LOG_MISSING = 2, NEW_VERSION = 3, TEST = 4, BOOT_ACCESS = 5;
    private static final long TEST_MS = 10_000;
    /** Set when an update notification went out; the settings screen shows its update banner once on the next open. */
    private static final String PENDING = "update_pending";

    private Alerts() {}

    private static SharedPreferences prefs(Context context) { return context.getSharedPreferences("bar", Context.MODE_PRIVATE); }

    // All four alerts default on; the settings switches appear off while their system permission is missing.
    static boolean wanted(Context context, String key) { return prefs(context).getBoolean(key, true); }

    /**
     * Device-log access missing: posted only when the user turned this notification on. approve: the tap opens the same
     * internal bridge as the settings button, so Android's own confirmation appears directly (the user still answers it).
     * Without the ADB grant a confirmation cannot help, so the tap opens settings instead.
     */
    static void logMissing(Context context, boolean approve, String title, String text) {
        if (!wanted(context, LOG)) return;
        post(context, LOG_MISSING, "log", "기기 로그 권한", title, text, wanted(context, ISLAND), approve
            ? new Intent(context, LogAccessActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION)
            : settings(context));
    }

    // Settings with no extras: that exported screen ignores intent extras by design.
    private static Intent settings(Context context) {
        return new Intent(context, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
    }

    static void logRestored(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(LOG_MISSING);
    }

    static void accessibilityMissing(Context context) {
        if (!wanted(context, ACCESSIBILITY)) return;
        boolean registered = accessibilityRegistered(context);
        int state = registered ? 2 : 1;
        if (prefs(context).getInt(ACCESSIBILITY_NOTICE, 0) == state) return;
        if (post(context, BOOT_ACCESS, "boot_accessibility", "접근성 연결",
                registered ? "OpdCTS 접근성을 사용할 수 없습니다" : "접근성을 다시 연결해주세요",
                registered ? "설정은 켜져 있지만 서비스가 연결되지 않았습니다. OpdCTS 접근성을 껐다가 다시 켜주세요."
                    : "눌러서 다운로드한 앱 → OpdCTS를 확인해주세요.",
                wanted(context, ISLAND), new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), "접근성 복구", 0))
            prefs(context).edit().putInt(ACCESSIBILITY_NOTICE, state).apply();
    }

    private static boolean accessibilityRegistered(Context context) {
        try { return BarService.accessibilityRegistered(context); }
        catch (RuntimeException unreadable) { return false; }
    }

    private static boolean watchAccessibility(Context context) {
        return wanted(context, ACCESSIBILITY) && !BarService.overlayMode(context)
            && (accessibilityRegistered(context) || (prefs(context).getBoolean(BootRecovery.APPROVED, false)
                && (BarService.enabled(context) || BarService.logsWanted(context))));
    }

    private static void checkAccessibilityNow(Context context) {
        if (BarService.accessibilityBound() || !watchAccessibility(context)) {
            if (prefs(context).contains(ACCESSIBILITY_NOTICE)) accessibilityRestored(context);
        } else accessibilityMissing(context);
    }

    private static final Handler accessibilityHandler = new Handler(Looper.getMainLooper());
    private static Runnable accessibilityCheck;

    /** Let a brief system rebind finish before announcing a lost connection. */
    static void checkAccessibilitySoon(Context context) {
        if (!watchAccessibility(context)) {
            if (accessibilityCheck != null || prefs(context).contains(ACCESSIBILITY_NOTICE)) accessibilityRestored(context);
            return;
        }
        if (accessibilityCheck != null || BarService.accessibilityBound()) return;
        Context app = context.getApplicationContext();
        accessibilityCheck = () -> {
            accessibilityCheck = null;
            checkAccessibilityNow(app);
        };
        accessibilityHandler.postDelayed(accessibilityCheck, ACCESSIBILITY_GRACE_MS);
    }

    static void accessibilityRestored(Context context) {
        if (accessibilityCheck != null) accessibilityHandler.removeCallbacks(accessibilityCheck);
        accessibilityCheck = null;
        if (prefs(context).contains(ACCESSIBILITY_NOTICE)) prefs(context).edit().remove(ACCESSIBILITY_NOTICE).apply();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager != null) manager.cancel(BOOT_ACCESS);
    }

    /** Same-boot fallback if the process disappears during the recovery window. */
    static boolean scheduleBootRecoveryCheck(Context context, long delay) {
        try {
            JobScheduler jobs = context.getSystemService(JobScheduler.class);
            return jobs != null && jobs.schedule(new JobInfo.Builder(BOOT_RECOVERY_JOB,
                new ComponentName(context, AccessibilityJob.class)).setMinimumLatency(delay)
                .setOverrideDeadline(delay + 2000).build()) == JobScheduler.RESULT_SUCCESS;
        } catch (RuntimeException unavailable) {
            Log.w("PadAlerts", "boot recovery job unavailable", unavailable);
            return false;
        }
    }

    /** The system can run this check even if the process vanished without an onUnbind callback. */
    static void scheduleAccessibilityCheck(Context context, boolean updated) {
        try {
            if (!context.getSystemService(android.os.UserManager.class).isUserUnlocked()) return;
            JobScheduler jobs = context.getSystemService(JobScheduler.class);
            if (jobs == null) return;
            if (!watchAccessibility(context)) {
                jobs.cancel(ACCESSIBILITY_WATCH_JOB);
                jobs.cancel(ACCESSIBILITY_UPDATE_JOB);
                return;
            }
            ComponentName service = new ComponentName(context, AccessibilityJob.class);
            if (jobs.getPendingJob(ACCESSIBILITY_WATCH_JOB) == null) {
                jobs.schedule(new JobInfo.Builder(ACCESSIBILITY_WATCH_JOB, service)
                    .setPeriodic(JobInfo.getMinPeriodMillis()).setPersisted(true).build());
            }
            if (updated) {
                jobs.schedule(new JobInfo.Builder(ACCESSIBILITY_UPDATE_JOB, service)
                    .setOverrideDeadline(20_000).build());
            }
        } catch (RuntimeException unavailable) {
            Log.w("PadAlerts", "accessibility job unavailable", unavailable);
        }
    }

    public static final class AccessibilityJob extends JobService {
        private final Handler main = new Handler(Looper.getMainLooper());
        private final android.util.SparseArray<Runnable> pending = new android.util.SparseArray<>();

        @Override public boolean onStartJob(JobParameters params) {
            if (params.getJobId() == BOOT_RECOVERY_JOB) {
                BootRecovery.resume(this);
                return false;
            }
            if (!getSystemService(android.os.UserManager.class).isUserUnlocked()) return false;
            if (BarService.accessibilityBound() || !watchAccessibility(this)) {
                checkAccessibilityNow(this);
                if (!watchAccessibility(this)) scheduleAccessibilityCheck(this, false);
                return false;
            }
            int id = params.getJobId();
            Runnable check = () -> {
                pending.remove(id);
                checkAccessibilityNow(this);
                jobFinished(params, false);
            };
            pending.put(id, check);
            main.postDelayed(check, ACCESSIBILITY_GRACE_MS);
            return true;
        }

        @Override public boolean onStopJob(JobParameters params) {
            int id = params.getJobId();
            Runnable check = pending.get(id);
            if (check != null) main.removeCallbacks(check);
            pending.remove(id);
            return false;
        }
    }

    private static final int UPDATE_JOB = 1;

    /**
     * Update alert on: a persisted 24 h job. Off: the job is cancelled. Kept if already scheduled. No network constraint:
     * that needs ACCESS_NETWORK_STATE (device: the schedule call threw without it); an offline run just waits 24 h.
     * Never throws: this runs while the accessibility service connects, where an exception would take the service down.
     */
    static void scheduleUpdateCheck(Context context) {
        try {
            JobScheduler jobs = context.getSystemService(JobScheduler.class);
            if (jobs == null) return;
            if (!wanted(context, UPDATE)) { jobs.cancel(UPDATE_JOB); return; }
            if (jobs.getPendingJob(UPDATE_JOB) != null) return; // rescheduling would restart the 24 h period
            jobs.schedule(new JobInfo.Builder(UPDATE_JOB, new ComponentName(context, UpdateJob.class))
                .setPeriodic(StatusPolicy.UPDATE_INTERVAL).setPersisted(true).build());
        } catch (RuntimeException unavailable) {
            Log.w("PadAlerts", "update job unavailable: " + unavailable.getClass().getSimpleName());
        }
    }

    /** The scheduled check. Not exported; only the system's job scheduler (BIND_JOB_SERVICE) binds it. */
    public static final class UpdateJob extends JobService {
        @Override public boolean onStartJob(JobParameters params) {
            maybeCheckUpdate(this, getSharedPreferences("bar", MODE_PRIVATE).getBoolean(SetupActivity.UPDATE_BETA, false),
                () -> jobFinished(params, false));
            return true;
        }
        @Override public boolean onStopJob(JobParameters params) { return false; }
    }

    /** One check per 24 h, recorded before the request so a failure also waits a full interval. done runs when finished. */
    static void maybeCheckUpdate(Context context, boolean includeBeta, Runnable done) {
        SharedPreferences bar = prefs(context);
        long now = System.currentTimeMillis();
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (!wanted(context, UPDATE) || manager == null || !manager.areNotificationsEnabled()
                || !StatusPolicy.updateCheckDue(now, bar.getLong(CHECKED_AT, 0))) { done.run(); return; }
        Log.i("PadAlerts", "update check (24 h)");
        bar.edit().putLong(CHECKED_AT, now).apply();
        Context app = context.getApplicationContext();
        try {
            new Thread(() -> {
                try {
                    AppUpdate.Release release = AppUpdate.check(app, includeBeta);
                    // One notification per version: the same release is never announced twice.
                    if (release == null || release.code == prefs(app).getLong(NOTIFIED_CODE, -1)) return;
                    prefs(app).edit().putLong(NOTIFIED_CODE, release.code).putBoolean(PENDING, true).apply();
                    post(app, NEW_VERSION, "update", "업데이트",
                        (release.beta ? "새 베타 업데이트 · " : "새로운 업데이트 · ") + release.version,
                        "눌러서 설정 화면에서 설치할 수 있습니다.", false, settings(app));
                } catch (Exception failed) {
                    Log.i("PadAlerts", "update check failed: " + failed.getClass().getSimpleName());
                } finally { done.run(); }
            }, "PadUpdateCheck").start();
        } catch (RuntimeException | OutOfMemoryError unavailable) { done.run(); }
    }

    /** Settings screen open: true once after an update notification (the screen then checks and shows its banner). */
    static boolean takePendingUpdate(Context context) {
        if (!prefs(context).getBoolean(PENDING, false)) return false;
        prefs(context).edit().remove(PENDING).apply();
        return true;
    }

    /** Whether a Live Update from this app can reach the capsule now (Android 16+, per-app switch on). */
    static boolean islandAllowed(Context context) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        return Build.VERSION.SDK_INT >= 36 && manager != null && manager.canPostPromotedNotifications();
    }

    private static void post(Context context, int id, String channel, String channelName, String title, String text,
            boolean island, Intent open) {
        post(context, id, channel, channelName, title, text, island, open, "로그 승인", 0);
    }

    /** Settings button demo: the log notice's capsule form with test text; it removes itself after TEST_MS. */
    static void test(Context context) {
        post(context, TEST, "log", "기기 로그 권한", "카메라 섬 테스트 알림", "OpdCTS의 알림이 여기에 뜹니다. 10초 뒤 사라집니다.",
            true, settings(context), "테스트", TEST_MS);
    }

    /** chip: the capsule's short text. timeout > 0: the system removes the notice after that many ms. */
    private static boolean post(Context context, int id, String channel, String channelName, String title, String text,
            boolean island, Intent open, String chip, long timeout) {
        NotificationManager manager = context.getSystemService(NotificationManager.class);
        if (manager == null || !manager.areNotificationsEnabled()) return false;
        manager.createNotificationChannel(new NotificationChannel(channel, channelName, NotificationManager.IMPORTANCE_DEFAULT));
        NotificationChannel activeChannel = manager.getNotificationChannel(channel);
        if (activeChannel != null && activeChannel.getImportance() == NotificationManager.IMPORTANCE_NONE) return false;
        PendingIntent tap = PendingIntent.getActivity(context, id, open, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        int icon = context.getResources().getIdentifier("ic_tile_assistant", "drawable", context.getPackageName()); // no R class in this build
        Notification.Builder builder = new Notification.Builder(context, channel)
            .setSmallIcon(icon != 0 ? icon : android.R.drawable.stat_notify_error).setContentTitle(title).setContentText(text)
            .setContentIntent(tap).setAutoCancel(true);
        // Live Update (device-verified recipe): big text, ongoing, promotion request; the capsule shows the short text.
        boolean live = island && islandAllowed(context);
        if (live) builder.setStyle(new Notification.BigTextStyle().bigText(text)).setOngoing(live).setOnlyAlertOnce(true)
            .setRequestPromotedOngoing(true).setShortCriticalText(chip);
        if (timeout > 0) builder.setTimeoutAfter(timeout);
        manager.notify(id, builder.build());
        return true;
    }
}
