package com.meta.vpn;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * BOOT_COMPLETED receiver for auto-connect.
 *
 * <p>Starts the tunnel after a device reboot only if the user left it
 * connected with auto-connect on — both flags live in the service's
 * {@code meta-vpn-persist} SharedPreferences (written on every connect
 * / disconnect). The service itself re-checks the flags before starting,
 * so this receiver never starts a tunnel the user did not ask to resume.
 * (Note: the JS side also persists {@code meta-vpn-was-connected} in
 * localStorage for the in-app auto-connect on launch; the two stores are
 * independent — the native one is what survives a reboot without the UI.)</p>
 */
public class MetaVpnBootReceiver extends BroadcastReceiver {

    private static final String TAG = "MetaVpnBootReceiver";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) {
            return;
        }
        MetaVpnService.ConnectParams stored = MetaVpnService.readStoredParams(context);
        if (stored != null && stored.autoConnect && stored.config != null) {
            Log.i(TAG, "boot completed with auto-connect on — resuming tunnel");
            MetaVpnService.startFromStored(context);
        } else {
            Log.i(TAG, "boot completed, auto-connect off or never connected — staying down");
        }
    }
}
