package dev.padhelper.fastcts;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Resources;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.AnimatedVectorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.os.Build;
import android.os.Handler;
import android.provider.Settings;
import android.util.Log;
import android.view.Gravity;
import android.view.OrientationEventListener;
import android.view.Surface;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.LinearInterpolator;
import android.widget.ImageView;

/**
 * 180° floating rotation suggestion button while rotation lock is on (ACCELEROMETER_ROTATION == 0).
 * Mirrors ColorOS 17 SystemUI's FloatingRotationButton (52dp oval, BOTTOM|LEFT, 12dp side, 72dp bottom,
 * 5s timeout, 100ms linear fade) and loads SystemUI's own AnimatedVectorDrawable at runtime.
 */
final class Rot180Suggestion {
    private static final String TAG = "PadRot180";
    private static final String SYSUI = "com.android.systemui";
    private static final long ENTER_DEBOUNCE_MS = 350;
    private static final long SHOW_TIMEOUT_MS = 5000;
    private static final long HIDE_ANIM_MS = 100;

    private final Context context;
    private final Handler handler;
    private final Runnable onApply180;
    private WindowManager wm;
    private boolean useAccessibilityType;
    private boolean active;
    private OrientationEventListener sensor;
    private boolean in180Band;
    private boolean dismissedForHold;
    private ImageView button;
    private ObjectAnimator hideAnim;

    private final Runnable showPending = this::show;
    private final Runnable timeoutHide = () -> hide(false);

    Rot180Suggestion(Context context, Handler handler, Runnable onApply180) {
        this.context = context;
        this.handler = handler;
        this.onApply180 = onApply180;
    }

    void update(boolean enabled, WindowManager targetWm, boolean accessibilityType) {
        if (!enabled || targetWm == null) {
            stop();
            return;
        }
        if (wm != targetWm || useAccessibilityType != accessibilityType) {
            hide(true);
            wm = targetWm;
            useAccessibilityType = accessibilityType;
        }
        if (active) return;
        active = true;
        in180Band = false;
        dismissedForHold = false;
        sensor = new OrientationEventListener(context) {
            @Override public void onOrientationChanged(int degrees) {
                if (!active || degrees == ORIENTATION_UNKNOWN) return;
                onDegrees(degrees);
            }
        };
        if (sensor.canDetectOrientation()) sensor.enable();
        else { sensor = null; active = false; }
    }

    void stop() {
        active = false;
        in180Band = false;
        dismissedForHold = false;
        handler.removeCallbacks(showPending);
        handler.removeCallbacks(timeoutHide);
        if (sensor != null) { sensor.disable(); sensor = null; }
        hide(true);
    }

    void onDisplayRotationChanged() {
        dismissedForHold = false;
        if (currentDisplayRotation() == Surface.ROTATION_180) {
            handler.removeCallbacks(showPending);
            hide(true);
        }
    }

    private void onDegrees(int degrees) {
        boolean now180 = degrees >= 150 && degrees <= 210;
        boolean clearlyOut = degrees < 135 || degrees > 225;
        if (now180) {
            if (!in180Band) {
                in180Band = true;
                if (!dismissedForHold && button == null && currentDisplayRotation() != Surface.ROTATION_180) {
                    handler.removeCallbacks(showPending);
                    handler.postDelayed(showPending, ENTER_DEBOUNCE_MS);
                }
            }
        } else if (clearlyOut) {
            in180Band = false;
            dismissedForHold = false;
            handler.removeCallbacks(showPending);
            if (button != null) hide(false);
        }
    }

    @SuppressWarnings("deprecation")
    private int currentDisplayRotation() {
        try {
            if (Build.VERSION.SDK_INT >= 30 && context.getDisplay() != null) return context.getDisplay().getRotation();
        } catch (RuntimeException ignored) { }
        try {
            if (wm != null) return wm.getDefaultDisplay().getRotation();
        } catch (RuntimeException ignored) { }
        return Surface.ROTATION_0;
    }

