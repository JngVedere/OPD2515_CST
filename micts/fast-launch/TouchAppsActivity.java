package dev.padhelper.fastcts;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ResolveInfo;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.function.Consumer;

/**
 * App list screen, laid out like ColorOS 게임 스페이스 → 관리 (search bar, then cards of icon + name + switch; two
 * columns on a wide screen). Three modes (four lists); 시스템 앱 표시 at the top right adds preinstalled apps:
 * - 일부 앱에서 하단 영역 인식 강제 사용 (default): several apps, each switch saved and applied at once; chosen apps first.
 * - 연결 앱 / 두 번 누르면 열 앱 (EXTRA_PICK, user request: same design): exactly one choice with radio marks; the current
 *   choice first, then Circle to Search (and "아무것도 하지 않기" for the double press), then the other apps.
 * - 화면 회전 강제 적용 (PICK_ROTATION, user request: per app): "모든 앱" first, then apps with a mode, then the rest;
 *   each row shows its mode and a tap picks 기본 / 가로 / 세로.
 */
public final class TouchAppsActivity extends Activity {
    /** Single-choice mode: PICK_TARGET (연결 앱) or PICK_DOUBLE (두 번 누르면 열 앱). */
    static final String EXTRA_PICK = "pick";
    static final int PICK_TARGET = 1, PICK_DOUBLE = 2, PICK_ROTATION = 3;
    /** 길게 눌러 앱 열기 (전원 버튼) and 두 번 눌러 앱 열기 (Power Bridge). */
    static final int PICK_POWER = 4, PICK_BRIDGE = 5, PICK_RENDER_SCALE = 6;
    /** Keys of the built-in choices: Circle to Search is the empty component, as MainActivity.cts reads it. */
    private static final String KEY_CTS = "", KEY_NONE = "\u0000none", KEY_ALL = "\u0000all";
    private static final String CTS_LABEL = "서클 투 서치", NONE_LABEL = "아무것도 하지 않기";

    private static final class App {
        final String name, key, label;
        final Drawable icon;
        /** Preinstalled and never updated (Settings, Camera, ...): hidden unless 시스템 앱 표시. */
        boolean system;
        /** name: package (multi mode); key: launcher component, or KEY_CTS / KEY_NONE (single mode). */
        App(String name, String key, String label, Drawable icon) { this.name = name; this.key = key; this.label = label; this.icon = icon; }
    }
    static final String SHOW_SYSTEM = "app_list_show_system";
    private boolean showSystem;

