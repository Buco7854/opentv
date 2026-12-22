package com.buco7854.opentv.server

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList

internal fun isProviderUrl(url: String): Boolean =
    url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

/** Group equivalent authorities together. Credentials and media paths never belong in the key. */
fun providerKeyOf(url: String): String {
    if (!isProviderUrl(url)) return "local"
    val uri = runCatching { java.net.URI(url) }.getOrNull()
    val host = uri?.host?.lowercase() ?: return "unknown-provider"
    val defaultPort = if (uri.scheme.equals("https", ignoreCase = true)) 443 else 80
    return if (uri.port == -1 || uri.port == defaultPort) host else "$host:${uri.port}"
}

/**
 * Provider authorities an administrator has declared to be one panel, so they draw on one
 * connection budget. Equivalence is never inferred - not from DNS, and not from matching
 * credentials, which unrelated panels can share. A host outside every group keeps its own key.
 *
 * `OPENTV_PROVIDER_HOST_GROUPS` lists groups separated by `;`, members by `,`. A member is a host
 * or `host:port` exactly as [providerKeyOf] spells it: case-insensitive, default ports omitted.
 * Example: `panel.example,cdn.panel.example;tv.example:8080,10.0.0.5:8080`.
 */
class ProviderHostGroups private constructor(private val canonical: Map<String, String>) {
    /** The budget key for a [providerKeyOf] result. */
    fun keyOf(providerKey: String): String = canonical[providerKey] ?: providerKey

    companion object {
        val NONE = ProviderHostGroups(emptyMap())
        const val ENV = "OPENTV_PROVIDER_HOST_GROUPS"
        private const val MAX_MEMBERS = 256

        fun parse(spec: String?): ProviderHostGroups {
            val groups = spec.orEmpty().split(';').map { it.trim() }.filter { it.isNotEmpty() }
                .map { group -> group.split(',').map { authority(it.trim()) }.distinct() }
            val members = groups.flatten()
            require(members.size <= MAX_MEMBERS) { "$ENV accepts at most $MAX_MEMBERS hosts" }
            require(members.size == members.distinct().size) { "$ENV lists a host in more than one group" }
            groups.forEach { require(it.size >= 2) { "$ENV groups need at least two distinct hosts" } }
            return ProviderHostGroups(groups.flatMap { group -> group.map { it to group.min() } }.toMap())
        }

        private fun authority(member: String): String {
            val uri = runCatching { java.net.URI("http://$member") }.getOrNull()
            require(
                uri != null && uri.host != null && uri.rawUserInfo == null && uri.rawPath.isEmpty() &&
                    uri.rawQuery == null && uri.rawFragment == null && !member.endsWith(':') &&
                    (uri.port == -1 || uri.port in 1..65535) && uri.port != 80 && uri.port != 443
            ) { "$ENV members must be host or host:port with default ports omitted" }
            return providerKeyOf("http://$member")
        }
    }
}

/**
 * One shared budget of concurrent connections to a provider. Live playback, VOD remuxing and
 * downloads all draw on it, because an Xtream panel counts them together against its
 * max_connections - the panel can't tell a live stream from a movie, so neither do we.
 *
 * A connection is identified by its prepared pipeline ([shareKey]). Viewers share only when the
 * playback registry deliberately gives them the same group (currently a watch-together room);
 * two otherwise-independent leases, even for the same content, have separate keys and seats. A
 * new stream is refused once the provider's distinct streams fill the cap - refusing the newcomer
 * rather than cutting off whoever is already watching - though it may still evict background
 * downloads to make room. A download only takes a free slot and never evicts. Evictions run
 * outside the lock so an evicted holder can take its own locks without deadlocking.
 */
