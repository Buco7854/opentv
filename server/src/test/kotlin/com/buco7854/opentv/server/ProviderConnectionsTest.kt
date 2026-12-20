package com.buco7854.opentv.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ProviderConnectionsTest {
    private class MutableClock(var value: Long = 0) : ServerClock {
        override fun nowMs() = value
    }

    @Test
    fun capacityPreflightIgnoresOnlyTheViewersOwnTransportOrSharedRead() {
        val connections = ProviderConnections()
        val gate = StreamGate(connections)
        try {
            assertTrue(gate.admit(transcodeGateId("phone"), "provider", 1))
            assertEquals(0, gate.otherStreams("provider", "phone", "phone"))
            assertEquals(1, gate.otherStreams("provider", "tv", "tv"))
            gate.release(transcodeGateId("phone"))
            assertTrue(gate.admit("phone", "provider", 1))
            assertEquals(0, gate.otherStreams("provider", "phone", "room"))
            assertEquals(1, gate.otherStreams("provider", "tv", "room"))
            gate.release("phone")
            assertTrue(gate.admit("room", "provider", 1))
            assertEquals(0, gate.otherStreams("provider", "tv", "room"))
            assertEquals(1, gate.otherStreams("provider", "guest", "other-room"))
        } finally {
            gate.close()
        }
    }

    @Test
    fun equivalentProviderAddressesUseTheSameBudget() {
        val key = providerKeyOf("https://panel.example/live/a")
        assertEquals(key, providerKeyOf("https://PANEL.example:443/series/b"))
        assertEquals(key, providerKeyOf("HTTPS://PANEL.example/live/a"))
        assertEquals("panel.example:8080", providerKeyOf("http://Panel.example:8080/movie"))
        assertEquals("local", providerKeyOf("/media/movie.mp4"))
    }

    @Test
    fun sharedContentUsesOneProviderSeat() {
        val connections = ProviderConnections()
        assertTrue(connections.tryOpenStream("one", "provider", "movie", 1) {})
        assertTrue(connections.tryOpenStream("two", "provider", "movie", 1) {})
        assertEquals(1, connections.distinctStreams("provider", null))
        assertFalse(connections.tryOpenStream("three", "provider", "other", 1) {})
    }

    @Test
    fun streamEvictsLeastRecentlyUsedDownloadButNotViewer() {
        val clock = MutableClock()
        val connections = ProviderConnections(clock)
        val evicted = mutableListOf<String>()
        assertTrue(connections.tryOpenDownload("old", "provider", "download-1", 2) { evicted += "old" })
        clock.value = 10
        assertTrue(connections.tryOpenDownload("new", "provider", "download-2", 2) { evicted += "new" })

        assertTrue(connections.tryOpenStream("viewer", "provider", "live", 2) {})
        assertEquals(listOf("old"), evicted)
        assertFalse(connections.isOpen("old"))
        assertTrue(connections.isOpen("new"))
        assertTrue(connections.isOpen("viewer"))
    }
}
