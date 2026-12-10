package dev.padhelper.fastcts;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Process;
import android.util.Log;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Per-user suspend/disable/uninstall/reinstall and offline Universal Debloat List package classifications. */
final class Debloat {
    private static final int PER_USER_RANGE = 100_000;
    private static final String REMOVED_PREFS = "debloat_removed";

    enum Level {
        RECOMMENDED("추천", 0xFFCFF09A),
        ADVANCED("주의", 0xFFFFC78F),
        EXPERT("전문가", 0xFFFFEA82),
        UNSAFE("위험", 0xFFFFA3A3),
        UNKNOWN("미분류", 0xFFE5E7EB);

        final String label;
        final int badgeColor;

        Level(String label, int badgeColor) {
            this.label = label;
            this.badgeColor = badgeColor;
        }
    }

    /** Display order for filter chips: 추천 / 전문가 / 주의 / 위험 / 미분류. */
    static final Level[] FILTER_ORDER = {
        Level.RECOMMENDED, Level.EXPERT, Level.ADVANCED, Level.UNSAFE, Level.UNKNOWN
    };

    record Entry(Level level, String description) {}
    static final Entry UNKNOWN = new Entry(Level.UNKNOWN, "");

    static Map<String, Entry> entries(Context context) {
        Map<String, Entry> entries = new HashMap<>();
        int resource = context.getResources().getIdentifier("debloat_entries", "raw", context.getPackageName());
        if (resource == 0) return entries;
        try (InputStream input = context.getResources().openRawResource(resource)) {
            JSONObject data = new JSONObject(ShizukuSetup.read(input));
            for (Iterator<String> keys = data.keys(); keys.hasNext();) {
                String name = keys.next();
                JSONArray row = data.optJSONArray(name);
                if (row == null) continue;
                Level level = switch (row.optString(0)) {
                    case "R" -> Level.RECOMMENDED;
                    case "A" -> Level.ADVANCED;
                    case "E" -> Level.EXPERT;
                    case "U" -> Level.UNSAFE;
                    default -> Level.UNKNOWN;
                };
                entries.put(name, new Entry(level, row.optString(1)));
            }
        } catch (IOException | JSONException failure) {
            Log.w("PadDebloat", "Could not read classification list", failure);
        }
        return entries;
    }