class ProviderConnections(
    private val clock: ServerClock = ServerClock.SYSTEM,
    private val hostGroups: ProviderHostGroups = ProviderHostGroups.NONE,
) {

    enum class Kind { STREAM, DOWNLOAD }

    private class Holder(
        val id: String,
        val key: String,
        val shareKey: String,
        val kind: Kind,
        @Volatile var lastMs: Long,
        val evict: () -> Unit,
    )

    private val holders = ConcurrentHashMap<String, Holder>()
    private val lock = Any()
    private val onFreed = CopyOnWriteArrayList<() -> Unit>()

    /** Count shared reads once, independently of the number of viewers. */
    internal fun reservedSlots(): Pair<Int, Int> = synchronized(lock) {
        val slots = holders.values.filter { it.key != "local" }.distinctBy { it.key to it.shareKey }
        val streams = slots.count { it.kind == Kind.STREAM }
        streams to slots.size - streams
    }

    /** Register work to retry when a slot frees (a download waiting for room). */
    fun onSlotFreed(listener: () -> Unit) { onFreed.add(listener) }

    /** Distinct streams reading from [key], ignoring content [exceptShareKey] (which a caller
     *  would share rather than add to). Used to decide whether a new read fits. */
    fun distinctStreams(key: String, exceptShareKey: String?): Int =
        distinctStreams(key, setOfNotNull(exceptShareKey))

    /** Count distinct streams except the reads a room transition is about to replace or retain. */
    fun distinctStreams(key: String, exceptShareKeys: Set<String>): Int {
        val budget = hostGroups.keyOf(key)
        return holders.values.filter {
            it.key == budget && it.kind == Kind.STREAM && it.shareKey !in exceptShareKeys
        }
            .map { it.shareKey }.distinct().size
    }

    /** Evict least-recently-used downloads (under the lock) until content [shareKey] fits under
     *  [cap] distinct connections on [key], then register [holder]. Returns the evicted holders. */
    private fun reserve(id: String, key: String, shareKey: String, cap: Int, kind: Kind, evict: () -> Unit): List<Holder> {
        holders.remove(id)
        val victims = ArrayList<Holder>()
        while (true) {
            val current = holders.values.filter { it.key == key }
            if ((current.map { it.shareKey } + shareKey).distinct().size <= cap) break
            val lru = current.filter { it.kind == Kind.DOWNLOAD }.minByOrNull { it.lastMs } ?: break
            holders.remove(lru.id); victims.add(lru)
        }
        holders[id] = Holder(id, key, shareKey, kind, clock.nowMs(), evict)
        return victims
    }

    /** Reserve a stream slot, but refuse (false) when the provider's distinct streams already
     *  fill [limit] and this content isn't one of them - so a live stream can't cut a viewer. */
    fun tryOpenStream(id: String, providerKey: String, shareKey: String, limit: Int, evict: () -> Unit): Boolean {
        val key = hostGroups.keyOf(providerKey)
        val victims = synchronized(lock) {
            val cap = limit.coerceAtLeast(1)
            val streamKeys = holders.values.filter { it.key == key && it.kind == Kind.STREAM && it.id != id }
                .map { it.shareKey }
            val shared = shareKey in streamKeys
            if (!shared && streamKeys.distinct().size >= cap) return@synchronized null
            reserve(id, key, shareKey, cap, Kind.STREAM, evict)
        }
        victims ?: return false
        victims.forEach { runCatching { it.evict() } }
        return true
    }

    /** Reserve a slot for a background download only if the provider has room; never evicts. */
    fun tryOpenDownload(id: String, providerKey: String, shareKey: String, limit: Int, evict: () -> Unit): Boolean =
        synchronized(lock) {
            val key = hostGroups.keyOf(providerKey)
            val distinct = holders.values.filter { it.key == key }.map { it.shareKey }.distinct()
            if (shareKey in distinct || distinct.size < limit.coerceAtLeast(1)) {
                holders[id] = Holder(id, key, shareKey, Kind.DOWNLOAD, clock.nowMs(), evict)
                true
            } else false
        }

    /** Whether a fresh download could start on [key] right now (its distinct connections are below
     *  [limit]) - a peek for telling the user their download will wait, without reserving. */
    fun downloadFits(providerKey: String, limit: Int): Boolean = synchronized(lock) {
        val key = hostGroups.keyOf(providerKey)
        holders.values.filter { it.key == key }.map { it.shareKey }.distinct().size < limit.coerceAtLeast(1)
    }

    /** Keep a live connection from looking idle to the LRU eviction / stream reaper. */
    fun touch(id: String) { holders[id]?.lastMs = clock.nowMs() }

    /** True while [id] holds a live slot (used to tell an active stream from a prepared-but-idle one). */
    fun isOpen(id: String): Boolean = holders.containsKey(id)

    /** Release a slot; wakes anything waiting for the provider to free up. */
    fun close(id: String) {
        val freed = synchronized(lock) { holders.remove(id) != null }
        if (freed) onFreed.forEach { runCatching { it() } }
    }

    /** Release all reservations and ask their owners to stop. */
    fun closeAll() {
        val closing = synchronized(lock) {
            holders.values.toList().also { holders.clear() }
        }
        closing.forEach { runCatching { it.evict() } }
    }
}
