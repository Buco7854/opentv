package com.buco7854.opentv.server

import com.buco7854.opentv.core.net.ConditionalFetch
import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class ProviderTrafficTest {
    @Test
    fun providerBytesAreCountedBeforeDecodingAndPublicMetadataIsExcluded() = runBlocking {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val text = "Café".repeat(12_000)
        val body = text.toByteArray()
        server.createContext("/feed") { exchange ->
            if (exchange.requestHeaders.getFirst("If-None-Match") == "etag") {
                exchange.sendResponseHeaders(304, -1)
                exchange.close()
            } else {
                exchange.sendResponseHeaders(200, body.size.toLong())
                exchange.responseBody.use { it.write(body) }
            }
        }
        server.start()
        val http = ServerHttp()
        try {
            val url = "http://127.0.0.1:${server.address.port}/feed"
            assertEquals(text, http.fetcher.getText(url))
            assertEquals(text, http.metadataFetcher.getText(url))
            val feed = http.conditionalFetcher.conditionalGet(url, null, null) as ConditionalFetch.Success
            assertEquals(text, feed.body.readLines { it.single() })
            assertEquals(ConditionalFetch.NotModified, http.conditionalFetcher.conditionalGet(url, "etag", null))
            val sample = http.traffic.snapshot(ProviderConnections())
            assertEquals(3L, sample.httpRequests)
            assertEquals(body.size * 2L, sample.httpBytes)
        } finally {
            http.client.close()
            server.stop(0)
        }
    }

    @Test
    fun countsSharedSlotsOnceAndKeepsCumulativeEventsAfterClose() {
        val traffic = ProviderTraffic()
        val connections = ProviderConnections()
        for (viewer in listOf("a", "b")) {
            assertTrue(connections.tryOpenStream(viewer, "tv.example", "room", 2) {})
        }
        assertTrue(connections.tryOpenDownload("file", "tv.example", "movie", 2) {})
        assertTrue(connections.tryOpenStream("offline", "local", "local", 1) {})
        val active = traffic.snapshot(connections)
        assertEquals(1, active.activeStreams)
        assertEquals(1, active.activeDownloads)
        traffic.remuxStarted(false)
        traffic.remuxStarted(true)
        traffic.relayReconnecting()
        connections.closeAll()
        val idle = traffic.snapshot(connections)
        assertEquals(0, idle.activeStreams)
        assertEquals(0, idle.activeDownloads)
        assertEquals(2L, idle.remuxStarts)
        assertEquals(1L, idle.remuxRestarts)
        assertEquals(1L, idle.relayReconnects)
        assertEquals(active.sinceMs, idle.sinceMs)
    }
}
