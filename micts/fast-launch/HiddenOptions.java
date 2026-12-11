package dev.padhelper.fastcts;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.provider.Settings;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Backend for 실험적 기능 → 숨겨진 상세 옵션.
 * Writes Settings.Secure/Global directly when WRITE_SECURE_SETTINGS is available, and uses Shizuku
 * for Settings.System, wm, cmd, and protected ColorOS settings screens. Every first write backs up
 * the original value so the user can restore all modified keys in one tap.
 */
final class HiddenOptions {
    enum Table {
        SECURE("secure"), GLOBAL("global"), SYSTEM("system");
        final String cli;
        Table(String cli) { this.cli = cli; }
    }

    record Outcome(boolean ok, String message) {}
    record BackedUpSetting(String id, Table table, String key, String original) {}

    private static final String BACKUP_PREFS = "hidden_opts_orig";
    private static final String NULL_SENTINEL = "\u0000NULL";
    private static final long CMD_TIMEOUT_MS = 5000;

    static final String[] ICON_SLOTS = {
        "wifi", "bluetooth", "alarm_clock", "volume", "vpn", "location",
        "nfc", "headset", "zen", "battery", "rotate", "mobile", "ime"
    };

    static final String[] ICON_LABELS = {
        "Wi-Fi (wifi)", "블루투스 (bluetooth)", "알람 (alarm_clock)", "볼륨/무음 (volume)",
        "VPN (vpn)", "위치 (location)", "NFC (nfc)", "이어폰/헤드셋 (headset)",
        "방해 금지 (zen)", "배터리 (battery)", "자동 회전 (rotate)", "모바일 신호 (mobile)", "키보드 (ime)"
    };

    /** Popular Korean & global apps to append to ColorOS scroll-to-top whitelist if installed. */
    static final String[] SCROLL_TOP_CANDIDATES = {
        "com.kakao.talk", "com.nhn.android.search", "com.nhn.android.webtoon", "com.nhn.android.navercafe",
        "com.everytime.v2", "com.dcinside.app.android", "com.fmkorea.m.fmk", "com.clien.app",
        "com.instagram.android", "com.twitter.android", "com.reddit.frontpage", "com.threads.android",
        "com.google.android.youtube", "com.android.chrome", "com.brave.browser", "com.sec.android.app.sbrowser",
        "org.mozilla.firefox", "com.naver.whale", "com.coupang.mobile", "com.towneers.www",
        "com.ridi.books", "com.kyobo.ebook.common.b2c", "kr.co.millie.millieshelf"
    };

    private HiddenOptions() {}

    static boolean hasSecureWrite(Context context) {
        return context.checkSelfPermission(android.Manifest.permission.WRITE_SECURE_SETTINGS)
            == PackageManager.PERMISSION_GRANTED;
    }

    static String read(Context context, Table table, String key) {
        try {
            return switch (table) {
                case SECURE -> Settings.Secure.getString(context.getContentResolver(), key);
                case GLOBAL -> Settings.Global.getString(context.getContentResolver(), key);
                case SYSTEM -> Settings.System.getString(context.getContentResolver(), key);
            };
        } catch (RuntimeException unreadable) {
            return null;
        }
    }

    static boolean parseBool(String value, boolean fallback) {
        if (value == null) return fallback;
        String v = value.trim().toLowerCase(Locale.ROOT);
        if ("1".equals(v) || "true".equals(v)) return true;
        if ("0".equals(v) || "false".equals(v)) return false;
        return fallback;
    }

    static String clampFloat(float value, float min, float max, int decimals) {
        float clamped = Math.max(min, Math.min(max, value));
        return String.format(Locale.US, "%." + decimals + "f", clamped);
    }

    static boolean isIconHidden(String current, String slot) {
        if (current == null || current.isEmpty() || slot == null || slot.isEmpty()) return false;
        for (String part : current.split(",")) {
            if (slot.equals(part.trim())) return true;
        }
        return false;
    }