    private void show() {
        if (!active || !in180Band || button != null || wm == null) return;
        int curRot = currentDisplayRotation();
        if (curRot == Surface.ROTATION_180) return;
        if (Settings.System.getInt(context.getContentResolver(), Settings.System.ACCELEROMETER_ROTATION, 0) == 1) return;

        Resources sysRes = systemUiResources();
        int diameter = sysDimen(sysRes, "floating_rotation_button_diameter", dp(52));
        int sideMargin = sysDimen(sysRes, "oplus_floating_rotation_button_side_margin", dp(12));
        int bottomMargin = sysDimen(sysRes, "oplus_floating_rotation_button_bottom_margin", dp(72));
        int lightColor = sysColor(sysRes, "light_mode_icon_color_single_tone", 0xCCFFFFFF);
        int darkColor = sysColor(sysRes, "dark_mode_icon_color_single_tone", 0xE6000000);
        int bgColor = Color.argb(Math.round(0.95f * 255), Color.red(darkColor), Color.green(darkColor), Color.blue(darkColor));

        ImageView view = new ImageView(context);
        view.setContentDescription("화면 180도 회전");
        view.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
        view.setClickable(true);

        // ColorOS FloatingRotationButtonView oval background + subtle 0.62dp stroke + oval ripple.
        GradientDrawable fill = new GradientDrawable();
        fill.setShape(GradientDrawable.OVAL);
        fill.setColor(bgColor);
        GradientDrawable stroke = new GradientDrawable();
        stroke.setShape(GradientDrawable.OVAL);
        stroke.setStroke(Math.max(1, Math.round(0.62f * context.getResources().getDisplayMetrics().density)), 0x33FFFFFF);
        LayerDrawable base = new LayerDrawable(new Drawable[]{fill, stroke});
        GradientDrawable mask = new GradientDrawable();
        mask.setShape(GradientDrawable.OVAL);
        mask.setColor(Color.WHITE);
        view.setBackground(new RippleDrawable(ColorStateList.valueOf(0x40FFFFFF), base, mask));

        Drawable icon = loadRotateIcon(sysRes, curRot);
        if (icon != null) {
            icon.mutate().setColorFilter(new PorterDuffColorFilter(lightColor, PorterDuff.Mode.SRC_IN));
            view.setImageDrawable(icon);
        }

        view.setOnClickListener(v -> apply180());

        WindowManager.LayoutParams p = new WindowManager.LayoutParams(diameter, diameter,
            useAccessibilityType ? WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY
                : WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT);
        p.gravity = Gravity.BOTTOM | Gravity.LEFT;
        p.x = sideMargin;
        p.y = bottomMargin;
        if (Build.VERSION.SDK_INT >= 30) p.setFitInsetsTypes(0);
        p.setTitle("PadRot180Suggestion");

        try {
            wm.addView(view, p);
            button = view;
            if (icon instanceof AnimatedVectorDrawable) {
                AnimatedVectorDrawable avd = (AnimatedVectorDrawable) icon;
                avd.reset();
                avd.start();
            }
            handler.removeCallbacks(timeoutHide);
            handler.postDelayed(timeoutHide, SHOW_TIMEOUT_MS);
        } catch (RuntimeException error) {
            Log.w(TAG, "suggestion overlay unavailable", error);
        }
    }

    private void apply180() {
        dismissedForHold = true;
        hide(true);
        onApply180.run();
    }

    private void hide(boolean immediate) {
        handler.removeCallbacks(timeoutHide);
        ImageView current = button;
        if (current == null) return;
        if (hideAnim != null) { hideAnim.cancel(); hideAnim = null; }
        if (immediate) {
            dismissedForHold = dismissedForHold || in180Band;
            removeButton(current);
            return;
        }
        dismissedForHold = true;
        ObjectAnimator anim = ObjectAnimator.ofFloat(current, View.ALPHA, current.getAlpha(), 0f);
        anim.setDuration(HIDE_ANIM_MS);
        anim.setInterpolator(new LinearInterpolator());
        anim.addListener(new AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(Animator animation) {
                if (hideAnim == anim) hideAnim = null;
                removeButton(current);
            }
        });
        hideAnim = anim;
        anim.start();
    }

    private void removeButton(ImageView target) {
        if (button == target) button = null;
        if (wm != null) {
            try { wm.removeViewImmediate(target); } catch (RuntimeException ignored) { }
        }
    }

    private Resources systemUiResources() {
        try {
            return context.getPackageManager().getResourcesForApplication(SYSUI);
        } catch (PackageManager.NameNotFoundException | RuntimeException ignored) {
            return null;
        }
    }

    private Drawable loadRotateIcon(Resources sysRes, int curRot) {
        if (sysRes != null) {
            // Pick the ColorOS floating AVD matching the current rotation -> 180° transition.
            String[] names = curRot == Surface.ROTATION_270
                ? new String[]{"ic_sysbar_rotate_button_ccw_start_90_oplus_float", "ic_sysbar_rotate_button_cw_start_0_oplus_float"}
                : curRot == Surface.ROTATION_90
                ? new String[]{"ic_sysbar_rotate_button_cw_start_90_oplus_float", "ic_sysbar_rotate_button_cw_start_0_oplus_float"}
                : new String[]{"ic_sysbar_rotate_button_cw_start_0_oplus_float", "ic_sysbar_rotate_button_ccw_start_0_oplus_float"};
            for (String name : names) {
                int id = sysRes.getIdentifier(name, "drawable", SYSUI);
                if (id != 0) {
                    try {
                        Drawable d = sysRes.getDrawable(id, null);
                        if (d != null) return d;
                    } catch (RuntimeException ignored) { }
                }
            }
        }
        int fallbackId = context.getResources().getIdentifier("ic_widget_refresh", "drawable", context.getPackageName());
        return fallbackId != 0 ? context.getDrawable(fallbackId) : null;
    }

    private int sysDimen(Resources sysRes, String name, int fallback) {
        if (sysRes == null) return fallback;
        int id = sysRes.getIdentifier(name, "dimen", SYSUI);
        if (id == 0) return fallback;
        try { return sysRes.getDimensionPixelSize(id); } catch (RuntimeException ignored) { return fallback; }
    }

    private int sysColor(Resources sysRes, String name, int fallback) {
        if (sysRes == null) return fallback;
        int id = sysRes.getIdentifier(name, "color", SYSUI);
        if (id == 0) return fallback;
        try { return sysRes.getColor(id, null); } catch (RuntimeException ignored) { return fallback; }
    }

    private int dp(int v) { return Math.round(v * context.getResources().getDisplayMetrics().density); }
}
