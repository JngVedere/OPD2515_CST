package dev.padhelper.fastcts;

import android.app.Activity;
import android.app.ActivityOptions;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

/**
 * 'Disable system optimization' walkthrough in a ColorOS floating window (user request), so it stays on top while the user
 * works in Settings: language → English, developer options on (build number), the option on, language back. ColorOS lists the item only with
 * the system language in English, and while it is off other apps' Shizuku access is blocked, so the user does it by hand.
 * Each step is ticked from the real state (current language; the option where the property is readable), re-read every
 * two seconds while visible. The language switch does not recreate this window (configChanges).
 */
public final class SysOptGuideActivity extends Activity {
    private static final String PREFS = "bar", ORIGINAL = "sys_opt_original_locale";
    private static final long POLL_MS = 2000; // the language change also refreshes at once (onConfigurationChanged)

    /** Opens the walkthrough as a floating window (windowing mode 100, as the camera-island test does). */
    static void open(Context context) {
        ActivityOptions options = ActivityOptions.makeBasic();
        try { org.lsposed.hiddenapibypass.HiddenApiBypass.invoke(ActivityOptions.class, options, "setLaunchWindowingMode", 100); }
        catch (Throwable unavailable) { Log.w("PadSysOpt", "floating launch unavailable: " + unavailable.getClass().getSimpleName()); }
        Intent intent = new Intent(context, SysOptGuideActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        try { context.startActivity(intent, options.toBundle()); }
        catch (RuntimeException blocked) { context.startActivity(intent); } // full screen if floating is refused
    }

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable poll = new Runnable() {
        @Override public void run() { refresh(); handler.postDelayed(this, POLL_MS); }
    };
    private Step english, developer, option, back;
    // OpdCTS's own look (SetupActivity): gray page, white rounded cards, large bold title, gray section labels.
    private boolean night;
    private int accent, secondary, strong, pageColor, cardColor;
    private static final int WARN_COLOR = 0xFFF59E0B, DONE_COLOR = 0xFF22A35A;

    /** One step: the Shizuku guide's marks (✓ done and struck through, ● to do) and a pill button on the right. */
    private final class Step {
        final TextView mark, label;
        Step(LinearLayout card, boolean divider, String text, String action, Runnable run) {
            if (divider) {
                android.view.View line = new android.view.View(SysOptGuideActivity.this);
                line.setBackgroundColor(0x33808080);
                card.addView(line, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, dp(1) / 2)));
            }
            LinearLayout row = new LinearLayout(SysOptGuideActivity.this);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setMinimumHeight(dp(56));
            row.setPadding(0, dp(8), 0, dp(8));
            mark = new TextView(SysOptGuideActivity.this);
            mark.setTextSize(18); mark.setGravity(Gravity.CENTER);
            row.addView(mark, new LinearLayout.LayoutParams(dp(28), ViewGroup.LayoutParams.WRAP_CONTENT));
            label = phrase(new TextView(SysOptGuideActivity.this));
            label.setText(text); label.setTextSize(16); label.setTextColor(strong);
            label.setPadding(dp(8), 0, dp(8), 0);
            row.addView(label, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            TextView button = phrase(new TextView(SysOptGuideActivity.this));
            button.setText(action); button.setTextSize(14); button.setTextColor(accent);
            button.setTypeface(null, android.graphics.Typeface.BOLD);
            button.setGravity(Gravity.CENTER);
            button.setPadding(dp(14), dp(8), dp(14), dp(8));
            android.graphics.drawable.GradientDrawable fill = new android.graphics.drawable.GradientDrawable();
            fill.setCornerRadius(dp(16)); fill.setColor((accent & 0x00FFFFFF) | 0x26000000); // accent at 15%
            button.setBackground(new android.graphics.drawable.RippleDrawable(
                android.content.res.ColorStateList.valueOf((accent & 0x00FFFFFF) | 0x40000000), fill, null));
            button.setOnClickListener(v -> run.run());
            row.addView(button);
            card.addView(row);
        }

        void show(boolean done) {
            mark.setText(done ? "✓" : "●");
            mark.setTextColor(done ? DONE_COLOR : WARN_COLOR);
            label.setPaintFlags(done ? label.getPaintFlags() | Paint.STRIKE_THRU_TEXT_FLAG
                : label.getPaintFlags() & ~Paint.STRIKE_THRU_TEXT_FLAG);
            label.setAlpha(done ? 0.55f : 1f);
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        alive++;
        if (getActionBar() != null) getActionBar().hide();
        night = (getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        android.content.res.TypedArray colors = obtainStyledAttributes(new int[]{android.R.attr.colorAccent, android.R.attr.textColorSecondary});
        accent = colors.getColor(0, 0xFF4A5A8E);
        secondary = colors.getColor(1, 0xFF808080);
        colors.recycle();
        strong = night ? 0xFFF2F2F2 : 0xFF1C1C1E;
        pageColor = night ? 0xFF000000 : 0xFFF1F2F4;
        cardColor = night ? 0xFF1C1C1E : 0xFFFFFFFF;
        // The language to return to: the first non-English system language seen when the walkthrough starts.
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        String current = currentLanguage();
        if (!current.startsWith("en")) prefs.edit().putString(ORIGINAL, current).apply();
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(20), dp(20), dp(20), dp(20));
        TextView title = phrase(new TextView(this));
        title.setText("Disable system optimization");
        title.setTextSize(24); title.setTypeface(null, android.graphics.Typeface.BOLD); title.setTextColor(strong);
        title.setPadding(dp(4), dp(8), 0, dp(4));
        page.addView(title);
        TextView note = phrase(new TextView(this));
        note.setText("이 창은 설정 앱 위에 떠 있습니다.\n순서대로 진행한 뒤 '완료'를 눌러주세요.");
        note.setTextSize(14); note.setTextColor(secondary); note.setLineSpacing(dp(2), 1f);
        note.setPadding(dp(4), 0, dp(4), 0);
        page.addView(note);
        TextView sectionLabel = phrase(new TextView(this));
        sectionLabel.setText("진행 순서"); sectionLabel.setTextSize(14); sectionLabel.setTextColor(secondary);
        sectionLabel.setTypeface(null, android.graphics.Typeface.BOLD);
        sectionLabel.setPadding(dp(12), dp(22), dp(12), dp(8));
        page.addView(sectionLabel);
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        android.graphics.drawable.GradientDrawable shade = new android.graphics.drawable.GradientDrawable();
        shade.setColor(cardColor); shade.setCornerRadius(dp(20));
        card.setBackground(shade);
        card.setPadding(dp(14), dp(4), dp(14), dp(4));
        page.addView(card, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        english = new Step(card, false, "시스템 언어를 English로 바꾸기", "언어 설정", this::openLanguage);
        // Device: with developer options off, Settings refuses the page by itself (no exception reaches this app), so
        // switching them on is its own step (user request): About device → Version → Build number, tapped 7 times.
        developer = new Step(card, true, "개발자 옵션 켜기: About device → Version → Build number를 7번 누르기", "빌드 번호", this::openBuildNumber);
        option = new Step(card, true, "개발자 옵션에서 'Disable system optimization' 켜기", "개발자 옵션", this::openDeveloperOptions);
        back = new Step(card, true, "시스템 언어를 원래대로 되돌리기", "언어 설정", this::openLanguage);
        // 완료: the app's main button style (rounded, card-colored on the gray page).
        Button done = phrase(new Button(this));
        done.setText("완료"); done.setAllCaps(false); done.setTextSize(16); done.setTextColor(strong);
        done.setStateListAnimator(null);
        done.setMinHeight(dp(52));
        android.graphics.drawable.GradientDrawable doneFill = new android.graphics.drawable.GradientDrawable();
        doneFill.setCornerRadius(dp(16)); doneFill.setColor(cardColor);
        done.setBackground(new android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x22808080), doneFill, null));
        done.setOnClickListener(v -> finishGuide());
        LinearLayout.LayoutParams doneParams = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        doneParams.topMargin = dp(16);
        page.addView(done, doneParams);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(pageColor);
        scroll.addView(page);
        setContentView(scroll);
        SetupActivity.darkBarIcons(getWindow(), !night);
        getWindow().getDecorView().setBackgroundColor(pageColor);
        refresh();
    }

