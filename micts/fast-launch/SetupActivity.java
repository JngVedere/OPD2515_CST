package dev.padhelper.fastcts;

import android.app.*;
import android.content.*;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.*;
import android.text.style.AbsoluteSizeSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;
import android.view.ViewGroup;
import android.widget.*;
import java.text.Collator;
import java.util.*;

public final class SetupActivity extends Activity {
    /** ColorOS "제스처 안내 막대 숨기기" (1 hidden, 0 shown); read only, never written. */
    // The switch "제스처 안내 막대 숨기기" itself (device, 2026-11-21: OFF/ON wrote 0/1 here; navbar_gesture_visibility stayed 1
    // with the bar shown, which made the status a false "오류").
    private static final String GESTURE_BAR = "gesture_side_hide_bar_prevention_enable";
    /** ColorOS taskbar switch (system table, 1 on); read only, never written. */
    static final String TASKBAR = "enable_launcher_taskbar";
    private static final int ERROR_COLOR = 0xFFD93025;
    private TextView status, logStatus, powerStatus, doubleStatus, recentStatus, targetLabel, powerTargetLabel, bridgeTargetLabel;
    private Switch bridgeSwitch;
    /** 두 번 눌러 앱 열기 → 세부 설정: "OpdCTS Bridge APK: 설치됨 / 미설치" and its 삭제 / 설치 button (user request). */
    private TextView bridgeApkState, bridgeApkAction;
    private Boolean bridgeApkPresent;
    private int secondary;
    /** Theme primary text colour with its disabled state, so a disabled slider label looks disabled. */
    private android.content.res.ColorStateList primary;
    private LinearLayout body, warnings, updateBanner, statusCard;
    private LinearLayout homePage, toolsPage, protectionPage, advancedPage, developerPage, settingsPage, navTabs;
    private ShellSession shellSession;
    private ShellPanel shellPanel;
    private HiddenOptionsPanel hiddenOptionsPanel;
    /** Floating tab pill: the sliding recessed well (navWell) under a row of icon tabs (navTabs). */
    private android.widget.FrameLayout navBar;
    private android.view.View navWell;
    /** Surface colors (light/dark): page background, cards, and the fills of buttons inside cards. */
    private boolean night;
    private int pageColor, cardColor, fieldColor;
    private ScrollView pageScroll;
    private android.widget.ImageView homeTab, settingsTab;
    private boolean permissionWarning;
    private static final String TAB_PAGE = "tab_page";
    /** Stable page IDs: keep the existing saved settings page ID when the optional tab is inserted. */
    private static final int HOME = 0, TOOLS = 1, SETTINGS = 2, PROTECTION = 3, DEVELOPER = 4, ADVANCED = 5, PAGES = 6;
    private static final String PROTECTION_MENU = "protection_menu";
    private static final String DEVELOPER_MENU = "developer_menu";
    private static final String ADVANCED_MENU = "advanced_menu";
    private int[] pageOrder = {HOME, TOOLS, PROTECTION, SETTINGS};
    private Switch autoUpdateSwitch;
    /** Where text/toggle/button add views: body, or the current settings card opened by section(). */
    private LinearLayout section;
    private SharedPreferences preferences;
    /** The whole 터치 영역 block: shown only with 하단 영역 인식 (refresh). */
    private LinearLayout touchAreaBlock;
    private Switch runSwitch, tapReplaySwitch, recentSwitch, bootSwitch, powerSwitch, overlaySwitch, miniSwitch, rot180Switch, cutoutSwitch;
    private android.view.View miniSettingsRow;
    private LinearLayout touchAreaOptions, areaCustomization, areaDirections;
    private boolean areaPreviewResumed;
    private boolean areaOrientationRequested;
    private TextView tapReplayStatus;
    private RadioGroup modeGroup;
    private int touchId, colorId;
    private boolean waitingAccessibility;
    /** True while controls are synced from stored state; listeners then must not act as if the user changed them. */
    private boolean syncing;
    /** Touch-area sliders for the current orientation ({x, bottom, width, height}), the hold slider and the Gemini wait slider. */
    private final Slider[] areaSliders = new Slider[4];
    /** Compact (default) hides the card descriptions; Detail shows every one. Per-viewer display preference only. */
    private static final String COMPACT = "compact_ui";
    private final java.util.List<android.view.View> details = new java.util.ArrayList<>();
    private static final String EXPERIMENTAL = "experimental";
    /** One Detail / Compact switch per page title (홈, 도구, 설정; user request), all showing the same setting. */
    private final java.util.List<android.widget.FrameLayout> detailToggles = new java.util.ArrayList<>();
    private final java.util.List<TextView> detailKnobs = new java.util.ArrayList<>();
    /** The Detail / Compact bubble on screen, replaced on the next switch. */
    private android.widget.PopupWindow modeTip;
    private int accent;

    private void showDetails() {
        boolean compact = preferences.getBoolean(COMPACT, true);
        for (android.view.View view : details) view.setVisibility(compact ? android.view.View.GONE : android.view.View.VISIBLE);
        // Detail: theme accent (the switches' color) on the right; Compact: the screen's secondary gray on the left.
        int fill = compact ? secondary : accent;
        for (int i = 0; i < detailKnobs.size(); i++) {
            TextView detailKnob = detailKnobs.get(i);
            android.graphics.drawable.GradientDrawable knob = new android.graphics.drawable.GradientDrawable();
            knob.setColor(fill);
            knob.setCornerRadius(dp(13));
            // Dark theme turns the accent and gray light: pick the label color from the fill so it stays readable.
            detailKnob.setTextColor(android.graphics.Color.luminance(fill) > 0.45f ? 0xFF1F1F24 : 0xFFFFFFFF);
            detailKnob.setBackground(knob);
            detailKnob.setText(compact ? "Compact" : "Detail");
            ((android.widget.FrameLayout.LayoutParams) detailKnob.getLayoutParams()).gravity =
                (compact ? android.view.Gravity.START : android.view.Gravity.END) | android.view.Gravity.CENTER_VERTICAL;
            detailKnob.requestLayout();
            detailToggles.get(i).setContentDescription(compact ? "간단히 보기 켜짐, 눌러서 설명 모두 보기" : "설명 모두 보기 켜짐, 눌러서 간단히 보기");
        }
    }

    /** ON/OFF-style switch: gray outlined capsule, a colored pill with the label on one side (Detail right, Compact left). */
    private android.widget.FrameLayout detailSwitch() {
        android.widget.FrameLayout detailToggle = new android.widget.FrameLayout(this);
        android.graphics.drawable.GradientDrawable capsule = new android.graphics.drawable.GradientDrawable();
        capsule.setColor(0x00000000);
        capsule.setStroke(dp(1), secondary); // same thin gray as the rest of the screen
        capsule.setCornerRadius(dp(16));
        detailToggle.setBackground(capsule);
        detailToggle.setPadding(dp(3), dp(3), dp(3), dp(3));
        TextView detailKnob = new TextView(this);
        detailKnob.setTextSize(12);
        detailKnob.setTypeface(null, android.graphics.Typeface.BOLD);
        detailKnob.setTextColor(0xFFFFFFFF);
        detailKnob.setGravity(android.view.Gravity.CENTER);
        detailToggle.addView(detailKnob, new android.widget.FrameLayout.LayoutParams(dp(66), dp(26)));
        detailToggle.setOnClickListener(v -> {
            boolean compact = !preferences.getBoolean(COMPACT, true);
            preferences.edit().putBoolean(COMPACT, compact).apply();
            showDetails();
            // Same bubble as the (i) marks (user request): names the view just switched to.
            if (modeTip != null) modeTip.dismiss();
            android.widget.PopupWindow tip = showTip(v, compact ? "깔끔한 버전" : "자세한 버전", 0xA8);
            modeTip = tip;
            v.postDelayed(tip::dismiss, 2_000); // brief notice, unlike the (i) bubbles (user request)
        });
        detailToggles.add(detailToggle);
        detailKnobs.add(detailKnob);
        return detailToggle;
    }

