package com.meta.vpn.tunnel

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.VpnService
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import com.meta.vpn.ConfigTranslator
import com.meta.vpn.MetaVpnService
import java.net.HttpURLConnection
import java.net.NetworkInterface
import java.net.URL
import java.util.Collections
import java.util.concurrent.TimeUnit
import kotlin.math.roundToLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

/**
 * Native tunnel bridge — the Kotlin replacement for MetaVpnPlugin.java.
 *
 * DECISION (scaffold 2026-12-09): a NEW thin Kotlin bridge, NOT the
 * Capacitor plugin path. It is cleanly possible without touching
 * MetaVpnService.java: the service exposes everything publicly —
 * start/stop/setOptions/setSplitBypass/statusJson/currentState plus the
 * STATUS_ACTION broadcast — and ConfigTranslator.decryptInfo /
 * proxyEndpoint (used by ping) are public statics in the same package.
 * The Capacitor bridge (BridgeActivity + MetaVpnPlugin) is gone with
 * the old MainActivity; nothing in this bridge imports Capacitor.
 *
 * Semantics mirror the plugin contract 1:1 (see MetaVpnPlugin.java
 * header — connect resolves when the first TrafficAvailable status
 * arrives, 30 s timeout; disconnect resolves when down, 5 s timeout
 * then resolves anyway; ping is a real ICMP echo request (system
 * ping binary) on the UNDERLYING network, never through the TUN; a
 * failed probe is reported as no ping, never a made-up number).
 *
 * The encrypted `config` blob is passed through untouched — decryption
 * + protocol translation happen in native code so the AES key never
 * enters the Kotlin layer.
 *
 * Open for tests: unit tests subclass this bridge with a fake whose
 * status flow and connect/disconnect are scripted (see
 * HomeConnectCancelTest) — production behaviour is unchanged.
 */
open class TunnelBridge(context: Context) {

    private val appContext = context.applicationContext

    // -- Status -------------------------------------------------------------
    data class VpnStatus(
        val state: String = MetaVpnService.STATE_DISCONNECTED,
        val uplinkTotal: Long = 0,
        val downlinkTotal: Long = 0,
        val uplinkRate: Long = 0,
        val downlinkRate: Long = 0,
        val error: String? = null,
        val remainingGb: Double? = null,
        // Item 3 (2026-12-10): which server the live session belongs
        // to (+ when it connected). The service only reports them while
        // connected — never a stale session — so a wait can tell the
        // OLD server's CONNECTED from the NEW server's.
        val serverId: String = "",
        val connectedSince: Long = 0,
    ) {
        val isConnected get() = state == MetaVpnService.STATE_CONNECTED
        val isConnecting get() = state == MetaVpnService.STATE_CONNECTING
        val isError get() = state == MetaVpnService.STATE_ERROR
    }

    private val _status = MutableStateFlow(readStatus())
    /** Live status: state changes + the service's 1 s tick while connected. */
    open val status: StateFlow<VpnStatus> = _status.asStateFlow()

