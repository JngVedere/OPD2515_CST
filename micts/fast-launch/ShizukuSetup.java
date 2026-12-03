package dev.padhelper.fastcts;

import android.content.Context;
import android.content.pm.PackageManager;
import android.provider.Settings;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;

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

    private ShizukuSetup() {}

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

    private static final String INTERCEPT_PROP = "persist.sys.permission.enable";

    /**
     * ColorOS 'Disable system optimization' is on (OplusPermissionInterceptPolicy writes this property: false = no
     * interception). Read through Shizuku's shell when connected, else directly (may be refused to apps).
     */
    static boolean systemOptimizationDisabled() { return Boolean.TRUE.equals(systemOptimizationState()); }

    /** true = 'Disable system optimization' on, false = off, null = unreadable (no Shizuku and the property hidden). */
    static Boolean systemOptimizationState() {
        String value;
        if (granted()) value = output("getprop " + INTERCEPT_PROP);
        else try {
            value = String.valueOf(Class.forName("android.os.SystemProperties").getMethod("get", String.class).invoke(null, INTERCEPT_PROP));
        } catch (ReflectiveOperationException | RuntimeException unreadable) { value = ""; }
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

    /** One setup stage: a label for the progress line and its shell lines (run in order, failures collected). */
    record Stage(String label, String[] commands) {}

    /** A saved off/default choice is still an existing user's choice. UI-only preferences are not setup history. */
    static boolean firstSetup(java.util.Map<String, ?> saved) {
        for (String key : new String[]{"enabled", BarService.MODE, BarService.POWER, BootRecovery.OPTION,
                BootRecovery.TEMP_OPTION, BootRecovery.APPROVED, MainActivity.TARGET_COMPONENT})
            if (saved.containsKey(key)) return false;
        return true;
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
                "cmd appops set" + u + PKG + " RUN_ANY_IN_BACKGROUND allow"}),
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
