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
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.NetworkRequest;
import android.net.VpnService;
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
import java.net.URL;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import com.meta.vpn.xray.xraymobile.SocketProtector;
import com.meta.vpn.xray.xraymobile.XrayPoint;
import com.meta.vpn.xray.xraymobile.Xraymobile;

/**
 * MetaVpnService — the native tunnel.
 *
 * <p>Owns the {@link VpnService} TUN and one {@link XrayPoint}
 * (Xray-core v26.11.9 via the {@code metavpn/xraymobile} gomobile
 * wrapper) per connection, plus the 1&nbsp;s stats poller that feeds
 * live traffic counters to the UI. Also owns usage metering (native, so
 * it survives the UI being gone), geodata downloads, the kill switch
 * and the network-change restart.</p>
 *
 * <p>Talked to from the outside only via intents ({@link #start},
 * {@link #stop}, {@link #setOptions}, {@link #startFromStored}) and via
 * the static status snapshot ({@link #statusJson()}) + the
 * {@code com.meta.vpn.VPN_STATUS} broadcast. The Capacitor plugin
 * ({@link MetaVpnPlugin}) is a thin bridge over these.</p>
 *
 * <p>Connect flow (note the ordering): the TUN is established FIRST,
 * then the config is built and the point created — the frozen
 * {@code NewXrayPoint(config, tunFd, assetPath)} API stores the fd
 * for {@code RunLoop}, so a real fd cannot exist before the TUN is
 * established. A bad config therefore fails <i>after</i> a transient
 * TUN exists, but {@link #failWith} closes that TUN immediately, so no
 * tunnel is ever left behind and the user-visible behaviour is the
 * same as failing before it: connect rejects with an error, the UI
 * stays disconnected.</p>
 *
 * <p>Usage metering counts from the point's stats counters, which
 * restart at 0 on every (re)start — so every restart first moves the
 * unreported delta into the pending bucket and re-bases the counters
 * (see {@link #resetSessionTotals}). Displayed session totals stay
 * continuous across reloads via the {@code sessionBase} offsets.</p>
 */
public class MetaVpnService extends VpnService {

    private static final String TAG = "MetaVpnService";

    // --- Intents ------------------------------------------------------
    public static final String ACTION_START = "com.meta.vpn.action.START";
    public static final String ACTION_STOP = "com.meta.vpn.action.STOP";
    public static final String ACTION_SET_OPTIONS = "com.meta.vpn.action.SET_OPTIONS";
    public static final String ACTION_START_STORED = "com.meta.vpn.action.START_STORED";
    public static final String ACTION_SET_SPLIT_BYPASS = "com.meta.vpn.action.SET_SPLIT_BYPASS";

    public static final String EXTRA_CONFIG = "config";
    public static final String EXTRA_SERVER_NAME = "serverName";
    public static final String EXTRA_SERVER_ID = "serverId";
    public static final String EXTRA_TOKEN = "token";
    public static final String EXTRA_ADBLOCK = "adblock";
    public static final String EXTRA_DIRECT_IR = "directIr";
    public static final String EXTRA_KILL_SWITCH = "killSwitch";
    public static final String EXTRA_AUTOCONNECT = "autoConnect";
    public static final String EXTRA_SPLIT_BYPASS = "splitBypass";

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
    private static final String KEY_SPLIT_BYPASS = "split_bypass";
    private static final String KEY_REPORTED_UP = "reported_up";
    private static final String KEY_REPORTED_DOWN = "reported_down";
    private static final String KEY_PENDING_UP = "pending_up";
    private static final String KEY_PENDING_DOWN = "pending_down";
    private static final String KEY_AUTH_FAILED = "auth_failed";
    /** Server id of the live session (persisted for UI state restore). */
    private static final String KEY_CONNECTED_SERVER_ID = "connected_server_id";
    /** Epoch ms the live session came up (persisted for UI state restore). */
    private static final String KEY_CONNECTED_SINCE = "connected_since";

    // --- Notifications / locks -----------------------------------------
    private static final int NOTIF_ID = 1;
    private static final String CHANNEL_ID = "meta-vpn";
    private static final String CHANNEL_NAME = "Meta VPN";

    private static final long USAGE_REPORT_INTERVAL_MS = 60_000L;
    private static final int HTTP_TIMEOUT_MS = 10_000;
    private static final long RESET_NETWORK_DEBOUNCE_MS = 5_000L;
    private static final long STATS_POLL_INTERVAL_MS = 1_000L;
    private static final int STATS_MAX_FAILURES = 3;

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
    /** Server id of the live session ("" when not connected). */
    private static volatile String sServerId = "";
    /** Epoch ms the live session came up (0 when not connected). */
    private static volatile long sConnectedSince;
    /**
     * The live service instance, if any. Lets the static {@link #statusJson()}
     * tell a live session (instance + point present) from a stale static
     * snapshot left behind by a dead service instance in the same process
     * (see {@link #reconcileState}).
     */
    private static volatile MetaVpnService sInstance;

