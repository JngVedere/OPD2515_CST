package dev.padhelper.fastcts;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.widget.Toast;

/**
 * Invisible root of a task of this app that hosts one Settings page (Disable system optimization guide, user request).
 * A Settings page opened by the app in its own task cannot be closed by the app; started from here without
 * FLAG_ACTIVITY_NEW_TASK it joins this task, so the guide's 완료 removes it with closeAll (ActivityManager.AppTask).
 * Nothing else closes it while the guide is open.
 */
public final class SettingsHostActivity extends Activity {
    private static final String EXTRA_TARGET = "target", RESUMED = "resumed";
    /** Resumed once already (right after starting the page): the next resume means the page is gone. */
    private boolean resumedOnce;

    /** Opens target in the host task; CLEAR_TASK replaces the page of the previous step. False if it cannot open. */
    static boolean open(Context context, Intent target) {
        if (target.resolveActivity(context.getPackageManager()) == null) return false;
        context.startActivity(new Intent(context, SettingsHostActivity.class).putExtra(EXTRA_TARGET, target)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
        return true;
    }

    /** Removes every host task, with the Settings page inside it. */
    static void closeAll(Context context) {
        String host = SettingsHostActivity.class.getName();
        for (ActivityManager.AppTask task : context.getSystemService(ActivityManager.class).getAppTasks()) {
            try {
                Intent base = task.getTaskInfo().baseIntent;
                if (base != null && base.getComponent() != null && host.equals(base.getComponent().getClassName())) task.finishAndRemoveTask();
            } catch (RuntimeException gone) { }
        }
    }

    /** When the page was last started; a page gone again within REFUSED_MS would not stay open at all. */
    private long launchedAt;
    private static final long REFUSED_MS = 1500;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) { resumedOnce = state.getBoolean(RESUMED); return; } // recreated (language switch)
        launch();
    }

    @SuppressWarnings("deprecation") // getParcelableExtra(String, Class) is API 33; minSdk is 30
    private void launch() {
        Intent target = getIntent().getParcelableExtra(EXTRA_TARGET);
        try {
            // No NEW_TASK: the page stays in this task, above this invisible root.
            if (target == null) { finishAndRemoveTask(); return; }
            launchedAt = android.os.SystemClock.elapsedRealtime();
            startActivity(new Intent(target).setFlags(0));
        } catch (ActivityNotFoundException | SecurityException refused) {
            Toast.makeText(this, "설정 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
            finishAndRemoveTask();
        }
    }

    @Override protected void onSaveInstanceState(Bundle out) { super.onSaveInstanceState(out); out.putBoolean(RESUMED, resumedOnce); }

    /**
     * Only the guide's 완료 closes this window (user request; closeAll). When the page is gone (Back, or ColorOS Settings
     * closing itself on the language switch), the same page opens again instead of leaving an empty invisible window.
     */
    @Override protected void onResume() {
        super.onResume();
        if (!resumedOnce) { resumedOnce = true; return; }
        // Review: with the guide gone (its window closed another way, or the process restarted) nothing would ever close
        // this, so Back leaves as usual then.
        if (!SysOptGuideActivity.alive()
                || (launchedAt != 0 && android.os.SystemClock.elapsedRealtime() - launchedAt < REFUSED_MS)) finishAndRemoveTask();
        else launch();
    }
}