    private val statusReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val json = intent?.getStringExtra(MetaVpnService.STATUS_EXTRA) ?: return
            _status.value = parseStatus(json)
        }
    }

    init {
        val filter = IntentFilter(MetaVpnService.STATUS_ACTION)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.registerReceiver(statusReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            @Suppress("UnspecifiedRegisterReceiverFlag")
            appContext.registerReceiver(statusReceiver, filter)
        }
    }

    fun close() {
        try {
            appContext.unregisterReceiver(statusReceiver)
        } catch (_: Exception) {
            // Already unregistered.
        }
    }

    /** Current status, read straight from the service (no broadcast wait). */
    open fun getStatus(): VpnStatus = readStatus().also { _status.value = it }

    private fun readStatus(): VpnStatus = try {
        parseStatus(MetaVpnService.statusJson().toString())
    } catch (_: Exception) {
        VpnStatus()
    }

    private fun parseStatus(json: String): VpnStatus = try {
        val o = JSONObject(json)
        VpnStatus(
            state = o.optString("state", MetaVpnService.STATE_DISCONNECTED),
            uplinkTotal = o.optLong("uplinkTotal", 0),
            downlinkTotal = o.optLong("downlinkTotal", 0),
            uplinkRate = o.optLong("uplinkRate", 0),
            downlinkRate = o.optLong("downlinkRate", 0),
            error = if (o.isNull("error")) null else o.optString("error"),
            remainingGb = if (o.isNull("remainingGb")) null else o.optDouble("remainingGb"),
            serverId = o.optString("serverId", ""),
            connectedSince = o.optLong("connectedSince", 0),
        )
    } catch (_: Exception) {
        VpnStatus()
    }

    // -- VPN permission -------------------------------------------------------
    /**
     * MainActivity registers this launcher (StartActivityForResult) and
     * hands it here. The system VPN consent UI is launched from
     * connect() when VpnService.prepare() returns an intent; the result
     * resumes the pending connect.
     */
    var permissionLauncher: ActivityResultLauncher<Intent>? = null
    private var permissionDeferred: CompletableDeferred<Boolean>? = null

    fun onVpnPermissionResult(granted: Boolean) {
        permissionDeferred?.complete(granted)
        permissionDeferred = null
    }

    // -- Connect / disconnect ---------------------------------------------------
    data class ConnectParams(
        val config: String,
        val serverName: String = "",
        val serverId: String = "",
        val token: String = "",
        val adblock: Boolean = false,
        val directIr: Boolean = false,
        val killSwitch: Boolean = false,
        val autoConnect: Boolean = true,
    )

    /**
     * Connects. Suspends until the tunnel reports connected (to THIS
     * server), errors, or the 30 s timeout fires. Throws TunnelException
     * with the plugin's codes: vpn_permission_denied, connect_timeout,
     * connect_failed.
     *
     * Item 3 (2026-12-10): no early return while connected. A server
     * switch starts the new session directly — the service's
     * `handleStart` tears the old session down itself — and this waits
     * for CONNECTED with the NEW server's id, so the old server's
     * CONNECTED can never satisfy it. The same-config early return
     * (already on this server) emits no state change at all, so a
     * short grace + live re-read settles that case instead of hanging.
     */
    suspend open fun connect(params: ConnectParams) {
        if (params.config.isEmpty()) throw TunnelException("missing_config", "No server config provided")

        val prepareIntent = VpnService.prepare(appContext)
        if (prepareIntent != null) {
            val launcher = permissionLauncher
                ?: throw TunnelException(
                    "vpn_permission_required",
                    "VPN permission is needed — confirm it in the system dialog",
                )
            val deferred = CompletableDeferred<Boolean>()
            permissionDeferred = deferred
            launcher.launch(prepareIntent)
            val granted = withTimeoutOrNull(VPN_PERMISSION_TIMEOUT_MS) { deferred.await() } ?: false
            permissionDeferred = null
            if (!granted) throw TunnelException("vpn_permission_denied", "VPN permission was not granted")
        }

        // Snapshot BEFORE the start: the service flips state on its
        // executor after start() returns, so the pre-start status (a
        // stale ERROR, or the old server's CONNECTED) must not satisfy
        // the wait below.
        val before = getStatus()
        MetaVpnService.start(
            appContext,
            params.config,
            params.serverName,
            params.serverId,
            params.token,
            params.adblock,
            params.directIr,
            params.killSwitch,
            params.autoConnect,
        )

        val final = awaitConnected(params.serverId, before)
            ?: throw TunnelException("connect_timeout", "Timed out waiting for the tunnel to come up")
        if (final.isError) {
            throw TunnelException(
                "connect_failed",
                final.error?.takeIf { it.isNotEmpty() } ?: "Could not start the tunnel",
            )
        }
    }

    /**
     * Waits (up to [CONNECT_TIMEOUT_MS]) for a terminal status for a
     * connect to [serverId]: CONNECTED to that server, or ERROR. The
     * pre-start snapshot [before] never satisfies it — the service
     * only flips state after the start lands, so a stale ERROR or the
     * old server's CONNECTED is ignored; once ANY state change is
     * observed the snapshot is definitively stale and any terminal
     * state counts. Returns null on timeout.
     *
     * The one case with no state change at all is the service's
     * same-config early return (already on this server): after a short
     * grace a live re-read that still shows this server connected
     * settles it instead of waiting out the full timeout.
     */
    internal suspend fun awaitConnected(serverId: String, before: VpnStatus): VpnStatus? =
        withTimeoutOrNull(CONNECT_TIMEOUT_MS) {
            // Phase 1: the service leaves the pre-start state. The
            // 1 s stats tick re-emits CONNECTED with new counters, so
            // sameness is judged on the session fields only, not the
            // whole data class.
            val firstChange = withTimeoutOrNull(STATE_CHANGE_GRACE_MS) {
                status.first { !sameSessionState(it, before) }
            }
            if (firstChange == null) {
                // No state change: same-config early return, or a
                // wedged service. A live read settles the first case.
                val now = getStatus()
                if (now.isConnected && matchesServer(now, serverId)) {
                    now
                } else {
                    status.first { isTerminalFor(it, serverId) && !sameSessionState(it, before) }
                }
            } else if (isTerminalFor(firstChange, serverId)) {
                firstChange
            } else {
                // The snapshot is stale now — any terminal state is fresh.
                status.first { isTerminalFor(it, serverId) }
            }
        }

    /** CONNECTED to [serverId] (any server when it is blank). */
    private fun matchesServer(s: VpnStatus, serverId: String): Boolean =
        s.isConnected && (serverId.isEmpty() || s.serverId == serverId)

    private fun isTerminalFor(s: VpnStatus, serverId: String): Boolean =
        s.isError || matchesServer(s, serverId)

    /** Same session, for wait purposes: state + session identity + error. */
    private fun sameSessionState(a: VpnStatus, b: VpnStatus): Boolean =
        a.state == b.state && a.serverId == b.serverId &&
            a.connectedSince == b.connectedSince && a.error == b.error

    /**
     * Disconnects. Resolves once the tunnel is down (or after 5 s anyway, like the plugin).
     *
     * The stop intent is ALWAYS sent — never gated on the last known
     * state (2026-12-10, manual-disconnect bug): `currentState()` is a
     * static snapshot that only flips when `handleStart` runs on the
     * service executor, so a start already sent but not yet processed
     * still reads DISCONNECTED — and the old early return dropped the
     * stop entirely, so the tunnel came up after the user's disconnect
     * tap and kept coming back. Sending the stop unconditionally is
     * safe: `handleStop` on an already-stopped service is a no-op
     * teardown, and the wait below returns at once when the tunnel
     * is already down.
     */
    suspend open fun disconnect() {
        MetaVpnService.stop(appContext)
        withTimeoutOrNull(DISCONNECT_TIMEOUT_MS) {
            status.first { it.state == MetaVpnService.STATE_DISCONNECTED }
        }
    }

    /**
     * REAL-connection verification for smart auto-connect (2026-12-10;
     * two-way rule hardened 2026-12-11, issue D).
     *
     * The CONNECTED state alone is NOT proof: the service flips to
     * CONNECTED on the first successful stats poll
     * (`MetaVpnService.pollStats` — `queryStatsJSON("proxy")` merely
     * answering), and the fragment bug proved a server can sit at
     * «متصل» with 0 B/s while its proxy never carries a byte. So this
     * proves traffic actually flows through the tunnel, BOTH ways —
     * a server with download but no upload (Arshia's report) must
     * NEVER verify:
     *
     * 1. **VPN-bound probe (primary, decisive).** The app's own
     *    traffic bypasses the tunnel (`addDisallowedApplication`), so
     *    a plain in-app HTTP fetch goes DIRECT and proves nothing.
     *    Instead the probe opens its connection on the VPN
     *    [android.net.Network] itself (`ConnectivityManager.allNetworks`
     *    → the one with `TRANSPORT_VPN`, `network.openConnection(...)`)
     *    — a socket bound to that network is forced onto the TUN
     *    interface regardless of the disallowed-app bypass, so its
     *    packets go TUN → Xray → proxy → internet and the 204 must
     *    come back the same way. A 2xx is two-way proof by
     *    construction: the request went out AND the response came
     *    back. Any HTTP 2xx (204 expected) within the probe timeout
     *    counts. If the OS refuses the bind / no VPN network is
     *    visible, the probe reports false and the counters decide.
     * 2. **Proxy counter movement (fallback, both directions).**
     *    When the probe cannot run, the core's `proxy`-outbound
     *    totals (`uplinkTotal` / `downlinkTotal`, from the same
     *    `queryStatsJSON("proxy")`) must BOTH have moved from the
     *    pre-connect baseline during the window — see
     *    [trafficFlowsBothWays]. A one-direction move (download-only
     *    or upload-only) is a one-way server and never verifies: the
     *    old OR check accepted exactly that, which is how
     *    auto-connect settled on a download-only server. On fragment
     *    / dialerProxy chains the DOWNLINK counter can stay 0 while
     *    data actually flows (known core quirk) — so a stuck
     *    downlink counter must never FAIL a working server; that case
     *    is decided by the probe above, not by the counters.
     *
     * Returns true when the probe answered, or when BOTH counters
     * moved within [timeoutMs]; false when the tunnel drops
     * mid-check, the baseline is not connected, or nothing moved
     * both ways. Open so tests can script it (see
     * VerifyTrafficTest).
     */
    open suspend fun verifyTunnelTraffic(timeoutMs: Long = VERIFY_TRAFFIC_WINDOW_MS): Boolean =
        withContext(Dispatchers.IO) {
            val baseline = runCatching { getStatus() }.getOrNull() ?: return@withContext false
            if (!baseline.isConnected) return@withContext false
            val deadline = System.currentTimeMillis() + timeoutMs
            var probeTried = false
            while (System.currentTimeMillis() < deadline) {
                val now = runCatching { getStatus() }.getOrNull() ?: return@withContext false
                if (!now.isConnected) return@withContext false
                // Two-way counter evidence only: BOTH directions must
                // have moved since the baseline. A one-direction move
                // is a one-way server — never proof (issue D).
                if (trafficFlowsBothWays(baseline, now)) {
                    return@withContext true
                }
                if (!probeTried) {
                    probeTried = true
                    // Decisive: a 2xx through the VPN-bound socket
                    // proves both directions. Fragment chains: the
                    // downlink counter may stay 0 while traffic
                    // flows — the probe, not the counter, decides.
                    if (vpnNetworkProbe()) return@withContext true
                    // The probe itself should have moved the uplink
                    // counter even if its response was lost — but an
                    // uplink-only move is NOT two-way evidence, so
                    // the re-read still needs BOTH directions.
                    val after = runCatching { getStatus() }.getOrNull()
                    if (after != null && trafficFlowsBothWays(baseline, after)) {
                        return@withContext true
                    }
                }
                delay(VERIFY_TRAFFIC_POLL_MS)
            }
            false
        }

    /**
     * One tiny HTTPS fetch forced through the tunnel (see
     * [verifyTunnelTraffic]): `generate_204` is the standard
     * captive-portal probe — 0-byte body, 204 on success. Returns
     * false (not an exception) on any failure, so the caller falls
     * back to the traffic counters. Protected-open so tests can
     * script the probe result without a real VPN network.
     */
    protected open fun vpnNetworkProbe(): Boolean {
        return try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE)
                as? ConnectivityManager ?: return false
            val vpnNetwork = cm.allNetworks.firstOrNull { network ->
                cm.getNetworkCapabilities(network)
                    ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
            } ?: return false
            val conn = vpnNetwork.openConnection(URL(PROBE_URL)) as? HttpURLConnection
                ?: return false
            conn.connectTimeout = PROBE_TIMEOUT_MS.toInt()
            conn.readTimeout = PROBE_TIMEOUT_MS.toInt()
            conn.requestMethod = "GET"
            conn.instanceFollowRedirects = false
            try {
                val code = conn.responseCode
                code in 200..299
            } finally {
                conn.disconnect()
            }
        } catch (_: Exception) {
            false
        }
    }

    // -- Options ---------------------------------------------------------------
    /**
     * Live routing reload. Also mirrors the three flags into the
     * "meta-vpn-persist" prefs under the same keys the plugin used, so
     * the service's stored params / boot path keep seeing them.
     */
    fun setOptions(adblock: Boolean, directIr: Boolean, killSwitch: Boolean) {
        appContext.getSharedPreferences("meta-vpn-persist", Context.MODE_PRIVATE)
            .edit()
            .putBoolean("adblock", adblock)
            .putBoolean("direct_ir", directIr)
            .putBoolean("kill_switch", killSwitch)
            .apply()
        MetaVpnService.setOptions(appContext, adblock, directIr, killSwitch)
    }

    // -- Split tunneling ---------------------------------------------------------
    data class InstalledApp(val packageName: String, val label: String)

    /**
     * Launchable installed apps for the split-tunneling picker (own
     * package excluded — the app always bypasses itself). Runs off the
     * main thread: PackageManager queries are slow. The manifest's
     * <queries> block is what makes other apps visible here without
     * QUERY_ALL_PACKAGES.
     */
    suspend fun getInstalledApps(): List<InstalledApp> = withContext(Dispatchers.IO) {
        val pm = appContext.packageManager
        val own = appContext.packageName
        val out = mutableListOf<InstalledApp>()
        for (app in pm.getInstalledApplications(PackageManager.GET_META_DATA)) {
            if (app == null || app.packageName == null || app.packageName == own) continue
            if (pm.getLaunchIntentForPackage(app.packageName) == null) continue
            val label = pm.getApplicationLabel(app)?.toString() ?: app.packageName
            out.add(InstalledApp(app.packageName, label))
        }
        out.sortBy { it.label.lowercase() }
        out
    }

    data class SplitBypassResult(val applied: Boolean, val reconnecting: Boolean)

    /**
     * Stores a split-tunneling bypass list. If the tunnel is up, the
     * service reconnects (same server/config) to rebuild the TUN with
     * the new list; otherwise the list applies at the next connect.
     */
    fun setSplitBypass(packages: List<String>): SplitBypassResult {
        val wasRunning = MetaVpnService.currentState() == MetaVpnService.STATE_CONNECTED ||
            MetaVpnService.currentState() == MetaVpnService.STATE_CONNECTING
        MetaVpnService.setSplitBypass(appContext, ArrayList(packages))
        return SplitBypassResult(applied = true, reconnecting = wasRunning)
    }

    // -- Real ping ---------------------------------------------------------------
    data class PingResult(val ms: Long, val host: String, val port: Int)

    /**
     * Real ICMP echo latency to the selected server (item 4,
     * 2026-12-10): the encrypted /connect blob is decrypted natively,
     * the proxy endpoint is extracted, and the system ping binary
     * sends one ICMP echo request — no TCP fallback, ever. Throws
     * TunnelException("ping_no_endpoint") / ("ping_failed") — a failed
     * probe is reported as no ping, never a made-up number.
     *
     * The probe stays on the UNDERLYING network, never through the
     * TUN (a probe routed into the tunnel would dial the proxy
     * through itself): while the VPN is up it is bound with
     * `ping -I <iface>` to the underlying non-tun interface, and if
     * no such interface can be determined it reports NO ping rather
     * than a tunnel-routed result. While the VPN is down the default
     * route IS the underlying network, so plain ping is fine.
     */
    suspend open fun ping(config: String): PingResult = withContext(Dispatchers.IO) {
        if (config.isEmpty()) throw TunnelException("missing_config", "No server config provided")
        try {
            val decrypted = ConfigTranslator.decryptInfo(config)
            val endpoint = ConfigTranslator.proxyEndpoint(decrypted)
                ?: throw TunnelException("ping_no_endpoint", "Could not determine the server address")
            val host = endpoint[0]
            val port = endpoint[1].toInt()
            val vpnUp = MetaVpnService.currentState() == MetaVpnService.STATE_CONNECTED ||
                MetaVpnService.currentState() == MetaVpnService.STATE_CONNECTING
            val iface = if (vpnUp) {
                pickUnderlyingInterface(enumerateInterfaces())
                    ?: throw TunnelException(
                        "ping_failed",
                        "No underlying network interface while the VPN is up",
                    )
            } else {
                null
            }
            val ms = icmpPing(host, iface)
            PingResult(ms, host, port)
        } catch (e: TunnelException) {
            throw e
        } catch (_: Exception) {
            throw TunnelException("ping_failed", "Ping failed")
        }
    }

    /**
     * One ICMP echo request via the system ping binary (argument
     * array — NO shell: the host comes from a decrypted server
     * config and is never concatenated into a shell string). The
     * binary missing, ICMP blocked, or no `time=` in the output all
     * mean NO ping — never a TCP fallback.
     */
    private fun icmpPing(host: String, iface: String?): Long {
        val output = try {
            runPingCommand(buildPingCommand(host, iface))
        } catch (e: TunnelException) {
            throw e
        } catch (_: Exception) {
            throw TunnelException("ping_failed", "Ping failed")
        }
        return parsePingOutput(output)
            ?: throw TunnelException("ping_failed", "Ping failed")
    }

    /** Runs the ping binary and returns its combined output. */
    private fun runPingCommand(cmd: List<String>): String {
        val proc = ProcessBuilder(cmd).redirectErrorStream(true).start()
        try {
            if (!proc.waitFor(PING_TIMEOUT_MS + 2_000L, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly()
                throw TunnelException("ping_failed", "Ping timed out")
            }
            return proc.inputStream.bufferedReader().readText()
        } finally {
            try {
                proc.inputStream.close()
            } catch (_: Exception) {
            }
        }
    }

    /** All interfaces as plain data (see [NetIf]). */
    private fun enumerateInterfaces(): List<NetIf> = try {
        Collections.list(NetworkInterface.getNetworkInterfaces()).map {
            NetIf(it.name, it.isUp, it.isLoopback)
        }
    } catch (_: Exception) {
        emptyList()
    }

    companion object {
        private const val CONNECT_TIMEOUT_MS = 30_000L
        private const val DISCONNECT_TIMEOUT_MS = 5_000L
        private const val VPN_PERMISSION_TIMEOUT_MS = 60_000L
        // Item 3: how long awaitConnected waits for the service to
        // leave the pre-start state before treating "no change" as the
        // same-config early return (already on this server).
        private const val STATE_CHANGE_GRACE_MS = 2_000L
        /**
         * Real-traffic verification window ([verifyTunnelTraffic]) and
         * its counter poll interval. 10 s is enough for the probe
         * (5 s socket timeout) plus a counter tick; the smart
         * auto-connect flow bounds each server by connect (35 s) +
         * this window.
         */
        const val VERIFY_TRAFFIC_WINDOW_MS = 10_000L
        private const val VERIFY_TRAFFIC_POLL_MS = 500L
        /** Captive-portal probe URL (0-byte body, 204 on success). */
        private const val PROBE_URL = "https://www.google.com/generate_204"
        private const val PROBE_TIMEOUT_MS = 5_000L
    }
}