    static String toggleIconBlacklist(String current, String slot, boolean hide) {
        Set<String> items = new LinkedHashSet<>();
        if (current != null && !current.isEmpty()) {
            for (String part : current.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) items.add(trimmed);
            }
        }
        if (hide) items.add(slot);
        else items.remove(slot);
        return String.join(",", items);
    }

    /** Parses "[a,b,c]" used by OplusScrollToTopRusHelper, appends missing packages without duplicates. */
    static String mergeScrollToTopList(String current, List<String> addPackages) {
        Set<String> items = new LinkedHashSet<>();
        if (current != null) {
            String body = current.trim();
            if (body.startsWith("[")) body = body.substring(1);
            if (body.endsWith("]")) body = body.substring(0, body.length() - 1);
            for (String part : body.split(",")) {
                String trimmed = part.trim();
                if (!trimmed.isEmpty()) items.add(trimmed);
            }
        }
        if (addPackages != null) {
            for (String pkg : addPackages) {
                if (pkg != null && !pkg.trim().isEmpty()) items.add(pkg.trim());
            }
        }
        return "[" + String.join(",", items) + "]";
    }

    static int backupCount(Context context) {
        int count = 0;
        for (String k : context.getSharedPreferences(BACKUP_PREFS, Context.MODE_PRIVATE).getAll().keySet()) {
            if (!k.startsWith("shell:")) count++;
        }
        return count;
    }

    /** Writes a settings key, backing up its original value only when the write succeeds. Run on a background thread. */
    static Outcome write(Context context, Table table, String key, String value) {
        SharedPreferences prefs = context.getSharedPreferences(BACKUP_PREFS, Context.MODE_PRIVATE);
        String id = table.cli + ":" + key;
        boolean needBackup = !prefs.contains(id);
        String original = needBackup ? read(context, table, key) : null;
        Outcome out = writeRaw(context, table, key, value);
        if (out.ok && needBackup) {
            prefs.edit().putString(id, original == null ? NULL_SENTINEL : original).apply();
        }
        return out;
    }

    private static Outcome writeRaw(Context context, Table table, String key, String value) {
        if (table == Table.SECURE && value != null) {
            try {
                if (Settings.Secure.putString(context.getContentResolver(), key, value))
                    return new Outcome(true, "적용됨 (" + key + "=" + value + ")");
            } catch (RuntimeException ignored) { }
        } else if (table == Table.GLOBAL && value != null) {
            if (Tweaks.putGlobal(context, key, value))
                return new Outcome(true, "적용됨 (" + key + "=" + value + ")");
        }
        // Fallback or Settings.System / delete: run via Shizuku
        if (!ShizukuSetup.granted()) {
            String need = table == Table.SYSTEM ? "Shizuku 연동이 필요합니다."
                : "보안 설정 쓰기 권한 또는 Shizuku 연동이 필요합니다.";
            return new Outcome(false, need);
        }
        try {
            if (value == null) {
                ShizukuSetup.runTimed(CMD_TIMEOUT_MS, "settings", "delete", table.cli, key);
            } else {
                try {
                    ShizukuSetup.runTimed(CMD_TIMEOUT_MS, "settings", "put", table.cli, key, value);
                } catch (IOException first) {
                    // Android SettingsState counts value + defaultSystemSet default against com.android.shell's 20KB quota;
                    // clearing the row drops the duplicated default so a 16KB whitelist fits within quota.
                    if (first instanceof ShizukuSetup.TimedCommandUnavailable
                            || table != Table.SYSTEM || value.length() < 8000 || value.length() > 19000) throw first;
                    ShizukuSetup.runTimed(CMD_TIMEOUT_MS, "settings", "delete", table.cli, key);
                    ShizukuSetup.runTimed(CMD_TIMEOUT_MS, "settings", "put", table.cli, key, value);
                }
            }
            return new Outcome(true, value == null ? "초기화됨 (" + key + ")" : "적용됨 (" + key + "=" + value + ")");
        } catch (IOException failure) {
            return new Outcome(false, failure.getMessage());
        }
    }

    /** Runs a fixed-argument system command via Shizuku. Run on a background thread. */
    static Outcome runShell(String successMessage, String... command) {
        if (!ShizukuSetup.granted()) return new Outcome(false, "Shizuku 연동이 필요합니다.");
        try {
            ShizukuSetup.runTimed(CMD_TIMEOUT_MS, command);
            return new Outcome(true, successMessage);
        } catch (IOException failure) {
            return new Outcome(false, failure.getMessage());
        }
    }

    /** Queries current live states for wm / display / overlay shell options via Shizuku. */
    static Map<String, String> queryShellStates(Context context) {
        SharedPreferences tracked = context.getSharedPreferences(BACKUP_PREFS, Context.MODE_PRIVATE);
        if (!ShizukuSetup.granted()) {
            Map<String, String> fallback = new HashMap<>();
            fallback.put("windowing_mode", tracked.getString("shell:windowing_mode", "1"));
            fallback.put("saturation", tracked.getString("shell:saturation", "100"));
            return fallback;
        }
        String lb = safeQuery("wm", "get-letterbox-style");
        String orient = safeQuery("wm", "get-ignore-orientation-request", "-d", "0");
        String blur = safeQuery("wm", "disable-blur");
        String hdr = safeQuery("cmd", "display", "get-user-disabled-hdr-types");
        String overlay = safeQuery("cmd", "overlay", "list", "com.android.internal.systemui.navbar.transparent");
        Map<String, String> states = parseShellStates(lb, orient, blur, hdr, overlay);
        states.put("windowing_mode", tracked.getString("shell:windowing_mode", "1"));
        states.put("saturation", tracked.getString("shell:saturation", "100"));
        return states;
    }

    static void rememberShellState(Context context, String key, String value) {
        context.getSharedPreferences(BACKUP_PREFS, Context.MODE_PRIVATE)
            .edit().putString("shell:" + key, value).apply();
    }

    static List<BackedUpSetting> backedUpSettings(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(BACKUP_PREFS, Context.MODE_PRIVATE);
        List<BackedUpSetting> list = new ArrayList<>();
        for (Map.Entry<String, ?> entry : prefs.getAll().entrySet()) {
            String id = entry.getKey();
            if (id.startsWith("shell:")) continue;
            int colon = id.indexOf(':');
            if (colon <= 0) continue;
            Table table = parseTable(id.substring(0, colon));
            if (table == null) continue;
            String raw = entry.getValue() instanceof String s ? s : NULL_SENTINEL;
            list.add(new BackedUpSetting(id, table, id.substring(colon + 1), NULL_SENTINEL.equals(raw) ? null : raw));
        }
        return list;
    }

    private static Table parseTable(String name) {
        return switch (name) {
            case "secure" -> Table.SECURE;
            case "global" -> Table.GLOBAL;
            case "system" -> Table.SYSTEM;
            default -> null;
        };
    }

    private static String safeQuery(String... command) {
        try { return ShizukuSetup.checkedOutput(command); }
        catch (IOException unavailable) { return ""; }
    }

    /** Pure parser for wm / cmd outputs so active chips can highlight accurately. */
    static Map<String, String> parseShellStates(String letterbox, String ignoreOrient,
            String blur, String hdr, String overlay) {
        Map<String, String> map = new HashMap<>();
        if (letterbox != null && !letterbox.isEmpty()) {
            for (String raw : letterbox.split("\\r?\\n")) {
                String line = raw.trim();
                if (line.startsWith("Is horizontal reachability enabled:"))
                    map.put("horiz_reach", valueAfterColon(line));
                else if (line.startsWith("Is vertical reachability enabled:"))
                    map.put("vert_reach", valueAfterColon(line));
                else if (line.startsWith("Is the user aspect ratio settings enabled:"))
                    map.put("aspect_ui", valueAfterColon(line));
                else if (line.startsWith("Corner radius:"))
                    map.put("lb_corner", valueAfterColon(line));
                else if (line.startsWith("Background type:")) {
                    String bg = valueAfterColon(line);
                    if (bg.contains("WALLPAPER")) map.put("lb_bg", "wallpaper");
                    else if (bg.contains("APP_COLOR")) map.put("lb_bg", "app_color_background");
                    else if (bg.contains("SOLID")) map.put("lb_bg", "solid_color");
                }
            }
        }
        if (ignoreOrient != null) {
            if (ignoreOrient.contains("ignoreOrientationRequest true")) map.put("ignore_orient", "true");
            else if (ignoreOrient.contains("ignoreOrientationRequest false")) map.put("ignore_orient", "false");
        }
        if (blur != null) {
            for (String raw : blur.split("\\r?\\n")) {
                String line = raw.trim();
                if (line.startsWith("Blur enabled:")) {
                    String v = valueAfterColon(line);
                    if ("true".equals(v)) map.put("disable_blur", "false");
                    else if ("false".equals(v)) map.put("disable_blur", "true");
                }
            }
        }
        if (hdr != null && hdr.contains("User disabled HDR types:")) {
            map.put("hdr_disabled", hdr.contains("[]") ? "0" : "1");
        }
        if (overlay != null && !overlay.isEmpty()) {
            if (overlay.contains("[x]")) map.put("nav_transparent", "1");
            else if (overlay.contains("[ ]")) map.put("nav_transparent", "0");
        }
        return map;
    }

    private static String valueAfterColon(String line) {
        int idx = line.indexOf(':');
        return idx >= 0 ? line.substring(idx + 1).trim() : "";
    }

    /** Checks whether a target component exists and is enabled on this device. */
    static boolean activityAvailable(Context context, String pkg, String cls) {
        try {
            return context.getPackageManager().resolveActivity(new Intent().setClassName(pkg, cls), 0) != null;
        } catch (RuntimeException unavailable) {
            return false;
        }
    }

    /** Opens a verified exported or LAUNCH_FOR_EXPORT system activity directly (no Shizuku needed). */
    static Outcome openActivity(Context context, String pkg, String cls) {
        if (Tweaks.start(context, new Intent().setClassName(pkg, cls))) {
            return new Outcome(true, null);
        }
        return new Outcome(false, "이 기기에서 지원하지 않는 화면입니다.");
    }

    /** Returns installed packages from SCROLL_TOP_CANDIDATES to merge into scroll-to-top whitelist. */
    static List<String> installedScrollTopApps(Context context) {
        PackageManager pm = context.getPackageManager();
        List<String> found = new ArrayList<>();
        for (String pkg : SCROLL_TOP_CANDIDATES) {
            try {
                pm.getPackageInfo(pkg, 0);
                found.add(pkg);
            } catch (PackageManager.NameNotFoundException ignored) { }
        }
        return found;
    }

    /** Restores only the user-selected backed-up settings. */
    static Outcome restoreSelected(Context context, Set<String> settingIds) {
        SharedPreferences prefs = context.getSharedPreferences(BACKUP_PREFS, Context.MODE_PRIVATE);
        int ok = 0, fail = 0;
        SharedPreferences.Editor editor = prefs.edit();
        if (settingIds != null && !settingIds.isEmpty()) {
            for (BackedUpSetting item : backedUpSettings(context)) {
                if (!settingIds.contains(item.id())) continue;
                String current = read(context, item.table(), item.key());
                if (java.util.Objects.equals(current, item.original())
                        || writeRaw(context, item.table(), item.key(), item.original()).ok) {
                    editor.remove(item.id());
                    ok++;
                } else {
                    fail++;
                }
            }
        }
        editor.apply();
        if (fail > 0) return new Outcome(false, "일부 원복 실패 (성공 " + ok + ", 실패 " + fail + " — Shizuku 연결 확인)");
        if (ok == 0) return new Outcome(true, "선택한 원복 항목이 없습니다.");
        return new Outcome(true, "설정 " + ok + "개를 원복했습니다.");
    }
}