    /** Korean wraps per character by default; phrase style keeps words together (Android 13+), as in SetupActivity. */
    private static <T extends TextView> T phrase(T view) {
        if (android.os.Build.VERSION.SDK_INT >= 33) view.setLineBreakWordStyle(android.graphics.text.LineBreakConfig.LINE_BREAK_WORD_STYLE_PHRASE);
        return view;
    }

    /** The guide window exists (SettingsHostActivity reopens its page only then). Main thread. */
    private static int alive;
    static boolean alive() { return alive > 0; }
    @Override protected void onDestroy() { alive--; handler.removeCallbacksAndMessages(null); reader.shutdownNow(); super.onDestroy(); }

    @Override public void onConfigurationChanged(Configuration config) { super.onConfigurationChanged(config); refresh(); }
    // Floating windows stay visible (and multi-resumed) beside Settings: one polling loop from start to stop.
    @Override protected void onStart() { super.onStart(); handler.removeCallbacks(poll); handler.post(poll); }
    @Override protected void onStop() { handler.removeCallbacks(poll); super.onStop(); }

    /**
     * The option's state may need a getprop through Shizuku (a binder call and a process): read off the main thread, on
     * one reused worker, never two reads at once (review: a new thread, and a Shizuku process, every poll).
     */
    private final java.util.concurrent.ExecutorService reader = java.util.concurrent.Executors.newSingleThreadExecutor();
    private boolean reading;

