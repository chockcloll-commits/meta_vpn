package com.meta.vpn;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.net.VpnService;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;

import androidx.activity.result.ActivityResult;

import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.PluginMethod;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;

/**
 * MetaVpn — Capacitor bridge to the native tunnel ({@link MetaVpnService}).
 *
 * <p>Contract (frozen with the JS side in www/app.js, smoke §23):</p>
 * <ul>
 *   <li>{@code connect({config, serverName, serverId, token, adblock, directIr,
 *       killSwitch, autoConnect})} → resolves {@code {state:"connected"}}
 *       when the first status with TrafficAvailable arrives; rejects
 *       {@code {code, message}} on failure. Code
 *       {@code "vpn_permission_required"} when {@code VpnService.prepare()}
 *       returns an intent — the plugin launches the system consent UI and
 *       settles the saved call from the activity result.</li>
 *   <li>{@code disconnect()} → resolves {@code {state:"disconnected"}}</li>
 *   <li>{@code getStatus()} → {@code {state, uplinkTotal, downlinkTotal,
 *       uplinkRate, downlinkRate, error, remainingGb}}</li>
 *   <li>{@code setOptions({adblock, directIr, killSwitch})} → live routing
 *       reload; resolves once the reload has been dispatched to the service
 *       (the reload itself runs on the service executor within
 *       milliseconds; no JS behaviour gates on the exact moment).</li>
 *   <li>Event {@code "vpnStatus"} with the getStatus shape, on state change
 *       and every 1 s tick while connected.</li>
 * </ul>
 *
 * <p>The encrypted {@code config} blob is passed through untouched —
 * decryption + protocol translation happen in native code so the AES key
 * never enters the web layer.</p>
 */
@CapacitorPlugin(name = "MetaVpn")
public class MetaVpnPlugin extends Plugin {

    private static final long CONNECT_TIMEOUT_MS = 30_000L;
    private static final long DISCONNECT_TIMEOUT_MS = 5_000L;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private BroadcastReceiver statusReceiver;

    private PluginCall pendingConnectCall;
    private Runnable connectTimeoutRunnable;
    private PluginCall pendingDisconnectCall;
    private Runnable disconnectTimeoutRunnable;

