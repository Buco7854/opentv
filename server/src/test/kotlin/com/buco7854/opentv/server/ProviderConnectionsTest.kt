package com.buco7854.opentv.server

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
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
    fun declaredHostGroupsShareOneBudgetWithoutMergingUndeclaredAddresses() {
        val groups = ProviderHostGroups.parse(" Panel.example , cdn.panel.example:8080 ; tv.example,[::1]:9000 ")
        val connections = ProviderConnections(hostGroups = groups)
        val panel = providerKeyOf("https://panel.example/live/alice/secret/1.ts")
        val cdn = providerKeyOf("http://CDN.panel.example:8080/movie/alice/secret/2.mkv")

        assertTrue(connections.tryOpenStream("viewer", panel, "viewer", 1) {})
        assertEquals(1, connections.distinctStreams(cdn, null))
        assertFalse(connections.downloadFits(cdn, 1))
        assertFalse(connections.tryOpenStream("second", cdn, "second", 1) {})
        assertFalse(connections.tryOpenDownload("download", cdn, "movie", 1) {})

        // Same host on an undeclared port, another declared group, and a same-login lookalike
        // host all keep their own budgets.
        for (url in listOf(
            "http://cdn.panel.example/movie/alice/secret/2.mkv",
            "http://tv.example/live/alice/secret/1.ts",
            "http://mirror.example/live/alice/secret/1.ts",
        )) {
            assertTrue(connections.tryOpenStream(url, providerKeyOf(url), url, 1) {}, url)
        }
        assertEquals(1, connections.distinctStreams(providerKeyOf("http://[::1]:9000/live"), null))

        connections.close("viewer")
        assertTrue(connections.tryOpenStream("second", cdn, "second", 1) {})
    }

    @Test
    fun hostGroupsAreExplicitAuthoritiesOnly() {
        assertEquals("panel.example", ProviderHostGroups.parse(null).keyOf("panel.example"))
        assertEquals("panel.example", ProviderHostGroups.parse("  ").keyOf("panel.example"))
        listOf(
            "panel.example", // a group of one
            "panel.example,PANEL.example", // one host twice
            "a.example,b.example;b.example,c.example", // overlapping groups
            "a.example,*.example", // wildcards are not hosts
            "a.example,http://b.example", // URLs, not authorities
            "a.example,user@b.example",
            "a.example,b.example/path",
            "a.example,b.example:443", // default ports are omitted
            "a.example,b.example:80",
            "a.example,b.example:",
            "a.example,b.example:65536",
            "a.example,,b.example",
        ).forEach { spec ->
            assertFailsWith<IllegalArgumentException>(spec) { ProviderHostGroups.parse(spec) }
        }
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
