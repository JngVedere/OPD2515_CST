package dev.padhelper.fastcts;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ResolveInfo;
import android.graphics.Insets;
import android.graphics.Outline;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.SurfaceTexture;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.util.Log;
import android.view.Display;
import android.view.GestureDetector;
import android.view.MotionEvent;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewOutlineProvider;
import android.view.WindowInsets;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

import java.io.IOException;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 실험적 기능 "지금 앱 초소형화 하기" (bottom, power long press and Power Bridge double press 앱 선택). Device evidence: OPD2515-mini-window-poc/REPORT.md. The app in
 * front on display 0 is read from `dumpsys activity activities`; only a standalone standard fullscreen root task holding
 * that activity is accepted, and it is moved as a whole with `am display move-stack` (AOSP: moveRootTaskToDisplay), so no
 * activity is started, recreated or cleared (unlike `am start`, which could add a task or clear a singleTask history). It
 * goes onto a virtual display of the default display's logical size and density, and that display is drawn (TextureView, buffer
 * kept at the full source size) into an app overlay aspect-fit into 150 × 95 px times the chosen size preset. Nothing is relayed
 * to the app: dragging moves the box, a double tap on it, or the same gesture again, brings the task back to display 0. Shell work runs on one serial thread through Shizuku (fixed arguments only); views and the
 * virtual display live on the main thread. Releasing a public virtual display moves its tasks to the default display, so
 * every exit path ends with release().
 */
final class MiniWindow implements TextureView.SurfaceTextureListener {
    static final String KEY = "opdcts:mini", LABEL = "지금 앱 초소형화 하기", OPTION = "mini_window_on",
        ROUND = "mini_window_round", ROUND_CM = "mini_window_round_cm",
        SCALE = "mini_window_scale", CUSTOM_SCALE = "mini_window_custom_scale";
    /** 초소형 화면 크기 presets, percent of BOX_W × BOX_H; 100 is the default. */
    static final int[] SCALES = {75, 100, 150, 200};
    static final int CUSTOM_MIN = 50, CUSTOM_MAX = 300, BOX_BACKGROUND = 0xff27363c;
    private static final int CUSTOM = 0;
    private static final String TAG = "PadMini";
    /** Fixed physical pixels, verified on the OPD2515 reference tablet (not dp). */
    private static final int BOX_W = 150, BOX_H = 95, BOX_X = 80, BOX_Y = 340;
    /** OPD2515 display reports 117 px at each corner and a physical density of 344.12903 dpi. */
    private static final float OPD2515_PHYSICAL_DPI = 344.12903f;
    private static final float CM_PER_INCH = 2.54f;
    private static final float OPD2515_CORNER_CM = 117f * CM_PER_INCH / OPD2515_PHYSICAL_DPI;
    private static final ExecutorService SHELL = Executors.newSingleThreadExecutor();
    private static final long TASK_CHECK_INTERVAL_MS = 1500;
    private static final Pattern DISPLAY = Pattern.compile("^\\s*Display #(\\d+)");
    /** ActivityRecord{hash u0 package/class t760}; a finishing record ends in " f}" and never matches. */
    private static final Pattern RECORD = Pattern.compile("ActivityRecord\\{\\S+ u(\\d+) ([^\\s/{}]+)/([^\\s{}]+) t(\\d+)\\}");
    /** "* Task{hash #760 type=standard ... mode=fullscreen ...}"; group 1 is the indent (nesting depth). */
    private static final Pattern TASK = Pattern.compile("^(\\s*)\\* Task\\{\\S+ #(\\d+) (.*)\\}");
    /** Bounded dump: never hang the serial shell thread on a stuck dumpsys. */
    private static final String[] DUMP = {"dumpsys", "-t", "3", "activity", "activities"};
    /** Main thread. */
    private static MiniWindow current;

    static boolean on(Context context) { return prefs(context).getBoolean(OPTION, false); }

    /** Target prefs that may hold KEY (bottom, power long press, bridge double press), with their label prefs. */
    static final String[] PREFS = {MainActivity.TARGET_COMPONENT, BarService.POWER_TARGET, BarService.BRIDGE_TARGET};
    private static final String[] LABELS = {MainActivity.TARGET_LABEL, BarService.POWER_TARGET_LABEL, BarService.BRIDGE_TARGET_LABEL};
    /** Bridge double press only: PowerDoubleActivity / the bridge may still be in front for a moment. */
    private static final int TRANSIENT_RETRIES = 4, TRANSIENT_DELAY_MS = 150;

