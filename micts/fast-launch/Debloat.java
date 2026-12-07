package dev.padhelper.fastcts;

import android.content.Context;
import android.content.Intent;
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

/** Per-user suspend/disable/enable and the offline Universal Debloat List package classifications. */
final class Debloat {
    private static final int PER_USER_RANGE = 100_000;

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

    /** Disabled wins over suspended (an app can be both). */
    enum State { ACTIVE, SUSPENDED, DISABLED }

    static State state(ApplicationInfo info) {
        if (!info.enabled) return State.DISABLED;
        return (info.flags & ApplicationInfo.FLAG_SUSPENDED) != 0 ? State.SUSPENDED : State.ACTIVE;
    }

    /** state: DISABLED (verified) or SUSPENDED (fallback verified); note may be empty. */
    record Result(State state, String note) {}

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

    private static ApplicationInfo info(Context context, String name) throws IOException {
        try {
            return context.getPackageManager().getApplicationInfo(name, PackageManager.MATCH_DISABLED_COMPONENTS);
        } catch (PackageManager.NameNotFoundException missing) {
            throw new IOException("현재 사용자에 설치된 앱을 찾지 못했습니다.", missing);
        } catch (RuntimeException unavailable) {
            throw new IOException("앱 상태를 확인하지 못했습니다.", unavailable);
        }
    }

    /** Wall-clock limit covering the remote start and exit. */
    private static final long PM_TIMEOUT_MS = 15_000;

    /** Fixed arguments; --user selects the profile this app listed. The caller verifies the result. */
    private static void tryPm(String verb, String name) throws ShizukuSetup.TimedCommandUnavailable {
        try {
            ShizukuSetup.runTimed(PM_TIMEOUT_MS, "pm", verb, "--user", String.valueOf(Process.myUid() / PER_USER_RANGE), name);
        } catch (ShizukuSetup.TimedCommandUnavailable unavailable) {
            throw unavailable;
        } catch (IOException refused) {
            Log.w("PadDebloat", "pm " + verb + " " + name + " failed", refused);
        }
    }
}
