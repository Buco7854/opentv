package com.buco7854.opentv.server

import androidx.room.immediateTransaction
import androidx.room.useWriterConnection
import com.buco7854.opentv.serverdata.AuthMethod
import com.buco7854.opentv.serverdata.ClientKind
import com.buco7854.opentv.serverdata.UserRole
import com.buco7854.opentv.serverdata.UserStatus
import com.buco7854.opentv.serverdata.db.AuthSessionRow
import com.buco7854.opentv.serverdata.db.OpenTvServerDatabase
import com.buco7854.opentv.serverdata.db.UserRow
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory

/** Persistent, revocable session storage independent from HTTP delivery. */
internal class PersistentSessionService(
    private val db: OpenTvServerDatabase,
    private val config: AuthConfig,
    private val cleanup: UserStateCleanupCoordinator,
    private val clock: () -> Long,
) {
    suspend fun issue(
        user: UserRow,
        method: String,
        mfa: Boolean,
        clientKind: String = ClientKind.BROWSER,
    ): IssuedSession {
        val issued = prepare(user, method, mfa, clientKind = clientKind)
        db.sessions().insert(issued.row)
        return issued
    }

    suspend fun prepare(
        user: UserRow,
        method: String,
        mfa: Boolean,
        deviceName: String? = null,
        clientKind: String = ClientKind.BROWSER,
    ): IssuedSession {
        val now = clock()
        val token = AuthCrypto.token()
        val row = AuthSessionRow(
            id = UUID.randomUUID().toString(),
            userId = user.id,
            tokenHash = AuthCrypto.hashToken(token),
            csrfToken = "",
            authMethod = method,
            clientKind = clientKind,
            tokenFamilyId = UUID.randomUUID().toString(),
            credentialVersion = db.credentials().password(user.id)?.version ?: 0,
            deviceId = null,
            deviceName = deviceName,
            mfaSatisfiedAtMs = now.takeIf { mfa },
            createdAtMs = now,
            lastSeenAtMs = now,
            idleExpiresAtMs = now + config.sessionIdleMs,
            absoluteExpiresAtMs = now + config.sessionAbsoluteMs,
            revokedAtMs = null,
        )
        return IssuedSession(token, row, user)
    }

    suspend fun authenticate(rawToken: String?, renew: Boolean = true): Pair<Actor, AuthSessionRow>? =
        settle(inspect(rawToken), renew)

    suspend fun authenticateSession(sessionId: String, renew: Boolean = true): Pair<Actor, AuthSessionRow>? =
        settle(inspectSession(sessionId), renew)

    /** Read-only authority check for a bearer token; see [SessionAuthority]. */
    suspend fun inspect(rawToken: String?): SessionAuthority {
        if (rawToken.isNullOrBlank() || rawToken.length > 512) return SessionAuthority.Rejected(null)
        val session = db.sessions().byTokenHash(AuthCrypto.hashToken(rawToken))
            ?: return SessionAuthority.Rejected(null)
        return decide(session)
    }

    /** Read-only authority check for a session id carried by a signed capability. */
    suspend fun inspectSession(sessionId: String): SessionAuthority {
        if (sessionId.isBlank() || sessionId.length > 128) return SessionAuthority.Rejected(null)
        val session = db.sessions().get(sessionId) ?: return SessionAuthority.Rejected(null)
        return decide(session)
    }

    /**
     * Decides a session's current authority from reader-connection state only. The decision
     * itself never waits for SQLite's writer; persisting a rejection is [retire]'s job.
     */
    private suspend fun decide(session: AuthSessionRow): SessionAuthority {
        // Every revocation path already ran its runtime cleanup, so a revoked row needs no
        // further write. A returning client replaying an old bearer must not cost a writer
        // round-trip and a cleanup-lock acquisition on every request it fires.
        if (session.revokedAtMs != null) return SessionAuthority.Rejected(null)
        val now = clock()
        if (session.idleExpiresAtMs <= now ||
            session.absoluteExpiresAtMs <= now ||
            (!config.passwordEnabled && session.authMethod == AuthMethod.PASSWORD)
        ) {
            return SessionAuthority.Rejected(session)
        }
        val user = db.users().get(session.userId)
            ?.takeIf { it.status == UserStatus.ACTIVE }
            ?: return SessionAuthority.Rejected(session)
        if (session.authMethod == AuthMethod.PASSWORD &&
            session.mfaSatisfiedAtMs == null &&
            effectiveRole(user) in config.mfaRequiredRoles
        ) {
            return SessionAuthority.Rejected(session)
        }
        return SessionAuthority.Accepted(actor(user, session), session)
    }

    /** Applies an inspection's persistent consequences inline, for callers outside a request. */
    private suspend fun settle(authority: SessionAuthority, renew: Boolean): Pair<Actor, AuthSessionRow>? =
        when (authority) {
            is SessionAuthority.Rejected -> {
                authority.retire?.let { retire(it) }
                null
            }
            is SessionAuthority.Accepted -> {
                if (renew && needsRenewal(authority.session)) renew(authority.session)
                authority.actor to authority.session
            }
        }

    /** Persists a rejection decided by [inspect] and ends the session's runtime state. */
    suspend fun retire(session: AuthSessionRow) = revoke(session.userId, session.id, clock())

    fun needsRenewal(session: AuthSessionRow): Boolean = clock() - session.lastSeenAtMs >= 60_000

    suspend fun renew(session: AuthSessionRow) {
        db.useWriterConnection { connection ->
            connection.immediateTransaction<Unit> {
                // A queued renewal may acquire the writer after expiry or revocation. Recheck
                // the persistent row and the clock here so it can never resurrect that session.
                val current = db.sessions().get(session.id) ?: return@immediateTransaction
                val now = clock()
                if (current.revokedAtMs == null && current.idleExpiresAtMs > now &&
                    current.absoluteExpiresAtMs > now && needsRenewal(current)
                ) {
                    db.sessions().touch(
                        current.id, now,
                        minOf(now + config.sessionIdleMs, current.absoluteExpiresAtMs),
                    )
                }
            }
        }
    }

    suspend fun recentlyAuthenticated(actor: Actor): AuthSessionRow =
        db.sessions().get(actor.authSessionId)
            ?.takeIf {
                it.userId == actor.userId &&
                    it.revokedAtMs == null &&
                    clock() - it.createdAtMs <= RECENT_AUTHENTICATION_MS
            } ?: throw ForbiddenApiException()

    suspend fun requireMfaSatisfied(actor: Actor): AuthSessionRow {
        requireActive(actor)
        return db.sessions().get(actor.authSessionId)
            ?.takeIf {
                it.userId == actor.userId &&
                    it.revokedAtMs == null &&
                    it.mfaSatisfiedAtMs != null
            } ?: throw ForbiddenApiException()
    }

    suspend fun requireActive(actor: Actor) {
        val now = clock()
        val session = db.sessions().get(actor.authSessionId)
            ?.takeIf {
                it.userId == actor.userId &&
                    it.revokedAtMs == null &&
                    it.idleExpiresAtMs > now &&
                    it.absoluteExpiresAtMs > now
            } ?: throw UnauthenticatedApiException()
        val user = db.users().get(actor.userId)
            ?.takeIf { it.status == UserStatus.ACTIVE }
            ?: throw UnauthenticatedApiException()
        if (session.authMethod == AuthMethod.PASSWORD &&
            session.mfaSatisfiedAtMs == null &&
            effectiveRole(user) in config.mfaRequiredRoles
        ) {
            throw UnauthenticatedApiException()
        }
    }

    suspend fun revokeUser(userId: String, atMs: Long) {
        db.sessions().revokeUser(userId, atMs)
        cleanup.sessionRevoked(userId, null)
    }

    suspend fun revokeOthers(userId: String, currentSessionId: String, atMs: Long) {
        val revokedIds = db.useWriterConnection { connection ->
            connection.immediateTransaction {
                val ids = db.sessions().activeForUser(userId)
                    .filter { it.id != currentSessionId }.map { it.id }
                db.sessions().revokeOthers(userId, currentSessionId, atMs)
                ids
            }
        }
        // Keep the current session's playback and download capabilities intact. Individual
        // revocations use the same cleanup seam as administrator and sign-out operations.
        revokedIds.forEach { cleanup.sessionRevoked(userId, it) }
    }

    suspend fun revoke(userId: String, sessionId: String, atMs: Long) {
        db.sessions().revoke(sessionId, atMs)
        cleanup.sessionRevoked(userId, sessionId)
    }

    private fun actor(user: UserRow, session: AuthSessionRow) = Actor(
        userId = user.id,
        authSessionId = session.id,
        username = user.username,
        displayName = user.displayName,
        roles = setOf(UserRole.USER, effectiveRole(user)),
        authMethod = session.authMethod,
        clientKind = session.clientKind,
    )

    private fun effectiveRole(user: UserRow) =
        if (user.manualRole == UserRole.ADMIN || user.oidcAdmin) UserRole.ADMIN else UserRole.USER

    private companion object {
        const val RECENT_AUTHENTICATION_MS = 5 * 60_000L
    }
}