    @Override
    public void load() {
        super.load();
        statusReceiver = new BroadcastReceiver() {
            @Override
            public void onReceive(Context context, Intent intent) {
                if (intent == null) {
                    return;
                }
                String json = intent.getStringExtra(MetaVpnService.STATUS_EXTRA);
                if (json == null) {
                    return;
                }
                JSObject data = toJSObject(json);
                if (data == null) {
                    return;
                }
                notifyListeners("vpnStatus", data);
                settlePendingCalls(data);
            }
        };
        IntentFilter filter = new IntentFilter(MetaVpnService.STATUS_ACTION);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getContext().registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED);
        } else {
            getContext().registerReceiver(statusReceiver, filter);
        }
    }

    // ------------------------------------------------------------------
    // connect
    // ------------------------------------------------------------------

    @PluginMethod
    public void connect(PluginCall call) {
        String config = call.getString("config");
        if (config == null || config.isEmpty()) {
            call.reject("No server config provided", "missing_config");
            return;
        }
        if (MetaVpnService.STATE_CONNECTED.equals(MetaVpnService.currentState())) {
            JSObject result = new JSObject();
            result.put("state", "connected");
            call.resolve(result);
            return;
        }
        if (pendingConnectCall != null) {
            call.reject("A connect is already in progress", "connect_in_progress");
            return;
        }
        Intent prepareIntent = VpnService.prepare(getContext());
        if (prepareIntent != null) {
            // System VPN consent is needed: launch it and settle this same
            // call from the activity result (code vpn_permission_required
            // is what the JS side keys its toast on if this path fails).
            startActivityForResult(call, prepareIntent, "onVpnPermissionResult");
            return;
        }
        startTunnel(call);
    }

    /** Capacitor 7 activity-result callback for the VPN consent dialog. */
    @ActivityCallback
    public void onVpnPermissionResult(PluginCall call, ActivityResult result) {
        if (result != null && result.getResultCode() == Activity.RESULT_OK) {
            startTunnel(call);
        } else {
            call.reject("VPN permission was not granted", "vpn_permission_denied");
        }
    }

    private void startTunnel(PluginCall call) {
        pendingConnectCall = call;
        connectTimeoutRunnable = () -> {
            PluginCall pending = pendingConnectCall;
            pendingConnectCall = null;
            connectTimeoutRunnable = null;
            if (pending != null) {
                pending.reject("Timed out waiting for the tunnel to come up", "connect_timeout");
            }
        };
        mainHandler.postDelayed(connectTimeoutRunnable, CONNECT_TIMEOUT_MS);
        MetaVpnService.start(
                getContext(),
                call.getString("config"),
                call.getString("serverName", ""),
                call.getString("serverId", ""),
                call.getString("token", ""),
                booleanOr(call.getBoolean("adblock"), false),
                booleanOr(call.getBoolean("directIr"), false),
                booleanOr(call.getBoolean("killSwitch"), false),
                booleanOr(call.getBoolean("autoConnect"), true));
    }

    // ------------------------------------------------------------------
    // disconnect
    // ------------------------------------------------------------------

    @PluginMethod
    public void disconnect(PluginCall call) {
        if (MetaVpnService.STATE_DISCONNECTED.equals(MetaVpnService.currentState())) {
            JSObject result = new JSObject();
            result.put("state", "disconnected");
            call.resolve(result);
            return;
        }
        if (pendingDisconnectCall != null) {
            // A disconnect is already in flight; resolve this one too.
            JSObject result = new JSObject();
            result.put("state", "disconnected");
            call.resolve(result);
            return;
        }
        pendingDisconnectCall = call;
        disconnectTimeoutRunnable = () -> {
            PluginCall pending = pendingDisconnectCall;
            pendingDisconnectCall = null;
            disconnectTimeoutRunnable = null;
            if (pending != null) {
                JSObject result = new JSObject();
                result.put("state", "disconnected");
                pending.resolve(result);
            }
        };
        mainHandler.postDelayed(disconnectTimeoutRunnable, DISCONNECT_TIMEOUT_MS);
        MetaVpnService.stop(getContext());
    }

    // ------------------------------------------------------------------
    // getStatus / setOptions
    // ------------------------------------------------------------------

    @PluginMethod
    public void getStatus(PluginCall call) {
        JSObject status = statusJSObject();
        call.resolve(status != null ? status : emptyStatus());
    }

    @PluginMethod
    public void setOptions(PluginCall call) {
        // Partial calls keep the currently stored values.
        SharedPreferences prefs = getContext()
                .getSharedPreferences("meta-vpn-persist", Context.MODE_PRIVATE);
        boolean adblock = booleanOr(call.getBoolean("adblock"),
                prefs.getBoolean("adblock", false));
        boolean directIr = booleanOr(call.getBoolean("directIr"),
                prefs.getBoolean("direct_ir", false));
        boolean killSwitch = booleanOr(call.getBoolean("killSwitch"),
                prefs.getBoolean("kill_switch", false));
        MetaVpnService.setOptions(getContext(), adblock, directIr, killSwitch);
        call.resolve();
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    /** Settles pending connect/disconnect calls from status broadcasts. */
    private void settlePendingCalls(JSObject data) {
        String state = data.optString("state", "");
        if (pendingConnectCall != null) {
            if (MetaVpnService.STATE_CONNECTED.equals(state)) {
                PluginCall pending = pendingConnectCall;
                pendingConnectCall = null;
                cancelConnectTimeout();
                JSObject result = new JSObject();
                result.put("state", "connected");
                pending.resolve(result);
            } else if (MetaVpnService.STATE_ERROR.equals(state)) {
                PluginCall pending = pendingConnectCall;
                pendingConnectCall = null;
                cancelConnectTimeout();
                String error = data.optString("error", "");
                pending.reject(error.isEmpty() ? "Could not start the tunnel" : error,
                        "connect_failed");
            }
        }
        if (pendingDisconnectCall != null && MetaVpnService.STATE_DISCONNECTED.equals(state)) {
            PluginCall pending = pendingDisconnectCall;
            pendingDisconnectCall = null;
            cancelDisconnectTimeout();
            JSObject result = new JSObject();
            result.put("state", "disconnected");
            pending.resolve(result);
        }
    }

    private void cancelConnectTimeout() {
        if (connectTimeoutRunnable != null) {
            mainHandler.removeCallbacks(connectTimeoutRunnable);
            connectTimeoutRunnable = null;
        }
    }

    private void cancelDisconnectTimeout() {
        if (disconnectTimeoutRunnable != null) {
            mainHandler.removeCallbacks(disconnectTimeoutRunnable);
            disconnectTimeoutRunnable = null;
        }
    }

    private JSObject statusJSObject() {
        try {
            return new JSObject(MetaVpnService.statusJson().toString());
        } catch (Exception e) {
            return null;
        }
    }

    private JSObject emptyStatus() {
        JSObject o = new JSObject();
        o.put("state", "disconnected");
        o.put("uplinkTotal", 0);
        o.put("downlinkTotal", 0);
        o.put("uplinkRate", 0);
        o.put("downlinkRate", 0);
        o.put("error", org.json.JSONObject.NULL);
        o.put("remainingGb", org.json.JSONObject.NULL);
        return o;
    }

    private JSObject toJSObject(String json) {
        try {
            return new JSObject(json);
        } catch (Exception e) {
            return null;
        }
    }

    private static boolean booleanOr(Boolean value, boolean fallback) {
        return value != null ? value : fallback;
    }
}
