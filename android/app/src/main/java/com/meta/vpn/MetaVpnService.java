package com.meta.vpn;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import io.nekohasekai.libbox.BridgeOptions;
import io.nekohasekai.libbox.BridgeSession;
import io.nekohasekai.libbox.CommandClient;
import io.nekohasekai.libbox.CommandClientHandler;
import io.nekohasekai.libbox.CommandClientOptions;
import io.nekohasekai.libbox.CommandServer;
import io.nekohasekai.libbox.CommandServerHandler;
import io.nekohasekai.libbox.ConnectionEvents;
import io.nekohasekai.libbox.ConnectionOwner;
import io.nekohasekai.libbox.InterfaceUpdateListener;
import io.nekohasekai.libbox.Libbox;
import io.nekohasekai.libbox.LocalDNSTransport;
import io.nekohasekai.libbox.LogEntry;
import io.nekohasekai.libbox.LogIterator;
import io.nekohasekai.libbox.NeighborUpdateListener;
import io.nekohasekai.libbox.NetworkInterface;
import io.nekohasekai.libbox.NetworkInterfaceIterator;
import io.nekohasekai.libbox.OutboundGroupItemIterator;
import io.nekohasekai.libbox.OutboundGroupIterator;
import io.nekohasekai.libbox.OverrideOptions;
import io.nekohasekai.libbox.PlatformInterface;
import io.nekohasekai.libbox.PlatformUser;
import io.nekohasekai.libbox.RoutePrefix;
import io.nekohasekai.libbox.RoutePrefixIterator;
import io.nekohasekai.libbox.SetupOptions;
import io.nekohasekai.libbox.ShellSession;
import io.nekohasekai.libbox.StatusMessage;
import io.nekohasekai.libbox.StringIterator;
import io.nekohasekai.libbox.SystemProxyStatus;
import io.nekohasekai.libbox.TunOptions;
import io.nekohasekai.libbox.WIFIState;

/**
 * MetaVpnService — the native tunnel.
 *
 * <p>Owns the {@link VpnService} TUN, the libbox {@link CommandServer}
 * (sing-box core, CommandServer path per singbox-research.md §2/§4) and
 * the {@link CommandClient} status stream that feeds live traffic
 * counters to the UI. Also owns usage metering (native, so it survives
 * the UI being gone), rule-set downloads, the kill switch and the
 * default-interface monitor.</p>
 *
 * <p>Talked to from the outside only via intents ({@link #start},
 * {@link #stop}, {@link #setOptions}, {@link #startFromStored}) and via
 * the static status snapshot ({@link #statusJson()}) + the
 * {@code com.meta.vpn.VPN_STATUS} broadcast. The Capacitor plugin
 * ({@link MetaVpnPlugin}) is a thin bridge over these.</p>
 *
 * <p>libbox API names here were verified against the sing-box v1.14.7
 * tag source (experimental/libbox). The CI {@code javap} gate fails the
 * build if the generated AAR's surface differs.</p>
 */
