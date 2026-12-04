package dev.padhelper.fastcts;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.IOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** AOSP per-package buffer scaling. Never touches display density or Game Manager configuration. */
final class RenderScale {
    static final int DEFAULT = 100;
    private static final int MIN = 30, MAX_OVERRIDE = 90, STEP = 5;
    static final int DEFAULT_SLIDER_STEP = (MAX_OVERRIDE - MIN) / STEP + 1;
    private static final String GATE = "DOWNSCALED", INVERSE = "DOWNSCALED_INVERSE";
    private static final Pattern NAME = Pattern.compile("name=(DOWNSCALED(?:_INVERSE)?|DOWNSCALE_[0-9]+);");
    private static final Pattern PACKAGE = Pattern.compile("[A-Za-z][A-Za-z0-9_]*(?:\\.[A-Za-z0-9_]+)+");
    private static final Set<String> FLAGS = new HashSet<>();
    static {
        FLAGS.add(GATE);
        FLAGS.add(INVERSE);
        for (int percent = MIN; percent <= MAX_OVERRIDE; percent += STEP) FLAGS.add(flag(percent));
    }
    private static String flag(int percent) { return "DOWNSCALE_" + percent; }

    static int percentForStep(int step) { return step == DEFAULT_SLIDER_STEP ? DEFAULT : MIN + step * STEP; }
    static int stepForPercent(int percent) { return percent == DEFAULT ? DEFAULT_SLIDER_STEP : (percent - MIN) / STEP; }

    static final class State {
        private final Map<String, String> lines = new LinkedHashMap<>();

        static State parse(String output) throws IOException {
            State state = new State();
            for (String line : output.split("\n")) {
                Matcher name = NAME.matcher(line);
                if (name.find() && FLAGS.contains(name.group(1)) && line.contains("; disabled")) {
                    state.lines.put(name.group(1), line);
                }
            }
            if (!state.lines.keySet().equals(FLAGS)) throw new IOException("이 기기의 앱별 배율 상태를 확인할 수 없습니다.");
            return state;
        }

        private String entry(String flag, String field, String pkg) {
            String line = lines.get(flag);
            if (line == null) return null;
            int start = line.indexOf("; " + field + "={");
            if (start < 0) return null;
            start = line.indexOf('{', start) + 1;
            int end = line.indexOf('}', start);
            if (end < 0) return null;
            Matcher entry = Pattern.compile("(?:^|,\\s*)" + Pattern.quote(pkg) + "=([^,}]+)")
                .matcher(line.substring(start, end));
            return entry.find() ? entry.group(1).trim() : null;
        }
        private boolean on(String name, String pkg) { return "true".equals(entry(name, "packageOverrides", pkg)); }

        Set<String> overrides(String pkg) {
            Set<String> result = new HashSet<>();
            for (String name : FLAGS) {
                if (entry(name, "rawOverrides", pkg) != null || entry(name, "packageOverrides", pkg) != null) result.add(name);
            }
            return result;
        }
        int percent(String pkg) {
            if (on(INVERSE, pkg)) return 0; // A separate, inverse override.
            if (on(GATE, pkg)) {
                for (int percent = MAX_OVERRIDE; percent >= MIN; percent -= STEP) if (on(flag(percent), pkg)) return percent;
            }
            return DEFAULT;
        }
    }

    static synchronized State read() throws IOException {
        return State.parse(ShizukuSetup.checkedOutput("sh", "-c",
            "dumpsys -t 5 platform_compat | grep -E 'name=DOWNSCALE(D|_)[^;]*;'"));
    }

    private static SharedPreferences saved(Context context) {
        return context.getSharedPreferences("render_scale", Context.MODE_PRIVATE);
    }
    static boolean hasOverrides(Context context) { return !saved(context).getAll().isEmpty(); }
    static boolean managed(Context context, String pkg) { return saved(context).contains(pkg); }
    static boolean editable(Context context, State state, String pkg) {
        return saved(context).getStringSet(pkg, Set.of()).containsAll(state.overrides(pkg));
    }