/**
 * Two-way traffic evidence from the proxy counters (issue D,
 * 2026-12-11): BOTH the uplink and the downlink total must have
 * grown since [baseline]. A one-direction move is a one-way server
 * (download-only or upload-only) and is NEVER proof of a working
 * connection — the old OR check accepted exactly that, which is how
 * auto-connect settled on a server with download but no upload.
 * Pure logic, unit-tested on the host JVM (VerifyTrafficTest).
 */
internal fun trafficFlowsBothWays(
    baseline: TunnelBridge.VpnStatus,
    now: TunnelBridge.VpnStatus,
): Boolean =
    now.uplinkTotal > baseline.uplinkTotal &&
        now.downlinkTotal > baseline.downlinkTotal

/**
 * One network interface, as seen for ping binding. Plain data instead
 * of `NetworkInterface`, so the pick is unit-testable without Android.
 */
internal data class NetIf(val name: String, val isUp: Boolean, val isLoopback: Boolean)

/** Ping timeout (ms); the binary's `-W` takes whole seconds. */
internal const val PING_TIMEOUT_MS = 3_000

/**
 * Real ICMP echo latency, item 4 (2026-12-10). Pure helpers —
 * unit-tested on the host JVM (PingTest); only the process run itself
 * is Android-dependent.
 */

