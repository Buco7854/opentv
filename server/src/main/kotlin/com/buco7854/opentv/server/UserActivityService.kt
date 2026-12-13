package com.buco7854.opentv.server

import com.buco7854.opentv.contract.*
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.core.repo.ResumeRepository
import com.buco7854.opentv.serverdata.db.OpenTvServerDatabase
import com.buco7854.opentv.serverdata.db.FavoriteIdentityRow
import com.buco7854.opentv.serverdata.db.UserFavoriteRow
import com.buco7854.opentv.serverdata.db.UserResumeRow

internal data class AuthorizedFavorite(
    val contentId: String,
    val playlistId: Long,
    val kind: Int,
    val currentChannelId: Long?,
    val addedMs: Long,
)

class UserActivityService(
    private val db: OpenTvServerDatabase,
    private val auth: AuthService,
    private val content: ContentIdentityService,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    suspend fun resume(actor: Actor): List<ResumePointDto> {
        val rows = db.activity().resumeForUser(actor.userId)
        val identities = content.identitiesByContentId(rows.map { it.contentId })
        val access = auth.playlistAccess(actor)
        return rows.mapNotNull { row ->
            val identity = identities[row.contentId] ?: return@mapNotNull null
            if (!access.allows(identity.playlistId)) return@mapNotNull null
            val watched = ResumeRepository.storedProgress(row.positionMs, row.durationMs) == 1f
            ResumePointDto(row.contentId, row.positionMs, row.durationMs, row.updatedAtMs, watched)
        }
    }

    suspend fun saveResume(actor: Actor, request: ResumePointDto) {
        val (identity, channel) = content.requireChannel(request.contentId)
        if (!auth.hasPlaylistAccess(actor, identity.playlistId)) throw ForbiddenApiException()
        if (channel.kind == ChannelKind.LIVE) {
            db.activity().deleteResume(actor.userId, request.contentId)
            return
        }
        val progress = ResumeRepository.progress(request.positionMs, request.durationMs)
        val activity = db.activity()
        if (request.watched || progress == 1f) {
            activity.upsertResume(UserResumeRow(actor.userId, request.contentId, 0, 0, clock()))
        } else {
            val row = progress?.let {
                UserResumeRow(actor.userId, request.contentId, request.positionMs, request.durationMs, clock())
            }
            activity.writeIncompleteResume(actor.userId, request.contentId, row)
        }
    }

    suspend fun deleteResume(actor: Actor, contentId: String) {
        val identity = content.identity(contentId)
        if (!auth.hasPlaylistAccess(actor, identity.playlistId)) throw ForbiddenApiException()
        db.activity().deleteResume(actor.userId, contentId)
    }

    suspend fun clearResume(actor: Actor, playlistId: Long) {
        if (!auth.hasPlaylistAccess(actor, playlistId)) throw ForbiddenApiException()
        db.activity().clearResumeForPlaylist(actor.userId, playlistId)
    }

    suspend fun favorites(actor: Actor, playlistId: Long): List<FavoriteDto> {
        val access = auth.playlistAccess(actor)
        if (!access.allows(playlistId)) throw ForbiddenApiException()
        return authorizedFavorites(actor.userId, access)
            .filter { it.playlistId == playlistId }
            .map { it.toDto() }
    }

    /** Reads favorites and stable identities in one query, then applies one entitlement snapshot. */
    internal suspend fun authorizedFavorites(
        userId: String,
        access: PlaylistAccess,
    ): List<AuthorizedFavorite> = db.activity().favoriteIdentities(userId)
        .mapNotNull { it.toAuthorizedFavorite(access) }

    private fun FavoriteIdentityRow.toAuthorizedFavorite(
        access: PlaylistAccess,
    ): AuthorizedFavorite? {
        if (retired || !access.allows(playlistId)) return null
        return AuthorizedFavorite(
            contentId = contentId,
            playlistId = playlistId,
            kind = kind,
            currentChannelId = currentChannelId,
            addedMs = addedAtMs,
        )
    }

    suspend fun addFavorite(actor: Actor, contentId: String) {
        val identity = content.identity(contentId)
        if (!auth.hasPlaylistAccess(actor, identity.playlistId)) throw ForbiddenApiException()
        db.activity().addFavorite(UserFavoriteRow(actor.userId, contentId, clock()))
    }

    suspend fun removeFavorite(actor: Actor, contentId: String) {
        val identity = content.identity(contentId)
        if (!auth.hasPlaylistAccess(actor, identity.playlistId)) throw ForbiddenApiException()
        db.activity().removeFavorite(actor.userId, contentId)
    }

    suspend fun favoriteIds(actor: Actor, playlistId: Long): Set<String> =
        favorites(actor, playlistId).mapTo(mutableSetOf()) { it.contentId }

    suspend fun prune() {
        db.activity().pruneResume(clock() - 90L * 24 * 60 * 60 * 1000)
    }

    private fun AuthorizedFavorite.toDto() = FavoriteDto(
        contentId = contentId,
        playlistId = playlistId,
        key = contentId,
        kind = kind,
        addedMs = addedMs,
    )
}