    private SharedPreferences preferences;
    private final Set<String> chosen = new HashSet<>();
    private final List<App> apps = new ArrayList<>();
    private LinearLayout list;
    private TextView loading;
    private String query = "";
    private int secondary, pageColor, cardColor;
    private android.content.res.ColorStateList primary;
    private int pick;
    /** Single mode: the key chosen when the screen opened (kept at the top while searching). */
    private String current;
    /** Rotation mode: package → mode, as saved. */
    private java.util.Map<String, Integer> rotations;
    private static final String[] ROTATION_LABELS = {"기본", "가로", "세로"};
    private RenderScale.State renderScale;
    private TextView scaleStatus;
    private boolean scaleBusy;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (getActionBar() != null) getActionBar().hide(); // own top bar below
        preferences = getSharedPreferences("bar", MODE_PRIVATE);
        pick = getIntent().getIntExtra(EXTRA_PICK, 0);
        if (pick == PICK_TARGET) {
            String target = BarService.target(this, MainActivity.TARGET_COMPONENT);
            current = target == null || target.isEmpty() ? KEY_CTS : target;
        } else if (pick == PICK_DOUBLE) {
            String target = preferences.getString(BarService.POWER_DOUBLE_TARGET, null);
            current = target == null ? KEY_NONE : target;
        } else if (pick == PICK_POWER) current = BarService.target(this, BarService.POWER_TARGET);
        else if (pick == PICK_BRIDGE) current = BarService.target(this, BarService.BRIDGE_TARGET);
        else if (pick == PICK_ROTATION) rotations = BarService.rotationApps(this);
        else if (pick == 0) chosen.addAll(BarService.touchApps(this));
        android.content.res.TypedArray colors = obtainStyledAttributes(new int[]{android.R.attr.textColorSecondary, android.R.attr.textColorPrimary});
        secondary = colors.getColor(0, 0xFF808080);
        primary = colors.getColorStateList(1);
        colors.recycle();
        boolean night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        pageColor = night ? 0xFF000000 : 0xFFF1F2F4;
        cardColor = night ? 0xFF1C1C1E : 0xFFFFFFFF;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(20), 0, dp(20), 0);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(dp(20) + bars.left, bars.top, dp(20) + bars.right, 0);
            if (list != null) list.setPadding(0, 0, 0, bars.bottom + dp(16));
            return insets;
        });

        // Top bar: round back button and the title.
        LinearLayout top = new LinearLayout(this);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(0, dp(12), 0, dp(12));
        TextView back = new TextView(this);
        back.setText("←"); back.setTextSize(22); back.setTextColor(primary);
        back.setGravity(Gravity.CENTER);
        back.setBackground(round(cardColor, dp(24)));
        back.setContentDescription("뒤로");
        back.setOnClickListener(v -> finish());
        top.addView(back, new LinearLayout.LayoutParams(dp(48), dp(48)));
        TextView title = new TextView(this);
        title.setText(pick == PICK_TARGET ? "연결할 앱 선택" : pick == PICK_DOUBLE ? "두 번 누르면 열 앱"
            : pick == PICK_POWER ? "길게 누르면 열 기능" : pick == PICK_BRIDGE ? "두 번 누르면 열 기능"
            : pick == PICK_ROTATION ? "전체화면 화면 회전 설정"
            : pick == PICK_RENDER_SCALE ? "앱별 렌더링 해상도 조절" : "하단 영역 인식 강제 사용 앱");
        title.setTextSize(22); title.setTextColor(primary);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(16), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        showSystem = preferences.getBoolean(SHOW_SYSTEM, false);
        Switch system = new Switch(this);
        system.setText("시스템 앱 표시"); system.setTextSize(15); system.setTextColor(secondary);
        system.setSwitchPadding(dp(8));
        system.setChecked(showSystem);
        system.setOnCheckedChangeListener((button, checked) -> {
            showSystem = checked;
            preferences.edit().putBoolean(SHOW_SYSTEM, checked).apply();
            render();
        });
        top.addView(system);
        root.addView(top);

        // Search: a rounded pill.
        EditText search = new EditText(this);
        search.setHint("앱 이름으로 검색"); search.setSingleLine(true); search.setTextSize(17);
        search.setBackground(round(cardColor, dp(28)));
        search.setPadding(dp(20), dp(14), dp(20), dp(14));
        Drawable glass = getDrawable(android.R.drawable.ic_menu_search);
        if (glass != null) {
            glass = glass.mutate(); glass.setTint(secondary);
            glass.setBounds(0, 0, dp(24), dp(24));
            search.setCompoundDrawablesRelative(glass, null, null, null);
            search.setCompoundDrawablePadding(dp(10));
        }
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                query = s.toString().trim().toLowerCase(Locale.ROOT);
                render();
            }
            @Override public void afterTextChanged(Editable value) { }
        });
        root.addView(search, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView hint = new TextView(this);
        hint.setText(pick == PICK_TARGET ? "하단 영역을 길게 누르면 열 앱을 하나 고릅니다."
            : pick == PICK_DOUBLE ? "전원 버튼을 두 번 누르면 열 앱을 하나 고릅니다."
            : pick == PICK_POWER ? "전원 버튼을 길게 누르면 열 기능이나 앱을 하나 고릅니다. 잠금 화면에서는 '잠금 화면 호출 가능' Gemini Assistant만 열립니다."
            : pick == PICK_BRIDGE ? "전원 버튼을 두 번 누르면 열 기능이나 앱을 하나 고릅니다. 잠금 화면에서는 '잠금 화면 호출 가능' Gemini Assistant만 열립니다."
            : pick == PICK_ROTATION ? "전체 화면일 때만 적용되며, '다른 앱 위에 표시' 권한이 필요합니다. 앱별 설정이 '모든 앱'보다 우선하며, 기기 로그 권한도 필요합니다."
            : pick == PICK_RENDER_SCALE ? "배율은 가로·세로 각각에 적용됩니다. 적용 후 해당 앱을 다시 열어주세요. 일부 앱에서는 효과가 다를 수 있습니다."
            : "켠 앱이 화면에 있을 때만 ColorOS 기본 바 대신 하단 터치 영역으로 실행합니다.");
        if (pick == PICK_ROTATION) hint.setText(bold(hint.getText(), "전체 화면", "다른 앱 위에 표시", "기기 로그"));
        hint.setTextSize(14); hint.setTextColor(secondary);
        hint.setPadding(dp(4), dp(12), dp(4), 0);
        root.addView(hint);
        if (pick == PICK_RENDER_SCALE) {
            scaleStatus = new TextView(this);
            scaleStatus.setTextSize(14); scaleStatus.setTextColor(secondary);
            scaleStatus.setPadding(dp(4), dp(8), dp(4), dp(4));
            scaleStatus.setOnClickListener(v -> {
                if (ShizukuSetup.granted()) readRenderScale();
                else connectRenderScale();
            });
            root.addView(scaleStatus);
        }

        ScrollView scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        loading = new TextView(this);
        loading.setText("앱 목록을 불러오는 중…"); loading.setTextSize(15); loading.setTextColor(secondary);
        loading.setPadding(dp(4), dp(24), 0, 0);
        list.addView(loading);
        root.setBackgroundColor(pageColor); // same surfaces as the settings screen
        setContentView(root);
        SetupActivity.darkBarIcons(getWindow(), pageColor != 0xFF000000); // dark clock on the light page

        // ColorOS 앱 목록 가져오기 (user request: asked when the list opens); the list reloads once it is allowed.
        if (appListPermission() && checkSelfPermission(APP_LIST) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{APP_LIST}, APP_LIST_REQUEST);
        load();
    }

    private static final String APP_LIST = "com.android.permission.GET_INSTALLED_APPS";
    private static final int APP_LIST_REQUEST = 46;

    /** Defined on ColorOS only; elsewhere nothing is asked. */
    private boolean appListPermission() {
        try { getPackageManager().getPermissionInfo(APP_LIST, 0); return true; }
        catch (android.content.pm.PackageManager.NameNotFoundException absent) { return false; }
    }

    /** Back from the 다른 앱 위에 표시 page: the rotation window can be added now. */
    @Override protected void onResume() {
        super.onResume();
        if (pick == PICK_ROTATION) BarService.refreshConfiguration();
        if (pick == PICK_RENDER_SCALE) readRenderScale();
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && scaleStatus != null && renderScale == null && ShizukuSetup.granted()) readRenderScale();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        if (request == APP_LIST_REQUEST && results.length > 0 && results[0] == android.content.pm.PackageManager.PERMISSION_GRANTED) load();
    }

    /** Labels and icons off the main thread (a few hundred apps with 시스템 앱 표시). */
    private void load() {
        new Thread(() -> {
            List<App> loaded = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            for (ResolveInfo info : getPackageManager().queryIntentActivities(launcher, 0)) {
                String name = info.activityInfo.packageName;
                if (!info.activityInfo.exported || getPackageName().equals(name) || !seen.add(name)) continue;
                String component = new ComponentName(name, info.activityInfo.name).flattenToString();
                App app = new App(name, component, info.loadLabel(getPackageManager()).toString(), info.loadIcon(getPackageManager()));
                int flags = info.activityInfo.applicationInfo.flags;
                app.system = (flags & android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0
                    && (flags & android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
                loaded.add(app);
            }
            // Apps without a launcher icon (게임 지원, ...): listed under 시스템 앱 표시; a package is enough there, but
            // 연결 앱 / 두 번 누르면 열 앱 need an activity to start, so those lists keep launcher apps only.
            if (pick == 0 || pick == PICK_ROTATION)
                for (android.content.pm.ApplicationInfo info : getPackageManager().getInstalledApplications(0)) {
                    if (getPackageName().equals(info.packageName) || !seen.add(info.packageName)) continue;
                    App app = new App(info.packageName, info.packageName, info.loadLabel(getPackageManager()).toString(),
                        info.loadIcon(getPackageManager()));
                    app.system = true;
                    loaded.add(app);
                }
            Collator order = Collator.getInstance();
            loaded.sort((a, b) -> order.compare(a.label, b.label));
            runOnUiThread(() -> {
                if (isDestroyed()) return;
                apps.clear();
                apps.addAll(loaded);
                render();
            });
        }, "TouchAppsLoad").start();
    }

    /** Only the legacy "nothing" choice is outside Google actions. */
    private List<App> builtIns() {
        List<App> entries = new ArrayList<>();
        if (pick == PICK_DOUBLE) entries.add(new App(null, KEY_NONE, NONE_LABEL, tinted("ic_nav_home", false)));
        return entries;
    }

    /** 구글 기능: Circle to Search, both Gemini variants and the other Google actions, for every picker. */
    private List<App> googleEntries() {
        List<App> entries = new ArrayList<>();
        entries.add(new App(null, KEY_CTS, CTS_LABEL, googleIcon()));
        for (String key : GoogleAction.ALL)
            entries.add(new App(null, key, GoogleAction.label(key), googleIcon()));
        return entries;
    }

    private Drawable googleIcon() {
        try { return getPackageManager().getApplicationIcon(ShizukuSetup.GOOGLE); }
        catch (android.content.pm.PackageManager.NameNotFoundException missing) { return tinted("ic_tile_search", true); }
    }

    private Drawable tinted(String name, boolean shown) {
        int id = getResources().getIdentifier(name, "drawable", getPackageName());
        if (id == 0 || !shown) return new android.graphics.drawable.ColorDrawable(0); // blank slot keeps the rows aligned
        Drawable icon = getDrawable(id).mutate();
        icon.setTint(secondary);
        return icon;
    }

    private boolean matches(App app) {
        if (app.system && !showSystem && !kept(app)) return false;
        return query.isEmpty() || app.label.toLowerCase(Locale.ROOT).contains(query);
    }

    /** A system app already chosen or set stays listed while system apps are hidden. */
    private boolean kept(App app) {
        if (pick == PICK_RENDER_SCALE) return RenderScale.managed(this, app.name);
        return pick == 0 ? chosen.contains(app.name) : pick == PICK_ROTATION ? rotations.containsKey(app.name) : isCurrent(app);
    }

    private void render() {
        if (apps.isEmpty()) return;
        list.removeAllViews();
        if (pick == PICK_ROTATION) { renderRotation(); return; }
        if (pick == PICK_RENDER_SCALE) {
            List<App> managed = new ArrayList<>(), others = new ArrayList<>();
            for (App app : apps) if (matches(app)) (kept(app) ? managed : others).add(app);
            if (managed.isEmpty() && others.isEmpty()) none();
            else {
                section("설정한 앱", managed);
                section(managed.isEmpty() ? "앱" : "다른 앱", others);
            }
            return;
        }
        if (pick != 0) { renderPick(); return; }
        // Chosen apps (as they were when the screen opened or the search changed), then the rest, filtered by the search.
        List<App> on = new ArrayList<>(), off = new ArrayList<>();
        for (App app : apps) {
            if (!matches(app)) continue;
            (chosen.contains(app.name) ? on : off).add(app);
        }
        if (on.isEmpty() && off.isEmpty()) { none(); return; }
        section("선택한 앱", on);
        section(on.isEmpty() ? "앱" : "다른 앱", off);
    }

    private void connectRenderScale() {
        try {
            if (ShizukuSetup.running()) rikka.shizuku.Shizuku.requestPermission(ShizukuSetup.PERMISSION_REQUEST);
            else {
                Intent manager = getPackageManager().getLaunchIntentForPackage(ShizukuSetup.PACKAGE);
                if (manager != null) startActivity(manager);
                else android.widget.Toast.makeText(this, "Shizuku를 설치하고 실행해주세요.", android.widget.Toast.LENGTH_LONG).show();
            }
        } catch (RuntimeException | LinkageError unavailable) {
            android.widget.Toast.makeText(this, "Shizuku에 연결하지 못했습니다.", android.widget.Toast.LENGTH_SHORT).show();
        }
    }

    private void readRenderScale() {
        if (scaleBusy) return;
        if (!ShizukuSetup.granted()) {
            renderScale = null;
            scaleStatus.setText("Shizuku 연결 및 권한 필요 ›");
            render();
            return;
        }
        updateRenderScale(null, RenderScale.DEFAULT, null);
    }

    private void updateRenderScale(App app, int percent, Consumer<String> complete) {
        if (scaleBusy) return;
        scaleBusy = true;
        scaleStatus.setText(app == null ? "배율을 확인하는 중…" : app.label + " 배율을 적용하는 중…");
        new Thread(() -> {
            RenderScale.State state = null;
            String problem = null;
            try { state = app == null ? RenderScale.read() : RenderScale.change(this, app.name, percent); }
            catch (java.io.IOException failure) {
                problem = failure.getMessage() == null ? "배율을 확인하거나 적용하지 못했습니다." : failure.getMessage();
            }
            RenderScale.State result = state;
            String error = problem;
            runOnUiThread(() -> {
                scaleBusy = false;
                if (isFinishing() || isDestroyed()) return;
                renderScale = result;
                scaleStatus.setText(error != null ? error + " · 다시 확인 ›"
                    : app == null ? "배율을 바꿀 앱을 선택하세요."
                    : app.label + (percent != RenderScale.DEFAULT ? " 배율 설정 완료 · 앱을 다시 열어주세요"
                        : result.overrides(app.name).isEmpty() ? " 기본 배율 복원 완료" : " OpdCTS 배율 해제 · 외부 설정 유지"));
                render();
                if (complete != null) complete.accept(error);
            });
        }, "PadRenderScale").start();
    }

    private String scaleLabel(App app) {
        if (renderScale == null) return "확인 필요";
        int percent = renderScale.percent(app.name);
        if (percent == 0) return "외부 설정";
        if (percent == RenderScale.DEFAULT && RenderScale.managed(this, app.name)
                && !renderScale.overrides(app.name).isEmpty()) return "복원 필요";
        return percent == RenderScale.DEFAULT ? "기본" : percent + "%";
    }

    private void scaleDialog(App app) {
        if (scaleBusy) return;
        if (!ShizukuSetup.granted()) { connectRenderScale(); return; }
        if (renderScale == null) { readRenderScale(); return; }
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(app.label);
        var ui = builder.getContext();
        LinearLayout panel = new LinearLayout(ui);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(8), dp(24), 0);
        TextView value = new TextView(ui);
        value.setTextSize(28); value.setTypeface(null, Typeface.BOLD);
        value.setGravity(Gravity.CENTER);
        panel.addView(value);
        SeekBar slider = new SeekBar(ui);
        slider.setMax(RenderScale.DEFAULT_SLIDER_STEP);
        slider.setKeyProgressIncrement(1);
        slider.setContentDescription("렌더링 해상도 배율");
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barParams.topMargin = dp(8); barParams.bottomMargin = dp(12);
        panel.addView(slider, barParams);
        TextView note = new TextView(ui);
        note.setTextSize(14); note.setTextColor(secondary);
        panel.addView(note);

        AlertDialog dialog = builder.setView(panel).setNegativeButton("닫기", null)
            .setNeutralButton("기본값 (100%)", null).create();
        Consumer<Integer> showPercent = percent -> {
            String label = percent + "%";
            value.setText(label);
            slider.setStateDescription(label);
        };
        Runnable refresh = () -> {
            boolean known = renderScale != null;
            boolean editable = known && RenderScale.editable(this, renderScale, app.name);
            int percent = known ? renderScale.percent(app.name) : 0;
            slider.setEnabled(editable);
            slider.setVisibility(percent == 0 ? View.INVISIBLE : View.VISIBLE);
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(known && RenderScale.managed(this, app.name));
            if (percent != 0) {
                slider.setProgress(RenderScale.stepForPercent(percent));
                showPercent.accept(percent);
            } else {
                String status = known ? "외부 설정" : "확인 필요";
                value.setText(status);
                slider.setStateDescription(status);
            }
            note.setText(editable ? "30~90%는 5% 단위로 조절합니다. 기본값은 100%입니다."
                : "이 앱에는 별도의 시스템 배율 설정이 있습니다.");
        };
        Consumer<Integer> apply = percent -> {
            if (scaleBusy || renderScale == null) return;
            if (percent == renderScale.percent(app.name)
                    && (percent != RenderScale.DEFAULT || !RenderScale.managed(this, app.name))) return;
            slider.setEnabled(false);
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setEnabled(false);
            note.setText("배율을 적용하는 중…");
            updateRenderScale(app, percent, error -> {
                if (!dialog.isShowing()) return;
                refresh.run();
                if (error != null) note.setText(error);
            });
        };
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;
            @Override public void onProgressChanged(SeekBar seekBar, int step, boolean fromUser) {
                if (!fromUser) return;
                int percent = RenderScale.percentForStep(step);
                showPercent.accept(percent);
                if (!dragging) apply.accept(percent);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar seekBar) {
                dragging = false;
                apply.accept(RenderScale.percentForStep(seekBar.getProgress()));
            }
        });
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> apply.accept(RenderScale.DEFAULT));
            refresh.run();
        });
        dialog.show();
    }

    /** Single choice: the current choice, then the built-ins (Circle to Search at the top, user request), then the rest. */
    private void renderPick() {
        List<App> selected = new ArrayList<>(), quick = new ArrayList<>(), google = new ArrayList<>(), others = new ArrayList<>();
        for (App app : builtIns()) {
            if (!matches(app)) continue;
            (app.key.equals(current) ? selected : quick).add(app);
        }
        for (App app : googleEntries()) {
            if (!matches(app)) continue;
            (app.key.equals(current) ? selected : google).add(app);
        }
        for (App app : apps) {
            if (!matches(app)) continue;
            (isCurrent(app) ? selected : others).add(app);
        }
        if (selected.isEmpty() && quick.isEmpty() && google.isEmpty() && others.isEmpty()) { none(); return; }
        section("선택한 앱", selected);
        section("빠른 실행", quick);
        section("구글 기능", google);
        section("다른 앱", others);
    }

    /** Rotation: "모든 앱", then the apps with a mode of their own, then the rest. */
    private void renderRotation() {
        List<App> all = new ArrayList<>(), set = new ArrayList<>(), others = new ArrayList<>();
        App global = new App(null, KEY_ALL, "모든 앱", tinted("ic_nav_home", true));
        if (matches(global)) all.add(global);
        for (App app : apps) {
            if (!matches(app)) continue;
            (rotations.containsKey(app.name) ? set : others).add(app);
        }
        if (all.isEmpty() && set.isEmpty() && others.isEmpty()) { none(); return; }
        section("전체", all);
        section("설정한 앱", set);
        section("다른 앱", others);
    }

    private int rotation(App app) {
        if (KEY_ALL.equals(app.key)) return BarService.forcedRotation(this);
        Integer mode = rotations.get(app.name);
        return mode == null ? BarService.ROTATION_DEFAULT : mode;
    }

    /** 기본 for an app = no entry (the "모든 앱" mode applies). */
    private void rotationDialog(App app, TextView value) {
        boolean all = KEY_ALL.equals(app.key);
        String[] labels = {all ? "기본 (강제하지 않음)" : "기본 ('모든 앱' 설정 따름)", ROTATION_LABELS[1], ROTATION_LABELS[2]};
        new android.app.AlertDialog.Builder(this).setTitle(app.label)
            .setSingleChoiceItems(labels, rotation(app), (dialog, mode) -> {
                // Same gate as the other log-driven switches: the app in front is known only from the device log.
                if (!all && mode != BarService.ROTATION_DEFAULT && !BarService.logsPermitted(this)) {
                    dialog.dismiss();
                    android.widget.Toast.makeText(this, "앱별 설정은 기기 로그 권한이 필요합니다.\n최초 ADB 설정 안내를 확인해주세요.",
                        android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                if (all) preferences.edit().putInt(BarService.ROTATION_FORCE, mode).apply();
                else {
                    BarService.rotationApp(this, app.name, mode);
                    rotations = BarService.rotationApps(this);
                }
                value.setText(rotationLabel(app));
                BarService.refreshConfiguration();
                dialog.dismiss();
                if (mode == BarService.ROTATION_DEFAULT) return;
                if (!BootRecovery.permitted(this)) { // the system rotation setting is a secure-settings write
                    android.widget.Toast.makeText(this, "보안 설정 쓰기 권한이 필요합니다.\n최초 ADB 설정 안내를 확인해주세요.",
                        android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                if (!BarService.rotationPermitted(this)) { // onResume applies it once allowed
                    android.widget.Toast.makeText(this, "전체 화면을 감지하려면 '다른 앱 위에 표시' 권한이 필요합니다.",
                        android.widget.Toast.LENGTH_LONG).show();
                    startActivity(new Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        android.net.Uri.parse("package:" + getPackageName())));
                    return;
                }
                if (!BarService.serviceRunning())
                    android.widget.Toast.makeText(this, "접근성에서 OpdCTS가 켜져 있어야 적용됩니다.", android.widget.Toast.LENGTH_LONG).show();
                // As SetupActivity.approveIfNeeded: the first per-app mode turns the log on, so ask for the approval.
                else if (!all && BarService.granted(this) && BarService.logState() == LogSession.OFF) BarService.requestApproval(this);
            })
            .setNegativeButton("닫기", null).show();
    }

    private String rotationLabel(App app) {
        int mode = rotation(app);
        return mode == BarService.ROTATION_DEFAULT && !KEY_ALL.equals(app.key) ? "" : ROTATION_LABELS[Math.min(Math.max(mode, 0), 2)];
    }

    private void none() {
        TextView none = new TextView(this);
        none.setText("검색 결과가 없습니다."); none.setTextSize(15); none.setTextColor(secondary);
        none.setPadding(dp(4), dp(24), 0, 0);
        list.addView(none);
    }

    private void section(String label, List<App> section) {
        if (section.isEmpty()) return;
        TextView header = new TextView(this);
        header.setText(label); header.setTextSize(17); header.setTextColor(primary);
        header.setTypeface(null, Typeface.BOLD);
        header.setPadding(dp(8), dp(24), 0, dp(10));
        list.addView(header);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(round(cardColor, dp(20)));
        card.setPadding(dp(8), dp(6), dp(8), dp(6));
        int columns = getResources().getConfiguration().screenWidthDp >= 720 ? 2 : 1;
        LinearLayout row = null;
        for (int i = 0; i < section.size(); i++) {
            if (i % columns == 0) {
                row = new LinearLayout(this);
                card.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            }
            row.addView(cell(section.get(i)), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        // Keep the last cell half width when the count is odd.
        if (row != null && section.size() % columns != 0) row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        list.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private View cell(App app) {
        LinearLayout cell = new LinearLayout(this);
        cell.setGravity(Gravity.CENTER_VERTICAL);
        cell.setMinimumHeight(dp(72));
        cell.setPadding(dp(12), dp(6), dp(12), dp(6));
        cell.setBackground(getDrawable(rippleId()));
        ImageView icon = new ImageView(this);
        icon.setImageDrawable(app.icon);
        cell.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView name = new TextView(this);
        // The package after the name, smaller and gray (user request); built-in choices have none.
        android.text.SpannableStringBuilder title = new android.text.SpannableStringBuilder(app.label);
        if (app.name != null) {
            int start = title.length();
            title.append("  ").append(app.name);
            title.setSpan(new android.text.style.RelativeSizeSpan(0.75f), start, title.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            title.setSpan(new android.text.style.ForegroundColorSpan(secondary), start, title.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        name.setText(title); name.setTextSize(17); name.setTextColor(primary);
        name.setSingleLine(true); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(dp(16), 0, dp(12), 0);
        cell.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (pick == PICK_ROTATION || pick == PICK_RENDER_SCALE) {
            TextView value = new TextView(this);
            value.setText(pick == PICK_RENDER_SCALE ? scaleLabel(app) : rotationLabel(app));
            value.setTextSize(15); value.setTextColor(secondary);
            cell.addView(value);
            cell.setContentDescription(app.label);
            cell.setOnClickListener(v -> { if (pick == PICK_RENDER_SCALE) scaleDialog(app); else rotationDialog(app, value); });
            return cell;
        }
        CompoundButton mark = pick != 0 ? new RadioButton(this) : new Switch(this);
        mark.setChecked(pick != 0 ? isCurrent(app) : chosen.contains(app.name));
        mark.setClickable(false); mark.setFocusable(false); // the whole cell toggles
        cell.addView(mark);
        cell.setContentDescription(app.label);
        cell.setOnClickListener(v -> {
            if (pick != 0) { choose(app); return; }
            boolean now = !chosen.contains(app.name);
            if (now) chosen.add(app.name); else chosen.remove(app.name);
            mark.setChecked(now);
            preferences.edit().putStringSet(BarService.TOUCH_APPS, new HashSet<>(chosen)).apply();
            BarService.refreshConfiguration();
        });
        return cell;
    }

    /** The current choice: its exact component, or (after an app update renamed its launcher activity) its package. */
    private boolean isCurrent(App app) {
        return app.key.equals(current) || (app.name != null && current.startsWith(app.name + "/"));
    }

    /** Single choice: saved as SetupActivity's dialog did, then back to the settings screen. */
    private void choose(App app) {
        SharedPreferences.Editor edit = preferences.edit();
        if (pick == PICK_POWER || pick == PICK_BRIDGE) {
            String target = pick == PICK_POWER ? BarService.POWER_TARGET : BarService.BRIDGE_TARGET;
            String label = pick == PICK_POWER ? BarService.POWER_TARGET_LABEL : BarService.BRIDGE_TARGET_LABEL;
            // Gemini variants stay explicit so each trigger keeps its own lock policy; Bridge Search is the default.
            if (pick == PICK_BRIDGE && GoogleAction.SEARCH.equals(app.key)) edit.remove(target).remove(label);
            else edit.putString(target, app.key).putString(label, app.label);
        } else if (pick == PICK_DOUBLE) {
            if (KEY_NONE.equals(app.key)) edit.remove(BarService.POWER_DOUBLE_TARGET).remove(BarService.POWER_DOUBLE_LABEL);
            else edit.putString(BarService.POWER_DOUBLE_TARGET, app.key).putString(BarService.POWER_DOUBLE_LABEL, app.label);
        } else if (KEY_CTS.equals(app.key)) edit.remove(MainActivity.TARGET_COMPONENT).remove(MainActivity.TARGET_LABEL);
        else edit.putString(MainActivity.TARGET_COMPONENT, app.key).putString(MainActivity.TARGET_LABEL, app.label);
        edit.apply();
        if (pick == PICK_DOUBLE) BarService.refreshConfiguration();
        setResult(RESULT_OK);
        finish();
    }

    private int rippleId() {
        android.util.TypedValue value = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, value, true);
        return value.resourceId;
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color); shape.setCornerRadius(radius);
        return shape;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    /** text with every occurrence of each word in bold (user request: the key words of the rotation descriptions). */
    static CharSequence bold(CharSequence text, String... words) {
        android.text.SpannableStringBuilder marked = new android.text.SpannableStringBuilder(text);
        String plain = text.toString();
        for (String word : words)
            for (int at = plain.indexOf(word); at >= 0; at = plain.indexOf(word, at + word.length()))
                marked.setSpan(new android.text.style.StyleSpan(Typeface.BOLD), at, at + word.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return marked;
    }
}