/** Parses `time=X ms` from ping output; null when there is no echo reply. */
internal fun parsePingOutput(output: String): Long? {
    val match = Regex("""time=([0-9]+(?:\.[0-9]+)?)\s*ms""").find(output) ?: return null
    val ms = match.groupValues[1].toDoubleOrNull() ?: return null
    return maxOf(1, ms.roundToLong())
}

/**
 * The underlying non-tun interface to bind the probe to: the first
 * interface that is up, not loopback, and not a `tun*` device. Null
 * when none can be determined — the caller reports NO ping then,
 * rather than a tunnel-routed result.
 */
internal fun pickUnderlyingInterface(ifs: List<NetIf>): String? =
    ifs.firstOrNull { it.isUp && !it.isLoopback && !it.name.startsWith("tun") }?.name

/** Argument array for the system ping binary — NO shell. */
internal fun buildPingCommand(host: String, iface: String?): List<String> {
    val cmd = mutableListOf("ping", "-c", "1", "-W", (PING_TIMEOUT_MS / 1000).toString())
    if (iface != null) {
        cmd += "-I"
        cmd += iface
    }
    cmd += host
    return cmd
}

/** Tunnel failure, with the same `code` vocabulary the web UI keyed its toasts on. */
class TunnelException(val code: String, message: String) : Exception(message)
