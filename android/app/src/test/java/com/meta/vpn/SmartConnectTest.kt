package com.meta.vpn

import com.meta.vpn.data.ServerLeaf
import com.meta.vpn.ui.servers.SMART_BATCH_SIZE
import com.meta.vpn.ui.servers.orderBatchByPing
import com.meta.vpn.ui.servers.smartConnectBatches
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for the smart auto-connect batching (ui/servers/
 * SmartConnect.kt) — pure JVM, no Android. Fixtures are synthetic
 * (made-up server ids) — never real server data.
 */
class SmartConnectTest {

    private fun leaf(id: String) = ServerLeaf(id = id, countryId = "de", city = "node-$id")

    // -- Batching ----------------------------------------------------------

    @Test
    fun batches_splitIntoFivesInListOrder() {
        val leaves = (1..12).map { leaf("s$it") }
        val batches = smartConnectBatches(leaves)
        assertEquals(3, batches.size)
        assertEquals(listOf("s1", "s2", "s3", "s4", "s5"), batches[0].map { it.id })
        assertEquals(listOf("s6", "s7", "s8", "s9", "s10"), batches[1].map { it.id })
        assertEquals(listOf("s11", "s12"), batches[2].map { it.id })
    }

    @Test
    fun batches_exactMultipleHasNoEmptyTail() {
        val leaves = (1..10).map { leaf("s$it") }
        assertEquals(2, smartConnectBatches(leaves).size)
    }

    @Test
    fun batches_emptyListIsEmpty() {
        assertTrue(smartConnectBatches(emptyList()).isEmpty())
    }

    @Test
    fun batchSize_isFive() {
        assertEquals(5, SMART_BATCH_SIZE)
    }

    // -- Ordering ----------------------------------------------------------

    @Test
    fun orderByPing_lowestFirst() {
        val batch = listOf(leaf("a"), leaf("b"), leaf("c"), leaf("d"), leaf("e"))
        val pings = mapOf("a" to 120L, "b" to 42L, "c" to 300L, "d" to 87L, "e" to 15L)
        assertEquals(
            listOf("e", "b", "d", "a", "c"),
            orderBatchByPing(batch, pings).map { it.id },
        )
    }

    @Test
    fun orderByPing_unmeasuredGoLastNeverFirst() {
        // A server with no measurement is unknown, not fast: it must
        // never jump ahead of a server with a real low ping.
        val batch = listOf(leaf("a"), leaf("b"), leaf("c"))
        val pings = mapOf("b" to 42L)
        assertEquals(
            listOf("b", "a", "c"),
            orderBatchByPing(batch, pings).map { it.id },
        )
    }

    @Test
    fun orderByPing_equalPingsKeepListOrder() {
        val batch = listOf(leaf("a"), leaf("b"), leaf("c"))
        val pings = mapOf("a" to 50L, "b" to 50L, "c" to 50L)
        assertEquals(
            listOf("a", "b", "c"),
            orderBatchByPing(batch, pings).map { it.id },
        )
    }

    @Test
    fun orderByPing_allUnmeasuredKeepsListOrder() {
        val batch = listOf(leaf("a"), leaf("b"), leaf("c"))
        assertEquals(
            listOf("a", "b", "c"),
            orderBatchByPing(batch, emptyMap()).map { it.id },
        )
    }
}
