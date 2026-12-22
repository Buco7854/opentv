package com.buco7854.opentv.server

import com.buco7854.opentv.serverdata.db.OpenTvServerDatabase
import com.buco7854.opentv.serverdata.db.readCatalogSnapshot
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Coroutine-friendly per-playlist read/write gate. Readers remain concurrent; a queued writer
 * prevents new readers and waits for the readers already inside, avoiding refresh starvation.
 */
internal class CatalogGate {
    private val state = Mutex()
    private var readers = 0
    private var readersDrained = completedSignal()
    private var writer: CompletableDeferred<Unit>? = null
    private var published: PublishedCatalog? = null

    suspend fun <T> publish(db: OpenTvServerDatabase, playlistId: Long, block: suspend () -> T): T {
        val catalog = PublishedCatalog()
        return exclusive(catalog) {
            catalog.duringUpdate(db, playlistId, block)
        }
    }

    suspend fun <T> read(block: suspend () -> T): T {
        while (true) {
            var snapshot: PublishedCatalog? = null
            val activeWriter = state.withLock {
                writer?.let {
                    snapshot = published
                    return@withLock it
                }
                if (readers == 0) readersDrained = CompletableDeferred()
                readers++
                null
            }
            if (activeWriter == null) break
            val result = snapshot?.read(block)
            if (result != null) return result.getOrThrow()
            activeWriter.await()
        }
        try {
            return block()
        } finally {
            // A disconnected request can be cancelled while the state mutex is busy.
            // Leaving a reader counted would block the next refresh and every later read.
            withContext(NonCancellable) {
                state.withLock {
                    readers--
                    check(readers >= 0)
                    if (readers == 0) readersDrained.complete(Unit)
                }
            }
        }
    }

    suspend fun <T> write(block: suspend () -> T): T = exclusive(null, block)

    private suspend fun <T> exclusive(snapshot: PublishedCatalog?, block: suspend () -> T): T {
        val completion = CompletableDeferred<Unit>()
        var ownsWriterSlot = false
        try {
            while (true) {
                var readersToDrain: CompletableDeferred<Unit>? = null
                val activeWriter = state.withLock {
                    writer?.let { return@withLock it }
                    writer = completion
                    published = snapshot
                    ownsWriterSlot = true
                    readersToDrain = readersDrained.takeIf { readers > 0 }
                    null
                }
                if (activeWriter == null) {
                    readersToDrain?.await()
                    break
                }
                activeWriter.await()
            }
            return block()
        } finally {
            if (ownsWriterSlot) {
                withContext(NonCancellable) {
                    snapshot?.close()
                    state.withLock {
                        check(writer === completion)
                        writer = null
                        published = null
                        completion.complete(Unit)
                    }
                }
            }
        }
    }

    private companion object {
        fun completedSignal() = CompletableDeferred<Unit>().also { it.complete(Unit) }
    }
}

/**
 * SQLite WAL keeps the prior generation alive until the last reader releases it.
 * One short-lived reader owns this connection and runs read-only catalog operations
 * serially. The writer remains free to yield between identity batches. Only catalog
 * reads enter here, never authentication, authorization, provider I/O or playback.
 */
internal class PublishedCatalog : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<PublishedCatalog>

    private class Finished : CancellationException()
    private class Request(val run: suspend () -> Unit, val discarded: () -> Unit)
    private val requests = Channel<Request>(onUndeliveredElement = { it.discarded() })

    suspend fun <T> duringUpdate(db: OpenTvServerDatabase, playlistId: Long, update: suspend () -> T): T =
        coroutineScope {
            val ready = CompletableDeferred<Unit>()
            launch(this@PublishedCatalog) {
                db.readCatalogSnapshot {
                    // BEGIN DEFERRED alone does not establish a version.
                    db.playlistDao().get(playlistId)
                    ready.complete(Unit)
                    // Even a child launched by a read must not access the native
                    // connection in parallel with a sibling.
                    withContext(Dispatchers.IO.limitedParallelism(1)) {
                        for (request in requests) request.run()
                    }
                }
            }
            ready.await()
            try {
                update()
            } finally {
                close()
            }
        }

    fun close() { requests.cancel(Finished()) }

    /** Null means publication finished before admission or a new identity needs a writer. */
    suspend fun <T> read(block: suspend () -> T): Result<T>? {
        val answer = CompletableDeferred<Result<T>>()
        try {
            requests.send(Request(
                run = { if (answer.isActive) answer.complete(runCatching { block() }) },
                discarded = { answer.cancel(Finished()) },
            ))
            val result = answer.await()
            return result.takeUnless { it.exceptionOrNull() is UnpublishedIdentity }
        } catch (_: Finished) {
            return null
        } finally {
            answer.cancel()
        }
    }
}

internal class UnpublishedIdentity : Exception()
