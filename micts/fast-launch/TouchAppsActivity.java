package dev.padhelper.fastcts;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ComponentName;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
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
import java.io.IOException;
import java.text.Collator;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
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
    static final int PICK_DEBLOAT = 7, PICK_CUTOUT = 8;
    /** Keys of the built-in choices: Circle to Search is the empty component, as MainActivity.cts reads it. */
    private static final String KEY_CTS = "", KEY_NONE = "\u0000none", KEY_ALL = "\u0000all";
    private static final String CTS_LABEL = "서클 투 서치", NONE_LABEL = "아무것도 하지 않기";

    private static final class App {
        final String name, key, label;
        final Drawable icon;
        /** Preinstalled and never updated (Settings, Camera, ...): hidden unless 시스템 앱 표시. */
        boolean system;
        boolean essentialApp;
        boolean reinstallable = true;
        Debloat.State state = Debloat.State.ACTIVE;
        Debloat.Entry debloat = Debloat.UNKNOWN;
        /** name: package (multi mode); key: launcher component, or KEY_CTS / KEY_NONE (single mode). */
        App(String name, String key, String label, Drawable icon) { this.name = name; this.key = key; this.label = label; this.icon = icon; }
    }
    static final String SHOW_SYSTEM = "app_list_show_system";
    static final String DEBLOAT_SHOW_SYSTEM = "debloat_show_system";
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
    private TextView debloatStatus;
    private static final String[] DEBLOAT_TABS = {"사용 중", "일시중지", "비활성화", "제거됨"};
    private static final String SUSPENDED_NOTE = "일시중지 중에는 앱 화면을 열 수 없고 알림이 숨겨집니다. '사용 재개'로 되돌릴 수 있습니다. "
        + "(ColorOS 앱 서랍에서 아이콘을 완전히 숨기려면 비활성화 또는 제거를 사용하세요.)";
    private static final String DISABLE_HOW = "먼저 일시중지한 뒤 비활성화를 시도합니다. "
        + "ColorOS가 비활성화를 막으면 일시중지 상태로 유지됩니다. 앱과 데이터는 삭제되지 않습니다.";
    private static final String UNINSTALL_HOW = "일시중지 → 비활성화 → 제거 순서로 시도해 적용 가능한 가장 강한 상태로 전환합니다. "
        + "시스템 기본 앱은 '제거됨' 탭에서 언제든 다시 설치할 수 있습니다.";
    /** Debloat tab: index of Debloat.State (사용 중, 일시중지, 비활성화, 제거됨). */
    private int debloatTab;
    /** Checked packages in the current tab (kept across rotation). */
    private final Set<String> selected = new HashSet<>();
    /** Selected UDL level filters (empty = show all levels). */
    private final Set<Debloat.Level> levelFilter = new HashSet<>();
    private final List<TextView> tabViews = new ArrayList<>();
    private final List<TextView> filterViews = new ArrayList<>();
    private LinearLayout debloatBar;
    private final List<android.widget.Button> debloatButtons = new ArrayList<>();
    private AlertDialog debloatResultDialog;
    // One debloat job per process (main thread only), so rotation neither loses the result nor starts a second batch:
    // debloatJob = progress line while running, debloatDone = result not yet shown, debloatHost = the resumed screen.
    // debloatDoneId: the journal batch of debloatDone; debloatClearedId: acknowledged here even if its clear failed.
    private static String debloatJob, debloatDone;
    private static long debloatDoneId, debloatClearedId;
    private static TouchAppsActivity debloatHost;
    /** Debloat list: the app-list permission prompt is open (no load until it answers); resumed; a load is running. */
    private boolean appListPending, resumed, loadingApps;
    /** Only the newest load is applied; dialogs opened for an older list do nothing. */
    private int loadGeneration;
    /** Debloat, after rotation: scroll anchor and open prompt, applied once after the first load (dropped on tab/search change). */
    private Bundle pendingRestore;
    /** The one open detail/confirm prompt and what it was opened for (kind, app, state or tab, targets). */
    private AlertDialog debloatPrompt;
    private Bundle promptState;
    private ScrollView scroll;
    private EditText searchField;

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
        else if (pick == PICK_CUTOUT) chosen.addAll(Tweaks.cutoutApps(this));
        else if (pick == 0) chosen.addAll(BarService.touchApps(this));
        if (state != null && pick == PICK_DEBLOAT) {
            debloatTab = Math.min(Math.max(state.getInt("debloat_tab"), 0), DEBLOAT_TABS.length - 1);
            List<String> kept = state.getStringArrayList("debloat_selected");
            if (kept != null) selected.addAll(kept);
            int[] savedLevels = state.getIntArray("debloat_levels");
            if (savedLevels != null) {
                Debloat.Level[] levels = Debloat.Level.values();
                for (int ord : savedLevels) if (ord >= 0 && ord < levels.length) levelFilter.add(levels[ord]);
            }
            pendingRestore = state.getBundle("debloat_view");
        }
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
            boolean debloat = pick == PICK_DEBLOAT;
            view.setPadding(dp(20) + bars.left, bars.top, dp(20) + bars.right, debloat ? bars.bottom : 0);
            if (list != null && !debloat) list.setPadding(0, 0, 0, bars.bottom + dp(16));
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
            : pick == PICK_RENDER_SCALE ? "앱별 렌더링 해상도 조절"
            : pick == PICK_DEBLOAT ? "디블로트"
            : pick == PICK_CUTOUT ? "상하 회전 호환성 개선" : "하단 영역 인식 강제 사용 앱");
        title.setTextSize(22); title.setTextColor(primary);
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(16), 0, 0, 0);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        String systemPreference = pick == PICK_DEBLOAT ? DEBLOAT_SHOW_SYSTEM : SHOW_SYSTEM;
        showSystem = preferences.getBoolean(systemPreference, pick == PICK_DEBLOAT);
        Switch system = new Switch(this);
        system.setText("시스템 앱 표시"); system.setTextSize(15); system.setTextColor(secondary);
        system.setSwitchPadding(dp(8));
        system.setChecked(showSystem);
        system.setOnCheckedChangeListener((button, checked) -> {
            showSystem = checked;
            pendingRestore = null;
            preferences.edit().putBoolean(systemPreference, checked).apply();
            render();
        });
        top.addView(system);
        root.addView(top);

        // Search: a rounded pill.
        EditText search = new EditText(this);
        search.setHint(pick == PICK_DEBLOAT ? "앱 이름 또는 패키지로 검색" : "앱 이름으로 검색");
        search.setSingleLine(true); search.setTextSize(17);
        search.setBackground(round(cardColor, dp(28)));
        search.setPadding(dp(20), dp(14), dp(20), dp(14));
        Drawable glass = getDrawable(android.R.drawable.ic_menu_search);
        if (glass != null) {
            glass = glass.mutate(); glass.setTint(secondary);
            glass.setBounds(0, 0, dp(24), dp(24));
            search.setCompoundDrawablesRelative(glass, null, null, null);
            search.setCompoundDrawablePadding(dp(10));
        }
        if (state != null && pick == PICK_DEBLOAT) {
            search.setText(state.getString("debloat_search", ""));
            query = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        }
        searchField = search;
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                pendingRestore = null;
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
            : pick == PICK_DEBLOAT ? "여러 앱을 한 번에 처리하려면 체크하세요. 앱을 누르면 자세한 안내가 나옵니다. 분류는 Universal Debloat List의 커뮤니티 평가입니다."
            : pick == PICK_CUTOUT ? "상하 회전 상태에서 일부 앱에 검은색 레터박스가 나타나는 현상을 개선합니다.\n변경 후 해당 앱을 다시 열어주세요."
            : "켠 앱이 화면에 있을 때만 ColorOS 기본 바 대신 하단 터치 영역으로 실행합니다.");
        if (pick == PICK_ROTATION) hint.setText(bold(hint.getText(), "전체 화면", "다른 앱 위에 표시", "기기 로그"));
        hint.setTextSize(14); hint.setTextColor(secondary);
        hint.setPadding(dp(4), dp(12), dp(4), 0);
        root.addView(hint);
        if (pick == PICK_CUTOUT) {
            LinearLayout panel = new LinearLayout(this);
            panel.setOrientation(LinearLayout.VERTICAL);
            panel.setBackground(round(cardColor, dp(18)));
            panel.setPadding(dp(16), dp(10), dp(16), dp(12));
            Switch autoSwitch = new Switch(this);
            autoSwitch.setText("새 앱 설치 시 자동 등록");
            autoSwitch.setTextSize(16);
            autoSwitch.setTextColor(primary);
            autoSwitch.setMinHeight(dp(44));
            autoSwitch.setChecked(Tweaks.cutoutAuto(this));
            autoSwitch.setOnCheckedChangeListener((btn, checked) -> {
                if (checked && !BootRecovery.permitted(this)) {
                    btn.setChecked(false);
                    android.widget.Toast.makeText(this, "보안 설정 쓰기 권한(최초 ADB 설정)이 필요합니다.", android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                Tweaks.setCutoutAuto(this, checked);
            });
            panel.addView(autoSwitch, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout actions = new LinearLayout(this);
            actions.setPadding(0, dp(6), 0, 0);
            TextView enableAll = new TextView(this);
            enableAll.setText("서드파티 전체 켜기"); enableAll.setTextSize(14); enableAll.setTextColor(0xFFFFFFFF);
            enableAll.setTypeface(null, Typeface.BOLD); enableAll.setGravity(Gravity.CENTER);
            enableAll.setBackground(round(0xFF0A84FF, dp(14)));
            enableAll.setPadding(dp(12), dp(10), dp(12), dp(10));
            enableAll.setOnClickListener(v -> {
                if (!BootRecovery.permitted(this)) {
                    android.widget.Toast.makeText(this, "보안 설정 쓰기 권한(최초 ADB 설정)이 필요합니다.", android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                Set<String> merged = new HashSet<>(chosen);
                merged.addAll(Tweaks.thirdPartyPackages(this));
                if (!Tweaks.setCutoutApps(this, merged)) {
                    android.widget.Toast.makeText(this, "설정을 적용하지 못했습니다.", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                chosen.clear(); chosen.addAll(merged);
                Tweaks.setCutoutAuto(this, true);
                autoSwitch.setChecked(true);
                render();
                android.widget.Toast.makeText(this, "서드파티 앱 " + chosen.size() + "개 적용 · 실행 중인 앱은 재실행해주세요.", android.widget.Toast.LENGTH_LONG).show();
            });
            LinearLayout.LayoutParams lpOn = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            lpOn.rightMargin = dp(8);
            actions.addView(enableAll, lpOn);
            TextView clearAll = new TextView(this);
            clearAll.setText("전체 해제"); clearAll.setTextSize(14); clearAll.setTextColor(primary);
            clearAll.setTypeface(null, Typeface.BOLD); clearAll.setGravity(Gravity.CENTER);
            clearAll.setBackground(round(pageColor, dp(14)));
            clearAll.setPadding(dp(12), dp(10), dp(12), dp(10));
            clearAll.setOnClickListener(v -> {
                if (!BootRecovery.permitted(this)) {
                    android.widget.Toast.makeText(this, "보안 설정 쓰기 권한(최초 ADB 설정)이 필요합니다.", android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                if (!Tweaks.disableAllCutout(this)) {
                    android.widget.Toast.makeText(this, "설정을 해제하지 못했습니다.", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                chosen.clear();
                autoSwitch.setChecked(false);
                render();
                android.widget.Toast.makeText(this, "모두 해제했습니다.", android.widget.Toast.LENGTH_SHORT).show();
            });
            actions.addView(clearAll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            panel.addView(actions, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            plp.topMargin = dp(10);
            root.addView(panel, plp);
        }
        if (pick == PICK_RENDER_SCALE) {
            scaleStatus = new TextView(this);
            scaleStatus.setTextSize(14); scaleStatus.setTextColor(secondary);
            scaleStatus.setPadding(dp(4), dp(8), dp(4), dp(4));
            scaleStatus.setOnClickListener(v -> {
                if (ShizukuSetup.granted()) readRenderScale();
                else connectShizuku();
            });
            root.addView(scaleStatus);
        }
        if (pick == PICK_DEBLOAT) {
            debloatStatus = new TextView(this);
            debloatStatus.setTextSize(14); debloatStatus.setTextColor(secondary);
            debloatStatus.setPadding(dp(4), dp(8), dp(4), dp(4));
            debloatStatus.setOnClickListener(v -> {
                if (debloatJob == null && !ShizukuSetup.granted()) connectShizuku();
            });
            root.addView(debloatStatus);
            LinearLayout tabs = new LinearLayout(this);
            tabs.setPadding(0, dp(12), 0, 0);
            for (int i = 0; i < DEBLOAT_TABS.length; i++) {
                int tab = i;
                TextView view = new TextView(this);
                view.setText(DEBLOAT_TABS[i]); view.setTextSize(15);
                view.setGravity(Gravity.CENTER);
                view.setPadding(0, dp(10), 0, dp(10));
                view.setOnClickListener(v -> {
                    if (debloatTab == tab) return;
                    debloatTab = tab;
                    pendingRestore = null;
                    selected.clear();
                    syncTabs();
                    render();
                });
                tabViews.add(view);
                tabs.addView(view, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            }
            root.addView(tabs);

            // UDL classification filter chips (추천 / 전문가 / 주의 / 위험 / 미분류)
            LinearLayout filters = new LinearLayout(this);
            filters.setPadding(0, dp(8), 0, dp(4));
            for (Debloat.Level level : Debloat.FILTER_ORDER) {
                TextView chip = new TextView(this);
                chip.setTextSize(13);
                chip.setGravity(Gravity.CENTER);
                chip.setPadding(dp(6), dp(7), dp(6), dp(7));
                chip.setTag(level);
                chip.setOnClickListener(v -> {
                    if (!levelFilter.add(level)) levelFilter.remove(level);
                    pendingRestore = null;
                    syncFilters();
                    render();
                });
                filterViews.add(chip);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                clp.rightMargin = dp(4);
                filters.addView(chip, clp);
            }
            syncFilters();
            root.addView(filters);
        }

        scroll = new ScrollView(this);
        list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        if (pick == PICK_DEBLOAT) {
            debloatBar = new LinearLayout(this);
            debloatBar.setOrientation(LinearLayout.HORIZONTAL);
            debloatBar.setPadding(0, dp(6), 0, dp(4));
            root.addView(debloatBar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            syncTabs();
        }
        loading = new TextView(this);
        loading.setText("앱 목록을 불러오는 중…"); loading.setTextSize(15); loading.setTextColor(secondary);
        loading.setPadding(dp(4), dp(24), 0, 0);
        list.addView(loading);
        root.setBackgroundColor(pageColor); // same surfaces as the settings screen
        setContentView(root);
        SetupActivity.darkBarIcons(getWindow(), pageColor != 0xFF000000); // dark clock on the light page

        // ColorOS 앱 목록 가져오기 (user request: asked when the list opens); the list reloads once it is allowed.
        if (appListPermission() && checkSelfPermission(APP_LIST) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{APP_LIST}, APP_LIST_REQUEST);
            if (pick == PICK_DEBLOAT) { appListPending = true; return; }
        }
        if (pick != PICK_DEBLOAT) load(); // the debloat list loads on every resume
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
        resumed = true;
        if (pick == PICK_ROTATION) BarService.refreshConfiguration();
        if (pick == PICK_RENDER_SCALE) readRenderScale();
        if (debloatStatus != null) {
            debloatHost = this;
            load(); // apps may have changed elsewhere (Settings, another debloater) while away
            showDebloatResult();
        }
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        if (debloatHost == this) debloatHost = null;
    }

    @Override protected void onDestroy() {
        if (debloatResultDialog != null) debloatResultDialog.dismiss(); // kept for the new screen when rotating
        if (debloatPrompt != null) debloatPrompt.dismiss(); // saved in onSaveInstanceState; never acts on dismiss
        super.onDestroy();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (pick != PICK_DEBLOAT) return;
        state.putInt("debloat_tab", debloatTab);
        state.putStringArrayList("debloat_selected", new ArrayList<>(selected));
        int[] savedLevels = new int[levelFilter.size()];
        int li = 0;
        for (Debloat.Level lv : levelFilter) savedLevels[li++] = lv.ordinal();
        state.putIntArray("debloat_levels", savedLevels);
        state.putString("debloat_search", searchField.getText().toString());
        state.putBundle("debloat_view", pendingRestore != null ? pendingRestore : viewState()); // rotated again before restoring
    }

    /** Scroll as the first visible package (offset from the viewport top, raw y as fallback) and the open prompt. */
    private Bundle viewState() {
        Bundle view = new Bundle();
        int y = scroll.getScrollY();
        view.putInt("y", y);
        for (View cell : cells(list, new ArrayList<>())) {
            int top = top(cell);
            if (top + cell.getHeight() > y) { view.putString("anchor", (String) cell.getTag()); view.putInt("offset", top - y); break; }
        }
        if (debloatPrompt != null && debloatPrompt.isShowing() && promptState != null) {
            Bundle prompt = new Bundle(promptState);
            View text = messageScroll(debloatPrompt);
            if (text != null) prompt.putInt("scroll", text.getScrollY());
            view.putBundle("prompt", prompt);
        }
        if (debloatResultDialog != null && debloatResultDialog.isShowing()) {
            View text = messageScroll(debloatResultDialog);
            if (text != null) {
                view.putLong("result_id", debloatDoneId);
                view.putInt("result_scroll", text.getScrollY());
            }
        }
        return view;
    }

    /** Package cells (tagged with their package) in list order. */
    private static List<View> cells(ViewGroup group, List<View> out) {
        for (int i = 0; i < group.getChildCount(); i++) {
            View child = group.getChildAt(i);
            if (child.getTag() instanceof String) out.add(child);
            else if (child instanceof ViewGroup) cells((ViewGroup) child, out);
        }
        return out;
    }

    private int top(View cell) {
        android.graphics.Rect at = new android.graphics.Rect();
        list.offsetDescendantRectToMyCoords(cell, at);
        return at.top;
    }

    private static View messageScroll(AlertDialog dialog) {
        View message = dialog.findViewById(android.R.id.message);
        if (message == null) return null;
        android.view.ViewParent parent = message.getParent();
        while (parent != null && !(parent instanceof ScrollView)) parent = parent.getParent();
        return (View) parent;
    }

    private static void restoreMessageScroll(AlertDialog dialog, int y) {
        View text = messageScroll(dialog);
        if (text == null || y == 0) return;
        if (text.isLaidOut()) {
            text.scrollTo(0, y);
            return;
        }
        text.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View view, int left, int top, int right, int bottom,
                int oldLeft, int oldTop, int oldRight, int oldBottom) {
                view.removeOnLayoutChangeListener(this);
                view.scrollTo(0, y);
            }
        });
    }

    /** Once, after the first load following rotation: same app at the top, then the prompt if its targets still match. */
    private void restoreView(Bundle view) {
        int generation = loadGeneration;
        scroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                if (pendingRestore != view || generation != loadGeneration || !resumed || isFinishing()) return true;
                pendingRestore = null;
                int y = view.getInt("y");
                for (View cell : cells(list, new ArrayList<>()))
                    if (cell.getTag().equals(view.getString("anchor"))) { y = top(cell) - view.getInt("offset"); break; }
                scroll.scrollTo(0, y);
                restorePrompt(view.getBundle("prompt"), generation);
                return true;
            }
        });
    }

    private void restorePrompt(Bundle prompt, int generation) {
        if (prompt == null || debloatJob != null || debloatDone != null) return;
        String kind = prompt.getString("kind");
        if ("batch".equals(kind)) {
            if (prompt.getInt("tab") == debloatTab) {
                int ord = prompt.getInt("action", -1);
                Debloat.Action[] actions = Debloat.Action.values();
                if (ord >= 0 && ord < actions.length) confirmBatch(actions[ord], prompt.getStringArrayList("targets"));
            }
        } else for (App app : apps)
            if (app.name.equals(prompt.getString("app")) && app.state.ordinal() == prompt.getInt("state") && matches(app)) {
                if ("app".equals(kind)) debloatDialog(app);
                else if ("essential".equals(kind) && app.essentialApp && ShizukuSetup.granted()) {
                    int ord = prompt.getInt("action", Debloat.Action.DISABLE.ordinal());
                    Debloat.Action[] actions = Debloat.Action.values();
                    if (ord >= 0 && ord < actions.length) essentialConfirm(app, actions[ord], generation);
                }
                break;
            }
        if (debloatPrompt != null) restoreMessageScroll(debloatPrompt, prompt.getInt("scroll"));
    }

    /** Shows `builder` as the one open prompt, remembered as `state` for rotation. */
    private void prompt(AlertDialog.Builder builder, Bundle state) {
        if (debloatPrompt != null) debloatPrompt.dismiss();
        AlertDialog dialog = builder.create();
        dialog.setOnDismissListener(d -> { if (debloatPrompt == dialog) { debloatPrompt = null; promptState = null; } });
        debloatPrompt = dialog;
        promptState = state;
        dialog.show();
    }

    private static Bundle promptFor(String kind, App app) {
        Bundle state = new Bundle();
        state.putString("kind", kind);
        state.putString("app", app.name);
        state.putInt("state", app.state.ordinal());
        return state;
    }

    @Override public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        if (focused && scaleStatus != null && renderScale == null && ShizukuSetup.granted()) readRenderScale();
        if (focused && debloatStatus != null) syncDebloatStatus();
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request != APP_LIST_REQUEST) return;
        if (pick == PICK_DEBLOAT) {
            appListPending = false;
            if (resumed) {
                load();
                showDebloatResult();
            }
        } else if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) load();
    }

    /** Labels and icons off the main thread (a few hundred apps with 시스템 앱 표시). */
    private void load() {
        if (pick == PICK_DEBLOAT) {
            if (appListPending) return;
            loadingApps = true;
            syncDebloatButton();
        }
        int generation = ++loadGeneration;
        new Thread(() -> {
            List<App> loaded;
            try {
                loaded = pick == PICK_DEBLOAT ? loadDebloatApps() : loadPickerApps();
                Collator order = Collator.getInstance();
                loaded.sort((a, b) -> order.compare(a.label, b.label));
            } catch (RuntimeException unavailable) {
                if (pick != PICK_DEBLOAT) throw unavailable;
                android.util.Log.w("PadDebloat", "Could not refresh app list", unavailable);
                runOnUiThread(() -> {
                    if (isDestroyed() || generation != loadGeneration) return;
                    loadingApps = false;
                    apps.clear();
                    selected.clear();
                    syncDebloatButton();
                    list.removeAllViews();
                    loading.setText("앱 목록을 불러오지 못했습니다. 다시 시도 ›");
                    loading.setOnClickListener(view -> load());
                    list.addView(loading);
                });
                return;
            }
            runOnUiThread(() -> {
                if (isDestroyed() || generation != loadGeneration) return; // a newer load owns the list
                loadingApps = false;
                apps.clear();
                apps.addAll(loaded);
                if (pick == PICK_DEBLOAT) {
                    Set<String> available = new HashSet<>();
                    Debloat.State shown = Debloat.State.values()[debloatTab];
                    for (App app : apps) if (app.state == shown) available.add(app.name);
                    selected.retainAll(available);
                    syncDebloatButton();
                }
                if (pick == PICK_DEBLOAT && apps.isEmpty()) {
                    list.removeAllViews();
                    none();
                } else render();
                if (pick == PICK_DEBLOAT && pendingRestore != null) restoreView(pendingRestore);
            });
        }, "TouchAppsLoad").start();
    }

    private List<App> loadDebloatApps() {
        PackageManager packages = getPackageManager();
        Map<String, Debloat.Entry> entries = Debloat.entries(this);
        Map<String, String> removed = Debloat.removedApps(this);
        String home = Debloat.homePackage(packages);
        List<App> loaded = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (ApplicationInfo info : packages.getInstalledApplications(
                PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_UNINSTALLED_PACKAGES)) {
            String name = info.packageName;
            seen.add(name);
            Debloat.State st = Debloat.state(info);
            if (st != Debloat.State.UNINSTALLED && removed.containsKey(name)) Debloat.forgetRemoved(this, name);
            CharSequence rawLabel = info.loadLabel(packages);
            String label = rawLabel != null && rawLabel.length() > 0 ? rawLabel.toString() : removed.getOrDefault(name, name);
            App app = new App(name, name, label, info.loadIcon(packages));
            app.system = (info.flags & (ApplicationInfo.FLAG_SYSTEM | ApplicationInfo.FLAG_UPDATED_SYSTEM_APP)) != 0;
            app.state = st;
            app.reinstallable = true;
            app.essentialApp = Debloat.essentialApp(this, info, home);
            app.debloat = entries.getOrDefault(name, Debloat.UNKNOWN);
            loaded.add(app);
        }
        // Keep user-installed apps removed via this screen visible in the 제거됨 tab (Canta-style history).
        Drawable fallbackIcon = getDrawable(android.R.drawable.sym_def_app_icon);
        for (Map.Entry<String, String> entry : removed.entrySet()) {
            String name = entry.getKey();
            if (seen.contains(name)) continue;
            App app = new App(name, name, entry.getValue(), fallbackIcon);
            app.system = false;
            app.state = Debloat.State.UNINSTALLED;
            app.reinstallable = false;
            app.debloat = entries.getOrDefault(name, Debloat.UNKNOWN);
            loaded.add(app);
        }
        return loaded;
    }

    private List<App> loadPickerApps() {
        List<App> loaded = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        Intent launcher = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
        for (ResolveInfo info : getPackageManager().queryIntentActivities(launcher, 0)) {
            String name = info.activityInfo.packageName;
            if (!info.activityInfo.exported || getPackageName().equals(name) || !seen.add(name)) continue;
            String component = new ComponentName(name, info.activityInfo.name).flattenToString();
            App app = new App(name, component, info.loadLabel(getPackageManager()).toString(), info.loadIcon(getPackageManager()));
            int flags = info.activityInfo.applicationInfo.flags;
            app.system = (flags & ApplicationInfo.FLAG_SYSTEM) != 0 && (flags & ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0;
            loaded.add(app);
        }
        // Apps without a launcher icon stay in the touch-area and rotation lists only.
        if (pick == 0 || pick == PICK_ROTATION)
            for (ApplicationInfo info : getPackageManager().getInstalledApplications(0)) {
                if (getPackageName().equals(info.packageName) || !seen.add(info.packageName)) continue;
                App app = new App(info.packageName, info.packageName, info.loadLabel(getPackageManager()).toString(),
                    info.loadIcon(getPackageManager()));
                app.system = true;
                loaded.add(app);
            }
        return loaded;
    }

    /** The legacy "nothing" choice, and the experimental 지금 앱 초소형화 for bottom, long press and bridge double press (while on). */
    private List<App> builtIns() {
        List<App> entries = new ArrayList<>();
        if (pick == PICK_DOUBLE) entries.add(new App(null, KEY_NONE, NONE_LABEL, tinted("ic_nav_home", false)));
        if ((pick == PICK_TARGET || pick == PICK_POWER || pick == PICK_BRIDGE) && MiniWindow.on(this)) {
            Drawable icon = getDrawable(android.R.drawable.ic_menu_crop).mutate();
            icon.setTint(secondary);
            entries.add(new App(null, MiniWindow.KEY, MiniWindow.LABEL, icon));
        }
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
        if (pick == PICK_DEBLOAT) {
            if (!levelFilter.isEmpty() && !levelFilter.contains(app.debloat.level())) return false;
            if (app.state != Debloat.State.UNINSTALLED && app.system && !showSystem) return false;
            return query.isEmpty()
                || app.label.toLowerCase(Locale.ROOT).contains(query)
                || app.name.toLowerCase(Locale.ROOT).contains(query);
        }
        if (app.system && !showSystem && !kept(app)) return false;
        return query.isEmpty() || app.label.toLowerCase(Locale.ROOT).contains(query);
    }

    /** A system app already chosen or set stays listed while system apps are hidden. */
    private boolean kept(App app) {
        if (pick == PICK_RENDER_SCALE) return RenderScale.managed(this, app.name);
        return (pick == 0 || pick == PICK_CUTOUT) ? chosen.contains(app.name) : pick == PICK_ROTATION ? rotations.containsKey(app.name) : isCurrent(app);
    }

    private void render() {
        if (apps.isEmpty()) return;
        list.removeAllViews();
        if (pick == PICK_DEBLOAT) {
            Debloat.State shown = Debloat.State.values()[debloatTab];
            if (shown == Debloat.State.SUSPENDED) {
                TextView note = new TextView(this);
                note.setText(SUSPENDED_NOTE); note.setTextSize(14); note.setTextColor(secondary);
                note.setPadding(dp(4), dp(14), dp(4), 0);
                list.addView(note);
            } else if (shown == Debloat.State.UNINSTALLED) {
                TextView note = new TextView(this);
                note.setText("현재 사용자에서 제거된 앱 목록입니다. 시스템 기본 앱은 '다시 설치'로 언제든 복원할 수 있습니다.");
                note.setTextSize(14); note.setTextColor(secondary);
                note.setPadding(dp(4), dp(14), dp(4), 0);
                list.addView(note);
            }
            List<App> matched = new ArrayList<>();
            for (App app : apps) if (app.state == shown && matches(app)) matched.add(app);
            if (matched.isEmpty()) none();
            else {
                String heading = switch (shown) {
                    case ACTIVE -> "사용 중인 앱";
                    case SUSPENDED -> "일시중지된 앱";
                    case DISABLED -> "비활성화된 앱";
                    case UNINSTALLED -> "제거된 앱";
                };
                section(heading + " (" + matched.size() + ")", matched);
            }
            return;
        }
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
        if (pick != 0 && pick != PICK_CUTOUT) { renderPick(); return; }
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

    private void connectShizuku() {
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

    private void syncDebloatStatus() {
        if (debloatJob != null) {
            debloatStatus.setText(debloatJob);
            debloatStatus.setVisibility(View.VISIBLE);
            return;
        }
        boolean granted = ShizukuSetup.granted();
        debloatStatus.setVisibility(granted ? View.GONE : View.VISIBLE);
        debloatStatus.setText("Shizuku 연결 및 권한 필요 ›");
    }

    private void syncFilters() {
        for (TextView chip : filterViews) {
            Debloat.Level level = (Debloat.Level) chip.getTag();
            boolean on = levelFilter.contains(level);
            chip.setText(on ? "✓ " + level.label : level.label);
            chip.setBackground(round(on ? level.badgeColor : cardColor, dp(14)));
            chip.setTextColor(on ? 0xFF25221F : secondary);
            chip.setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
        }
    }

    private void syncTabs() {
        for (int i = 0; i < tabViews.size(); i++) {
            TextView view = tabViews.get(i);
            boolean on = i == debloatTab;
            view.setSelected(on);
            view.setBackground(on ? round(cardColor, dp(20)) : null);
            view.setTextColor(on ? primary.getDefaultColor() : secondary);
            view.setTypeface(null, on ? Typeface.BOLD : Typeface.NORMAL);
        }
        rebuildDebloatBar();
        syncDebloatButton();
    }

    private static Debloat.Action[] actionsForTab(Debloat.State state) {
        return switch (state) {
            case ACTIVE -> new Debloat.Action[]{Debloat.Action.SUSPEND, Debloat.Action.DISABLE, Debloat.Action.UNINSTALL};
            case SUSPENDED -> new Debloat.Action[]{Debloat.Action.UNSUSPEND, Debloat.Action.DISABLE, Debloat.Action.UNINSTALL};
            case DISABLED -> new Debloat.Action[]{Debloat.Action.ENABLE, Debloat.Action.UNINSTALL};
            case UNINSTALLED -> new Debloat.Action[]{Debloat.Action.REINSTALL};
        };
    }

    private void rebuildDebloatBar() {
        if (debloatBar == null) return;
        debloatBar.removeAllViews();
        debloatButtons.clear();
        Debloat.Action[] actions = actionsForTab(Debloat.State.values()[debloatTab]);
        for (int i = 0; i < actions.length; i++) {
            Debloat.Action action = actions[i];
            android.widget.Button btn = new android.widget.Button(this);
            btn.setTag(action);
            btn.setSingleLine(true);
            btn.setTextSize(14);
            btn.setOnClickListener(v -> confirmBatch(action, null));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i + 1 < actions.length) lp.rightMargin = dp(4);
            debloatBar.addView(btn, lp);
            debloatButtons.add(btn);
        }
    }

    private void syncDebloatButton() {
        if (debloatButtons.isEmpty()) return;
        int count = selected.size();
        boolean enabled = count > 0 && debloatJob == null && !loadingApps;
        for (android.widget.Button btn : debloatButtons) {
            Debloat.Action action = (Debloat.Action) btn.getTag();
            btn.setText(count > 0 ? action.label + " (" + count + ")" : action.label);
            btn.setEnabled(enabled);
        }
    }

    /** A dialog opened for list generation `generation` acts only while that list is still the current one. */
    private boolean stale(int generation) {
        if (!loadingApps && generation == loadGeneration && debloatJob == null) return false;
        android.widget.Toast.makeText(this, "앱 목록이 새로 고쳐졌습니다. 다시 선택해주세요.", android.widget.Toast.LENGTH_SHORT).show();
        return true;
    }

    private static boolean isDestructive(Debloat.Action action) {
        return action == Debloat.Action.SUSPEND || action == Debloat.Action.DISABLE || action == Debloat.Action.UNINSTALL;
    }

    private CharSequence withEssentialWarning(String message, String names) {
        if (names.isEmpty()) return message;
        android.text.SpannableStringBuilder text = new android.text.SpannableStringBuilder()
            .append("기기 사용과 복구에 필요한 앱이 포함되어 있습니다.\n")
            .append(names)
            .append("\n변경하면 기기 기능이 중단되거나 이 앱에서 복구할 수 없게 될 수 있습니다. 이 작업으로 발생하는 문제는 사용자의 책임입니다.");
        int red = pageColor == 0xFF000000 ? 0xFFFFA3A3 : 0xFFB91C1C;
        text.setSpan(new android.text.style.ForegroundColorSpan(red), 0, text.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        return text.append("\n\n").append(message);
    }

    private void debloatDialog(App app) {
        if (debloatJob != null || loadingApps) return;
        int generation = loadGeneration;
        Debloat.State state = app.state;
        boolean granted = ShizukuSetup.granted();
        String description = app.debloat.description();
        String message = app.name + "\n분류  " + app.debloat.level().label + "\n\n"
            + (description.isEmpty() ? "등록된 앱별 안내가 없습니다." : "Universal Debloat List 안내\n" + description);
        if (state == Debloat.State.ACTIVE) {
            if (!app.essentialApp) message += "\n\n일시중지·비활성화·제거 시 연결된 기능에도 영향을 줄 수 있습니다.";
            message += "\n\n• 비활성화: " + DISABLE_HOW + "\n• 제거: " + UNINSTALL_HOW;
            if (!app.system) message += "\n• 일반 설치 앱은 제거 시 기기에서 삭제되므로 스토어나 APK로 다시 설치해야 합니다.";
        } else if (state == Debloat.State.SUSPENDED) {
            message += "\n\n" + SUSPENDED_NOTE;
        } else if (state == Debloat.State.UNINSTALLED) {
            message += app.reinstallable
                ? "\n\n시스템에 기본 포함된 앱입니다. '다시 설치'로 원래대로 복원할 수 있습니다."
                : "\n\n일반 설치 앱으로 제거되어 자동 복원할 수 없습니다. 스토어나 APK로 다시 설치해주세요.";
        }
        String essentialName = app.essentialApp ? who(app.label, app.name) : "";
        CharSequence fullMessage = state != Debloat.State.UNINSTALLED
            ? withEssentialWarning(message, essentialName) : message;

        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(app.label);
        if (state == Debloat.State.UNINSTALLED) {
            dialog.setMessage(fullMessage).setNegativeButton("닫기", null);
            if (app.reinstallable) {
                dialog.setPositiveButton(granted ? "다시 설치" : "Shizuku 연결", (p, w) -> {
                    if (!granted || !ShizukuSetup.granted()) connectShizuku();
                    else if (!stale(generation)) processDebloatApps(List.of(app), Debloat.Action.REINSTALL);
                });
            } else {
                dialog.setPositiveButton("기록 지우기", (p, w) -> {
                    Debloat.forgetRemoved(this, app.name);
                    load();
                });
            }
            prompt(dialog, promptFor("app", app));
            return;
        }

        // Compact custom view with scrollable message + direct action buttons (일시중지 / 비활성화 / 제거 / 복구).
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(22), dp(12), dp(22), dp(4));
        ScrollView msgScroll = new ScrollView(this);
        TextView msgView = new TextView(this);
        msgView.setId(android.R.id.message);
        msgView.setText(fullMessage);
        msgView.setTextSize(14);
        msgView.setTextColor(primary);
        msgScroll.addView(msgView);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        container.addView(msgScroll, mlp);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setPadding(0, dp(14), 0, dp(4));
        Debloat.Action[] actions = actionsForTab(state);
        if (!granted) {
            android.widget.Button connect = new android.widget.Button(this);
            connect.setText("Shizuku 연결");
            connect.setOnClickListener(v -> { if (debloatPrompt != null) debloatPrompt.dismiss(); connectShizuku(); });
            actionRow.addView(connect, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        } else {
            for (int i = 0; i < actions.length; i++) {
                Debloat.Action act = actions[i];
                android.widget.Button btn = new android.widget.Button(this);
                btn.setText(act.label);
                btn.setSingleLine(true);
                btn.setTextSize(14);
                btn.setOnClickListener(v -> {
                    if (debloatPrompt != null) debloatPrompt.dismiss();
                    if (!ShizukuSetup.granted()) { connectShizuku(); return; }
                    if (stale(generation)) return;
                    if (app.essentialApp && isDestructive(act)) essentialConfirm(app, act, generation);
                    else processDebloatApps(List.of(app), act);
                });
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (i + 1 < actions.length) blp.rightMargin = dp(4);
                actionRow.addView(btn, blp);
            }
        }
        container.addView(actionRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        dialog.setView(container).setNegativeButton("닫기", null);
        prompt(dialog, promptFor("app", app));
    }

    private void essentialConfirm(App app, Debloat.Action action, int generation) {
        Bundle st = promptFor("essential", app);
        st.putInt("action", action.ordinal());
        String how = action == Debloat.Action.UNINSTALL ? UNINSTALL_HOW
            : action == Debloat.Action.DISABLE ? DISABLE_HOW : SUSPENDED_NOTE;
        prompt(new AlertDialog.Builder(this).setTitle("필수 앱 " + action.label)
            .setMessage(withEssentialWarning(how, who(app.label, app.name)))
            .setNegativeButton("취소", null)
            .setPositiveButton(action.label, (confirm, button) -> {
                if (!stale(generation)) processDebloatApps(List.of(app), action);
            }), st);
    }

    /** expected: after rotation, the saved targets; shown only if the selection still resolves to exactly them. */
    private void confirmBatch(Debloat.Action action, List<String> expected) {
        if (debloatJob != null || loadingApps || selected.isEmpty()) return;
        if (!ShizukuSetup.granted()) { if (expected == null) connectShizuku(); return; }
        int generation = loadGeneration;
        Debloat.State shown = Debloat.State.values()[debloatTab];
        List<App> targets = new ArrayList<>();
        StringBuilder names = new StringBuilder();
        java.util.StringJoiner essentials = new java.util.StringJoiner("\n");
        boolean hasUserUninstall = false;
        for (App app : apps)
            if (app.state == shown && selected.contains(app.name)) {
                if (action == Debloat.Action.REINSTALL && !app.reinstallable) continue;
                targets.add(app);
                names.append("\n• ").append(app.label);
                if (isDestructive(action) && app.essentialApp) essentials.add("• " + who(app.label, app.name));
                if (action == Debloat.Action.UNINSTALL && !app.system) hasUserUninstall = true;
            }
        if (targets.isEmpty()) {
            if (action == Debloat.Action.REINSTALL)
                android.widget.Toast.makeText(this, "다시 설치할 수 있는 시스템 앱이 선택되지 않았습니다.", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        ArrayList<String> keys = new ArrayList<>();
        for (App app : targets) keys.add(app.name);
        if (expected != null && !new HashSet<>(expected).equals(new HashSet<>(keys))) return;
        String detail = action == Debloat.Action.UNINSTALL ? "\n" + UNINSTALL_HOW + "\n"
            : action == Debloat.Action.DISABLE ? "\n" + DISABLE_HOW + "\n" : "";
        if (hasUserUninstall) detail += "※ 일반 설치 앱은 제거 시 기기에서 삭제되며 스토어/APK로 다시 설치해야 합니다.\n";
        String message = targets.size() + "개 앱을 " + action.label + "합니다.\n" + detail + names;
        Bundle state = new Bundle();
        state.putString("kind", "batch");
        state.putInt("tab", debloatTab);
        state.putInt("action", action.ordinal());
        state.putStringArrayList("targets", keys);
        prompt(new AlertDialog.Builder(this).setTitle("선택한 앱 " + action.label).setMessage(withEssentialWarning(message, essentials.toString()))
            .setNegativeButton("취소", null)
            .setPositiveButton(action.label, (prompt, which) -> { if (!stale(generation)) processDebloatApps(targets, action); }), state);
    }

    /** Each package on its own (one failure never stops the rest); the result lists every package. */
    private void processDebloatApps(List<App> targets, Debloat.Action action) {
        List<String[]> names = new ArrayList<>(); // label, package: no App (icon) reference in the worker
        for (App app : targets) names.add(new String[]{app.label, app.name});
        long id = System.currentTimeMillis();
        runDebloat(id, names.size() == 1 ? names.get(0)[0] + " " + action.label + " 중…" : "앱 " + names.size() + "개 " + action.label + " 중…", context -> {
            // Journal first: nothing changes unless the step about to happen is on disk.
            if (!DebloatJournal.start(context, id, action.ordinal(), names))
                return "처리 기록을 저장하지 못해 앱을 변경하지 않았습니다. 저장 공간을 확인한 뒤 다시 시도해주세요.";
            int active = 0, disabled = 0, suspended = 0, uninstalled = 0, failed = 0, done = 0;
            StringBuilder lines = new StringBuilder();
            while (done < names.size()) {
                String[] app = names.get(done);
                if (!DebloatJournal.begin(context, app, names.subList(done + 1, names.size()))) break;
                try {
                    Debloat.State after;
                    String note;
                    switch (action) {
                        case SUSPEND -> { Debloat.Result r = Debloat.suspend(context, app[1]); after = r.state(); note = r.note(); }
                        case DISABLE -> { Debloat.Result r = Debloat.disable(context, app[1]); after = r.state(); note = r.note(); }
                        case UNINSTALL -> { Debloat.Result r = Debloat.uninstall(context, app[1], app[0]); after = r.state(); note = r.note(); }
                        case REINSTALL -> { Debloat.Result r = Debloat.reinstall(context, app[1]); after = r.state(); note = r.note(); }
                        case UNSUSPEND, ENABLE -> {
                            after = action == Debloat.Action.UNSUSPEND ? Debloat.unsuspend(context, app[1]) : Debloat.enable(context, app[1]);
                            note = switch (after) {
                                case ACTIVE -> "";
                                case SUSPENDED -> "일시중지 상태가 남아 있습니다. '일시중지' 탭에서 사용 재개할 수 있습니다.";
                                case DISABLED -> "비활성화 상태가 남아 있습니다. '비활성화' 탭에서 활성화할 수 있습니다.";
                                case UNINSTALLED -> "제거된 상태입니다. '제거됨' 탭에서 다시 설치할 수 있습니다.";
                            };
                        }
                        default -> throw new IOException("지원하지 않는 작업입니다.");
                    }
                    switch (after) {
                        case ACTIVE -> active++;
                        case SUSPENDED -> suspended++;
                        case DISABLED -> disabled++;
                        case UNINSTALLED -> uninstalled++;
                    }
                    lines.append('[').append(DEBLOAT_TABS[after.ordinal()]).append("] ").append(who(app[0], app[1]));
                    if (!note.isEmpty()) lines.append("\n  ").append(note);
                } catch (IOException | RuntimeException failure) {
                    failed++;
                    lines.append("[실패] ").append(who(app[0], app[1])).append("\n  ").append(reason(failure));
                }
                lines.append("\n\n");
                done++;
                if (!DebloatJournal.complete(context, lines.toString())) break;
            }
            if (done < names.size()) {
                lines.append("처리 기록을 저장하지 못해 아래 앱은 변경하지 않았습니다.");
                for (String[] app : names.subList(done, names.size())) lines.append("\n• ").append(who(app[0], app[1]));
                lines.append("\n\n");
            }
            java.util.StringJoiner summary = new java.util.StringJoiner(" · ");
            if (active > 0) summary.add("사용 중 " + active);
            if (uninstalled > 0) summary.add("제거됨 " + uninstalled);
            if (disabled > 0) summary.add("비활성화 " + disabled);
            if (suspended > 0) summary.add("일시중지 " + suspended);
            summary.add("실패 " + failed);
            String result = summary + "\n\n" + lines.toString().trim();
            DebloatJournal.finish(context, id, result); // if this fails, a restart shows the journal as interrupted
            return result;
        });
    }

    /**
     * A batch journaled by a process that died before its result was acknowledged: shown once (the text is saved back
     * so later screens repeat it rather than re-read), with the confirmed results, the interrupted app's state as it is
     * now, and the apps never touched. Display only.
     */
    private void restoreDebloatJournal() {
        android.content.Context context = getApplicationContext();
        DebloatJournal.Saved saved = DebloatJournal.read(context);
        if (saved == null || saved.id() == debloatClearedId) return;
        String text = saved.result();
        if (text == null) {
            Debloat.Action[] actions = Debloat.Action.values();
            Debloat.Action act = actions[Math.min(Math.max(saved.from(), 0), actions.length - 1)];
            StringBuilder lines = new StringBuilder(act.label + " 작업이 중간에 중단되었습니다.\n\n");
            lines.append(saved.lines());
            String[] current = saved.current();
            if (current != null) lines.append("[중단됨] ").append(who(current[0], current[1]))
                .append("\n  현재 상태: ").append(actualState(current[1])).append("\n\n");
            if (!saved.pending().isEmpty()) {
                lines.append("처리하지 않은 앱");
                for (String[] app : saved.pending()) lines.append("\n• ").append(who(app[0], app[1]));
            }
            text = lines.toString().trim();
        }
        debloatDone = text;
        debloatDoneId = saved.id();
    }

    private String actualState(String name) {
        try {
            return DEBLOAT_TABS[Debloat.state(getPackageManager().getApplicationInfo(name,
                PackageManager.MATCH_DISABLED_COMPONENTS | PackageManager.MATCH_UNINSTALLED_PACKAGES)).ordinal()];
        } catch (PackageManager.NameNotFoundException missing) { return "제거됨 (설치되지 않음)"; }
        catch (RuntimeException unavailable) { return "확인하지 못함"; }
    }

    private static String who(String label, String name) { return label + " (" + name + ")"; }

    private static String reason(Exception failure) {
        return failure.getMessage() == null ? "앱 상태를 확인하지 못했습니다." : failure.getMessage();
    }

    /** Runs off the main thread with the application context; the result goes to whichever debloat screen is resumed. */
    private void runDebloat(long id, String progress, java.util.function.Function<android.content.Context, String> job) {
        if (debloatJob != null || debloatDone != null) return;
        debloatJob = progress;
        syncDebloatStatus();
        syncDebloatButton();
        android.content.Context context = getApplicationContext();
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        new Thread(() -> {
            String text;
            try { text = job.apply(context); }
            catch (RuntimeException failure) { text = "처리 중 문제가 발생했습니다.\n" + failure.getMessage(); }
            String result = text;
            main.post(() -> {
                debloatJob = null;
                debloatDone = result;
                debloatDoneId = id;
                if (debloatHost != null) {
                    debloatHost.load();
                    debloatHost.showDebloatResult();
                }
            });
        }, "DebloatApp").start();
    }

    /**
     * Status, then the pending result (or one journaled by a process that died) as a scrollable popup. It stays across
     * rotation (onDestroy's dismiss clears nothing) until the user closes it; only then is that batch's journal cleared.
     */
    private void showDebloatResult() {
        if (!appListPending && debloatJob == null && debloatDone == null) restoreDebloatJournal();
        syncDebloatStatus();
        syncDebloatButton();
        if (debloatDone == null || (debloatResultDialog != null && debloatResultDialog.isShowing())) return;
        if (debloatPrompt != null) debloatPrompt.dismiss(); // one dialog at a time; the prompt's list is stale now
        long id = debloatDoneId;
        android.content.Context context = getApplicationContext();
        Runnable acknowledged = () -> {
            if (debloatDoneId != id) return;
            debloatDone = null;
            debloatClearedId = id;
            DebloatJournal.clear(context, id);
        };
        debloatResultDialog = new AlertDialog.Builder(this).setTitle("처리 결과").setMessage(debloatDone)
            .setPositiveButton("확인", (d, which) -> acknowledged.run())
            .setOnCancelListener(d -> acknowledged.run()).create();
        debloatResultDialog.show();
        if (pendingRestore != null && pendingRestore.getLong("result_id") == id)
            restoreMessageScroll(debloatResultDialog, pendingRestore.getInt("result_scroll"));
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
        if (!ShizukuSetup.granted()) { connectShizuku(); return; }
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
        none.setText(pick == PICK_DEBLOAT && query.isEmpty() ? "표시할 앱이 없습니다." : "검색 결과가 없습니다."); none.setTextSize(15); none.setTextColor(secondary);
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
            title.append(pick == PICK_DEBLOAT ? "\n" : "  ").append(app.name);
            title.setSpan(new android.text.style.RelativeSizeSpan(0.75f), start, title.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            title.setSpan(new android.text.style.ForegroundColorSpan(secondary), start, title.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        name.setText(title); name.setTextSize(17); name.setTextColor(primary);
        if (pick == PICK_DEBLOAT) name.setMaxLines(2);
        else name.setSingleLine(true);
        name.setEllipsize(android.text.TextUtils.TruncateAt.END);
        name.setPadding(dp(16), 0, dp(12), 0);
        cell.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (pick == PICK_DEBLOAT) {
            TextView badge = new TextView(this);
            Debloat.Level level = app.debloat.level();
            badge.setText(level.label);
            badge.setTextSize(13);
            badge.setTextColor(0xFF25221F);
            badge.setBackground(round(level.badgeColor, dp(12)));
            badge.setPadding(dp(8), dp(3), dp(8), dp(3));
            cell.addView(badge);
            android.widget.CheckBox box = new android.widget.CheckBox(this);
            box.setChecked(selected.contains(app.name));
            box.setContentDescription(app.label + " 선택");
            box.setOnCheckedChangeListener((button, checked) -> {
                if (checked) selected.add(app.name); else selected.remove(app.name);
                syncDebloatButton();
            });
            cell.addView(box);
            cell.setTag(app.name); // scroll anchor across rotation
            cell.setOnClickListener(v -> debloatDialog(app));
            return cell;
        }
        if (pick == PICK_ROTATION || pick == PICK_RENDER_SCALE) {
            TextView value = new TextView(this);
            value.setText(pick == PICK_RENDER_SCALE ? scaleLabel(app) : rotationLabel(app));
            value.setTextSize(15); value.setTextColor(secondary);
            cell.addView(value);
            cell.setContentDescription(app.label);
            cell.setOnClickListener(v -> { if (pick == PICK_RENDER_SCALE) scaleDialog(app); else rotationDialog(app, value); });
            return cell;
        }
        boolean multiSwitch = pick == 0 || pick == PICK_CUTOUT;
        CompoundButton mark = !multiSwitch ? new RadioButton(this) : new Switch(this);
        mark.setChecked(!multiSwitch ? isCurrent(app) : chosen.contains(app.name));
        mark.setClickable(false); mark.setFocusable(false); // the whole cell toggles
        cell.addView(mark);
        cell.setContentDescription(app.label);
        cell.setOnClickListener(v -> {
            if (!multiSwitch) { choose(app); return; }
            boolean now = !chosen.contains(app.name);
            if (pick == PICK_CUTOUT) {
                if (!BootRecovery.permitted(this)) {
                    android.widget.Toast.makeText(this, "보안 설정 쓰기 권한(최초 ADB 설정)이 필요합니다.", android.widget.Toast.LENGTH_LONG).show();
                    return;
                }
                Set<String> next = new HashSet<>(chosen);
                if (now) next.add(app.name); else next.remove(app.name);
                if (!Tweaks.setCutoutApps(this, next)) {
                    android.widget.Toast.makeText(this, "설정을 적용하지 못했습니다.", android.widget.Toast.LENGTH_SHORT).show();
                    return;
                }
                chosen.clear(); chosen.addAll(next);
                mark.setChecked(now);
                return;
            }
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
