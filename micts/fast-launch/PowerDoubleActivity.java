package dev.padhelper.fastcts;

import android.app.Activity;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;

/**
 * 두 번 눌러 앱 열기 (user request): ColorOS's double press on the power key starts its wallet shortcut
 * (finshell.wallet.intent.action.OPEN, pkg=com.heytap.tas) as the system; the local Power Bridge app installed under that
 * package name forwards here. Exported, so it trusts only the caller identity: the bridge shares it (ActivityOptions
 * shareIdentity, Android 14+) and must be signed with the pinned bridge key. It never reads the intent or its extras.
 * Windowless (Theme.NoDisplay) and finishes at once, so nothing covers the screen.
 */
public final class PowerDoubleActivity extends Activity {
    static final String BRIDGE_PACKAGE = "com.heytap.tas";
    /** SHA-256 of the Power Bridge signing certificate (micts/power-bridge, local test key). */
    private static final String BRIDGE_CERT = "4cb7223eb53b9df4fda895690b6b2a25d5d97bde765336ed3e42062aa9d61e44";

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        String caller = Build.VERSION.SDK_INT >= 34 ? getLaunchedFromPackage() : null;
        if (bridgeCaller(caller)) BarService.bridgePressed(this);
        else Log.w("PadBridge", "double press ignored: caller " + caller + " is not the signed Power Bridge");
        finish();
    }

    private boolean bridgeCaller(String caller) {
        return BRIDGE_PACKAGE.equals(caller) && bridgeInstalled(this);
    }

    /** The Power Bridge (not OPPO's wallet) holds com.heytap.tas: same package name and the pinned certificate. */
    static boolean bridgeInstalled(android.content.Context context) {
        return Boolean.TRUE.equals(bridgePresence(context));
    }

    /** False means there is no signed bridge. Null means the package manager could not answer. */
    static Boolean bridgePresence(android.content.Context context) {
        try {
            return context.getPackageManager().hasSigningCertificate(BRIDGE_PACKAGE, hex(BRIDGE_CERT), PackageManager.CERT_INPUT_SHA256);
        } catch (RuntimeException unavailable) {
            Log.w("PadBridge", "bridge presence unavailable", unavailable);
            return null;
        }
    }

    /**
     * The bridge's quick-start flag (FlagProvider in micts/power-bridge), which ColorOS's wallet controller reads: on =
     * the double press opens the bridge (and single presses wait 200 ms), off = neither. on == null only reads it.
     * Returns the stored value, or null when the bridge is missing or refused. Blocking (the bridge may start).
     */
    static Boolean bridgeFlag(android.content.Context context, Boolean on) {
        return bridgeFlag(context, on, false);
    }

    /** For sync and cleanup, a confirmed missing bridge is equivalent to its flag being off. */
    static Boolean bridgeFlag(android.content.Context context, Boolean on, boolean absentIsOff) {
        Boolean present = bridgePresence(context);
        if (present == null) return null;
        if (!present) return absentIsOff ? Boolean.FALSE : null;
        try {
            android.os.Bundle result = context.getContentResolver().call(FLAG_AUTHORITY, on == null ? "get" : "set",
                on == null ? null : String.valueOf(on), null);
            return result == null || !result.containsKey("on") ? null : result.getBoolean("on");
        } catch (RuntimeException refused) {
            Log.w("PadBridge", "bridge flag unavailable: " + refused);
            return null;
        }
    }

    private static final android.net.Uri FLAG_AUTHORITY = android.net.Uri.parse("content://heytap.tas.quickstart.flag.provider.open");

    private static byte[] hex(String text) {
        byte[] bytes = new byte[text.length() / 2];
        for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) Integer.parseInt(text.substring(i * 2, i * 2 + 2), 16);
        return bytes;
    }
}
