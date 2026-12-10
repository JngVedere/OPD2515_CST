package dev.padhelper.fastcts;

import android.app.*;
import android.content.*;
import android.content.pm.ServiceInfo;
import android.os.*;
import android.service.quicksettings.TileService;
import android.widget.Toast;

/** User-controlled global screen hold. Never changes the user's timeout or wakes a sleeping display. */
public final class KeepAwakeService extends Service {
    static final String CHANGED = "dev.padhelper.fastcts.KEEP_AWAKE_CHANGED";
    private static final String STOP = "stop", CHANNEL = "keep_awake";
    private static final int NOTICE = 7311;
    private static volatile boolean active;
    private PowerManager.WakeLock lock;
    private boolean registered;
    private final BroadcastReceiver screen = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) release();
            else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction()) && active) {
                try { hold(); }
                catch (RuntimeException failure) { failed(failure); }
            }
        }
    };

    static boolean active() { return active; }
    static void stop(Context context) { context.stopService(new Intent(context, KeepAwakeService.class)); }

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && STOP.equals(intent.getAction())) { stopSelf(); return START_NOT_STICKY; }
        try {
            NotificationManager manager = getSystemService(NotificationManager.class);
            manager.createNotificationChannel(new NotificationChannel(CHANNEL,"켜진채 유지",NotificationManager.IMPORTANCE_LOW));
            int icon = getResources().getIdentifier("ic_tile_keep_awake","drawable",getPackageName());
            PendingIntent stop = PendingIntent.getService(this,0,new Intent(this,KeepAwakeService.class).setAction(STOP),PendingIntent.FLAG_IMMUTABLE);
            PendingIntent open = PendingIntent.getActivity(this,0,new Intent(this,SetupActivity.class),PendingIntent.FLAG_IMMUTABLE);
            Notification notice = new Notification.Builder(this,CHANNEL).setSmallIcon(icon)
                .setContentTitle("켜진채 유지 켜짐").setContentText("자동으로 화면이 꺼지지 않습니다. 끄려면 타일이나 아래 버튼을 누르세요.")
                .setOngoing(true).setOnlyAlertOnce(true).setShowWhen(false).setContentIntent(open)
                .addAction(new Notification.Action.Builder(null,"끄기",stop).build()).build();
            if (Build.VERSION.SDK_INT >= 34) startForeground(NOTICE,notice,ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(NOTICE,notice);
            if (lock == null) {
                PowerManager power = getSystemService(PowerManager.class);
                if (!power.isWakeLockLevelSupported(PowerManager.SCREEN_BRIGHT_WAKE_LOCK))
                    throw new UnsupportedOperationException("Screen wake lock unavailable");
                // Window KEEP_SCREEN_ON only covers our own window; the tile must also work over other apps.
                lock = power.newWakeLock(PowerManager.SCREEN_BRIGHT_WAKE_LOCK,"OpdCTS:KeepAwake");
                lock.setReferenceCounted(false);
            }
            if (!registered) {
                IntentFilter filter = new IntentFilter(Intent.ACTION_SCREEN_ON); filter.addAction(Intent.ACTION_SCREEN_OFF);
                if (Build.VERSION.SDK_INT >= 33) registerReceiver(screen,filter,RECEIVER_NOT_EXPORTED);
                else registerReceiver(screen,filter);
                registered = true;
            }
            if (getSystemService(PowerManager.class).isInteractive()) hold();
            active = true; publish();
            return START_STICKY;
        } catch (RuntimeException failure) {
            failed(failure); return START_NOT_STICKY;
        }
    }

    private void hold() { if (lock != null && !lock.isHeld()) lock.acquire(); }
    private void release() { if (lock != null && lock.isHeld()) lock.release(); }
    private void failed(RuntimeException failure) {
        active = false; release(); publish();
        android.util.Log.w("PadKeepAwake","Screen hold unavailable",failure);
        Toast.makeText(this,"'켜진채 유지'를 켜지 못했습니다.",Toast.LENGTH_LONG).show();
        stopSelf();
    }
    private void publish() {
        sendBroadcast(new Intent(CHANGED).setPackage(getPackageName()));
        TileService.requestListeningState(this,new ComponentName(this,KeepAwakeTile.class));
        ControlWidget.refresh(this);
    }
    @Override public void onDestroy() {
        active = false; release();
        if (registered) unregisterReceiver(screen);
        stopForeground(STOP_FOREGROUND_REMOVE); publish();
        super.onDestroy();
    }
}