    static String homePackage(PackageManager packages) {
        Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME);
        ResolveInfo handler = packages.resolveActivity(home, PackageManager.MATCH_DEFAULT_ONLY);
        return handler == null || handler.activityInfo == null ? "" : handler.activityInfo.packageName;
    }

    static boolean essentialApp(Context context, ApplicationInfo info, String home) {
        String name = info.packageName;
        return (info.uid >= 0 && info.uid % PER_USER_RANGE < Process.FIRST_APPLICATION_UID)
            || name.equals(context.getPackageName()) || name.equals(ShizukuSetup.PACKAGE)
            || name.equals(home) || name.equals("com.android.systemui") || name.equals("com.android.settings");
    }

    /** Precedence: UNINSTALLED > DISABLED > SUSPENDED > ACTIVE. */
    enum State { ACTIVE, SUSPENDED, DISABLED, UNINSTALLED }

    enum Action {
        SUSPEND("일시중지"),
        DISABLE("비활성화"),
        UNINSTALL("제거"),
        UNSUSPEND("사용 재개"),
        ENABLE("활성화"),
        REINSTALL("다시 설치");

        final String label;
        Action(String label) { this.label = label; }
    }

    static State state(ApplicationInfo info) {
        if ((info.flags & ApplicationInfo.FLAG_INSTALLED) == 0) return State.UNINSTALLED;
        if (!info.enabled) return State.DISABLED;
        return (info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0 ? State.SUSPENDED : State.ACTIVE;
    }

    /** Verified resulting state and optional human-readable note. */
    record Result(State state, String note) {}

    /** Suspend only (never disables or uninstalls). */
    static Result suspend(Context context, String name) throws IOException {
        State before = state(info(context, name));
        if (before == State.SUSPENDED) return new Result(State.SUSPENDED, "이미 일시중지되어 있습니다.");
        if (before == State.DISABLED) return new Result(State.DISABLED, "이미 비활성화되어 있습니다.");
        tryPm("suspend", name);
        State after = state(info(context, name));
        if (after == State.SUSPENDED) return new Result(State.SUSPENDED, "");
        throw new IOException("일시중지가 적용되지 않았습니다.");
    }

    /**
     * Suspend first, then disable-user (device, OPD2515: ColorOS refuses disable-user for "protect" apps such as
     * com.heytap.browser but allows pm suspend). Every stage is verified from PackageManager since pm can exit 0
     * without a change. Throws when nothing changed. Never removes the package or its data.
     */
    static Result disable(Context context, String name) throws IOException {
        State before = state(info(context, name));
        if (before == State.DISABLED) return new Result(before, "이미 비활성화되어 있습니다.");
        boolean ours = false;
        if (before == State.ACTIVE) {
            tryPm("suspend", name);
            ours = state(info(context, name)) == State.SUSPENDED;
        }
        info(context, name); // Ensure the package is still listed for this user before the second change.
        tryPm("disable-user", name);
        State after = state(info(context, name));
        if (after == State.DISABLED) {
            if (!ours) return new Result(State.DISABLED, before == State.SUSPENDED
                ? "이전 일시중지는 유지됩니다. 활성화한 뒤 '일시중지' 탭에서 사용 재개할 수 있습니다." : "");
            // Drop our own suspension so 활성화 alone restores the app.
            tryPm("unsuspend", name);
            ApplicationInfo now = info(context, name); // the full state: the cleanup must not have re-enabled it
            State actual = state(now);
            if (actual != State.DISABLED) throw new IOException("비활성화 상태가 유지되지 않았습니다. 현재 상태: "
                + (actual == State.SUSPENDED ? "일시중지" : "사용 중"));
            boolean still = (now.flags & ApplicationInfo.FLAG_SUSPENDED) != 0;
            return new Result(State.DISABLED, still
                ? "일시중지 해제를 확인하지 못했습니다. 활성화한 뒤 '일시중지' 탭에서 사용 재개해주세요." : "");
        }
        if (after == State.SUSPENDED) {
            if (before == State.SUSPENDED) throw new IOException("이미 일시중지 상태이며 비활성화되지 않았습니다.");
            return new Result(State.SUSPENDED, "비활성화되지 않아 일시중지 상태로 유지합니다.");
        }
        throw new IOException("일시중지와 비활성화가 적용되지 않았습니다.");
    }

    /**
     * Cascade requested by the user: suspend -> disable-user -> uninstall (-k --user).
     * Reports whichever strongest state actually took effect (UNINSTALLED > DISABLED > SUSPENDED).
     */
    static Result uninstall(Context context, String name, String label) throws IOException {
        ApplicationInfo beforeInfo = findInfo(context, name);
        if (beforeInfo == null || state(beforeInfo) == State.UNINSTALLED) {
            return new Result(State.UNINSTALLED, "이미 제거되어 있습니다.");
        }
        State before = state(beforeInfo);
        boolean ours = false;
        if (before == State.ACTIVE) {
            tryPm("suspend", name);
            ApplicationInfo mid = findInfo(context, name);
            ours = mid != null && state(mid) == State.SUSPENDED;
        }
        ApplicationInfo midInfo = findInfo(context, name);
        if (midInfo != null && state(midInfo) != State.DISABLED && state(midInfo) != State.UNINSTALLED) {
            tryPm("disable-user", name);
        }
        tryUninstall(name);
        ApplicationInfo afterInfo = findInfo(context, name);
        if (afterInfo == null || state(afterInfo) == State.UNINSTALLED) {
            rememberRemoved(context, name, label == null || label.isEmpty() ? name : label);
            return new Result(State.UNINSTALLED, afterInfo != null
                ? "'제거됨' 탭에서 다시 설치할 수 있습니다."
                : "일반 설치 앱으로 제거되었습니다. 다시 쓰려면 스토어나 APK로 설치해주세요.");
        }
        State after = state(afterInfo);
        if (after == State.DISABLED) {
            if (ours) tryPm("unsuspend", name);
            return new Result(State.DISABLED, "제거할 수 없어 비활성화 상태로 유지합니다.");
        }
        if (after == State.SUSPENDED) {
            return new Result(State.SUSPENDED, "제거와 비활성화를 할 수 없어 일시중지 상태로 유지합니다.");
        }
        throw new IOException("일시중지·비활성화·제거가 모두 적용되지 않았습니다.");
    }

    /** Reinstalls a per-user uninstalled system app via install-existing and restores it to ACTIVE. */
    static Result reinstall(Context context, String name) throws IOException {
        tryInstallExisting(name);
        ApplicationInfo afterInfo = findInfo(context, name);
        if (afterInfo == null || state(afterInfo) == State.UNINSTALLED) {
            throw new IOException("다시 설치하지 못했습니다. 기기에 기본 포함된 시스템 앱만 복원할 수 있습니다.");
        }
        if (!afterInfo.enabled) tryPm("enable", name);
        if ((afterInfo.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) tryPm("unsuspend", name);
        afterInfo = findInfo(context, name);
        State finalState = afterInfo == null ? State.UNINSTALLED : state(afterInfo);
        if (finalState == State.UNINSTALLED) throw new IOException("다시 설치 상태를 확인하지 못했습니다.");
        forgetRemoved(context, name);
        String note = switch (finalState) {
            case ACTIVE -> "";
            case SUSPENDED -> "다시 설치했으나 일시중지 상태가 남아 있습니다. '일시중지' 탭에서 사용 재개해주세요.";
            case DISABLED -> "다시 설치했으나 비활성화 상태가 남아 있습니다. '비활성화' 탭에서 활성화해주세요.";
            case UNINSTALLED -> "";
        };
        return new Result(finalState, note);
    }

    /** pm enable; returns the verified state (SUSPENDED when an earlier suspension remains). */
    static State enable(Context context, String name) throws IOException {
        tryPm("enable", name);
        State after = state(info(context, name));
        if (after == State.DISABLED) throw new IOException("활성화를 확인하지 못했습니다.");
        return after;
    }

    /** pm unsuspend; returns the verified state. */
    static State unsuspend(Context context, String name) throws IOException {
        tryPm("unsuspend", name);
        ApplicationInfo info = info(context, name);
        if ((info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0) throw new IOException("사용 재개를 확인하지 못했습니다.");
        return state(info);
    }

    static void rememberRemoved(Context context, String pkg, String label) {
        context.getSharedPreferences(REMOVED_PREFS, Context.MODE_PRIVATE).edit().putString(pkg, label).apply();
    }

    static void forgetRemoved(Context context, String pkg) {
        context.getSharedPreferences(REMOVED_PREFS, Context.MODE_PRIVATE).edit().remove(pkg).apply();
    }

    static Map<String, String> removedApps(Context context) {
        Map<String, String> out = new HashMap<>();
        for (Map.Entry<String, ?> entry : context.getSharedPreferences(REMOVED_PREFS, Context.MODE_PRIVATE).getAll().entrySet()) {
            if (entry.getValue() instanceof String label) out.put(entry.getKey(), label);
        }
        return out;
    }

    private static ApplicationInfo info(Context context, String name) throws IOException {
        try {
            ApplicationInfo found = context.getPackageManager().getApplicationInfo(name, PackageManager.MATCH_DISABLED_COMPONENTS);
            if ((found.flags & ApplicationInfo.FLAG_INSTALLED) == 0) {
                throw new IOException("현재 사용자에 설치된 앱을 찾지 못했습니다.");
            }
            return found;
        } catch (PackageManager.NameNotFoundException missing) {
            throw new IOException("현재 사용자에 설치된 앱을 찾지 못했습니다.", missing);
        } catch (RuntimeException unavailable) {
            throw new IOException("앱 상태를 확인하지 못했습니다.", unavailable);
        }
    }

    private static ApplicationInfo findInfo(Context context, String name) throws IOException {
        try {
            return context.getPackageManager().getApplicationInfo(
                name, PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_UNINSTALLED_PACKAGES);
        } catch (PackageManager.NameNotFoundException missing) {
            return null;
        } catch (RuntimeException unavailable) {
            throw new IOException("앱 상태를 확인하지 못했습니다.", unavailable);
        }
    }

    /** Wall-clock limit covering the remote start and exit. */
    private static final long PM_TIMEOUT_MS = 15_000;

    private static String userId() {
        return String.valueOf(Process.myUid() / PER_USER_RANGE);
    }

    /** Fixed arguments; --user selects the profile this app listed. The caller verifies the result. */
    private static void tryPm(String verb, String name) throws ShizukuSetup.TimedCommandUnavailable {
        try {
            ShizukuSetup.runTimed(PM_TIMEOUT_MS, "pm", verb, "--user", userId(), name);
        } catch (ShizukuSetup.TimedCommandUnavailable unavailable) {
            throw unavailable;
        } catch (IOException refused) {
            Log.w("PadDebloat", "pm " + verb + " " + name + " failed", refused);
        }
    }

    private static void tryUninstall(String name) throws ShizukuSetup.TimedCommandUnavailable {
        try {
            ShizukuSetup.runTimed(PM_TIMEOUT_MS, "pm", "uninstall", "-k", "--user", userId(), name);
        } catch (ShizukuSetup.TimedCommandUnavailable unavailable) {
            throw unavailable;
        } catch (IOException refused) {
            Log.w("PadDebloat", "pm uninstall " + name + " failed", refused);
        }
    }

    private static void tryInstallExisting(String name) throws ShizukuSetup.TimedCommandUnavailable {
        try {
            ShizukuSetup.runTimed(PM_TIMEOUT_MS, "cmd", "package", "install-existing", "--user", userId(), name);
        } catch (ShizukuSetup.TimedCommandUnavailable unavailable) {
            throw unavailable;
        } catch (IOException refused) {
            Log.w("PadDebloat", "install-existing " + name + " failed", refused);
        }
    }
}
