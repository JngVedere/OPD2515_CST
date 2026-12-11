package dev.padhelper.fastcts;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Embedded panel for the optional '고급 설정' bottom-nav tab.
 * Organizes ColorOS 17 hidden layout/launcher/display/gesture/battery options by menu so the user
 * can test them directly on the device and restore all modified settings in one tap.
 */
final class HiddenOptionsPanel {
    private static final String OPD_WARN = "⚠ 오포 패드 미니에서 정상적으로 동작하지 않을 수 있습니다";

    private final Activity activity;
    final LinearLayout view;
    private final ExecutorService io = Executors.newSingleThreadExecutor(task -> {
        Thread t = new Thread(task, "HiddenOptionsIO");
        t.setDaemon(true);
        return t;
    });

    private final List<Runnable> refreshers = new ArrayList<>();
    private final List<Runnable> shellRefreshers = new ArrayList<>();
    private final Map<String, String> settingLabels = new LinkedHashMap<>();
    private Map<String, String> shellStates = Collections.emptyMap();
    private final int secondary, cardColor, chipColor, accentColor, dangerColor;
    private final android.content.res.ColorStateList primary;
    private final boolean night;
    private final TextView statusText, restoreButton;
    private boolean syncing;

    HiddenOptionsPanel(Activity activity) {
        this.activity = activity;
        android.content.res.TypedArray colors = activity.obtainStyledAttributes(
            new int[]{android.R.attr.textColorSecondary, android.R.attr.textColorPrimary});
        secondary = colors.getColor(0, 0xFF808080);
        primary = colors.getColorStateList(1);
        colors.recycle();

        night = (activity.getResources().getConfiguration().uiMode & android.content.res.Configuration.UI_MODE_NIGHT_MASK)
            == android.content.res.Configuration.UI_MODE_NIGHT_YES;
        cardColor = night ? 0xFF1C1C1E : 0xFFFFFFFF;
        chipColor = night ? 0xFF2C2C2E : 0xFFE9ECF0;
        accentColor = night ? 0xFF5EA8FF : 0xFF1E6CF6;
        dangerColor = night ? 0xFFFF6B6B : 0xFFD32F2F;

        view = new LinearLayout(activity);
        view.setOrientation(LinearLayout.VERTICAL);

        // Status & Restore banner card
        LinearLayout statusCard = card(view);
        LinearLayout topRow = new LinearLayout(activity);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        statusText = label("", 14, primary);
        topRow.addView(statusText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        restoreButton = new TextView(activity);
        restoreButton.setTextSize(13);
        restoreButton.setTextColor(dangerColor);
        restoreButton.setTypeface(null, Typeface.BOLD);
        restoreButton.setPadding(dp(12), dp(6), dp(12), dp(6));
        restoreButton.setBackground(round(chipColor, dp(14)));
        restoreButton.setOnClickListener(v -> confirmRestoreAll());
        topRow.addView(restoreButton);
        statusCard.addView(topRow);

        TextView guide = label(
            "ColorOS 17 숨은 상세 옵션입니다.\n"
            + "· [보안 설정] 표시는 Shizuku 없이 적용되며, [Shizuku] 표시는 Shizuku 연동이 필요합니다.\n"
            + "· 처음 바꾼 원래 값은 자동 백업되어 '원복'에서 항목별로 골라 되돌릴 수 있습니다.",
            13, secondary);
        guide.setPadding(0, dp(6), 0, 0);
        statusCard.addView(guide);

        // 5 Category menus
        buildLayoutMenu(view);
        buildLauncherMenu(view);
        buildDisplayMenu(view);
        buildGestureStatusMenu(view);
        buildBatteryAudioPrivacyMenu(view);
    }

    void refresh() {
        boolean secure = HiddenOptions.hasSecureWrite(activity);
        boolean shizuku = ShizukuSetup.granted();
        statusText.setText("보안 설정 쓰기: " + (secure ? "허용됨" : "미허용")
            + "   |   Shizuku: " + (shizuku ? "연결됨" : "미연결"));
        int backedUp = HiddenOptions.backupCount(activity);
        restoreButton.setText(backedUp > 0 ? "원복 (" + backedUp + ")" : "원복");
        syncing = true;
        try {
            for (Runnable r : refreshers) r.run();
            for (Runnable r : shellRefreshers) r.run();
        } finally {
            syncing = false;
        }
        refreshShellStates();
    }

    void destroy() {
        io.shutdownNow();
    }

    private void refreshShellStates() {
        io.execute(() -> {
            Map<String, String> live = HiddenOptions.queryShellStates(activity);
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                shellStates = live;
                for (Runnable r : shellRefreshers) r.run();
            });
        });
    }

    // --- 1. 레이아웃 · 창 관리 ----------------------------------------------------------------------------------------

    private void buildLayoutMenu(LinearLayout parent) {
        LinearLayout body = menuCard(parent, "1. 레이아웃 · 창 관리", "레터박스 · 멀티윈도우 · 화면 회전 · 블러", false);

        shellChoices(body, "레터박스 좌우 더블탭 이동 [Shizuku]",
            "세로 고정 앱 양옆 여백을 더블탭해 창을 좌·중·우로 옮깁니다.",
            "horiz_reach",
            new String[]{"켜기", "끄기"},
            new String[]{"true", "false"},
            new String[][]{
                {"wm", "set-letterbox-style", "--isHorizontalReachabilityEnabled", "true"},
                {"wm", "set-letterbox-style", "--isHorizontalReachabilityEnabled", "false"}
            });

        shellChoices(body, "레터박스 상하 더블탭 이동 [Shizuku]",
            "상하 여백을 더블탭해 세로 위치를 옮깁니다.",
            "vert_reach",
            new String[]{"켜기", "끄기"},
            new String[]{"true", "false"},
            new String[][]{
                {"wm", "set-letterbox-style", "--isVerticalReachabilityEnabled", "true"},
                {"wm", "set-letterbox-style", "--isVerticalReachabilityEnabled", "false"}
            });

        shellChoices(body, "앱별 화면 비율 설정 UI 잠금 해제 [Shizuku]",
            "앱 정보에서 전체화면/16:9/4:3 비율 설정 노출을 허용합니다.",
            "aspect_ui",
            new String[]{"해제(켜기)", "기본(끄기)"},
            new String[]{"true", "false"},
            new String[][]{
                {"wm", "set-letterbox-style", "--isUserAppAspectRatioSettingsEnabled", "true",
                    "--isUserAppAspectRatioFullscreenEnabled", "true"},
                {"wm", "set-letterbox-style", "--isUserAppAspectRatioSettingsEnabled", "false",
                    "--isUserAppAspectRatioFullscreenEnabled", "false"}
            });

        shellChoices(body, "레터박스 배경 스타일 [Shizuku]",
            "세로 앱 양옆의 검은 띠를 배경 블러나 앱 배경색으로 바꿉니다.",
            "lb_bg",
            new String[]{"검정 단색", "배경 블러", "앱 배경색"},
            new String[]{"solid_color", "wallpaper", "app_color_background"},
            new String[][]{
                {"wm", "set-letterbox-style", "--backgroundType", "solid_color"},
                {"wm", "set-letterbox-style", "--backgroundType", "wallpaper", "--wallpaperBlurRadius", "100"},
                {"wm", "set-letterbox-style", "--backgroundType", "app_color_background"}
            });

        shellChoices(body, "레터박스 둥근 모서리 [Shizuku]",
            "레터박스 앱 창 모서리 곡률(px)을 바꿉니다.",
            "lb_corner",
            new String[]{"0 (직각)", "32", "48"},
            new String[]{"0", "32", "48"},
            new String[][]{
                {"wm", "set-letterbox-style", "--cornerRadius", "0"},
                {"wm", "set-letterbox-style", "--cornerRadius", "32"},
                {"wm", "set-letterbox-style", "--cornerRadius", "48"}
            });

        actionRow(body, "레터박스 설정만 초기화 [Shizuku]", "wm reset-letterbox-style 실행",
            () -> runBg(() -> HiddenOptions.runShell("레터박스 설정을 초기화했습니다.", "wm", "reset-letterbox-style")));

        shellChoices(body, "앱 요청 화면 방향 무시 [Shizuku]",
            "세로 고정 앱이 화면을 강제로 돌리는 요청을 무시할지 정합니다.",
            "ignore_orient",
            new String[]{"무시 켜기", "무시 끄기", "기본값"},
            new String[]{"true", "false", null},
            new String[][]{
                {"wm", "set-ignore-orientation-request", "-d", "0", "true"},
                {"wm", "set-ignore-orientation-request", "-d", "0", "false"},
                {"wm", "set-ignore-orientation-request", "-d", "0", "reset"}
            });

        shellChoices(body, "시스템 전역 블러 끄기 [Shizuku]",
            "WindowManager 수준의 실시간 블러 효과를 일괄 제어합니다.",
            "disable_blur",
            new String[]{"블러 끄기", "기본(켜짐)"},
            new String[]{"true", "false"},
            new String[][]{
                {"wm", "disable-blur", "true"},
                {"wm", "disable-blur", "false"}
            });

        settingToggle(body, "AOSP 자유창 지원 [보안 설정]", "enable_freeform_support",
            HiddenOptions.Table.GLOBAL, "enable_freeform_support", "1", "0", false);
        settingToggle(body, "모든 앱 강제 크기 조절 [보안 설정]", "force_resizable_activities",
            HiddenOptions.Table.GLOBAL, "force_resizable_activities", "1", "0", false);
        settingToggle(body, "리사이즈 미지원 앱 멀티윈도우 허용 [보안 설정]", "enable_non_resizable_multi_window",
            HiddenOptions.Table.GLOBAL, "enable_non_resizable_multi_window", "1", "0", false);
        settingToggle(body, "외부 모니터 강제 데스크톱 모드 [보안 설정]", "force_desktop_mode_on_external_displays",
            HiddenOptions.Table.GLOBAL, "force_desktop_mode_on_external_displays", "1", "0", false, true);
        settingToggle(body, "ColorOS 분할/자유창 리사이즈 허용 [보안 설정]", "allow_resizeable_screen",
            HiddenOptions.Table.SECURE, "allow_resizeable_screen", "1", "0", true);
        settingToggle(body, "게임 중 플로팅 창 자동 축소 [Shizuku]", "setting_zoomwindow_game_shrink",
            HiddenOptions.Table.SYSTEM, "setting_zoomwindow_game_shrink", "1", "0", false);

        // Risky freeform display mode with confirmation dialog
        LinearLayout box = optionBox(body);
        box.addView(label("내장 화면 기본 창 모드 [Shizuku · 주의]", 15, primary));
        box.addView(label("자유창(5)은 모든 앱을 창 모드로 엽니다. 화면이 어색하면 '전체화면(기본)'으로 바로 복구하세요.", 12, secondary));
        box.addView(warningLabel());
        LinearLayout row = buttonRow(box);
        TextView fullChip = chipButton("전체화면 (기본)", () ->
            runBg(() -> {
                HiddenOptions.Outcome out = HiddenOptions.runShell("전체화면(1)으로 복구했습니다.", "wm", "set-display-windowing-mode", "-d", "0", "1");
                if (out.ok()) HiddenOptions.rememberShellState(activity, "windowing_mode", "1");
                return out;
            }));
        TextView freeChip = chipButton("자유창 (실험)", () -> new AlertDialog.Builder(activity)
            .setTitle("내장 화면 자유창 모드")
            .setMessage("모든 앱이 창 모드로 열리며 일부 앱 레이아웃이 어색할 수 있습니다. 문제가 생기면 '전체화면 (기본)'으로 바로 복구하세요.")
            .setPositiveButton("적용", (d, w) ->
                runBg(() -> {
                    HiddenOptions.Outcome out = HiddenOptions.runShell("자유창 모드(5)를 적용했습니다.", "wm", "set-display-windowing-mode", "-d", "0", "5");
                    if (out.ok()) HiddenOptions.rememberShellState(activity, "windowing_mode", "5");
                    return out;
                }))
            .setNegativeButton("취소", null)
            .show());
        row.addView(fullChip);
        row.addView(freeChip);
        shellRefreshers.add(() -> {
            String cur = shellStates.get("windowing_mode");
            styleChip(fullChip, "1".equals(cur));
            styleChip(freeChip, "5".equals(cur));
        });

        subHeading(body, "레이아웃 · 멀티창 설정 바로가기");
        activityButton(body, "분할 화면 상세 설정", "SplitScreenSettingActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$SplitScreenSettingActivity");
        activityButton(body, "드래그 앤 드롭(멀티창) 설정", "OplusViewDrageSettingsActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$OplusViewDrageSettingsActivity");
        activityButton(body, "특수 기능 (플로팅 창·사이드바·분할)", "SpecialFeatureActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$SpecialFeatureActivity");
    }

    // --- 2. 홈 화면 · 런처 · 태스크바 --------------------------------------------------------------------------------

    private void buildLauncherMenu(LinearLayout parent) {
        LinearLayout body = menuCard(parent, "2. 홈 화면 · 런처 · 태스크바", "앱 실행 속도 · 최근 앱 RAM · 태스크바 버튼", false);

        settingChoices(body, "앱 실행 애니메이션 속도 [보안 설정]",
            "setting_app_startup_anim_speed (실시간 즉시 반영)",
            HiddenOptions.Table.SECURE, "setting_app_startup_anim_speed",
            new String[]{"빠름 (0)", "부드러움 (1)", "기본값"},
            new String[]{"0", "1", null});

        settingToggle(body, "최근 앱 하단 RAM 정보 표시 [보안 설정]", "allow_memory_info_display",
            HiddenOptions.Table.SECURE, "allow_memory_info_display", "1", "0", false);
        settingToggle(body, "홈 화면 배경 블러 [보안 설정]", "is_desktop_wallpaper_blur_enable",
            HiddenOptions.Table.SECURE, "is_desktop_wallpaper_blur_enable", "1", "0", false);
        settingToggle(body, "서랍 모드 새 앱 홈 자동 추가 [보안 설정]", "is_add_app_to_workspace_for_drawer_mode",
            HiddenOptions.Table.GLOBAL, "is_add_app_to_workspace_for_drawer_mode", "1", "0", false);
        settingToggle(body, "홈 위젯 여백 제거 허용 [보안 설정]", "launcher_support_card_no_padding",
            HiddenOptions.Table.GLOBAL, "launcher_support_card_no_padding", "1", "0", true);

        settingToggle(body, "하단 태스크바 활성화 [Shizuku]", "enable_launcher_taskbar",
            HiddenOptions.Table.SYSTEM, "enable_launcher_taskbar", "1", "0", true);
        settingToggle(body, "태스크바: 전체 앱 서랍 버튼 [Shizuku]", "enable_launcher_tools_allapps_entry",
            HiddenOptions.Table.SYSTEM, "enable_launcher_tools_allapps_entry", "1", "0", false);
        settingToggle(body, "태스크바: 파일 관리자 버튼 [Shizuku]", "enable_launcher_tools_filemanager_entry",
            HiddenOptions.Table.SYSTEM, "enable_launcher_tools_filemanager_entry", "1", "0", false);
        settingToggle(body, "태스크바: 전역 검색 버튼 [Shizuku]", "enable_launcher_tools_globalsearch_entry",
            HiddenOptions.Table.SYSTEM, "enable_launcher_tools_globalsearch_entry", "1", "0", true);
        settingToggle(body, "태스크바: Breeno 버튼 [Shizuku]", "enable_launcher_tools_breeno_entry",
            HiddenOptions.Table.SYSTEM, "enable_launcher_tools_breeno_entry", "1", "0", false);
        settingToggle(body, "독 확장 영역 [Shizuku]", "enable_launcher_expand_area",
            HiddenOptions.Table.SYSTEM, "enable_launcher_expand_area", "1", "0", false);

        subHeading(body, "숨은 런처 바로가기");
        activityButton(body, "최근 앱 스타일 · 잠금 앱 관리", "LockSettingActivity",
            "com.android.launcher", "com.oplus.quickstep.locksetting.ui.LockSettingActivity");
    }

    // --- 3. 디스플레이 · 다크모드 · 블러 · 색감 -----------------------------------------------------------------------

    private void buildDisplayMenu(LinearLayout parent) {
        LinearLayout body = menuCard(parent, "3. 디스플레이 · 다크모드 · 블러 · 색감", "하드웨어 화이트 포인트 · 다크모드 휘도 · 흑백 · 주사율", false);

        buildWhitePointControl(body);

        settingChoices(body, "다크모드 배경 최대 휘도 [보안 설정]",
            "DarkMode_BackgroundMaxL (0.0 순수 블랙 ~ 20.0 부드러운 회색)",
            HiddenOptions.Table.GLOBAL, "DarkMode_BackgroundMaxL",
            new String[]{"0.0 (순수블랙)", "8.0 (중간)", "15.0", "20.0 (부드러움)"},
            new String[]{"0.0", "8.0", "15.0", "20.0"});

        settingChoices(body, "다크모드 텍스트 최소 휘도 [보안 설정]",
            "DarkMode_ForegroundMinL (야간 흰 글자 눈부심 완화)",
            HiddenOptions.Table.GLOBAL, "DarkMode_ForegroundMinL",
            new String[]{"100 (기본)", "88 (완화)", "80 (저휘도)"},
            new String[]{"100.0", "88.0", "80.0"});

        settingToggle(body, "유리 질감 머티리얼 블러 [Shizuku]", "system_material_blur_enable",
            HiddenOptions.Table.SYSTEM, "system_material_blur_enable", "1", "0", true);
        settingToggle(body, "유리 카드 테두리 스트로크 [Shizuku]", "system_material_stroke_enable",
            HiddenOptions.Table.SYSTEM, "system_material_stroke_enable", "1", "0", true);
        settingToggle(body, "화면 전환 애니메이션 블러 [Shizuku]", "animationBlurrySwitch",
            HiddenOptions.Table.SYSTEM, "animationBlurrySwitch", "1", "0", true);

        shellChoices(body, "전역 화면 채도 (흑백 독서 모드) [Shizuku]",
            "cmd color_display set-saturation (0%=완전 흑백, 100%=기본)",
            "saturation",
            new String[]{"100% (기본)", "70%", "30%", "0% (흑백)"},
            new String[]{"100", "70", "30", "0"},
            new String[][]{
                {"cmd", "color_display", "set-saturation", "100"},
                {"cmd", "color_display", "set-saturation", "70"},
                {"cmd", "color_display", "set-saturation", "30"},
                {"cmd", "color_display", "set-saturation", "0"}
            });

        shellChoices(body, "HDR 자동 전환 비활성화 [Shizuku]",
            "유튜브/영상 앱 HDR 전환 시 밝기 급변이나 색 틀어짐을 막습니다.",
            "hdr_disabled",
            new String[]{"HDR 끄기", "HDR 복구"},
            new String[]{"1", "0"},
            new String[][]{
                {"cmd", "display", "set-user-disabled-hdr-types", "1", "2", "3", "4"},
                {"cmd", "display", "set-user-disabled-hdr-types"}
            });

        settingToggle(body, "싱글 펄스 눈 보호 디밍 [보안 설정]", "display_single_pulse_eyeprotection_switch",
            HiddenOptions.Table.SECURE, "display_single_pulse_eyeprotection_switch", "1", "0", true);
        settingToggle(body, "돌비/HDR 밝기 부스트 [보안 설정]", "oplus_customize_dolby_enhance_brightness",
            HiddenOptions.Table.SECURE, "oplus_customize_dolby_enhance_brightness", "1", "0", false, true);
        settingToggle(body, "강제 60Hz 고정 [보안 설정]", "sys_force_60Hz",
            HiddenOptions.Table.SECURE, "sys_force_60Hz", "1", "0", false);
        settingToggle(body, "ADFR 가변 주사율 OTI 비활성화 [보안 설정]", "settings_shutdown_adfr_oti",
            HiddenOptions.Table.SECURE, "settings_shutdown_adfr_oti", "1", "0", false);

        subHeading(body, "숨은 디스플레이 UI 바로가기");
        activityButton(body, "다크모드 상세 설정", "DarkModeSettingsActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$DarkModeSettingsActivity");
        activityButton(body, "초고주사율 / 극한 주사율 설정", "ExtremeRefreshSettingsActivity (패널 최대 144Hz)",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$ExtremeRefreshSettingsActivity", true);
        activityButton(body, "멀미 방지 (모션 큐)", "MotionSicknessReliefSettingActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$MotionSicknessReliefSettingActivity");
        activityButton(body, "얼굴 인식 자동 회전", "SmartAutoRotateSettingsActivity",
            "com.android.settings", "com.android.settings.Settings$SmartAutoRotateSettingsActivity");
        activityButton(body, "AOSP 색상 모드", "ColorModeActivity",
            "com.android.settings", "com.android.settings.Settings$ColorModeActivity", true);
        activityButton(body, "색상 대비", "ColorContrastActivity",
            "com.android.settings", "com.android.settings.Settings$ColorContrastActivity");
        activityButton(body, "자동 밝기 설정", "AdaptiveBrightnessActivity",
            "com.android.settings", "com.android.settings.Settings$AdaptiveBrightnessActivity", true);
    }

    private void buildWhitePointControl(LinearLayout parent) {
        settingLabels.put("global:oplus_customize_reduce_white_point_key", "ColorOS 하드웨어 화이트 포인트 감소");
        settingLabels.put("global:oplus_customize_reduce_white_point_leval", "하드웨어 화이트 포인트 강도");
        LinearLayout box = optionBox(parent);
        LinearLayout head = new LinearLayout(activity);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(label("ColorOS 하드웨어 화이트 포인트 감소 [보안 설정]", 15, primary));
        TextView levelLabel = label("강도: 30% (Extra Dim과 별도 하드웨어 파이프라인)", 12, secondary);
        titles.addView(levelLabel);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(activity);
        head.addView(sw);
        box.addView(head);

        SeekBar slider = new SeekBar(activity);
        slider.setMax(90);
        slider.setPadding(0, dp(8), 0, dp(2));
        box.addView(slider, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        sw.setOnCheckedChangeListener((button, checked) -> {
            if (syncing) return;
            runBg(() -> HiddenOptions.write(activity, HiddenOptions.Table.GLOBAL,
                "oplus_customize_reduce_white_point_key", checked ? "1" : "0"));
        });

        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                levelLabel.setText("강도: " + progress + "% (값 " + HiddenOptions.clampFloat(progress / 100f, 0f, 0.90f, 2) + ")");
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) {
                String value = HiddenOptions.clampFloat(bar.getProgress() / 100f, 0f, 0.90f, 2);
                runBg(() -> HiddenOptions.write(activity, HiddenOptions.Table.GLOBAL,
                    "oplus_customize_reduce_white_point_leval", value));
            }
        });

        refreshers.add(() -> {
            boolean on = HiddenOptions.parseBool(
                HiddenOptions.read(activity, HiddenOptions.Table.GLOBAL, "oplus_customize_reduce_white_point_key"), false);
            sw.setChecked(on);
            String raw = HiddenOptions.read(activity, HiddenOptions.Table.GLOBAL, "oplus_customize_reduce_white_point_leval");
            int pct = 30;
            if (raw != null) {
                try { pct = Math.max(0, Math.min(90, Math.round(Float.parseFloat(raw) * 100f))); }
                catch (NumberFormatException ignored) { }
            }
            slider.setProgress(pct);
            levelLabel.setText("강도: " + pct + "% (값 " + HiddenOptions.clampFloat(pct / 100f, 0f, 0.90f, 2) + ")");
        });
    }

    // --- 4. 제스처 · 상태바 · 알림 · 사이드바 -------------------------------------------------------------------------

    private void buildGestureStatusMenu(LinearLayout parent) {
        LinearLayout body = menuCard(parent, "4. 제스처 · 상태바 · 알림 · 사이드바", "예측 뒤로가기 · 상태바 아이콘 · 제어센터 분리 · 맨 위로 스크롤", false);

        settingToggle(body, "서드파티 앱 예측 뒤로가기 [보안 설정]", "oplus_third_part_apps_predictive_back",
            HiddenOptions.Table.SECURE, "oplus_third_part_apps_predictive_back", "1", "0", false);
        settingToggle(body, "알림창 · 제어센터 분리형 [Shizuku]", "separate_noti_and_qs_enable (true/false)",
            HiddenOptions.Table.SYSTEM, "separate_noti_and_qs_enable", "true", "false", false);
        settingToggle(body, "알림 아이콘 앱 원본 색상 표시 [Shizuku]", "oplus_smallicon_use_app_icon",
            HiddenOptions.Table.SYSTEM, "oplus_smallicon_use_app_icon", "1", "0", false, true);

        buildIconBlacklistRow(body);

        shellChoices(body, "투명 내비게이션 바 오버레이 [Shizuku]",
            "com.android.internal.systemui.navbar.transparent RRO",
            "nav_transparent",
            new String[]{"켜기", "끄기(기본)"},
            new String[]{"1", "0"},
            new String[][]{
                {"cmd", "overlay", "enable", "com.android.internal.systemui.navbar.transparent"},
                {"cmd", "overlay", "disable", "com.android.internal.systemui.navbar.transparent"}
            });

        settingToggle(body, "하단 제스처 바 숨김 [보안 설정]", "hide_gesture_bar_enable",
            HiddenOptions.Table.SECURE, "hide_gesture_bar_enable", "1", "0", false);
        settingToggle(body, "가장자리 제스처 오터치 폭 축소 [보안 설정]", "oplus_gesture_region_reduce_enable",
            HiddenOptions.Table.SECURE, "oplus_gesture_region_reduce_enable", "1", "0", false);
        settingToggle(body, "세 손가락 좌우 앱 전환 [Shizuku]", "oplus_customize_three_fingers_switch_app",
            HiddenOptions.Table.SYSTEM, "oplus_customize_three_fingers_switch_app", "1", "0", false, true);
        settingToggle(body, "알림 빠른 답장 플로팅 창 [보안 설정]", "small_reply_settings",
            HiddenOptions.Table.SECURE, "small_reply_settings", "1", "0", false);
        settingToggle(body, "전체화면 탄막 알림 [보안 설정]", "barrage_switch",
            HiddenOptions.Table.SECURE, "barrage_switch", "1", "0", false);
        settingToggle(body, "전면 카메라 엿보기 방지 [보안 설정]", "smart_anti_voyeur_enable",
            HiddenOptions.Table.SECURE, "smart_anti_voyeur_enable", "1", "0", false, true);
        settingToggle(body, "유체 클라우드 애니메이션 끄기 [보안 설정]", "media_fluid_disable_anim",
            HiddenOptions.Table.GLOBAL, "media_fluid_disable_anim", "1", "0", false);
        settingToggle(body, "상태바 실시간 네트워크 속도 [Shizuku]", "show_network_speed",
            HiddenOptions.Table.SYSTEM, "show_network_speed", "1", "0", true);

        subHeading(body, "상단바 터치 맨 위로 스크롤 (재부팅 1회 필요)");
        settingToggle(body, "상단바 터치 맨 위로 스크롤 활성화 [Shizuku]", "oplus_customize_double_click_to_top_effect",
            HiddenOptions.Table.SYSTEM, "oplus_customize_double_click_to_top_effect", "1", "0", false);
        settingLabels.put("system:oplus_scroll_to_top_white_list_key", "상단바 터치 맨 위로 스크롤 앱 목록");
        actionRow(body, "설치된 한국/글로벌 앱 화이트리스트에 추가 [Shizuku]",
            "카카오·네이버·에타·디시·유튜브·브라우저 등 설치된 앱을 자동 추가합니다. 적용 후 재부팅 1회가 필요합니다.",
            () -> runBg(() -> {
                List<String> installed = HiddenOptions.installedScrollTopApps(activity);
                if (installed.isEmpty()) return new HiddenOptions.Outcome(false, "추가할 대상 앱이 설치되어 있지 않습니다.");
                String cur = HiddenOptions.read(activity, HiddenOptions.Table.SYSTEM, "oplus_scroll_to_top_white_list_key");
                String merged = HiddenOptions.mergeScrollToTopList(cur, installed);
                HiddenOptions.Outcome res = HiddenOptions.write(
                    activity, HiddenOptions.Table.SYSTEM, "oplus_scroll_to_top_white_list_key", merged);
                if (!res.ok()) return res;
                return new HiddenOptions.Outcome(true, installed.size() + "개 앱을 추가했습니다. 재부팅 후 적용됩니다.");
            }));

        subHeading(body, "숨은 제스처 · 내비게이션 UI 바로가기");
        activityButton(body, "ColorOS 한 손 모드", "OneHandedActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$OneHandedActivity", true);
        activityButton(body, "AOSP 한 손 모드", "OneHandedSettingsActivity",
            "com.android.settings", "com.android.settings.Settings$OneHandedSettingsActivity", true);
        activityButton(body, "시스템 내비게이션 상세", "NavigationBarSettingsActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$NavigationBarSettingsActivity");
        activityButton(body, "AOSP 제스처 탐색 설정", "GestureNavigationSettingsActivity",
            "com.android.settings", "com.android.settings.Settings$GestureNavigationSettingsActivity");
        activityButton(body, "터치패드 제스처 튜토리얼", "TouchpadTutorialActivity",
            "com.android.systemui", "com.android.systemui.touchpad.tutorial.ui.view.TouchpadTutorialActivity", true);
    }

    private void buildIconBlacklistRow(LinearLayout parent) {
        settingLabels.put("secure:icon_blacklist", "상태바 아이콘 개별 숨김");
        LinearLayout box = optionBox(parent);
        box.addView(label("상태바 아이콘 개별 숨김 [보안 설정]", 15, primary));
        TextView currentText = label("현재: -", 12, secondary);
        box.addView(currentText);
        LinearLayout row = buttonRow(box);
        row.addView(chipButton("숨길 아이콘 선택", () -> {
            String cur = HiddenOptions.read(activity, HiddenOptions.Table.SECURE, "icon_blacklist");
            boolean[] checked = new boolean[HiddenOptions.ICON_SLOTS.length];
            for (int i = 0; i < HiddenOptions.ICON_SLOTS.length; i++) {
                checked[i] = HiddenOptions.isIconHidden(cur, HiddenOptions.ICON_SLOTS[i]);
            }
            new AlertDialog.Builder(activity)
                .setTitle("상태바에서 숨길 아이콘")
                .setMultiChoiceItems(HiddenOptions.ICON_LABELS, checked, (d, which, isChecked) -> checked[which] = isChecked)
                .setPositiveButton("적용", (d, w) -> {
                    String updated = cur;
                    for (int i = 0; i < HiddenOptions.ICON_SLOTS.length; i++) {
                        updated = HiddenOptions.toggleIconBlacklist(updated, HiddenOptions.ICON_SLOTS[i], checked[i]);
                    }
                    String finalValue = updated;
                    runBg(() -> HiddenOptions.write(activity, HiddenOptions.Table.SECURE, "icon_blacklist", finalValue));
                })
                .setNegativeButton("취소", null)
                .show();
        }));
        row.addView(chipButton("기본값 (mobile,ime)", () ->
            runBg(() -> HiddenOptions.write(activity, HiddenOptions.Table.SECURE, "icon_blacklist", "mobile,ime"))));

        refreshers.add(() -> {
            String cur = HiddenOptions.read(activity, HiddenOptions.Table.SECURE, "icon_blacklist");
            currentText.setText("현재: " + (cur == null || cur.isEmpty() ? "(없음)" : cur));
        });
    }

    // --- 5. 배터리 · 충전 · 오디오 · 프라이버시 ----------------------------------------------------------------------

    private void buildBatteryAudioPrivacyMenu(LinearLayout parent) {
        LinearLayout body = menuCard(parent, "5. 배터리 · 충전 · 오디오 · 프라이버시", "충전 상한 · 오디오 · 추천/스캔", false);

        settingChoices(body, "충전 상한선 보호 기준 [Shizuku]",
            "regular_charge_protection_open_power_level (%)",
            HiddenOptions.Table.SYSTEM, "regular_charge_protection_open_power_level",
            new String[]{"80%", "85%", "90%", "95%", "100%"},
            new String[]{"80", "85", "90", "95", "100"});

        settingToggle(body, "저발열 충전 [Shizuku]", "oplus_battery_cool_charge",
            HiddenOptions.Table.SYSTEM, "oplus_battery_cool_charge", "1", "0", false);
        settingToggle(body, "적응형 전력 모드 [보안 설정]", "power_adaptive_mode",
            HiddenOptions.Table.GLOBAL, "power_adaptive_mode", "1", "0", false);

        subHeading(body, "오디오 · 프라이버시 토글");
        settingToggle(body, "앱별 개별 볼륨 조절 [Shizuku]", "multi_app_volume_switch",
            HiddenOptions.Table.SYSTEM, "multi_app_volume_switch", "1", "0", true);
        settingToggle(body, "화면 회전에 따른 볼륨키 반전 [Shizuku]", "volume_key_adaptive",
            HiddenOptions.Table.SYSTEM, "volume_key_adaptive", "1", "0", true);
        settingToggle(body, "설정 내 맞춤형 추천 [보안 설정]", "settings_personalize_recommendations",
            HiddenOptions.Table.SECURE, "settings_personalize_recommendations", "1", "0", true);
        settingToggle(body, "APK 설치 사전 스캔 [보안 설정]", "oplus_customize_apk_prescan_switch",
            HiddenOptions.Table.GLOBAL, "oplus_customize_apk_prescan_switch", "1", "0", false);
        settingToggle(body, "미지 APK 서버 업로드 [보안 설정]", "upload_apk_enable",
            HiddenOptions.Table.GLOBAL, "upload_apk_enable", "1", "0", true);
        settingToggle(body, "광고 방어 스위치 [보안 설정]", "ad_defender_switch",
            HiddenOptions.Table.SECURE, "ad_defender_switch", "1", "0", false);

        subHeading(body, "배터리 · 오디오 · 시스템 UI 바로가기");
        activityButton(body, "배터리 · 전력 소비 관리", "PowerConsumptionActivity",
            "com.android.settings", "com.android.settings.Settings$BatterySaverSettingsActivity");
        activityButton(body, "비활성화된 앱 관리", "DisabledAppManagerActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$DisabledAppManagerActivity");
        activityButton(body, "하이퍼 모드 설정", "HyperModeSettingsActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$HyperModeSettingsActivity", true);
        activityButton(body, "전원 메뉴 설정", "PowerMenuSettingsActivity",
            "com.android.settings", "com.android.settings.Settings$PowerMenuSettingsActivity");
        activityButton(body, "듀얼 블루투스 이어폰", "DoubleEarphoneActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$DoubleEarphoneActivity");
        activityButton(body, "Bluetooth LE Audio 공유", "AudioSharingActivity",
            "com.android.settings", "com.android.settings.connecteddevice.audiosharing.AudioSharingActivity", true);
        activityButton(body, "Holo Audio 공간 음향", "HoloAudioMainActivity",
            "com.android.settings", "com.oplus.settings.OplusSettingsActivity$HoloAudioMainActivity", true);
        activityButton(body, "OReality 음향 효과", "OrealityToSoundEffectsActivity",
            "com.android.settings", "com.android.settings.OrealityToSoundEffectsActivity");
        activityButton(body, "광고 ID (OAID) 프라이버시", "OAIDActivity",
            "com.android.settings", "com.oplus.settings.feature.notification.oaid.OAIDActivity");
    }

    // --- Reusable UI Builders -----------------------------------------------------------------------------------------

    private LinearLayout menuCard(LinearLayout parent, String title, String subtitle, boolean expandedInitially) {
        LinearLayout container = card(parent);
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(48));

        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        TextView t = label(title, 16, primary);
        t.setTypeface(null, Typeface.BOLD);
        titles.addView(t);
        titles.addView(label(subtitle, 12, secondary));
        header.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView chevron = label("", 14, secondary);
        chevron.setPadding(dp(10), 0, 0, 0);
        header.addView(chevron);
        container.addView(header);

        LinearLayout body = new LinearLayout(activity);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(8), 0, 0);
        body.setVisibility(expandedInitially ? View.VISIBLE : View.GONE);
        container.addView(body);

        Runnable syncChevron = () -> chevron.setText(body.getVisibility() == View.VISIBLE ? "접기 ▴" : "펼치기 ▾");
        syncChevron.run();
        header.setOnClickListener(v -> {
            body.setVisibility(body.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            syncChevron.run();
        });
        return body;
    }

    private void settingToggle(LinearLayout parent, String title, String note,
            HiddenOptions.Table table, String key, String onVal, String offVal, boolean fallback) {
        settingToggle(parent, title, note, table, key, onVal, offVal, fallback, false);
    }

    private void settingToggle(LinearLayout parent, String title, String note,
            HiddenOptions.Table table, String key, String onVal, String offVal, boolean fallback, boolean warn) {
        settingLabels.put(table.cli + ":" + key, stripBadge(title));
        LinearLayout box = optionBox(parent);
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(label(title, 15, primary));
        TextView sub = label(note, 12, secondary);
        titles.addView(sub);
        if (warn) titles.addView(warningLabel());
        row.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Switch sw = new Switch(activity);
        row.addView(sw);
        box.addView(row);

        sw.setOnCheckedChangeListener((button, checked) -> {
            if (syncing) return;
            runBg(() -> HiddenOptions.write(activity, table, key, checked ? onVal : offVal));
        });

        refreshers.add(() -> {
            String cur = HiddenOptions.read(activity, table, key);
            boolean isOn = cur == null ? fallback : onVal.equalsIgnoreCase(cur.trim());
            sw.setChecked(isOn);
            sub.setText(note + "  ·  현재: " + (cur == null ? "(미설정)" : cur));
        });
    }

    private void settingChoices(LinearLayout parent, String title, String note,
            HiddenOptions.Table table, String key, String[] labels, String[] values) {
        settingLabels.put(table.cli + ":" + key, stripBadge(title));
        LinearLayout box = optionBox(parent);
        box.addView(label(title, 15, primary));
        TextView sub = label(note, 12, secondary);
        box.addView(sub);
        LinearLayout row = buttonRow(box);
        TextView[] chips = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            String val = values[i];
            chips[i] = chipButton(labels[i], () -> runBg(() -> HiddenOptions.write(activity, table, key, val)));
            row.addView(chips[i]);
        }
        refreshers.add(() -> {
            String cur = HiddenOptions.read(activity, table, key);
            sub.setText(note + "  ·  현재: " + (cur == null ? "(미설정)" : cur));
            for (int i = 0; i < values.length; i++) {
                boolean active = (values[i] == null && cur == null)
                    || (values[i] != null && cur != null && values[i].equalsIgnoreCase(cur.trim()));
                styleChip(chips[i], active);
            }
        });
    }

    private void shellChoices(LinearLayout parent, String title, String note, String stateKey,
            String[] labels, String[] matchValues, String[][] commands) {
        LinearLayout box = optionBox(parent);
        box.addView(label(title, 15, primary));
        box.addView(label(note, 12, secondary));
        LinearLayout row = buttonRow(box);
        TextView[] chips = new TextView[labels.length];
        for (int i = 0; i < labels.length; i++) {
            String labelText = labels[i];
            String matchVal = matchValues[i];
            String[] cmd = commands[i];
            chips[i] = chipButton(labelText, () ->
                runBg(() -> {
                    HiddenOptions.Outcome out = HiddenOptions.runShell(
                        stripBadge(title) + ": " + labelText, cmd);
                    if (out.ok() && "saturation".equals(stateKey) && matchVal != null) {
                        HiddenOptions.rememberShellState(activity, stateKey, matchVal);
                    }
                    return out;
                }));
            row.addView(chips[i]);
        }
        shellRefreshers.add(() -> {
            String cur = shellStates.get(stateKey);
            for (int i = 0; i < chips.length; i++) {
                boolean active = matchValues[i] != null && cur != null
                    && matchValues[i].equalsIgnoreCase(cur.trim());
                styleChip(chips[i], active);
            }
        });
    }

    private void styleChip(TextView chip, boolean active) {
        chip.setBackground(round(active ? accentColor : chipColor, dp(12)));
        chip.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        if (active) chip.setTextColor(0xFFFFFFFF);
        else chip.setTextColor(primary);
    }

    private void activityButton(LinearLayout parent, String title, String subtitle, String pkg, String cls) {
        activityButton(parent, title, subtitle, pkg, cls, false);
    }

    private void activityButton(LinearLayout parent, String title, String subtitle, String pkg, String cls, boolean warn) {
        if (!HiddenOptions.activityAvailable(activity, pkg, cls)) return;
        actionRow(parent, title, subtitle, warn, () -> {
            HiddenOptions.Outcome out = HiddenOptions.openActivity(activity, pkg, cls);
            if (!out.ok() && out.message() != null) {
                Toast.makeText(activity, out.message(), Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void actionRow(LinearLayout parent, String title, String subtitle, Runnable action) {
        actionRow(parent, title, subtitle, false, action);
    }

    private void actionRow(LinearLayout parent, String title, String subtitle, boolean warn, Runnable action) {
        LinearLayout box = optionBox(parent);
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(label(title, 15, primary));
        titles.addView(label(subtitle, 12, secondary));
        if (warn) titles.addView(warningLabel());
        row.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView arrow = label("실행 ›", 13, accentColor);
        arrow.setTypeface(null, Typeface.BOLD);
        arrow.setPadding(dp(10), 0, 0, 0);
        row.addView(arrow);
        box.addView(row);
        box.setOnClickListener(v -> action.run());
    }

    private TextView warningLabel() {
        TextView tv = label(OPD_WARN, 11, dangerColor);
        tv.setPadding(0, dp(3), 0, 0);
        return tv;
    }

    private void subHeading(LinearLayout parent, String text) {
        TextView tv = label(text, 13, accentColor);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(dp(2), dp(12), 0, dp(4));
        parent.addView(tv);
    }

    private LinearLayout card(LinearLayout parent) {
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackground(round(cardColor, dp(18)));
        box.setPadding(dp(16), dp(14), dp(16), dp(14));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        parent.addView(box, lp);
        return box;
    }

    private LinearLayout optionBox(LinearLayout parent) {
        View divider = new View(activity);
        divider.setBackgroundColor(night ? 0xFF2C2C2E : 0xFFE5E7EB);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        dlp.topMargin = dp(8);
        dlp.bottomMargin = dp(8);
        parent.addView(divider, dlp);

        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        parent.addView(box, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private LinearLayout buttonRow(LinearLayout parent) {
        LinearLayout row = new LinearLayout(activity);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);
        parent.addView(row, new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private TextView chipButton(String text, Runnable onClick) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(13);
        tv.setTextColor(primary);
        tv.setGravity(Gravity.CENTER);
        tv.setPadding(dp(10), dp(8), dp(10), dp(8));
        tv.setBackground(round(chipColor, dp(12)));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        lp.rightMargin = dp(6);
        tv.setLayoutParams(lp);
        tv.setOnClickListener(v -> onClick.run());
        return tv;
    }

    private TextView label(String text, int sp, int color) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        return tv;
    }

    private TextView label(String text, int sp, android.content.res.ColorStateList color) {
        TextView tv = new TextView(activity);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color);
        return tv;
    }

    private static String stripBadge(String title) {
        return title.replaceAll(" \\[.*]$", "");
    }

    private void confirmRestoreAll() {
        List<HiddenOptions.BackedUpSetting> backed = HiddenOptions.backedUpSettings(activity);
        if (backed.isEmpty()) {
            Toast.makeText(activity, "원복할 변경 기록이 없습니다.", Toast.LENGTH_SHORT).show();
            return;
        }
        Map<String, HiddenOptions.BackedUpSetting> byId = new HashMap<>();
        for (HiddenOptions.BackedUpSetting item : backed) byId.put(item.id(), item);

        // Order backed-up settings in the same order they appear in the menus, then any remaining keys.
        List<HiddenOptions.BackedUpSetting> ordered = new ArrayList<>();
        for (String id : settingLabels.keySet()) {
            HiddenOptions.BackedUpSetting item = byId.remove(id);
            if (item != null) ordered.add(item);
        }
        ordered.addAll(byId.values());

        int total = ordered.size();
        int dialogBg = night ? 0xFF121214 : 0xFFF1F2F4;
        LinearLayout root = new LinearLayout(activity);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackground(round(dialogBg, dp(22)));
        root.setPadding(dp(16), dp(18), dp(16), dp(16));

        // Header row: title + subtitle + toggle-all pill
        LinearLayout header = new LinearLayout(activity);
        header.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout headerTitles = new LinearLayout(activity);
        headerTitles.setOrientation(LinearLayout.VERTICAL);
        TextView titleView = label("원복할 옵션 선택", 18, primary);
        titleView.setTypeface(null, Typeface.BOLD);
        headerTitles.addView(titleView);
        headerTitles.addView(label("원복할 항목만 켜둔 뒤 실행하세요.", 12, secondary));
        header.addView(headerTitles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView toggleAllBtn = new TextView(activity);
        toggleAllBtn.setTextSize(12);
        toggleAllBtn.setTextColor(accentColor);
        toggleAllBtn.setTypeface(null, Typeface.BOLD);
        toggleAllBtn.setPadding(dp(12), dp(6), dp(12), dp(6));
        toggleAllBtn.setBackground(round(chipColor, dp(14)));
        header.addView(toggleAllBtn);
        root.addView(header);

        // Scrollable card matching HiddenOptionsPanel's card/switch style
        android.widget.ScrollView scroll = new android.widget.ScrollView(activity);
        scroll.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(content, new ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        scrollLp.topMargin = dp(4);
        scrollLp.bottomMargin = dp(12);
        root.addView(scroll, scrollLp);

        boolean[] checked = new boolean[total];
        Switch[] switches = new Switch[total];
        TextView confirmBtn = new TextView(activity);

        Runnable syncSummary = () -> {
            int selected = 0;
            for (boolean c : checked) if (c) selected++;
            toggleAllBtn.setText(selected == total ? "전체 해제" : "전체 선택");
            confirmBtn.setText(selected > 0 ? "선택 원복 (" + selected + ")" : "선택 원복");
            confirmBtn.setBackground(round(selected > 0 ? dangerColor : chipColor, dp(14)));
            if (selected > 0) confirmBtn.setTextColor(0xFFFFFFFF);
            else confirmBtn.setTextColor(secondary);
        };

        LinearLayout settingsCard = card(content);
        TextView heading = label("변경된 설정 (" + total + ")", 13, accentColor);
        heading.setTypeface(null, Typeface.BOLD);
        settingsCard.addView(heading);
        for (int i = 0; i < total; i++) {
            int idx = i;
            HiddenOptions.BackedUpSetting item = ordered.get(i);
            String title = settingLabels.getOrDefault(item.id(), item.key());
            String orig = item.original() == null ? "미설정(삭제)" : item.original();
            if (orig.length() > 36) orig = orig.substring(0, 33) + "...";
            checked[idx] = true;
            switches[idx] = restoreSwitchRow(settingsCard, title, "원래 값: " + orig, secondary, true,
                on -> { checked[idx] = on; syncSummary.run(); });
        }

        // Bottom action row: Cancel + Confirm pill buttons
        LinearLayout actions = new LinearLayout(activity);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        TextView cancelBtn = new TextView(activity);
        cancelBtn.setText("취소");
        cancelBtn.setTextSize(14);
        cancelBtn.setTextColor(primary);
        cancelBtn.setTypeface(null, Typeface.BOLD);
        cancelBtn.setGravity(Gravity.CENTER);
        cancelBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        cancelBtn.setBackground(round(chipColor, dp(14)));
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cancelLp.rightMargin = dp(8);
        actions.addView(cancelBtn, cancelLp);

        confirmBtn.setTextSize(14);
        confirmBtn.setTypeface(null, Typeface.BOLD);
        confirmBtn.setGravity(Gravity.CENTER);
        confirmBtn.setPadding(dp(12), dp(12), dp(12), dp(12));
        actions.addView(confirmBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(actions);

        syncSummary.run();

        AlertDialog dialog = new AlertDialog.Builder(activity).setView(root).create();
        cancelBtn.setOnClickListener(v -> dialog.dismiss());
        toggleAllBtn.setOnClickListener(v -> {
            boolean allChecked = true;
            for (boolean c : checked) {
                if (!c) { allChecked = false; break; }
            }
            boolean next = !allChecked;
            for (int i = 0; i < total; i++) {
                checked[i] = next;
                switches[i].setChecked(next);
            }
            syncSummary.run();
        });
        confirmBtn.setOnClickListener(v -> {
            Set<String> selSettings = new HashSet<>();
            for (int i = 0; i < total; i++) {
                if (checked[i]) selSettings.add(ordered.get(i).id());
            }
            if (selSettings.isEmpty()) {
                Toast.makeText(activity, "선택한 원복 항목이 없습니다.", Toast.LENGTH_SHORT).show();
                return;
            }
            dialog.dismiss();
            runBg(() -> HiddenOptions.restoreSelected(activity, selSettings));
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(0));
        }
    }

    private Switch restoreSwitchRow(LinearLayout parent, String title, String subtitle, int subtitleColor,
            boolean initial, java.util.function.Consumer<Boolean> onChanged) {
        LinearLayout box = optionBox(parent);
        LinearLayout row = new LinearLayout(activity);
        row.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(activity);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(label(title, 15, primary));
        titles.addView(label(subtitle, 12, subtitleColor));
        row.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Switch sw = new Switch(activity);
        sw.setChecked(initial);
        sw.setOnCheckedChangeListener((btn, isChecked) -> onChanged.accept(isChecked));
        row.addView(sw);
        box.addView(row);
        box.setOnClickListener(v -> sw.toggle());
        return sw;
    }

    private interface Task { HiddenOptions.Outcome run(); }

    private void runBg(Task task) {
        io.execute(() -> {
            HiddenOptions.Outcome out = task.run();
            activity.runOnUiThread(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (out != null && out.message() != null && !out.message().isEmpty()) {
                    Toast.makeText(activity, out.message(), Toast.LENGTH_SHORT).show();
                }
                refresh();
            });
        });
    }

    private GradientDrawable round(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }
}