    /** Off also clears each selected sentinel (back to that trigger's default) and restores an open mini window. */
    static void setOn(Context context, boolean on) {
        android.content.SharedPreferences bar = prefs(context);
        android.content.SharedPreferences.Editor edit = bar.edit().putBoolean(OPTION, on);
        if (!on) for (int i = 0; i < PREFS.length; i++)
            if (KEY.equals(bar.getString(PREFS[i], null))) edit.remove(PREFS[i]).remove(LABELS[i]);
        edit.apply();
        if (!on && current != null) current.close(null, 0, null);
    }

    static boolean rounded(Context context) { return prefs(context).getBoolean(ROUND, false); }

    private static int sizeChoice(Context context) {
        int choice = prefs(context).getInt(SCALE, 100);
        if (choice == CUSTOM) return CUSTOM;
        for (int known : SCALES) if (known == choice) return choice;
        return 100;
    }

    static boolean usesCustomScale(Context context) { return sizeChoice(context) == CUSTOM; }

    static int customScale(Context context) {
        return clampCustomScale(prefs(context).getInt(CUSTOM_SCALE, 100));
    }

    private static int clampCustomScale(int percent) {
        return Math.max(CUSTOM_MIN, Math.min(CUSTOM_MAX, percent));
    }

    static int scale(Context context) {
        int choice = sizeChoice(context);
        return choice == CUSTOM ? customScale(context) : choice;
    }

    static int boxWidth(int percent) { return Math.round(BOX_W * (percent / 100f)); }
    static int boxHeight(int percent) { return Math.round(BOX_H * (percent / 100f)); }

    static float contentScale(int width, int height, int sourceW, int sourceH) {
        return Math.min((float) width / sourceW, (float) height / sourceH);
    }

    private static float pixelsPerCm(float physicalDpi) {
        return (Float.isFinite(physicalDpi) && physicalDpi > 0 ? physicalDpi : OPD2515_PHYSICAL_DPI) / CM_PER_INCH;
    }

    static float cornerCm(Context context) {
        float saved = prefs(context).getFloat(ROUND_CM, OPD2515_CORNER_CM);
        return Float.isFinite(saved) && saved >= 0 ? saved : OPD2515_CORNER_CM;
    }

    static float maxCornerCm(int width, int height, float physicalDpi) {
        return Math.min(width, height) / 2f / pixelsPerCm(physicalDpi);
    }

    static float cornerRadius(int width, int height, float physicalDpi, float cornerCm) {
        float radiusPx = cornerCm * pixelsPerCm(physicalDpi);
        return Math.min(radiusPx, Math.min(width, height) / 2f);
    }

    /** Main thread; an open mini window follows at once. */
    static void setRounded(Context context, boolean on) {
        prefs(context).edit().putBoolean(ROUND, on).apply();
        if (current != null) current.layout();
    }

    static void setCornerCm(Context context, float cornerCm) {
        prefs(context).edit().putFloat(ROUND_CM, cornerCm).apply();
        if (current != null) current.layout();
    }

    static void setScale(Context context, int percent) {
        prefs(context).edit().putInt(SCALE, percent).apply();
        if (current != null) current.layout();
    }

    static void setCustomScale(Context context, int percent) {
        prefs(context).edit().putInt(SCALE, CUSTOM)
            .putInt(CUSTOM_SCALE, clampCustomScale(percent)).apply();
        if (current != null) current.layout();
    }

