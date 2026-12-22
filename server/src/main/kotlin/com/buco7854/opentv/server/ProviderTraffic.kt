package com.buco7854.opentv.server

import com.buco7854.opentv.contract.ProviderTrafficDto
import java.net.http.HttpResponse
import java.nio.ByteBuffer
import java.util.concurrent.atomic.LongAdder

/** Process-local totals. No URLs, accounts, per-request records or sampling jobs. */
internal class ProviderTraffic(private val clock: ServerClock = ServerClock.SYSTEM) {
    private val sinceMs = clock.nowMs()
    private val requests = LongAdder()
    private val bytes = LongAdder()
    private val starts = LongAdder()
    private val restarts = LongAdder()
    private val reconnects = LongAdder()

    /** Count the response body before decoding, including partial transfers. Preserve
     * the original subscriber's demand, cancellation and ownership of each buffer. */
    fun <T> observe(handler: HttpResponse.BodyHandler<T>): HttpResponse.BodyHandler<T> {
        requests.increment()
        return HttpResponse.BodyHandler { info ->
            val downstream = handler.apply(info)
            object : HttpResponse.BodySubscriber<T> by downstream {
                override fun onNext(item: List<ByteBuffer>) {
                    bytes.add(item.sumOf { it.remaining().toLong() })
                    downstream.onNext(item)
                }
            }
        }
    }

    fun remuxStarted(restart: Boolean) {
        starts.increment()
        if (restart) restarts.increment()
    }

    fun relayReconnecting() = reconnects.increment()

    fun snapshot(connections: ProviderConnections): ProviderTrafficDto {
        val (streams, downloads) = connections.reservedSlots()
        return ProviderTrafficDto(
            sinceMs = sinceMs,
            sampledAtMs = clock.nowMs(),
            activeStreams = streams,
            activeDownloads = downloads,
            httpRequests = requests.sum(),
            httpBytes = bytes.sum(),
            remuxStarts = starts.sum(),
            remuxRestarts = restarts.sum(),
            relayReconnects = reconnects.sum(),
        )
    }
}
