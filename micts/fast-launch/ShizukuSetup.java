package dev.padhelper.fastcts;

import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.SynchronousQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import rikka.shizuku.Shizuku;

/**
 * 설정 → 연동 → Shizuku 연동 (also the first-run chooser): the same device setup as scripts/adb_setup.ps1, run on the tablet through
 * Shizuku (shell over wireless debugging) instead of a PC. Every step is one shell line the user's own Shizuku grant allows.
 */
final class ShizukuSetup {
    static final String PACKAGE = "moe.shizuku.privileged.api";
    static final int PERMISSION_REQUEST = 7301;
    static final String GOOGLE = "com.google.android.googlequicksearchbox";
    private static final String PKG = "dev.padhelper.fastcts";
    private static final String AUTO_REVOKE_OP = "AUTO_REVOKE_PERMISSIONS_IF_UNUSED";
    private static final AtomicBoolean AUTO_REVOKE_WATCHING = new AtomicBoolean();
    private static final AtomicBoolean AUTO_REVOKE_RUNNING = new AtomicBoolean();

    private ShizukuSetup() {}

    /** Dedicated process group: stop can also end a foreground pipeline, without touching other shell sessions. */
    static Process startShell(String command) throws Exception {
        if (!granted()) throw new SecurityException("Shizuku 연결과 권한이 필요합니다.");
        return newProcess(new String[]{"setsid", "sh", "-c",
            "printf '%s\\n' \"$$\"; exec sh -c \"$1\" 2>&1", "opdcts-shell", command});
    }

    static void stopShell(Process process, int group) {
        if (group > 1 && granted()) try {
            Process kill = newProcess(new String[]{"kill", "-KILL", "--", "-" + group});
            if (kill instanceof rikka.shizuku.ShizukuRemoteProcess remote)
                remote.waitForTimeout(2, java.util.concurrent.TimeUnit.SECONDS);
            kill.destroy();
        } catch (Exception | LinkageError unavailable) { /* The direct process is still ended below. */ }
        try { process.destroy(); } catch (RuntimeException | LinkageError unavailable) { }
        try { process.getOutputStream().close(); } catch (Exception | LinkageError unavailable) { }
        try { process.getInputStream().close(); } catch (Exception | LinkageError unavailable) { }
        try { process.getErrorStream().close(); } catch (Exception | LinkageError unavailable) { }
    }

    static boolean adbEnabled(Context context) {
        try { return Settings.Global.getInt(context.getContentResolver(), Settings.Global.ADB_ENABLED, 0) == 1; }
        catch (RuntimeException unreadable) { return false; }
    }

    static boolean installed(Context context) { return installed(context, PACKAGE); }

    /** Needs the package in the manifest's queries (Shizuku and Google are listed). */
    static boolean installed(Context context, String packageName) {
        try { context.getPackageManager().getPackageInfo(packageName, 0); return true; }
        catch (PackageManager.NameNotFoundException missing) { return false; }
    }

    static boolean running() {
        try { return Shizuku.pingBinder(); } catch (RuntimeException | LinkageError unavailable) { return false; }
    }

    static boolean granted() {
        try { return running() && !Shizuku.isPreV11() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED; }
        catch (RuntimeException | LinkageError unavailable) { return false; }
    }

    /** Open only this app's overlay switch through shell; the user still grants the permission on that screen. */
    static boolean openOverlayPermission() {
        if (!granted()) return false;
        Process process = null;
        try {
            process = newProcess(new String[]{"am", "start", "--user", String.valueOf(android.os.Process.myUid() / 100_000),
                "-W", "-a", "android.settings.MANAGE_APP_OVERLAY_PERMISSION", "-d", "package:" + PKG,
                "-p", "com.android.settings"});
            if (!(process instanceof rikka.shizuku.ShizukuRemoteProcess remote)
                    || !remote.waitForTimeout(4, java.util.concurrent.TimeUnit.SECONDS)) return false;
            try (InputStream stream = process.getInputStream()) {
                return process.exitValue() == 0 && read(stream).contains("Status: ok");
            }
        } catch (Exception | LinkageError unavailable) {
            android.util.Log.w("PadOverlaySettings", "Direct overlay permission page unavailable", unavailable);
            return false;
        }
        finally {
            if (process != null) try { process.destroy(); } catch (RuntimeException | LinkageError unavailable) { }
        }
    }

    private static final String INTERCEPT_PROP = "persist.sys.permission.enable";

