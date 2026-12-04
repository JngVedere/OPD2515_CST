package dev.padhelper.fastcts;

import android.content.*;
import android.os.Build;
import android.service.quicksettings.*;
import android.widget.Toast;

public final class KeepAwakeTile extends TileService {
    private boolean listening, pending;
    private final BroadcastReceiver changed = new BroadcastReceiver() {
        @Override public void onReceive(Context context,Intent intent) { pending=false; show(); }
    };
    @Override public void onStartListening() {
        if (!listening) {
            IntentFilter filter = new IntentFilter(KeepAwakeService.CHANGED);
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(changed,filter,RECEIVER_NOT_EXPORTED);
            else registerReceiver(changed,filter);
            listening=true;
        }
        pending=false; show();
    }
    @Override public void onStopListening() {
        if (listening) unregisterReceiver(changed);
        listening=false;
    }
    @Override public void onClick() {
        if (pending) return;
        if (KeepAwakeService.active()) KeepAwakeService.stop(this);
        else {
            pending=true; show();
            try { startForegroundService(new Intent(this,KeepAwakeService.class)); }
            catch (RuntimeException refused) {
                pending=false; show();
                Toast.makeText(this,"'켜진채 유지'를 켜지 못했습니다.",Toast.LENGTH_LONG).show();
            }
        }
    }
    @Override public void onTileRemoved() { KeepAwakeService.stop(this); }
    private void show() {
        Tile tile=getQsTile(); if (tile==null) return;
        boolean on=KeepAwakeService.active();
        tile.setLabel("켜진채 유지");
        tile.setState(pending?Tile.STATE_UNAVAILABLE:on?Tile.STATE_ACTIVE:Tile.STATE_INACTIVE);
        tile.setSubtitle(pending?"켜는 중…":on?"켜짐":"꺼짐");
        tile.updateTile();
    }
}