    /** A journal is committed before the first system write, so partial changes can also be restored. */
    static synchronized State change(Context context, String pkg, int percent) throws IOException {
        if (!PACKAGE.matcher(pkg).matches() || context.getPackageName().equals(pkg)
                || (percent != DEFAULT && (percent < MIN || percent > MAX_OVERRIDE || percent % STEP != 0))) {
            throw new IOException("선택한 앱 또는 배율이 올바르지 않습니다.");
        }
        SharedPreferences saved = saved(context);
        Set<String> owned = new HashSet<>(saved.getStringSet(pkg, Set.of()));
        owned.retainAll(FLAGS);
        State before = read();
        Set<String> present = before.overrides(pkg);
        if (percent != DEFAULT && !owned.containsAll(present)) {
            throw new IOException("이 앱에 별도의 시스템 배율 설정이 있어 변경할 수 없습니다.");
        }
        for (String name : present) {
            // Uninstalling a package clears the evaluated override but leaves the raw one to reset.
            String evaluated = before.entry(name, "packageOverrides", pkg);
            boolean clearingRawOnly = percent == DEFAULT && evaluated == null;
            if (owned.contains(name) && (!"true".equals(before.entry(name, "rawOverrides", pkg))
                    || (!clearingRawOnly && !"true".equals(evaluated)))) {
                throw new IOException("앱의 배율이 외부에서 바뀌었습니다. 기존 설정을 보호하기 위해 변경을 중단했습니다.");
            }
        }
        Set<String> desired = percent == DEFAULT ? Set.of() : Set.of(GATE, flag(percent));
        Map<String, Boolean> edits = new LinkedHashMap<>();
        // Add a new factor before switching the gate, and remove obsolete factors at the end.
        if (percent != DEFAULT && !present.contains(flag(percent))) edits.put(flag(percent), true);
        if (percent != DEFAULT && !present.contains(GATE)) edits.put(GATE, true);
        for (String name : owned) if (present.contains(name) && !desired.contains(name)) edits.put(name, false);
        owned.addAll(desired);
        if (!edits.isEmpty() && !saved.edit().putStringSet(pkg, owned).commit()) {
            throw new IOException("배율 복원 정보를 저장하지 못했습니다.");
        }
        State after = before;
        if (!edits.isEmpty()) {
            int pending = edits.size();
            for (Map.Entry<String, Boolean> edit : edits.entrySet()) {
                String operation = edit.getValue() ? "enable" : "reset";
                // Only the final edit requests an app restart so the new buffers are allocated.
                String[] args = --pending == 0
                    ? new String[]{"timeout", "6", "am", "compat", operation, edit.getKey(), pkg}
                    : new String[]{"timeout", "6", "am", "compat", operation, "--no-kill", edit.getKey(), pkg};
                ShizukuSetup.checkedOutput(args);
            }
            after = read();
        }
        Set<String> remaining = after.overrides(pkg);
        remaining.retainAll(owned);
        if (!remaining.equals(desired) || (percent != DEFAULT && after.percent(pkg) != percent)) {
            throw new IOException("설정이 적용됐는지 확인하지 못했습니다. 기본값 복원으로 다시 시도할 수 있습니다.");
        }
        SharedPreferences.Editor result = saved.edit();
        if (desired.isEmpty()) result.remove(pkg); else result.putStringSet(pkg, desired);
        if (!result.commit()) throw new IOException("배율 복원 정보를 갱신하지 못했습니다.");
        return after;
    }

    static synchronized void restoreAll(Context context) throws IOException {
        IOException failure = null;
        for (String pkg : saved(context).getAll().keySet()) {
            try { change(context, pkg, DEFAULT); }
            catch (IOException error) {
                if (failure == null) failure = error; else failure.addSuppressed(error);
            }
        }
        if (failure != null) throw failure;
    }
}
