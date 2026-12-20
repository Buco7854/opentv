package com.buco7854.opentv.hub

import com.buco7854.opentv.contract.AccountProgressDto
import com.buco7854.opentv.contract.AdminDownloadDto
import com.buco7854.opentv.contract.AdminUserDto
import com.buco7854.opentv.contract.ApproveOidcRequestDto
import com.buco7854.opentv.contract.AuthSessionDto
import com.buco7854.opentv.contract.CreateUserRequestDto
import com.buco7854.opentv.contract.CreatedUserDto
import com.buco7854.opentv.contract.PendingOidcDto
import com.buco7854.opentv.contract.PlaylistIdsDto
import com.buco7854.opentv.contract.ResetUserDto
import com.buco7854.opentv.contract.SessionCommandDto
import com.buco7854.opentv.contract.SessionDto
import com.buco7854.opentv.contract.SettingsDto
import com.buco7854.opentv.contract.UpdateUserRequestDto
import com.buco7854.opentv.core.net.Urls

/** Short-lived facade for a single authenticated HubClient call. A null user selects self-service. */
class HubManagement(private val api: HubApi, private val credentials: HubCredentials) {
    private fun url(path: String) = HubEndpoints.api(credentials.baseUrl, path)
    private fun segment(id: String): String {
        require(id.isNotBlank() && id != "." && id != "..")
        return Urls.encodePathSegment(id)
    }

    private fun user(id: String) = "/admin/users/${segment(id)}"
    private fun activity(id: String?) = id?.let(::user) ?: "/auth"
    private fun assignments(id: String?) = url(id?.let { "${user(it)}/playlists" } ?: "/admin/playlist-template")
    private suspend fun delete(path: String) {
        api.send(credentials, "DELETE", url(path), null)
    }

    suspend fun users() = api.getList(credentials, url("/admin/users"), AdminUserDto.serializer())
    suspend fun create(request: CreateUserRequestDto) = api.post(
        credentials, url("/admin/users"), CreateUserRequestDto.serializer(), request, CreatedUserDto.serializer(),
    )
    suspend fun update(id: String, request: UpdateUserRequestDto) = api.post(
        credentials, url("${user(id)}/update"), UpdateUserRequestDto.serializer(), request, AdminUserDto.serializer(),
    )
    suspend fun reset(id: String) =
        api.postEmpty(credentials, url("${user(id)}/reset"), ResetUserDto.serializer())
    suspend fun removeUser(id: String) = delete(user(id))

    suspend fun sessions(id: String?) =
        api.getList(credentials, url("${activity(id)}/sessions"), AuthSessionDto.serializer())
    suspend fun revoke(id: String?, session: String) = delete("${activity(id)}/sessions/${segment(session)}")
    suspend fun revokeAll(id: String?) {
        if (id == null) delete("/auth/sessions")
        else api.send(credentials, "POST", url("${user(id)}/revoke-sessions"), null)
    }

    // Both endpoints return the same title, position, duration and update fields.
    suspend fun progress(id: String?) =
        api.getList(credentials, url("${activity(id)}/progress"), AccountProgressDto.serializer())
    suspend fun removeProgress(id: String?, content: String) = delete("${activity(id)}/progress/${segment(content)}")
    suspend fun clearMyProgress() = delete("/auth/progress")

    suspend fun playlists() = api.playlists(credentials)
    suspend fun template() = api.get(credentials, assignments(null), PlaylistIdsDto.serializer())
    suspend fun assign(id: String?, ids: List<Long>) =
        api.postNoContent(credentials, assignments(id), PlaylistIdsDto.serializer(), PlaylistIdsDto(ids))

    suspend fun pending() = api.getList(credentials, url("/admin/oidc/pending"), PendingOidcDto.serializer())
    suspend fun approve(identity: PendingOidcDto, userId: String?) = api.post(
        credentials, url("/admin/oidc/approve"), ApproveOidcRequestDto.serializer(),
        ApproveOidcRequestDto(identity.issuer, identity.subject, userId), AdminUserDto.serializer(),
    )

    suspend fun downloads() = api.getList(credentials, url("/admin/downloads"), AdminDownloadDto.serializer())
    suspend fun cancelDownload(blob: String) = delete("/admin/downloads/blobs/${segment(blob)}")
    suspend fun playback() = api.getList(credentials, url("/admin/playback"), SessionDto.serializer())
    suspend fun control(id: String, command: SessionCommandDto) = api.postNoContent(
        credentials, url("/admin/playback/${segment(id)}/command"), SessionCommandDto.serializer(), command,
    )
    suspend fun stop(id: String) = delete("/admin/playback/${segment(id)}")

    suspend fun passwordEnabled() = api.authCapabilities(credentials.baseUrl).passwordEnabled
    suspend fun settings() = api.get(credentials, url("/settings"), SettingsDto.serializer())
    suspend fun saveSettings(value: SettingsDto) {
        api.send(credentials, "PUT", url("/settings"), api.body(SettingsDto.serializer(), value))
    }
}