    /** Actual display orientation selects the values and the highlighted direction. */
    private final TextView[] areaDirectionButtons = new TextView[2];
    private Slider holdSlider;
    private final BroadcastReceiver serviceState = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) { refresh(); checkBridgeInstallResult(); }
    };
    /**
     * Foreground-only (onStart..onStop): picks up the ColorOS gesture-bar or taskbar switch, or an ADB change, while this
     * screen is visible. One observer for both URIs, so the single unregister in onStop removes both.
     */
    private final ContentObserver gestureBar = new ContentObserver(new Handler(Looper.getMainLooper())) {
        @Override public void onChange(boolean selfChange) { refresh(); showTuning(); } // default width follows the taskbar
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        // Straight to the system page. finishAndRemoveTask: a plain finish left this screen's empty task in recents
        // (device: a blank "Circle-to-Search Trigger" card next to 더 어둡게).
        if (state == null && dimTilePressed(getIntent())) { finishAndRemoveTask(); return; }
        preferences = getSharedPreferences("bar", MODE_PRIVATE);
        shellSession = (ShellSession) getLastNonConfigurationInstance();
        if (shellSession == null) {
            shellSession = new ShellSession();
            if (state != null) shellSession.draft(state.getString("shell_draft", ""));
        }
        pageOrder = navigationOrder();
        areaOrientationRequested = state != null && state.getBoolean("area_orientation_requested");
        waitingAutoStart = state != null && state.getBoolean(WAITING_AUTO_START);
        waitingRelatedStart = state != null && state.getBoolean(WAITING_RELATED_START);
        // Hidden from recents by the task flag, not the manifest: a manifest excludeFromRecents makes ColorOS drop "잠금"
        // from the card menu even while the card is shown (device), so the user could not lock the app.
        applyRecentVisibility();
        setTitle(getApplicationInfo().loadLabel(getPackageManager()));
        if (getActionBar() != null) getActionBar().hide();
        // ColorOS-style surfaces (user request, like 欢太工具箱): light gray page, plain rounded cards, no outlines.
        night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        pageColor = night ? 0xFF000000 : 0xFFF1F2F4;
        cardColor = night ? 0xFF1C1C1E : 0xFFFFFFFF;
        fieldColor = night ? 0xFF2C2C2E : 0xFFF2F3F5;
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        section = body;
        int pad = dp(20);
        body.setPadding(pad, pad, pad, dp(120)); // room below the last card for the floating tab bar
        // The protection page is optional; the other pages retain their existing IDs and content.
        homePage = body;
        toolsPage = new LinearLayout(this);
        toolsPage.setOrientation(LinearLayout.VERTICAL);
        toolsPage.setPadding(pad, pad, pad, dp(120));
        protectionPage = new LinearLayout(this);
        protectionPage.setOrientation(LinearLayout.VERTICAL);
        protectionPage.setPadding(pad, pad, pad, dp(120));
        advancedPage = new LinearLayout(this);
        advancedPage.setOrientation(LinearLayout.VERTICAL);
        advancedPage.setPadding(pad, pad, pad, dp(120));
        developerPage = new LinearLayout(this);
        developerPage.setOrientation(LinearLayout.VERTICAL);
        developerPage.setPadding(pad, pad, pad, dp(120));
        settingsPage = new LinearLayout(this);
        settingsPage.setOrientation(LinearLayout.VERTICAL);
        settingsPage.setPadding(pad, pad, pad, dp(120));
        LinearLayout pages = new LinearLayout(this);
        pages.setOrientation(LinearLayout.VERTICAL);
        pages.addView(homePage);
        pages.addView(toolsPage);
        pages.addView(protectionPage);
        pages.addView(advancedPage);
        pages.addView(developerPage);
        pages.addView(settingsPage);
        pageScroll = new ScrollView(this);
        pageScroll.addView(pages);
        // The tab bar floats over the page as a pill (user request), so the page scrolls under it.
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.setBackgroundColor(pageColor);
        root.addView(pageScroll, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        navBar = new android.widget.FrameLayout(this);
        android.widget.FrameLayout.LayoutParams navParams = new android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            android.view.Gravity.BOTTOM | android.view.Gravity.CENTER_HORIZONTAL);
        root.addView(navBar, navParams);
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            android.graphics.Insets bars = insets.getInsets(android.view.WindowInsets.Type.systemBars()
                | android.view.WindowInsets.Type.displayCutout());
            int keyboard = insets.getInsets(android.view.WindowInsets.Type.ime()).bottom;
            view.setPadding(bars.left, bars.top, bars.right, keyboard);
            navParams.bottomMargin = (keyboard == 0 ? bars.bottom : 0) + dp(12);
            navBar.setLayoutParams(navParams);
            return insets;
        });
        setContentView(root);
        darkBarIcons(getWindow(), !night);
        android.content.res.TypedArray colors = obtainStyledAttributes(new int[]{android.R.attr.textColorSecondary, android.R.attr.textColorPrimaryDisableOnly, android.R.attr.colorAccent});
        secondary = colors.getColor(0, 0xFF808080);
        primary = colors.getColorStateList(1);
        accent = colors.getColor(2, 0xFF4A5A8E);
        colors.recycle();
        buildNavBar(state == null ? HOME : state.getInt(TAB_PAGE, HOME));
        // Title row: app name on the left, the Detail / Compact switch for the card descriptions at the right end.
        TextView title = text(getApplicationInfo().loadLabel(getPackageManager()).toString(), 30);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(night ? 0xFFF2F2F2 : 0xFF1C1C1E);
        body.removeView(title);
        LinearLayout header = new LinearLayout(this);
        header.setPadding(dp(4), dp(28), 0, 0); // large title with room above it
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        header.addView(detailSwitch(), new LinearLayout.LayoutParams(dp(108), dp(32)));
        body.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView tagline = text("ColorOS에서 각종 편의 기능을 사용하세요.", 16);
        tagline.setTextColor(secondary);
        tagline.setPadding(dp(4), dp(6), 0, dp(16));
        // Update banner: filled only when the automatic check on open finds a newer version.
        updateBanner = new LinearLayout(this);
        updateBanner.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable green = new android.graphics.drawable.GradientDrawable();
        green.setColor(0x2622C55E); // Translucent green reads on both light and dark backgrounds.
        green.setStroke(dp(1), UPDATE_COLOR);
        green.setCornerRadius(dp(20));
        updateBanner.setBackground(green);
        updateBanner.setPadding(dp(16), dp(10), dp(8), dp(4));
        updateBanner.setVisibility(android.view.View.GONE);
        LinearLayout.LayoutParams bannerParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bannerParams.topMargin = dp(8);
        body.addView(updateBanner, bannerParams);
        // Warning card: only the missing prerequisites, each row opens where it is fixed. Hidden when nothing is missing.
        warnings = new LinearLayout(this);
        warnings.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable amber = new android.graphics.drawable.GradientDrawable();
        amber.setColor(0x26F59E0B); // Translucent amber reads on both light and dark backgrounds.
        amber.setCornerRadius(dp(20));
        warnings.setBackground(amber);
        warnings.setPadding(dp(18), dp(8), dp(18), dp(8));
        LinearLayout.LayoutParams warningParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        warningParams.topMargin = dp(8);
        body.addView(warnings, warningParams);
        // Status card: one row per pathway plus the recent records; tapping anywhere opens the last-attempt details.
        LinearLayout card = card();
        card.setPadding(dp(16), dp(2), dp(16), dp(2));
        card.setOnClickListener(v -> showAttempts());
        // Fixed summary slots: inactive features keep their row and divider.
        statusCard = card;
        logStatus = cardRow(card, false);
        status = cardRow(card, true);
        powerStatus = cardRow(card, true);
        doubleStatus = cardRow(card, true);
        recentStatus = cardRow(card, true);
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(8); cardParams.bottomMargin = dp(12);
        body.addView(card, cardParams);
        section = body;
        button("기본 어시스턴트 설정", () -> {
            try {
                startActivity(new Intent(Settings.ACTION_VOICE_INPUT_SETTINGS));
                Toast.makeText(this, "디지털 어시스턴트 앱을\nGoogle로 선택해주세요.", Toast.LENGTH_LONG).show();
            }
            catch (ActivityNotFoundException unavailable) {
                Toast.makeText(this, "설정 → 앱 → 기본 앱에서\n디지털 어시스턴트를 Google로 선택해주세요.", Toast.LENGTH_LONG).show();
                startActivity(freshSettings(Settings.ACTION_SETTINGS));
            }
        });
        button("Google 음성 연결 다시 시작", this::repairVoice);
        section("하단 실행");
        runSwitch = toggle("길게 눌러 앱 열기", BarService.enabled(this), (view, checked) -> runChanged(checked));
        divider(section);
        modeGroup = new RadioGroup(this);
        RadioButton touch = phrase(new RadioButton(this)), color = phrase(new RadioButton(this));
        touchId = android.view.View.generateViewId(); colorId = android.view.View.generateViewId();
        touch.setId(touchId); touch.setText("하단 영역 인식"); touch.setTextSize(18); touch.setMinHeight(dp(52));
        color.setId(colorId); color.setText("ColorOS 기본 하단 바 · 로그 감지"); color.setTextSize(18); color.setMinHeight(dp(52));
        modeGroup.addView(touch); modeGroup.addView(color); section.addView(modeGroup);
        modeGroup.check(BarService.nativeMode(this) ? colorId : touchId);
        modeGroup.setOnCheckedChangeListener((group, selected) -> {
            if (syncing) return;
            BarService.setMode(this, selected == colorId ? BarService.NATIVE : BarService.TOUCH);
            if (selected == colorId && BarService.enabled(this)) approveIfNeeded();
            refresh();
        });
        text("하단 영역 인식: 투명한 터치 영역을 길게 누릅니다.\n"
            + "ColorOS 기본 하단 바: 시스템 바를 그대로 쓰고, 길게 누르기를 기기 로그로 감지합니다.\n"
            + "3버튼 탐색에서는 홈 버튼을 길게 누르면 됩니다.\n"
            + "3버튼 탐색에서 하단 영역 인식을 쓰면 터치 영역이 최근 앱 버튼을 가릴 수 있습니다.\n"
            + "그때는 '터치 영역 설정'에서 위치를 옮겨주세요.\n"
            + "앱을 삭제하기 전에는 설정 → 초기화 → '앱 삭제 전 되돌리기'를 눌러 제스처 설정을 되돌려주세요.", 14);
        // 연결 앱 lives under 실행 방식 (user request): what the bottom opens belongs with how it is triggered.
        divider(section);
        TextView targetTitle = text("연결 앱", 16);
        targetTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        targetLabel = text("", 18);
        button("앱 선택", this::chooseApp);
        text("기본값은 서클 투 서치 빠른 실행입니다.\n'구글 기능'에서 Gemini Assistant, 음성 검색 등도 고를 수 있습니다.\n다른 앱을 고르면 그 앱이 바로 열립니다.", 14);
        divider(section);
        text("서클 투 서치를 쓰려면 기본 디지털 어시스턴트를 Google로 선택해주세요.\n"
            + "MiCTS는 필요 없습니다. 설치되어 있으면 직접 실행이 실패할 때만 씁니다.", 14);

        // 터치 영역 lives under 연결 앱 in the 실행 방식 card (user request): 실행 방식 / 연결 앱 / 터치 영역 in one card.
        // The block shows only with 하단 영역 인식. Its customization fold owns the tuning controls and preview.
        LinearLayout runSection = section;
        touchAreaBlock = new LinearLayout(this);
        touchAreaBlock.setOrientation(LinearLayout.VERTICAL);
        runSection.addView(touchAreaBlock, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        section = touchAreaBlock;
        divider(section);
        touchAreaOptions = foldBox("터치 영역", false, state != null && state.getBoolean("area_options_open"));
        section = touchAreaOptions;
        tapReplaySwitch = toggle("영역 통과하여 터치", BarService.tapReplayActive(this), (view, checked) -> {
            if (syncing) return;
            BarService.setTapReplay(this, checked);
            refresh(); // Permission/readiness gates the displayed state immediately, including a refused enable.
            if (checked) {
                String problem = BarService.tapReplayProblem(this);
                if (problem != null) {
                    boolean needsAccessibility = false;
                    try { needsAccessibility = !BarService.overlayMode(this) && !BarService.accessibilityRegistered(this); }
                    catch (RuntimeException unavailable) { /* The readiness message already describes the failed read. */ }
                    if (needsAccessibility) openAccessibility();
                    else Toast.makeText(this, problem, Toast.LENGTH_LONG).show();
                }
            }
        }, "이 기능을 끄면 터치 영역 하단의 화면을 터치로 인식하지 못 합니다");
        tapReplayStatus = text("", 14);
        details.remove(tapReplayStatus); // This is a live unavailable-state reason, not the Detail-only explanation.
        text("짧은 터치와 한 손가락 스와이프는 손을 뗀 뒤 아래 앱으로 전달하고, 길게 누르면 연결 앱을 실행합니다.\n"
            + "이동 경로를 다시 전달하므로 지연이 있으며, 여러 손가락 입력은 전달하지 않습니다.\n"
            + "접근성이 필요하며, '접근성 없이 실행' 모드에서는 사용할 수 없습니다.", 14);
        divider(section);
        areaCustomization = foldBox("터치 영역 커스터마이징", false,
            state != null && state.getBoolean("area_customization_open"), true);
        section = areaCustomization;
        text("펼치면 하단 영역 인식의 실제 범위를 보여줍니다.\n접거나 설정 화면을 벗어나면 다시 투명해집니다.", 14);
        int[] screen = screenDp();
        areaDirections = new LinearLayout(this);
        section.addView(areaDirections, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        for (int i = 0; i < areaDirectionButtons.length; i++) {
            final boolean horizontal = i == 0;
            TextView direction = phrase(new TextView(this));
            areaDirectionButtons[i] = direction;
            direction.setText(horizontal ? "가로 영역 설정" : "세로 영역 설정");
            direction.setTextSize(15);
            direction.setTypeface(null, android.graphics.Typeface.BOLD);
            direction.setGravity(android.view.Gravity.CENTER);
            direction.setPadding(dp(6), dp(12), dp(6), dp(12));
            direction.setMinimumHeight(dp(48));
            LinearLayout.LayoutParams layout = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            layout.setMargins(i == 0 ? 0 : dp(4), dp(4), i == 0 ? dp(4) : 0, dp(8));
            areaDirections.addView(direction, layout);
            direction.setOnClickListener(v -> editAreaDirection(horizontal));
        }
        showFacing(true);
        text("가로와 세로 화면 값을 따로 저장하며, 지금 방향의 값만 바뀝니다.\n"
            + "버튼을 누르면 해당 방향으로 회전합니다.\n"
            + "세로 영역은 파란색, 가로 영역은 주황색으로 보입니다. 하단 영역 인식에서만 쓰입니다.\n"
            + "값을 누르면 숫자로 직접 입력할 수 있습니다.\n"
            + "너비 기본값: 제스처 바와 작업 표시줄이 함께 켜져 있으면\n"
            + "세로 " + TouchArea.TASKBAR_WIDTH + "dp · 가로 " + TouchArea.TASKBAR_WIDTH_LAND + "dp, 아니면 " + TouchArea.WIDTH + "dp입니다.", 14);
        int side = Math.max(0, (screen[0] - TouchArea.MIN_WIDTH) / 2);
        side -= side % 4; // symmetric multiple of the step, so the centred default 0 is a slider position
        areaSliders[0] = slider("가로 위치 (가운데 기준)", "dp", -side, side, 4, true, value -> saveArea(0, value));
        areaSliders[0].range = () -> {
            int[] screenNow = screenDp();
            int room = Math.max(0, (screenNow[0] - BarService.area(this, landscape(), screenNow[0], screenNow[1])[2]) / 2);
            return new int[]{-room, room};
        };
        areaSliders[1] = slider("아래에서 띄우기", "dp", 0, Math.min(TouchArea.MAX_BOTTOM, screen[1] / 2), 2, true, value -> saveArea(1, value));
        areaSliders[2] = slider("너비", "dp", TouchArea.MIN_WIDTH, screen[0], 4, true, value -> saveArea(2, value));
        areaSliders[3] = slider("높이", "dp", TouchArea.MIN_HEIGHT, TouchArea.MAX_HEIGHT, 2, true, value -> saveArea(3, value));
        divider(section);
        holdSlider = slider("길게 누르기 인식 시간", "ms", TouchArea.MIN_HOLD, TouchArea.MAX_HOLD, 5, true, value -> {
            preferences.edit().putInt(TouchArea.HOLD_KEY, value).apply();
        });
        // Shown only below WARN_HOLD (Slider.render): a yellow sign next to the value and this line under the slider.
        holdSlider.warning = text("", 14);
        details.remove(holdSlider.warning); // a warning, not a description: also shown in Compact
        SpannableStringBuilder holdWarning = new SpannableStringBuilder();
        span(holdWarning, "⚠ ", new ForegroundColorSpan(Slider.WARN_COLOR), new StyleSpan(android.graphics.Typeface.BOLD));
        span(holdWarning, TouchArea.WARN_HOLD + "ms보다 짧으면 일반 터치를 길게 누르기로 잘못 인식하는 등 정상적으로 동작하지 않을 수 있습니다.",
            new ForegroundColorSpan(Slider.WARN_COLOR));
        holdSlider.warning.setText(holdWarning);
        holdSlider.warnBelow = TouchArea.WARN_HOLD;
        text("짧을수록 빨리 열립니다.\n"
            + "너무 짧으면 일반 터치나 홈 제스처를 길게 누르기로 잘못 인식할 수 있습니다.\n"
            + "기본값은 " + TouchArea.HOLD + "ms입니다.", 14);
        button("터치 영역 기본값으로 되돌리기", () -> {
            boolean orientation = landscape();
            SharedPreferences.Editor edit = preferences.edit();
            for (String field : TouchArea.FIELDS) edit.remove(TouchArea.key(orientation, field));
            edit.apply();
            BarService.refreshArea();
            refresh();
            showTuning();
            Toast.makeText(this, (orientation ? "가로" : "세로") + " 영역의 위치와 크기를\n기본값으로 되돌렸습니다.", Toast.LENGTH_SHORT).show();
        });
        section = runSection;

        section("전원 버튼");
        powerSwitch = toggle("길게 눌러 앱 열기", BarService.power(this), (view, checked) -> {
            if (syncing) return;
            BarService.setPower(this, checked);
            if (checked) approveIfNeeded();
            refresh();
        });
        text("선택한 구글 기능을 엽니다. 기본값은 Gemini Assistant 창입니다.\n"
            + "하단 실행 방식과 따로 켜고 끌 수 있습니다.\n"
            + "필요한 것: 접근성, 기기 로그 권한,\n"
            + "ColorOS의 '전원 버튼으로 음성 비서 호출' 설정", 14);
        // App selection stays in a foldable sub-list, collapsed on every open.
        LinearLayout powerSection = section;
        section = foldBox("세부 설정", true);
        // App selection includes the two Gemini lock policies under Google actions.
        powerTargetLabel = text("", 16);
        button("앱 선택", () -> choose(TouchAppsActivity.PICK_POWER));
        section = powerSection;
        // 두 번 눌러 앱 열기 (user request): ColorOS's own double press through the Power Bridge, no device log.
        // On/off is the bridge's quick-start flag, which the system reads (qa/power-wallet-20261202): no Shizuku or ADB.
        divider(section);
        LinearLayout bridgeRow = new LinearLayout(this);
        bridgeRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        bridgeRow.setMinimumHeight(dp(56));
        TextView bridgeName = phrase(new TextView(this));
        bridgeName.setText("두 번 눌러 앱 열기"); bridgeName.setTextSize(18); bridgeName.setTextColor(primary);
        bridgeSwitch = phrase(new Switch(this));
        bridgeSwitch.setChecked(BarService.bridgeDouble(this));
        bridgeSwitch.setOnCheckedChangeListener((view, checked) -> { if (!syncing) bridgeDouble(checked); });
        bridgeName.setOnClickListener(v -> bridgeSwitch.toggle());
        bridgeRow.addView(bridgeName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bridgeRow.addView(adbBadge(this::bridgeAdbGuide));
        bridgeRow.addView(bridgeSwitch);
        section.addView(bridgeRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        text("ColorOS의 전원 버튼 두 번 누르기로 선택한 구글 기능을 엽니다.\n"
            + "기기 로그, Shizuku, ADB 없이 동작합니다.\n"
            + "켜져 있는 동안은 두 번째 누름을 기다리느라 한 번 눌렀을 때 화면이 약 0.2초 늦게 꺼집니다.\n"
            + "OpdCTS Power Bridge 앱이 함께 설치되어 있어야 합니다.\n"
            + "앱을 삭제하기 전에는 이 기능을 먼저 꺼주세요.", 14);
        LinearLayout bridgeSection = section;
        section = foldBox("세부 설정", true);
        bridgeTargetLabel = text("", 16);
        button("앱 선택", () -> choose(TouchAppsActivity.PICK_BRIDGE));
        divider(section);
        LinearLayout apkRow = new LinearLayout(this);
        apkRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        apkRow.setMinimumHeight(dp(48));
        bridgeApkState = phrase(new TextView(this));
        bridgeApkState.setTextSize(16); bridgeApkState.setTextColor(primary);
        apkRow.addView(bridgeApkState, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        apkRow.addView(infoMark("OpdCTS Bridge APK", "두 번 눌러 앱 열기에는 중간에 com.heytap.tas라는 이름의 앱이 필요합니다.\n"
            + "Bridge 앱으로 해당 호출을 받아서 다른 앱을 연결합니다."));
        apkRow.addView(new android.view.View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        bridgeApkAction = pill(apkRow, "", this::bridgeApkClicked);
        ((LinearLayout.LayoutParams) bridgeApkAction.getLayoutParams()).rightMargin = 0;
        section.addView(apkRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        section = bridgeSection;

        section("최근 앱");
        recentSwitch = toggle("최근 앱에 표시", preferences.getBoolean("show_recent", false), (view, checked) -> {
            preferences.edit().putBoolean("show_recent", checked).apply();
            applyRecentVisibility();
        });
        text("이 설정 화면을 최근 앱 목록에 표시합니다.\n"
            + "앱 서랍 아이콘은 '바로 실행'에서 따로 켭니다.\n"
            + "최근 앱에서 이 앱 카드를 잠가 두면 '모두 닫기' 때 종료되지 않습니다.\n"
            + "잠근 뒤에는 표시를 꺼도 잠금이 유지됩니다.", 14);

        section("바로 실행");
        ComponentName drawer = new ComponentName(this, MainActivity.DRAWER);
        // Untouched (DEFAULT) follows the manifest, which shows the icon; only an explicit hide reads as off.
        toggle("앱 서랍에 표시", getPackageManager().getComponentEnabledSetting(drawer) != PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            (view, checked) -> getPackageManager().setComponentEnabledSetting(drawer, checked
                ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED : PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP));
        text("끄면 앱 서랍에서 아이콘이 사라집니다.\n"
            + "아이콘을 길게 눌러 '설정'을 고르면 언제든 이 화면이 열립니다.", 14);
        TextView iconLabel = text("아이콘을 누르면", 16);
        iconLabel.setPadding(0, dp(10), 0, dp(2));
        RadioGroup iconGroup = new RadioGroup(this);
        String[] iconNames = {"서클 투 서치", "Gemini Assistant", "설정 화면"};
        int[] iconIds = new int[iconNames.length];
        for (int i = 0; i < iconNames.length; i++) {
            RadioButton option = phrase(new RadioButton(this));
            iconIds[i] = android.view.View.generateViewId();
            option.setId(iconIds[i]); option.setText(iconNames[i]); option.setTextSize(18); option.setMinHeight(dp(48));
            iconGroup.addView(option);
        }
        section.addView(iconGroup);
        iconGroup.check(iconIds[DrawerActivity.action(this)]);
        iconGroup.setOnCheckedChangeListener((group, selected) -> {
            for (int i = 0; i < iconIds.length; i++)
                if (iconIds[i] == selected) preferences.edit().putInt(DrawerActivity.ACTION, i).apply();
        });
        text("서클 투 서치는 연결 앱 설정과 상관없이 열립니다.\n"
            + "Gemini Assistant는 전원 버튼 기능이 꺼져 있어도 열립니다.", 14);

        section("추가 안내");
        button("최초 ADB 설정 안내", this::adbHelp);
        divider(section);
        button("접근성 설정", this::openAccessibility);
        button("자동 실행 설정", this::openAutoStart);
        button("관련 실행 설정", this::openRelatedStart);
        text("Google을 허용해주세요. 재부팅 직후 Gemini가 더 빨리 열립니다.", 14);
        button("앱 정보와 절전 설정", this::openAppInfo);
        button("최근 앱 정리 제외 설정", this::recentLockPrompt);
        button("설정 닫기", this::finishAndRemoveTask);

        body = settingsPage; // 연동, 알림, 업데이트, 초기화 and the footer live on the 설정 page.
        section = body;
        pageTitle("설정");
        // Shizuku 연동: out of 고급 → 실험적 기능 into its own 연동 section (user request).
        section("연동");
        shizukuButton = button("Shizuku 연동", this::shizukuGuide);
        showShizukuStatus();
        text("PC 없이 이 기기에서 최초 ADB 설정을 실행합니다.\n"
            + "Shizuku가 무선 디버깅으로 얻은 권한을 사용합니다.\n"
            + "단점:\n"
            + "· Shizuku 앱 설치와 무선 디버깅 연결이 필요합니다.\n"
            + "· 재부팅하면 Shizuku를 다시 시작해야 합니다.\n"
            + "· 기기 로그 권한을 받을 때 이 앱이 잠시 종료된 뒤 다시 열립니다.", 14);
        divider(section);
        permissionButton = button("권한 상태 확인", this::dependencyCheck);
        showPermissionStatus();
        text("부여된 권한, Google·Breeno 상태, 하단 바 관련 시스템 설정을 한 번에 확인합니다.", 14);
        buildAlerts();
        section("업데이트");
        autoUpdateSwitch = toggle("설정을 열 때 업데이트 자동 확인", preferences.getBoolean(UPDATE_AUTO, true),
            (view, checked) -> preferences.edit().putBoolean(UPDATE_AUTO, checked).apply());
        text("이 설정 화면을 열 때마다 GitHub에서 새 버전을 한 번 확인합니다.\n"
            + "새 버전이 있으면 화면 맨 위에 알려줍니다.\n"
            + "없거나 확인에 실패하면 아무것도 표시하지 않습니다.", 14);
        divider(section);
        toggle("베타 버전도 확인", preferences.getBoolean(UPDATE_BETA, false),
            (view, checked) -> preferences.edit().putBoolean(UPDATE_BETA, checked).apply());
        text("켜면 정식 버전보다 먼저 나오는 베타 버전도 알려줍니다.\n"
            + "새 기능을 먼저 쓸 수 있지만, 검증 중이라 오류가 있을 수 있습니다.\n"
            + "끄면 정식 버전만 확인합니다.\n"
            + "베타를 설치한 뒤 끄면, 더 높은 정식 버전이 나올 때 업데이트됩니다.", 14);
        divider(section);
        button("업데이트 확인", this::checkUpdate);
        text("Github에서 새로운 버전을 확인합니다.\n"
            + "처음 한 번은 '출처를 알 수 없는 앱 설치'를 허용해야 합니다.\n"
            + "업데이트 후에는 기기 로그 승인을 다시 해야 합니다.\n"
            + "기기 정보를 외부로 보내지 않습니다.", 14);
        section("추가 메뉴");
        toggle("고급 설정 메뉴 추가", preferences.getBoolean(ADVANCED_MENU, false), (view, checked) -> {
            if (syncing) return;
            preferences.edit().putBoolean(ADVANCED_MENU, checked).apply();
            updateOptionalMenus();
        });
        text("켜면 하단 메뉴에 숨겨진 상세 옵션을 설정할 수 있는 '고급 설정' 메뉴가 표시됩니다.", 14);
        divider(section);
        toggle("명령어 메뉴 추가", preferences.getBoolean(DEVELOPER_MENU, false), (view, checked) -> {
            if (syncing) return;
            preferences.edit().putBoolean(DEVELOPER_MENU, checked).apply();
            updateOptionalMenus();
        }, row -> row.addView(adbBadge(null)));
        text("켜면 하단 메뉴에 셸 명령을 실행할 수 있는 '명령어' 메뉴가 표시됩니다.", 14);
        section("초기화");
        button("모든 설정 초기화", this::resetPrompt);
        text("권한과 기기 로그 승인은 그대로 두고, 설정만 처음 상태로 되돌립니다.", 14);
        divider(section);
        button("앱 삭제 전 되돌리기", this::uninstallPrompt);
        text("이 앱이 바꾼 하단 바 제스처, 전원 버튼, 화면 회전 설정을 원래대로 되돌린 뒤 앱 정보 화면을 엽니다.\n"
            + "앱은 삭제될 때 스스로 되돌릴 수 없으므로, 삭제하기 전에 눌러주세요.", 14);
        LinearLayout settingsBody = body;
        body = toolsPage; // 호환성 개선, 편의 기능, 시스템 설정, 실험적 기능 live on the 도구 page.
        section = body;
        pageTitle("도구");
        buildCompatibility();
        buildAdvanced();
        body = protectionPage;
        section = body;
        pageTitle("보호");
        buildProtection();
        body = advancedPage;
        section = body;
        pageTitle("고급 설정", false);
        hiddenOptionsPanel = new HiddenOptionsPanel(this);
        advancedPage.addView(hiddenOptionsPanel.view, new LinearLayout.LayoutParams(-1, -2));
        body = developerPage;
        section = body;
        pageTitle("명령어");
        shellPanel = new ShellPanel(this, shellSession);
        developerPage.addView(shellPanel.view, new LinearLayout.LayoutParams(-1, -2));
        body = settingsBody; // the footer stays at the end of 설정
        section = body;
        buildFooter();
        if (state != null && state.getBoolean("area_customization_open") && currentPage == HOME) {
            pageScroll.post(() -> {
                android.graphics.Rect bounds = new android.graphics.Rect();
                areaDirections.getDrawingRect(bounds);
                pageScroll.offsetDescendantRectToMyCoords(areaDirections, bounds);
                pageScroll.scrollTo(0, Math.max(0, bounds.top - dp(96)));
            });
        }
        reopenSetupWindows(state);
    }

    private Switch touchBarLogSwitch, touchAppsSwitch;

    /**
     * 도구 → 호환성 개선 (its own card, user request). 하단 영역 인식 + 기기 로그: ColorOS (gesture navigation with the
     * taskbar) holds touches on the bar and takes a long press itself, so the area fired only on release; this also acts
     * on the system's long press as the device log shows it (BarService.barGesture).
     */
    private void buildCompatibility() {
        section("호환성 개선");
        // First item of 호환성 개선 (user request; before: 고급 → 편의 기능, and 추가 설정 on the home page).
        bootSwitch = toggle("재부팅 후 자동 복구", BootRecovery.active(this), (view, checked) -> {
            if (syncing) return;
            if (checked && !BootRecovery.permitted(this)) {
                setSynced((Switch) view, false);
                Toast.makeText(this, "보안 설정 쓰기 권한이 필요합니다.\n최초 ADB 설정 안내를 확인해주세요.",
                    Toast.LENGTH_LONG).show();
                return;
            }
            BootRecovery.setActive(this, checked);
            if (checked) ensureNotificationPermission();
        });
        text("재부팅 후 처음 잠금을 풀면 30초간 이 앱의 접근성 연결을 확인합니다.\n"
            + "목록에서 빠지거나 연결이 지연되면 보안 설정 쓰기 권한으로 최대 두 번 복구를 시도합니다. "
            + "연결에 실패하면 알림을 표시합니다.", 14);
        divider(section);
        touchBarLogSwitch = toggle("하단 영역 인식에서 로그 감지 사용", BarService.touchBarLog(this), (view, checked) -> {
            if (syncing) return;
            if (checked && !BarService.logsPermitted(this)) {
                setSynced(touchBarLogSwitch, false);
                Toast.makeText(this, "기기 로그 권한이 필요합니다.\n최초 ADB 설정 안내를 확인해주세요.", Toast.LENGTH_LONG).show();
                return;
            }
            preferences.edit().putBoolean(BarService.TOUCH_BAR_LOG, checked).apply();
            BarService.refreshConfiguration();
            if (checked) approveIfNeeded();
            refresh();
        }, "하단 영역 인식이 제대로 동작하지 않을 때 켜주세요");
        text("하단 영역 인식 방식에서, 시스템이 하단 바 길게 누르기를 먼저 가져가 터치 영역이 반응하지 않을 때도 실행합니다.\n"
            + "길게 누르면 아무 반응이 없고, 짧게 눌렀다 떼야 열리는 경우에 켜주세요.\n"
            + "시스템이 인식한 길게 누르기를 기기 로그로 감지합니다.\n"
            + "단점:\n"
            + "· 기기 로그 권한과 승인이 필요합니다.\n"
            + "· 시스템이 길게 누르기를 인식할 때까지(약 0.8초) 눌러야 합니다.\n"
            + "· 'ColorOS 기본 하단 바' 방식이면 효과가 없습니다.", 14);
        divider(section);
        // Moved out of 고급 → 실험적 기능 into this regular card (user request).
        touchAppsSwitch = toggle("일부 앱에서 하단 영역 인식 강제 사용", BarService.touchAppsOn(this), (view, checked) -> {
            if (syncing) return;
            // Same gate as the switch above: app switches are known only from the device log.
            if (checked && !BarService.logsPermitted(this)) {
                setSynced(touchAppsSwitch, false);
                Toast.makeText(this, "기기 로그 권한이 필요합니다.\n최초 ADB 설정 안내를 확인해주세요.", Toast.LENGTH_LONG).show();
                return;
            }
            preferences.edit().putBoolean(BarService.TOUCH_APPS_ON, checked).apply();
            BarService.refreshConfiguration();
            if (checked && BarService.touchApps(this).isEmpty()) chooseTouchApps();
        }, "앱 선택", this::chooseTouchApps);
        text("ColorOS 기본 하단 바 방식에서, 고른 앱에서만 하단 터치 영역을 씁니다.\n"
            + "게임 모드에서 바 인식이 안 되는 게임에 쓰세요.\n"
            + "터치 영역이 떠 있는 동안은 게임 모드가 이 앱을 멈추지 않습니다.\n"
            + "그래서 게임을 마친 뒤에도 기기 로그 연결이 유지됩니다.\n"
            + "단점:\n"
            + "· 기기 로그 연결이 끊겨 있으면 앱 전환을 알 수 없어 동작하지 않습니다.\n"
            + "· 고른 앱에서는 터치 영역이 화면 하단 일부를 가립니다.\n"
            + "  위치와 크기는 '터치 영역'에서 바꿀 수 있습니다.\n"
            + "· 실행 방식이 '하단 영역 인식'이면 효과가 없습니다.", 14);
        divider(section);
        actionRow("접근성 경고 끄기", false, "재부팅 시 이미지와 같은 접근성 경고를 뜨지 않게 합니다\n일부 검사 기능이 동작하지 않을 수 있습니다",
            getResources().getIdentifier("r7c2", "drawable", getPackageName()), this::openAccessibilityWarningSetting);
    }

    /** ColorOS's own switch; only opens and highlights it, leaving the change to the user. */
    private void openAccessibilityWarningSetting() {
        Bundle args = new Bundle();
        args.putString(":settings:fragment_args_key", "key_phonemanager_service");
        Intent page = new Intent("oplus.intent.action.settings.STRENGTHEN_SERVICE").setPackage("com.android.settings")
            .putExtra(":settings:show_fragment_args", args);
        if (Tweaks.start(this, page))
            Toast.makeText(this, "태블릿 관리자 개선 서비스를 꺼주세요", Toast.LENGTH_LONG).show();
        else Toast.makeText(this, "개선 서비스 설정을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
    }

    /** Large page title, laid out like the home page's header, with an optional Detail / Compact switch. */
    private void pageTitle(String label) { pageTitle(label, true); }

    private void pageTitle(String label, boolean showDetailSwitch) {
        TextView title = text(label, 30);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(night ? 0xFFF2F2F2 : 0xFF1C1C1E);
        body.removeView(title);
        LinearLayout header = new LinearLayout(this);
        header.setPadding(dp(4), dp(28), 0, 0);
        header.setGravity(android.view.Gravity.CENTER_VERTICAL);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        if (showDetailSwitch) header.addView(detailSwitch(), new LinearLayout.LayoutParams(dp(108), dp(32)));
        body.addView(header, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void buildAlerts() {
        section("알림");
        boolean notify = getSystemService(NotificationManager.class).areNotificationsEnabled();
        // Small "테스트" button beside the switch instead of a full-width button (user request).
        islandAlert = toggle("카메라 섬에 표시", notify && Alerts.wanted(this, Alerts.ISLAND) && Alerts.islandAllowed(this),
            (view, checked) -> alertChanged(Alerts.ISLAND, checked), "테스트", this::testIsland);
        text("기기 로그와 접근성 연결 알림을 카메라 옆 캡슐에도 띄웁니다.\n"
            + "이 앱 알림 설정에서 '라이브 알림에 라이브 업데이트 표시'를 켜주세요.\n"
            + "각 알림은 아래 스위치가 켜져 있을 때 표시됩니다.\n"
            + "기기 로그 또는 접근성이 다시 연결되면 해당 알림이 사라집니다.\n"
            + "'테스트'를 누르면 10초간 테스트 알림을 보냅니다.\n"
            + "이 앱이 앞에 있으면 섬이 보이지 않아, 이 화면이 부동창으로 바뀝니다.\n"
            + "창을 누르면 다시 조작할 수 있습니다.", 14);
        divider(section);
        logAlert = toggle("기기 로그 권한 알림 받기", notify && Alerts.wanted(this, Alerts.LOG),
            (view, checked) -> alertChanged(Alerts.LOG, checked), "알림이 뜨기까지 최대 60초가 걸릴 수 있습니다.");
        text("기기 로그가 필요한 옵션(ColorOS 기본 바, 전원 버튼, 하단 영역 로그 감지, 앱별 화면 회전 등)이 켜져 있을 때 알려줍니다.\n"
            + "· 권한이 없을 때\n"
            + "· 승인되지 않았거나 거부되었을 때\n"
            + "· 연결이 끊겼을 때\n"
            + "알림을 누르면 바로 기기 로그 확인 창이 뜹니다.\n"
            + "ADB 권한이 없을 때는 설정 화면이 열립니다.", 14);
        divider(section);
        accessibilityAlert = toggle("접근성 연결 알림 받기", notify && Alerts.wanted(this, Alerts.ACCESSIBILITY),
            (view, checked) -> alertChanged(Alerts.ACCESSIBILITY, checked),
            "접근성 연결이 끊긴 상태가 약 3초 동안 유지되면 알려줍니다.");
        text("접근성을 사용하는 기능이 켜져 있을 때 연결이 끊기거나, 재부팅 후 접근성 복구에 실패하면 알려줍니다.\n"
            + "접근성 설정이 켜져 있어도 실제 서비스에 연결되지 않으면 알려줍니다.\n"
            + "알림을 누르면 접근성 설정이 열리며, 다시 연결되면 알림이 사라집니다.\n"
            + "'접근성 없이 실행' 모드에서는 연결 끊김 알림을 보내지 않습니다.\n"
            + "앱이 강제 종료된 경우에는 알림이 표시되지 않을 수 있습니다.", 14);
        divider(section);
        updateAlert = toggle("업데이트 알림 받기", notify && Alerts.wanted(this, Alerts.UPDATE),
            (view, checked) -> alertChanged(Alerts.UPDATE, checked),
            "새 버전은 24시간에 한 번 확인합니다.\n알림이 뜨기까지 최대 24시간이 걸릴 수 있습니다.");
        text("24시간에 한 번 GitHub에서 새 버전을 확인합니다.\n"
            + "그때 인터넷이 끊겨 있으면 다음 확인은 24시간 뒤입니다.\n"
            + "같은 버전은 한 번만 알려주며, '베타 버전도 확인' 설정을 따릅니다.", 14);
    }

    /**
     * 도구 page below 호환성 개선: 편의 기능 / 시스템 설정 / 실험적 기능 as their own sections,
     * replacing the one 고급 card.
     */
    private void buildAdvanced() {
        buildToolCategories();
        // 실험적 기능: collapsed on every open (user request).
        // One red box per option, so every risk sits next to its own switch.
        section("실험적 기능");
        LinearLayout experimentalContent = new LinearLayout(this);
        experimentalContent.setOrientation(LinearLayout.VERTICAL);
        experimentalContent.setTag(EXPERIMENTAL); // Keep the legacy recovery explanation visible in Compact too.
        TextView experimentalTitle = text("주의가 필요한 기능입니다", 16);
        section.removeView(experimentalTitle);
        LinearLayout experimentalRow = new LinearLayout(this);
        experimentalRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        experimentalRow.setMinimumHeight(dp(48));
        experimentalRow.addView(experimentalTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        TextView experimentalToggle = phrase(new TextView(this));
        experimentalToggle.setTextSize(14); experimentalToggle.setTextColor(secondary);
        experimentalToggle.setPadding(dp(12), 0, 0, 0);
        experimentalRow.addView(experimentalToggle);
        section.addView(experimentalRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        section.addView(experimentalContent, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Runnable showExperimental = () -> experimentalToggle.setText(
            experimentalContent.getVisibility() == android.view.View.VISIBLE ? "접기 ▴" : "펼치기 ▾");
        experimentalContent.setVisibility(android.view.View.GONE);
        showExperimental.run();
        experimentalRow.setOnClickListener(v -> {
            experimentalContent.setVisibility(experimentalContent.getVisibility() == android.view.View.VISIBLE ? android.view.View.GONE : android.view.View.VISIBLE);
            showExperimental.run();
        });
        section = experimentalBox(experimentalContent);
        miniSwitch = toggle("앱 선택에 '지금 앱 초소형화 하기' 추가", MiniWindow.on(this), (view, checked) -> {
            if (syncing) return;
            if (checked && !Settings.canDrawOverlays(this)) {
                setSynced(miniSwitch, false); // On only once the permission is there.
                openOverlayPermission();
                return;
            }
            MiniWindow.setOn(this, checked); // off returns each trigger that selected it to its own default
            miniSettingsRow.setVisibility(checked ? android.view.View.VISIBLE : android.view.View.GONE);
            if (checked && !ShizukuSetup.granted()) Toast.makeText(this, "실행하려면 Shizuku 연동이 필요합니다.", Toast.LENGTH_LONG).show();
            refresh();
        }, row -> row.addView(adbBadge(null)));
        text("켜면 하단 실행, 전원 버튼 길게 누르기, 전원 버튼 두 번 누르기의 '앱 선택'에 '지금 앱 초소형화 하기'가 추가됩니다.\n"
            + "고른 동작을 하면 지금 보고 있는 앱을 아주 작은 창으로 옮깁니다.\n"
            + "작은 창은 끌어서 옮길 수 있습니다.\n"
            + "작은 창을 두 번 빠르게 누르거나 그 동작을 다시 하면 원래 화면으로 돌아옵니다.\n"
            + "분할 화면, 플로팅 창, 홈 화면, 잠금 화면에서는 동작하지 않습니다.\n"
            + "Shizuku 연동과 '다른 앱 위에 표시' 권한이 필요합니다.\n"
            + "끄면 이 항목을 고른 곳만 기본값으로 돌아갑니다 (하단 서클 투 서치, 길게 누르기 Gemini Assistant, 두 번 누르기 Google 검색).", 14);
        actionRow("초소형화 설정", this::miniSettingsDialog);
        miniSettingsRow = section.getChildAt(section.getChildCount() - 1);
        miniSettingsRow.setVisibility(MiniWindow.on(this) ? android.view.View.VISIBLE : android.view.View.GONE);
        section = experimentalBox(experimentalContent);
        // Keep the existing rotation preferences and picker when moving this feature out of 편의 기능.
        actionRow("전체 화면 강제 회전 설정", () -> {
            if (!Settings.canDrawOverlays(this)) {
                openOverlayPermission();
                return;
            }
            startActivity(new Intent(this, TouchAppsActivity.class).putExtra(TouchAppsActivity.EXTRA_PICK, TouchAppsActivity.PICK_ROTATION));
        });
        TextView rotationInfo = text("전체 화면일 때만 고른 방향으로 회전하고, 전체 화면이 풀리면 원래 회전으로 돌아갑니다.\n"
            + "모든 앱 또는 앱별로 정할 수 있으며, 앱별 설정은 기기 로그 권한이 필요합니다.\n"
            + "전체 화면 감지에 '다른 앱 위에 표시' 권한이 필요합니다.\n"
            + "알림, 외부 앱, 플로팅 창 등을 사용하면 강제 회전이 풀릴 수 있습니다.", 14);
        rotationInfo.setText(TouchAppsActivity.bold(rotationInfo.getText(), "전체 화면", "다른 앱 위에 표시", "기기 로그", "강제 회전이 풀릴 수 있습니다"));
        section = experimentalBox(experimentalContent);
        actionRow("앱별 렌더링 해상도 조절", true, () -> choose(TouchAppsActivity.PICK_RENDER_SCALE));
        text("Shizuku로 선택한 앱의 가로·세로 렌더링 배율을 낮춥니다. 앱을 다시 열면 적용되며, 기기나 앱에 따라 효과가 다를 수 있습니다.", 14);
        section = experimentalBox(experimentalContent);
        overlaySwitch = toggle("접근성 없이 실행", BarService.overlayMode(this), (view, checked) -> {
            if (syncing) return;
            if (checked && !Settings.canDrawOverlays(this)) {
                setSynced(overlaySwitch, false); // On only once the permission is there.
                openOverlayPermission();
                return;
            }
            setOverlayMode(checked);
        });
        text("접근성 대신 '다른 앱 위에 표시' 권한으로 동작합니다.\n"
            + "접근성 승인이 필요 없고, 재부팅 때마다 뜨는 접근성 경고 창도 사라집니다.\n"
            + "단점:\n"
            + "· 최근 앱 정리 등으로 앱이 종료되면 다시 켜지지 않습니다.\n"
            + "  최근 앱에서 이 앱 카드를 꼭 잠가주세요.\n"
            + "· 3버튼 탐색에서는 터치 영역을 내비게이션 바 위에 둘 수 없습니다.\n"
            + "  터치 영역을 약 44dp 올리거나 ColorOS 기본 하단 바 방식을 써주세요.\n"
            + "· 재부팅 후 앱이 스스로 시작하므로, '자동 실행'이 꼭 켜져 있어야 합니다.\n"
            + "켜면 접근성에서 이 앱을 자동으로 끄고, 끄면 다시 켭니다.\n"
            + "보안 설정 쓰기 권한이 없으면 접근성 설정을 직접 바꿔주세요.", 14);
        section = outlinedFeatureBox(experimentalContent, true);
        text("이전 버전의 실험적 기능 '전원 버튼 두 번 눌러 앱 실행'을 사용하던 분을 위한 복구 버튼입니다.\n"
            + "켜둔 채 업데이트한 경우에 아래 버튼으로 설정을 복구하세요", 14);
        button("이전 버전 '전원 버튼 두 번 눌러 앱 실행' 복구", this::restoreLegacyPower);
    }

    private void buildFooter() {
        section = body; // Footer sits below the cards.
        try {
            text("버전 " + getPackageManager().getPackageInfo(getPackageName(), 0).versionName, 14);
        } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) {
            text("버전 정보 없음", 14);
        }
        TextView licenses = text("오픈소스 라이선스", 14);
        licenses.setPaintFlags(licenses.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        licenses.setOnClickListener(v -> showLicenses());
        showDetails(); // every card is built: apply Detail / Compact
        // takePendingUpdate first: an update notification always gets its banner, even with the auto check off.
        if (Alerts.takePendingUpdate(this) || preferences.getBoolean(UPDATE_AUTO, true)) checkUpdate(true);
    }

    /** Main thread only: one check or download at a time. */
    private boolean updating;
    static final String UPDATE_BETA = "update_beta";
    private static final String UPDATE_AUTO = "update_auto";

    private Switch logAlert, updateAlert, islandAlert, accessibilityAlert;
    private static final int NOTIFY_REQUEST = 41;
    private static final int FIRST_NOTIFY_REQUEST = 42, FIRST_LIVE_REQUEST = 43;
    private static final String FIRST_ALERTS_ASKED = "first_alerts_asked";

    /** Turning an alert on asks for the notification permission when it is missing (Android 13+). */
    private void alertChanged(String key, boolean checked) {
        if (syncing) return;
        preferences.edit().putBoolean(key, checked).apply();
        if (Alerts.ACCESSIBILITY.equals(key)) {
            Alerts.scheduleAccessibilityCheck(this, false);
            Alerts.checkAccessibilitySoon(this);
        }
        Alerts.scheduleUpdateCheck(this);
        if (!checked) return;
        syncAlertSwitches(); // Appear off while the required system permission is missing.
        // The capsule also needs this app's Live Updates switch (ColorOS: off by default); open it when it is off.
        if (Alerts.ISLAND.equals(key) && Build.VERSION.SDK_INT >= 36 && !Alerts.islandAllowed(this)
                && getSystemService(NotificationManager.class).areNotificationsEnabled()) { openPromotionSettings(); return; }
        ensureNotificationPermission();
    }

    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFY_REQUEST);
        else if (!getSystemService(android.app.NotificationManager.class).areNotificationsEnabled()) openNotificationSettings();
    }

    private static final String FIRST_BACKGROUND_ASKED = "first_background_prompted";

    /**
     * First launch (once per app data): Android's "allow background activity" prompt while the app is still
     * battery-optimized; the alert prompts follow when this screen resumes. True while the prompt is being shown.
     */
    private boolean requestFirstBackground() {
        if (preferences == null || isFinishing() || preferences.getBoolean(FIRST_BACKGROUND_ASKED, false)) return false;
        preferences.edit().putBoolean(FIRST_BACKGROUND_ASKED, true).apply();
        if (getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())) return false;
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + getPackageName())));
            return true;
        } catch (ActivityNotFoundException | SecurityException unavailable) { return false; }
    }

    private void requestFirstAlerts() {
        if (preferences == null || isFinishing() || Build.VERSION.SDK_INT < 33
                || preferences.getBoolean(FIRST_ALERTS_ASKED, false)) return;
        preferences.edit().putBoolean(FIRST_ALERTS_ASKED, true).apply();
        try {
            android.content.pm.PackageInfo install = getPackageManager().getPackageInfo(getPackageName(), 0);
            if (install.firstInstallTime != install.lastUpdateTime) return;
        } catch (PackageManager.NameNotFoundException unavailable) { return; }
        if (preferences.contains(Alerts.LOG) || preferences.contains(Alerts.UPDATE) || preferences.contains(Alerts.ISLAND)
                || preferences.contains(Alerts.ACCESSIBILITY)) return;
        if (getSystemService(NotificationManager.class).areNotificationsEnabled()) enableFirstAlerts();
        else if (checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, FIRST_NOTIFY_REQUEST);
    }

    private void enableFirstAlerts() {
        if (!getSystemService(NotificationManager.class).areNotificationsEnabled()) return;
        preferences.edit().putBoolean(Alerts.LOG, true).putBoolean(Alerts.UPDATE, true)
            .putBoolean(Alerts.ACCESSIBILITY, true).apply();
        Alerts.scheduleUpdateCheck(this);
        if (Alerts.islandAllowed(this)) preferences.edit().putBoolean(Alerts.ISLAND, true).apply();
        else if (Build.VERSION.SDK_INT >= 36) {
            showPhrased(new AlertDialog.Builder(this).setTitle("라이브 알림")
                .setMessage("기기 로그와 접근성 복구 알림을 카메라 섬에도 표시하려면 시스템 설정에서 라이브 업데이트를 허용해주세요.")
                .setPositiveButton("라이브 알림 설정", (dialog, which) -> openPromotionSettings(FIRST_LIVE_REQUEST))
                .setNegativeButton("나중에", null));
        }
        syncAlertSwitches();
    }

    /** This app's Live Updates switch ("라이브 알림에 라이브 업데이트 표시", ColorOS: off by default). */
    private void openPromotionSettings() { openPromotionSettings(-1); }

    private void openPromotionSettings(int request) {
        Toast.makeText(this, "'라이브 알림에 라이브 업데이트 표시'를 켜주세요.", Toast.LENGTH_LONG).show();
        Intent promotion = notificationSettings(Settings.ACTION_APP_NOTIFICATION_PROMOTION_SETTINGS)
            .putExtra(":settings:fragment_args_key", "shown_as_live_alert_enable_key"); // ColorOS switch row
        try { startActivityForResult(promotion, request); }
        catch (ActivityNotFoundException missing) {
            try { startActivityForResult(notificationSettings(Settings.ACTION_APP_NOTIFICATION_SETTINGS), request); }
            catch (ActivityNotFoundException unavailable) { openAppInfo(); }
        }
    }

    private Intent notificationSettings(String action) {
        return new Intent(action).putExtra(Settings.EXTRA_APP_PACKAGE, getPackageName());
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == FIRST_LIVE_REQUEST && Alerts.islandAllowed(this)) {
            preferences.edit().putBoolean(Alerts.ISLAND, true).apply();
            syncAlertSwitches();
        }
        // A double-press target was picked (TouchAppsActivity): as the former dialog did, ask for log approval if needed.
    }

    /** Demo: a short-lived test notice in the camera island; sends the user to whatever is still missing first. */
    private void testIsland() {
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS}, NOTIFY_REQUEST);
            return;
        }
        if (!getSystemService(android.app.NotificationManager.class).areNotificationsEnabled()) { openNotificationSettings(); return; }
        if (!Alerts.islandAllowed(this)) {
            if (Build.VERSION.SDK_INT >= 36) openPromotionSettings();
            else Toast.makeText(this, "이 기기에서는 카메라 섬 알림을 쓸 수 없습니다.", Toast.LENGTH_SHORT).show();
            return;
        }
        islandDemoPending = true;
        if (isInMultiWindowMode()) { islandDemo(); return; }
        // Full screen: reopen this screen as a ColorOS floating window (windowing mode 100, as `am start --windowingMode
        // 100` uses); islandDemo() then runs when it resumes.
        Context app = getApplicationContext();
        finishAndRemoveTask();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            android.app.ActivityOptions options = android.app.ActivityOptions.makeBasic();
            try { org.lsposed.hiddenapibypass.HiddenApiBypass.invoke(android.app.ActivityOptions.class, options, "setLaunchWindowingMode", 100); }
            catch (Throwable unavailable) { android.util.Log.w("PadIsland", "floating launch unavailable: " + unavailable.getClass().getSimpleName()); }
            // Device: ColorOS ignores launch bounds here; its floating window always opens at its own default size.
            try { app.startActivity(new Intent(app, SetupActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), options.toBundle()); }
            catch (RuntimeException blocked) { android.util.Log.w("PadIsland", "reopen blocked: " + blocked.getClass().getSimpleName()); }
        }, ISLAND_REOPEN_DELAY);
    }

    private static final long ISLAND_REOPEN_DELAY = 300, ISLAND_POST_DELAY = 600, ISLAND_DEMO_MS = 10_000;

    /** In-process only (never an intent extra): the next resume of this screen runs the camera-island demo. */
    private static boolean islandDemoPending;

    /**
     * Device (ColorOS 17): the capsule of the app whose task has focus is hidden, floating window or not; a visible window
     * without focus does not hide it. So the floating screen stops taking focus, the home screen behind it is brought to
     * front (task focus moves there; the floating window stays), and only then the test notice is posted, so the capsule
     * is laid out with the launcher in front. Touching this window, or 10 s, ends the demo.
     */
    private void islandDemo() {
        if (!islandDemoPending) return;
        islandDemoPending = false;
        Context app = getApplicationContext();
        if (isInMultiWindowMode()) getWindow().addFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
        try { startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (ActivityNotFoundException missing) { moveTaskToBack(true); }
        status.postDelayed(() -> {
            Alerts.test(app);
            Toast.makeText(app, "화면 위쪽 카메라 섬을 확인하세요. 10초 뒤 사라집니다.", Toast.LENGTH_SHORT).show();
        }, ISLAND_POST_DELAY);
        status.postDelayed(this::endIslandDemo, ISLAND_POST_DELAY + ISLAND_DEMO_MS);
    }

    private void endIslandDemo() {
        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE);
    }

    @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
        if ((getWindow().getAttributes().flags & android.view.WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0) endIslandDemo();
        if (swipeEvent(event)) return true;
        return super.dispatchTouchEvent(event);
    }

    private void openNotificationSettings() {
        Toast.makeText(this, "알림이 꺼져 있습니다. 알림을 허용해주세요.", Toast.LENGTH_LONG).show();
        try { startActivity(notificationSettings(Settings.ACTION_APP_NOTIFICATION_SETTINGS)); }
        catch (ActivityNotFoundException missing) { openAppInfo(); }
    }

    @Override public void onRequestPermissionsResult(int request, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(request, permissions, results);
        if (request == FIRST_NOTIFY_REQUEST) {
            if (!isFinishing() && !isDestroyed() && results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED)
                enableFirstAlerts();
            return;
        }
        if (request != NOTIFY_REQUEST) return;
        if (results.length > 0 && results[0] == PackageManager.PERMISSION_GRANTED) {
            Alerts.scheduleAccessibilityCheck(this, false);
            Alerts.scheduleUpdateCheck(this);
            syncAlertSwitches();
            return;
        }
        // Denied: keep the saved preferences on, but show every switch as off until notification permission is granted.
        syncAlertSwitches();
        if (!shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS)) openNotificationSettings();
        else Toast.makeText(this, "알림 권한이 없어 알림을 켜지 않았습니다.", Toast.LENGTH_SHORT).show();
    }
    private static final int UPDATE_COLOR = 0xFF16A34A;

    private void checkUpdate() { checkUpdate(false); }

    /** auto: the once-per-open check; silent unless a newer version exists, which shows the top banner instead of a dialog. */
    private void checkUpdate(boolean auto) {
        if (updating) { if (!auto) Toast.makeText(this, "이미 업데이트를 확인하는 중입니다.", Toast.LENGTH_SHORT).show(); return; }
        updating = true;
        if (!auto) Toast.makeText(this, "최신 버전을 확인하는 중입니다.", Toast.LENGTH_SHORT).show();
        Context app = getApplicationContext();
        boolean beta = preferences.getBoolean(UPDATE_BETA, false);
        new Thread(() -> {
            AppUpdate.Release found = null;
            String error = null;
            try { found = AppUpdate.check(app, beta); }
            catch (Exception failed) { error = AppUpdate.checkFailureMessage(failed); }
            AppUpdate.Release release = found;
            String failure = error;
            runOnUiThread(() -> {
                updating = false;
                if (isFinishing() || isDestroyed()) return;
                if (auto) { if (failure == null && release != null) showUpdateBanner(release); return; }
                if (failure != null) Toast.makeText(this, failure, Toast.LENGTH_LONG).show();
                else if (release == null) Toast.makeText(this, "최신 버전입니다.", Toast.LENGTH_SHORT).show();
                else showPhrased(new AlertDialog.Builder(this).setTitle((release.beta ? "새 베타 버전 " : "새 버전 ") + release.version)
                    .setMessage((release.beta ? "베타 버전은 오류가 있을 수 있습니다.\n" : "")
                        + "새 버전을 내려받아 설치할까요?\n설치 후 앱이 다시 시작되며,\n기기 로그 승인을 다시 해야 합니다.")
                    .setPositiveButton("업데이트", (dialog, which) -> installUpdate(release))
                    .setNeutralButton("변경 사항 보기", (dialog, which) -> {
                        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(release.pageUrl()))); }
                        catch (ActivityNotFoundException missing) { Toast.makeText(this, "브라우저를 열 수 없습니다.", Toast.LENGTH_SHORT).show(); }
                    })
                    .setNegativeButton("나중에", null));
            });
        }, "PadUpdateCheck").start();
    }

    private void showUpdateBanner(AppUpdate.Release release) {
        updateBanner.removeAllViews();
        TextView message = phrase(new TextView(this));
        SpannableStringBuilder text = new SpannableStringBuilder();
        span(text, (release.beta ? "새 베타 업데이트가 있습니다 · " : "새로운 업데이트가 있습니다 · ") + release.version,
            new AbsoluteSizeSpan(16, true), new StyleSpan(android.graphics.Typeface.BOLD), new ForegroundColorSpan(UPDATE_COLOR));
        span(text, "\n" + (release.beta ? "베타 버전은 오류가 있을 수 있습니다.\n" : "") + "설치 후 앱이 다시 시작되며 기기 로그 승인을 다시 해야 합니다.",
            new AbsoluteSizeSpan(14, true), new ForegroundColorSpan(secondary));
        message.setText(text);
        message.setLineSpacing(dp(2), 1f);
        updateBanner.addView(message);
        LinearLayout actions = new LinearLayout(this);
        actions.setGravity(android.view.Gravity.END);
        actions.addView(bannerAction("다시는 알리지 않기", () -> {
            autoUpdateSwitch.setChecked(false); // Its listener stores the choice; the 업데이트 section can turn it back on.
            updateBanner.setVisibility(android.view.View.GONE);
            Toast.makeText(this, "자동 업데이트 알림을 껐습니다. 업데이트 항목에서 다시 켤 수 있습니다.", Toast.LENGTH_LONG).show();
        }));
        actions.addView(bannerAction("무시", () -> updateBanner.setVisibility(android.view.View.GONE)));
        actions.addView(bannerAction("업데이트", () -> { updateBanner.setVisibility(android.view.View.GONE); installUpdate(release); }));
        updateBanner.addView(actions, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        updateBanner.setVisibility(android.view.View.VISIBLE);
    }

    private Button bannerAction(String label, Runnable action) {
        Button view = phrase(new Button(this, null, android.R.attr.borderlessButtonStyle));
        view.setText(label); view.setAllCaps(false);
        view.setTextColor(UPDATE_COLOR);
        view.setOnClickListener(v -> action.run());
        return view;
    }

    private void installUpdate(AppUpdate.Release release) {
        if (!getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, "이 앱의 설치 허용을 켠 뒤 업데이트 확인을 다시 눌러주세요.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
            return;
        }
        if (updating) return;
        updating = true;
        Toast.makeText(this, "새 버전을 내려받는 중입니다.", Toast.LENGTH_SHORT).show();
        Context app = getApplicationContext();
        new Thread(() -> {
            String failure = null;
            try { AppUpdate.install(app, release); }
            catch (java.security.GeneralSecurityException mismatch) { failure = "내려받은 파일 검증에 실패했습니다. 다시 시도해주세요."; }
            catch (Exception failed) { failure = "새 버전을 내려받지 못했습니다 (" + failed.getClass().getSimpleName() + ")."; }
            String message = failure;
            runOnUiThread(() -> {
                updating = false;
                if (message != null) Toast.makeText(app, message, Toast.LENGTH_LONG).show();
            });
        }, "PadUpdateInstall").start();
    }

    /** Only after an explicit switch change: one standard confirmation if no session is live. */
    private void approveIfNeeded() {
        if (BarService.granted(this) && BarService.logsPermitted(this) && BarService.serviceRunning()
                && BarService.logsWanted(this) && BarService.logState() == LogSession.OFF) BarService.requestApproval(this);
    }

    private void adbHelp() {
        int user = getApplicationInfo().uid / 100000;
        String grant = "adb shell pm grant --user " + user + " " + getPackageName() + " android.permission.";
        String command = grant + "WRITE_SECURE_SETTINGS\n" + grant + "READ_LOGS";
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("최초 ADB 설정");
        LinearLayout panel = new LinearLayout(builder.getContext());
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(8), dp(24), 0);
        block(panel, "USB 디버깅으로 본인 기기를 연결한 뒤\n컴퓨터에서 아래 명령어를 실행하세요.\nADB가 필요합니다.", false);
        codeBlock(panel, command);
        // 권한 설명: collapsed right under the command (user request), holding the two permission descriptions.
        TextView permsToggle = phrase(new TextView(builder.getContext()));
        permsToggle.setTextAppearance(android.R.style.TextAppearance_Material_Subhead);
        permsToggle.setTypeface(null, android.graphics.Typeface.BOLD);
        permsToggle.setPadding(0, dp(2), 0, dp(10));
        panel.addView(permsToggle, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout perms = new LinearLayout(builder.getContext());
        perms.setOrientation(LinearLayout.VERTICAL);
        block(perms, heading("보안 설정 쓰기", "앱이 시스템 설정을 바꿀 수 있는 강한 권한입니다.\n재부팅 후 접근성 복구와 하단 바 제스처 전환에 씁니다.\nColorOS 기본 바 방식에 필요합니다."), false);
        rule(perms);
        block(perms, heading("기기 로그 읽기", "ColorOS 기본 바와 전원 버튼 길게 누르기를 감지합니다.\n로그를 저장하거나 외부로 보내지 않습니다.\n권한은 재부팅 후에도 유지됩니다.\n다만 재부팅마다 첫 잠금 해제 뒤\nAndroid 확인 창에서 직접 허용해야 합니다."), false);
        perms.setVisibility(android.view.View.GONE);
        panel.addView(perms, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Runnable showPerms = () -> permsToggle.setText("권한 설명 " + (perms.getVisibility() == android.view.View.VISIBLE ? "▴" : "▾"));
        showPerms.run();
        permsToggle.setOnClickListener(v -> {
            perms.setVisibility(perms.getVisibility() == android.view.View.VISIBLE ? android.view.View.GONE : android.view.View.VISIBLE);
            showPerms.run();
        });
        // Sections split by a rule (user request); each command box has its own copy button.
        rule(panel);
        block(panel, new SpannableStringBuilder()
            .append("Breeno 상태: " + (LogSession.breenoDisabled(this) ? "비활성화됨" : "비활성화 필요"),
                new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            .append("\n켜져 있으면 기본 바가 동작하지 않고,\n전원 버튼에서 Breeno가 함께 열릴 수 있습니다.\n원하는 경우에만 직접 실행하세요."), false);
        codeBlock(panel, "adb shell pm disable-user --user " + user + " com.heytap.speechassist");
        rule(panel);
        // The option name is kept on one line (no-break spaces), so it does not split as "Disable system / optimization".
        block(panel, "명령이 권한 오류로 실패하면\n개발자 옵션에서 'Disable\u00A0system\u00A0optimization'\n(시스템\u00A0최적화\u00A0비활성화)를 켜고 다시 실행하세요.\n"
            + "이 항목은 시스템 언어가 English일 때만\n보일 수 있습니다.", false);
        Button developer = phrase(new Button(builder.getContext()));
        developer.setText("개발자 옵션 열기"); developer.setAllCaps(false);
        developer.setOnClickListener(v -> openDeveloperOptions(true));
        LinearLayout.LayoutParams developerParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        developerParams.bottomMargin = dp(4);
        panel.addView(developer, developerParams);
        rule(panel);
        block(panel, "앱이 스스로 권한을 부여하거나 Breeno를 끄지 않습니다.", false);
        ScrollView scroll = new ScrollView(builder.getContext());
        scroll.addView(panel);
        builder.setView(scroll).setNegativeButton("닫기", null).show();
    }

    /** Developer options; when off, switched on first (WRITE_SECURE_SETTINGS) so the page opens instead of being refused. */
    /**
     * toSystemOpt: the ADB guide's button scrolls straight to 'Disable system optimization' (Settings' standard
     * highlight extra with that item's key; device: ColorOS scrolls to it). Without the item (Korean and the flag off)
     * the page simply opens at the top.
     */
    private void openDeveloperOptions(boolean toSystemOpt) {
        boolean wasOff = !Tweaks.developerOptionsOn(this);
        if (wasOff && !Tweaks.enableDeveloperOptions(this)) {
            Toast.makeText(this, "개발자 옵션이 꺼져 있습니다.\n휴대폰 정보에서 버전 번호를\n7번 눌러 직접 켜주세요.", Toast.LENGTH_LONG).show();
            Tweaks.start(this, new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS));
            return;
        }
        if (wasOff) Toast.makeText(this, "개발자 옵션을 켰습니다.", Toast.LENGTH_SHORT).show();
        Intent developer = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
        if (toSystemOpt) developer.putExtra(":settings:fragment_args_key", "safecenter_system_optimization");
        if (getPackageManager().resolveActivity(developer, 0) != null && Tweaks.start(this, developer)) return;
        // Device: after developer options are switched off in Settings, the page itself is disabled (launch result -91,
        // "not resolved") even once the setting is back on. Settings enables it again when one of its own screens
        // opens, so open Settings and follow with the page as soon as it resolves.
        if (!Tweaks.start(this, new Intent(Settings.ACTION_SETTINGS))) {
            Toast.makeText(this, "개발자 옵션 화면을 열 수 없습니다.", Toast.LENGTH_LONG).show();
            return;
        }
        long until = android.os.SystemClock.uptimeMillis() + DEVELOPER_WAIT;
        Runnable follow = new Runnable() {
            @Override public void run() {
                if (getPackageManager().resolveActivity(developer, 0) != null) { Tweaks.start(SetupActivity.this, developer); return; }
                if (android.os.SystemClock.uptimeMillis() < until) status.postDelayed(this, 250);
                else Toast.makeText(SetupActivity.this, "설정 → 시스템 및 업데이트 →\n개발자 옵션에서 열어주세요.", Toast.LENGTH_LONG).show();
            }
        };
        status.postDelayed(follow, 250);
    }

    private static final long DEVELOPER_WAIT = 5_000;

    /** A thin rule between dialog sections, with the same spacing as the paragraphs. */
    private void rule(LinearLayout parent) {
        android.view.View line = new android.view.View(parent.getContext());
        line.setBackgroundColor(0x40808080);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1)));
        params.topMargin = dp(8); // more air around each rule (user request)
        params.bottomMargin = dp(20);
        parent.addView(line, params);
    }

    /** A command box (block with code=true) with a small "복사" button at its top-right corner. */
    private void codeBlock(LinearLayout parent, String command) {
        android.widget.FrameLayout frame = new android.widget.FrameLayout(parent.getContext());
        LinearLayout holder = new LinearLayout(parent.getContext());
        holder.setOrientation(LinearLayout.VERTICAL);
        block(holder, command, true);
        TextView code = (TextView) holder.getChildAt(0);
        code.setPadding(dp(12), dp(10), dp(64), dp(10)); // room for the button
        frame.addView(holder, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        TextView copy = phrase(new TextView(parent.getContext()));
        copy.setText("복사"); copy.setTextSize(13); copy.setTextColor(accent);
        copy.setPadding(dp(10), dp(4), dp(10), dp(4));
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
        fill.setCornerRadius(dp(12)); fill.setColor((accent & 0x00FFFFFF) | 0x26000000);
        copy.setBackground(fill);
        copy.setOnClickListener(v -> {
            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("OpdCTS ADB 명령", command));
            Toast.makeText(this, "명령을 복사했습니다.", Toast.LENGTH_SHORT).show();
        });
        android.widget.FrameLayout.LayoutParams at = new android.widget.FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP | android.view.Gravity.END);
        at.setMargins(0, dp(6), dp(6), 0);
        frame.addView(copy, at);
        parent.addView(frame, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }

    /** Dialog paragraph; code=true renders a selectable, wrapping monospace box like a markdown code fence. */
    /** A bold heading line above the body, as the dialogs' "Breeno 상태" block. */
    private static CharSequence heading(String title, String body) {
        return new SpannableStringBuilder()
            .append(title, new StyleSpan(android.graphics.Typeface.BOLD), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            .append("\n").append(body);
    }

    private void block(LinearLayout parent, CharSequence value, boolean code) {
        TextView view = phrase(new TextView(parent.getContext()));
        view.setTextAppearance(android.R.style.TextAppearance_Material_Subhead);
        view.setText(value);
        if (code) {
            android.graphics.drawable.GradientDrawable box = new android.graphics.drawable.GradientDrawable();
            box.setColor(0x26808080); // Translucent gray reads on both light and dark dialog backgrounds.
            box.setCornerRadius(dp(6));
            view.setBackground(box);
            view.setPadding(dp(12), dp(10), dp(12), dp(10));
            view.setTypeface(android.graphics.Typeface.MONOSPACE);
            view.setTextSize(13);
            view.setTextIsSelectable(true);
        }
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(12);
        parent.addView(view, params);
    }

    /**
     * Status and navigation bar icons dark on the light page (user report: the clock was white on light gray in light
     * mode; the DeviceDefault theme leaves them light). Dark mode keeps them light.
     */
    static void darkBarIcons(android.view.Window window, boolean dark) {
        android.view.WindowInsetsController bars = window.getInsetsController();
        if (bars == null) return;
        int mask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
            | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
        bars.setSystemBarsAppearance(dark ? mask : 0, mask);
    }

    /** Korean wraps per character by default ("기기 로그 / 로"); phrase style keeps words together (Android 13+). */
    private static <T extends TextView> T phrase(T view) {
        if (Build.VERSION.SDK_INT >= 33) view.setLineBreakWordStyle(android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE);
        return view;
    }

    /** Dialog bodies get the same word-kept wrapping; the message view exists only once the dialog is shown. */
    private static void showPhrased(AlertDialog.Builder builder) {
        TextView message = builder.show().findViewById(android.R.id.message);
        if (message != null) phrase(message);
    }

    /** GPL-3.0 notice, source link and the bundled Apache-2.0 notice (shipped as res/raw, read locally). */
    private void showLicenses() {
        StringBuilder notice = new StringBuilder("이 앱은 GNU General Public License 3.0\n(GPL-3.0-only)으로 배포됩니다.\n"
            + "보증 없이 제공됩니다.\n소스 코드와 라이선스 전문은 아래 저장소에 있습니다.\n"
            + "https://github.com/JngVedere/OPD2515_CST\n\n"
            + "참고한 프로젝트(코드 미포함):\nColorGoogle, MiCTS, MindTrigger Assist (모두 GPL-3.0)\n\n"
            + "포함된 라이브러리:\nAndroidHiddenApiBypass 6.1 (LSPosed, Apache License 2.0)\n"
            + "Shizuku-API 13.1.5 (RikkaW, MIT License)\n\n");
        for (String name : new String[]{"notice_hidden_api_bypass", "notice_shizuku_api", "notice_debloat_list"}) {
            int raw = getResources().getIdentifier(name, "raw", getPackageName());
            if (raw == 0) continue;
            try (java.io.InputStream in = getResources().openRawResource(raw)) {
                notice.append(ShizukuSetup.read(in)).append("\n\n"); // InputStream.readAllBytes is API 33 (minSdk 30)
            } catch (java.io.IOException | RuntimeException unreadable) { }
        }
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(8), dp(24), 0);
        block(panel, notice, true);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        scroll.addView(panel);
        new AlertDialog.Builder(this).setTitle("오픈소스 라이선스").setView(scroll).setPositiveButton("닫기", null).show();
    }

    /**
     * 편의 기능 타일: what each quick settings tile of this app shows (its own manifest icon and name) and does. Tiles are
     * added from the quick settings edit screen, or with each tile's 바로 추가 here (addTile); the app never asks by itself.
     */
    private void showTiles() {
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("빠른 설정 타일 안내");
        LinearLayout panel = new LinearLayout(builder.getContext());
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(8), dp(24), 0);
        block(panel, "빠른 설정을 내린 뒤 편집(연필) 화면의\n'더 많은 타일'에서 아래 타일을 추가할 수 있습니다.", false);
        tileInfo(panel, BarTile.class, "이 앱의 하단 실행을 켜고 끕니다.\n길게 누르면 이 설정 화면이 열립니다.");
        tileInfo(panel, LaunchTile.Search.class, "서클 투 서치를 엽니다.\n잠겨 있으면 잠금을 푼 뒤 열립니다.");
        tileInfo(panel, LaunchTile.Assistant.class, "Gemini Assistant를 엽니다.\n전원 버튼 기능이 꺼져 있어도 동작합니다.");
        tileInfo(panel, DimTile.class, "화면 더 어둡게(Extra Dim)를 켜고 끕니다.\n보안 설정 쓰기 권한이 필요합니다.\n길게 누르면 '화면 더 어둡게' 설정이 열립니다.");
        tileInfo(panel, KeepAwakeTile.class, "활성화 시 화면이 자동으로 꺼지지 않습니다.");
        ScrollView scroll = new ScrollView(builder.getContext());
        scroll.addView(panel);
        builder.setView(scroll).setNegativeButton("닫기", null).show();
    }

    // --- Shizuku 연동 (experimental) ---------------------------------------------------------------------------------

    /** Non-null while the Shizuku guide is open: onResume re-checks the steps after a trip to Shizuku or Settings. */
    private Runnable shizukuRefresh;
    private boolean shizukuRunning;

    /** One checklist line of the guide: done = green check and struck-through text, pending = orange dot and an arrow. */
    private final class GuideStep {
        final TextView mark = new TextView(SetupActivity.this), label = phrase(new TextView(SetupActivity.this)),
            arrow = new TextView(SetupActivity.this);
        final LinearLayout row = new LinearLayout(SetupActivity.this);

        GuideStep(LinearLayout panel, String text, Runnable action) {
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(52));
            mark.setTextSize(18); mark.setGravity(android.view.Gravity.CENTER);
            row.addView(mark, new LinearLayout.LayoutParams(dp(32), ViewGroup.LayoutParams.WRAP_CONTENT));
            label.setText(text); label.setTextSize(16); label.setPadding(dp(8), 0, dp(8), 0);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            arrow.setText("→"); arrow.setTextSize(20); arrow.setTextColor(accent);
            row.addView(arrow);
            row.setOnClickListener(v -> action.run());
            panel.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        void show(boolean done) {
            mark.setText(done ? "✓" : "●");
            mark.setTextColor(done ? 0xFF22A35A : Slider.WARN_COLOR);
            label.setPaintFlags(done ? label.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG
                : label.getPaintFlags() & ~android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            label.setAlpha(done ? 0.55f : 1f);
            arrow.setVisibility(done ? android.view.View.INVISIBLE : android.view.View.VISIBLE);
            row.setClickable(!done);
        }
    }

    private void shizukuGuide() { shizukuGuide(false); }

    /**
     * fromChooser: opened from the first-run 설치 방법 선택, so it also offers 다른 방법 back to it. Closes only with its
     * buttons (user request). No separate run button (user request): once Shizuku grants OpdCTS, the setup starts by
     * itself while this app still lacks its ADB permissions; one try per visit, again after returning to the screen.
     */
    private void shizukuGuide(boolean fromChooser) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(8), dp(24), 0);
        block(panel, "Shizuku와 연동하여 간편하게 OpdCTS를 사용할 수 있습니다.", false);
        // Required first, as adb_setup.ps1's prerequisite check: the setup makes Google the assistant (Gemini, Circle to Search).
        GuideStep google = new GuideStep(panel, "Google 앱 설치", () -> openPlayStore(ShizukuSetup.GOOGLE));
        GuideStep usb = new GuideStep(panel, "(선택 사항) USB 디버깅 활성화", () -> openDeveloperOptions(false));
        // Before Shizuku (user finding, device): with it off, ColorOS also blocks other apps' Shizuku access, so the user
        // switches it on directly; nothing here can do it for them.
        GuideStep sysOpt = new GuideStep(panel, "Disable system optimization 활성화", () -> promptSystemOptimization(false));
        sysOptAutoOpened = false; // a new guide session may open the walkthrough by itself once
        GuideStep install = new GuideStep(panel, "Shizuku 앱 설치", this::openShizukuStore);
        GuideStep start = new GuideStep(panel, "Shizuku 서비스 시작", this::openShizuku);
        GuideStep grant = new GuideStep(panel, "Shizuku에서 OpdCTS에 권한을 부여하세요", this::requestShizukuGrant);
        TextView progress = phrase(new TextView(this));
        progress.setTextSize(14); progress.setTextColor(secondary); progress.setPadding(0, dp(12), 0, dp(4));
        panel.addView(progress);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(panel);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("Shizuku 연동").setView(scroll)
            .setNegativeButton("닫기", null);
        if (fromChooser) builder.setNeutralButton("다른 방법", (d, w) -> setupMethods());
        AlertDialog dialog = builder.create();
        dialog.setCancelable(false);
        boolean[] attempted = {false};
        int[] stateRequest = {0};
        Runnable[] self = new Runnable[1];
        Runnable refresh = () -> {
            boolean installed = ShizukuSetup.installed(this), live = ShizukuSetup.running(), allowed = ShizukuSetup.granted();
            boolean hasGoogle = ShizukuSetup.installed(this, ShizukuSetup.GOOGLE);
            google.show(hasGoogle);
            usb.show(ShizukuSetup.adbEnabled(this));
            install.show(installed);
            start.show(installed && live);
            grant.show(allowed);
            boolean done = BootRecovery.permitted(this) && BarService.logsPermitted(this);
            int request = ++stateRequest[0];
            new Thread(() -> { // the state may need a getprop through Shizuku: off the main thread
                Boolean on = ShizukuSetup.systemOptimizationState();
                runOnUiThread(() -> {
                    if (!dialog.isShowing() || isDestroyed() || request != stateRequest[0]) return;
                    // Existing grants and a previous manual confirmation cannot prove the option is still on.
                    sysOpt.show(Boolean.TRUE.equals(on));
                    sysOpt.label.setText(on == null ? "Disable system optimization 활성화 · 확인 불가"
                        : "Disable system optimization 활성화");
                    if (done && !shizukuRunning) {
                        progress.setText(Boolean.FALSE.equals(on) ? "Disable system optimization이 꺼져 있습니다."
                            : on == null ? "Disable system optimization의 현재 상태를 확인하지 못했습니다."
                            : "최초 설정이 완료되었습니다.");
                    } else if (allowed && !hasGoogle && !shizukuRunning) {
                        progress.setText("Google 앱을 설치하면 설정이 진행됩니다.");
                    } else if (allowed && !shizukuRunning && !attempted[0]) {
                        attempted[0] = true;
                        // Unknown firmware may still attempt setup, but never receives a completed option mark.
                        if (Boolean.FALSE.equals(on)) promptSystemOptimization(true);
                        else runShizukuSetup(progress, self[0]);
                    }
                });
            }, "PadSystemOpt").start();
        };
        self[0] = refresh;
        dialog.show();
        android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
        rikka.shizuku.Shizuku.OnBinderReceivedListener received = refresh::run;
        rikka.shizuku.Shizuku.OnBinderDeadListener dead = refresh::run;
        rikka.shizuku.Shizuku.OnRequestPermissionResultListener result = (code, granted) -> {
            if (code == ShizukuSetup.PERMISSION_REQUEST) {
                if (granted == PackageManager.PERMISSION_GRANTED) ShizukuSetup.ensureAutoRevokeExempt(this);
                refresh.run();
            }
        };
        try {
            rikka.shizuku.Shizuku.addBinderReceivedListener(received, main);
            rikka.shizuku.Shizuku.addBinderDeadListener(dead, main);
            rikka.shizuku.Shizuku.addRequestPermissionResultListener(result, main);
        } catch (RuntimeException | LinkageError unavailable) { }
        guideOpen = true; guideFromChooser = fromChooser;
        // Also run when this screen is destroyed with the guide still up (recreation does not dismiss it).
        shizukuCleanup = () -> {
            shizukuRefresh = null;
            try {
                rikka.shizuku.Shizuku.removeBinderReceivedListener(received);
                rikka.shizuku.Shizuku.removeBinderDeadListener(dead);
                rikka.shizuku.Shizuku.removeRequestPermissionResultListener(result);
            } catch (RuntimeException | LinkageError unavailable) { }
        };
        dialog.setOnDismissListener(d -> {
            guideOpen = false;
            if (shizukuCleanup != null) { shizukuCleanup.run(); shizukuCleanup = null; }
        });
        // Back on this screen (from Shizuku, or after fixing 'Disable system optimization'): one more automatic try.
        shizukuRefresh = () -> { attempted[0] = false; refresh.run(); };
        refresh.run();
    }

    /** The walkthrough was opened automatically once in this guide session (no reopening on every return). */
    private boolean sysOptAutoOpened;

    /**
     * The user switches 'Disable system optimization' on themselves (user request: ColorOS lists it only in English, and
     * while it is off other apps' Shizuku access is blocked), guided by a floating window over Settings
     * (SysOptGuideActivity). Back here, the Shizuku guide re-reads the state and runs the setup once it is on.
     */
    private void promptSystemOptimization(boolean auto) {
        if (auto) {
            if (sysOptAutoOpened) return;
            sysOptAutoOpened = true;
        }
        SysOptGuideActivity.open(this);
    }

    private void openShizukuStore() { openPlayStore(ShizukuSetup.PACKAGE); }

    /** Google Play only (user request): market:// alone opened the OPPO App Market on ColorOS. */
    private void openPlayStore(String packageName) {
        Intent store = new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + packageName))
            .setPackage("com.android.vending").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { startActivity(store); }
        catch (ActivityNotFoundException noPlay) {
            try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=" + packageName))); }
            catch (ActivityNotFoundException noBrowser) { Toast.makeText(this, "설치 페이지를 열 수 없습니다.", Toast.LENGTH_SHORT).show(); }
        }
    }

    private void openShizuku() {
        Intent launch = getPackageManager().getLaunchIntentForPackage(ShizukuSetup.PACKAGE);
        if (launch == null) { Toast.makeText(this, "먼저 Shizuku 앱을 설치해주세요.", Toast.LENGTH_SHORT).show(); return; }
        Toast.makeText(this, "Shizuku에서 '무선 디버깅으로 시작'을 진행한 뒤\n이 화면으로 돌아와주세요.", Toast.LENGTH_LONG).show();
        startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
    }

    private void requestShizukuGrant() {
        if (!ShizukuSetup.running()) { Toast.makeText(this, "먼저 Shizuku 서비스를 시작해주세요.", Toast.LENGTH_SHORT).show(); return; }
        try {
            if (rikka.shizuku.Shizuku.isPreV11()) {
                Toast.makeText(this, "Shizuku를 최신 버전으로 업데이트해주세요.", Toast.LENGTH_LONG).show();
            } else if (rikka.shizuku.Shizuku.shouldShowRequestPermissionRationale()) {
                // Denied with "don't ask again": only Shizuku's own app list can change it now.
                Toast.makeText(this, "Shizuku → 권한 부여된 앱에서 OpdCTS를 허용해주세요.", Toast.LENGTH_LONG).show();
                openShizuku();
            } else {
                pausedSinceGrantRequest = false;
                rikka.shizuku.Shizuku.requestPermission(ShizukuSetup.PERMISSION_REQUEST);
                status.removeCallbacks(grantPromptCheck);
                status.postDelayed(grantPromptCheck, GRANT_PROMPT_WAIT);
            }
        } catch (RuntimeException | LinkageError unavailable) {
            Toast.makeText(this, "Shizuku에 연결할 수 없습니다.", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * Device (2026-11-29): a Shizuku server started before Shizuku was reinstalled still answered (so the service step
     * read as running) but its permission prompt never opened, with no error: it still points at the removed app.
     * Shizuku's prompt is its own activity, which pauses this one; no pause and no grant after the wait = no prompt.
     */
    private static final long GRANT_PROMPT_WAIT = 2500;
    private boolean pausedSinceGrantRequest;
    private final Runnable grantPromptCheck = () -> {
        if (isFinishing() || isDestroyed() || pausedSinceGrantRequest || ShizukuSetup.granted()) return;
        new AlertDialog.Builder(this).setTitle("권한 요청 창이 뜨지 않았습니다")
            .setMessage("다음을 확인한 뒤 다시 시도해주세요.\n"
                + "· 'Disable system optimization'이 켜져 있는지 (꺼져 있으면 Shizuku 접근이 막힙니다)\n"
                + "· Shizuku를 다시 설치하거나 업데이트했다면, Shizuku 앱에서 서비스를 다시 시작했는지")
            .setPositiveButton("Shizuku 열기", (d, w) -> openShizuku())
            .setNegativeButton("닫기", null).show();
    };

    /**
     * Runs ShizukuSetup's stages off the main thread, then hands the READ_LOGS grant (which ends this process) to the
     * detached final script, which reopens the app. A refused pm grant usually means ColorOS's 'Disable system
     * optimization' is off (device, same as over ADB): the user is asked to switch it on again.
     */
    private void runShizukuSetup(TextView progress, Runnable refresh) {
        if (shizukuRunning) return;
        shizukuRunning = true;
        refresh.run();
        boolean fresh = ShizukuSetup.firstSetup(preferences.getAll());
        new Thread(() -> {
            StringBuilder failures = new StringBuilder();
            boolean blocked = false;
            for (ShizukuSetup.Stage stage : ShizukuSetup.stages()) {
                runOnUiThread(() -> progress.setText(stage.label() + " 중…"));
                for (String command : stage.commands()) {
                    String error = ShizukuSetup.run(command);
                    if (error == null) continue;
                    failures.append("· ").append(stage.label()).append(": ").append(error).append('\n');
                    if (command.contains("WRITE_SECURE_SETTINGS")) blocked = true;
                }
                if (blocked) break;
            }
            boolean stop = blocked;
            String summary = failures.toString();
            runOnUiThread(() -> {
                shizukuRunning = false;
                if (isFinishing() || isDestroyed()) return;
                if (stop) {
                    // Refused although the option read as on (e.g. switched off again): ask again, then retry.
                    progress.setText("권한 부여가 거부되었습니다.\n\n" + summary);
                    refresh.run();
                    promptSystemOptimization(true); // back here with it on, the guide runs the setup again
                    return;
                }
                progress.setText((summary.isEmpty() ? "" : "일부 단계가 실패했습니다.\n" + summary + "\n")
                    + "기기 로그 권한을 부여합니다.\n이 앱이 잠시 종료된 뒤 다시 열립니다.");
                new Thread(() -> {
                    try { ShizukuSetup.startFinal(fresh); }
                    catch (Exception | LinkageError error) {
                        runOnUiThread(() -> {
                            progress.setText("마지막 단계를 시작하지 못했습니다 (" + error.getClass().getSimpleName() + ").");
                            refresh.run();
                        });
                    }
                }, "PadShizukuFinal").start();
            });
        }, "PadShizukuSetup").start();
    }

    /** One tile row: the tile's manifest icon and label, then what it does. */
    /** 바로 추가 (user request: one per tile in the guide): the system's add-tile prompt (API 33+). */
    private void addTile(ComponentName component, CharSequence label, int iconRes) {
        getSystemService(StatusBarManager.class).requestAddTileService(component, label,
            android.graphics.drawable.Icon.createWithResource(this, iconRes), getMainExecutor(), result -> {
                if (result == StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED)
                    Toast.makeText(this, "이미 추가된 타일입니다.", Toast.LENGTH_SHORT).show();
                else if (result >= 1000) // an error code (another request open, not in the foreground, ...)
                    Toast.makeText(this, "타일을 추가할 수 없습니다.\n빠른 설정 편집 화면에서 추가해 주세요.", Toast.LENGTH_LONG).show();
            });
    }

    private void tileInfo(LinearLayout panel, Class<?> tile, String description) {
        android.graphics.drawable.Drawable icon = null;
        CharSequence label = tile.getSimpleName();
        ComponentName component = new ComponentName(this, tile);
        int iconRes = getApplicationInfo().icon;
        try {
            android.content.pm.ServiceInfo info = getPackageManager().getServiceInfo(component, 0);
            icon = info.loadIcon(getPackageManager());
            label = info.loadLabel(getPackageManager());
            if (info.getIconResource() != 0) iconRes = info.getIconResource();
        } catch (PackageManager.NameNotFoundException missing) { }
        rule(panel);
        LinearLayout row = new LinearLayout(panel.getContext());
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        android.widget.ImageView image = new android.widget.ImageView(panel.getContext());
        if (icon != null) { icon.mutate().setTint(accent); image.setImageDrawable(icon); }
        LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(28), dp(28));
        iconParams.rightMargin = dp(12);
        row.addView(image, iconParams);
        TextView name = phrase(new TextView(panel.getContext()));
        name.setTextAppearance(android.R.style.TextAppearance_Material_Subhead);
        name.setTypeface(null, android.graphics.Typeface.BOLD);
        name.setText(label);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (Build.VERSION.SDK_INT >= 33) {
            CharSequence tileLabel = label; int tileIcon = iconRes;
            pill(row, "바로 추가", () -> addTile(component, tileLabel, tileIcon));
            ((LinearLayout.LayoutParams) row.getChildAt(row.getChildCount() - 1).getLayoutParams()).rightMargin = 0;
        }
        LinearLayout.LayoutParams rowParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rowParams.bottomMargin = dp(6);
        panel.addView(row, rowParams);
        block(panel, description, false);
    }

    private void showFacing(boolean active) {
        boolean horizontal = landscape();
        for (int i = 0; i < areaDirectionButtons.length; i++) {
            TextView button = areaDirectionButtons[i];
            boolean selected = active && horizontal == (i == 0);
            int color = selected ? TouchArea.previewColor(i == 0) : secondary;
            button.setTextColor(color);
            button.setSelected(selected);
            button.setEnabled(active);
            android.graphics.drawable.GradientDrawable box = new android.graphics.drawable.GradientDrawable();
            box.setCornerRadius(dp(10));
            box.setColor(selected ? (color & 0x00FFFFFF) | 0x26000000 : 0x1A808080);
            box.setStroke(dp(selected ? 2 : 1), color);
            button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((color & 0x00FFFFFF) | 0x33000000), box, null));
        }
    }

    private void editAreaDirection(boolean horizontal) {
        if (isInMultiWindowMode()) {
            Toast.makeText(this, "화면 방향을 바꾸려면 앱을 전체 화면으로 여세요.", Toast.LENGTH_SHORT).show();
            return;
        }
        areaOrientationRequested = true;
        setRequestedOrientation(horizontal ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            : android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT);
    }

    private TextView text(String value, int size) {
        TextView view = phrase(new TextView(this));
        view.setText(value); view.setTextSize(size);
        if (EXPERIMENTAL.equals(section.getTag()) && value.contains("단점:")) { // the risk label stands out (user request)
            SpannableStringBuilder marked = new SpannableStringBuilder(value);
            for (int at = value.indexOf("단점:"); at >= 0; at = value.indexOf("단점:", at + 1))
                marked.setSpan(new StyleSpan(android.graphics.Typeface.BOLD), at, at + 3, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            view.setText(marked);
        }
        view.setPadding(0, dp(5), 0, dp(9));
        if (size == 14) { view.setTextColor(secondary); view.setLineSpacing(dp(2), 1f); } // 14sp = description, like the status card detail.
        // Card descriptions follow Detail / Compact; the footer (body) and the experimental box always show theirs.
        if (size == 14 && section != body && !EXPERIMENTAL.equals(section.getTag())) details.add(view);
        section.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    /** Plain rounded card on the gray page, shared by the status card and the settings sections. */
    private LinearLayout card() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable shade = new android.graphics.drawable.GradientDrawable();
        shade.setColor(cardColor);
        shade.setCornerRadius(dp(20));
        card.setBackground(shade);
        return card;
    }

    // --- Bottom navigation ------------------------------------------------------------------------------------------

    /** Floating pill of icon-only tabs (user request, like 欢太工具箱); the names stay as content descriptions. */
    private void buildNavBar(int page) {
        navTabWidth = navigationTabWidth();
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
        pill.setColor(cardColor);
        pill.setCornerRadius(dp(32));
        navBar.setBackground(pill);
        navBar.setElevation(dp(8));
        navBar.setPadding(dp(8), dp(8), dp(8), dp(8)); // equal on all sides: the tabs sit in the pill's middle
        // The pill floats over the page: a touch on its padding or shadow must not reach the button behind it (device:
        // tapping the pill's edge opened 기본 어시스턴트 설정 underneath). The tabs still get their taps first.
        navBar.setClickable(true);
        navBar.setOnTouchListener((v, event) -> true);
        // The well is one view under the tabs, so switching slides it from tab to tab instead of swapping backgrounds.
        navWell = new android.view.View(this);
        navWell.setBackground(engraved());
        navBar.addView(navWell, new android.widget.FrameLayout.LayoutParams(navTabWidth, dp(48)));
        navTabs = new LinearLayout(this);
        navTabs.setOrientation(LinearLayout.HORIZONTAL);
        navBar.addView(navTabs, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        tabs[HOME] = homeTab = navItem("홈", "ic_nav_home", HOME);
        tabs[TOOLS] = navItem("도구", "ic_nav_tools", TOOLS);
        tabs[PROTECTION] = navItem("보호", "ic_nav_protection", PROTECTION);
        tabs[PROTECTION].setVisibility(pageIndex(PROTECTION) >= 0 ? android.view.View.VISIBLE : android.view.View.GONE);
        tabs[ADVANCED] = navItem("고급 설정", "ic_nav_advanced", ADVANCED);
        tabs[ADVANCED].setVisibility(pageIndex(ADVANCED) >= 0 ? android.view.View.VISIBLE : android.view.View.GONE);
        tabs[DEVELOPER] = navItem("명령어", "ic_nav_developer", DEVELOPER);
        tabs[DEVELOPER].setVisibility(pageIndex(DEVELOPER) >= 0 ? android.view.View.VISIBLE : android.view.View.GONE);
        tabs[SETTINGS] = settingsTab = navItem("설정", "ic_nav_settings", SETTINGS);
        int start = pageIndex(page) >= 0 ? page : HOME;
        currentPage = start == HOME ? SETTINGS : HOME; // so the first switchPage applies everything
        switchPage(start, false);
    }

    private static final int TAB_WIDTH = 84;
    private int navTabWidth;
    private final android.widget.ImageView[] tabs = new android.widget.ImageView[PAGES];

    private android.widget.ImageView navItem(String label, String icon, int page) {
        android.widget.ImageView item;
        if (page == SETTINGS) {
            item = new android.widget.ImageView(this) {
                private final android.graphics.Paint warning = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
                @Override protected void onDraw(android.graphics.Canvas canvas) {
                    super.onDraw(canvas);
                    if (!permissionWarning) return;
                    warning.setColor(0xFFEF4444);
                    // Independent of the icon tint: 45 degrees above its right edge, also while unselected.
                    canvas.drawCircle(getWidth() / 2f + dp(10), getHeight() / 2f - dp(10), dp(3), warning);
                }
            };
        } else item = new android.widget.ImageView(this);
        item.setScaleType(android.widget.ImageView.ScaleType.CENTER_INSIDE);
        item.setPadding(dp(12), dp(10), dp(12), dp(10));
        item.setContentDescription(label);
        int id = getResources().getIdentifier(icon, "drawable", getPackageName()); // no R class in this build
        if (id != 0) item.setImageDrawable(getDrawable(id).mutate());
        item.setOnClickListener(v -> showPage(page));
        navTabs.addView(item, new LinearLayout.LayoutParams(navTabWidth, dp(48)));
        return item;
    }

    /**
     * The selected tab sits in a recessed well (user request: 음각): a fill a shade darker than the pill and a soft
     * shadow along the top inner edge, as if pressed into it.
     */
    private android.graphics.drawable.Drawable engraved() {
        android.graphics.drawable.GradientDrawable well = new android.graphics.drawable.GradientDrawable();
        well.setColor(night ? 0xFF2C2C2E : 0xFFE4E6EA);
        well.setCornerRadius(dp(24));
        android.graphics.drawable.GradientDrawable shade = new android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{night ? 0x66000000 : 0x24000000, 0x00000000, 0x00000000});
        shade.setCornerRadius(dp(24));
        return new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{well, shade});
    }

    private int currentPage;

    private int[] navigationOrder() {
        boolean advanced = preferences.getBoolean(ADVANCED_MENU, false);
        boolean developer = preferences.getBoolean(DEVELOPER_MENU, false);
        if (advanced && developer) return new int[]{HOME, TOOLS, PROTECTION, ADVANCED, DEVELOPER, SETTINGS};
        if (advanced) return new int[]{HOME, TOOLS, PROTECTION, ADVANCED, SETTINGS};
        if (developer) return new int[]{HOME, TOOLS, PROTECTION, DEVELOPER, SETTINGS};
        return new int[]{HOME, TOOLS, PROTECTION, SETTINGS};
    }

    private int navigationTabWidth() {
        android.view.WindowMetrics metrics = getWindowManager().getCurrentWindowMetrics();
        android.graphics.Insets insets = metrics.getWindowInsets().getInsetsIgnoringVisibility(
            android.view.WindowInsets.Type.systemBars() | android.view.WindowInsets.Type.displayCutout());
        int available = metrics.getBounds().width() - insets.left - insets.right - dp(32);
        return Math.max(1, Math.min(dp(TAB_WIDTH), available / pageOrder.length));
    }

    private int pageIndex(int page) {
        for (int i = 0; i < pageOrder.length; i++) if (pageOrder[i] == page) return i;
        return -1;
    }

    private void updateOptionalMenus() {
        if (!preferences.getBoolean(DEVELOPER_MENU, false) && shellSession != null) shellSession.stop();
        pageOrder = navigationOrder();
        for (int page : new int[]{PROTECTION, ADVANCED, DEVELOPER})
            tabs[page].setVisibility(pageIndex(page) >= 0 ? android.view.View.VISIBLE : android.view.View.GONE);
        navTabWidth = navigationTabWidth();
        navWell.getLayoutParams().width = navTabWidth;
        navWell.requestLayout();
        for (android.widget.ImageView tab : tabs) {
            tab.getLayoutParams().width = navTabWidth;
            tab.requestLayout();
        }
        // Only the tab bar changes. Reapplying the current page scrolls to the top for a frame and visibly flashes.
        if (pageIndex(currentPage) < 0) switchPage(TOOLS, false);
        else moveWell(currentPage, false);
    }

    private void showPage(int page) { switchPage(page, true); }

    /**
     * Shows a page. Animated: the page slides out toward the side it leaves by and the other slides in, while the well
     * glides to the new tab and the icon colors cross-fade (user request: natural transition, also for swipes).
     */
    private void switchPage(int page, boolean animate) {
        if (homeTab == null || pageIndex(page) < 0) return;
        boolean change = page != currentPage;
        boolean right = pageIndex(page) > pageIndex(currentPage);
        currentPage = page;
        moveWell(page, animate);
        if (!change) { springBack(); return; }
        int width = pageScroll.getWidth();
        if (!animate || width == 0) {
            Tween.cancel(pageTween);
            pageScroll.setTranslationX(0); pageScroll.setAlpha(1f);
            applyPage(page);
            return;
        }
        float shift = width * 0.25f * (right ? 1 : -1);
        float fromX = pageScroll.getTranslationX(), fromAlpha = pageScroll.getAlpha();
        pageTween = Tween.start(pageTween, pageScroll, 110, new android.view.animation.AccelerateInterpolator(), f -> {
            pageScroll.setTranslationX(fromX + (-shift - fromX) * f);
            pageScroll.setAlpha(fromAlpha * (1 - f));
        }, () -> {
            applyPage(page);
            pageTween = Tween.start(null, pageScroll, 200, new android.view.animation.DecelerateInterpolator(), f -> {
                pageScroll.setTranslationX(shift * (1 - f));
                pageScroll.setAlpha(f);
            }, null);
        });
    }

    /**
     * In-app transitions on frame callbacks, so the device's animation scale (this app's own 애니메이션 배율 option or
     * developer options) never shortens or skips them (user request). View.animate()/ValueAnimator multiply their duration
     * by animator_duration_scale and end at once when it is 0. Main thread only.
     */
    private static final class Tween implements Runnable {
        private final android.view.View host;
        private final long duration;
        private final android.animation.TimeInterpolator curve;
        private final java.util.function.Consumer<Float> step;
        private final Runnable end;
        private long started = -1;
        private boolean cancelled;

        private Tween(android.view.View host, long duration, android.animation.TimeInterpolator curve,
                java.util.function.Consumer<Float> step, Runnable end) {
            this.host = host; this.duration = duration; this.curve = curve; this.step = step; this.end = end;
        }

        /** Cancels previous (if any) and starts a new tween on host; step receives the interpolated fraction 0..1. */
        static Tween start(Tween previous, android.view.View host, long duration, android.animation.TimeInterpolator curve,
                java.util.function.Consumer<Float> step, Runnable end) {
            cancel(previous);
            Tween tween = new Tween(host, duration, curve, step, end);
            host.postOnAnimation(tween);
            return tween;
        }

        static void cancel(Tween tween) {
            if (tween == null) return;
            tween.cancelled = true;
            tween.host.removeCallbacks(tween);
        }

        @Override public void run() {
            if (cancelled) return;
            long now = android.os.SystemClock.uptimeMillis();
            if (started < 0) started = now;
            float t = Math.min(1f, (now - started) / (float) duration);
            step.accept(curve.getInterpolation(t));
            if (t < 1f) host.postOnAnimation(this);
            else { cancelled = true; if (end != null) end.run(); }
        }
    }

    private Tween pageTween, wellTween;
    private final Tween[] tintTweens = new Tween[PAGES];

    private void applyPage(int page) {
        if (page != DEVELOPER && shellPanel != null) shellPanel.leave();
        pageScroll.scrollTo(0, 0);
        LinearLayout[] pages = {homePage, toolsPage, settingsPage, protectionPage, developerPage, advancedPage};
        for (int i = 0; i < pages.length; i++) pages[i].setVisibility(i == page ? android.view.View.VISIBLE : android.view.View.GONE);
        if (page == ADVANCED && hiddenOptionsPanel != null) hiddenOptionsPanel.refresh();
        if (page == HOME && dismissedCleanup != null) {
            dismissedCleanup = null;
            refreshWarnings();
        }
        updateAreaPreview();
    }

    /** Glides the well under the selected tab and fades the icon tints (selected: strong, other: gray). */
    private void moveWell(int page, boolean animate) {
        float target = pageIndex(page) * navTabWidth;
        Tween.cancel(wellTween);
        if (animate) {
            float from = navWell.getTranslationX();
            wellTween = Tween.start(null, navWell, 260, new android.view.animation.OvershootInterpolator(0.7f),
                f -> navWell.setTranslationX(from + (target - from) * f), null);
        } else navWell.setTranslationX(target);
        int strong = night ? 0xFFF2F2F2 : 0xFF1C1C1E;
        for (int i = 0; i < tabs.length; i++) {
            android.widget.ImageView tab = tabs[i];
            boolean selected = i == page;
            tab.setSelected(selected);
            int to = selected ? strong : secondary;
            android.content.res.ColorStateList now = tab.getImageTintList();
            Tween.cancel(tintTweens[i]);
            if (!animate || now == null) { tab.setImageTintList(android.content.res.ColorStateList.valueOf(to)); continue; }
            int from = now.getDefaultColor();
            android.animation.ArgbEvaluator argb = new android.animation.ArgbEvaluator();
            tintTweens[i] = Tween.start(null, tab, 200, new android.view.animation.LinearInterpolator(),
                f -> tab.setImageTintList(android.content.res.ColorStateList.valueOf((int) argb.evaluate(f, from, to))), null);
        }
    }

    private void springBack() {
        if (pageScroll.getTranslationX() == 0 && pageScroll.getAlpha() == 1f) return;
        float fromX = pageScroll.getTranslationX(), fromAlpha = pageScroll.getAlpha();
        pageTween = Tween.start(pageTween, pageScroll, 180, new android.view.animation.DecelerateInterpolator(), f -> {
            pageScroll.setTranslationX(fromX * (1 - f));
            pageScroll.setAlpha(fromAlpha + (1 - fromAlpha) * f);
        }, null);
    }

    // --- Swipe between the pages ----------------------------------------------------------------------------------
    // Swiping left or right anywhere except on a slider or a switch's toggle moves to the other page (user request).
    // While dragging, the page follows the finger a little and the well slides along; letting go past the threshold
    // finishes the switch, otherwise both spring back.

    private float swipeStartX, swipeStartY;
    private long swipeStartTime;
    private boolean swipeTracking, swiping;

    private boolean swipeEvent(android.view.MotionEvent event) {
        switch (event.getActionMasked()) {
            case android.view.MotionEvent.ACTION_DOWN:
                swipeStartX = event.getRawX(); swipeStartY = event.getRawY();
                swipeStartTime = event.getEventTime();
                swiping = false;
                swipeTracking = homeTab != null && !dragControlAt(getWindow().getDecorView(), swipeStartX, swipeStartY);
                return false;
            case android.view.MotionEvent.ACTION_MOVE: {
                if (!swipeTracking) return false;
                float dx = event.getRawX() - swipeStartX, dy = event.getRawY() - swipeStartY;
                if (!swiping) {
                    // Lighter than before (user request): starts at 16dp and allows a slightly diagonal drag.
                    if (Math.abs(dy) > dp(16) && Math.abs(dy) > Math.abs(dx)) { swipeTracking = false; return false; }
                    if (Math.abs(dx) < dp(16) || Math.abs(dx) < 1.5f * Math.abs(dy)) return false;
                    swiping = true;
                    android.view.MotionEvent cancel = android.view.MotionEvent.obtain(event);
                    cancel.setAction(android.view.MotionEvent.ACTION_CANCEL);
                    super.dispatchTouchEvent(cancel); // the row or button under the finger stops being pressed
                    cancel.recycle();
                    Tween.cancel(pageTween); Tween.cancel(wellTween);
                }
                int index = pageIndex(currentPage);
                int next = index + (dx < 0 ? 1 : -1); // left swipe: next visible tab
                boolean toward = next >= 0 && next < pageOrder.length;
                pageScroll.setTranslationX(dx * (toward ? 0.5f : 0.1f));
                float progress = toward ? Math.min(1f, Math.abs(dx) / (pageScroll.getWidth() * 0.35f)) : 0f;
                float from = index * navTabWidth, to = (toward ? next : index) * navTabWidth;
                navWell.setTranslationX(from + (to - from) * progress);
                return true;
            }
            case android.view.MotionEvent.ACTION_UP:
            case android.view.MotionEvent.ACTION_CANCEL: {
                boolean was = swiping;
                swiping = false; swipeTracking = false;
                if (!was) return false;
                float dx = event.getRawX() - swipeStartX;
                int next = pageIndex(currentPage) + (dx < 0 ? 1 : -1);
                boolean toward = next >= 0 && next < pageOrder.length;
                // Far enough (52dp or 12% of the width), or a quick flick (over 0.5dp per ms, at least 26dp).
                // Slightly shorter than before (64dp / 15% / 32dp, user request).
                long took = Math.max(1, event.getEventTime() - swipeStartTime);
                boolean flick = Math.abs(dx) > dp(26) && Math.abs(dx) / took > dp(1) * 0.5f;
                boolean go = event.getActionMasked() == android.view.MotionEvent.ACTION_UP && toward
                    && (flick || Math.abs(dx) > Math.min(dp(52), pageScroll.getWidth() * 0.12f));
                switchPage(go ? pageOrder[next] : currentPage, true); // not far enough: spring back
                return true;
            }
            default:
                return swiping;
        }
    }

    /** A slider anywhere, or the toggle end of a switch row: horizontal drags there belong to the control. */
    private boolean dragControlAt(android.view.View view, float x, float y) {
        if (view.getVisibility() != android.view.View.VISIBLE) return false;
        int[] at = new int[2];
        view.getLocationOnScreen(at);
        if (x < at[0] || y < at[1] || x >= at[0] + view.getWidth() || y >= at[1] + view.getHeight()) return false;
        if (view instanceof android.widget.AbsSeekBar || view instanceof EditText
            || view instanceof HorizontalScrollView || (view instanceof TextView text && text.isTextSelectable())) return true;
        if (view instanceof Switch) return x >= at[0] + view.getWidth() - dp(88);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = group.getChildCount() - 1; i >= 0; i--) if (dragControlAt(group.getChildAt(i), x, y)) return true;
        }
        return false;
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        if (shellSession != null && shellSession.draft().length() <= ShellSession.MAX_COMMAND)
            out.putString("shell_draft", shellSession.draft());
        out.putInt(TAB_PAGE, currentPage);
        out.putBoolean("area_options_open", touchAreaOptions != null && touchAreaOptions.getVisibility() == android.view.View.VISIBLE);
        out.putBoolean("area_customization_open", areaCustomization != null && areaCustomization.getVisibility() == android.view.View.VISIBLE);
        out.putBoolean("area_orientation_requested", areaOrientationRequested);
        out.putBoolean(WAITING_AUTO_START, waitingAutoStart);
        out.putBoolean(WAITING_RELATED_START, waitingRelatedStart);
        out.putBoolean(OPEN_CHOOSER, chooserOpen);
        out.putInt(OPEN_GUIDE, guideOpen ? (guideFromChooser ? 2 : 1) : 0);
    }

    /**
     * Device (2026-11-29): switching the system language (to English, for 'Disable system optimization') recreated this
     * screen and the open setup windows vanished as if closed. They are reopened after any recreation (language, dark
     * mode, rotation); the guide's own checks then bring back its 'Disable system optimization' prompt if still needed.
     */
    private static final String OPEN_CHOOSER = "open_setup_chooser", OPEN_GUIDE = "open_shizuku_guide";
    private boolean chooserOpen, guideOpen, guideFromChooser;
    private Runnable shizukuCleanup;

    @Override public Object onRetainNonConfigurationInstance() { return shellSession; }

    @Override protected void onDestroy() {
        if (hiddenOptionsPanel != null) hiddenOptionsPanel.destroy();
        if (shellPanel != null) shellPanel.stop();
        if (shellSession != null && !isChangingConfigurations()) shellSession.stop();
        if (shizukuCleanup != null) { shizukuCleanup.run(); shizukuCleanup = null; } // no listener outlives the screen
        statusReader.shutdownNow();
        if (shizukuWatching) try {
            rikka.shizuku.Shizuku.removeBinderReceivedListener(shizukuUp);
            rikka.shizuku.Shizuku.removeBinderDeadListener(shizukuDown);
        } catch (RuntimeException | LinkageError unavailable) { }
        super.onDestroy();
    }

    private void reopenSetupWindows(Bundle state) {
        if (state == null) return;
        boolean chooser = state.getBoolean(OPEN_CHOOSER);
        int guide = state.getInt(OPEN_GUIDE);
        if (!chooser && guide == 0) return;
        setupShown = true; // already back on screen: no second chooser from firstPrompts
        status.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (guide != 0) shizukuGuide(guide == 2);
            else setupMethods();
        });
    }

    // --- 편의 기능 / 시스템 설정 (Tweaks) -------------------------------------------------------------------------------------

    /** 편의 기능 (user request: its own section, was part of 고급): settings this app changes itself. */
    private void buildToolCategories() {
        section("디스플레이");
        actionRow("화면 더 어둡게", () -> openPage("com.android.settings.Settings$ReduceBrightColorsSettingsActivity"));
        divider(section);
        actionRow("전역 최대 주사율 설정", this::refreshRateDialog);
        divider(section);
        actionRow("애니메이션 배율", this::animationScaleDialog);
        divider(section);
        toggle("자동 회전 제안 끄기", !Tweaks.secureOn(this, Tweaks.ROTATION_SUGGESTIONS, true),
            (view, checked) -> { tweakSecure(view, Tweaks.ROTATION_SUGGESTIONS, !checked, checked); BarService.refreshConfiguration(); });
        text("화면을 돌렸을 때 모서리에 뜨는 회전 버튼을 숨깁니다.\n보안 설정 쓰기 권한(최초 ADB 설정)이 필요합니다.", 14);
        divider(section);
        rot180Switch = toggle("상하 회전 허용", BarService.rotation180(this), (view, checked) -> {
            if (syncing) return;
            if (checked && !BootRecovery.permitted(this)) {
                setSynced(rot180Switch, false);
                Toast.makeText(this, "보안 설정 쓰기 권한(최초 ADB 설정)이 필요합니다.", Toast.LENGTH_LONG).show();
                return;
            }
            if (checked && BarService.overlayMode(this) && !Settings.canDrawOverlays(this)) {
                setSynced(rot180Switch, false);
                openOverlayPermission();
                return;
            }
            BarService.setRotation180(this, checked);
            refresh();
        });
        text("평소에는 시스템 자동회전을 그대로 쓰고, 기기를 180°로 뒤집었을 때만 회전 설정을 전환합니다.\n"
            + "회전 잠금 상태에서는 화면을 고정한 채 모서리 회전 제안 버튼으로 180° 전환할 수 있습니다.\n"
            + "보안 설정 쓰기 권한(최초 ADB 설정)이 필요하며, 잠금 화면이나 전체 화면 강제 회전 중에는 동작하지 않습니다.", 14);
        cutoutSwitch = toggle("상하 회전 호환성 개선", Tweaks.cutoutActive(this), (view, checked) -> {
            if (syncing) return;
            if (checked && !BootRecovery.permitted(this)) {
                setSynced(cutoutSwitch, false);
                Toast.makeText(this, "보안 설정 쓰기 권한(최초 ADB 설정)이 필요합니다.", Toast.LENGTH_LONG).show();
                return;
            }
            boolean ok = checked ? Tweaks.enableAllThirdPartyCutout(this) : Tweaks.disableAllCutout(this);
            if (!ok) {
                setSynced(cutoutSwitch, !checked);
                Toast.makeText(this, "설정을 적용하지 못했습니다. 보안 설정 쓰기 권한을 확인해주세요.", Toast.LENGTH_LONG).show();
                return;
            }
            Toast.makeText(this, checked
                ? "서드파티 앱 전체 적용 및 새 앱 자동 등록을 켰습니다. 실행 중인 앱은 다시 열어주세요."
                : "상하 회전 호환성 개선 설정을 모두 해제했습니다.", Toast.LENGTH_LONG).show();
            refresh();
        }, "앱별 설정", () -> startActivity(new Intent(this, TouchAppsActivity.class).putExtra(TouchAppsActivity.EXTRA_PICK, TouchAppsActivity.PICK_CUTOUT)));
        LinearLayout cutoutRow = (LinearLayout) section.getChildAt(section.getChildCount() - 1);
        ((LinearLayout.LayoutParams) cutoutRow.getLayoutParams()).leftMargin = dp(20);
        ((TextView) cutoutRow.getChildAt(0)).setTextSize(16);
        TextView cutoutInfo = text("180° 회전 시 카메라 영역에 생기는 검은 레터박스를 없애 화면 끝까지 채웁니다.\n"
            + "스위치를 켜면 설치된 서드파티 앱 전체에 일괄 적용되며, 새 앱을 설치하면 자동 등록됩니다.\n"
            + "'앱별 설정'에서 개별 앱 켜기·끄기와 자동 등록 여부를 조절할 수 있습니다.\n"
            + "보안 설정 쓰기 권한이 필요하며, 이미 실행 중인 앱은 재실행 시 반영됩니다.", 14);
        ((LinearLayout.LayoutParams) cutoutInfo.getLayoutParams()).leftMargin = dp(20);

        section("상단 알림창");
        LinearLayout tilesRow = new LinearLayout(this);
        tilesRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        tilesRow.setMinimumHeight(dp(56));
        TextView tilesName = phrase(new TextView(this));
        tilesName.setText("빠른 설정 타일 안내"); tilesName.setTextSize(18);
        Switch tilesLock = phrase(new Switch(this));
        tilesLock.setChecked(true);
        tilesLock.setEnabled(false);
        tilesName.setTextColor(tilesLock.getTextColors().getDefaultColor());
        tilesRow.addView(tilesName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        tilesRow.addView(tilesLock);
        tilesRow.setOnClickListener(v -> showTiles());
        section.addView(tilesRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        divider(section);
        toggle("시계에 초 표시", Tweaks.secureOn(this, Tweaks.CLOCK_SECONDS, false),
            (view, checked) -> tweakSecure(view, Tweaks.CLOCK_SECONDS, checked, checked));
        text("보안 설정 쓰기 권한(최초 ADB 설정)이 필요합니다.", 14);
        divider(section);
        actionRow("시스템 UI 튜너", this::openTuner);
        divider(section);
        actionRow("플래시 알림", () -> openPage("com.android.settings.Settings$FlashNotificationsActivity"));

        section("기기 설정");
        actionRow("기기 이름 변경", false, "네트워크 연결 없이 기기 이름을 변경합니다.\n검열을 우회하여 기기 이름 설정이 가능합니다.", this::renameDevice);
        text("온라인 인증 없이 기기 이름을 바꿉니다.\n블루투스와 핫스팟 이름도 함께 바뀝니다.", 14);
        divider(section);
        actionRow("개발자 옵션 빠른 접근", () -> openDeveloperOptions(false));
        // Sub-item of 개발자 옵션 빠른 접근 (user request): indented and a size smaller.
        Switch systemOpt = toggle("시스템 최적화 비활성화 항목 표시", Tweaks.secureOn(this, Tweaks.SYSTEM_OPT, false),
            (view, checked) -> tweakSecure(view, Tweaks.SYSTEM_OPT, checked, checked));
        systemOpt.setTextSize(16);
        // A quiet gray switch (user request: not eye-catching) instead of the accent color.
        int[][] states = {{android.R.attr.state_checked}, {}};
        systemOpt.setThumbTintList(new android.content.res.ColorStateList(states, new int[]{secondary, night ? 0xFF8E8E93 : 0xFFF4F4F4}));
        systemOpt.setTrackTintList(new android.content.res.ColorStateList(states,
            new int[]{(secondary & 0x00FFFFFF) | 0x66000000, (secondary & 0x00FFFFFF) | 0x33000000}));
        ((LinearLayout.LayoutParams) systemOpt.getLayoutParams()).leftMargin = dp(20);
        TextView systemOptInfo = text("개발자 옵션의 'Disable system optimization'은\n"
            + "원래 시스템 언어가 English일 때만 보입니다.\n"
            + "켜면 한국어에서도 보입니다.", 14);
        ((LinearLayout.LayoutParams) systemOptInfo.getLayoutParams()).leftMargin = dp(20);
    }

    /** 보호 tab: ads/privacy, app permissions/security shortcuts, and app management. */
    private void buildProtection() {
        section("개인정보");
        actionRow("광고 추적", () -> {
            Intent intent = new Intent("oplus.intent.action.settings.OAID_MAIN").setPackage("com.android.settings");
            if (!Tweaks.start(this, intent))
                Toast.makeText(this, "이 기기에서는 광고 추적 설정을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
        });
        divider(section);
        // On/off (user request): on = the ad page frozen. Shizuku runs it; the ADB guide only when that can't.
        LinearLayout adsRow = new LinearLayout(this);
        adsRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        adsRow.setMinimumHeight(dp(56));
        TextView adsName = phrase(new TextView(this));
        adsName.setText("앱 설치 프로그램 광고 제거"); adsName.setTextSize(18); adsName.setTextColor(primary);
        installerAdsSwitch = phrase(new Switch(this));
        installerAdsSwitch.setChecked(Tweaks.packageFrozen(this, Tweaks.INSTALLER_PAGE));
        installerAdsSwitch.setOnCheckedChangeListener((view, checked) -> { if (!syncing) installerAdsAsk(checked); });
        adsName.setOnClickListener(v -> installerAdsSwitch.toggle());
        adsRow.addView(adsName, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        adsRow.addView(adbBadge(this::installerAdsGuide)); // the badge opens the ADB guide (user request)
        adsRow.addView(installerAdsSwitch);
        section.addView(adsRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        text("OPPO 설치 프로그램의 추천·광고 페이지를 동결합니다.\nShizuku가 켜져 있으면 바로 바뀌고,\n아니면 필요한 ADB 명령을 안내합니다.", 14);

        section("권한 설정");
        actionRow("다른 앱 위에 표시 설정", false, "일부 앱은 다른 앱 위에 표시로 광고를 띄웁니다.", () -> {
            if (!Tweaks.start(this, new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)))
                Toast.makeText(this, "이 기기에서는 이 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
        });
        divider(section);
        actionRow("기기 및 앱 알림", false, "일부 앱은 해당 권한을 통해 알림을 표시합니다.", () -> {
            if (!Tweaks.start(this, new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)))
                Toast.makeText(this, "이 기기에서는 이 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
        });
        divider(section);
        actionRow("숨겨진 보안 설정 열기", () -> {
            if (!Tweaks.start(this, new Intent(Settings.ACTION_SECURITY_SETTINGS)))
                Toast.makeText(this, "이 기기에서는 보안 설정을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
        });

        section("앱 관리");
        actionRow("디블로트", true, () -> choose(TouchAppsActivity.PICK_DEBLOAT));
        divider(section);
        actionRow("앱 배터리 사용량 설정", () -> openPage("com.android.settings.Settings$AppBatteryUsageActivity"));
    }

    private int dialogChipColor() { return night ? 0xFF2C2C2E : 0xFFE9ECF0; }
    private int dialogAccentColor() { return night ? 0xFF5EA8FF : 0xFF1E6CF6; }

    private android.graphics.drawable.GradientDrawable roundBox(int color, int radiusDp) {
        android.graphics.drawable.GradientDrawable d = new android.graphics.drawable.GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private LinearLayout unifiedDialogRoot(String title, String subtitle) {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(roundBox(night ? 0xFF121214 : 0xFFF1F2F4, 22));
        root.setPadding(dp(16), dp(18), dp(16), dp(16));
        TextView titleView = phrase(new TextView(this));
        titleView.setText(title); titleView.setTextSize(18); titleView.setTextColor(primary);
        titleView.setTypeface(null, android.graphics.Typeface.BOLD);
        root.addView(titleView);
        if (subtitle != null && !subtitle.isEmpty()) {
            TextView sub = phrase(new TextView(this));
            sub.setText(subtitle); sub.setTextSize(12); sub.setTextColor(secondary);
            sub.setPadding(0, dp(2), 0, 0);
            root.addView(sub);
        }
        return root;
    }

    private LinearLayout dialogCard(LinearLayout parent) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(roundBox(cardColor, 18));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        parent.addView(box, lp);
        return box;
    }

    private void dialogDivider(LinearLayout parent) {
        android.view.View line = new android.view.View(this);
        line.setBackgroundColor(night ? 0xFF2C2C2E : 0xFFE5E7EB);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.topMargin = dp(8); lp.bottomMargin = dp(8);
        parent.addView(line, lp);
    }

    private TextView dialogButton(String text, boolean primaryAction) {
        TextView btn = phrase(new TextView(this));
        btn.setText(text); btn.setTextSize(14);
        btn.setTypeface(null, android.graphics.Typeface.BOLD);
        btn.setGravity(android.view.Gravity.CENTER);
        btn.setPadding(dp(12), dp(12), dp(12), dp(12));
        btn.setBackground(roundBox(primaryAction ? dialogAccentColor() : dialogChipColor(), 14));
        if (primaryAction) btn.setTextColor(0xFFFFFFFF); else btn.setTextColor(primary);
        return btn;
    }

    private void styleDialogChip(TextView chip, boolean active) {
        chip.setBackground(roundBox(active ? dialogAccentColor() : dialogChipColor(), 12));
        chip.setTypeface(null, active ? android.graphics.Typeface.BOLD : android.graphics.Typeface.NORMAL);
        if (active) chip.setTextColor(0xFFFFFFFF); else chip.setTextColor(primary);
    }

    private AlertDialog showUnifiedDialog(LinearLayout root, boolean showKeyboard) {
        AlertDialog dialog = new AlertDialog.Builder(this).setView(root).create();
        if (showKeyboard && dialog.getWindow() != null)
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_VISIBLE);
        dialog.show();
        if (dialog.getWindow() != null)
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        return dialog;
    }

    private void miniSettingsDialog() {
        LinearLayout root = unifiedDialogRoot("초소형화 설정", "초소형 창의 모서리와 크기를 조절합니다.");
        ScrollView scroll = new ScrollView(this);
        scroll.setOverScrollMode(android.view.View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        scrollLp.bottomMargin = dp(12);
        root.addView(scroll, scrollLp);

        // Card 1: corner rounding
        LinearLayout roundCard = dialogCard(content);
        LinearLayout roundRow = new LinearLayout(this);
        roundRow.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView roundTitle = phrase(new TextView(this));
        roundTitle.setText("모서리 라운딩"); roundTitle.setTextSize(15); roundTitle.setTextColor(primary);
        roundRow.addView(roundTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch round = new Switch(this);
        round.setChecked(MiniWindow.rounded(this));
        roundRow.addView(round);
        roundRow.setOnClickListener(v -> round.toggle());
        roundCard.addView(roundRow);

        LinearLayout roundControls = new LinearLayout(this);
        roundControls.setOrientation(LinearLayout.VERTICAL);
        dialogDivider(roundControls);
        TextView radiusLabel = phrase(new TextView(this));
        radiusLabel.setTextSize(12); radiusLabel.setTextColor(secondary);
        roundControls.addView(radiusLabel);
        SeekBar radiusSlider = new SeekBar(this);
        radiusSlider.setContentDescription("라운딩 반지름");
        roundControls.addView(radiusSlider, new LinearLayout.LayoutParams(-1, dp(40)));
        roundControls.setVisibility(round.isChecked() ? android.view.View.VISIBLE : android.view.View.GONE);
        roundCard.addView(roundControls);

        // Card 2: window scale + preview
        LinearLayout sizeCard = dialogCard(content);
        TextView sizeTitle = phrase(new TextView(this));
        sizeTitle.setText("초소형 화면 크기"); sizeTitle.setTextSize(15); sizeTitle.setTextColor(primary);
        sizeCard.addView(sizeTitle);
        TextView sizeSub = phrase(new TextView(this));
        sizeSub.setTextSize(12); sizeSub.setTextColor(secondary);
        sizeSub.setPadding(0, dp(2), 0, dp(8));
        sizeCard.addView(sizeSub);

        String[] names = {"작게", "기본", "크게", "아주 크게", "커스텀"};
        TextView[] chips = new TextView[names.length];
        int[] selectedIdx = {MiniWindow.usesCustomScale(this) ? MiniWindow.SCALES.length : 1};
        if (!MiniWindow.usesCustomScale(this)) {
            int curScale = MiniWindow.scale(this);
            for (int i = 0; i < MiniWindow.SCALES.length; i++)
                if (MiniWindow.SCALES[i] == curScale) selectedIdx[0] = i;
        }
        LinearLayout chipRow1 = new LinearLayout(this), chipRow2 = new LinearLayout(this);
        chipRow1.setOrientation(LinearLayout.HORIZONTAL);
        chipRow2.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < names.length; i++) {
            TextView chip = phrase(new TextView(this));
            chip.setText(names[i]); chip.setTextSize(13); chip.setGravity(android.view.Gravity.CENTER);
            chip.setPadding(dp(8), dp(8), dp(8), dp(8));
            chips[i] = chip;
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i != 2 && i != 4) clp.rightMargin = dp(6);
            (i < 3 ? chipRow1 : chipRow2).addView(chip, clp);
        }
        sizeCard.addView(chipRow1, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(-1, -2);
        row2Lp.topMargin = dp(6);
        sizeCard.addView(chipRow2, row2Lp);

        SeekBar slider = new SeekBar(this);
        slider.setMin(MiniWindow.CUSTOM_MIN);
        slider.setMax(MiniWindow.CUSTOM_MAX);
        slider.setProgress(MiniWindow.customScale(this));
        slider.setContentDescription("커스텀 배율");
        slider.setEnabled(selectedIdx[0] == MiniWindow.SCALES.length);
        LinearLayout.LayoutParams sliderLp = new LinearLayout.LayoutParams(-1, dp(40));
        sliderLp.topMargin = dp(6);
        sizeCard.addView(slider, sliderLp);

        dialogDivider(sizeCard);
        FrameLayout stage = new FrameLayout(this);
        FrameLayout preview = new FrameLayout(this);
        android.graphics.drawable.GradientDrawable shape = new android.graphics.drawable.GradientDrawable();
        shape.setColor(MiniWindow.BOX_BACKGROUND);
        preview.setBackground(shape);
        preview.setClipToOutline(true);
        stage.addView(preview, new FrameLayout.LayoutParams(1, 1, android.view.Gravity.CENTER));
        android.view.View sample = new android.view.View(this);
        sample.setBackgroundColor(fieldColor);
        preview.addView(sample, new FrameLayout.LayoutParams(1, 1, android.view.Gravity.CENTER));
        TextView dimensions = phrase(new TextView(this));
        dimensions.setTextSize(12); dimensions.setTextColor(secondary);
        dimensions.setGravity(android.view.Gravity.CENTER);
        int stageHeight = MiniWindow.boxHeight(MiniWindow.CUSTOM_MAX) + dp(12);
        sizeCard.addView(stage, new LinearLayout.LayoutParams(-1, stageHeight));
        sizeCard.addView(dimensions, new LinearLayout.LayoutParams(-1, -2));

        android.graphics.Rect screen = getWindowManager().getMaximumWindowMetrics().getBounds();
        float physicalDpi = getResources().getDisplayMetrics().xdpi;
        float[] radiusCm = {MiniWindow.cornerCm(this)};
        Runnable redrawRounding = () -> {
            ViewGroup.LayoutParams bounds = preview.getLayoutParams();
            float limitCm = MiniWindow.maxCornerCm(bounds.width, bounds.height, physicalDpi);
            float effectiveCm = Math.min(radiusCm[0], limitCm);
            radiusSlider.setMax(Math.round(limitCm * 100f));
            radiusSlider.setProgress(Math.round(effectiveCm * 100f));
            radiusLabel.setText(String.format(Locale.KOREA, "라운딩 반지름  %.2f cm", effectiveCm));
            shape.setCornerRadius(round.isChecked()
                ? MiniWindow.cornerRadius(bounds.width, bounds.height, physicalDpi, radiusCm[0]) : 0);
            preview.invalidateOutline();
        };
        Runnable redraw = () -> {
            boolean isCustom = selectedIdx[0] == MiniWindow.SCALES.length;
            int percent = isCustom ? slider.getProgress() : MiniWindow.SCALES[selectedIdx[0]];
            for (int i = 0; i < chips.length; i++) styleDialogChip(chips[i], i == selectedIdx[0]);
            sizeSub.setText("현재: " + names[selectedIdx[0]] + " (" + percent + "%)");
            slider.setEnabled(isCustom);
            slider.setAlpha(isCustom ? 1f : 0.4f);
            int width = MiniWindow.boxWidth(percent);
            int height = MiniWindow.boxHeight(percent);
            float fit = MiniWindow.contentScale(width, height, screen.width(), screen.height());
            preview.setLayoutParams(new FrameLayout.LayoutParams(width, height, android.view.Gravity.CENTER));
            sample.setLayoutParams(new FrameLayout.LayoutParams(Math.max(1, Math.round(screen.width() * fit)),
                Math.max(1, Math.round(screen.height() * fit)), android.view.Gravity.CENTER));
            redrawRounding.run();
            dimensions.setText("미리보기  " + width + " × " + height + "px");
        };

        for (int i = 0; i < chips.length; i++) {
            int idx = i;
            chips[i].setOnClickListener(v -> {
                selectedIdx[0] = idx;
                if (idx == MiniWindow.SCALES.length) MiniWindow.setCustomScale(this, slider.getProgress());
                else MiniWindow.setScale(this, MiniWindow.SCALES[idx]);
                redraw.run();
            });
        }
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;
            @Override public void onProgressChanged(SeekBar bar, int percent, boolean fromUser) {
                if (!fromUser) return;
                if (!dragging) MiniWindow.setCustomScale(SetupActivity.this, percent);
                redraw.run();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                if (selectedIdx[0] == MiniWindow.SCALES.length)
                    MiniWindow.setCustomScale(SetupActivity.this, bar.getProgress());
            }
        });
        radiusSlider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean dragging;
            @Override public void onProgressChanged(SeekBar bar, int hundredths, boolean fromUser) {
                if (!fromUser) return;
                radiusCm[0] = hundredths / 100f;
                if (!dragging) MiniWindow.setCornerCm(SetupActivity.this, radiusCm[0]);
                redrawRounding.run();
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                dragging = false;
                MiniWindow.setCornerCm(SetupActivity.this, radiusCm[0]);
            }
        });
        round.setOnCheckedChangeListener((v, on) -> {
            MiniWindow.setRounded(this, on);
            roundControls.setVisibility(on ? android.view.View.VISIBLE : android.view.View.GONE);
            redrawRounding.run();
        });
        redraw.run();

        TextView closeBtn = dialogButton("닫기", false);
        root.addView(closeBtn, new LinearLayout.LayoutParams(-1, -2));
        AlertDialog dialog = showUnifiedDialog(root, false);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
    }

    /** 전역 최대 주사율 설정. */
    private void refreshRateDialog() {
        int[] current = {Tweaks.maxRefreshRate(this)};
        boolean screenMode = Tweaks.supportsScreenModeRequest();
        LinearLayout root = unifiedDialogRoot("전역 최대 주사율 설정", "선택한 주사율이 즉시 적용됩니다.");
        LinearLayout card = dialogCard(root);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView[] chips = new TextView[Tweaks.REFRESH_RATES.length];
        for (int i = 0; i < Tweaks.REFRESH_RATES.length; i++) {
            int hz = Tweaks.REFRESH_RATES[i];
            TextView chip = phrase(new TextView(this));
            chip.setText(hz == 0 ? "자동" : hz + "Hz");
            chip.setTextSize(13); chip.setGravity(android.view.Gravity.CENTER);
            chip.setPadding(dp(6), dp(9), dp(6), dp(9));
            chips[i] = chip;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i < Tweaks.REFRESH_RATES.length - 1) lp.rightMargin = dp(6);
            row.addView(chip, lp);
        }
        card.addView(row, new LinearLayout.LayoutParams(-1, -2));

        TextView note = phrase(new TextView(this));
        note.setTextSize(12);
        note.setPadding(0, dp(10), 0, 0);
        card.addView(note);

        Runnable syncUi = () -> {
            int hz = current[0];
            for (int i = 0; i < chips.length; i++) styleDialogChip(chips[i], Tweaks.REFRESH_RATES[i] == hz);
            if (hz == 90) {
                note.setText("⚠ 90Hz를 지원하지 않는 앱에서 부자연스러운 움직임을 보일 수 있습니다.");
                note.setTextColor(0xFFF59E0B);
            } else if (hz == 144) {
                note.setText(screenMode
                    ? "⚠ 기기의 발열량과 배터리 소모량이 많아집니다."
                    : "⚠ 게임 등 지원 앱에서만 144Hz로 동작하며 발열·배터리 소모가 많아집니다.");
                note.setTextColor(0xFFF59E0B);
            } else {
                note.setText("현재 선택: " + (hz == 0 ? "자동" : hz + "Hz"));
                note.setTextColor(secondary);
            }
        };
        for (int i = 0; i < chips.length; i++) {
            int hz = Tweaks.REFRESH_RATES[i];
            chips[i].setOnClickListener(v -> {
                current[0] = hz;
                syncUi.run();
                Context app = getApplicationContext();
                new Thread(() -> {
                    Tweaks.RefreshChange result = Tweaks.setMaxRefreshRate(app, hz);
                    runOnUiThread(() -> refreshRateResult(result, hz, screenMode));
                }, "PadRefreshRate").start();
            });
        }
        syncUi.run();

        TextView closeBtn = dialogButton("닫기", false);
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(-1, -2);
        closeLp.topMargin = dp(12);
        root.addView(closeBtn, closeLp);
        // Stays open on a choice (user request: only 닫기 closes it), so warnings follow the selection.
        AlertDialog dialog = showUnifiedDialog(root, false);
        closeBtn.setOnClickListener(v -> dialog.dismiss());
    }

    private void refreshRateResult(Tweaks.RefreshChange result, int hz, boolean screenMode) {
        String message = switch (result) {
            case FAILED -> "보안 설정 쓰기 권한이 필요합니다.\n최초 ADB 설정 안내를 확인해주세요.";
            case COLOROS_ONLY -> screenMode
                ? "ColorOS 주사율을 저장했습니다. 화면 모드 요청은 확인하지 못했습니다."
                : (hz == 0 ? "주사율을 자동으로 설정했습니다." : "최대 주사율을 " + hz + "Hz로 설정했습니다.");
            case APPLIED -> hz == 0 ? "전역 요청을 해제하고 주사율을 자동으로 설정했습니다."
                : "전역 최대 주사율을 " + hz + "Hz로 요청했습니다.";
        };
        if (result != Tweaks.RefreshChange.FAILED) ControlWidget.refresh(getApplicationContext(), null, hz);
        Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT).show();
    }

    /**
     * A foldable group (user request): a "title · 펼치기 ▾" row that shows or hides a box, collapsed on every open.
     * sub = a sub-list of the row above: "└ " title in gray and an indented box; else a bold group heading.
     * Returns the box; the caller adds the items into it.
     */
    private LinearLayout foldBox(String title, boolean sub) {
        return foldBox(title, sub, false);
    }

    private LinearLayout foldBox(String title, boolean sub, boolean initiallyOpen) {
        return foldBox(title, sub, initiallyOpen, false);
    }

    private LinearLayout foldBox(String title, boolean sub, boolean initiallyOpen, boolean actionStyle) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(actionStyle ? 56 : sub ? 44 : 48));
        TextView name = phrase(new TextView(this));
        name.setText(sub ? "└ " + title : title);
        name.setTextSize(actionStyle ? 18 : sub ? 15 : 16);
        if (sub) name.setTextColor(secondary); else name.setTextColor(primary);
        if (!sub && !actionStyle) name.setTypeface(null, android.graphics.Typeface.BOLD);
        TextView state = phrase(new TextView(this));
        state.setTextSize(actionStyle ? 22 : 14); state.setTextColor(secondary);
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        if (actionStyle) {
            state.setGravity(android.view.Gravity.CENTER);
            row.addView(state, new LinearLayout.LayoutParams(dp(28), dp(28)));
        } else row.addView(state);
        if (actionStyle) addActionFeedback(row);
        else section.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(sub ? dp(16) : 0, 0, 0, dp(4));
        box.setVisibility(initiallyOpen ? android.view.View.VISIBLE : android.view.View.GONE);
        section.addView(box, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        state.setText(actionStyle ? "›" : initiallyOpen ? "접기 ▴" : "펼치기 ▾");
        if (actionStyle) state.setRotation(initiallyOpen ? 270 : 90);
        row.setContentDescription(title + (initiallyOpen ? ", 접기" : ", 펼치기"));
        row.setOnClickListener(v -> {
            boolean open = box.getVisibility() != android.view.View.VISIBLE;
            box.setVisibility(open ? android.view.View.VISIBLE : android.view.View.GONE);
            if (actionStyle) state.setRotation(open ? 270 : 90);
            else state.setText(open ? "접기 ▴" : "펼치기 ▾");
            row.setContentDescription(title + (open ? ", 접기" : ", 펼치기"));
            updateAreaPreview();
        });
        return box;
    }

    /** Shared badge. A badge without a guide consumes its own touches so it cannot open the parent row. */
    private TextView adbBadge(Runnable guide) {
        TextView badge = phrase(new TextView(this));
        badge.setText("ADB 필요"); badge.setTextSize(12); badge.setTextColor(accent);
        badge.setPadding(dp(8), dp(2), dp(8), dp(2));
        android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
        pill.setCornerRadius(dp(10)); pill.setStroke(Math.max(1, dp(1)), accent);
        badge.setBackground(pill);
        LinearLayout.LayoutParams gap = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        gap.rightMargin = dp(10);
        gap.topMargin = dp(2); // optical alignment with the chevron, which sits low in its glyph box
        badge.setLayoutParams(gap);
        if (guide != null) badge.setOnClickListener(v -> guide.run());
        else badge.setOnTouchListener((v, event) -> true);
        return badge;
    }

    private void actionRow(String label, Runnable action) { actionRow(label, false, action); }

    private void actionRow(String label, boolean adb, Runnable action) { actionRow(label, adb, null, action); }

    /**
     * A tappable row: label on the left, a chevron on the right; adb marks a row that needs a computer (ADB), info adds
     * a small (i) beside the label that shows the text.
     */
    private void actionRow(String label, boolean adb, String info, Runnable action) {
        actionRow(label, adb, info, 0, action);
    }

    /** Optional image is loaded only when (i) opens the explanation. */
    private void actionRow(String label, boolean adb, String info, int infoImage, Runnable action) {
        TextView row = phrase(new TextView(this));
        row.setText(label); row.setTextSize(18);
        row.setTextColor(primary); // same as the switch labels
        row.setMinHeight(dp(56));
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        TextView chevron = phrase(new TextView(this));
        chevron.setText("›"); chevron.setTextSize(22); chevron.setTextColor(secondary);
        LinearLayout line = new LinearLayout(this);
        line.setGravity(android.view.Gravity.CENTER_VERTICAL);
        if (info == null) line.addView(row, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        else {
            line.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            android.view.View mark = infoMark(label, info);
            line.addView(mark);
            if (infoImage != 0) mark.setOnClickListener(v -> showTip(v, info, 0xF0, infoImage));
            line.addView(new android.view.View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        }
        if (adb) line.addView(adbBadge(null));
        line.addView(chevron);
        line.setOnClickListener(v -> action.run());
        addActionFeedback(line);
    }

    /** Shared appearance and press feedback for action and expandable rows. */
    private void addActionFeedback(LinearLayout line) {
        android.util.TypedValue feedback = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.colorControlHighlight, feedback, true);
        android.content.res.ColorStateList rippleColor = feedback.resourceId != 0
            ? getColorStateList(feedback.resourceId) : android.content.res.ColorStateList.valueOf(feedback.data);
        android.graphics.drawable.GradientDrawable rippleMask = new android.graphics.drawable.GradientDrawable();
        rippleMask.setColor(android.graphics.Color.WHITE);
        rippleMask.setCornerRadius(dp(16));
        line.setBackground(new android.graphics.drawable.RippleDrawable(rippleColor, null, rippleMask));
        line.setFocusable(true);
        // Five physical pixels per side. Matching padding keeps the label, info mark and chevron aligned as before.
        line.setPadding(5, 0, 5, 0);
        LinearLayout.LayoutParams lineParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lineParams.setMargins(-5, 0, -5, 0);
        section.setClipToPadding(false);
        section.addView(line, lineParams);
    }

    /** A small (i) beside a label; tapping it (or hovering a stylus) shows the info as a bubble. 40dp touch target. */
    private android.view.View infoMark(String label, String info) {
        TextView mark = phrase(new TextView(this));
        mark.setText("i"); mark.setTextSize(12); mark.setTextColor(secondary);
        mark.setTypeface(null, android.graphics.Typeface.BOLD);
        mark.setGravity(android.view.Gravity.CENTER);
        android.graphics.drawable.GradientDrawable ring = new android.graphics.drawable.GradientDrawable();
        ring.setShape(android.graphics.drawable.GradientDrawable.OVAL); ring.setStroke(Math.max(1, dp(1)), secondary);
        mark.setBackground(ring);
        android.widget.FrameLayout hit = new android.widget.FrameLayout(this);
        hit.setPadding(dp(10), dp(10), dp(10), dp(10));
        hit.addView(mark, new android.widget.FrameLayout.LayoutParams(dp(20), dp(20)));
        hit.setContentDescription(label + " 정보");
        hit.setTooltipText(info); // stylus / mouse hover shows it natively
        hit.setTag(info);
        hit.setOnClickListener(this::showTip);
        return hit;
    }

    /** A switch row with an (i) right after the label. The label still toggles the switch. */
    private Switch toggle(String label, boolean checked, CompoundButton.OnCheckedChangeListener listener, String info) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        TextView name = phrase(new TextView(this));
        name.setText(label); name.setTextSize(18);
        Switch view = phrase(new Switch(this));
        view.setChecked(checked);
        view.setOnCheckedChangeListener(listener);
        name.setTextColor(view.getTextColors());
        name.setOnClickListener(v -> view.toggle());
        row.addView(name, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        row.addView(infoMark(label, info));
        row.addView(new android.view.View(this), new LinearLayout.LayoutParams(0, 1, 1f));
        row.addView(view);
        section.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    /**
     * Hover-style bubble under an (i) mark (user request: no dialog to confirm). Touch has no hover, so a tap shows it;
     * a tap anywhere else (still delivered there) closes it. No timeout (user request).
     */
    private void showTip(android.view.View anchor) { showTip(anchor, (String) anchor.getTag(), 0xF0); }

    /** alpha: the bubble's background opacity (0xF0 for the (i) bubbles, a bit more see-through for the mode notice). */
    private android.widget.PopupWindow showTip(android.view.View anchor, String text, int alpha) {
        return showTip(anchor, text, alpha, 0);
    }

    private android.widget.PopupWindow showTip(android.view.View anchor, String text, int alpha, int imageRes) {
        boolean night = (getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        TextView tip = phrase(new TextView(this));
        tip.setText(text); tip.setTextSize(14);
        tip.setGravity(android.view.Gravity.START);
        tip.setTextColor(night ? 0xFF1C1B1F : 0xFFFFFFFF);
        android.graphics.Rect visibleFrame = new android.graphics.Rect();
        anchor.getWindowVisibleDisplayFrame(visibleFrame);
        visibleFrame.intersect(getWindowManager().getCurrentWindowMetrics().getBounds());
        int maxWidth = Math.max(1, visibleFrame.width() - dp(32));
        tip.setMaxWidth(maxWidth);
        tip.setPadding(dp(12), dp(8), dp(12), dp(8));
        android.graphics.drawable.GradientDrawable bubble = new android.graphics.drawable.GradientDrawable();
        bubble.setCornerRadius(dp(8)); bubble.setColor((alpha << 24) | (night ? 0xE6E1E5 : 0x313033));
        android.view.View content = tip;
        // Size to the longest explicit line, with equal padding; avoid extra wrapping near the right screen edge.
        int textWidth = (int) Math.ceil(android.text.Layout.getDesiredWidth(text, tip.getPaint()));
        int popupWidth = Math.min(maxWidth, textWidth + tip.getPaddingLeft() + tip.getPaddingRight());
        if (imageRes != 0) {
            popupWidth = Math.min(maxWidth, Math.max(dp(200), popupWidth));
            LinearLayout illustrated = new LinearLayout(this);
            illustrated.setOrientation(LinearLayout.VERTICAL);
            illustrated.addView(tip, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            android.widget.ImageView image = new android.widget.ImageView(this);
            image.setImageResource(imageRes);
            image.setAdjustViewBounds(true);
            image.setPadding(dp(12), 0, dp(12), dp(10));
            image.setContentDescription("재부팅 시 표시되는 OpdCTS 접근성 경고 예시");
            LinearLayout.LayoutParams imageSize = new LinearLayout.LayoutParams(Math.min(dp(160), popupWidth), ViewGroup.LayoutParams.WRAP_CONTENT);
            imageSize.gravity = android.view.Gravity.CENTER_HORIZONTAL;
            illustrated.addView(image, imageSize);
            content = illustrated;
        }
        content.setBackground(bubble);
        android.widget.PopupWindow popup = new android.widget.PopupWindow(content,
            popupWidth, ViewGroup.LayoutParams.WRAP_CONTENT, false);
        popup.setOutsideTouchable(true);
        popup.setElevation(dp(4));
        // The (i) marks have empty padding below them, so their bubble tucks up; others sit just under the anchor.
        int[] location = new int[2];
        anchor.getLocationOnScreen(location);
        int left = Math.max(visibleFrame.left + dp(16),
            Math.min(location[0], visibleFrame.right - dp(16) - popupWidth));
        popup.showAsDropDown(anchor, left - location[0], alpha == 0xF0 ? -dp(6) : dp(6));
        content.setOnClickListener(v -> popup.dismiss());
        return popup;
    }

    private void tweakSecure(android.view.View view, String key, boolean value, boolean checked) {
        if (syncing) return;
        if (!Tweaks.setSecure(this, key, value)) {
            setSynced((Switch) view, !checked);
            // Without WRITE_SECURE_SETTINGS the clock can still change: SystemUI's own Tuner writes clock_seconds itself
            // (device: 상태 표시줄 → 시간 switched it 0/1), and the Tuner opens without ADB.
            if (Tweaks.CLOCK_SECONDS.equals(key)) {
                showPhrased(new AlertDialog.Builder(this).setTitle("시계에 초 표시")
                    .setMessage("보안 설정 쓰기 권한이 없어 앱이 직접 바꿀 수 없습니다.\n\n"
                        + "대신 시스템 UI 튜너에서 바꿀 수 있습니다.\n상태 표시줄 → 시간 → '"
                        + (value ? "시간, 분, 초 표시" : "시간, 분 표시(기본값)") + "'를 골라주세요.")
                    .setPositiveButton("시스템 UI 튜너 열기", (dialog, which) -> openTuner())
                    .setNegativeButton("닫기", null));
                return;
            }
            Toast.makeText(this, "보안 설정 쓰기 권한이 필요합니다.\n최초 ADB 설정 안내를 확인해주세요.", Toast.LENGTH_LONG).show();
        }
    }

    private void openPage(String className) {
        if (!Tweaks.openSettingsPage(this, className))
            Toast.makeText(this, "이 기기에서는 이 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
    }

    private void renameDevice() {
        LinearLayout root = unifiedDialogRoot("기기 이름 변경", "온라인 인증 없이 기기·블루투스·핫스팟 이름을 바꿉니다.");
        LinearLayout card = dialogCard(root);
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setTextSize(16);
        input.setTextColor(primary);
        input.setText(Tweaks.deviceName(this));
        input.setSelection(input.getText().length());
        input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(64)});
        input.setBackground(roundBox(dialogChipColor(), 12));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancelBtn = dialogButton("취소", false);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cancelLp.rightMargin = dp(8);
        actions.addView(cancelBtn, cancelLp);
        TextView saveBtn = dialogButton("변경", true);
        actions.addView(saveBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(12);
        root.addView(actions, actLp);

        AlertDialog dialog = showUnifiedDialog(root, true);
        Runnable apply = () -> {
            Toast.makeText(this,
                Tweaks.setDeviceName(this, input.getText().toString()) ? "기기 이름을 바꿨습니다."
                    : "기기 이름을 바꾸지 못했습니다.\n이름이 비어 있지 않은지,\n보안 설정 쓰기 권한이 있는지 확인해주세요.",
                Toast.LENGTH_LONG).show();
            dialog.dismiss();
        };
        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        saveBtn.setOnClickListener(v -> apply.run());
        input.setOnEditorActionListener((v, action, event) -> { apply.run(); return true; });
        input.requestFocus();
    }

    private void openTuner() {
        // Device (ColorOS 17): TunerActivity is disabled, but SystemUI's exported alias .DemoMode (no permission, enabled)
        // opens the same screen; 欢太工具箱 uses it (usage log 2026-11-30/12-01: opened this way). The real activity only as
        // a fallback; the old ADB fallback (pm enable) was dropped (user request: never needed on this tablet).
        if (Tweaks.start(this, new Intent().setComponent(Tweaks.TUNER_ALIAS))) return;
        if (Tweaks.componentEnabled(this, Tweaks.TUNER) && Tweaks.start(this, new Intent().setComponent(Tweaks.TUNER))) return;
        Toast.makeText(this, "이 기기에서는 시스템 UI 튜너를 열 수 없습니다.", Toast.LENGTH_SHORT).show();
    }

    private Switch installerAdsSwitch;
    private static final String INSTALLER_ADS_WARNED = "installer_ads_warned";

    /** The very first flip (user request) changes nothing yet: a red warning first, and 계속 applies it. */
    private void installerAdsAsk(boolean freeze) {
        if (preferences.getBoolean(INSTALLER_ADS_WARNED, false)) { installerAds(freeze); return; }
        setSynced(installerAdsSwitch, !freeze);
        SpannableString warning = new SpannableString("광고 제거 시 다음과 같은 부작용이 존재합니다.\n\n"
            + "1. 일부 시스템이 정상 동작하지 않을 수 있음\n"
            + "2. 앱 설치 과정에서 더 이상 앱의 안정성을 검사하지 못함\n"
            + "※ 검사 문구는 뜨지만 실제로는 검사하지 않음");
        warning.setSpan(new ForegroundColorSpan(ERROR_COLOR), 0, warning.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        new AlertDialog.Builder(this).setTitle("⚠ 앱 설치 프로그램 광고 제거").setMessage(warning)
            .setNegativeButton("취소", null)
            .setPositiveButton("계속", (dialog, which) -> {
                preferences.edit().putBoolean(INSTALLER_ADS_WARNED, true).apply();
                setSynced(installerAdsSwitch, freeze);
                installerAds(freeze);
            }).show();
    }
    /** Settings → 'Secure app recommendation' (OPD2515: global key, 1 = on). */
    private static final String INSTALLER_PRESCAN = "oplus_customize_apk_prescan_switch";

    /**
     * The switch asks for freeze (on) or enable (off). Through Shizuku when connected, silently (user request); without
     * it, or when it fails, the switch shows the real state again and the ADB guide opens. Off also brings back a page
     * removed for this user (install-existing; silent when it is already there).
     */
    private void installerAds(boolean freeze) {
        String line = installerAdsLine(freeze, android.os.Process.myUid() / 100_000);
        if (!ShizukuSetup.granted()) { installerAdsDone(freeze, "no shizuku"); return; }
        installerAdsSwitch.setEnabled(false);
        new Thread(() -> {
            String error = ShizukuSetup.run(line);
            runOnUiThread(() -> { installerAdsSwitch.setEnabled(true); installerAdsDone(freeze, error); });
        }, "PadShizukuRun").start();
    }

    /**
     * One shell line for each way, shared by the switch (Shizuku) and the ADB guide. Off freezes the page and turns off
     * Settings' 'Secure app recommendation' (user request; device diff: that switch is this key). On brings the page back
     * whether it was frozen or removed for the user (install-existing; a no-op when it is there) and the switch back on.
     */
    private static String installerAdsLine(boolean freeze, int user) {
        String u = " --user " + user + " ";
        return freeze ? "pm disable-user" + u + Tweaks.INSTALLER_PAGE + "; settings put global " + INSTALLER_PRESCAN + " 0"
            : "cmd package install-existing" + u + Tweaks.INSTALLER_PAGE + " >/dev/null 2>&1; pm enable" + u + Tweaks.INSTALLER_PAGE
                + "; settings put global " + INSTALLER_PRESCAN + " 1";
    }

    private void installerAdsDone(boolean freeze, String error) {
        if (isFinishing() || isDestroyed()) return;
        boolean frozen = Tweaks.packageFrozen(this, Tweaks.INSTALLER_PAGE);
        setSynced(installerAdsSwitch, frozen);
        if (error != null || frozen != freeze) {
            android.util.Log.w("PadSetup", "installer ads via Shizuku: " + error + " frozen=" + frozen);
            installerAdsGuide();
        }
    }

    private void bridgeAdbGuide() {
        Boolean present = PowerDoubleActivity.bridgePresence(this);
        String state = "현재 상태 : " + (present == null ? "조회 실패" : present && BarService.bridgeDouble(this) ? "켜짐" : "꺼짐");
        int user = getApplicationInfo().uid / 100000;
        String command = "adb shell am start --user " + user + " -n " + getPackageName()
            + "/.SetupCommandActivity --ez setup_bridge_double ";
        adbDialog("두 번 눌러 앱 열기",
            TouchAppsActivity.bold(state, state),
            "전원 버튼을 두 번 눌러 선택한 앱을 엽니다.\n\n"
                + "ColorOS는 전원 버튼을 두 번 누르면 지갑 앱만 호출합니다. "
                + "Power Bridge는 이 호출을 받아 OpdCTS에서 선택한 앱으로 연결하는 보조 앱이므로 먼저 설치해야 합니다.\n\n"
                + "켜져 있는 동안은 두 번째 누름을 기다리므로, 전원 버튼을 한 번 눌렀을 때 화면이 꺼지는 반응이 약 0.2초 느려질 수 있습니다.\n\n"
                + "앱의 스위치로도 켜고 끌 수 있습니다. 아래 명령어는 ADB로 제어할 때 사용하며, 앱을 삭제하기 전에는 먼저 꺼주세요.",
            "ADB로 켜기", command + "true",
            "ADB로 끄기", command + "false");
    }

    private void installerAdsGuide() {
        // Wording and layout from the user: bold state, the description, then both commands (off and on).
        String state = Tweaks.packageFrozen(this, Tweaks.INSTALLER_PAGE) ? "현재 상태: 광고 제거됨" : "현재 상태: 광고 표시됨";
        adbDialog("앱 설치 프로그램 광고 제거",
            TouchAppsActivity.bold(state, state),
            "앱 설치 중에 뜨는 광고를 제거하는 기능입니다.\n시스템 앱을 임의로 변경하는 설정이기에 위험할 수 있습니다.\nShizuku나 ADB가 필요합니다.",
            "광고 끄기",
            "adb shell \"" + installerAdsLine(true, 0) + "\"",
            "광고 켜기",
            "adb shell \"" + installerAdsLine(false, 0) + "\"");
    }

    /**
     * Text paragraphs and commands in order; a part starting with "adb " is a command box with its own copy button.
     * ADB-needed items run through Shizuku first (installerAds); this guide is for when that can't.
     */
    private void adbDialog(String title, CharSequence... parts) {
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle(title);
        LinearLayout panel = new LinearLayout(builder.getContext());
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(8), dp(24), 0);
        for (CharSequence part : parts) {
            if (part.toString().startsWith("adb ")) codeBlock(panel, part.toString());
            else block(panel, part, false);
        }
        ScrollView scroll = new ScrollView(builder.getContext());
        scroll.addView(panel);
        builder.setView(scroll).setNegativeButton("닫기", null).show();
    }

    /**
     * A red-outlined box for one experimental option, added to parent with its warning header; the option's switch and
     * text go in afterwards. Its descriptions stay visible in Compact (the risk is read before switching on).
     */
    private LinearLayout experimentalBox(LinearLayout parent) {
        return outlinedFeatureBox(parent, false);
    }

    /** Shared layout for red experimental controls and the blue legacy recovery panel. */
    private LinearLayout outlinedFeatureBox(LinearLayout parent, boolean recovery) {
        int color = recovery ? 0xFF1A73E8 : ERROR_COLOR;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setTag(EXPERIMENTAL);
        android.graphics.drawable.GradientDrawable danger = new android.graphics.drawable.GradientDrawable();
        danger.setColor((color & 0x00FFFFFF) | 0x14000000);
        danger.setStroke(dp(2), color);
        danger.setCornerRadius(dp(10));
        box.setBackground(danger);
        box.setPadding(dp(14), 0, dp(14), dp(8));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(4); params.bottomMargin = dp(8);
        parent.addView(box, params);
        LinearLayout outer = section;
        section = box;
        TextView title = text(recovery ? "복구용 기능" : "⚠ 실험적 기능", 18);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setTextColor(color);
        title.setPadding(0, dp(12), 0, dp(2));
        if (!recovery) text("시스템 설정을 바꾸는 위험할 수 있는 기능입니다.\n주의사항을 끝까지 읽은 뒤에만 켜주세요.", 14);
        divider(section);
        section = outer;
        return box;
    }

    /**
     * Opens a new settings card under a small gray label (ColorOS style: the group name sits above the card); following
     * text/toggle/button calls land inside the card. The label's top padding is the gap between cards.
     */
    private void section(String label) {
        TextView sectionLabel = phrase(new TextView(this));
        sectionLabel.setText(label); sectionLabel.setTextSize(14); sectionLabel.setTextColor(secondary);
        sectionLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        sectionLabel.setPadding(dp(12), dp(30), dp(12), dp(8));
        body.addView(sectionLabel, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        section = card();
        section.setPadding(dp(18), dp(6), dp(18), dp(10));
        body.addView(section, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    private void divider(LinearLayout card) {
        android.view.View line = new android.view.View(this);
        line.setBackgroundColor(0x33808080);
        card.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2)));
    }

    private TextView cardRow(LinearLayout card, boolean divider) {
        if (divider) divider(card);
        TextView view = phrase(new TextView(this));
        view.setTextSize(14); view.setLineSpacing(dp(2), 1f);
        view.setPadding(0, dp(12), 0, dp(12));
        card.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    /** Small label; active states share a green headline, while errors and approval prompts stay distinct. */
    private CharSequence row(String label, String state, String emptyDetail) {
        int split = state.indexOf(" · ");
        String head = split < 0 ? state : state.substring(0, split);
        boolean on = head.equals(StatusPolicy.BAR_IN_USE) || head.equals("감지 중") || head.endsWith(" 감지 중")
            || head.equals("연결됨") || head.equals("켜짐");
        if (on) head = "켜짐";
        boolean error = head.equals("오류");
        boolean approval = head.endsWith("승인 필요"); // "승인 필요", "기기 로그 승인 필요": red headline (user request)
        ForegroundColorSpan stateColor = on ? new ForegroundColorSpan(night ? 0xFFAED581 : 0xFF689F38)
            : error || approval ? new ForegroundColorSpan(ERROR_COLOR) : null;
        SpannableStringBuilder text = new SpannableStringBuilder();
        span(text, label + "\n", new AbsoluteSizeSpan(13, true), new ForegroundColorSpan(secondary));
        span(text, head, new AbsoluteSizeSpan(18, true), new StyleSpan(android.graphics.Typeface.BOLD), stateColor);
        String detail = split < 0 ? emptyDetail : state.substring(split + 3);
        if (detail.isEmpty()) detail = emptyDetail;
        span(text, "\n" + detail, error ? null : new ForegroundColorSpan(secondary));
        return text;
    }

    private static void span(SpannableStringBuilder text, String value, Object... styles) {
        int start = text.length();
        text.append(value);
        for (Object style : styles) if (style != null) text.setSpan(style, start, text.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    private Switch toggle(String label, boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        Switch view = phrase(new Switch(this));
        view.setText(label); view.setTextSize(18);
        view.setMinHeight(dp(56));
        view.setChecked(checked);
        view.setOnCheckedChangeListener(listener);
        section.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    /** A switch row with a small tonal button between the label and the switch. The label still toggles the switch. */
    private Switch toggle(String label, boolean checked, CompoundButton.OnCheckedChangeListener listener, String actionLabel, Runnable action) {
        return toggle(label, checked, listener, row -> pill(row, actionLabel, action));
    }

    private Switch toggle(String label, boolean checked, CompoundButton.OnCheckedChangeListener listener,
            java.util.function.Consumer<LinearLayout> accessory) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(android.view.Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        TextView name = phrase(new TextView(this));
        name.setText(label); name.setTextSize(18);
        Switch view = phrase(new Switch(this));
        view.setChecked(checked);
        view.setOnCheckedChangeListener(listener);
        name.setTextColor(view.getTextColors()); // same color as the other switch labels
        name.setOnClickListener(v -> view.toggle());
        row.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        accessory.accept(row);
        row.addView(view, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        section.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return view;
    }

    /** A small tonal button (accent at 15%) added to a row, before its switch. */
    private TextView pill(LinearLayout row, String label, Runnable action) {
        TextView link = phrase(new TextView(this));
        link.setText(label); link.setTextSize(14); link.setTextColor(accent);
        link.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams linkParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        link.setPadding(dp(14), dp(6), dp(14), dp(6));
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
        fill.setCornerRadius(dp(16)); fill.setColor((accent & 0x00FFFFFF) | 0x26000000);
        link.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x40000000), fill, null));
        linkParams.rightMargin = dp(10);
        row.addView(link, linkParams);
        return link;
    }

    /** A flat rounded button: card-colored on the page, a light fill inside a card. No raised shadow. */
    private Button button(String label, Runnable action) {
        Button view = phrase(new Button(this));
        view.setText(label); view.setAllCaps(false); view.setTextSize(16);
        view.setTextColor(primary);
        view.setStateListAnimator(null);
        view.setMinHeight(dp(52));
        android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
        fill.setCornerRadius(dp(16));
        fill.setColor(section == body ? cardColor : fieldColor);
        view.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x22808080), fill, null));
        view.setOnClickListener(v -> action.run());
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(5); params.bottomMargin = dp(5);
        section.addView(view, params);
        return view;
    }

    /** Display orientation (not this window's: split screen or a floating window must not pick the other value set). */
    private boolean landscape() {
        android.graphics.Rect bounds = getWindowManager().getMaximumWindowMetrics().getBounds();
        return bounds.width() > bounds.height();
    }

    /** Whole-display size in dp, the same bounds BarService lays the touch area out against. */
    private int[] screenDp() {
        android.graphics.Rect bounds = getWindowManager().getMaximumWindowMetrics().getBounds();
        float density = getResources().getDisplayMetrics().density;
        return new int[]{Math.round(bounds.width() / density), Math.round(bounds.height() / density)};
    }

    /**
     * One area value changed: only that field is stored (clamped against the others), so untouched fields keep following
     * their defaults (e.g. the taskbar width). Reads clamp all four together; applied live.
     */
    private void saveArea(int index, int value) {
        boolean landscape = landscape();
        int[] screen = screenDp();
        int[] area = BarService.area(this, landscape, screen[0], screen[1]);
        area[index] = value;
        area = TouchArea.area(area[0], area[1], area[2], area[3], screen[0], screen[1]);
        preferences.edit().putInt(TouchArea.key(landscape, TouchArea.FIELDS[index]), area[index]).apply();
        area = BarService.area(this, landscape, screen[0], screen[1]);
        for (int i = 0; i < 4; i++) areaSliders[i].show(area[i]); // the dragged one too: it shows the effective (clamped) value
        BarService.refreshArea();
    }

    /** Programmatic slider positions from stored values (never written back: fromUser is false). */
    private void showTuning() {
        int[] screen = screenDp();
        int[] area = BarService.area(this, landscape(), screen[0], screen[1]);
        for (int i = 0; i < 4; i++) areaSliders[i].show(area[i]);
        holdSlider.show(BarService.holdMs(this));
    }

    private void updateAreaPreview() {
        boolean editing = areaCustomization != null && areaCustomization.isShown() && !BarService.nativeMode(this);
        BarService.showPreview(areaPreviewResumed && editing);
        // onResume precedes attachment after rotation; isShown() is false then even for a restored open editor.
        if (areaPreviewResumed && areaCustomization != null && areaCustomization.isAttachedToWindow()
            && !editing && areaOrientationRequested) {
            areaOrientationRequested = false;
            setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED);
        }
    }

    private static final class Slider {
        final SeekBar bar; final TextView label; final String name, unit; final int min, max, step;
        final boolean preview;
        final java.util.function.IntConsumer changed;
        /** Range a typed value must be in right now ({low, high}); the horizontal position narrows it to the current width. */
        java.util.function.Supplier<int[]> range;
        Slider(SeekBar bar, TextView label, String name, String unit, int min, int max, int step, boolean preview,
                java.util.function.IntConsumer changed) {
            this.bar = bar; this.label = label; this.name = name; this.unit = unit; this.min = min; this.max = max; this.step = step;
            this.preview = preview; this.changed = changed;
            range = () -> new int[]{min, max};
        }
        /** Amber, readable on the light and the dark background. */
        static final int WARN_COLOR = 0xFFF59E0B;
        /** Values below this get a warning sign next to the value and show warning (if set). */
        int warnBelow = Integer.MIN_VALUE;
        TextView warning;
        /** The last position is exactly max even when max - min is not a multiple of step. */
        int value(int progress) { return Math.min(max, min + progress * step); }
        void show(int value) {
            bar.setProgress(Math.round((value - min) / (float) step));
            render(value);
        }
        /** Label text for a value, with the warning sign and line when it is below warnBelow. */
        /** The value the label shows: a typed value off the step grid stays exact, unlike value(bar.getProgress()). */
        int shown;
        void render(int value) {
            shown = value;
            boolean warn = value < warnBelow;
            SpannableStringBuilder text = new SpannableStringBuilder(name + " · " + value + unit);
            if (warn) span(text, "  ⚠", new ForegroundColorSpan(WARN_COLOR), new StyleSpan(android.graphics.Typeface.BOLD));
            label.setText(text);
            label.setContentDescription(name + " " + value + unit + (warn ? ", 경고: 정상적으로 동작하지 않을 수 있음" : "") + ", 눌러서 숫자로 입력");
            if (warning != null) warning.setVisibility(warn ? android.view.View.VISIBLE : android.view.View.GONE);
        }
        void setEnabled(boolean enabled) { bar.setEnabled(enabled); label.setEnabled(enabled); }
    }

    /** Labelled slider; touching it shows the touch area in blue until released. */
    private Slider slider(String name, String unit, int min, int max, int step, boolean preview, java.util.function.IntConsumer changed) {
        TextView label = phrase(new TextView(this));
        label.setTextSize(16);
        if (primary != null) label.setTextColor(primary);
        label.setPadding(0, dp(10), 0, 0);
        section.addView(label, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        SeekBar bar = new SeekBar(this);
        bar.setMax(Math.max(1, (max - min + step - 1) / step));
        bar.setMinHeight(dp(40));
        section.addView(bar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        Slider slider = new Slider(bar, label, name, unit, min, max, step, preview, changed);
        // Tap the value to type it. A disabled label (native mode) receives no clicks.
        android.util.TypedValue ripple = new android.util.TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        label.setBackgroundResource(ripple.resourceId);
        label.setOnClickListener(v -> typeValue(slider));
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int progress, boolean fromUser) {
                int value = slider.value(progress);
                slider.render(value);
                if (fromUser) changed.accept(value);
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { if (preview) BarService.showPreview(true); }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { if (preview) updateAreaPreview(); }
        });
        return slider;
    }

    /**
     * Number entry for one slider. Input is local only and never logged. ASCII digits (and '-' only where negative values
     * exist) through the key listener and an input filter (covers paste), at most TouchArea.MAX_TYPED characters, no
     * autofill or IME learning. The text is parsed by TouchArea.typed and range-checked before anything is stored; stored
     * values still go through the same clamps as the slider.
     */
    private void typeValue(Slider slider) {
        int[] range = slider.range.get();
        boolean signed = range[0] < 0;
        EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | (signed ? android.text.InputType.TYPE_NUMBER_FLAG_SIGNED : 0));
        android.text.method.DigitsKeyListener digits = android.text.method.DigitsKeyListener.getInstance(java.util.Locale.ROOT, signed, false);
        input.setKeyListener(digits);
        input.setFilters(new android.text.InputFilter[]{digits, new android.text.InputFilter.LengthFilter(TouchArea.MAX_TYPED)});
        input.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setSingleLine(true);
        input.setSaveEnabled(false);
        String shown = String.valueOf(slider.shown); // not the label text: it may carry a warning sign
        if (TouchArea.typed(shown, signed) != null) input.setText(shown);
        input.setSelectAllOnFocus(true);
        input.setHint(range[0] + " ~ " + range[1]);
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(8), dp(24), 0);
        TextView help = phrase(new TextView(this));
        help.setText(range[0] + "~" + range[1] + slider.unit + " 사이의 숫자를 입력하세요." + (signed ? " 왼쪽은 음수(-)입니다." : ""));
        panel.addView(help);
        panel.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(slider.name).setView(panel)
            .setPositiveButton("저장", null).setNegativeButton("취소", null).create();
        if (slider.preview) {
            BarService.showPreview(true);
            dialog.setOnDismissListener(d -> updateAreaPreview());
        }
        Runnable save = () -> {
            Integer value = TouchArea.typed(input.getText().toString(), signed);
            int[] now = slider.range.get(); // re-read: the screen may have rotated while the dialog was open
            if (value == null) { input.setError("숫자만 입력해주세요."); return; }
            if (value < now[0] || value > now[1]) { input.setError(now[0] + "~" + now[1] + slider.unit + " 사이로 입력해주세요."); return; }
            slider.changed.accept(value);
            slider.show(value);
            showTuning(); // every slider shows what was actually stored
            dialog.dismiss();
        };
        input.setOnEditorActionListener((view, action, event) -> {
            if (action != android.view.inputmethod.EditorInfo.IME_ACTION_DONE) return false;
            save.run();
            return true;
        });
        dialog.setOnShowListener(d -> {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> save.run()); // stays open on an error
            input.requestFocus();
            dialog.getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        });
        dialog.show();
    }

    private void applyRecentVisibility() {
        boolean visible = preferences.getBoolean("show_recent", false);
        for (ActivityManager.AppTask task : getSystemService(ActivityManager.class).getAppTasks()) {
            ComponentName base = task.getTaskInfo().baseActivity;
            if (base != null && base.equals(new ComponentName(this, SetupActivity.class)))
                task.setExcludeFromRecents(!visible);
        }
    }

    private void chooseApp() { choose(TouchAppsActivity.PICK_TARGET); }

    /** The power long press / Power Bridge double press target: the same list, Gemini Assistant first (user request). */
    private void choose(int pick) { startActivity(new Intent(this, TouchAppsActivity.class).putExtra(TouchAppsActivity.EXTRA_PICK, pick)); }

    /**
     * The switch (qa/power-wallet-20261202): ColorOS's double press follows the Power Bridge's quick-start flag, not the
     * wallet settings, so no Shizuku or ADB. Without the bridge, turning it on shows the install guide (user request).
     */
    private void bridgeDouble(boolean on) {
        if (bridgeResetRunning) { setSynced(bridgeSwitch, BarService.bridgeDouble(this)); return; }
        if (on) {
            Boolean present = PowerDoubleActivity.bridgePresence(this);
            if (present == null) {
                setSynced(bridgeSwitch, BarService.bridgeDouble(this));
                showBridgeReadFailure();
                return;
            }
            if (!present) { setSynced(bridgeSwitch, false); bridgeInstallGuide(); return; }
        }
        bridgeSwitch.setEnabled(false);
        bridgeWrites++; // any read already under way is now stale
        Context app = getApplicationContext();
        new Thread(() -> { // the bridge may have to start its process first
            Boolean now = PowerDoubleActivity.bridgeFlag(app, on);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                bridgeSwitch.setEnabled(true);
                if (now != null) preferences.edit().putBoolean(BarService.BRIDGE_DOUBLE, now).apply();
                else showBridgeReadFailure();
                setSynced(bridgeSwitch, BarService.bridgeDouble(this));
                refresh();
            });
        }, "PadBridgeFlag").start();
    }

    /** Switch changes made on this screen; a read that started before one of them is stale and dropped. */
    private int bridgeWrites;

    private void showBridgeReadFailure() {
        Toast.makeText(this, "Power Bridge 상태 조회 실패\n기존 설정을 유지합니다.", Toast.LENGTH_SHORT).show();
    }

    private void bridgeApkClicked() {
        Boolean present = PowerDoubleActivity.bridgePresence(this);
        if (present == null || !present.equals(bridgeApkPresent)) { refresh(); syncBridgeFlag(); }
        else if (present) removeBridge();
        else installBridge();
    }

    /**
     * The switch shows the bridge's stored flag (also after a bridge reinstall, which resets it to off). Device
     * (2026-12-02): a read started at onResume (the bridge process may first have to start) answered after the user had
     * already switched on, and put the switch's state back to off; so only a read with no switch change since applies.
     */
    private void syncBridgeFlag() {
        if (bridgeResetRunning) return;
        Context app = getApplicationContext();
        int writes = bridgeWrites;
        new Thread(() -> {
            // No bridge is a known off state; a failed read of an installed bridge is unknown.
            Boolean stored = PowerDoubleActivity.bridgeFlag(app, null, true);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || writes != bridgeWrites) return;
                if (stored == null) {
                    showBridgeReadFailure();
                    return;
                }
                if (stored == BarService.bridgeDouble(this)) return;
                preferences.edit().putBoolean(BarService.BRIDGE_DOUBLE, stored).apply();
                setSynced(bridgeSwitch, stored);
                refresh();
            });
        }, "PadBridgeSync").start();
    }

    private boolean bridgeResetRunning;

    /** Reset/uninstall must wait for the bridge to turn off, without blocking the UI or clearing an unknown flag. */
    private void withBridgeOff(Runnable next) {
        if (bridgeResetRunning) return;
        if (!bridgeSwitch.isEnabled()) {
            Toast.makeText(this, "Power Bridge 설정 변경 중입니다. 잠시 후 다시 시도해주세요.", Toast.LENGTH_SHORT).show();
            return;
        }
        bridgeResetRunning = true;
        bridgeSwitch.setEnabled(false);
        bridgeWrites++; // invalidate a read already in flight
        Context app = getApplicationContext();
        new Thread(() -> {
            Boolean result = PowerDoubleActivity.bridgeFlag(app, false, true);
            boolean off = Boolean.FALSE.equals(result);
            if (off) preferences.edit().putBoolean(BarService.BRIDGE_DOUBLE, false).apply();
            runOnUiThread(() -> {
                bridgeResetRunning = false;
                if (isFinishing() || isDestroyed()) return;
                bridgeSwitch.setEnabled(true);
                if (!off) {
                    Toast.makeText(this, "Power Bridge를 끄지 못했습니다. 다시 시도해주세요.", Toast.LENGTH_SHORT).show();
                    return;
                }
                setSynced(bridgeSwitch, false);
                next.run();
            });
        }, "PadBridgeOff").start();
    }

    private boolean installingBridge;

    private final Runnable bridgeInstallResult = () -> {
        if (isFinishing() || isDestroyed() || !hasWindowFocus()) return;
        String message = AppUpdate.takeBridgeInstallResult(this);
        if (message != null) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show();
            refresh();
        }
    };

    private void checkBridgeInstallResult() {
        status.removeCallbacks(bridgeInstallResult);
        status.postDelayed(bridgeInstallResult, 300); // allow the package manager to finish the return transition
    }

    /** 설치 (user request): the pinned bridge release from GitHub through the updater, then Android's confirmation. */
    private void installBridge() {
        if (!getPackageManager().canRequestPackageInstalls()) {
            Toast.makeText(this, "이 앱의 설치 허용을 켠 뒤 다시 눌러주세요.", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + getPackageName())));
            return;
        }
        if (installingBridge) return;
        installingBridge = true;
        Toast.makeText(this, "Power Bridge를 내려받는 중입니다.", Toast.LENGTH_SHORT).show();
        Context app = getApplicationContext();
        new Thread(() -> {
            String failure = null;
            try { AppUpdate.install(app, AppUpdate.bridge()); }
            catch (java.security.GeneralSecurityException mismatch) { failure = "내려받은 파일 검증에 실패했습니다. 다시 시도해주세요."; }
            catch (Exception failed) { failure = "Power Bridge를 내려받지 못했습니다 (" + failed.getClass().getSimpleName() + ")."; }
            String message = failure;
            runOnUiThread(() -> {
                installingBridge = false;
                if (message != null) Toast.makeText(app, message, Toast.LENGTH_LONG).show();
            });
        }, "PadBridgeInstall").start();
    }

    /**
     * 삭제 (user request): the double press off first (ColorOS keeps the bridge's last answer, so an uninstall while on
     * would leave the 200 ms single-press wait), then the bridge's app info page for Android's own uninstall.
     */
    private void removeBridge() {
        withBridgeOff(this::finishRemoveBridge);
    }

    private void finishRemoveBridge() {
        refresh();
        Toast.makeText(this, "\u0027제거\u0027를 눌러 Power Bridge를 삭제해주세요.", Toast.LENGTH_LONG).show();
        startActivity(freshSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:" + PowerDoubleActivity.BRIDGE_PACKAGE)));
    }

    /** First turn-on without the bridge (user request): what it is and how to install it. */
    private void bridgeInstallGuide() {
        showPhrased(new AlertDialog.Builder(this).setTitle("Power Bridge 설치 필요")
            .setMessage(TouchAppsActivity.bold("OpdCTS Bridge APK를 먼저 설치해주세요.\n\n"
                + "ColorOS는 전원 버튼을 두 번 누르면 지갑 앱(com.heytap.tas)만 엽니다.\n"
                + "Bridge 앱이 그 이름으로 설치되어 호출을 받아 OpdCTS로 넘깁니다.\n"
                + "권한이 없는 작은 앱이며, 인터넷을 쓰지 않습니다.\n"
                + "OPPO 지갑이 이미 설치된 기기에는 설치할 수 없습니다.\n\n"
                + "설치 중 '개발자 신원 미인증(Developer identity not verified)'이나 "
                + "'개인정보 수집 위험(Risk of information collection)' 경고창이 뜰 수 있습니다.\n\n"
                + "설치한 뒤 이 스위치를 다시 켜주세요.", "OpdCTS Bridge APK"))
            .setPositiveButton("설치", (dialog, which) -> installBridge())
            .setNegativeButton("닫기", null));
    }

    /** 일부 앱에서 하단 영역 인식 강제 사용: the app list is its own screen (TouchAppsActivity). */
    private void chooseTouchApps() { startActivity(new Intent(this, TouchAppsActivity.class)); }

    private void setSynced(Switch view, boolean checked) {
        syncing = true;
        try { view.setChecked(checked); } finally { syncing = false; }
    }

    /** Recovery only for users of the removed, log-based experimental feature. */
    private void restoreLegacyPower() {
        boolean pending = PowerButton.applied(this);
        boolean restored = BarService.restoreLegacyDouble(this);
        refresh();
        if (restored) {
            Toast.makeText(this, pending ? "이전 버전의 전원 버튼 설정을 원래대로 복구했습니다."
                : "복구할 이전 버전 전원 버튼 설정이 없습니다.", Toast.LENGTH_LONG).show();
            return;
        }
        adbDialog("이전 버전 전원 버튼 설정 복구",
            "전원 버튼 설정을 복구하지 못했습니다.\n보안 설정 쓰기 권한을 부여한 뒤 복구 버튼을 다시 눌러주세요.\n\n"
                + "PC의 ADB로 아래 두 명령어를 실행해 직접 복구할 수도 있습니다.",
            "한 번 누르기 복구", "adb shell settings delete global " + PowerButton.SHORT,
            "두 번 누르기 복구", "adb shell settings delete global " + PowerButton.DOUBLE);
    }

    private String doubleState() {
        if (PowerButton.applied(this)) return "이전 버전 설정 복구 필요 · 도구 → 실험적 기능에서 복구해주세요";
        if (BarService.bridgeDouble(this)) {
            Boolean present = PowerDoubleActivity.bridgePresence(this);
            if (present == null) return "Power Bridge 상태 조회 실패";
            return present ? "켜짐 · ColorOS 두 번 누르기 → Power Bridge → 선택한 기능 (기기 로그 없음)"
                : "Power Bridge 앱 필요 · 설치 전까지 두 번 눌러도 아무 일도 일어나지 않음";
        }
        return "꺼짐 · 전원 버튼은 원래대로 동작";
    }

    private void runChanged(boolean checked) {
        if (syncing) return;
        if (checked) begin();
        else BarService.stop(this);
        refresh();
    }

    private void begin() {
        BarService.start(this);
        if (!BarService.granted(this)) { waitingAccessibility = true; openAccessibility(); }
        else { approveIfNeeded(); status.postDelayed(this::refresh, 250); }
    }

    /**
     * Explicit repair button only, with visible feedback: rebinds the already selected Google voice service
     * once, never another assistant. Start and the power switch stay silent; power presses rebind in BarService.
     */
    private void repairVoice() {
        if (!BootRecovery.permitted(this)) {
            Toast.makeText(this, "보안 설정 쓰기 권한이 필요합니다.\n최초 ADB 설정 안내를 확인해주세요.", Toast.LENGTH_LONG).show();
            return;
        }
        if (!VoiceRepair.activationWanted(this, true)) {
            Toast.makeText(this, "Google이 음성 서비스로 선택되어 있지 않아\n변경하지 않았습니다.\n기본 어시스턴트 설정을 확인해주세요.", Toast.LENGTH_LONG).show();
            return;
        }
        if (VoiceRepair.busy()) {
            Toast.makeText(this, "이미 Google 음성 연결을\n다시 시작하는 중입니다.", Toast.LENGTH_SHORT).show();
            return;
        }
        Context app = getApplicationContext();
        new Thread(() -> {
            boolean restored;
            try { restored = VoiceRepair.run(app); }
            catch (RuntimeException unexpected) { restored = false; }
            if (!restored && VoiceRepair.busy()) return; // A concurrent request owns this repair and reports it.
            boolean result = restored;
            runOnUiThread(() -> Toast.makeText(app, result
                ? "Google 음성 연결을 다시 시작했습니다.\n잠시 후 전원 버튼을 길게 눌러 확인해주세요."
                : "Google 음성 연결을 다시 시작하지 못했습니다.\n기본 어시스턴트 설정에서\nGoogle 선택을 확인해주세요.", Toast.LENGTH_LONG).show());
        }, "PadVoiceRepair").start();
    }

    /** Experimental overlay mode on/off. The accessibility entry follows when WRITE_SECURE_SETTINGS allows it. */
    /**
     * 애니메이션 배율 (user request, like 欢太工具箱's 动画速度): one slider in 0.01x steps from 0 (off) to 2x for the window,
     * transition and animator scales together, applied when the finger lifts. Tapping the value above it takes a typed
     * value from 0 to 10x (user request: the number itself is the input, like the touch-area values).
     */
    private void animationScaleDialog() {
        LinearLayout root = unifiedDialogRoot("애니메이션 배율", "0.01 단위로 조절합니다. 숫자를 누르면 직접 입력할 수 있습니다.");
        LinearLayout card = dialogCard(root);
        TextView value = phrase(new TextView(this));
        value.setTextSize(26); value.setTypeface(null, android.graphics.Typeface.BOLD);
        value.setTextColor(dialogAccentColor());
        value.setGravity(android.view.Gravity.CENTER);
        value.setPadding(dp(16), dp(8), dp(16), dp(8));
        value.setBackground(roundBox(dialogChipColor(), 14));
        value.setContentDescription("애니메이션 배율 직접 입력");
        LinearLayout.LayoutParams valLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        valLp.gravity = android.view.Gravity.CENTER_HORIZONTAL;
        card.addView(value, valLp);

        SeekBar bar = new SeekBar(this);
        bar.setMax(ANIMATION_STEPS);
        float[] shown = {Tweaks.animationScale(this)};
        Runnable refresh = () -> {
            value.setText(shown[0] == 0 ? "애니메이션 없음" : String.format(java.util.Locale.ROOT, "%.2fx", shown[0]));
            bar.setProgress(Math.round(Math.min(ANIMATION_MAX_SLIDER, shown[0]) * 100));
        };
        refresh.run();
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seekBar, int step, boolean fromUser) {
                if (!fromUser) return;
                shown[0] = step / 100f;
                value.setText(step == 0 ? "애니메이션 없음" : String.format(java.util.Locale.ROOT, "%.2fx", shown[0]));
            }
            @Override public void onStartTrackingTouch(SeekBar seekBar) { }
            @Override public void onStopTrackingTouch(SeekBar seekBar) { applyAnimationScale(shown[0]); }
        });
        value.setOnClickListener(v -> typeAnimationScale(shown[0], scale -> {
            shown[0] = scale;
            refresh.run();
            applyAnimationScale(scale);
        }));
        LinearLayout.LayoutParams barParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        barParams.topMargin = dp(12); barParams.bottomMargin = dp(8);
        card.addView(bar, barParams);

        TextView desc = phrase(new TextView(this));
        desc.setText("창·전환 애니메이션과 애니메이터 길이를 함께 바꿉니다.\n작을수록 빠릅니다. 기본값은 1x입니다.");
        desc.setTextSize(12); desc.setTextColor(secondary);
        card.addView(desc);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView resetBtn = dialogButton("기본값 (1x)", false);
        LinearLayout.LayoutParams resetLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        resetLp.rightMargin = dp(8);
        actions.addView(resetBtn, resetLp);
        TextView closeBtn = dialogButton("닫기", true);
        actions.addView(closeBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(12);
        root.addView(actions, actLp);

        AlertDialog dialog = showUnifiedDialog(root, false);
        resetBtn.setOnClickListener(v -> {
            shown[0] = 1f;
            refresh.run();
            applyAnimationScale(1f);
        });
        closeBtn.setOnClickListener(v -> dialog.dismiss());
    }

    /** Number entry for the animation scale: 0.00 to 10.00, parsed and range-checked by TouchArea.typedScale. */
    private void typeAnimationScale(float current, java.util.function.Consumer<Float> done) {
        LinearLayout root = unifiedDialogRoot("애니메이션 배율 입력", "0.00~10.00 사이의 숫자를 입력하세요.");
        LinearLayout card = dialogCard(root);
        EditText input = new EditText(this);
        input.setInputType(android.text.InputType.TYPE_CLASS_NUMBER | android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL);
        android.text.method.DigitsKeyListener digits = android.text.method.DigitsKeyListener.getInstance(java.util.Locale.ROOT, false, true);
        input.setKeyListener(digits);
        input.setFilters(new android.text.InputFilter[]{digits, new android.text.InputFilter.LengthFilter(5)});
        input.setImportantForAutofill(android.view.View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        input.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_DONE
            | android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        input.setSingleLine(true); input.setSaveEnabled(false);
        input.setTextSize(16); input.setTextColor(primary);
        input.setText(String.format(java.util.Locale.ROOT, "%.2f", current));
        input.setSelectAllOnFocus(true);
        input.setHint("0.00 ~ 10.00");
        input.setBackground(roundBox(dialogChipColor(), 12));
        input.setPadding(dp(14), dp(12), dp(14), dp(12));
        card.addView(input, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancelBtn = dialogButton("취소", false);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cancelLp.rightMargin = dp(8);
        actions.addView(cancelBtn, cancelLp);
        TextView applyBtn = dialogButton("적용", true);
        actions.addView(applyBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout.LayoutParams actLp = new LinearLayout.LayoutParams(-1, -2);
        actLp.topMargin = dp(12);
        root.addView(actions, actLp);

        AlertDialog dialog = showUnifiedDialog(root, true);
        Runnable apply = () -> {
            Integer hundredths = TouchArea.typedScale(input.getText().toString());
            if (hundredths == null) {
                input.setError("0.00~10.00 사이의 숫자를 입력하세요.");
                return;
            }
            done.accept(hundredths / 100f);
            dialog.dismiss();
        };
        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        applyBtn.setOnClickListener(v -> apply.run());
        input.setOnEditorActionListener((v, action, event) -> { apply.run(); return true; });
        input.requestFocus();
    }

    private static final float ANIMATION_MAX_SLIDER = 2f;
    private static final int ANIMATION_STEPS = 200; // 0x to 2x in 0.01x steps

    private void applyAnimationScale(float scale) {
        if (!Tweaks.setAnimationScale(this, scale))
            Toast.makeText(this, "보안 설정 쓰기 권한이 필요합니다.\n최초 ADB 설정 안내를 확인해주세요.", Toast.LENGTH_LONG).show();
    }

    /**
     * 앱 삭제 전 되돌리기 (user request): Android runs nothing of an app at its uninstall, so the system settings it
     * journaled (bar gesture, home and screen-recognition keys, power keys, forced rotation) are given back here first.
     * Kept: 편의 기능 (the user's own choices) and what only ADB changed (Breeno disabled, the assistant role).
     */
    private void uninstallPrompt() {
        showPhrased(new AlertDialog.Builder(this).setTitle("앱 삭제 전 되돌리기")
            .setMessage("이 앱을 끄고, 이 앱이 바꾼 시스템 설정을 원래대로 되돌립니다.\n"
                + "· 하단 바 길게 누르기와 화면 인식 설정\n"
                + "· 전원 버튼 설정 (두 번 눌러 앱 열기 포함)\n"
                + "· 화면 회전 설정\n\n"
                + "그다음 앱 정보 화면에서 '제거'를 눌러 삭제해주세요.\n"
                + "ADB로 바꾼 Breeno 비활성화와 기본 어시스턴트는 README의 명령어로 되돌릴 수 있습니다.")
            .setPositiveButton("되돌리기", (dialog, which) -> prepareUninstall())
            .setNegativeButton("취소", null));
    }

    private void prepareUninstall() {
        withRenderScaleRestored(() -> withBridgeOff(this::finishPrepareUninstall));
    }

    private void finishPrepareUninstall() {
        KeepAwakeService.stop(this);
        preferences.edit().putBoolean(BarService.POWER, false).putBoolean(BarService.POWER_DOUBLE, false)
            .putBoolean(BootRecovery.OPTION, false).remove(BootRecovery.TEMP_OPTION)
            .remove(BarService.ROTATION_FORCE).remove(BarService.ROTATION_APPS).remove(BarService.ROTATION_180).apply();
        BootRecovery.stop(this);
        BarService.stop(this); // bar gesture, home and screen-recognition keys (its own toast on failure)
        Alerts.logRestored(this);
        boolean restored = BarService.releaseRot180Hold(this) & BarService.restoreRotation(this)
            & Tweaks.resetCutout(this) & PowerButton.restore(this) & BarGesture.restore(this);
        refresh();
        if (!restored) {
            Toast.makeText(this, "시스템 설정을 모두 되돌리지 못했습니다.\n권한을 확인한 뒤 다시 시도해주세요.", Toast.LENGTH_LONG).show();
            return;
        }
        Toast.makeText(this, "되돌렸습니다. '제거'를 눌러 삭제해주세요.", Toast.LENGTH_LONG).show();
        startActivity(freshSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:" + getPackageName())));
    }

    private void resetPrompt() {
        showPhrased(new AlertDialog.Builder(this).setTitle("모든 설정 초기화")
            .setMessage("이 앱의 설정을 모두 처음 상태로 되돌립니다.\n"
                + "실행 방식, 터치 영역, 전원 버튼, 알림,\n"
                + "편의 기능과 실험적 기능 설정이 모두 기본값으로 바뀝니다.\n\n"
                + "ADB로 준 권한과 기기 로그 승인은 그대로입니다.")
            .setPositiveButton("초기화", (dialog, which) -> resetSettings())
            .setNegativeButton("취소", null));
    }

    /**
     * 모든 설정 초기화: every option back to its default. Kept: permissions (an app cannot revoke its own ADB grants),
     * the 사용 시작/끄기 state, launch records, log approval counters, update bookkeeping and the user's confirmations
     * (recents lock, auto-start), which are state rather than settings.
     */
    private void resetSettings() {
        withRenderScaleRestored(() -> withBridgeOff(this::finishResetSettings));
    }

    private boolean restoringRenderScale;
    private void withRenderScaleRestored(Runnable proceed) {
        if (!RenderScale.hasOverrides(this)) { proceed.run(); return; }
        if (restoringRenderScale) return;
        restoringRenderScale = true;
        new Thread(() -> {
            String error = null;
            try { RenderScale.restoreAll(this); }
            catch (java.io.IOException failure) { error = failure.getMessage(); }
            String message = error;
            runOnUiThread(() -> {
                restoringRenderScale = false;
                if (isFinishing() || isDestroyed()) return;
                if (message == null) proceed.run();
                else new AlertDialog.Builder(this).setTitle("렌더링 배율을 복원하지 못했습니다")
                    .setMessage(message).setPositiveButton("닫기", null).show();
            });
        }, "PadRenderRestore").start();
    }

    private void finishResetSettings() {
        KeepAwakeService.stop(this);
        if (BarService.overlayMode(this)) setOverlayMode(false); // back under accessibility first
        MiniWindow.setOn(this, false); // restores an open mini window and clears its selection
        SharedPreferences.Editor edit = preferences.edit();
        for (String key : new String[]{BarService.MODE, BarService.POWER, BarService.POWER_LOCKED, BarService.POWER_DOUBLE,
                BarService.POWER_DOUBLE_TARGET, BarService.POWER_DOUBLE_LABEL, BarService.TOUCH_APPS_ON, BarService.TOUCH_APPS,
                BarService.POWER_TARGET, BarService.POWER_TARGET_LABEL, BarService.BRIDGE_DOUBLE, BarService.BRIDGE_TARGET, BarService.BRIDGE_TARGET_LABEL,
                BarService.TOUCH_BAR_LOG, BarService.TOUCH_TAP_REPLAY, BarService.ROTATION_FORCE, BarService.ROTATION_APPS, BarService.ROTATION_180, BootRecovery.OPTION, BootRecovery.TEMP_OPTION, MainActivity.TARGET_COMPONENT, MainActivity.TARGET_LABEL,
                DrawerActivity.ACTION, TouchArea.HOLD_KEY, TouchArea.SETTLE_KEY, Alerts.ISLAND, Alerts.LOG, Alerts.UPDATE, Alerts.ACCESSIBILITY,
                UPDATE_AUTO, UPDATE_BETA, COMPACT, PROTECTION_MENU, ADVANCED_MENU, DEVELOPER_MENU, MiniWindow.OPTION, MiniWindow.ROUND, MiniWindow.SCALE,
                MiniWindow.ROUND_CM, MiniWindow.CUSTOM_SCALE, TouchAppsActivity.SHOW_SYSTEM,
                TouchAppsActivity.DEBLOAT_SHOW_SYSTEM, "show_area", "show_recent"})
            edit.remove(key);
        for (boolean landscape : new boolean[]{false, true})
            for (String field : TouchArea.FIELDS) edit.remove(TouchArea.key(landscape, field));
        edit.apply();
        BarService.releaseRot180Hold(this);
        Tweaks.resetCutout(this);
        BootRecovery.stop(this);
        Tweaks.resetDefaults(this);
        getPackageManager().setComponentEnabledSetting(new ComponentName(this, MainActivity.DRAWER),
            PackageManager.COMPONENT_ENABLED_STATE_ENABLED, PackageManager.DONT_KILL_APP); // 앱 서랍에 표시: on
        BarService.showPreview(false);
        BarService.refreshArea();
        BarService.refreshConfiguration();
        applyRecentVisibility();
        Toast.makeText(this, "모든 설정을\n기본값으로 되돌렸습니다.", Toast.LENGTH_SHORT).show();
        recreate();
    }

    private void setOverlayMode(boolean on) {
        BarService.setOverlayMode(this, on);
        Alerts.scheduleAccessibilityCheck(this, false);
        Alerts.checkAccessibilitySoon(this);
        if (on) startService(new Intent(this, BarService.class));
        boolean permitted = BootRecovery.permitted(this);
        try {
            if (permitted) {
                String services = Settings.Secure.getString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                Settings.Secure.putString(getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                    on ? BootRecovery.withoutOwn(services) : BootRecovery.withOwn(services));
                if (!on) Settings.Secure.putInt(getContentResolver(), Settings.Secure.ACCESSIBILITY_ENABLED, 1);
            }
        } catch (SecurityException refused) { permitted = false; }
        if (!on) stopService(new Intent(this, BarService.class)); // the accessibility binding takes over
        if (!permitted) {
            Toast.makeText(this, on ? "접근성에서 OpdCTS를 꺼주세요." : "접근성에서 OpdCTS를 다시 켜주세요.",
                Toast.LENGTH_LONG).show();
            startActivity(freshSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS));
        }
        refresh();
    }

    private boolean openingOverlayPermission;

    private void openOverlayPermission() {
        if (openingOverlayPermission) return;
        if (!ShizukuSetup.granted()) { openOverlayPermissionList(); return; }
        openingOverlayPermission = true;
        new Thread(() -> {
            boolean opened = ShizukuSetup.openOverlayPermission();
            runOnUiThread(() -> {
                openingOverlayPermission = false;
                // Never pull the user back from another app if they left while the shell request was running.
                if (!opened && !isFinishing() && !isDestroyed() && hasWindowFocus()) openOverlayPermissionList();
            });
        }, "PadOverlaySettings").start();
    }

    private void openOverlayPermissionList() {
        // Device (ColorOS 17): the package URI is ignored and the full list opens, so the hint names the app.
        Toast.makeText(this, "목록에서 OpdCTS를 찾아\n'다른 앱 위에 표시'를 허용한 뒤\n다시 켜주세요.", Toast.LENGTH_LONG).show();
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName())));
        } catch (ActivityNotFoundException unavailable) { openAppInfo(); }
    }

    private void openAccessibility() {
        // The per-service details page needs a system permission (device: SecurityException), so the list with a hint.
        Toast.makeText(this, "다운로드한 앱 → OpdCTS를 켜주세요.", Toast.LENGTH_LONG).show();
        startActivity(freshSettings(Settings.ACTION_ACCESSIBILITY_SETTINGS));
    }

    /** ColorOS keeps "자동 실행" behind a system-only permission; open Settings with the exact path instead. */
    private void openAutoStart() {
        if (searchSettings("자동 실행", "OpdCTS를")) waitingAutoStart = true;
    }

    /**
     * 관련 실행 (user request): ColorOS blocked this app from waking Google (device log after a reboot:
     * "OplusAppStartupManager: prevent start com.google.android.googlequicksearchbox … GsaPublicContentProvider"), so the
     * first Gemini call could be slow. Like 자동 실행, the setting is neither readable nor openable directly.
     */
    private void openRelatedStart() { if (searchSettings("관련 실행", "Google을")) waitingRelatedStart = true; }

    /**
     * Device (ColorOS 17): every page that lists auto-start (com.oplus.battery StartupAppListActivity,
     * OptimizationAutoStartActivity) and Settings' 앱 page require OPPO's signature permission, and Settings' main
     * page reopens its last sub-page (often Wi-Fi). Settings search is public: open it with the term on the clipboard.
     */
    /** apps: who to switch on, with its particle ("OpdCTS를"). Both terms end in 실행, so '을' fits. */
    private boolean searchSettings(String term, String apps) {
        try {
            getSystemService(android.content.ClipboardManager.class).setPrimaryClip(ClipData.newPlainText(term, term));
            startActivity(freshSettings(Settings.ACTION_APP_SEARCH_SETTINGS));
            Toast.makeText(this, "검색창을 길게 눌러 '" + term + "'을 붙여넣고,\n결과에서 " + apps + " 켜주세요.", Toast.LENGTH_LONG).show();
        } catch (ActivityNotFoundException | SecurityException unavailable) {
            try {
                startActivity(freshSettings(Settings.ACTION_SETTINGS));
                Toast.makeText(this, "설정 → 앱 → " + term + "에서\n" + apps + " 켜주세요.", Toast.LENGTH_LONG).show();
            } catch (ActivityNotFoundException | SecurityException missing) {
                Toast.makeText(this, "설정 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
                return false;
            }
        }
        return true;
    }

    /** App info, where the ⋮ menu holds '제한된 설정 허용' (shown only while the restriction applies). */
    private void openRestrictedSettings() {
        Toast.makeText(this, "오른쪽 위 ⋮ → '제한된 설정 허용'을 눌러주세요.\n메뉴가 없으면 접근성에서 한 번 켜기를\n시도한 뒤 다시 열어주세요.", Toast.LENGTH_LONG).show();
        startActivity(freshSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:" + getPackageName())));
    }

    private void openAppInfo() {
        Toast.makeText(this, "배터리 사용량 → 백그라운드 활동 허용을 켜주세요.", Toast.LENGTH_LONG).show();
        startActivity(freshSettings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).setData(Uri.parse("package:" + getPackageName())));
    }

    /**
     * A fresh Settings task, so the page named in the hint opens instead of whatever sub-page Settings was left on
     * (device: the accessibility list reopened on "접근성 메뉴", the home page on an old Wi-Fi page).
     */
    private static Intent freshSettings(String action) {
        return new Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
    }

    /** ColorOS "백그라운드 활동 허용" puts the app on the battery-optimization allowlist; restriction is the opposite. */
    private boolean backgroundLimited() {
        return !getSystemService(PowerManager.class).isIgnoringBatteryOptimizations(getPackageName())
            || getSystemService(ActivityManager.class).isBackgroundRestricted();
    }

    private boolean autoStartMissed(int currentBoot) {
        long bootedAt = System.currentTimeMillis() - SystemClock.elapsedRealtime();
        try {
            return BootRecovery.autoStartMissed(currentBoot,
                BootRecovery.capturedBoot(this), getPackageManager().getPackageInfo(getPackageName(), 0).lastUpdateTime, bootedAt);
        } catch (android.content.pm.PackageManager.NameNotFoundException unavailable) { return false; }
    }

    private static final String AUTOSTART_CONFIRMED = "autostart_confirmed";
    private static final String AUTOSTART_CONFIRMED_BOOT = "autostart_confirmed_boot";
    private static final String WAITING_AUTO_START = "waiting_auto_start";
    private boolean waitingAutoStart;

    private void confirmAutoStart() {
        int boot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        preferences.edit().putBoolean(AUTOSTART_CONFIRMED, true).putInt(AUTOSTART_CONFIRMED_BOOT, boot).apply();
        refresh();
    }

    /** The user's own confirmation is the only "on" signal available; a later blocked boot clears it again. */
    private void autoStartPrompt() {
        showPhrased(new AlertDialog.Builder(this).setTitle("자동 실행")
            .setMessage("설정 → 앱 → 자동 실행에서\nOpdCTS를 켠 뒤 이 화면으로 돌아와주세요.\n\n이미 켜져 있다면 ‘켜져 있음’을 누르세요.\n다음 부팅에서 자동 실행이 막히면 다시 알려드립니다.")
            .setPositiveButton("설정 열기", (dialog, which) -> openAutoStart())
            .setNeutralButton("켜져 있음", (dialog, which) -> confirmAutoStart())
            .setNegativeButton("닫기", null));
    }

    private void askAutoStartConfirmed() {
        if (!waitingAutoStart) return;
        waitingAutoStart = false;
        showPhrased(new AlertDialog.Builder(this).setTitle("자동 실행 확인")
            .setMessage("자동 실행 목록에서 OpdCTS를 켰나요?")
            .setPositiveButton("설정 완료", (dialog, which) -> confirmAutoStart())
            .setNegativeButton("다시 시도", (dialog, which) -> openAutoStart())
            .setNeutralButton("나중에", null));
    }

    /** The user's "켜져 있음" for 관련 실행; a later blocked Google wake-up outranks it. */
    private static final String RELATED_CONFIRMED_AT = "related_confirmed_at";

    private static final String WAITING_RELATED_START = "waiting_related_start";
    private boolean waitingRelatedStart;

    private void confirmRelatedStart() {
        preferences.edit().putLong(RELATED_CONFIRMED_AT, System.currentTimeMillis()).apply();
        refresh();
    }

    /** Back from the Settings search (user request, as for 자동 실행): the only "on" signal is the user's own answer. */
    private void askRelatedStartConfirmed() {
        if (!waitingRelatedStart) return;
        waitingRelatedStart = false;
        showPhrased(new AlertDialog.Builder(this).setTitle("관련 실행 확인")
            .setMessage("관련 실행 목록에서 Google을 켰나요?")
            .setPositiveButton("설정 완료", (dialog, which) -> confirmRelatedStart())
            .setNegativeButton("다시 시도", (dialog, which) -> openRelatedStart())
            .setNeutralButton("나중에", null));
    }

    private void relatedStartPrompt() {
        showPhrased(new AlertDialog.Builder(this).setTitle("관련 실행")
            .setMessage("설정 → 앱 → 관련 실행에서\nGoogle을 켠 뒤 이 화면으로 돌아와주세요.\n\n이미 켜져 있다면 ‘켜져 있음’을 누르세요.\nGoogle이 다시 막히면 다시 알려드립니다.")
            .setPositiveButton("설정 열기", (dialog, which) -> openRelatedStart())
            .setNeutralButton("켜져 있음", (dialog, which) -> confirmRelatedStart())
            .setNegativeButton("닫기", null));
    }

    private static final String RECENT_LOCKED_AT = "recent_locked_at";
    private record CleanupEvent(StatusPolicy.Cleanup cause, long timestamp, int pid) {}
    private CleanupEvent dismissedCleanup;

    /** Only the newest exit counts. A later lock confirmation clears the Clear All reminder. */
    private CleanupEvent latestCleanup() {
        try {
            for (android.app.ApplicationExitInfo exit : getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 1)) {
                StatusPolicy.Cleanup cleanup = StatusPolicy.cleanup(exit.getReason(), exit.getDescription());
                if (cleanup == StatusPolicy.Cleanup.NONE) return null;
                if (cleanup == StatusPolicy.Cleanup.RECENTS_CLEAR_ALL && exit.getTimestamp() <= preferences.getLong(RECENT_LOCKED_AT, 0))
                    return null;
                return new CleanupEvent(cleanup, exit.getTimestamp(), exit.getPid());
            }
        } catch (RuntimeException unavailable) { }
        return null;
    }

    /** Recents-lock guide in progress: the "최근 앱에 표시" state to restore afterwards (null: none). */
    private Boolean recentBeforeLock;

    /** Shows this screen in recents and opens recents, so the user can lock the card; asks on return whether it is done. */
    private void lockInRecents() {
        if (recentBeforeLock == null) recentBeforeLock = recentSwitch.isChecked();
        // ColorOS launcher's own lock list ("최근 작업 관리자", exported without a permission): one switch per app, listed
        // under the drawer label (OpdCTS). Falls back to the recents card menu when this launcher page is missing.
        try {
            startActivity(new Intent().setClassName("com.android.launcher", "com.oplus.quickstep.locksetting.ui.LockSettingActivity"));
            Toast.makeText(this, "목록에서 OpdCTS를 찾아 켠 뒤\n이 화면으로 돌아와주세요.", Toast.LENGTH_LONG).show();
            return;
        } catch (ActivityNotFoundException | SecurityException unavailable) { }
        recentSwitch.setChecked(true);
        Toast.makeText(this, "OpdCTS 이름을 눌러\n'잠금'을 선택한 뒤 이 화면으로 돌아와주세요.", Toast.LENGTH_LONG).show();
        // A short delay lets the card appear in recents first.
        status.postDelayed(() -> {
            if (!BarService.openRecents())
                Toast.makeText(this, "최근 앱 화면에서 OpdCTS\n이름을 눌러 '잠금'을 선택해주세요.", Toast.LENGTH_LONG).show();
        }, 300);
    }

    /** Back from the recents screen: the lock cannot be read, so the user confirms it. */
    private void askRecentLocked() {
        Boolean before = recentBeforeLock;
        recentBeforeLock = null;
        showPhrased(new AlertDialog.Builder(this).setTitle("최근 앱 잠금")
            .setMessage("최근 작업 관리자에서 OpdCTS를 켰나요?\n최근 앱 화면의 카드 이름 옆 자물쇠 표시로도\n확인할 수 있습니다.")
            .setPositiveButton("잠갔음", (dialog, which) -> {
                preferences.edit().putLong(RECENT_LOCKED_AT, System.currentTimeMillis()).apply();
                if (before != null) recentSwitch.setChecked(before); // the lock stays when the card is hidden again
                refresh();
            })
            .setNegativeButton("다시 시도", (dialog, which) -> lockInRecents())
            .setNeutralButton("나중에", (dialog, which) -> { if (before != null) recentSwitch.setChecked(before); }));
    }

    private void recentLockPrompt() {
        showPhrased(new AlertDialog.Builder(this).setTitle("최근 앱 정리 제외")
            .setMessage("'지금 잠그기'를 누르면 ColorOS의\n'최근 작업 관리자'가 열립니다.\n목록에서 OpdCTS를 찾아 켜주세요.\n최근 앱에서 이 앱 카드를 숨겨도 잠금은 유지됩니다.\n\n잠그지 않으면 '모두 닫기' 때 앱이 종료되어\n"
                + (BarService.logsWanted(this) ? "기기 로그를 다시 승인해야 합니다." : "다시 실행될 때까지 잠시 동작하지 않을 수 있습니다."))
            .setPositiveButton("지금 잠그기", (dialog, which) -> lockInRecents())
            .setNeutralButton("잠갔음", (dialog, which) -> {
                preferences.edit().putLong(RECENT_LOCKED_AT, System.currentTimeMillis()).apply(); refresh(); })
            .setNegativeButton("닫기", null));
    }

    /** ColorOS's long press to Breeno: the gesture bar's switch, or the home button's in 3-button navigation. */
    private boolean breenoGestureOn() {
        try {
            return Settings.Secure.getInt(getContentResolver(),
                BarGesture.threeButton(this) ? BarGesture.HOME_KEY : BarGesture.GESTURE_KEY, -1) == 1;
        } catch (RuntimeException unreadable) { return false; }
    }

    /**
     * Device (ColorOS 17 Settings): Settings$NavigationModeSettingsActivity is exported without a permission and shows the
     * 시스템 탐색 page (NavigationBarSettingsFragment); the highlight key scrolls to the Breeno long-press switch
     * (gesture_side_wake_cui for the gesture bar, long_press_home_wake_assistant_key for 3-button navigation).
     */
    private void openBreenoGestureSetting() {
        Intent page = new Intent("com.android.settings.NAVIGATION_MODE_SETTINGS")
            .putExtra(":settings:fragment_args_key", BarGesture.threeButton(this) ? "long_press_home_wake_assistant_key" : "gesture_side_wake_cui");
        Toast.makeText(this, "'Breeno를 활성화하려면 … 길게 누르세요'를 꺼주세요.", Toast.LENGTH_LONG).show();
        if (!Tweaks.start(this, page)) Toast.makeText(this, "시스템 탐색 설정을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
    }

    /** Lists missing prerequisites; each row opens where it is fixed. Changes no system setting. */
    private void refreshWarnings() {
        warnings.removeAllViews();
        if (BarService.overlayMode(this)) {
            if (!BarService.granted(this))
                warn("'다른 앱 위에 표시'가 꺼져 있습니다", "접근성 없이 실행에 필요합니다. 눌러서 허용해주세요.", this::openOverlayPermission);
        } else if (!BarService.granted(this))
        {
            warn("접근성이 꺼져 있습니다", "눌러서 OpdCTS를 켜주세요.", this::openAccessibility);
            // Android blocks accessibility once for apps installed from a browser or file manager ("restricted settings");
            // whether it applies cannot be read by the app, so the way out is offered while accessibility is off.
            // Device (Android 17): the entry is greyed out and tapping it shows "앱의 액세스가 거부됨".
            warn("켜려고 하면 '앱의 액세스가 거부됨'이 뜨나요?", "브라우저나 파일 관리자로 설치하면 걸리는 '제한된 설정'입니다.\n눌러서 앱 정보를 연 뒤 오른쪽 위 ⋮ → '제한된 설정 허용'을 누르고\n다시 켜주세요.", this::openRestrictedSettings);
        } else if (!BarService.serviceRunning())
            // Device: granting READ_LOGS over ADB kills the process ("changed gids"); Android then marks the service
            // crashed and never rebinds it until the user toggles it.
            warn("접근성이 작동하지 않습니다", "권한을 새로 받은 뒤 멈출 수 있습니다.\n눌러서 OpdCTS를 껐다가 다시 켜주세요.", this::openAccessibility);
        if (!BootRecovery.permitted(this))
            warn("보안 설정 쓰기 권한이 없습니다", "재부팅 후 자동 복구와 ColorOS 기본 하단 바에 필요합니다.\n눌러서 ADB 설정 안내 보기", this::adbHelp);
        // 하단 영역 인식 without ADB: the app cannot switch ColorOS's own long press to Breeno off (that needs 보안 설정 쓰기),
        // so a long press on the area may open Breeno too. The user turns it off on the page this opens (user request).
        if (!BarService.nativeMode(this) && BarService.enabled(this) && !BootRecovery.permitted(this)
                && !LogSession.breenoDisabled(this) && breenoGestureOn())
            warn("Breeno 길게 누르기가 켜져 있습니다", "하단 영역을 길게 누르면 Breeno가 함께 열릴 수 있습니다.\n눌러서 'Breeno를 활성화하려면 … 길게 누르세요'를 꺼주세요.", this::openBreenoGestureSetting);
        if (BarService.logsWanted(this) && !BarService.logsPermitted(this))
            warn("기기 로그 권한이 없습니다", "ColorOS 기본 하단 바와 전원 버튼에 필요합니다.\n눌러서 ADB 설정 안내 보기", this::adbHelp);
        else if (BarService.logsWanted(this) && BarService.serviceRunning() && BarService.logState() == LogSession.OFF)
            warn("기기 로그가 연결되지 않았습니다", "눌러서 접근 승인을 요청해주세요.", () -> {
                BarService.requestApproval(this); status.postDelayed(this::refresh, 500); });
        if (backgroundLimited())
            warn("백그라운드 활동이 제한되어 있습니다", "앱이 종료될 수 있습니다.\n눌러서 배터리 사용량 → 백그라운드 활동 허용", this::openAppInfo);
        // ColorOS keeps "자동 실행" unreadable to apps (no app op or setting changes; provider and page need a system-only
        // permission). So: a reminder until the user confirms it, and a hard warning whenever a boot proves it blocked.
        int currentBoot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        boolean autoStartConfirmed = preferences.getBoolean(AUTOSTART_CONFIRMED, false);
        if (autoStartMissed(currentBoot) && (!autoStartConfirmed || preferences.getInt(AUTOSTART_CONFIRMED_BOOT, -1) != currentBoot)) {
            if (autoStartConfirmed) preferences.edit().remove(AUTOSTART_CONFIRMED).remove(AUTOSTART_CONFIRMED_BOOT).apply();
            warn("이번 부팅에서 자동 실행이 차단되었습니다", "재부팅 후 접근성이 꺼질 수 있습니다.\n설정 → 앱 → 자동 실행에서 이 앱을 켜주세요.", this::autoStartPrompt);
        } else if (!autoStartConfirmed)
            warn("자동 실행이 켜져 있는지 확인해주세요", "꺼져 있으면 재부팅 후 접근성이 꺼질 수 있습니다.\n앱이 이 설정을 직접 읽을 수 없어 한 번 확인이 필요합니다.", this::autoStartPrompt);
        // 관련 실행 (user request, like 자동 실행): ColorOS hides it too. A blocked Google wake-up after the last confirmation
        // is a hard warning; without any signal or confirmation, a reminder.
        long relatedBlocked = preferences.getLong(GeminiSession.RELATED_BLOCKED_AT, 0);
        long relatedConfirmed = preferences.getLong(RELATED_CONFIRMED_AT, 0), relatedStarted = preferences.getLong(GeminiSession.RELATED_OK_AT, 0);
        // Only the user's confirmation clears a recorded block: a later wake-up also succeeds while Google already runs
        // (review), so it proves nothing about 관련 실행.
        if (relatedBlocked > relatedConfirmed)
            warn("관련 실행에서 Google이 막혔습니다", "Gemini가 늦게 열리거나 열리지 않을 수 있습니다.\n눌러서 관련 실행에서 Google을 켜주세요.", this::relatedStartPrompt);
        else if (relatedConfirmed == 0 && relatedStarted == 0)
            warn("관련 실행에서 Google이 켜져 있는지 확인해주세요", "꺼져 있으면 Gemini가 늦게 열릴 수 있습니다.\n앱이 이 설정을 직접 읽을 수 없어 한 번 확인이 필요합니다.", this::relatedStartPrompt);
        CleanupEvent cleanup = latestCleanup();
        if (cleanup != null) {
            if (!cleanup.equals(dismissedCleanup)) warnCleanup(cleanup);
        }
        // ColorOS keeps the lock list unreadable to apps, so remind users until they confirm the lock.
        else if (preferences.getLong(RECENT_LOCKED_AT, 0) == 0)
            warn("최근 앱에서 이 앱이 잠겨 있지 않을 수 있습니다", "잠그지 않으면 '모두 닫기' 때 앱이 종료됩니다.\n눌러서 최근 앱에서 잠그기", this::recentLockPrompt);
        warnings.setVisibility(warnings.getChildCount() == 0 ? android.view.View.GONE : android.view.View.VISIBLE);
    }

    private void warn(String head, String detail, Runnable fix) {
        warn(head, detail, fix, null);
    }

    private void warnCleanup(CleanupEvent event) {
        String when = "발생 시각  " + android.text.format.DateFormat.format("MM-dd HH:mm:ss", event.timestamp());
        switch (event.cause()) {
            case RECENTS_CLEAR_ALL -> {
                String approval = BarService.logsWanted(this) ? "\n기기 로그를 다시 승인해야 합니다." : "";
                warn("최근 앱 정리로 앱이 종료되었습니다", when + approval
                    + "\n최근 앱에서 이 앱 카드를 잠가 두면 ‘모두 닫기’의 영향을 줄일 수 있습니다.\n눌러서 방법 보기",
                    this::recentLockPrompt, event);
            }
            case RECENTS_CARD -> warn("ColorOS의 최근 앱 카드 정리로 앱이 종료되었습니다", when, null, event);
            case SYSTEM -> warn("ColorOS가 앱을 강제로 정리했습니다", when + "\n현재 이 문제에 대해서 조치 중입니다.", null, event);
            case NONE -> { }
        }
    }

    private void warn(String head, String detail, Runnable fix, CleanupEvent dismissible) {
        TextView view = phrase(new TextView(this));
        SpannableStringBuilder text = new SpannableStringBuilder();
        span(text, "⚠ " + head, new AbsoluteSizeSpan(16, true), new StyleSpan(android.graphics.Typeface.BOLD));
        span(text, "\n" + detail, new AbsoluteSizeSpan(14, true), new ForegroundColorSpan(secondary));
        view.setText(text);
        view.setLineSpacing(dp(2), 1f);
        view.setPadding(0, dp(10), 0, dp(10));
        if (fix != null) view.setOnClickListener(v -> fix.run());
        android.view.View warning = view;
        if (dismissible != null) {
            LinearLayout row = new LinearLayout(this);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            row.addView(view, new LinearLayout.LayoutParams(0, -2, 1f));
            Button button = phrase(new Button(this, null, android.R.attr.borderlessButtonStyle));
            button.setText("확인");
            button.setOnClickListener(v -> {
                int index = warnings.indexOfChild(row);
                if (index < 0) return;
                dismissedCleanup = dismissible;
                warnings.removeView(row);
                if (index > 0) warnings.removeViewAt(index - 1);
                if (warnings.getChildCount() == 0) warnings.setVisibility(android.view.View.GONE);
            });
            row.addView(button, new LinearLayout.LayoutParams(-2, -2));
            warning = row;
        }
        if (warnings.getChildCount() > 0) divider(warnings);
        warnings.addView(warning, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    /**
     * 권한 상태 확인 (user request; was 권한과 의존성 확인): every permission and outside state this app depends on, in one list.
     * Marks (user request): ✓ yellow-green in a good state, ✗ red when the current mode needs it, □ black otherwise
     * (not needed in this mode and not in a good state, or unknown). No explanations in parentheses.
     */
    private void dependencyCheck() {
        android.text.SpannableStringBuilder list = new android.text.SpannableStringBuilder();
        String missing = dependencyRows(list);
        showPermissionStatus(missing);
        // Legend below a full-width rule (user request), one line per mark, each mark in its own colour.
        int rule = list.length();
        list.append(" \n");
        int ruleColor = night ? 0x33FFFFFF : 0x22000000, ruleWidth = Math.max(1, dp(1));
        list.setSpan((android.text.style.LineBackgroundSpan) (canvas, paint, left, right, top, baseline, bottom, text, start, end, line) -> {
            int color = paint.getColor(); float width = paint.getStrokeWidth();
            paint.setColor(ruleColor); paint.setStrokeWidth(ruleWidth);
            float y = (top + bottom) / 2f;
            canvas.drawLine(left, y, right, y, paint);
            paint.setColor(color); paint.setStrokeWidth(width);
        }, rule, rule + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        mark(list, Boolean.TRUE); list.append("정상\n");
        mark(list, Boolean.FALSE); list.append("확인 필요\n");
        mark(list, null); list.append("지금 방식에서는 필요 없음");
        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle("권한 상태 확인").setMessage(list)
            .setPositiveButton("닫기", null).setNeutralButton("새로 고침", (d, which) -> dependencyCheck());
        Runnable fix = missing == null ? null : dependencyFix(missing);
        if (fix != null) dialog.setNegativeButton(missing + " 설정", (d, which) -> fix.run());
        dialog.show();
    }

    /** Appends every row to list; returns the topmost ✗ row's label, or null when nothing needs action. */
    private String dependencyRows(android.text.SpannableStringBuilder list) {
        boolean nativeMode = BarService.nativeMode(this);
        java.util.function.Consumer<String> heading = title -> {
            if (list.length() > 0) list.append('\n');
            int start = list.length();
            list.append(title).append('\n');
            list.setSpan(new android.text.style.StyleSpan(android.graphics.Typeface.BOLD), start, list.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        };
        interface Row { void add(String label, Boolean ok, String value); }
        String[] firstMissing = {null}; // the topmost ✗ row: the button left of 닫기 goes to fix it (user request)
        Row row = (label, ok, value) -> {
            if (Boolean.FALSE.equals(ok) && firstMissing[0] == null) firstMissing[0] = label;
            mark(list, ok); list.append(label).append(": ").append(value).append('\n');
        };

        heading.accept("권한");
        boolean registered = BarService.accessibilityRegistered(this);
        row.add("접근성", BarService.overlayMode(this) ? good(registered) : Boolean.valueOf(registered),
            registered ? (BarService.serviceRunning() ? "켜짐, 연결됨" : "켜짐, 연결 대기") : "꺼짐");
        boolean secure = BootRecovery.permitted(this);
        row.add("보안 설정 쓰기", secure, secure ? "부여됨" : "없음");
        boolean logs = BarService.logsPermitted(this);
        // In use, the permission alone is not enough: an unapproved (or dropped) session needs action too (user request).
        row.add("기기 로그", BarService.logsWanted(this) ? Boolean.valueOf(logs && BarService.logState() == LogSession.ACTIVE) : good(logs), (logs ? "부여됨" : "없음") + ", " + logState().replace(" · ", ", "));
        boolean notify = checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;
        row.add("알림", good(notify), notify ? "허용" : "꺼짐");
        boolean battery = getSystemService(android.os.PowerManager.class).isIgnoringBatteryOptimizations(getPackageName());
        row.add("배터리 최적화 제외", battery, battery ? "제외됨" : "최적화 대상");
        boolean overlay = Settings.canDrawOverlays(this);
        boolean overlayNeeded = BarService.overlayMode(this) || BarService.forcedRotation(this) != BarService.ROTATION_DEFAULT
            || !BarService.rotationApps(this).isEmpty();
        row.add("다른 앱 위에 표시", overlayNeeded ? Boolean.valueOf(overlay) : good(overlay), overlay ? "허용" : "꺼짐");
        String appList = "com.android.permission.GET_INSTALLED_APPS";
        boolean listed;
        try { getPackageManager().getPermissionInfo(appList, 0); listed = checkSelfPermission(appList) == PackageManager.PERMISSION_GRANTED; }
        catch (PackageManager.NameNotFoundException absent) { listed = true; }
        row.add("앱 목록 가져오기", good(listed), listed ? "허용" : "꺼짐");
        boolean installs = getPackageManager().canRequestPackageInstalls();
        row.add("출처를 알 수 없는 앱 설치", good(installs), installs ? "허용" : "꺼짐");
        // ColorOS tells apps none of these three; each is inferred from what this app saw, else the user's confirmation,
        // else ✗ 확인 불가 (user request). The warnings card uses the same signals.
        int currentBoot = Settings.Global.getInt(getContentResolver(), Settings.Global.BOOT_COUNT, -1);
        if (autoStartMissed(currentBoot)) row.add("자동 실행", false, "꺼짐"); // this boot's start broadcast never came
        else if (currentBoot >= 0 && BootRecovery.capturedBoot(this) == currentBoot) row.add("자동 실행", true, "켜짐");
        else if (preferences.getBoolean(AUTOSTART_CONFIRMED, false)) row.add("자동 실행", true, "켜짐");
        else row.add("자동 실행", false, "확인 불가");
        long blocked = preferences.getLong(GeminiSession.RELATED_BLOCKED_AT, 0), started = preferences.getLong(GeminiSession.RELATED_OK_AT, 0);
        long confirmed = preferences.getLong(RELATED_CONFIRMED_AT, 0);
        if (blocked > confirmed) row.add("관련 실행", false, "Google 막힘"); // a later success proves nothing (see warnings)
        else if (confirmed > 0) row.add("관련 실행", true, "켜짐");
        else if (started > 0) row.add("관련 실행", true, "막힘 없음");
        else row.add("관련 실행", false, "확인 불가");
        CleanupEvent latestExit = latestCleanup();
        if (latestExit != null && latestExit.cause() == StatusPolicy.Cleanup.RECENTS_CLEAR_ALL) row.add("최근 앱 잠금", false, "확인 필요");
        else if (preferences.getLong(RECENT_LOCKED_AT, 0) != 0) row.add("최근 앱 잠금", true, "잠금");
        else row.add("최근 앱 잠금", false, "확인 불가");

        heading.accept("Google");
        String google = ShizukuSetup.GOOGLE;
        int googleState = enabledState(google);
        row.add("Google 앱", googleState == 1, googleState == 1 ? "설치됨" : googleState == 0 ? "사용 중지됨" : "없음");
        int speechState = enabledState("com.google.android.tts");
        row.add("Speech Recognition & Synthesis", null,
            speechState == 1 ? "설치됨" : speechState == 0 ? "설치됨, 사용 중지됨" : "설치 안 됨");
        String assistant = secureString(VoiceRepair.ASSISTANT), voice = secureString(VoiceRepair.KEY);
        row.add("기본 디지털 어시스턴트", assistant != null && assistant.startsWith(google + "/"),
            assistant == null || assistant.isEmpty() ? "없음" : assistant.startsWith(google + "/") ? "Google" : assistant.split("/")[0]);
        boolean googleVoiceConfigured = VoiceRepair.googleSelected(voice);
        row.add("음성 서비스 설정", googleVoiceConfigured,
            voice == null || voice.isEmpty() ? "없음" : googleVoiceConfigured ? "Google · 실제 연결 미확인" : voice.split("/")[0]);

        heading.accept("Breeno, 하단 바");
        int breeno = enabledState("com.heytap.speechassist");
        // ColorOS 기본 하단 바 needs Breeno installed but disabled (its failed start is the logged signal).
        row.add("Breeno", nativeMode ? Boolean.valueOf(breeno == 0) : good(breeno == 0),
            breeno == 1 ? "설치됨, 사용 중" : breeno == 0 ? "설치됨, 사용 중지됨" : "없음");
        String type = globalString("oplus.speechassist.main.type");
        row.add("음성 비서 종류", nativeMode ? Boolean.valueOf("2".equals(type)) : good("2".equals(type)),
            type == null ? "없음" : "2".equals(type) ? "Google" : type);
        String gesture = secureString(BarGesture.GESTURE_KEY), ocr = secureString(BarGesture.OCR_KEY), home = secureString(BarGesture.HOME_KEY);
        // Touch area: both long-press keys off, so the hold reaches the area; ColorOS bar: the bar long press on. Only
        // while the bottom trigger is on (review: with it off nothing needs them, so no ✗ and no red light).
        boolean barOn = BarService.enabled(this);
        row.add("하단 바 꾹 눌러 Breeno 열기", !barOn ? null : Boolean.valueOf(nativeMode ? "1".equals(gesture) : "0".equals(gesture)), onOff(gesture));
        row.add("하단 바 꾹 눌러 화면 인식", !barOn || nativeMode ? null : Boolean.valueOf("0".equals(ocr)), onOff(ocr));
        row.add("홈 버튼 꾹 눌러 Breeno 열기", null, onOff(home));

        heading.accept("Shizuku");
        boolean shizukuInstalled = ShizukuSetup.installed(this), live = ShizukuSetup.running(), allowed = ShizukuSetup.granted();
        row.add("Shizuku", good(live && allowed), !shizukuInstalled ? "설치 안 됨" : !live ? "설치됨, 연결 끊김" : allowed ? "작동중, 권한 있음" : "작동중, 권한 없음");

        return firstMissing[0];
    }

    /** Where each ✗ row of 권한 상태 확인 is fixed; ADB-only states go to the ADB setup guide. */
    private Runnable dependencyFix(String label) {
        switch (label) {
            case "접근성": return this::openAccessibility;
            case "보안 설정 쓰기": return this::adbHelp;
            case "기기 로그": return BarService.logsPermitted(this) ? () -> { BarService.requestApproval(this); status.postDelayed(this::refresh, 500); } : this::adbHelp;
            case "배터리 최적화 제외": return this::openAppInfo;
            case "다른 앱 위에 표시": return this::openOverlayPermission;
            case "자동 실행": return this::autoStartPrompt;
            case "관련 실행": return this::relatedStartPrompt;
            case "최근 앱 잠금": return this::recentLockPrompt;
            case "Google 앱": return () -> openPlayStore(ShizukuSetup.GOOGLE); // plain market:// opened OPPO's store
            case "기본 디지털 어시스턴트": case "음성 서비스":
                return () -> {
                    try { startActivity(freshSettings(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)); }
                    catch (ActivityNotFoundException | SecurityException missing) {
                        try { startActivity(freshSettings(Settings.ACTION_VOICE_INPUT_SETTINGS)); }
                        catch (ActivityNotFoundException | SecurityException none) { Toast.makeText(this, "설정 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show(); }
                    }
                };
            case "Breeno": case "음성 비서 종류": return this::adbHelp; // install-existing / disable-user / main.type: ADB only
            case "하단 바 꾹 눌러 Breeno 열기": case "하단 바 꾹 눌러 화면 인식": return this::openBreenoGestureSetting;
            default: return null;
        }
    }

    /** ✓ yellow-green, ✗ red, □ black (the light text colour in dark mode, where black would not show). */
    private void mark(android.text.SpannableStringBuilder list, Boolean ok) {
        int start = list.length();
        list.append(ok == null ? "□ " : ok ? "✓ " : "✗ ");
        int color = ok == null ? (night ? 0xFFF2F2F2 : 0xFF000000) : ok ? 0xFF8BC34A : 0xFFEF4444;
        list.setSpan(new android.text.style.ForegroundColorSpan(color), start, start + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
    }

    /** ✓ when in a good state, else no mark (never ✗): for rows the current mode does not need. */
    private static Boolean good(boolean ok) { return ok ? Boolean.TRUE : null; }

    /** 1 enabled, 0 disabled, -1 not installed. These packages are in the manifest's queries. */
    private int enabledState(String pkg) {
        try {
            if (!getPackageManager().getApplicationInfo(pkg, 0).enabled) return 0;
            int state = getPackageManager().getApplicationEnabledSetting(pkg);
            return state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED || state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ? 0 : 1;
        } catch (PackageManager.NameNotFoundException | IllegalArgumentException missing) { return -1; }
    }

    private String secureString(String key) {
        try { return Settings.Secure.getString(getContentResolver(), key); } catch (RuntimeException unreadable) { return null; }
    }

    private String globalString(String key) {
        try { return Settings.Global.getString(getContentResolver(), key); } catch (RuntimeException unreadable) { return null; }
    }

    private static String onOff(String value) { return value == null ? "기본값" : "1".equals(value) ? "켜짐" : "0".equals(value) ? "꺼짐" : value; }

    private Button shizukuButton, permissionButton;

    /**
     * 권한 상태 확인's light: green when no row needs action, red otherwise (same rule as the list's ✗). The rows read
     * a dozen-plus system states (binder calls), so on every refresh they are built on one worker, not the main thread
     * (review), and a refresh while one is running is folded into it.
     */
    private final java.util.concurrent.ExecutorService statusReader = java.util.concurrent.Executors.newSingleThreadExecutor();
    private boolean statusReading;

    private void showPermissionStatus() {
        if (permissionButton == null || statusReading || statusReader.isShutdown()) return;
        statusReading = true;
        statusReader.execute(() -> {
            String missing;
            try { missing = dependencyRows(new android.text.SpannableStringBuilder()); }
            catch (RuntimeException unreadable) { missing = null; }
            String result = missing;
            runOnUiThread(() -> { statusReading = false; if (!isDestroyed()) showPermissionStatus(result); });
        });
    }

    private void showPermissionStatus(String missing) {
        if (permissionButton == null) return;
        permissionWarning = missing != null;
        if (settingsTab != null) {
            settingsTab.invalidate();
            settingsTab.setContentDescription(permissionWarning ? "설정 · 권한 확인 필요" : "설정");
        }
        android.text.SpannableStringBuilder label = new android.text.SpannableStringBuilder("권한 상태 확인   ");
        int dot = label.length();
        label.append("●");
        label.setSpan(new android.text.style.ForegroundColorSpan(missing == null ? 0xFF22C55E : 0xFFEF4444), dot, dot + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        permissionButton.setText(label);
    }
    /** Live updates of the Shizuku light while this screen exists (Shizuku started or stopped meanwhile). */
    private final rikka.shizuku.Shizuku.OnBinderReceivedListener shizukuUp = this::showShizukuStatus;
    private final rikka.shizuku.Shizuku.OnBinderDeadListener shizukuDown = this::showShizukuStatus;
    private boolean shizukuWatching;
    private boolean shizukuStatusReading;
    private Boolean shizukuOptimization;

    /** Red takes priority over the option warning; property reads never block the UI thread. */
    private void showShizukuStatus() {
        if (shizukuButton == null) return;
        if (!shizukuWatching) {
            shizukuWatching = true;
            try {
                android.os.Handler main = new android.os.Handler(android.os.Looper.getMainLooper());
                rikka.shizuku.Shizuku.addBinderReceivedListener(shizukuUp, main);
                rikka.shizuku.Shizuku.addBinderDeadListener(shizukuDown, main);
            } catch (RuntimeException | LinkageError unavailable) { }
        }
        ShizukuSetup.watchAutoRevoke(this);
        boolean live = ShizukuSetup.granted();
        if (live) ShizukuSetup.ensureAutoRevokeExempt(this);
        if (!live) shizukuOptimization = null;
        showShizukuLight(live, shizukuOptimization);
        if (!live || shizukuStatusReading || statusReader.isShutdown()) return;
        shizukuStatusReading = true;
        statusReader.execute(() -> {
            Boolean on = ShizukuSetup.systemOptimizationState();
            runOnUiThread(() -> {
                shizukuStatusReading = false;
                if (isDestroyed()) return;
                // A read started before disconnection must never replace the red light with yellow or green.
                boolean connected = ShizukuSetup.granted();
                shizukuOptimization = connected ? on : null;
                showShizukuLight(connected, shizukuOptimization);
            });
        });
    }

    static int shizukuStatusColor(boolean connected, Boolean optimizationOn) {
        return !connected ? 0xFFEF4444 : Boolean.TRUE.equals(optimizationOn) ? 0xFF22C55E : 0xFFEAB308;
    }

    private void showShizukuLight(boolean connected, Boolean optimizationOn) {
        android.text.SpannableStringBuilder label = new android.text.SpannableStringBuilder("Shizuku 연동   ");
        int dot = label.length();
        label.append("●");
        label.setSpan(new android.text.style.ForegroundColorSpan(shizukuStatusColor(connected, optimizationOn)), dot, dot + 1,
            Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        shizukuButton.setText(label);
        shizukuButton.setContentDescription(!connected ? "Shizuku 연동 · 연결 또는 권한 확인 필요"
            : Boolean.TRUE.equals(optimizationOn) ? "Shizuku 연동 · 정상"
            : "Shizuku 연동 · Disable system optimization 확인 필요");
    }

    private void refresh() {
        showShizukuStatus();
        showPermissionStatus();
        boolean nativeMode = BarService.nativeMode(this);
        syncing = true;
        try {
            runSwitch.setChecked(BarService.enabled(this));
            modeGroup.check(nativeMode ? colorId : touchId);
        } finally { syncing = false; }
        touchAreaBlock.setVisibility(nativeMode ? android.view.View.GONE : android.view.View.VISIBLE); // 하단 영역 인식 only
        updateAreaPreview();
        String replayProblem = BarService.tapReplayProblem(this);
        setSynced(tapReplaySwitch, BarService.tapReplay(this) && replayProblem == null);
        tapReplayStatus.setText(replayProblem == null ? "" : replayProblem);
        tapReplayStatus.setVisibility(BarService.tapReplay(this) && replayProblem != null
            ? android.view.View.VISIBLE : android.view.View.GONE);
        for (Slider slider : areaSliders) slider.setEnabled(!nativeMode);
        showFacing(!nativeMode);
        holdSlider.setEnabled(!nativeMode);
        int log = BarService.logState();
        String visibility = null, taskbar = null; // null: unreadable (e.g. SecurityException), never assumed shown or taskbar on
        try { visibility = Settings.Secure.getString(getContentResolver(), GESTURE_BAR); } catch (RuntimeException unreadable) { }
        try { taskbar = Settings.System.getString(getContentResolver(), TASKBAR); } catch (RuntimeException unreadable) { }
        String nav = null;
        try { nav = Settings.Secure.getString(getContentResolver(), BarGesture.NAV_KEY); } catch (RuntimeException unreadable) { }
        int gesture = StatusPolicy.gestureBar(visibility, taskbar, nav);
        String state = StatusPolicy.bar(BarService.granted(this), BarService.enabled(this), BarService.serviceRunning(), nativeMode,
            BootRecovery.permitted(this), LogSession.breenoDisabled(this), BarService.logsPermitted(this), log == LogSession.ACTIVE,
            log == LogSession.CONNECTING, BarService.ready(this), MainActivity.cts(preferences.getString(MainActivity.TARGET_COMPONENT, "")),
            BarService.googleVoice(this), gesture);
        long now = System.currentTimeMillis();
        boolean[] active = activePathways();
        logStatus.setText(row("기기 로그", BarService.logsWanted(this) ? logState() : "사용 안 함",
            !BarService.logsWanted(this) ? "미작동중" : log == LogSession.ACTIVE ? "감지 중" : "기기 로그 감지 안 됨"));
        status.setText(row("하단 실행", BarService.enabled(this) ? state : "사용 안 함",
            BarService.enabled(this) ? "작동 중" : "미작동중"));
        powerStatus.setText(row("전원 버튼 길게 누르기", BarService.power(this) ? powerState() : "사용 안 함",
            !BarService.power(this) ? "미작동중" : log == LogSession.ACTIVE ? "감지 중" : "기기 로그 감지 안 됨"));
        doubleStatus.setText(row("전원 버튼 두 번 누르기", BarService.bridgeDouble(this) || PowerButton.applied(this)
            ? doubleState() : "사용 안 함", BarService.bridgeDouble(this) ? "작동 중" : "미작동중"));
        SpannableStringBuilder recent = new SpannableStringBuilder();
        span(recent, "최근 기록 · 눌러서 자세히", new AbsoluteSizeSpan(13, true), new ForegroundColorSpan(secondary));
        recent.append("\n하단  ").append(active[0] ? StatusPolicy.summary(preferences.getString(BarService.LAST_BAR, null), now) : "-");
        recent.append("\n전원  ").append(active[1] ? StatusPolicy.summary(preferences.getString(BarService.LAST_POWER, null), now) : "-");
        recent.append("\n두 번  ").append(active[2] ? StatusPolicy.summary(preferences.getString(BarService.LAST_DOUBLE, null), now) : "-");
        recentStatus.setText(recent);
        String bottomTarget = BarService.target(this, MainActivity.TARGET_COMPONENT);
        targetLabel.setText(GoogleAction.gemini(bottomTarget) ? GoogleAction.label(bottomTarget)
            : preferences.getString(MainActivity.TARGET_LABEL, "서클 투 서치 (기본 · 빠른 실행)"));
        String powerTarget = BarService.target(this, BarService.POWER_TARGET);
        powerTargetLabel.setText("길게 누르면: " + (GoogleAction.gemini(powerTarget) ? GoogleAction.label(powerTarget)
            : preferences.getString(BarService.POWER_TARGET_LABEL, "Gemini Assistant (기본)")));
        bridgeApkPresent = PowerDoubleActivity.bridgePresence(this);
        bridgeApkState.setText("OpdCTS Bridge APK: " + (bridgeApkPresent == null ? "조회 실패" : bridgeApkPresent ? "설치됨" : "미설치"));
        bridgeApkAction.setText(bridgeApkPresent == null ? "다시 확인" : bridgeApkPresent ? "삭제" : "설치");
        String bridgeTarget = BarService.target(this, BarService.BRIDGE_TARGET);
        bridgeTargetLabel.setText("두 번 누르면: " + (GoogleAction.gemini(bridgeTarget) ? GoogleAction.label(bridgeTarget)
            : preferences.getString(BarService.BRIDGE_TARGET_LABEL, "Google 검색 (기본)")));
        syncing = true;
        try { bridgeSwitch.setChecked(BarService.bridgeDouble(this)); } finally { syncing = false; }
        refreshWarnings();
    }

    /** The three history slots always remain visible; disabled pathways show a dash instead of saved records. */
    private boolean[] activePathways() {
        return new boolean[]{BarService.enabled(this), BarService.power(this), BarService.bridgeDouble(this)};
    }

    /** Read-only: the newest attempt per pathway as recorded locally; never claims a window appeared. */
    private void showAttempts() {
        long now = System.currentTimeMillis();
        boolean[] active = activePathways();
        StringBuilder records = new StringBuilder();
        records.append("[하단 · 연결 앱]\n").append(active[0] ? StatusPolicy.detail(preferences.getString(BarService.LAST_BAR, null), now) : "-").append("\n\n");
        records.append("[전원 버튼 · Gemini Assistant]\n").append(active[1] ? StatusPolicy.detail(preferences.getString(BarService.LAST_POWER, null), now) : "-").append("\n\n");
        records.append("[전원 버튼 두 번 누르기]\n").append(active[2] ? StatusPolicy.detail(preferences.getString(BarService.LAST_DOUBLE, null), now) : "-").append("\n\n");
        records.append("[진단]\n").append(diagnosis()).append("\n\n");
        showPhrased(new AlertDialog.Builder(this).setTitle("최근 실행 기록")
            .setMessage(records
                + "경로마다 마지막 1건만 이 기기에 저장하며,\n외부로 보내지 않습니다.\n앱은 실행 요청 전달과 서클 투 서치·Gemini\n요청 수락까지만 확인합니다."
                + "\n창이 실제로 떴는지는 확인하지 않습니다.\nGoogle 상태는 선택과 설치·사용 여부만 확인하며,\n실제 연결 상태는 알 수 없습니다."
                + "\n길게 눌렀는데 기록이 바뀌지 않았다면\n입력이 감지되지 않았을 수 있습니다.\n기기 로그 연결과 ColorOS의\n'전원 버튼으로 음성 비서 호출' 설정을 확인해보세요.")
            .setPositiveButton("닫기", null));
    }

    /**
     * Why this app last stopped and when the device log last dropped, so a report can name the cause without ADB
     * (2026-11-28: "dies in games" was not reproducible on the test tablet).
     */
    private String diagnosis() {
        java.text.SimpleDateFormat time = new java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.ROOT);
        String exit = "기록 없음";
        try {
            for (android.app.ApplicationExitInfo info : getSystemService(ActivityManager.class).getHistoricalProcessExitReasons(null, 0, 1))
                exit = time.format(new java.util.Date(info.getTimestamp())) + " · " + StatusPolicy.exitLabel(info.getReason(), info.getDescription());
        } catch (RuntimeException unavailable) { exit = "확인 불가"; }
        long lost = preferences.getLong(BarService.LOG_LOST_AT, 0);
        long killed = preferences.getLong(BarService.GOOGLE_KILL_AT, 0), warmed = preferences.getLong(BarService.GOOGLE_WARM_AT, 0);
        String google = killed == 0 ? "기록 없음" : time.format(new java.util.Date(killed))
            + (warmed < killed ? " · 처리 기록 없음" : " → " + time.format(new java.util.Date(warmed)) + " " + preferences.getString(BarService.GOOGLE_WARM, ""));
        return "마지막 종료: " + exit + "\n기기 로그 끊김: " + (lost == 0 ? "기록 없음" : time.format(new java.util.Date(lost)))
            + "\nGoogle 종료 감지: " + google;
    }

    /** Structural state only: a session counts as connected after a system-UID entry, never on own-UID output. */
    private String logState() {
        if (!BarService.logsWanted(this)) return "꺼짐 · 사용하는 기능 없음";
        if (!BarService.logsPermitted(this)) return "권한 필요 · 최초 ADB 설정 안내 참고";
        if (!BarService.granted(this) || !BarService.serviceRunning()) return "접근성 연결 대기";
        switch (BarService.logState()) {
            case LogSession.ACTIVE: return "연결됨";
            case LogSession.CONNECTING: return "확인 창에서 허용 대기 중";
            default:
                // An automatic retry opens the prompt (CONNECTING: "확인 창에서 허용 대기 중"), which refreshes this row.
                return StatusPolicy.logDeclined(preferences.getLong(BarService.LOG_DENIED_AT, 0), preferences.getInt(BarService.LOG_DENIALS, 0),
                    preferences.getInt(BarService.LOG_AUTO, 0), LogTrigger.AUTO_PROMPTS, BarService.DECLINE_COOLDOWN);
        }
    }

    private String powerState() {
        int log = BarService.logState();
        return StatusPolicy.power(BarService.power(this), BarService.granted(this), BarService.serviceRunning(), BarService.logsPermitted(this),
            log == LogSession.ACTIVE, log == LogSession.CONNECTING, BarService.googleVoice(this), BootRecovery.permitted(this));
    }

    /** Event-driven refresh when returning from Gemini, CTS or a dialog over this screen; no polling. */
    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) { refresh(); checkBridgeInstallResult(); }
    }

    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // Exported settings UI deliberately ignores all automation extras; the only one read is the long-pressed tile.
        dimTilePressed(intent);
    }

    /**
     * Long press on the 딥 다크 모드 tile: SystemUI sends QS_TILE_PREFERENCES naming the tile, and the system's
     * 화면 더 어둡게 page (switch and intensity) opens instead of this screen. Only ever opens that public page.
     */
    private boolean dimTilePressed(Intent intent) {
        if (intent == null || !android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES.equals(intent.getAction())) return false;
        ComponentName tile = intent.getParcelableExtra(Intent.EXTRA_COMPONENT_NAME, ComponentName.class);
        if (tile == null || !new ComponentName(this, DimTile.class).equals(tile)) return false;
        // Application context: its own task, since this screen removes its task right after (tile long press).
        return Tweaks.openSettingsPage(getApplicationContext(), "com.android.settings.Settings$ReduceBrightColorsSettingsActivity");
    }

    @Override public void onResume() {
        super.onResume();
        dismissedCleanup = null;
        areaPreviewResumed = true;
        BootRecovery.resume(this);
        Alerts.scheduleAccessibilityCheck(this, false);
        Alerts.checkAccessibilitySoon(this);
        Alerts.scheduleUpdateCheck(this);
        checkBridgeInstallResult();
        if (shizukuRefresh != null) shizukuRefresh.run(); // back from Shizuku or Settings with the guide open
        syncBridgeFlag();
        islandDemo(); // the reopened floating window of a camera-island demo
        syncing = true;
        try {
            bootSwitch.setChecked(BootRecovery.active(this));
            powerSwitch.setChecked(BarService.power(this));
            overlaySwitch.setChecked(BarService.overlayMode(this));
            miniSwitch.setChecked(MiniWindow.on(this));
            rot180Switch.setChecked(BarService.rotation180(this));
            cutoutSwitch.setChecked(Tweaks.cutoutActive(this));
            miniSettingsRow.setVisibility(MiniWindow.on(this) ? android.view.View.VISIBLE : android.view.View.GONE);
            if (installerAdsSwitch != null && installerAdsSwitch.isEnabled()) // changed from a computer meanwhile
                installerAdsSwitch.setChecked(Tweaks.packageFrozen(this, Tweaks.INSTALLER_PAGE));
        } finally { syncing = false; }
        syncAlertSwitches();
        // Overlay mode: nothing restarts the service after a kill; opening this screen does.
        if (BarService.overlayMode(this) && !BarService.serviceRunning() && Settings.canDrawOverlays(this))
            startService(new Intent(this, BarService.class));
        BarService.releaseOrphanedPowerKeys(this);
        showTuning();
        BarService.refreshConfiguration(); refresh(); applyRecentVisibility();
        status.postDelayed(this::refresh, 300);
        updateAreaPreview();
        if (waitingAutoStart) status.post(this::askAutoStartConfirmed);
        else if (waitingRelatedStart) status.post(this::askRelatedStartConfirmed);
        if (recentBeforeLock != null) status.post(this::askRecentLocked);
        if (waitingAccessibility && BarService.granted(this)) { waitingAccessibility = false; begin(); }
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        status.removeCallbacks(firstPrompts);
        status.postDelayed(firstPrompts, FIRST_PROMPT_DELAY);
    }

    /**
     * Device (2026-11-29): the unlock-time device-log prompt came up right after the background prompt and closed it.
     * So the first-run prompts wait a moment and run only while this screen still has focus (no other prompt on top);
     * the next resume tries again.
     */
    private static final long FIRST_PROMPT_DELAY = 1000;
    private final Runnable firstPrompts = () -> {
        if (isFinishing() || !hasWindowFocus() || BarService.approvalShowing()) return;
        if (!requestFirstSetup() && !requestFirstBackground()) requestFirstAlerts();
    };

    private static final String GITHUB = "https://github.com/JngVedere/OPD2515_CST";
    /** The setup chooser was shown since this screen last came to the front (reset in onStop). */
    private boolean setupShown;

    /**
     * Until the ADB grants exist (WRITE_SECURE_SETTINGS missing), the choice of setup method every time this screen comes
     * back to the front (user request: it must not vanish after closing and reopening the app). Not over another of
     * this screen's dialogs (firstPrompts needs the window focus).
     */
    private boolean requestFirstSetup() {
        if (setupShown || BootRecovery.permitted(this)) return false;
        setupShown = true;
        setupMethods();
        return true;
    }

    /** Shizuku / PC (adb) / 수동: three rounded tiles in one row; each opens its own instructions. */
    private void setupMethods() {
        // A plain Dialog holding only this panel (no AlertDialog title/button areas with their own spacing), so the gap
        // around the tiles is the same 24dp on the left, right and bottom (user request).
        android.content.Context ui = this;
        LinearLayout panel = new LinearLayout(ui);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(24), dp(24), dp(24));
        TextView heading = phrase(new TextView(ui));
        heading.setText("설치 방법 선택"); heading.setTextSize(22);
        heading.setTextColor(night ? 0xFFF2F2F2 : 0xFF1C1C1E);
        heading.setPadding(0, 0, 0, dp(12));
        panel.addView(heading);
        block(panel, "최초 설정이 있어야 앱을 사용할 수 있습니다.", false);
        LinearLayout row = new LinearLayout(ui);
        panel.addView(row, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        // No 나중에, and a touch outside keeps it open (user request); Back still closes it.
        android.app.Dialog dialog = new android.app.Dialog(ui);
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE);
        dialog.setContentView(panel);
        dialog.setCanceledOnTouchOutside(false);
        chooserOpen = true;
        dialog.setOnDismissListener(d -> chooserOpen = false);
        String[] labels = {"Shizuku", "PC (adb)", "수동"};
        // Shizuku shows its own app icon once installed; before that (and for the others) a drawn outline icon.
        android.graphics.drawable.Drawable shizukuIcon = null;
        try { shizukuIcon = getPackageManager().getApplicationIcon(ShizukuSetup.PACKAGE); }
        catch (PackageManager.NameNotFoundException notInstalled) { }
        String[] icons = {"ic_setup_shizuku", "ic_setup_pc", "ic_setup_docs"};
        Runnable[] actions = {
            () -> shizukuGuide(true),
            () -> setupLink("PC (adb) 설정", "ADB 원클릭 설정", GITHUB + "#" + Uri.encode("6-adb-원클릭-설정")),
            () -> setupLink("수동 설정", "수동 설정 가이드", GITHUB + "/blob/main/HOW%20TO%20SETUP(MANUAL).md")};
        for (int i = 0; i < labels.length; i++) {
            TextView tile = phrase(new TextView(ui));
            tile.setText(labels[i]); tile.setTextSize(16); tile.setTextColor(accent);
            tile.setTypeface(null, android.graphics.Typeface.BOLD);
            tile.setGravity(android.view.Gravity.CENTER);
            android.graphics.drawable.Drawable icon = i == 0 && shizukuIcon != null ? shizukuIcon
                : getDrawable(getResources().getIdentifier(icons[i], "drawable", getPackageName()));
            if (icon != null) {
                if (i != 0 || shizukuIcon == null) { icon = icon.mutate(); icon.setTint(accent); }
                icon.setBounds(0, 0, dp(36), dp(36));
                tile.setCompoundDrawables(null, icon, null, null);
                tile.setCompoundDrawablePadding(dp(8));
            }
            android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
            fill.setCornerRadius(SETUP_RADIUS * getResources().getDisplayMetrics().density);
            fill.setColor((accent & 0x00FFFFFF) | 0x26000000); // accent at 15%
            tile.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x40000000), fill, null));
            Runnable action = actions[i];
            tile.setOnClickListener(v -> { dialog.dismiss(); action.run(); });
            tile.setPadding(dp(4), dp(18), dp(4), dp(14));
            // Each tile in a frame, so Shizuku can carry the 추천 badge in its top-right corner (user request).
            android.widget.FrameLayout frame = new android.widget.FrameLayout(ui);
            frame.addView(tile, new android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
            if (i == 0) {
                TextView badge = phrase(new TextView(ui));
                badge.setText("추천"); badge.setTextSize(11); badge.setTextColor(0xFFFFFFFF);
                badge.setTypeface(null, android.graphics.Typeface.BOLD);
                badge.setPadding(dp(7), dp(2), dp(7), dp(2));
                android.graphics.drawable.GradientDrawable pill = new android.graphics.drawable.GradientDrawable();
                pill.setCornerRadius(dp(10)); pill.setColor(accent);
                badge.setBackground(pill);
                android.widget.FrameLayout.LayoutParams corner = new android.widget.FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, android.view.Gravity.TOP | android.view.Gravity.END);
                corner.topMargin = dp(6); corner.rightMargin = dp(6);
                frame.addView(badge, corner);
            }
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1);
            params.leftMargin = i == 0 ? 0 : dp(6); params.rightMargin = i == labels.length - 1 ? 0 : dp(6);
            row.addView(frame, params);
        }
        dialog.show();
        // The dialog's own panel: same corner radius as the tiles (user request), and a little narrower.
        android.view.Window window = dialog.getWindow();
        if (window != null) {
            android.graphics.drawable.GradientDrawable outer = new android.graphics.drawable.GradientDrawable();
            outer.setCornerRadius(SETUP_RADIUS * getResources().getDisplayMetrics().density);
            outer.setColor(cardColor); // the app's card white (dark gray at night)
            window.setBackgroundDrawable(outer);
            int width = getResources().getDisplayMetrics().widthPixels;
            window.setLayout(Math.min(dp(440), width - dp(48)), ViewGroup.LayoutParams.WRAP_CONTENT);
        }
    }

    /** Corner radius (dp) shared by the 설치 방법 선택 panel and its tiles. */
    private static final int SETUP_RADIUS = 24;

    /** PC (adb) and 수동: the GitHub page with the steps, to be followed as written there. */
    private void setupLink(String title, String page, String url) {
        LinearLayout panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setPadding(dp(24), dp(8), dp(24), 0);
        block(panel, "아래 링크의 '" + page + "' 방법대로 설정을 진행해주세요.", false);
        TextView link = phrase(new TextView(this));
        link.setText(url); link.setTextSize(14); link.setTextColor(accent);
        link.setPaintFlags(link.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        link.setOnClickListener(v -> openLink(url));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.bottomMargin = dp(12);
        panel.addView(link, params);
        // Like the Shizuku guide: only its buttons close it, not a touch outside or Back (user request).
        new AlertDialog.Builder(this).setTitle(title).setView(panel).setCancelable(false)
            .setPositiveButton("링크 열기", (d, w) -> openLink(url))
            .setNeutralButton("다른 방법", (d, w) -> setupMethods())
            .setNegativeButton("닫기", null).show();
    }

    private void openLink(String url) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); }
        catch (ActivityNotFoundException noBrowser) { Toast.makeText(this, "링크를 열 수 없습니다.", Toast.LENGTH_SHORT).show(); }
    }

    /** The saved alert choices are available again when their system permissions are enabled. */
    private void syncAlertSwitches() {
        boolean notify = getSystemService(NotificationManager.class).areNotificationsEnabled();
        setSynced(logAlert, notify && Alerts.wanted(this, Alerts.LOG));
        setSynced(accessibilityAlert, notify && Alerts.wanted(this, Alerts.ACCESSIBILITY));
        setSynced(updateAlert, notify && Alerts.wanted(this, Alerts.UPDATE));
        setSynced(islandAlert, notify && Alerts.wanted(this, Alerts.ISLAND) && Alerts.islandAllowed(this));
    }

    @Override public void onStart() {
        super.onStart();
        if (shellPanel != null) shellPanel.start();
        if (currentPage == ADVANCED && hiddenOptionsPanel != null) hiddenOptionsPanel.refresh();
        IntentFilter filter = new IntentFilter(BarService.STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) registerReceiver(serviceState, filter, RECEIVER_NOT_EXPORTED);
        else registerReceiver(serviceState, filter);
        getContentResolver().registerContentObserver(Settings.Secure.getUriFor(GESTURE_BAR), false, gestureBar);
        getContentResolver().registerContentObserver(Settings.System.getUriFor(TASKBAR), false, gestureBar);
        getContentResolver().registerContentObserver(Settings.Secure.getUriFor(BarGesture.NAV_KEY), false, gestureBar);
        getContentResolver().registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES), false, gestureBar);
        getContentResolver().registerContentObserver(Settings.Secure.getUriFor(Settings.Secure.ACCESSIBILITY_ENABLED), false, gestureBar);
    }

    @Override public void onStop() {
        if (shellPanel != null) shellPanel.stop();
        setupShown = false; // back to the front later: the setup chooser may come again (requestFirstSetup)
        getContentResolver().unregisterContentObserver(gestureBar);
        unregisterReceiver(serviceState);
        super.onStop();
    }

    @Override public void onPause() {
        status.removeCallbacks(bridgeInstallResult);
        pausedSinceGrantRequest = true; // Shizuku's permission prompt (an activity) came up
        areaPreviewResumed = false;
        BarService.showPreview(false);
        super.onPause();
    }
}