    /**
     * ColorOS 'Disable system optimization' is on (OplusPermissionInterceptPolicy writes this property: false = no
     * interception). Read directly first: switching it off can block Shizuku even while its binder and grant remain.
     */
    static boolean systemOptimizationDisabled() { return Boolean.TRUE.equals(systemOptimizationState()); }

    /** true = 'Disable system optimization' on, false = off, null = unreadable (no Shizuku and the property hidden). */
    static Boolean systemOptimizationState() {
        String value = "";
        try {
            value = String.valueOf(Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, INTERCEPT_PROP));
        } catch (ReflectiveOperationException | RuntimeException | LinkageError unreadable) { }
        Boolean direct = optimizationState(value);
        if (direct != null || !granted()) return direct;
        return optimizationState(output("getprop " + INTERCEPT_PROP));
    }

    private static Boolean optimizationState(String value) {
        return "false".equals(value) ? Boolean.TRUE : "true".equals(value) ? Boolean.FALSE : null;
    }

    /** One shell line's output (trimmed), or "" when it could not run. */
    static String output(String command) {
        try {
            Process process = newProcess(new String[]{"sh", "-c", command});
            String text = read(process.getInputStream()).trim();
            process.waitFor();
            return text;
        } catch (Exception | LinkageError unavailable) { return ""; }
    }

    /** Fixed-argument system commands; callers can distinguish a failed read from an empty result. */
    static String checkedOutput(String... command) throws IOException {
        if (!granted()) throw new IOException("Shizuku 연결과 권한이 필요합니다.");
        Process process = null;
        try {
            process = newProcess(command);
            String result;
            try (InputStream stream = process.getInputStream()) { result = read(stream).trim(); }
            if (process.waitFor() != 0) throw new IOException("시스템 명령을 실행하지 못했습니다.");
            return result;
        } catch (IOException failure) { throw failure; }
        catch (Exception | LinkageError unavailable) {
            throw new IOException("Shizuku 명령 실행 상태를 확인하지 못했습니다.", unavailable);
        } finally {
            if (process != null) try { process.destroy(); } catch (RuntimeException | LinkageError ignored) { }
        }
    }

    /** Timed commands, hung ones included: past this many a new command fails at once instead of piling up threads. */
    private static final ThreadPoolExecutor TIMED = new ThreadPoolExecutor(0, 4, 10, TimeUnit.SECONDS,
        new SynchronousQueue<>(), task -> {
            Thread thread = new Thread(task, "ShizukuTimed");
            thread.setDaemon(true);
            return thread;
        });

    /** The caller must stop issuing commands for this package when the command's outcome is uncertain. */
    static final class TimedCommandUnavailable extends IOException {
        TimedCommandUnavailable(String message, Throwable cause) { super(message, cause); }
    }

    /** Fixed-argument command with a caller-side deadline covering the remote start and exit. */
    static void runTimed(long millis, String... command) throws IOException {
        String[] shell = new String[command.length + 4];
        shell[0] = "/system/bin/sh";
        shell[1] = "-c";
        shell[2] = "exec \"$@\" >/dev/null 2>&1";
        shell[3] = "opdcts-pm";
        System.arraycopy(command, 0, shell, 4, command.length);
        AtomicReference<Process> started = new AtomicReference<>();
        AtomicBoolean abandoned = new AtomicBoolean();
        Future<Integer> exit;
        try {
            exit = TIMED.submit(() -> {
                if (!granted()) throw new TimedCommandUnavailable("Shizuku 연결과 권한이 필요합니다.", null);
                Process process = newProcess(shell);
                started.set(process);
                try {
                    if (abandoned.get()) throw new IOException("시스템 명령이 취소되었습니다.");
                    return process.waitFor();
                } finally { release(process); }
            });
        } catch (RejectedExecutionException busy) {
            throw new TimedCommandUnavailable("이전 시스템 명령이 아직 끝나지 않았습니다.", busy);
        }
        try {
            if (exit.get(millis, TimeUnit.MILLISECONDS) != 0) throw new IOException("시스템 명령을 실행하지 못했습니다.");
        } catch (TimeoutException late) {
            abandon(exit, started, abandoned);
            throw new TimedCommandUnavailable("시스템 명령이 제한 시간 안에 끝나지 않았습니다.", late);
        } catch (InterruptedException interrupted) {
            abandon(exit, started, abandoned);
            Thread.currentThread().interrupt();
            throw new TimedCommandUnavailable("시스템 명령이 중단되었습니다.", interrupted);
        } catch (ExecutionException failed) {
            if (failed.getCause() instanceof IOException io) throw io;
            throw new IOException("Shizuku 명령 실행 상태를 확인하지 못했습니다.", failed.getCause());
        }
    }

    /** Either the worker sees abandoned after starting, or this sees the started process: one of them releases it. */
    private static void abandon(Future<?> exit, AtomicReference<Process> started, AtomicBoolean abandoned) {
        abandoned.set(true);
        exit.cancel(true);
        Process process = started.get();
        if (process == null) return;
        try { TIMED.execute(() -> release(process)); }
        catch (RejectedExecutionException busy) { /* bounded: the worker still releases it if its call returns */ }
    }

    private static void release(Process process) {
        try { process.destroy(); } catch (RuntimeException | LinkageError ignored) { }
    }

    /** One setup stage: a label for the progress line and its shell lines (run in order, failures collected). */
    record Stage(String label, String[] commands) {}

    /** A saved off/default choice is still an existing user's choice. UI-only preferences are not setup history. */
    static boolean firstSetup(java.util.Map<String, ?> saved) {
        for (String key : new String[]{"enabled", BarService.MODE, BarService.POWER, BootRecovery.OPTION,
                BootRecovery.TEMP_OPTION, BootRecovery.APPROVED, MainActivity.TARGET_COMPONENT})
            if (saved.containsKey(key)) return false;
        return true;
    }

    /** True when Android's "미사용 시 앱 활동 일시중지" (auto-revoke) is disabled for this app. */
    static boolean autoRevokeExempt(Context context) {
        try { return context.getPackageManager().isAutoRevokeWhitelisted(); }
        catch (RuntimeException unavailable) { return false; }
    }

    static String autoRevokeCommand(int user) {
        return "cmd appops set --user " + user + " " + PKG + " " + AUTO_REVOKE_OP + " ignore";
    }

    /** Registers once per process so existing users get auto-revoke disabled as soon as Shizuku connects. */
    static void watchAutoRevoke(Context context) {
        Context app = context.getApplicationContext();
        if (!AUTO_REVOKE_WATCHING.compareAndSet(false, true)) {
            ensureAutoRevokeExempt(app);
            return;
        }
        try { Shizuku.addBinderReceivedListenerSticky(() -> ensureAutoRevokeExempt(app)); }
        catch (RuntimeException | LinkageError unavailable) { AUTO_REVOKE_WATCHING.set(false); }
    }

    /** For existing users with auto-revoke still on, disables it once via Shizuku without user intervention. */
    static void ensureAutoRevokeExempt(Context context) {
        Context app = context.getApplicationContext();
        if (autoRevokeExempt(app) || !granted()) return;
        if (!AUTO_REVOKE_RUNNING.compareAndSet(false, true)) return;
        Thread worker = new Thread(() -> {
            try {
                if (autoRevokeExempt(app) || !granted()) return;
                String user = String.valueOf(android.os.Process.myUid() / 100_000);
                runTimed(4000, "cmd", "appops", "set", "--user", user, PKG, AUTO_REVOKE_OP, "ignore");
                android.util.Log.i("PadShizuku", "auto-revoke exempt applied=" + autoRevokeExempt(app));
            } catch (IOException | RuntimeException | LinkageError failure) {
                android.util.Log.w("PadShizuku", "auto-revoke exempt unavailable: " + failure.getClass().getSimpleName());
            } finally {
                AUTO_REVOKE_RUNNING.set(false);
            }
        }, "PadAutoRevoke");
        worker.setDaemon(true);
        worker.start();
    }

    static Stage[] stages() {
        int user = android.os.Process.myUid() / 100_000; // UserHandle.PER_USER_RANGE
        String u = " --user " + user + " ";
        return new Stage[]{
            new Stage("Google 어시스턴트 설정", new String[]{
                // Device (2026-11-29): with Breeno uninstalled for the user (e.g. by a debloater) ColorOS still sees the bar
                // long press but logs no Breeno start, so the ColorOS-bar mode detects nothing. Installed and disabled, it
                // logs the start: bring the system copy back first (silent where the package does not exist).
                "cmd package install-existing" + u + "com.heytap.speechassist >/dev/null 2>&1; true",
                "pm disable-user" + u + "com.heytap.speechassist",
                "cmd role add-role-holder" + u + "android.app.role.ASSISTANT " + GOOGLE,
                "settings put global oplus.speechassist.main.type 2",
                "settings" + u + "put secure assist_structure_enabled 1",
                "settings" + u + "put secure assist_screenshot_enabled 1",
                "cmd appops set" + u + GOOGLE + " READ_SCREEN_CONTEXT allow"}),
            new Stage("권한 부여", new String[]{
                "pm grant" + u + PKG + " android.permission.WRITE_SECURE_SETTINGS",
                "pm grant" + u + PKG + " android.permission.POST_NOTIFICATIONS",
                "cmd appops set" + u + PKG + " ACCESS_RESTRICTED_SETTINGS allow",
                "cmd appops set" + u + PKG + " POST_PROMOTED_NOTIFICATIONS allow"}),
            new Stage("백그라운드 실행 허용", new String[]{
                "dumpsys deviceidle whitelist +" + PKG,
                "cmd appops set" + u + PKG + " RUN_IN_BACKGROUND allow",
                "cmd appops set" + u + PKG + " RUN_ANY_IN_BACKGROUND allow",
                autoRevokeCommand(user)}),
        };
    }

    /**
     * Last stage, detached from this app: granting READ_LOGS kills this process (gid change), and a bound accessibility
     * service killed that way is marked crashed (device). So the own service leaves the list first, the grant follows,
     * then the service is added back and the app reopened. First setup starts the touch area, power and boot recovery;
     * an existing user's mode and all three switches are left alone.
     */
    static String finalScript(boolean fresh, int user) {
        String u = " --user " + user + " ";
        String svc = PKG + "/" + PKG + ".BarService", shortSvc = PKG + "/.BarService";
        String open = fresh
            ? "am start" + u + "-n " + PKG + "/.SetupCommandActivity --es setup_mode touch --ez setup_circle true"
                + " --ez setup_boot_recovery true --ez setup_power true --ez setup_enable true"
            : "am start" + u + "-n " + PKG + "/.SetupActivity";
        return "rest=$(settings" + u + "get secure enabled_accessibility_services | tr ':' '\\n'"
            + " | grep -v -x -e '" + svc + "' -e '" + shortSvc + "' -e null -e '' | paste -sd ':' -); "
            + "if [ -n \"$rest\" ]; then settings" + u + "put secure enabled_accessibility_services \"$rest\";"
            + " else settings" + u + "delete secure enabled_accessibility_services; fi; "
            + "sleep 1; pm grant" + u + PKG + " android.permission.READ_LOGS; sleep 2; "
            + "settings" + u + "put secure enabled_accessibility_services \"${rest:+$rest:}" + svc + "\"; "
            + "settings" + u + "put secure accessibility_enabled 1; sleep 1; " + open;
    }

    /** Starts finalScript in its own session so it outlives this process (Shizuku ends a client's processes with it). */
    static void startFinal(boolean fresh) throws Exception {
        Process process = newProcess(new String[]{"sh", "-c", "setsid sh -c \"$0\" </dev/null >/dev/null 2>&1 &",
            finalScript(fresh, android.os.Process.myUid() / 100_000)});
        process.waitFor();
    }

    /** Runs one shell line as Shizuku's user; returns null on success, else a short error. */
    static String run(String command) {
        try {
            Process process = newProcess(new String[]{"sh", "-c", command + " 2>&1"});
            String output = read(process.getInputStream()).trim();
            int code = process.waitFor();
            if (code == 0 && !output.contains("Exception") && !output.startsWith("Error")) return null;
            return output.isEmpty() ? "exit " + code : output.split("\n", 2)[0]; // String.lines() is API 33
        } catch (Exception | LinkageError error) {
            return error.getClass().getSimpleName();
        }
    }

    /**
     * ponytail: Shizuku-API 13 keeps newProcess private (UserService is the supported path); a UserService only for
     * shell lines is far more code, so this reflects it. If a later API removes it, move the stages into a UserService.
     */
    private static Process newProcess(String[] command) throws Exception {
        Method method = Shizuku.class.getDeclaredMethod("newProcess", String[].class, String[].class, String.class);
        method.setAccessible(true);
        return (Process) method.invoke(null, command, null, null);
    }

    /** Android 11–12 safe (minSdk 30): ByteArrayOutputStream.toString(Charset) and readAllBytes are API 33. */
    static String read(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        for (int n; (n = in.read(buffer)) > 0; ) out.write(buffer, 0, n);
        return new String(out.toByteArray(), StandardCharsets.UTF_8);
    }
}
