package dev.padhelper.fastcts;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.service.quicksettings.TileService;
import android.view.View;
import android.widget.RemoteViews;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 3-button home screen widget: 딥 다크 모드, 켜진채 유지, 전역 최대 주사율 원탭 순환.
 * Zero background polling (updatePeriodMillis=0): redrawn only on system update or state change.
 * Button taps route through the non-exported {@link Action} receiver so external apps cannot spoof toggles.
 */
public final class ControlWidget extends AppWidgetProvider {
    static final String ACTION_DIM = "dev.padhelper.fastcts.WIDGET_DIM";
    static final String ACTION_AWAKE = "dev.padhelper.fastcts.WIDGET_AWAKE";
    static final String ACTION_RATE = "dev.padhelper.fastcts.WIDGET_RATE";
    private static final ExecutorService RATE_WORK = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "PadWidgetRate");
        thread.setDaemon(true);
        return thread;
    });

    /** Pure cycle rule over {@link Tweaks#REFRESH_RATES}: 자동 → 60 → 90 → 120 → 144 → 자동; unknown resets to 자동. */
    static int nextRefreshRate(int current) { return nextRefreshRate(current, Tweaks.REFRESH_RATES); }

    static int nextRefreshRate(int current, int[] rates) {
        for (int i = 0; i < rates.length; i++) if (rates[i] == current) return rates[(i + 1) % rates.length];
        return rates[0];
    }

    static String rateText(int hz) {
        return hz == 0 ? "자동" : hz > 0 ? hz + "Hz" : "-";
    }

    /** Switches to the vertical 3-button stack when resized taller than wide (e.g. 1×3, 2×3). */
    static boolean useVertical(int widthDp, int heightDp) {
        return widthDp > 0 && heightDp > 0 && heightDp * 10 >= widthDp * 12;
    }

    /** Drops the second text line when the cell is tight so icons and labels stay unclipped. */
    static boolean useCompact(int widthDp, int heightDp, boolean vertical) {
        if (vertical) return heightDp > 0 && heightDp < 180;
        return (widthDp > 0 && widthDp < 190) || (heightDp > 0 && heightDp < 72);
    }

    @Override public void onEnabled(Context context) {
        Tweaks.watchRefreshRate(context);
        refresh(context);
    }

    @Override public void onUpdate(Context context, AppWidgetManager manager, int[] ids) {
        Tweaks.watchRefreshRate(context);
        render(context, manager, ids, null, null);
    }

    @Override public void onAppWidgetOptionsChanged(Context context, AppWidgetManager manager, int widgetId, Bundle options) {
        renderOne(context, manager, widgetId, options, null, null);
    }

    static void refresh(Context context) { refresh(context, null, null); }

    static void refresh(Context context, Boolean dimOverride, Integer rateOverride) {
        if (context == null) return;
        Context app = context.getApplicationContext();
        AppWidgetManager manager = AppWidgetManager.getInstance(app);
        if (manager == null) return;
        int[] ids = manager.getAppWidgetIds(new ComponentName(app, ControlWidget.class));
        if (ids == null || ids.length == 0) return;
        render(app, manager, ids, dimOverride, rateOverride);
    }

    private static void render(Context context, AppWidgetManager manager, int[] ids, Boolean dimOverride, Integer rateOverride) {
        for (int widgetId : ids) renderOne(context, manager, widgetId, manager.getAppWidgetOptions(widgetId), dimOverride, rateOverride);
    }

    private static void renderOne(Context context, AppWidgetManager manager, int widgetId, Bundle options, Boolean dimOverride, Integer rateOverride) {
        int widthDp = options == null ? 0 : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
        int heightDp = options == null ? 0 : options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0);
        boolean vertical = useVertical(widthDp, heightDp);
        boolean compact = useCompact(widthDp, heightDp, vertical);
        int layout = id(context, vertical ? "widget_controls_vertical" : "widget_controls", "layout");
        if (layout == 0) layout = id(context, "widget_controls", "layout");
        if (layout == 0) return;
        boolean dimOn = dimOverride != null ? dimOverride : Boolean.TRUE.equals(Tweaks.extraDim(context));
        boolean awakeOn = KeepAwakeService.active();
        int hz = rateOverride != null ? rateOverride : Tweaks.maxRefreshRate(context);
        boolean rateOn = hz > 0;
        String rate = rateText(hz);
        int bgIdle = id(context, "widget_btn_idle", "drawable");
        int bgActive = id(context, "widget_btn_active", "drawable");
        int textColor = color(context, "widget_text", 0xFF1C1C1E);
        int subColor = color(context, "widget_sub", 0xFF6B7280);
        int activeColor = color(context, "widget_active", 0xFF2563EB);

        RemoteViews views = new RemoteViews(context.getPackageName(), layout);
        bindButton(context, views, "dim", "딥 다크", dimOn ? "켜짐" : "꺼짐", dimOn, compact, false,
            bgIdle, bgActive, textColor, subColor, activeColor, ACTION_DIM, 1);
        bindButton(context, views, "awake", "켜진채 유지", awakeOn ? "켜짐" : "꺼짐", awakeOn, compact, false,
            bgIdle, bgActive, textColor, subColor, activeColor, ACTION_AWAKE, 2);
        bindButton(context, views, "rate", "주사율", rate, rateOn, compact, true,
            bgIdle, bgActive, textColor, subColor, activeColor, ACTION_RATE, 3);
        manager.updateAppWidget(widgetId, views);
    }

    private static void bindButton(Context context, RemoteViews views, String key, String label, String state, boolean active,
            boolean compact, boolean stateAsCompactTitle, int bgIdle, int bgActive, int textColor, int subColor, int activeColor,
            String action, int requestCode) {
        int btn = id(context, "widget_btn_" + key, "id");
        int icon = id(context, "widget_icon_" + key, "id");
        int title = id(context, "widget_label_" + key, "id");
        int sub = id(context, "widget_state_" + key, "id");
        views.setInt(btn, "setBackgroundResource", active ? bgActive : bgIdle);
        views.setInt(icon, "setColorFilter", active ? activeColor : textColor);
        views.setTextViewText(title, compact && stateAsCompactTitle ? state : label);
        views.setTextColor(title, active ? activeColor : textColor);
        views.setViewVisibility(sub, compact ? View.GONE : View.VISIBLE);
        views.setTextViewText(sub, state);
        views.setTextColor(sub, active ? activeColor : subColor);
        views.setContentDescription(btn, label + " " + state);
        Intent intent = new Intent(context, Action.class).setAction(action);
        PendingIntent tap = PendingIntent.getBroadcast(context, requestCode, intent,
            PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        views.setOnClickPendingIntent(btn, tap);
    }

    private static int id(Context context, String name, String type) {
        return context.getResources().getIdentifier(name, type, context.getPackageName());
    }

    private static int color(Context context, String name, int fallback) {
        int res = id(context, name, "color");
        return res == 0 ? fallback : context.getColor(res);
    }

    /** Internal, non-exported click target for widget buttons. */
    public static final class Action extends BroadcastReceiver {
        @Override public void onReceive(Context context, Intent intent) {
            if (intent == null) return;
            String action = intent.getAction();
            Context app = context.getApplicationContext();
            if (ACTION_DIM.equals(action)) {
                boolean next = !Boolean.TRUE.equals(Tweaks.extraDim(app));
                if (Tweaks.setExtraDim(app, next)) {
                    refresh(app, next, null);
                    TileService.requestListeningState(app, new ComponentName(app, DimTile.class));
                } else {
                    Toast.makeText(app, "보안 설정 쓰기 권한이 필요합니다.\n앱의 최초 ADB 설정 안내를 확인해주세요.", Toast.LENGTH_LONG).show();
                }
            } else if (ACTION_AWAKE.equals(action)) {
                if (KeepAwakeService.active()) {
                    KeepAwakeService.stop(app);
                } else {
                    try { app.startForegroundService(new Intent(app, KeepAwakeService.class)); }
                    catch (RuntimeException refused) {
                        refresh(app);
                        Toast.makeText(app, "'켜진채 유지'를 켜지 못했습니다.", Toast.LENGTH_LONG).show();
                    }
                }
            } else if (ACTION_RATE.equals(action)) {
                PendingResult pending = goAsync();
                RATE_WORK.execute(() -> {
                    try {
                        int next = nextRefreshRate(Tweaks.maxRefreshRate(app));
                        Tweaks.RefreshChange result = Tweaks.setMaxRefreshRate(app, next);
                        new Handler(Looper.getMainLooper()).post(() -> {
                            refresh(app, null, result == Tweaks.RefreshChange.FAILED ? null : next);
                            String text = switch (result) {
                                case FAILED -> "보안 설정 쓰기 권한이 필요합니다.\n앱의 최초 ADB 설정 안내를 확인해주세요.";
                                case COLOROS_ONLY -> "최대 주사율: " + rateText(next);
                                case APPLIED -> "전역 최대 주사율: " + rateText(next);
                            };
                            Toast.makeText(app, text, Toast.LENGTH_SHORT).show();
                        });
                    } finally {
                        pending.finish();
                    }
                });
            }
        }
    }
}
