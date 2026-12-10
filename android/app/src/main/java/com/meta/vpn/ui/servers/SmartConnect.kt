package com.meta.vpn.ui.servers

import com.meta.vpn.data.ServerLeaf

/**
 * Smart auto-connect batching (pure, JVM-testable — see SmartConnectTest).
 *
 * Flow: the Servers list is walked in batches of [SMART_BATCH_SIZE]
 * (5). Inside a batch every server is pinged first (unmeasured ones
 * included — the ping cache is reused, so a fresh measurement costs
 * nothing), then the batch is tried in lowest-ping-first order. A
 * server only wins when a REAL connection is verified through it
 * (see [com.meta.vpn.tunnel.TunnelBridge.verifyTunnelTraffic] —
 * never the CONNECTED state alone). If no server in the batch
 * verifies, the next batch is tried the same way.
 */

/** Servers tried per batch before moving on. */
const val SMART_BATCH_SIZE = 5

/** Split [leaves] (list order) into batches of [SMART_BATCH_SIZE]. */
fun smartConnectBatches(
    leaves: List<ServerLeaf>,
    batchSize: Int = SMART_BATCH_SIZE,
): List<List<ServerLeaf>> {
    if (leaves.isEmpty() || batchSize <= 0) return emptyList()
    return leaves.chunked(batchSize)
}

/**
 * Order one batch for trying: lowest measured ping first. Servers
 * whose ping could not be measured (null — probe failed or never ran)
 * go LAST: an unmeasured server is not "fast", it is unknown, and
 * must never jump ahead of a server with a real low ping. Stable:
 * equal pings keep list order.
 */
fun orderBatchByPing(batch: List<ServerLeaf>, pings: Map<String, Long>): List<ServerLeaf> =
    batch.sortedWith(
        compareBy<ServerLeaf> { pings[it.id] == null }
            .thenBy { pings[it.id] ?: Long.MAX_VALUE },
    )