public class MetaVpnService extends VpnService
        implements PlatformInterface, CommandServerHandler, CommandClientHandler {

    private static final String TAG = "MetaVpnService";

    // --- Intents ------------------------------------------------------
    public static final String ACTION_START = "com.meta.vpn.action.START";
    public static final String ACTION_STOP = "com.meta.vpn.action.STOP";
    public static final String ACTION_SET_OPTIONS = "com.meta.vpn.action.SET_OPTIONS";
    public static final String ACTION_START_STORED = "com.meta.vpn.action.START_STORED";

    public static final String EXTRA_CONFIG = "config";
    public static final String EXTRA_SERVER_NAME = "serverName";
    public static final String EXTRA_SERVER_ID = "serverId";
    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_ADBLOCK = "adblock";
    public static final String EXTRA_DIRECT_IR = "directIr";
    public static final String EXTRA_KILL_SWITCH = "killSwitch";
    public static final String EXTRA_AUTOCONNECT = "autoConnect";

    /** Broadcast carrying the current status JSON (extra "status"). */
    public static final String STATUS_ACTION = "com.meta.vpn.VPN_STATUS";
    public static final String STATUS_EXTRA = "status";

    // --- Prefs ---------------------------------------------------------
    private static final String PREFS_PERSIST = "meta-vpn-persist";
    private static final String PREFS_USAGE = "meta-vpn-usage";
    private static final String KEY_CONFIG = "config";
    private static final String KEY_SERVER_NAME = "server_name";
    private static final String KEY_SERVER_ID = "server_id";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_ADBLOCK = "adblock";
    private static final String KEY_DIRECT_IR = "direct_ir";
    private static final String KEY_KILL_SWITCH = "kill_switch";
    private static final String KEY_AUTOCONNECT = "auto_connect";
    private static final String KEY_WAS_CONNECTED = "was_connected";
    private static final String KEY_REPORTED_UP = "reported_up";
    private static final String KEY_REPORTED_DOWN = "reported_down";
    private static final String KEY_PENDING_UP = "pending_up";
    private static final String KEY_PENDING_DOWN = "pending_down";
    private static final String KEY_AUTH_FAILED = "auth_failed";

    // --- Notifications / locks -----------------------------------------
    private static final int NOTIF_ID = 1;
    private static final String CHANNEL_ID = "meta-vpn";
    private static final String CHANNEL_NAME = "Meta VPN";

    private static final long USAGE_REPORT_INTERVAL_MS = 60_000L;
    private static final long RULESET_MAX_AGE_MS = 7L * 24 * 3600 * 1000;
    private static final int HTTP_TIMEOUT_MS = 10_000;
    private static final long RESET_NETWORK_DEBOUNCE_MS = 5_000L;

    private static final String RULESET_IR_GEOSITE_URL =
            "https://raw.githubusercontent.com/Chocolate4U/Iran-sing-box-rules/rule-set/geosite-ir.srs";
    private static final String RULESET_IR_GEOIP_URL =
            "https://raw.githubusercontent.com/Chocolate4U/Iran-sing-box-rules/rule-set/geoip-ir.srs";
    private static final String RULESET_ADS_URL =
            "https://raw.githubusercontent.com/SagerNet/sing-geosite/rule-set/geosite-category-ads-all.srs";

    // --- States ---------------------------------------------------------
    public static final String STATE_DISCONNECTED = "disconnected";
    public static final String STATE_CONNECTING = "connecting";
    public static final String STATE_CONNECTED = "connected";
    public static final String STATE_ERROR = "error";

    // --- Static (process-wide) status snapshot -------------------------
    private static volatile String sState = STATE_DISCONNECTED;
    private static volatile long sUplinkTotal;
    private static volatile long sDownlinkTotal;
    private static volatile long sUplinkRate;
    private static volatile long sDownlinkRate;
    private static volatile String sError;
    private static volatile Double sRemainingGb;

    // --- libbox one-time setup ------------------------------------------
    private static final Object SETUP_LOCK = new Object();
    private static boolean sSetupDone;
    private static String sCommandSecret;

    // --- Instance state --------------------------------------------------
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService usageExecutor = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> usageFuture;

    private CommandServer commandServer;
    private CommandClient commandClient;
    private ParcelFileDescriptor tunFd;
    private PowerManager.WakeLock wakeLock;
    private WifiManager.WifiLock wifiLock;
    private String myTunName;

    private ConnectivityManager.NetworkCallback networkCallback;
    private InterfaceUpdateListener defaultInterfaceListener;
    private long lastResetNetworkMs;

    private ConnectParams currentParams;
    private String currentSingBoxJson;
    private volatile boolean userRequestedStop;
    private volatile boolean usageAuthFailed;

    /** Last totals the status stream reported (for delta computation). */
    private volatile long lastSeenUp;
    private volatile long lastSeenDown;
    /** Totals already reported to the panel. */
    private volatile long lastReportedUp;
    private volatile long lastReportedDown;
    /** Bytes not yet reported (carried across failures / reloads). */
    private volatile long pendingUp;
    private volatile long pendingDown;

    /** Connect parameters, persisted for auto-connect / live reload. */
    public static class ConnectParams {
        public String config; // encrypted /connect `info` blob
        public String serverName = "";
        public String serverId = "";
        public String token = "";
        public boolean adblock;
        public boolean directIr;
        public boolean killSwitch;
        public boolean autoConnect;
    }

    // ------------------------------------------------------------------
    // Static entry points (plugin / boot receiver)
    // ------------------------------------------------------------------

    public static void start(Context context, String config, String serverName, String serverId,
                             String token, boolean adblock, boolean directIr,
                             boolean killSwitch, boolean autoConnect) {
        Intent intent = new Intent(context, MetaVpnService.class);
        intent.setAction(ACTION_START);
        intent.putExtra(EXTRA_CONFIG, config);
        intent.putExtra(EXTRA_SERVER_NAME, serverName);
        intent.putExtra(EXTRA_SERVER_ID, serverId);
        intent.putExtra(EXTRA_TOKEN, token);
        intent.putExtra(EXTRA_ADBLOCK, adblock);
        intent.putExtra(EXTRA_DIRECT_IR, directIr);
        intent.putExtra(EXTRA_KILL_SWITCH, killSwitch);
        intent.putExtra(EXTRA_AUTOCONNECT, autoConnect);
        startServiceCompat(context, intent);
    }

    public static void stop(Context context) {
        Intent intent = new Intent(context, MetaVpnService.class);
        intent.setAction(ACTION_STOP);
        context.startService(intent);
    }

    public static void setOptions(Context context, boolean adblock, boolean directIr, boolean killSwitch) {
        Intent intent = new Intent(context, MetaVpnService.class);
        intent.setAction(ACTION_SET_OPTIONS);
        intent.putExtra(EXTRA_ADBLOCK, adblock);
        intent.putExtra(EXTRA_DIRECT_IR, directIr);
        intent.putExtra(EXTRA_KILL_SWITCH, killSwitch);
        context.startService(intent);
    }

    /** Boot / system-restart path: start only if the stored flags say so. */
    public static void startFromStored(Context context) {
        Intent intent = new Intent(context, MetaVpnService.class);
        intent.setAction(ACTION_START_STORED);
        startServiceCompat(context, intent);
    }

    private static void startServiceCompat(Context context, Intent intent) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(intent);
        } else {
            context.startService(intent);
        }
    }

    /** Current status as JSON (same shape as the plugin's getStatus()). */
    public static JSONObject statusJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("state", sState);
            o.put("uplinkTotal", sUplinkTotal);
            o.put("downlinkTotal", sDownlinkTotal);
            o.put("uplinkRate", sUplinkRate);
            o.put("downlinkRate", sDownlinkRate);
            o.put("error", sError == null ? JSONObject.NULL : sError);
            o.put("remainingGb", sRemainingGb == null ? JSONObject.NULL : sRemainingGb);
        } catch (Exception ignored) {
            // JSONObject.put on primitives does not throw in practice.
        }
        return o;
    }

    public static String currentState() {
        return sState;
    }

    // ------------------------------------------------------------------
    // libbox setup + config validation
    // ------------------------------------------------------------------

    /** One-time libbox setup per process (lazy static guard). */
    public static void ensureSetup(Context context) throws Exception {
        synchronized (SETUP_LOCK) {
            if (sSetupDone) {
                return;
            }
            File base = new File(context.getFilesDir(), "libbox");
            File work = new File(base, "work");
            File temp = new File(context.getCacheDir(), "libbox");
            base.mkdirs();
            work.mkdirs();
            temp.mkdirs();
            SetupOptions opts = new SetupOptions();
            opts.setBasePath(base.getAbsolutePath());
            opts.setWorkingPath(work.getAbsolutePath());
            opts.setTempPath(temp.getAbsolutePath());
            opts.setLogMaxLines(1000);
            opts.setDebug(false);
            opts.setFixAndroidStack(true);
            opts.setCommandServerListenPort(0); // Unix socket at {BasePath}/command.sock
            if (sCommandSecret == null) {
                sCommandSecret = UUID.randomUUID().toString();
            }
            opts.setCommandServerSecret(sCommandSecret);
            opts.setAppVersion("1.0");
            opts.setAppMarketingVersion("1.0");
            Libbox.setup(opts);
            sSetupDone = true;
            Log.i(TAG, "libbox setup done, version=" + Libbox.version());
        }
    }

    public static File workingDir(Context context) {
        return new File(new File(context.getFilesDir(), "libbox"), "work");
    }

    /**
     * Structural validation (translator) + real libbox
     * {@code checkConfig}. Throws on the first problem; a bad server
     * entry fails in the UI, not inside the tunnel.
     */
    public static void validateConfig(String singBoxJson) throws Exception {
        ConfigTranslator.validate(singBoxJson);
        Libbox.checkConfig(singBoxJson);
    }

    // ------------------------------------------------------------------
    // Service lifecycle
    // ------------------------------------------------------------------

    @Override
    public void onCreate() {
        super.onCreate();
        createNotificationChannel();
        loadUsageWatermark();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent == null || intent.getAction() == null) {
            // System restarted the service (START_STICKY): only resume if
            // the user left it connected with auto-connect on.
            executor.execute(() -> {
                ConnectParams stored = readStoredParams(this);
                if (stored != null && stored.autoConnect && stored.config != null) {
                    handleStart(stored);
                } else {
                    stopSelf();
                }
            });
            return START_STICKY;
        }
        String action = intent.getAction();
        if (ACTION_START.equals(action)) {
            // Foreground notification FIRST (the system gives only a few
            // seconds after startForegroundService); heavy work goes to
            // the executor.
            startForegroundCompat(buildNotification("Connecting…"));
            ConnectParams params = paramsFromIntent(intent);
            executor.execute(() -> handleStart(params));
        } else if (ACTION_STOP.equals(action)) {
            executor.execute(() -> handleStop(true));
        } else if (ACTION_SET_OPTIONS.equals(action)) {
            boolean adblock = intent.getBooleanExtra(EXTRA_ADBLOCK, false);
            boolean directIr = intent.getBooleanExtra(EXTRA_DIRECT_IR, false);
            boolean killSwitch = intent.getBooleanExtra(EXTRA_KILL_SWITCH, false);
            executor.execute(() -> handleSetOptions(adblock, directIr, killSwitch));
        } else if (ACTION_START_STORED.equals(action)) {
            startForegroundCompat(buildNotification("Connecting…"));
            executor.execute(() -> {
                ConnectParams stored = readStoredParams(this);
                if (stored != null && stored.autoConnect && stored.config != null) {
                    handleStart(stored);
                } else {
                    stopForeground(true);
                    stopSelf();
                }
            });
        }
        return START_STICKY;
    }

    @Override
    public void onRevoke() {
        Log.i(TAG, "onRevoke: VPN permission revoked by the user/system");
        executor.execute(() -> handleStop(true));
        super.onRevoke();
    }

    @Override
    public void onDestroy() {
        stopUsageReporter();
        closeBoxQuietly();
        closeCommandServerQuietly();
        closeTunQuietly();
        unregisterNetworkCallbackQuietly();
        releaseLocks();
        executor.shutdownNow();
        usageExecutor.shutdownNow();
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // Connect / disconnect / live reload
    // ------------------------------------------------------------------

    private void handleStart(ConnectParams params) {
        if (params == null || params.config == null || params.config.isEmpty()) {
            failWith("No server config — reconnect from the server list.");
            return;
        }
        if (STATE_CONNECTED.equals(sState) && currentParams != null
                && params.config.equals(currentParams.config)) {
            return; // already on this server
        }
        userRequestedStop = false;
        currentParams = params;
        persistParams(params, true);
        setState(STATE_CONNECTING, null);
        acquireLocks();

        try {
            ensureSetup(this);
            downloadRuleSetsBestEffort();

            ConfigTranslator.Options options = new ConfigTranslator.Options(
                    params.adblock, params.directIr, workingDir(this).getAbsolutePath());
            String decrypted = ConfigTranslator.decryptInfo(params.config);
            String singBoxJson = ConfigTranslator.toSingBoxConfig(decrypted, options);
            validateConfig(singBoxJson);
            currentSingBoxJson = singBoxJson;

            // Fresh box for a fresh connect (a previous instance may be
            // half-dead after a kill-switch block or a crash).
            closeBoxQuietly();
            closeCommandClientQuietly();

            if (commandServer == null) {
                commandServer = Libbox.newCommandServer(this, this);
                commandServer.start();
            }
            CommandClientOptions clientOptions = new CommandClientOptions();
            clientOptions.setStatusInterval(1000L);
            clientOptions.addCommand(Libbox.CommandStatus);
            clientOptions.addCommand(Libbox.CommandLog);
            commandClient = Libbox.newCommandClient(this, clientOptions);
            commandClient.connect();

            commandServer.startOrReloadService(singBoxJson, new OverrideOptions());
            startUsageReporter();
            Log.i(TAG, "sing-box service started for server " + params.serverId);
            // State flips to "connected" on the first status with
            // TrafficAvailable (see writeStatus); until then the UI shows
            // "connecting". If the core never reports, the plugin's
            // connect timeout rejects — we never claim "connected" early.
        } catch (Exception e) {
            Log.e(TAG, "start failed", e);
            failWith("Could not start the tunnel: " + e.getMessage());
        }
    }

    private void handleStop(boolean userInitiated) {
        userRequestedStop = true;
        capturePendingDelta();
        if (STATE_CONNECTED.equals(sState) || STATE_CONNECTING.equals(sState)) {
            // Final usage report before the tunnel goes away.
            reportUsageOnce();
        }
        closeBoxQuietly();
        closeCommandClientQuietly();
        closeTunQuietly();
        unregisterNetworkCallbackQuietly();
        stopUsageReporter();
        releaseLocks();
        persistWasConnected(false);
        setState(STATE_DISCONNECTED, null);
        stopForeground(true);
        if (userInitiated) {
            stopSelf();
        }
    }

    private void handleSetOptions(boolean adblock, boolean directIr, boolean killSwitch) {
        if (currentParams != null) {
            currentParams.adblock = adblock;
            currentParams.directIr = directIr;
            currentParams.killSwitch = killSwitch;
            persistParams(currentParams, STATE_CONNECTED.equals(sState)
                    || STATE_CONNECTING.equals(sState));
        }
        if (STATE_ERROR.equals(sState)) {
            // Kill-switch block active: turning the switch off clears it.
            if (!killSwitch) {
                Log.i(TAG, "kill switch disabled while blocked — stopping");
                handleStop(true);
            }
            return;
        }
        if (!STATE_CONNECTED.equals(sState) && !STATE_CONNECTING.equals(sState)) {
            return; // nothing running; options are stored for the next connect
        }
        if (currentParams == null || currentParams.config == null) {
            return;
        }
        try {
            capturePendingDelta();
            ConfigTranslator.Options options = new ConfigTranslator.Options(
                    adblock, directIr, workingDir(this).getAbsolutePath());
            String decrypted = ConfigTranslator.decryptInfo(currentParams.config);
            String singBoxJson = ConfigTranslator.toSingBoxConfig(decrypted, options);
            validateConfig(singBoxJson);
            currentSingBoxJson = singBoxJson;
            if (commandServer != null) {
                commandServer.startOrReloadService(singBoxJson, new OverrideOptions());
            }
            Log.i(TAG, "routing reloaded (adblock=" + adblock + ", directIr=" + directIr + ")");
        } catch (Exception e) {
            Log.e(TAG, "live reload failed", e);
            failWith("Could not apply the new settings: " + e.getMessage());
        }
    }

    /** Unexpected core death (client link dropped, not a user disconnect). */
    private void onUnexpectedDisconnect(String message) {
        if (userRequestedStop || STATE_DISCONNECTED.equals(sState)) {
            return;
        }
        Log.w(TAG, "command client disconnected unexpectedly: " + message);
        if (currentParams != null && currentParams.killSwitch && currentSingBoxJson != null) {
            // Kill switch: keep the TUN up in blocking mode. If the box
            // itself is dead, startOrReloadService throws and we still keep
            // the (unread) TUN fd open — packets go nowhere, i.e. blocked.
            try {
                if (commandServer != null) {
                    commandServer.startOrReloadService(
                            blockingConfig(currentSingBoxJson), new OverrideOptions());
                }
            } catch (Exception e) {
                Log.w(TAG, "could not reload blocking config", e);
            }
            setState(STATE_ERROR, "Connection lost — traffic blocked (kill switch on). "
                    + "Reconnect or turn the kill switch off.");
            updateNotification("Blocked — kill switch on");
        } else {
            setState(STATE_ERROR, message != null && !message.isEmpty()
                    ? "Connection lost: " + message : "Connection lost.");
            handleStop(false);
            // handleStop flips the state to disconnected; restore "error"
            // so getStatus() still reports the failure until the next
            // connect/disconnect call.
            setState(STATE_ERROR, sError);
            stopForeground(true);
            stopSelf();
        }
    }

    private void failWith(String message) {
        closeBoxQuietly();
        closeCommandClientQuietly();
        closeTunQuietly();
        stopUsageReporter();
        releaseLocks();
        persistWasConnected(false);
        setState(STATE_ERROR, message);
        updateNotification("Connection failed");
        stopForeground(true);
        stopSelf();
    }

    // --- small lifecycle helpers ---------------------------------------

    private void closeBoxQuietly() {
        try {
            if (commandServer != null) {
                commandServer.closeService();
            }
        } catch (Exception e) {
            Log.w(TAG, "closeService failed", e);
        }
    }

    private void closeCommandClientQuietly() {
        try {
            if (commandClient != null) {
                commandClient.disconnect();
            }
        } catch (Exception e) {
            Log.w(TAG, "command client disconnect failed", e);
        }
        commandClient = null;
    }

    private void closeCommandServerQuietly() {
        try {
            if (commandServer != null) {
                commandServer.close();
            }
        } catch (Exception e) {
            Log.w(TAG, "command server close failed", e);
        }
        commandServer = null;
    }

    private void closeTunQuietly() {
        if (tunFd != null) {
            try {
                tunFd.close();
            } catch (Exception ignored) {
            }
            tunFd = null;
        }
    }

    private void unregisterNetworkCallbackQuietly() {
        if (networkCallback != null) {
            try {
                ConnectivityManager cm =
                        (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
                if (cm != null) {
                    cm.unregisterNetworkCallback(networkCallback);
                }
            } catch (Exception ignored) {
            }
            networkCallback = null;
            defaultInterfaceListener = null;
        }
    }

    private void acquireLocks() {
        try {
            if (wakeLock == null) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "MetaVpn:WakeLock");
                wakeLock.setReferenceCounted(false);
            }
            if (!wakeLock.isHeld()) {
                wakeLock.acquire();
            }
            if (wifiLock == null) {
                WifiManager wm = (WifiManager) getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                wifiLock = wm.createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MetaVpn:WifiLock");
                wifiLock.setReferenceCounted(false);
            }
            if (!wifiLock.isHeld()) {
                wifiLock.acquire();
            }
        } catch (Exception e) {
            Log.w(TAG, "could not acquire wake/wifi locks", e);
        }
    }

    private void releaseLocks() {
        try {
            if (wakeLock != null && wakeLock.isHeld()) {
                wakeLock.release();
            }
        } catch (Exception ignored) {
        }
        try {
            if (wifiLock != null && wifiLock.isHeld()) {
                wifiLock.release();
            }
        } catch (Exception ignored) {
        }
    }

    private void setState(String state, String error) {
        sState = state;
        if (error != null) {
            sError = error;
        } else if (STATE_CONNECTED.equals(state) || STATE_CONNECTING.equals(state)) {
            sError = null;
        }
        if (STATE_DISCONNECTED.equals(state)) {
            sUplinkRate = 0;
            sDownlinkRate = 0;
        }
        broadcastStatus();
    }

    private void broadcastStatus() {
        try {
            Intent intent = new Intent(STATUS_ACTION);
            intent.setPackage(getPackageName());
            intent.putExtra(STATUS_EXTRA, statusJson().toString());
            sendBroadcast(intent);
        } catch (Exception e) {
            Log.w(TAG, "status broadcast failed", e);
        }
    }

    // ------------------------------------------------------------------
    // CommandServerHandler
    // ------------------------------------------------------------------

    @Override
    public void serviceStop() throws Exception {
        // A remote client asked the daemon to stop; treat as a user stop.
        executor.execute(() -> handleStop(true));
    }

    @Override
    public void serviceReload() throws Exception {
        executor.execute(() -> {
            if (currentParams != null) {
                handleSetOptions(currentParams.adblock, currentParams.directIr, currentParams.killSwitch);
            }
        });
    }

    @Override
    public SystemProxyStatus getSystemProxyStatus() throws Exception {
        SystemProxyStatus status = new SystemProxyStatus();
        status.setAvailable(false);
        status.setEnabled(false);
        return status;
    }

    @Override
    public void setSystemProxyEnabled(boolean enabled) throws Exception {
        // The app does not manage the system proxy; nothing to do.
    }

    @Override
    public void triggerNativeCrash() throws Exception {
        throw new Exception("native crash trigger is not supported");
    }

    @Override
    public void writeDebugMessage(String message) {
        Log.d(TAG, "libbox: " + message);
    }

    @Override
    public int connectSSHAgent() throws Exception {
        throw new Exception("SSH agent is not supported");
    }

    // ------------------------------------------------------------------
    // CommandClientHandler — traffic is the status stream
    // ------------------------------------------------------------------

    @Override
    public void connected() {
        Log.i(TAG, "command client connected");
    }

    @Override
    public void disconnected(String message) {
        executor.execute(() -> onUnexpectedDisconnect(message));
    }

    @Override
    public void setDefaultLogLevel(int level) {
        // Not used; log level is fixed to warn in the generated config.
    }

    @Override
    public void clearLogs() {
    }

    @Override
    public void writeLogs(LogIterator messageList) {
        // Drain fully so the Go side never blocks on us.
        try {
            while (messageList != null && messageList.hasNext()) {
                LogEntry entry = messageList.next();
                if (entry != null) {
                    Log.d(TAG, "core[" + entry.getLevel() + "]: " + entry.getMessage());
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "draining logs failed", e);
        }
    }

    @Override
    public void writeStatus(StatusMessage message) {
        if (message == null) {
            return;
        }
        sUplinkRate = message.getUplink();
        sDownlinkRate = message.getDownlink();
        sUplinkTotal = message.getUplinkTotal();
        sDownlinkTotal = message.getDownlinkTotal();
        lastSeenUp = sUplinkTotal;
        lastSeenDown = sDownlinkTotal;
        if (message.getTrafficAvailable() && STATE_CONNECTING.equals(sState)) {
            setState(STATE_CONNECTED, null);
            updateNotification("Connected"
                    + (currentParams != null && !currentParams.serverName.isEmpty()
                    ? " — " + currentParams.serverName : ""));
            Log.i(TAG, "connected (first TrafficAvailable status)");
        } else if (STATE_CONNECTED.equals(sState)) {
            broadcastStatus(); // 1 s tick for the live speed readout
        }
    }

    @Override
    public void writeGroups(OutboundGroupIterator message) {
    }

    @Override
    public void writeOutbounds(OutboundGroupItemIterator message) {
    }

    @Override
    public void initializeClashMode(StringIterator modeList, String currentMode) {
    }

    @Override
    public void updateClashMode(String newMode) {
    }

    @Override
    public void writeConnectionEvents(ConnectionEvents events) {
    }

    // ------------------------------------------------------------------
    // PlatformInterface
    // ------------------------------------------------------------------

    @Override
    public LocalDNSTransport localDNSTransport() {
        return null; // system DNS is used via the TUN DNS address
    }

    @Override
    public boolean usePlatformAutoDetectInterfaceControl() {
        return true;
    }

    @Override
    public void autoDetectInterfaceControl(int fd) throws Exception {
        // Keeps sing-box's outbound sockets OUT of the TUN; without this
        // the dials loop back into the tunnel and nothing connects.
        if (!protect(fd)) {
            throw new Exception("VpnService.protect() failed for fd " + fd);
        }
    }

    @Override
    public int openTun(TunOptions options) throws Exception {
        // Builder is a non-static inner class of VpnService: no-arg
        // construction from inside the service (NOT new Builder(this)).
        VpnService.Builder builder = new VpnService.Builder();
        builder.setSession("Meta VPN");
        int mtu = options.getMTU() > 0 ? options.getMTU() : ConfigTranslator.TUN_MTU;
        builder.setMtu(mtu);
        builder.setBlocking(false); // REQUIRED: libbox needs a non-blocking fd

        boolean addedAddress = false;
        for (RoutePrefix p : drainPrefixes(options.getInet4Address())) {
            builder.addAddress(p.address(), p.prefix());
            addedAddress = true;
        }
        for (RoutePrefix p : drainPrefixes(options.getInet6Address())) {
            builder.addAddress(p.address(), p.prefix());
            addedAddress = true;
        }
        if (!addedAddress) {
            builder.addAddress("172.19.0.1", 30);
        }

        boolean addedRoute = false;
        for (RoutePrefix p : drainPrefixes(options.getInet4RouteAddress())) {
            builder.addRoute(p.address(), p.prefix());
            addedRoute = true;
        }
        for (RoutePrefix p : drainPrefixes(options.getInet6RouteAddress())) {
            builder.addRoute(p.address(), p.prefix());
            addedRoute = true;
        }
        if (!addedRoute) {
            builder.addRoute("0.0.0.0", 0);
        }

        List<String> dnsServers = new ArrayList<>();
        try {
            dnsServers = drainStrings(options.getDNSServerAddress());
        } catch (Exception e) {
            Log.w(TAG, "TunOptions DNS servers unavailable", e);
        }
        if (dnsServers.isEmpty()) {
            dnsServers.add(ConfigTranslator.TUN_DNS);
        }
        for (String dns : dnsServers) {
            try {
                builder.addDnsServer(dns);
            } catch (Exception ignored) {
                // e.g. a malformed address from the core; TUN DNS fallback above covers us
            }
        }

        // Never route our own app through the tunnel (loop prevention,
        // belt-and-braces alongside protect()).
        builder.addDisallowedApplication(getPackageName());
        for (String pkg : drainStringsSafe(options.getIncludePackage())) {
            try {
                builder.addAllowedApplication(pkg);
            } catch (Exception ignored) {
            }
        }
        for (String pkg : drainStringsSafe(options.getExcludePackage())) {
            try {
                builder.addDisallowedApplication(pkg);
            } catch (Exception ignored) {
            }
        }

        ParcelFileDescriptor pfd = builder.establish();
        if (pfd == null) {
            throw new IllegalStateException("VpnService not prepared (establish() returned null)");
        }
        closeTunQuietly();
        tunFd = pfd;
        return pfd.detachFd(); // libbox dups the fd internally; we keep ownership
    }

    @Override
    public ConnectionOwner findConnectionOwner(int ipProtocol, String sourceAddress, int sourcePort,
                                               String destinationAddress, int destinationPort)
            throws Exception {
        // Per-connection app attribution is not implemented; a stub error
        // is tolerated by the core.
        throw new Exception("find connection owner is not implemented");
    }

    @Override
    public void startDefaultInterfaceMonitor(InterfaceUpdateListener listener) throws Exception {
        // CRITICAL: without a real default interface reported, libbox fails
        // outbound dials with "no available network interface" (proven in
        // SPIKE-001). Register a NetworkCallback and forward every change.
        defaultInterfaceListener = listener;
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            throw new Exception("ConnectivityManager unavailable");
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                reportDefaultInterface();
                noteNetworkChanged();
            }

            @Override
            public void onLost(Network network) {
                reportDefaultInterface();
                noteNetworkChanged();
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                reportDefaultInterface();
            }

            @Override
            public void onLinkPropertiesChanged(Network network, LinkProperties props) {
                reportDefaultInterface();
            }
        };
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            cm.registerDefaultNetworkCallback(networkCallback);
        } else {
            NetworkRequest request = new NetworkRequest.Builder()
                    .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    .build();
            cm.registerNetworkCallback(request, networkCallback);
        }
        reportDefaultInterface();
        if (commandServer != null) {
            commandServer.updateWIFIState();
        }
    }

    @Override
    public void closeDefaultInterfaceMonitor(InterfaceUpdateListener listener) throws Exception {
        unregisterNetworkCallbackQuietly();
    }

    private void reportDefaultInterface() {
        InterfaceUpdateListener listener = defaultInterfaceListener;
        if (listener == null) {
            return;
        }
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) {
                return;
            }
            Network active = cm.getActiveNetwork();
            if (active == null) {
                return;
            }
            LinkProperties props = cm.getLinkProperties(active);
            if (props == null) {
                return;
            }
            String name = props.getInterfaceName();
            if (name == null || name.isEmpty()) {
                return;
            }
            int index = 0;
            try {
                java.net.NetworkInterface nif = java.net.NetworkInterface.getByName(name);
                if (nif != null) {
                    index = nif.getIndex();
                }
            } catch (Exception ignored) {
            }
            NetworkCapabilities caps = cm.getNetworkCapabilities(active);
            boolean expensive = caps == null
                    || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED);
            // "Constrained" here = the network is restricted (e.g. Data
            // Saver): NOT_RESTRICTED is the closest Android capability.
            boolean constrained = caps != null
                    && !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED);
            listener.updateDefaultInterface(name, index, expensive, constrained);
            listener.updateNetworkPath("");
        } catch (Exception e) {
            Log.w(TAG, "reporting default interface failed", e);
        }
    }

    private void noteNetworkChanged() {
        if (!STATE_CONNECTED.equals(sState) || commandServer == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastResetNetworkMs < RESET_NETWORK_DEBOUNCE_MS) {
            return;
        }
        lastResetNetworkMs = now;
        try {
            commandServer.resetNetwork();
            commandServer.updateWIFIState();
        } catch (Exception e) {
            Log.w(TAG, "resetNetwork failed", e);
        }
    }

    @Override
    public NetworkInterfaceIterator getInterfaces() throws Exception {
        List<NetworkInterface> out = new ArrayList<>();
        Enumeration<java.net.NetworkInterface> ifs = java.net.NetworkInterface.getNetworkInterfaces();
        if (ifs == null) {
            return new NetworkInterfaceListIterator(out);
        }
        while (ifs.hasMoreElements()) {
            java.net.NetworkInterface nif = ifs.nextElement();
            try {
                if (myTunName != null && myTunName.equals(nif.getName())) {
                    continue; // never report our own TUN back to the core
                }
                NetworkInterface ni = new NetworkInterface();
                ni.setIndex(nif.getIndex());
                ni.setMTU(nif.getMTU());
                ni.setName(nif.getName());
                List<String> addresses = new ArrayList<>();
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    InetAddress addr = ia.getAddress();
                    if (addr == null) {
                        continue;
                    }
                    String ip = addr.getHostAddress();
                    if (ip == null) {
                        continue;
                    }
                    // Strip IPv6 zone suffixes (fe80::…%eth0): libbox
                    // PANICS on netip.ParsePrefix("fe80::...%eth0/64").
                    int pct = ip.indexOf('%');
                    if (pct >= 0) {
                        ip = ip.substring(0, pct);
                    }
                    addresses.add(ip + "/" + ia.getNetworkPrefixLength());
                }
                ni.setAddresses(new ListStringIterator(addresses));
                ni.setFlags(0);
                ni.setType(interfaceType(nif.getName()));
                ni.setDNSServer(new ListStringIterator(Collections.<String>emptyList()));
                ni.setGateway(new ListStringIterator(Collections.<String>emptyList()));
                ni.setMetered(false);
                out.add(ni);
            } catch (Exception e) {
                Log.w(TAG, "skipping interface " + nif.getName(), e);
            }
        }
        return new NetworkInterfaceListIterator(out);
    }

    private int interfaceType(String name) {
        if (name == null) {
            return Libbox.InterfaceTypeOther;
        }
        if (name.startsWith("wlan") || name.startsWith("wifi")) {
            return Libbox.InterfaceTypeWIFI;
        }
        if (name.startsWith("rmnet") || name.startsWith("ccmni") || name.startsWith("wwan")) {
            return Libbox.InterfaceTypeCellular;
        }
        if (name.startsWith("eth")) {
            return Libbox.InterfaceTypeEthernet;
        }
        return Libbox.InterfaceTypeOther;
    }

    @Override
    public boolean underNetworkExtension() {
        return false;
    }

    @Override
    public boolean includeAllNetworks() {
        return false;
    }

    @Override
    public WIFIState readWIFIState() {
        try {
            WifiManager wm = (WifiManager) getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo info = wm.getConnectionInfo();
                if (info != null) {
                    String ssid = info.getSSID();
                    if (ssid == null || "<unknown ssid>".equals(ssid)) {
                        ssid = "";
                    } else if (ssid.length() >= 2 && ssid.startsWith("\"") && ssid.endsWith("\"")) {
                        ssid = ssid.substring(1, ssid.length() - 1);
                    }
                    String bssid = info.getBSSID();
                    if (bssid == null) {
                        bssid = "";
                    }
                    return Libbox.newWIFIState(ssid, bssid);
                }
            }
        } catch (Exception ignored) {
        }
        return Libbox.newWIFIState("", "");
    }

    @Override
    public void clearDNSCache() {
        // No app-level DNS cache to flush.
    }

    @Override
    public void sendNotification(io.nekohasekai.libbox.Notification notification) throws Exception {
        if (notification == null) {
            return;
        }
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) {
                return;
            }
            String text = notification.getBody() != null && !notification.getBody().isEmpty()
                    ? notification.getBody()
                    : notification.getTitle();
            if (text == null || text.isEmpty()) {
                return;
            }
            Notification n = buildNotification(text);
            nm.notify(notification.getIdentifier(), notification.getTypeID(), n);
        } catch (Exception e) {
            Log.w(TAG, "forwarding libbox notification failed", e);
        }
    }

    @Override
    public void cancelNotification(String identifier, int typeID) throws Exception {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(identifier, typeID);
            }
        } catch (Exception ignored) {
        }
    }

    @Override
    public void startNeighborMonitor(NeighborUpdateListener listener) throws Exception {
        // No-op on Android.
    }

    @Override
    public void closeNeighborMonitor(NeighborUpdateListener listener) throws Exception {
        // No-op on Android.
    }

    @Override
    public void registerMyInterface(String name) {
        myTunName = name;
    }

    @Override
    public boolean usePlatformShell() {
        return false;
    }

    @Override
    public void checkPlatformShell() throws Exception {
        throw new Exception("platform shell is not supported");
    }

    @Override
    public ShellSession openShellSession(PlatformUser user, String command, StringIterator environ,
                                         String term, int rows, int cols) throws Exception {
        throw new Exception("platform shell is not supported");
    }

    @Override
    public PlatformUser lookupUser(String username) throws Exception {
        throw new Exception("user lookup is not supported");
    }

    @Override
    public String lookupSFTPServer() throws Exception {
        throw new Exception("SFTP server lookup is not supported");
    }

    @Override
    public String readSystemSSHHostKey() throws Exception {
        throw new Exception("system SSH host key is not available");
    }

    @Override
    public String tailscaleHostname() {
        return "";
    }

    @Override
    public boolean usePlatformBridge() {
        return false;
    }

    @Override
    public BridgeSession createBridge(BridgeOptions options) throws Exception {
        throw new Exception("platform bridge is not supported");
    }

    // ------------------------------------------------------------------
    // Usage metering (native — survives the UI being gone)
    // ------------------------------------------------------------------

    private void startUsageReporter() {
        stopUsageReporter();
        usageAuthFailed = false;
        usageFuture = usageExecutor.scheduleAtFixedRate(() -> {
            try {
                reportUsageOnce();
            } catch (Exception e) {
                Log.w(TAG, "usage report failed", e);
            }
        }, USAGE_REPORT_INTERVAL_MS, USAGE_REPORT_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private void stopUsageReporter() {
        if (usageFuture != null) {
            usageFuture.cancel(false);
            usageFuture = null;
        }
    }

    /** Moves the unreported delta into the pending bucket (reloads etc.). */
    private void capturePendingDelta() {
        long up = Math.max(0L, lastSeenUp - lastReportedUp);
        long down = Math.max(0L, lastSeenDown - lastReportedDown);
        if (up > 0 || down > 0) {
            pendingUp += up;
            pendingDown += down;
            // Totals reset on the next start/reload; re-base so the delta
            // is not counted twice.
            lastReportedUp = lastSeenUp;
            lastReportedDown = lastSeenDown;
            persistUsageWatermark();
        }
    }

    /**
     * Reports the delta (bytes since the last successful report) to the
     * panel. Never re-reports, never drops silently: on failure the delta
     * stays pending for the next attempt. On 401 reporting stops (the
     * token is dead) but the pending bytes are kept for the next connect
     * with a fresh token.
     */
    /**
     * Remaining GB to report to the UI from a /profile/set-usage auth_user.
     * Returns null for unlimited plans (is_unlimited) or when the panel sent
     * no number — the app shows نامحدود. A metered user with 0 GB left
     * returns 0.0 (a real value, distinct from unlimited null).
     * Pure org.json — unit-tested on the host JVM (MetaVpnServiceTest).
     */
    static Double parseRemainingGb(JSONObject authUser) {
        if (authUser == null) return null;
        if (authUser.optBoolean("is_unlimited", false)) return null;
        double remaining = authUser.optDouble("remaining_gb", Double.NaN);
        return Double.isNaN(remaining) ? null : remaining;
    }

    private void reportUsageOnce() {
        if (currentParams == null || currentParams.token == null || currentParams.token.isEmpty()) {
            return;
        }
        if (usageAuthFailed) {
            return;
        }
        long up = Math.max(0L, lastSeenUp - lastReportedUp) + pendingUp;
        long down = Math.max(0L, lastSeenDown - lastReportedDown) + pendingDown;
        if (up <= 0 && down <= 0) {
            return;
        }
        try {
            JSONObject body = new JSONObject();
            body.put("download_bytes", down);
            body.put("upload_bytes", up);
            JSONObject response = postUsage(currentParams.token, body.toString());
            // Success: advance the watermark past everything reported.
            lastReportedUp = lastSeenUp;
            lastReportedDown = lastSeenDown;
            pendingUp = 0;
            pendingDown = 0;
            JSONObject authUser = response != null ? response.optJSONObject("auth_user") : null;
            if (authUser != null) {
                // Unlimited plans report remaining_gb null (never 0) — the
                // app shows نامحدود. A null here also clears a stale metered
                // value if the user switched to unlimited mid-process.
                Double remaining = parseRemainingGb(authUser);
                if (remaining == null) {
                    if (sRemainingGb != null) {
                        sRemainingGb = null;
                        broadcastStatus();
                    }
                } else if (!remaining.equals(sRemainingGb)) {
                    sRemainingGb = remaining;
                    broadcastStatus();
                }
            }
            persistUsageWatermark();
            Log.i(TAG, "usage reported: +" + up + " up / +" + down + " down bytes");
        } catch (UsageAuthException e) {
            usageAuthFailed = true;
            stopUsageReporter();
            // Keep pending bytes (persisted) for the next connect.
            persistUsageWatermark();
            Log.w(TAG, "usage reporting stopped: token rejected (401)");
        } catch (Exception e) {
            // Network/server error: carry the delta as pending.
            pendingUp += Math.max(0L, lastSeenUp - lastReportedUp);
            pendingDown += Math.max(0L, lastSeenDown - lastReportedDown);
            lastReportedUp = lastSeenUp;
            lastReportedDown = lastSeenDown;
            persistUsageWatermark();
            Log.w(TAG, "usage report failed, delta kept pending: " + e.getMessage());
        }
    }

    private static class UsageAuthException extends Exception {
        UsageAuthException(String message) {
            super(message);
        }
    }

    private JSONObject postUsage(String token, String jsonBody) throws Exception {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(ConfigTranslator.USAGE_URL);
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(HTTP_TIMEOUT_MS);
            conn.setReadTimeout(HTTP_TIMEOUT_MS);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json");
            conn.setRequestProperty("Authorization", "Bearer " + token);
            byte[] bytes = jsonBody.getBytes("UTF-8");
            conn.setFixedLengthStreamingMode(bytes.length);
            OutputStream out = conn.getOutputStream();
            out.write(bytes);
            out.flush();
            out.close();
            int code = conn.getResponseCode();
            if (code == 401 || code == 403) {
                throw new UsageAuthException("HTTP " + code);
            }
            InputStream in = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            String response = in != null ? readAll(in) : "";
            if (code < 200 || code >= 300) {
                throw new Exception("usage endpoint HTTP " + code + ": " + response);
            }
            return new JSONObject(response);
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    private static String readAll(InputStream in) throws Exception {
        StringBuilder sb = new StringBuilder();
        byte[] buffer = new byte[4096];
        int n;
        while ((n = in.read(buffer)) != -1) {
            sb.append(new String(buffer, 0, n, "UTF-8"));
        }
        return sb.toString();
    }

    private void loadUsageWatermark() {
        SharedPreferences prefs = getSharedPreferences(PREFS_USAGE, MODE_PRIVATE);
        lastReportedUp = prefs.getLong(KEY_REPORTED_UP, 0L);
        lastReportedDown = prefs.getLong(KEY_REPORTED_DOWN, 0L);
        pendingUp = prefs.getLong(KEY_PENDING_UP, 0L);
        pendingDown = prefs.getLong(KEY_PENDING_DOWN, 0L);
        usageAuthFailed = prefs.getBoolean(KEY_AUTH_FAILED, false);
    }

    private void persistUsageWatermark() {
        getSharedPreferences(PREFS_USAGE, MODE_PRIVATE).edit()
                .putLong(KEY_REPORTED_UP, lastReportedUp)
                .putLong(KEY_REPORTED_DOWN, lastReportedDown)
                .putLong(KEY_PENDING_UP, pendingUp)
                .putLong(KEY_PENDING_DOWN, pendingDown)
                .putBoolean(KEY_AUTH_FAILED, usageAuthFailed)
                .apply();
    }

    // ------------------------------------------------------------------
    // Rule-set downloads (best effort — never blocks connect)
    // ------------------------------------------------------------------

    private void downloadRuleSetsBestEffort() {
        File dir = workingDir(this);
        dir.mkdirs();
        downloadRuleSet(RULESET_IR_GEOSITE_URL, new File(dir, ConfigTranslator.RULESET_GEOSITE_IR));
        downloadRuleSet(RULESET_IR_GEOIP_URL, new File(dir, ConfigTranslator.RULESET_GEOIP_IR));
        downloadRuleSet(RULESET_ADS_URL, new File(dir, ConfigTranslator.RULESET_ADS));
    }

    private void downloadRuleSet(String url, File dest) {
        try {
            if (dest.isFile() && System.currentTimeMillis() - dest.lastModified() < RULESET_MAX_AGE_MS) {
                return; // fresh cache
            }
            HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(HTTP_TIMEOUT_MS);
            conn.setReadTimeout(HTTP_TIMEOUT_MS);
            conn.setRequestProperty("User-Agent", "MetaVPN/1.0");
            int code = conn.getResponseCode();
            if (code != 200) {
                Log.w(TAG, "rule-set download HTTP " + code + " for " + url);
                conn.disconnect();
                return;
            }
            File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
            InputStream in = conn.getInputStream();
            OutputStream out = new FileOutputStream(tmp);
            byte[] buffer = new byte[8192];
            int n;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
            }
            out.close();
            in.close();
            conn.disconnect();
            if (!tmp.renameTo(dest)) {
                tmp.delete();
                Log.w(TAG, "could not install rule set " + dest.getName());
            } else {
                Log.i(TAG, "rule set cached: " + dest.getName());
            }
        } catch (Exception e) {
            // Never block connect on this — the translator falls back to
            // inline domain_suffix rules.
            Log.w(TAG, "rule-set download failed for " + url + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------
    // Kill-switch blocking config
    // ------------------------------------------------------------------

    /** Same config with route.final = block (traffic goes nowhere). */
    static String blockingConfig(String singBoxJson) {
        try {
            JSONObject config = new JSONObject(singBoxJson);
            JSONObject route = config.optJSONObject("route");
            if (route == null) {
                route = new JSONObject();
                config.put("route", route);
            }
            route.put("final", "block");
            return config.toString();
        } catch (Exception e) {
            Log.w(TAG, "blocking config build failed, using minimal block config", e);
            return "{\"log\":{\"level\":\"warn\"},\"inbounds\":[],\"outbounds\":"
                    + "[{\"type\":\"block\",\"tag\":\"block\"}],"
                    + "\"route\":{\"final\":\"block\"}}";
        }
    }

    // ------------------------------------------------------------------
    // Foreground notification
    // ------------------------------------------------------------------

    private void createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null && nm.getNotificationChannel(CHANNEL_ID) == null) {
                NotificationChannel channel = new NotificationChannel(
                        CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_LOW);
                channel.setDescription("Meta VPN tunnel status");
                nm.createNotificationChannel(channel);
            }
        }
    }

    private Notification buildNotification(String text) {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        PendingIntent pending = PendingIntent.getActivity(this, 0, intent, flags);
        Notification.Builder builder;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            builder = new Notification.Builder(this, CHANNEL_ID);
        } else {
            builder = new Notification.Builder(this);
        }
        return builder
                .setContentTitle("Meta VPN")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentIntent(pending)
                .setOngoing(true)
                .build();
    }

    private void updateNotification(String text) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.notify(NOTIF_ID, buildNotification(text));
            }
        } catch (Exception e) {
            Log.w(TAG, "notification update failed", e);
        }
    }

    /**
     * Foreground entry with the Android 14+ specialUse type (API 29+);
     * plain 2-arg form below that. Named differently from the framework's
     * {@code startForeground} on purpose — overriding it private would be
     * a compile error (weaker access than the public framework method).
     */
    private void startForegroundCompat(Notification notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIF_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            startForeground(NOTIF_ID, notification);
        }
    }

    // ------------------------------------------------------------------
    // Persisted connect params (auto-connect / boot)
    // ------------------------------------------------------------------

    private ConnectParams paramsFromIntent(Intent intent) {
        ConnectParams p = new ConnectParams();
        p.config = intent.getStringExtra(EXTRA_CONFIG);
        p.serverName = intent.getStringExtra(EXTRA_SERVER_NAME);
        p.serverId = intent.getStringExtra(EXTRA_SERVER_ID);
        p.token = intent.getStringExtra(EXTRA_TOKEN);
        p.adblock = intent.getBooleanExtra(EXTRA_ADBLOCK, false);
        p.directIr = intent.getBooleanExtra(EXTRA_DIRECT_IR, false);
        p.killSwitch = intent.getBooleanExtra(EXTRA_KILL_SWITCH, false);
        p.autoConnect = intent.getBooleanExtra(EXTRA_AUTOCONNECT, true);
        if (p.serverName == null) {
            p.serverName = "";
        }
        if (p.serverId == null) {
            p.serverId = "";
        }
        if (p.token == null) {
            p.token = "";
        }
        return p;
    }

    private void persistParams(ConnectParams p, boolean wasConnected) {
        getSharedPreferences(PREFS_PERSIST, MODE_PRIVATE).edit()
                .putString(KEY_CONFIG, p.config)
                .putString(KEY_SERVER_NAME, p.serverName)
                .putString(KEY_SERVER_ID, p.serverId)
                .putString(KEY_TOKEN, p.token)
                .putBoolean(KEY_ADBLOCK, p.adblock)
                .putBoolean(KEY_DIRECT_IR, p.directIr)
                .putBoolean(KEY_KILL_SWITCH, p.killSwitch)
                .putBoolean(KEY_AUTOCONNECT, p.autoConnect)
                .putBoolean(KEY_WAS_CONNECTED, wasConnected)
                .apply();
    }

    private void persistWasConnected(boolean wasConnected) {
        getSharedPreferences(PREFS_PERSIST, MODE_PRIVATE).edit()
                .putBoolean(KEY_WAS_CONNECTED, wasConnected)
                .apply();
    }

    static ConnectParams readStoredParams(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_PERSIST, MODE_PRIVATE);
        if (!prefs.getBoolean(KEY_WAS_CONNECTED, false)) {
            return null;
        }
        String config = prefs.getString(KEY_CONFIG, null);
        if (config == null || config.isEmpty()) {
            return null;
        }
        ConnectParams p = new ConnectParams();
        p.config = config;
        p.serverName = prefs.getString(KEY_SERVER_NAME, "");
        p.serverId = prefs.getString(KEY_SERVER_ID, "");
        p.token = prefs.getString(KEY_TOKEN, "");
        p.adblock = prefs.getBoolean(KEY_ADBLOCK, false);
        p.directIr = prefs.getBoolean(KEY_DIRECT_IR, false);
        p.killSwitch = prefs.getBoolean(KEY_KILL_SWITCH, false);
        p.autoConnect = prefs.getBoolean(KEY_AUTOCONNECT, true);
        return p;
    }

    // ------------------------------------------------------------------
    // Iterator helpers (libbox Go interfaces implemented in Java)
    // ------------------------------------------------------------------

    private static List<RoutePrefix> drainPrefixes(RoutePrefixIterator it) {
        List<RoutePrefix> out = new ArrayList<>();
        try {
            while (it != null && it.hasNext()) {
                RoutePrefix p = it.next();
                if (p != null) {
                    out.add(p);
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    private static List<String> drainStrings(StringIterator it) throws Exception {
        List<String> out = new ArrayList<>();
        if (it == null) {
            return out;
        }
        while (it.hasNext()) {
            String s = it.next();
            if (s != null && !s.isEmpty()) {
                out.add(s);
            }
        }
        return out;
    }

    private static List<String> drainStringsSafe(StringIterator it) {
        try {
            return drainStrings(it);
        } catch (Exception ignored) {
            return new ArrayList<>();
        }
    }

    /** Java implementation of libbox's StringIterator. */
    private static final class ListStringIterator implements StringIterator {
        private final List<String> values;
        private int pos;

        ListStringIterator(List<String> values) {
            this.values = values != null ? values : new ArrayList<>();
        }

        @Override
        public int len() {
            return values.size();
        }

        @Override
        public boolean hasNext() {
            return pos < values.size();
        }

        @Override
        public String next() {
            return pos < values.size() ? values.get(pos++) : "";
        }
    }

    /** Java implementation of libbox's NetworkInterfaceIterator. */
    private static final class NetworkInterfaceListIterator implements NetworkInterfaceIterator {
        private final List<NetworkInterface> values;
        private int pos;

        NetworkInterfaceListIterator(List<NetworkInterface> values) {
            this.values = values != null ? values : new ArrayList<>();
        }

        @Override
        public boolean hasNext() {
            return pos < values.size();
        }

        @Override
        public NetworkInterface next() {
            return pos < values.size() ? values.get(pos++) : null;
        }
    }
}
