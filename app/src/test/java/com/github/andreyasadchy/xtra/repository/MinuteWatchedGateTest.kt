package com.github.andreyasadchy.xtra.repository

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MinuteWatchedGateTest {
    @Test fun `two senders on the same stream report one minute per minute`() {
        val gate = MinuteWatchedGate()
        val player = (1..5).map { it * 60_000L }
        val chat = player.map { it + 7_000L }
        val sent = (player + chat).sorted().count { gate.tryReport("user", "stream", it) }
        assertEquals(5, sent)
    }

    @Test fun `a single sender is never held back, even by a slightly early tick`() {
        val gate = MinuteWatchedGate()
        assertTrue(gate.tryReport("user", "stream", 60_000L))
        assertTrue(gate.tryReport("user", "stream", 119_500L))
        assertFalse(gate.tryReport("user", "stream", 120_000L))
    }

    @Test fun `another stream or account reports at once`() {
        val gate = MinuteWatchedGate()
        assertTrue(gate.tryReport("user", "stream", 60_000L))
        assertTrue(gate.tryReport("user", "other stream", 61_000L))
        assertTrue(gate.tryReport("other user", "other stream", 62_000L))
    }
}