    // --- Instance state --------------------------------------------------
    private final ExecutorService executor = Executors.newSingleThreadExecutor();
    private final ScheduledExecutorService usageExecutor = Executors.newSingleThreadScheduledExecutor();
    private final ScheduledExecutorService statsExecutor = Executors.newSingleThreadScheduledExecutor();
    private ScheduledFuture<?> usageFuture;
    private ScheduledFuture<?> statsFuture;

    private volatile XrayPoint xrayPoint;
    private Thread runLoopThread;
    /**
     * Points whose RunLoop exit is expected (reload/restart/stop).
     * Entries are never removed: a point object is short-lived and the
     * set grows by one entry per reload, which is negligible — and
     * removing on a join timeout would re-open the race where a late
     * RunLoop error from a stopped point reports a spurious death.
     * Identity semantics are REQUIRED here: the gomobile-generated
     * XrayPoint.equals() returns true for any two points (the struct
     * has no exported fields to compare), so a HashSet would match the
     * wrong point.
     */
    private final Set<XrayPoint> expectedExits =
            Collections.newSetFromMap(new IdentityHashMap<XrayPoint, Boolean>());
    private ParcelFileDescriptor tunFd;
    /**
     * The raw fd of the live TUN (the int the Go wrapper dups). The Java
     * side KEEPS OWNERSHIP of this fd: the wrapper dups it
     * (F_DUPFD_CLOEXEC), so closing the ParcelFileDescriptor below is
     * what destroys the TUN interface — and clears the system's VPN
     * indicator. A detached fd must never be stored here: after
     * {@code detachFd()} a {@code close()} is a no-op, the fd leaks,
     * and the TUN (and the VPN icon) survives every disconnect
     * (2026-12-09, owner's phone).
     */
    private int liveTunFd = -1;
    private PowerManager.WakeLock wakeLock;
    private android.net.wifi.WifiManager.WifiLock wifiLock;

    private ConnectivityManager.NetworkCallback networkCallback;
    private long lastResetNetworkMs;
    private volatile boolean restarting;

    private ConnectParams currentParams;
    private String currentXrayJson;
    private volatile boolean userRequestedStop;
    private volatile boolean usageAuthFailed;

    /** Last totals the current point reported (for delta computation). */
    private volatile long lastSeenUp;
    private volatile long lastSeenDown;
    /** Totals already reported to the panel. */
    private volatile long lastReportedUp;
    private volatile long lastReportedDown;
    /** Bytes not yet reported (carried across failures / reloads). */
    private volatile long pendingUp;
    private volatile long pendingDown;
    /** Offsets keeping displayed session totals continuous across reloads. */
    private volatile long sessionBaseUp;
    private volatile long sessionBaseDown;
    /** Previous displayed totals (for the per-second rates). */
    private volatile long prevDisplayedUp;
    private volatile long prevDisplayedDown;
    /** Consecutive stats-poll failures while connected. */
    private volatile int consecutiveStatsFailures;

    /** Outbound-socket protection: keeps core dials out of the TUN. */
    private final SocketProtector protector = new SocketProtector() {
        @Override
        public boolean protect(long fd) {
            return MetaVpnService.this.protect((int) fd);
        }
    };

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

    /**
     * Stores a new split-tunneling bypass list (package names whose
     * traffic stays OUTSIDE the tunnel). The list is applied the next
     * time the TUN is established; if the tunnel is up, the service
     * reconnects to rebuild the TUN with the new list. The list is
     * sanitized (see {@link SplitBypass}) — unknown packages are
     * skipped at establish time, never fatal.
     */
    public static void setSplitBypass(Context context, java.util.ArrayList<String> packages) {
        Intent intent = new Intent(context, MetaVpnService.class);
        intent.setAction(ACTION_SET_SPLIT_BYPASS);
        intent.putStringArrayListExtra(EXTRA_SPLIT_BYPASS, packages);
        context.startService(intent);
    }

    /** Reads the stored bypass list (sanitized, own package excluded). */
    static java.util.List<String> readSplitBypass(Context context) {
        SharedPreferences prefs = context.getSharedPreferences(PREFS_PERSIST, MODE_PRIVATE);
        java.util.Set<String> stored = prefs.getStringSet(KEY_SPLIT_BYPASS, null);
        return SplitBypass.sanitize(stored, context.getPackageName());
    }