/**
 * Result of reading one session's authority. A rejection carries the still-live row it
 * should revoke, or null when there is nothing to persist (unknown token, already revoked).
 */
internal sealed interface SessionAuthority {
    class Accepted(val actor: Actor, val session: AuthSessionRow) : SessionAuthority
    class Rejected(val retire: AuthSessionRow?) : SessionAuthority
}

/** Transport-neutral adapter from an opaque credential to the application actor. */
internal class RequestAuthenticator(
    private val sessions: PersistentSessionService,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) : AutoCloseable {
    private val renewingSessions = ConcurrentHashMap.newKeySet<String>()
    private val retiringSessions = ConcurrentHashMap.newKeySet<String>()
    private val log = LoggerFactory.getLogger("opentv.auth")

    suspend fun authenticate(rawToken: String?): Actor? = afterRequest(sessions.inspect(rawToken))

    suspend fun authenticateSession(sessionId: String): Actor? =
        afterRequest(sessions.inspectSession(sessionId))

    private fun afterRequest(authority: SessionAuthority): Actor? = when (authority) {
        is SessionAuthority.Accepted -> {
            renewAfterRequest(authority.session)
            authority.actor
        }
        is SessionAuthority.Rejected -> {
            authority.retire?.let(::retireAfterRequest)
            null
        }
    }

    private fun renewAfterRequest(session: AuthSessionRow) {
        if (!sessions.needsRenewal(session)) return
        // Catalog and guide refreshes share this database's one writer. Authentication reads
        // current session/user authority on every request; last-seen maintenance must not put
        // a returning viewer's favorites, movies and series behind a busy writer. Keep at most
        // one renewal queued per session, owned and cancelled by the server runtime.
        launchOnce(renewingSessions, session.id, "Session activity renewal deferred") {
            sessions.renew(session)
        }
    }

    private fun retireAfterRequest(session: AuthSessionRow) {
        // The 401 is already decided from reader state. A client returning after its session
        // idled out fires its whole page of requests with that bearer at once; persisting the
        // revocation inline queued every one of them behind the catalog writer and the cleanup
        // lock that playback admission holds. Revoke once, off the request path.
        launchOnce(retiringSessions, session.id, "Session revocation deferred") {
            sessions.retire(session)
        }
    }

    private fun launchOnce(
        inFlight: MutableSet<String>,
        sessionId: String,
        failureMessage: String,
        work: suspend () -> Unit,
    ) {
        if (!inFlight.add(sessionId)) return
        scope.launch {
            try {
                work()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                log.warn("{} ({})", failureMessage, failure.javaClass.simpleName)
            } finally {
                inFlight.remove(sessionId)
            }
        }
    }

    override fun close() = scope.cancel()
}