    private static android.content.SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("bar", Context.MODE_PRIVATE);
    }

    /** BarService.launchTarget, main thread: open, or restore when a mini window already exists (never stacks). */
    static void trigger(Context context, String record, long attempt) { trigger(context, record, attempt, null); }

    /**
     * bridge != null: Power Bridge double press (BarService.bridgePressed). Then a null front, this app or the bridge
     * package in front is treated as transient and re-read a few times, each time only while bridge (selection, switch,
     * unlocked screen) still holds; any other front app is used or refused exactly as for the other triggers.
     */
    static void trigger(Context context, String record, long attempt, java.util.function.BooleanSupplier bridge) {
        Context app = context.getApplicationContext();
        if (current != null) { current.close(record, attempt, null); return; }
        String problem = !on(app) ? "실험적 기능이 꺼져 있음"
            : !Settings.canDrawOverlays(app) ? "'다른 앱 위에 표시' 권한이 필요함"
            : !ShizukuSetup.granted() ? "Shizuku 연결과 권한이 필요함" : null;
        if (problem != null) { report(app, record, attempt, StatusPolicy.FAILED, problem, true); return; }
        current = new MiniWindow(app, record, attempt, bridge);
        current.find(bridge != null ? TRANSIENT_RETRIES : 0);
    }

    /** BarService.onDestroy: no shell, no waiting; releasing the display hands the task back to display 0. */
    static void dispose() {
        MiniWindow mini = current;
        if (mini != null) { mini.release(); mini.report(StatusPolicy.CANCELLED, "OpdCTS 서비스 종료로 작은 창을 닫음", false); }
    }

    private static void report(Context app, String record, long attempt, int outcome, String detail, boolean toast) {
        if (record != null) BarService.attemptUpdate(app, record, attempt, outcome, detail);
        if (toast) Toast.makeText(app, "지금 앱 초소형화: " + detail, Toast.LENGTH_LONG).show();
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final int user = android.os.Process.myUid() / 100_000;
    private final String record;
    private final long attempt;
    private int task = -1, sourceW, sourceH, dpi;
    private float radius, physicalDpi;
    private WindowManager windows;
    private WindowManager.LayoutParams params;
    private Display real;
    private final Point displaySize = new Point();
    private Insets displayInsets = Insets.NONE;
    private FrameLayout box;
    private TextureView textureView;
    private VirtualDisplay display;
    private Surface surface;
    /** moveSent: `am display move-stack` was issued; moved: the same task was then seen on the virtual display. */
    private boolean moveSent, moved, closing;
    private final Runnable taskCheck = this::checkTask;
    /** Drag state: tracking from a single-finger down until up/cancel/second finger/rotation. */
    private boolean tracking, dragging;
    private float downRawX, downRawY;
    private int downLeft, downTop;
    private GestureDetector taps;
    /** Rotation or size change of display 0: keep the box fully on screen. */
    private final DisplayManager.DisplayListener rotation = new DisplayManager.DisplayListener() {
        @Override public void onDisplayChanged(int id) {
            if (id != Display.DEFAULT_DISPLAY || box == null) return;
            tracking = dragging = false; // a drag's start point is stale after rotation
            updateDisplayLimits();
            clamp();
        }
        @Override public void onDisplayAdded(int id) { }
        @Override public void onDisplayRemoved(int id) {
            if (current == MiniWindow.this && !closing && display != null
                    && id == display.getDisplay().getDisplayId()) release();
        }
    };

    private final java.util.function.BooleanSupplier bridge;

    private MiniWindow(Context app, String record, long attempt, java.util.function.BooleanSupplier bridge) {
        this.app = app; this.record = record; this.attempt = attempt; this.bridge = bridge;
    }

    private void report(int outcome, String detail, boolean toast) { report(app, record, attempt, outcome, detail, toast); }

    private void find(int retries) {
        Set<String> skip = new HashSet<>(java.util.Arrays.asList(app.getPackageName(), "android", "com.android.systemui"));
        try {
            for (ResolveInfo home : app.getPackageManager().queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME), 0))
                skip.add(home.activityInfo.packageName);
        } catch (RuntimeException unreadable) { fail("홈 앱 목록을 확인하지 못함"); return; }
        SHELL.execute(() -> {
            Top top = null; String problem = null;
            try { top = Top.parse(ShizukuSetup.checkedOutput(DUMP), 0, user); }
            catch (IOException failure) { problem = failure.getMessage(); }
            if (problem == null) problem = top == null ? "앞에 있는 앱을 확인하지 못함"
                : skip.contains(top.pkg) ? "앞 화면이 홈·시스템 화면 또는 OpdCTS라 실행 안 함"
                : !top.movable ? "단독 전체 화면 앱이 아니라 실행 안 함 (분할·플로팅·특수 화면)" : null;
            Top found = top; String result = problem;
            boolean bridgeFront = top != null && top.pkg.equals(PowerDoubleActivity.BRIDGE_PACKAGE);
            // Bridge invocation only: null front, this app or the bridge counts as transient (never another app).
            boolean transientFront = bridge != null && (top == null || bridgeFront || top.pkg.equals(app.getPackageName()));
            main.post(() -> {
                if (current != this || closing) return;
                if (bridge != null && !bridge.getAsBoolean()) { fail("두 번 누르기 설정 또는 화면 상태가 바뀌어 취소"); return; }
                if (transientFront && retries > 0) {
                    main.postDelayed(() -> { if (current == this && !closing) find(retries - 1); }, TRANSIENT_DELAY_MS);
                    return;
                }
                if (bridgeFront) { fail("앞 화면이 전원 두 번 누르기 연결 앱이라 실행 안 함"); return; }
                if (result != null) { fail(result); return; }
                task = found.task;
                attach();
            });
        });
    }

    /** Before anything was moved: drop the window and report. */
    private void fail(String problem) {
        release();
        report(StatusPolicy.FAILED, problem, true);
    }

    private void attach() {
        DisplayMetrics metrics = new DisplayMetrics();
        real = app.getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        if (real == null) { fail("기본 화면 정보를 읽지 못함"); return; }
        real.getRealMetrics(metrics);
        sourceW = metrics.widthPixels; sourceH = metrics.heightPixels; dpi = metrics.densityDpi;
        physicalDpi = metrics.xdpi;
        box = new FrameLayout(app);
        box.setBackgroundColor(BOX_BACKGROUND);
        box.setContentDescription("초소형 창 · 끌어서 옮기고, 두 번 누르면 원래대로");
        box.setOutlineProvider(new ViewOutlineProvider() {
            @Override public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radius);
            }
        });
        textureView = new TextureView(app);
        textureView.setSurfaceTextureListener(this);
        box.addView(textureView, new FrameLayout.LayoutParams(1, 1, android.view.Gravity.CENTER));
        taps = new GestureDetector(app, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDoubleTapEvent(MotionEvent e) {
                if (e.getActionMasked() == MotionEvent.ACTION_UP
                        && e.getEventTime() - e.getDownTime() < ViewConfiguration.getLongPressTimeout())
                    restoreFromBox();
                return true;
            }
        }, main);
        box.setOnTouchListener(this::touch);
        box.setOnClickListener(v -> restoreFromBox()); // reached only by accessibility click (touches are consumed)
        params = new WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED, PixelFormat.TRANSLUCENT); // TextureView needs HW
        params.gravity = android.view.Gravity.TOP | android.view.Gravity.LEFT;
        params.setFitInsetsTypes(0);
        params.x = BOX_X; params.y = BOX_Y;
        params.setTitle("OpdCTSMini");
        windows = app.getSystemService(WindowManager.class);
        updateDisplayLimits();
        layout();
        try { windows.addView(box, params); }
        catch (RuntimeException refused) { box = null; fail("작은 창을 띄우지 못함 (" + refused.getClass().getSimpleName() + ")"); return; }
        app.getSystemService(DisplayManager.class).registerDisplayListener(rotation, main);
    }

    /** Size preset and rounding from prefs: only the window rectangle changes; the virtual display keeps its size. */
    private void layout() {
        if (box == null || params == null) return;
        int percent = scale(app);
        params.width = boxWidth(percent);
        params.height = boxHeight(percent);
        float fit = contentScale(params.width, params.height, sourceW, sourceH);
        int width = Math.max(1, Math.round(sourceW * fit));
        int height = Math.max(1, Math.round(sourceH * fit));
        FrameLayout.LayoutParams textureSize = (FrameLayout.LayoutParams) textureView.getLayoutParams();
        if (textureSize.width != width || textureSize.height != height) {
            textureSize.width = width;
            textureSize.height = height;
            textureView.setLayoutParams(textureSize);
        }
        radius = rounded(app) ? cornerRadius(params.width, params.height, physicalDpi, cornerCm(app)) : 0;
        box.setClipToOutline(radius > 0);
        box.invalidateOutline();
        clamp();
    }

    private void updateDisplayLimits() {
        real.getRealSize(displaySize);
        displayInsets = windows.getMaximumWindowMetrics().getWindowInsets()
            .getInsetsIgnoringVisibility(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
    }

    /** Keeps the box inside the usable part of display 0. */
    private void clamp() {
        if (box == null) return;
        params.x = Math.max(displayInsets.left, Math.min(params.x, displaySize.x - displayInsets.right - params.width));
        params.y = Math.max(displayInsets.top, Math.min(params.y, displaySize.y - displayInsets.bottom - params.height));
        if (box.isAttachedToWindow()) {
            try { windows.updateViewLayout(box, params); } catch (RuntimeException gone) { }
        }
    }

    private void restoreFromBox() { if (current == this && !closing) close(null, 0, null); }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture texture, int width, int height) {
        texture.setDefaultBufferSize(sourceW, sourceH); // full source, not the view size
        surface = new Surface(texture);
        if (display != null) { display.setSurface(surface); return; } // texture came back
        if (current != this || closing) return;
        try {
            display = app.getSystemService(DisplayManager.class).createVirtualDisplay("OpdCTS mini", sourceW, sourceH, dpi,
                surface, DisplayManager.VIRTUAL_DISPLAY_FLAG_PUBLIC
                    | DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY | DisplayManager.VIRTUAL_DISPLAY_FLAG_PRESENTATION);
        } catch (RuntimeException refused) { Log.w(TAG, "virtual display refused", refused); }
        if (display == null) { fail("가상 화면을 만들지 못함"); return; }
        move(display.getDisplay().getDisplayId());
    }

    /** TextureView resets the buffer to its view size on resize; put the full source size back. */
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture texture, int width, int height) {
        texture.setDefaultBufferSize(sourceW, sourceH);
    }

    /** Texture loss: the display keeps the task and gets the next surface. */
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture texture) {
        if (display != null) display.setSurface(null);
        if (surface != null) { surface.release(); surface = null; }
        return true;
    }

    @Override public void onSurfaceTextureUpdated(SurfaceTexture texture) { }

    private void move(int id) {
        moveSent = true;
        int taskId = task;
        SHELL.execute(() -> {
            String problem = moveTask(taskId, id);
            if (problem == null) problem = taskOn(id, taskId) ? null : "같은 앱 작업이 작은 창으로 옮겨졌는지 확인하지 못함";
            String result = problem;
            main.post(() -> {
                if (current != this || closing) return;
                if (result != null) { close(null, 0, result); return; }
                moved = true;
                report(StatusPolicy.ACCEPTED, "앱을 초소형 창으로 옮김 · 작은 창을 두 번 누르거나 다시 실행하면 복원", false);
                main.postDelayed(taskCheck, TASK_CHECK_INTERVAL_MS);
            });
        });
    }

    private void checkTask() {
        if (current != this || closing || display == null) return;
        int displayId = display.getDisplay().getDisplayId();
        int taskId = task;
        SHELL.execute(() -> {
            boolean ended = false;
            try { ended = Top.taskEnded(ShizukuSetup.checkedOutput(DUMP), displayId, taskId); }
            catch (IOException unreadable) { /* A failed read says nothing about the task. */ }
            boolean shouldClose = ended;
            main.post(() -> {
                if (current != this || closing) return;
                if (shouldClose) release();
                else main.postDelayed(taskCheck, TASK_CHECK_INTERVAL_MS);
            });
        });
    }

    /** Shell thread: moves the whole root task; success is decided by the following dump, not by this output. */
    private static String moveTask(int taskId, int id) {
        try {
            String out = ShizukuSetup.checkedOutput("am", "display", "move-stack", String.valueOf(taskId), String.valueOf(id));
            return out.contains("Exception") || out.startsWith("Error") ? "시스템이 앱 이동을 거부함" : null;
        } catch (IOException failure) { return failure.getMessage(); }
    }

    /** Shell thread. */
    private static boolean taskOn(int id, int taskId) {
        try { return Top.onDisplay(ShizukuSetup.checkedOutput(DUMP), id, taskId); }
        catch (IOException unreadable) { return false; }
    }

    /**
     * Restore (record = the gesture's attempt, or null for the box's double tap) or abort with failure. Moves the task to
     * display 0 first, then releases, then checks display 0.
     */
    private void close(String restoreRecord, long restoreAttempt, String failure) {
        if (closing) {
            report(app, restoreRecord, restoreAttempt, StatusPolicy.CANCELLED, "이미 원래 화면으로 돌리는 중", false);
            return;
        }
        closing = true;
        main.removeCallbacks(taskCheck);
        if (failure == null && !moved) report(StatusPolicy.CANCELLED, "준비 중 복원 요청으로 취소", false);
        boolean sent = moveSent; int taskId = task;
        SHELL.execute(() -> {
            String back = sent ? moveTask(taskId, 0) : null;
            main.post(() -> {
                release();
                SHELL.execute(() -> {
                    boolean home = !sent || taskOn(0, taskId);
                    main.post(() -> {
                        String detail = home ? "원래 화면으로 복원함" : "원래 화면 복원을 확인하지 못함"
                            + (back != null ? " (" + back + ")" : "") + " · 최근 앱에서 확인해주세요";
                        if (failure != null) report(StatusPolicy.FAILED, failure + " · " + detail, true);
                        else report(app, restoreRecord, restoreAttempt, home ? StatusPolicy.ACCEPTED : StatusPolicy.FAILED, detail, !home);
                    });
                });
            });
        });
    }

    /** Main thread, idempotent. */
    private void release() {
        main.removeCallbacks(taskCheck);
        if (current == this) current = null;
        if (real != null) app.getSystemService(DisplayManager.class).unregisterDisplayListener(rotation);
        if (display != null) { display.release(); display = null; }
        if (box != null) {
            try { windows.removeViewImmediate(box); } catch (RuntimeException gone) { }
            box = null;
        }
        if (surface != null) { surface.release(); surface = null; }
    }

    /**
     * Nothing reaches the app. One finger drags the box from anywhere (raw screen coordinates, past the system touch
     * slop); a system double tap restores; a single tap does nothing; a second finger or cancel ends the gesture.
     */
    private boolean touch(View view, MotionEvent event) {
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN -> {
                tracking = true; dragging = false;
                downRawX = event.getRawX(); downRawY = event.getRawY();
                downLeft = params.x; downTop = params.y;
            }
            case MotionEvent.ACTION_MOVE -> {
                if (!tracking) return true;
                float dx = event.getRawX() - downRawX, dy = event.getRawY() - downRawY;
                if (!dragging && Math.hypot(dx, dy) > ViewConfiguration.get(app).getScaledTouchSlop()) {
                    dragging = true;
                    cancelTaps(event); // the window moves under the finger, so local coordinates no longer show the drag
                }
                if (dragging) { params.x = downLeft + Math.round(dx); params.y = downTop + Math.round(dy); clamp(); }
                else taps.onTouchEvent(event);
                return true;
            }
            case MotionEvent.ACTION_UP -> {
                if (tracking && !dragging) taps.onTouchEvent(event);
                tracking = dragging = false;
                return true;
            }
            default -> { // ACTION_CANCEL, ACTION_POINTER_DOWN/UP: drop the gesture and any pending double tap
                tracking = dragging = false;
                cancelTaps(event);
                return true;
            }
        }
        taps.onTouchEvent(event); // ACTION_DOWN
        return true;
    }

    private void cancelTaps(MotionEvent event) {
        MotionEvent cancel = MotionEvent.obtain(event);
        cancel.setAction(MotionEvent.ACTION_CANCEL);
        taps.onTouchEvent(cancel);
        cancel.recycle();
    }

    /**
     * The resumed activity in front of one display and its task. movable: that task is itself a root task (outermost Task
     * header of the display, so not inside a split or other organizer task), type=standard and mode=fullscreen.
     */
    static final class Top {
        final String pkg;
        final int task;
        final boolean movable;
        Top(String pkg, int task, boolean movable) { this.pkg = pkg; this.task = task; this.movable = movable; }

        /** Only lines inside "Display #display"; topResumedActivity= wins over the first (m)ResumedActivity line. */
        static Top parse(String dump, int display, int user) {
            int shown = -1, rootIndent = Integer.MAX_VALUE;
            String[] top = null, resumed = null;
            java.util.Map<String, String[]> tasks = new java.util.HashMap<>(); // id -> {indent, attributes}
            // ColorOS floating and mini windows still report mode=fullscreen; their task detail adds isAlwaysOnTop
            // (PoC evidence/floating-activities.txt, mini-activities.txt; absent in the fullscreen capture).
            Set<String> onTop = new HashSet<>();
            String detailOf = null; // task whose own detail lines are being read (until its first child entry)
            for (String line : dump.split("\n")) {
                Matcher header = DISPLAY.matcher(line);
                if (header.find()) { shown = Integer.parseInt(header.group(1)); detailOf = null; continue; }
                if (shown != display) continue;
                Matcher task = TASK.matcher(line);
                if (task.find()) {
                    rootIndent = Math.min(rootIndent, task.group(1).length());
                    tasks.putIfAbsent(task.group(2), new String[]{String.valueOf(task.group(1).length()), task.group(3)});
                    detailOf = task.group(2);
                    continue;
                }
                if (line.trim().startsWith("*")) detailOf = null;
                else if (detailOf != null && line.trim().equals("isAlwaysOnTop")) onTop.add(detailOf);
                Matcher record = RECORD.matcher(line);
                if (!record.find() || Integer.parseInt(record.group(1)) != user) continue;
                String[] entry = {record.group(2), record.group(4)};
                if (top == null && line.contains("topResumedActivity=")) top = entry;
                else if (resumed == null && line.contains("ResumedActivity")) resumed = entry;
            }
            if (top == null) top = resumed;
            if (top == null) return null;
            String[] own = tasks.get(top[1]);
            boolean movable = own != null && Integer.parseInt(own[0]) == rootIndent && !onTop.contains(top[1])
                && (" " + own[1] + " ").contains(" type=standard ") && (" " + own[1] + " ").contains(" mode=fullscreen ");
            return new Top(top[0], Integer.parseInt(top[1]), movable);
        }

        /** The task's header or one of its records is listed under "Display #display". */
        static boolean onDisplay(String dump, int display, int task) {
            int shown = -1;
            for (String line : dump.split("\n")) {
                Matcher header = DISPLAY.matcher(line);
                if (header.find()) { shown = Integer.parseInt(header.group(1)); continue; }
                if (shown != display) continue;
                Matcher own = TASK.matcher(line);
                if (own.find() && Integer.parseInt(own.group(2)) == task) return true;
                Matcher record = RECORD.matcher(line);
                if (record.find() && Integer.parseInt(record.group(4)) == task) return true;
            }
            return false;
        }

        /** Only a complete activity listing can prove that the tracked task no longer has a window here. */
        static boolean taskEnded(String dump, int display, int task) {
            int end = dump.indexOf("\n  Resumed activities in task display areas");
            if (end < 0 || !dump.contains("ACTIVITY MANAGER ACTIVITIES")
                    || !dump.contains("\nDisplay #0 (activities") || dump.contains("DUMP TIMEOUT")) return false;
            int shown = -1;
            for (String line : dump.substring(0, end).split("\n")) {
                Matcher header = DISPLAY.matcher(line);
                if (header.find()) { shown = Integer.parseInt(header.group(1)); continue; }
                if (shown != display) continue;
                Matcher own = TASK.matcher(line);
                if (own.find() && Integer.parseInt(own.group(2)) == task)
                    return (" " + own.group(3) + " ").contains(" sz=0 ");
            }
            return true;
        }
    }

    /** Parser self-check (no device): java -cp "android.jar;classes" dev.padhelper.fastcts.MiniWindow */
    public static void main(String[] args) {
        String dump = String.join("\n",
            "ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)",
            "Display #0 (activities from top to bottom):",
            "  * Task{1a #760 type=standard A=10123:com.coloros.alarmclock U=0 visible=true mode=fullscreen sz=2}",
            "    * Hist  #1: ActivityRecord{2b u0 com.coloros.alarmclock/.Detail t760}",
            "    * Hist  #0: ActivityRecord{3c u0 com.coloros.alarmclock/com.oplus.alarmclock.AlarmClock t760}",
            "  * Task{4d #12 type=home}",
            "    * Hist  #0: ActivityRecord{5e u0 com.android.launcher/.Launcher t12}",
            "  topResumedActivity=ActivityRecord{2b u0 com.coloros.alarmclock/.Detail t760}",
            "Display #3 (activities from top to bottom):",
            "  * Hist  #0: ActivityRecord{6f u0 com.other/.Main t900}",
            "  topResumedActivity=ActivityRecord{6f u0 com.other/.Main t900}",
            "  ResumedActivity: ActivityRecord{7a u0 dev.padhelper.fastcts/.MainActivity t901 f}");
        Top top = Top.parse(dump, 0, 0);
        check(top != null && top.pkg.equals("com.coloros.alarmclock") && top.task == 760 && top.movable, "display 0 front");
        check(Top.parse(dump, 0, 10) == null, "other user ignored");
        check(Top.parse(dump, 3, 0).task == 900 && !Top.parse(dump, 3, 0).movable, "display scoped, no task header");
        check(Top.parse("Display #0\n  * Hist  #0: ActivityRecord{1 u0 a/.B t5 f}", 0, 0) == null, "finishing ignored");
        String split = String.join("\n", "Display #0",
            "  * Task{1 #40 type=standard mode=multi-window sz=2}",
            "    * Task{2 #41 type=standard mode=multi-window sz=1}",
            "      * Hist  #0: ActivityRecord{3 u0 a/.B t41}",
            "  topResumedActivity=ActivityRecord{3 u0 a/.B t41}");
        check(!Top.parse(split, 0, 0).movable, "nested task refused");
        check(!Top.parse(split.replace("    * Task{2 #41 type=standard mode=multi-window", "  * Task{2 #41 type=standard mode=freeform"), 0, 0).movable, "freeform refused");
        check(!Top.parse(dump.replace("#760 type=standard", "#760 type=assistant"), 0, 0).movable, "non-standard refused");
        // Shape of the PoC's floating/mini Clock capture: mode=fullscreen, but isAlwaysOnTop in the task's own detail.
        String floating = String.join("\n", "Display #0 (activities from top to bottom):",
            "  * Task{b6f5d3e #760 type=standard A=10310:com.coloros.alarmclock U=0 visible=true mode=fullscreen sz=1}",
            "    mBounds=Rect(340, 510 - 2020, 3030)",
            "    isAlwaysOnTop",
            "    topResumedActivity=ActivityRecord{128764483 u0 com.coloros.alarmclock/com.oplus.alarmclock.AlarmClock t760}",
            "    * Hist  #0: ActivityRecord{128764483 u0 com.coloros.alarmclock/com.oplus.alarmclock.AlarmClock t760}");
        check(!Top.parse(floating, 0, 0).movable, "native floating/mini refused");
        check(Top.parse(floating.replace("    isAlwaysOnTop\n", ""), 0, 0).movable, "same task in fullscreen accepted");
        check(Top.parse(floating.replace("    isAlwaysOnTop\n", "") + "\n      isAlwaysOnTop", 0, 0).movable,
            "isAlwaysOnTop after a child entry is not the task's own");
        check(Top.onDisplay(dump, 0, 760) && !Top.onDisplay(dump, 3, 760) && Top.onDisplay(dump, 3, 900), "task location");
        check(Top.onDisplay("Display #4\n  * Task{9 #760 type=standard mode=fullscreen}", 4, 760), "header counts");
        String activities = dump + "\n  Resumed activities in task display areas (from top to bottom):";
        check(!Top.taskEnded(activities, 0, 760), "active task keeps its window");
        check(Top.taskEnded(activities, 3, 760), "task left the mini display");
        check(Top.taskEnded(activities.replace("sz=2", "sz=0"), 0, 760), "empty task closes its window");
        check(Top.taskEnded(activities, 4, 760), "removed display closes its window");
        check(!Top.taskEnded(dump, 3, 760), "incomplete dump does not close the window");
        check(!Top.taskEnded(activities + "\n*** SERVICE 'activity' DUMP TIMEOUT ***", 3, 760), "timeout is not a closed task");
        System.out.println("MiniWindow parser OK");
    }

    private static void check(boolean ok, String what) { if (!ok) throw new AssertionError(what); }
}