    private void persistSplitBypass(java.util.List<String> packages) {
        getSharedPreferences(PREFS_PERSIST, MODE_PRIVATE).edit()
                .putStringSet(KEY_SPLIT_BYPASS,
                        new java.util.HashSet<>(SplitBypass.sanitize(packages, getPackageName())))
                .apply();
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

    /**
     * Current status as JSON (same shape as the plugin's getStatus()).
     * Carries the live session's server id + connect start time
     * ({@code serverId}, {@code connectedSince} epoch ms) so a fresh UI
     * (app reopened while the VPN is on) can restore WHICH server is
     * connected and the running timer. When not connected both read
     * empty/0 — never a stale session.
     *
     * <p>The state is reconciled against the live core before it is
     * reported: a static snapshot that still says "connected" after its
     * service instance (and its point) is gone is reported as
     * disconnected, so a fresh UI never restores a dead tunnel.</p>
     */
    public static JSONObject statusJson() {
        String state = reconcileState(sState, hasLivePoint());
        String serverId = STATE_CONNECTED.equals(state) ? sServerId : "";
        long connectedSince = STATE_CONNECTED.equals(state) ? sConnectedSince : 0L;
        return buildStatusJson(state, sUplinkTotal, sDownlinkTotal,
                sUplinkRate, sDownlinkRate, sError, sRemainingGb,
                serverId, connectedSince);
    }

    /** Whether a live service instance currently holds a point. */
    private static boolean hasLivePoint() {
        MetaVpnService service = sInstance;
        return service != null && service.xrayPoint != null;
    }

    /**
     * Honest live state: "connected" is only reported when a live point
     * actually exists. A stale "connected" (service instance gone, point
     * gone) is downgraded to "disconnected"; every other state passes
     * through untouched. Pure logic — unit-tested on the host JVM.
     */
    static String reconcileState(String state, boolean hasLivePoint) {
        if (STATE_CONNECTED.equals(state) && !hasLivePoint) {
            return STATE_DISCONNECTED;
        }
        return state;
    }

    /**
     * Builds the status JSON from explicit fields (pure org.json —
     * unit-tested on the host JVM). {@code serverId} is "" and
     * {@code connectedSince} is 0 unless the state is connected.
     */
    static JSONObject buildStatusJson(String state, long uplinkTotal, long downlinkTotal,
                                      long uplinkRate, long downlinkRate, String error,
                                      Double remainingGb, String serverId, long connectedSince) {
        JSONObject o = new JSONObject();
        try {
            o.put("state", state);
            o.put("uplinkTotal", uplinkTotal);
            o.put("downlinkTotal", downlinkTotal);
            o.put("uplinkRate", uplinkRate);
            o.put("downlinkRate", downlinkRate);
            o.put("error", error == null ? JSONObject.NULL : error);
            o.put("remainingGb", remainingGb == null ? JSONObject.NULL : remainingGb);
            // A non-connected state never carries a session — even if the
            // caller passes a stale id/timestamp, the JSON reports
            // empty/0 so a fresh UI cannot restore a dead session.
            boolean connected = STATE_CONNECTED.equals(state);
            o.put("serverId", !connected || serverId == null ? "" : serverId);
            o.put("connectedSince", connected ? connectedSince : 0L);
        } catch (Exception ignored) {
            // JSONObject.put on primitives does not throw in practice.
        }
        return o;
    }

    public static String currentState() {
        return sState;
    }

    /**
     * Test seam (package-visible): whether a manual stop is in effect.
     * True only after a user-initiated stop; an unexpected tunnel death
     * must NOT set it, or the network-back auto-reconnect could never
     * fire again.
     */
    static boolean isUserRequestedStopForTest() {
        return sInstance != null && sInstance.userRequestedStop;
    }

    public static File workingDir(Context context) {
        return new File(context.getFilesDir(), "xray");
    }

    // ------------------------------------------------------------------
    // Service lifecycle
    // ------------------------------------------------------------------

    @Override
    public void onCreate() {
        super.onCreate();
        sInstance = this;
        // Process restart / service re-creation with a stale static
        // snapshot: the statics can still say "connected" from a dead
        // service instance in the same process while no point exists
        // (the core died with the old instance). The tunnel is NOT up
        // — report disconnected and drop the persisted session so a
        // fresh UI never restores a dead tunnel. (A live session in
        // this process keeps its instance, so this never fires for it.)
        if ((STATE_CONNECTED.equals(sState) || STATE_CONNECTING.equals(sState))
                && xrayPoint == null) {
            Log.w(TAG, "stale static state " + sState + " with no live point — resetting");
            sState = STATE_DISCONNECTED;
            sError = null;
            sUplinkRate = 0;
            sDownlinkRate = 0;
            clearPersistedSession();
        }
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
        } else if (ACTION_SET_SPLIT_BYPASS.equals(action)) {
            java.util.ArrayList<String> packages =
                    intent.getStringArrayListExtra(EXTRA_SPLIT_BYPASS);
            executor.execute(() -> handleApplySplitBypass(packages));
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
        stopStatsPoller();
        stopPointAndWait(1000);
        closeTunQuietly();
        unregisterNetworkCallbackQuietly();
        releaseLocks();
        executor.shutdownNow();
        usageExecutor.shutdownNow();
        statsExecutor.shutdownNow();
        if (sInstance == this) {
            sInstance = null;
        }
        super.onDestroy();
    }

    // ------------------------------------------------------------------
    // Connected session (Issue 5: restore after app restart)
    // ------------------------------------------------------------------

    /**
     * Records the live session (server id + connect start) in the
     * statics and in prefs, so a fresh UI in the same process can
     * restore WHICH server is connected and the running timer. Called
     * once, when the state flips to connected — never on a live reload
     * or network restart, so the timer survives them.
     */
    private void persistConnectedSession() {
        String serverId = currentParams != null && currentParams.serverId != null
                ? currentParams.serverId : "";
        sServerId = serverId;
        sConnectedSince = System.currentTimeMillis();
        getSharedPreferences(PREFS_PERSIST, MODE_PRIVATE).edit()
                .putString(KEY_CONNECTED_SERVER_ID, sServerId)
                .putLong(KEY_CONNECTED_SINCE, sConnectedSince)
                .apply();
    }

    /** Clears the live session from the statics and from prefs. */
    private void clearConnectedSession() {
        sServerId = "";
        sConnectedSince = 0L;
        clearPersistedSession();
    }

    /** Removes only the persisted session fields (no static touch). */
    private void clearPersistedSession() {
        getSharedPreferences(PREFS_PERSIST, MODE_PRIVATE).edit()
                .remove(KEY_CONNECTED_SERVER_ID)
                .remove(KEY_CONNECTED_SINCE)
                .apply();
    }

    // ------------------------------------------------------------------
    // Connect / disconnect / live reload
    // ------------------------------------------------------------------

    private void handleStart(ConnectParams params) {
        handleStart(params, false);
    }

    /**
     * @param force when true, skip the "already connected with this
     *              config" early return — used by the split-bypass
     *              reconnect, which must rebuild the TUN with the same
     *              server/config.
     */
    private void handleStart(ConnectParams params, boolean force) {
        if (params == null || params.config == null || params.config.isEmpty()) {
            failWith("No server config — reconnect from the server list.");
            return;
        }
        if (!force && STATE_CONNECTED.equals(sState) && currentParams != null
                && params.config.equals(currentParams.config)) {
            return; // already on this server
        }
        userRequestedStop = false;
        currentParams = params;
        persistParams(params, true);
        // A new session starts: drop the previous session's identity so
        // the status never shows the old server while connecting.
        clearConnectedSession();
        setState(STATE_CONNECTING, null);
        acquireLocks();

        try {
            // Tear down any previous session first (server switch).
            capturePendingDelta();
            stopPointAndWait(2000);
            closeTunQuietly();
            stopStatsPoller();
            sessionBaseUp = 0;
            sessionBaseDown = 0;
            sUplinkTotal = 0;
            sDownlinkTotal = 0;
            sUplinkRate = 0;
            sDownlinkRate = 0;
            resetSessionTotals();

            // The TUN first: the frozen NewXrayPoint API stores the fd
            // for RunLoop, so a real fd must exist before the point is
            // created (see the class javadoc).
            int fd = establishTun();
            liveTunFd = fd;

            ensureBundledGeodata();

            ConfigTranslator.Options options = new ConfigTranslator.Options(
                    params.adblock, params.directIr, workingDir(this).getAbsolutePath());
            String decrypted = ConfigTranslator.decryptInfo(params.config);
            String xrayJson = ConfigTranslator.toXrayConfig(decrypted, options, fd);
            ConfigTranslator.validate(xrayJson);
            currentXrayJson = xrayJson;

            startPoint(xrayJson, fd);
            registerNetworkCallback();
            startStatsPoller();
            startUsageReporter();
            Log.i(TAG, "xray " + Xraymobile.version() + " started for server " + params.serverId);
            // State flips to "connected" on the first successful stats
            // poll (see pollStats); until then the UI shows
            // "connecting". If the core never becomes ready, the
            // plugin's connect timeout rejects — we never claim
            // "connected" early.
        } catch (Exception e) {
            Log.e(TAG, "start failed", e);
            failWith("Could not start the tunnel: " + e.getMessage());
        }
    }

    private void handleStop(boolean userInitiated) {
        // ONLY a manual stop sets the flag (2026-12-10): the flag
        // means "the user asked to stop" and gates the network-back
        // auto-reconnect (`noteNetworkAvailable`). The old code set it
        // unconditionally — so an UNEXPECTED tunnel death (which calls
        // `handleStop(false)`) also poisoned it and the intended
        // reconnect-after-a-flap could never fire. An unexpected death
        // leaves the flag clear; a manual stop sets it and no
        // reconnect may follow until the user taps connect again.
        if (userInitiated) {
            userRequestedStop = true;
        }
        capturePendingDelta();
        if (STATE_CONNECTED.equals(sState) || STATE_CONNECTING.equals(sState)) {
            // Final usage report before the tunnel goes away.
            reportUsageOnce();
        }
        try {
            stopPointAndWait(2000);
            closeTunQuietly();
            liveTunFd = -1;
            unregisterNetworkCallbackQuietly();
            stopStatsPoller();
            stopUsageReporter();
            releaseLocks();
            persistWasConnected(false);
            clearConnectedSession();
            setState(STATE_DISCONNECTED, null);
        } finally {
            // The service MUST stop on a user disconnect, whatever the
            // teardown above did: stopForeground + stopSelf are what
            // clear the notification and the system's VPN indicator.
            // (The TUN fd is already closed above — stopPointAndWait
            // first so the core has closed its dup — so the interface
            // is destroyed with the service, not left behind.)
            stopForeground(true);
            if (userInitiated) {
                stopSelf();
            }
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
        if (currentParams == null || currentParams.config == null || liveTunFd < 0) {
            return;
        }
        try {
            // Live reload: same TUN fd, new config (new adblock/directIr
            // routing). The old point is stopped first; its unreported
            // usage delta is preserved in the pending bucket.
            capturePendingDelta();
            ensureBundledGeodata();
            ConfigTranslator.Options options = new ConfigTranslator.Options(
                    adblock, directIr, workingDir(this).getAbsolutePath());
            String decrypted = ConfigTranslator.decryptInfo(currentParams.config);
            String xrayJson = ConfigTranslator.toXrayConfig(decrypted, options, liveTunFd);
            ConfigTranslator.validate(xrayJson);
            currentXrayJson = xrayJson;
            restartPointWithConfig(xrayJson);
            Log.i(TAG, "routing reloaded (adblock=" + adblock + ", directIr=" + directIr + ")");
        } catch (Exception e) {
            Log.e(TAG, "live reload failed", e);
            failWith("Could not apply the new settings: " + e.getMessage());
        }
    }

    /**
     * Applies a new split-tunneling bypass list. The list is stored
     * first (so a later connect / boot auto-connect picks it up); when
     * the tunnel is up, the TUN is rebuilt with the new list — the
     * Builder's disallowed apps are fixed at establish() time, so a
     * live TUN cannot gain or lose bypasses without a reconnect. The
     * reconnect reuses the current params (same server/config), so the
     * user stays on the same server.
     */
    private void handleApplySplitBypass(java.util.List<String> packages) {
        java.util.List<String> clean = SplitBypass.sanitize(packages, getPackageName());
        persistSplitBypass(clean);
        Log.i(TAG, "split bypass stored: " + clean.size() + " apps");
        if (!STATE_CONNECTED.equals(sState) && !STATE_CONNECTING.equals(sState)) {
            return; // nothing running; the list applies at the next connect
        }
        if (currentParams == null || currentParams.config == null) {
            return;
        }
        Log.i(TAG, "split bypass changed while connected — reconnecting to rebuild the TUN");
        try {
            // Full restart through handleStart: it tears the old session
            // down (same as a server switch) and re-establishes the TUN,
            // which is where the new bypass list is applied.
            handleStart(currentParams, true);
        } catch (Exception e) {
            Log.e(TAG, "split-bypass reconnect failed", e);
            failWith("Could not apply split tunneling: " + e.getMessage());
        }
    }

    /** Unexpected core death (RunLoop error or stats polling failures). */
    private void onUnexpectedDisconnect(String message) {
        if (userRequestedStop || STATE_DISCONNECTED.equals(sState) || STATE_ERROR.equals(sState)) {
            return;
        }
        Log.w(TAG, "tunnel died unexpectedly: " + message);
        if (currentParams != null && currentParams.killSwitch) {
            // Kill switch: stop the point but KEEP the TUN fd open —
            // packets go nowhere, i.e. blocked — until the user
            // reconnects or turns the kill switch off. The session is
            // NOT connected, so its identity is cleared.
            stopPointAndWait(2000);
            stopStatsPoller();
            stopUsageReporter();
            clearConnectedSession();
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
        stopPointAndWait(1000);
        closeTunQuietly();
        liveTunFd = -1;
        stopStatsPoller();
        stopUsageReporter();
        releaseLocks();
        persistWasConnected(false);
        clearConnectedSession();
        setState(STATE_ERROR, message);
        updateNotification("Connection failed");
        stopForeground(true);
        stopSelf();
    }

    // ------------------------------------------------------------------
    // Xray point lifecycle
    // ------------------------------------------------------------------

    /**
     * Creates the point and starts its RunLoop on a dedicated thread.
     * {@code RunLoop} blocks until {@link #stopPointAndWait} is called;
     * a RunLoop error is reported as an unexpected death unless the
     * exit was expected (reload/restart/stop) or the user asked to stop.
     */
    private void startPoint(String xrayJson, int tunFd) throws Exception {
        final XrayPoint point = Xraymobile.newXrayPoint(
                xrayJson, tunFd, workingDir(this).getAbsolutePath());
        point.setProtector(protector);
        // A failed controller registration must never be silent: without
        // it, outbound dials loop back into the TUN and no data flows
        // (the phone's 0 bytes/sec symptom). The app's own
        // addDisallowedApplication exclusion is the backstop, but a
        // failure here is logged loudly for diagnosis.
        String protectorErr = point.getProtectorError();
        if (protectorErr != null && !protectorErr.isEmpty()) {
            Log.w(TAG, "socket protector registration failed: " + protectorErr);
        }
        xrayPoint = point;
        Thread t = new Thread(() -> {
            Exception runErr = null;
            try {
                point.runLoop();
            } catch (Exception e) {
                runErr = e;
            }
            if (runErr != null && !expectedExits.contains(point) && !userRequestedStop) {
                final String msg = runErr.getMessage();
                executor.execute(() -> onUnexpectedDisconnect(
                        msg != null ? msg : "tunnel stopped unexpectedly"));
            }
        }, "MetaVpn-RunLoop");
        runLoopThread = t;
        t.start();
    }

    /** Stops the current point and waits (bounded) for its RunLoop to exit. */
    private void stopPointAndWait(long timeoutMs) {
        XrayPoint point = xrayPoint;
        xrayPoint = null;
        if (point == null) {
            return;
        }
        expectedExits.add(point);
        try {
            point.stopLoop();
        } catch (Exception e) {
            Log.w(TAG, "stopLoop failed", e);
        }
        Thread t = runLoopThread;
        runLoopThread = null;
        if (t != null && t.isAlive()) {
            try {
                t.join(timeoutMs);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            if (t.isAlive()) {
                Log.w(TAG, "RunLoop thread did not exit within " + timeoutMs + " ms");
            }
        }
    }

    /** Restarts the point with the SAME TUN fd and the given config. */
    private void restartPointWithConfig(String xrayJson) {
        restarting = true;
        try {
            // Keep the displayed session totals continuous: fold the old
            // point's totals into the base before its counters reset.
            sessionBaseUp += lastSeenUp;
            sessionBaseDown += lastSeenDown;
            resetSessionTotals();
            stopPointAndWait(2000);
            startPoint(xrayJson, liveTunFd);
            consecutiveStatsFailures = 0;
        } catch (Exception e) {
            Log.e(TAG, "point restart failed", e);
            onUnexpectedDisconnect("Could not restart the tunnel: " + e.getMessage());
        } finally {
            restarting = false;
        }
    }

    /** Network change while connected: restart the point, same TUN + config. */
    private void noteNetworkChanged() {
        if (!STATE_CONNECTED.equals(sState) || xrayPoint == null
                || currentXrayJson == null || liveTunFd < 0) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastResetNetworkMs < RESET_NETWORK_DEBOUNCE_MS) {
            return;
        }
        lastResetNetworkMs = now;
        Log.i(TAG, "network changed — restarting the point on the same TUN");
        executor.execute(() -> {
            if (!STATE_CONNECTED.equals(sState)) {
                return;
            }
            capturePendingDelta();
            restartPointWithConfig(currentXrayJson);
        });
    }

    /**
     * Network is back after a drop: if the tunnel died to ERROR (the
     * point failed while the network was gone) and auto-connect is on
     * for the last session, reconnect — without this, a network flap
     * leaves the tunnel dead until the user taps connect again. Only
     * fires when the user did not ask to stop, and shares the same
     * debounce as the connected-restart so a flapping network does not
     * spam reconnects.
     */
    private void noteNetworkAvailable() {
        if (!STATE_ERROR.equals(sState) || userRequestedStop
                || currentParams == null || currentParams.config == null
                || !currentParams.autoConnect) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - lastResetNetworkMs < RESET_NETWORK_DEBOUNCE_MS) {
            return;
        }
        lastResetNetworkMs = now;
        Log.i(TAG, "network back after tunnel death — auto-reconnecting");
        executor.execute(() -> {
            if (!STATE_ERROR.equals(sState) || userRequestedStop
                    || currentParams == null) {
                return;
            }
            handleStart(currentParams, true);
        });
    }

    // ------------------------------------------------------------------
    // TUN
    // ------------------------------------------------------------------

    /**
     * Establishes the TUN with VpnService.Builder and returns the fd
     * (the Go wrapper dups it; Java keeps ownership). IPv4-only, same
     * addresses/routes/DNS as the old openTun fallback: 172.19.0.1/30,
     * default route, DNS 172.19.0.2, own app excluded.
     *
     * <p>The fd is returned via {@code getFd()}, NOT {@code detachFd()}:
     * after a detach the ParcelFileDescriptor no longer owns the fd and
     * {@code close()} becomes a no-op, so the fd leaked and the TUN
     * interface (and the system's VPN icon) survived every disconnect.
     * Keeping the PFD means {@link #closeTunQuietly()} really closes
     * the fd — and the interface is destroyed once the core has closed
     * its dup too (teardown always stops the point first).</p>
     */
    private int establishTun() throws Exception {
        VpnService.Builder builder = new VpnService.Builder();
        builder.setSession("Meta VPN");
        builder.setMtu(ConfigTranslator.TUN_MTU);
        builder.setBlocking(false);
        builder.addAddress("172.19.0.1", 30);
        builder.addRoute("0.0.0.0", 0);
        // Claim IPv6 too: without a v6 address and ::/0 route, Android
        // routes IPv6 around the VPN entirely (2026-12-19 full-tunnel
        // hole — apps preferring v6 bypassed the tunnel and hit
        // filtering directly; only Telegram fell back to IPv4). DNS
        // stays IPv4 with queryStrategy UseIPv4, so apps mostly get A
        // records; literal v6 destinations still enter the tunnel and
        // the routing catch-all (tcp,udp) covers them.
        builder.addAddress(ConfigTranslator.TUN_ADDRESS_V6, ConfigTranslator.TUN_PREFIX_V6);
        builder.addRoute("::", 0);
        builder.addDnsServer(ConfigTranslator.TUN_DNS);
        // allowBypass deliberately never called: no app may opt out of
        // the tunnel except the explicit split-bypass list below.
        // Never route our own app through the tunnel (loop prevention,
        // belt-and-braces alongside protect()).
        builder.addDisallowedApplication(getPackageName());
        // Split tunneling: the user's bypass list is applied the same
        // way, per app, BEFORE establish() — the Builder's disallowed
        // apps are fixed at establish time. A package that is not
        // installed (uninstalled since the list was saved) is skipped,
        // never fatal — one bad entry must not kill the whole tunnel.
        for (String pkg : readSplitBypass(this)) {
            try {
                builder.addDisallowedApplication(pkg);
            } catch (Exception e) {
                Log.w(TAG, "split bypass: cannot exclude " + pkg, e);
            }
        }
        ParcelFileDescriptor pfd = builder.establish();
        if (pfd == null) {
            throw new IllegalStateException("VpnService not prepared (establish() returned null)");
        }
        closeTunQuietly();
        tunFd = pfd;
        return pfd.getFd();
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

    // ------------------------------------------------------------------
    // Network callback (restart on change, debounced)
    // ------------------------------------------------------------------

    private void registerNetworkCallback() {
        if (networkCallback != null) {
            return;
        }
        ConnectivityManager cm = (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) {
            Log.w(TAG, "ConnectivityManager unavailable — no network-change restart");
            return;
        }
        networkCallback = new ConnectivityManager.NetworkCallback() {
            @Override
            public void onAvailable(Network network) {
                noteNetworkChanged();
                // Reconnect after a drop: when the network died, the
                // point failed and the state went ERROR; a plain
                // "network is back" otherwise leaves the tunnel dead
                // until the user taps connect again.
                noteNetworkAvailable();
            }

            @Override
            public void onLost(Network network) {
                noteNetworkChanged();
            }

            @Override
            public void onCapabilitiesChanged(Network network, NetworkCapabilities caps) {
                // No interface reporting to do for Xray; a capability
                // change alone does not restart the point.
            }
        };
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(networkCallback);
            } else {
                NetworkRequest request = new NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build();
                cm.registerNetworkCallback(request, networkCallback);
            }
        } catch (Exception e) {
            Log.w(TAG, "network callback registration failed", e);
            networkCallback = null;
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
        }
    }

    // ------------------------------------------------------------------
    // Stats polling — live traffic + connected flip + death detection
    // ------------------------------------------------------------------

    private void startStatsPoller() {
        stopStatsPoller();
        consecutiveStatsFailures = 0;
        prevDisplayedUp = sUplinkTotal;
        prevDisplayedDown = sDownlinkTotal;
        statsFuture = statsExecutor.scheduleAtFixedRate(() -> {
            try {
                pollStats();
            } catch (Exception e) {
                Log.w(TAG, "stats poll failed", e);
            }
        }, 0, STATS_POLL_INTERVAL_MS, TimeUnit.MILLISECONDS);
    }

    private void stopStatsPoller() {
        if (statsFuture != null) {
            statsFuture.cancel(false);
            statsFuture = null;
        }
    }

    private void pollStats() {
        if (restarting) {
            return; // a reload/restart is swapping the point; not a failure
        }
        XrayPoint point = xrayPoint;
        if (point == null) {
            return;
        }
        long up;
        long down;
        try {
            JSONObject o = new JSONObject(point.queryStatsJSON("proxy"));
            up = o.optLong("up", 0);
            down = o.optLong("down", 0);
        } catch (Exception e) {
            int failures = ++consecutiveStatsFailures;
            if (failures >= STATS_MAX_FAILURES && STATE_CONNECTED.equals(sState)) {
                Log.w(TAG, "stats polling failed " + failures + "x consecutively");
                executor.execute(() -> onUnexpectedDisconnect(
                        "Tunnel stopped responding (stats unavailable)."));
            }
            return;
        }
        consecutiveStatsFailures = 0;
        lastSeenUp = up;
        lastSeenDown = down;
        long displayedUp = sessionBaseUp + up;
        long displayedDown = sessionBaseDown + down;
        sUplinkRate = Math.max(0L, displayedUp - prevDisplayedUp);
        sDownlinkRate = Math.max(0L, displayedDown - prevDisplayedDown);
        prevDisplayedUp = displayedUp;
        prevDisplayedDown = displayedDown;
        sUplinkTotal = displayedUp;
        sDownlinkTotal = displayedDown;
        if (STATE_CONNECTING.equals(sState)) {
            // First successful poll: the core is up and counting.
            setState(STATE_CONNECTED, null);
            persistConnectedSession();
            updateNotification("Connected"
                    + (currentParams != null && !currentParams.serverName.isEmpty()
                    ? " — " + currentParams.serverName : ""));
            Log.i(TAG, "connected (first successful stats poll)");
        } else if (STATE_CONNECTED.equals(sState)) {
            broadcastStatus(); // 1 s tick for the live speed readout
        }
    }

    // ------------------------------------------------------------------
    // Locks / state / notification
    // ------------------------------------------------------------------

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
                android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager) getApplicationContext()
                        .getSystemService(Context.WIFI_SERVICE);
                wifiLock = wm.createWifiLock(android.net.wifi.WifiManager.WIFI_MODE_FULL_HIGH_PERF, "MetaVpn:WifiLock");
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
     * Re-bases the per-point counters for a fresh point (its stats start
     * at 0). Call after {@link #capturePendingDelta} — the unreported
     * delta is already safe in the pending bucket. The displayed session
     * totals are kept continuous by the caller folding the old totals
     * into {@code sessionBaseUp/Down} first (reload path) or resetting
     * them (fresh connect).
     */
    private void resetSessionTotals() {
        lastSeenUp = 0;
        lastSeenDown = 0;
        lastReportedUp = 0;
        lastReportedDown = 0;
        persistUsageWatermark();
    }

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

    /**
     * Reports the delta (bytes since the last successful report) to the
     * panel. Never re-reports, never drops silently: on failure the delta
     * stays pending for the next attempt. On 401 reporting stops (the
     * token is dead) but the pending bytes are kept for the next connect
     * with a fresh token.
     */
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
    // Bundled geodata (no network dependency)
    // ------------------------------------------------------------------

    /**
     * Installs the geodata files the core needs into the working dir
     * ({@code <files>/xray/}) from the APK assets
     * ({@code assets/geodata/geoip.dat} + {@code geosite.dat}) — the
     * same files Alpha ships in its APK. Runs before every config
     * build (connect + live reload), so the translator's
     * {@code geoip:ir} / {@code geosite:category-ir} rules always have
     * real files behind them and the core never has to open a file by
     * a default path that does not exist on Android.
     *
     * <p>Why bundled, not downloaded (2026-12-09, owner's phone): the
     * old runtime download from GitHub left the files cached after the
     * first session, so the config gained the geosite rule — but the
     * core then failed to open {@code geosite.dat} because the asset
     * env var was only set after config validation (see xray-mobile).
     * A tunnel that needs the network to fetch its own data files is
     * a failure mode; the bundled files make connect deterministic.
     * A file is (re)copied when it is missing or its size differs
     * from the bundled one (so an app update with newer geodata
     * replaces a stale copy); a stale-but-present copy is never
     * deleted, so a failed copy still leaves a working file.</p>
     *
     * <p>Never fatal: if the copy fails, connect proceeds and the
     * translator falls back to the inline {@code .ir} domain rule
     * (no {@code geoip:}/{@code geosite:} references without files).</p>
     */
    private void ensureBundledGeodata() {
        File dir = workingDir(this);
        try {
            dir.mkdirs();
            installGeodataAsset(ConfigTranslator.GEOIP_FILE, new File(dir, ConfigTranslator.GEOIP_FILE));
            installGeodataAsset(ConfigTranslator.GEOSITE_FILE, new File(dir, ConfigTranslator.GEOSITE_FILE));
        } catch (Exception e) {
            Log.w(TAG, "bundled geodata install failed: " + e.getMessage());
        }
    }

    private void installGeodataAsset(String assetName, File dest) {
        long expectedSize = ConfigTranslator.GEOIP_FILE.equals(assetName)
                ? ConfigTranslator.GEOIP_SIZE : ConfigTranslator.GEOSITE_SIZE;
        if (dest.isFile() && dest.length() == expectedSize) {
            return; // already installed (matches the bundled file)
        }
        File tmp = new File(dest.getParentFile(), dest.getName() + ".tmp");
        try (InputStream in = getAssets().open("geodata/" + assetName);
             OutputStream out = new FileOutputStream(tmp)) {
            byte[] buffer = new byte[8192];
            int n;
            long copied = 0;
            while ((n = in.read(buffer)) != -1) {
                out.write(buffer, 0, n);
                copied += n;
            }
            out.flush();
            if (copied != expectedSize) {
                tmp.delete();
                Log.w(TAG, "geodata asset size mismatch: " + assetName
                        + " copied " + copied + " expected " + expectedSize);
                return;
            }
            if (!tmp.renameTo(dest)) {
                tmp.delete();
                Log.w(TAG, "could not install geodata " + dest.getName());
            } else {
                Log.i(TAG, "geodata installed: " + dest.getName() + " (" + copied + " bytes)");
            }
        } catch (Exception e) {
            tmp.delete();
            Log.w(TAG, "geodata install failed for " + assetName + ": " + e.getMessage());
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

    /**
     * The notification's «قطع اتصال» action (2026-12-10): an immutable
     * PendingIntent straight at {@link #ACTION_STOP}, so tapping it
     * runs the REAL disconnect path — the same full teardown as the
     * power-button disconnect (`handleStop(true)`: usage reported,
     * TUN closed, locks released, state DISCONNECTED, foreground
     * stopped). Package-visible so the notification test can assert
     * the intent without a service harness.
     */
    static PendingIntent disconnectPendingIntent(Context context) {
        Intent intent = new Intent(context, MetaVpnService.class);
        intent.setAction(ACTION_STOP);
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M
                ? PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
                : PendingIntent.FLAG_UPDATE_CURRENT;
        return PendingIntent.getService(context, 1, intent, flags);
    }

    // Package-private for the notification test (same package):
    // the action is part of the contract and must be asserted.
    Notification buildNotification(String text) {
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
                // Disconnect from the shade: same ACTION_STOP the
                // power button sends — full teardown, no app open.
                // The action rides every foreground notification
                // (connecting/connected/error); when the service is
                // stopped the notification is gone with it, so there
                // is never a Disconnect action while disconnected.
                .addAction(
                        android.R.drawable.ic_menu_close_clear_cancel,
                        "قطع اتصال",
                        disconnectPendingIntent(this))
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
}