    private void refresh() {
        if (reading || reader.isShutdown()) return;
        reading = true;
        reader.execute(() -> {
            Boolean on = ShizukuSetup.systemOptimizationState();
            runOnUiThread(() -> { reading = false; if (!isDestroyed()) show(Boolean.TRUE.equals(on)); });
        });
    }

    private void show(boolean optionDone) {
        String current = currentLanguage(), original = getSharedPreferences(PREFS, MODE_PRIVATE).getString(ORIGINAL, "");
        boolean inEnglish = current.startsWith("en");
        english.show(inEnglish || optionDone);
        developer.show(developerOptionsOn() || optionDone);
        option.show(optionDone);
        // Back: the saved language again (or, with none saved, simply no longer English), once the option is on.
        back.show(optionDone && (original.isEmpty() ? !inEnglish : current.equals(original)));
    }

    private String currentLanguage() {
        android.os.LocaleList locales = getResources().getConfiguration().getLocales();
        return locales.isEmpty() ? "" : locales.get(0).toLanguageTag();
    }

    /**
     * Each step's Settings page opens inside this app's host task (SettingsHostActivity), replacing the previous step's
     * page there (user request: one window, not one per step), and 완료 closes it with the guide.
     */
    private boolean openSettings(Intent intent) {
        boolean opened;
        try { opened = SettingsHostActivity.open(this, intent); }
        catch (ActivityNotFoundException | SecurityException missing) { return false; }
        // Device: a full-screen task of this same app sends this floating window behind it (visible=false), so the guide
        // comes back on top once the page is up (singleTask: the same window, brought to the front).
        if (opened) handler.postDelayed(() -> { if (!isFinishing() && !isDestroyed()) open(this); }, BACK_ON_TOP_MS);
        return opened;
    }

    private static final long BACK_ON_TOP_MS = 600;

    private void openLanguage() {
        // Device (ColorOS 17 Settings): LOCALE_SETTINGS has three handlers, so Android asks which one. The globe one
        // (icon ic_settings_language) is Settings$LocalePickerActivity, the system language list: opened directly.
        if (openSettings(new Intent(Settings.ACTION_LOCALE_SETTINGS).setClassName("com.android.settings",
            "com.android.settings.Settings$LocalePickerActivity"))) return;
        if (!openSettings(new Intent(Settings.ACTION_LOCALE_SETTINGS))) // other firmware: let Android pick
            Toast.makeText(this, "언어 설정을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
    }

    private boolean developerOptionsOn() {
        return Settings.Global.getInt(getContentResolver(), Settings.Global.DEVELOPMENT_SETTINGS_ENABLED, 0) == 1;
    }

    /** About device (ColorOS DeviceInfoFragment), its Version item highlighted; Build number is inside it. */
    private void openBuildNumber() {
        Toast.makeText(this, "Version → Build number를 7번 눌러주세요.", Toast.LENGTH_LONG).show();
        if (!openSettings(new Intent(Settings.ACTION_DEVICE_INFO_SETTINGS).putExtra(":settings:fragment_args_key", "device_version_info")))
            Toast.makeText(this, "설정 → About device를 열어주세요.", Toast.LENGTH_LONG).show();
    }

    /** Settings' highlight extra jumps to the item (device: ColorOS scrolls to it once it is listed). */
    private void openDeveloperOptions() {
        if (!developerOptionsOn()) { // Settings would only refuse: the build number step comes first
            Toast.makeText(this, "개발자 옵션이 꺼져 있습니다.\n먼저 Build number를 7번 눌러 켜주세요.", Toast.LENGTH_LONG).show();
            openBuildNumber();
            return;
        }
        if (!openSettings(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)
                .putExtra(":settings:fragment_args_key", "safecenter_system_optimization")))
            Toast.makeText(this, "개발자 옵션을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
    }

    /** Back to OpdCTS, whose Shizuku guide re-reads the state when it resumes. */
    private void finishGuide() {
        // Unreadable state (no Shizuku yet, property hidden): the user's 완료 is taken as done (SetupActivity's step mark).
        // Read off the main thread (may go through Shizuku); the preference is shared, so the screen can close at once.
        SharedPreferences prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        new Thread(() -> {
            if (ShizukuSetup.systemOptimizationState() == null) prefs.edit().putBoolean(SetupActivity.SYS_OPT_CONFIRMED, true).apply();
        }, "PadSysOptDone").start();
        SettingsHostActivity.closeAll(this); // the Settings window this guide opened (user request: both windows close)
        finishAndRemoveTask();
        try {
            startActivity(new Intent(this, SetupActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT));
        } catch (RuntimeException ignored) { }
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
