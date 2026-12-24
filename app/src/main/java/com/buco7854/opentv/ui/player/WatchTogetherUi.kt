package com.buco7854.opentv.ui.player

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Group
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.buco7854.opentv.R
import com.buco7854.opentv.contract.RoomMemberDto
import com.buco7854.opentv.contract.WatchIntentPeer
import com.buco7854.opentv.ui.components.OtvButton
import com.buco7854.opentv.ui.components.OtvTextButton
import com.buco7854.opentv.ui.components.OtvTonalButton
import com.buco7854.opentv.ui.components.ScreenTitle
import com.buco7854.opentv.ui.components.focusHighlight
import com.buco7854.opentv.ui.components.isTelevision
import com.buco7854.opentv.ui.theme.NavigationAccent
import com.buco7854.opentv.ui.theme.ViewingAccent
import kotlinx.coroutines.delay

internal data class WatchTogetherActions(
    val onClose: () -> Unit,
    val onWatchAlone: () -> Unit,
    val onJoin: (String) -> Unit,
    val onAnswerJoin: (String, Boolean) -> Unit,
    val onRequestControl: () -> Unit,
    val onAnswerControl: (String, Boolean) -> Unit,
    val onSetControl: (String, Boolean) -> Unit,
    val onKick: (String) -> Unit,
    val onLeave: () -> Unit,
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WatchTogetherSheet(
    state: WatchTogetherState,
    actions: WatchTogetherActions,
    onDismiss: () -> Unit,
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        sheetMaxWidth = 520.dp,
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) {
        WatchTogetherContent(state, actions)
    }
}

@Composable
internal fun WatchTogetherContent(state: WatchTogetherState, actions: WatchTogetherActions) {
    val initialFocusRequester = remember { FocusRequester() }
    var expandedId by remember(state.selfId, state.isHost) { mutableStateOf<String?>(null) }
    val manageableMember = state.members.firstOrNull {
        state.isHost && it.id != state.selfId && !it.host
    }
    val firstTarget = when {
        state.duplicateRefused -> "close"
        !state.inRoom && state.peers.isNotEmpty() -> "peer:${state.peers.first().id}"
        state.joinRequests.isNotEmpty() -> "join:${state.joinRequests.first().requestId}"
        state.controlRequests.isNotEmpty() -> "control:${state.controlRequests.first().peerId}"
        manageableMember != null -> "member:${manageableMember.id}"
        state.inRoom && !state.canControl -> "request-control"
        state.inRoom -> "leave"
        state.choosing -> "watch-alone"
        else -> null
    }
    if (firstTarget != null && isTelevision()) {
        LaunchedEffect(firstTarget) {
            // The sheet's focus targets become available after its first layout.
            withFrameNanos { }
            initialFocusRequester.requestFocus()
        }
    }

    Column(
        Modifier
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 20.dp)
            .padding(bottom = 28.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ScreenTitle(stringResource(R.string.watch_together_title), Modifier.padding(bottom = 4.dp))

        if (state.duplicateRefused) {
            Text(
                stringResource(R.string.watch_together_duplicate_refused),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.error,
            )
        }
        if (!state.duplicateRefused && !state.inRoom && state.peers.isNotEmpty()) {
            Text(
                // A required join is not an invitation: nothing plays here unless it is
                // accepted, so the wording has to say that rather than merely offer.
                stringResource(
                    if (state.requiresJoin) {
                        R.string.watch_together_duplicate_required
                    } else {
                        R.string.watch_together_offer
                    },
                ),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            state.peers.forEach { peer ->
                WatchPeerRow(
                    name = peerDisplayName(
                        peer,
                        stringResource(R.string.watch_together_your_other_device),
                    ),
                    actionLabel = stringResource(R.string.watch_together_join),
                    onAction = { actions.onJoin(peer.id) },
                    modifier = Modifier.roomFocus(initialFocusRequester.takeIf { firstTarget == "peer:${peer.id}" }),
                )
            }
        }
        if (state.choosing && !state.duplicateRefused) {
            OtvTonalButton(
                onClick = actions.onWatchAlone,
                enabled = !state.transitioning,
                modifier = Modifier.fillMaxWidth().roomFocus(initialFocusRequester.takeIf { firstTarget == "watch-alone" }),
            ) {
                Text(
                    stringResource(
                        if (state.requiresJoin) {
                            R.string.watch_together_dont_join
                        } else {
                            R.string.watch_together_watch_alone
                        },
                    ),
                )
            }
        }
        if (state.duplicateRefused) {
            OtvTonalButton(
                onClick = actions.onClose,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(initialFocusRequester),
            ) {
                Text(stringResource(R.string.common_close))
            }
        }

        state.joinRequests.forEach { request ->
            RoomRequest(
                name = request.peerName,
                description = stringResource(R.string.watch_together_join_request),
                positiveLabel = stringResource(R.string.watch_together_accept),
                focus = initialFocusRequester.takeIf { firstTarget == "join:${request.requestId}" },
                onAnswer = { actions.onAnswerJoin(request.requestId, it) },
            )
        }
        state.controlRequests.forEach { request ->
            RoomRequest(
                name = request.peerName,
                description = stringResource(R.string.watch_together_control_request),
                positiveLabel = stringResource(R.string.watch_together_allow),
                focus = initialFocusRequester.takeIf { firstTarget == "control:${request.peerId}" },
                onAnswer = { actions.onAnswerControl(request.peerId, it) },
            )
        }
        if (state.inRoom) {
            Row(
                Modifier.padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(Icons.Outlined.Group, null, Modifier.size(18.dp), tint = NavigationAccent)
                Text(
                    stringResource(R.string.watch_together_participants, state.members.size),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Column {
                state.members.forEachIndexed { index, member ->
                    key(member.id) {
                        if (index > 0) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        RoomMemberRow(
                            member = member,
                            isSelf = member.id == state.selfId,
                            canManage = state.isHost && member.id != state.selfId && !member.host,
                            expanded = expandedId == member.id,
                            onExpand = { expandedId = if (it) member.id else null },
                            actions = actions,
                            focus = initialFocusRequester.takeIf { firstTarget == "member:${member.id}" },
                        )
                    }
                }
            }
            if (!state.canControl) {
                OtvTonalButton(
                    onClick = actions.onRequestControl,
                    modifier = Modifier.fillMaxWidth().roomFocus(initialFocusRequester.takeIf { firstTarget == "request-control" }),
                ) {
                    Text(stringResource(R.string.watch_together_request_control))
                }
            }
            OtvTextButton(
                onClick = actions.onLeave,
                enabled = !state.transitioning,
                modifier = Modifier.fillMaxWidth().roomFocus(initialFocusRequester.takeIf { firstTarget == "leave" }),
            ) {
                Icon(Icons.AutoMirrored.Outlined.Logout, null, Modifier.size(18.dp))
                Text(stringResource(R.string.watch_together_leave), Modifier.padding(start = 8.dp))
            }
        }
    }
}

internal fun peerDisplayName(peer: WatchIntentPeer, yourOtherDevice: String): String =
    if (peer.sameAccount) yourOtherDevice else peer.name

@Composable
private fun WatchPeerRow(
    name: String,
    actionLabel: String,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        RoomAvatar(name)
        Text(
            name,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        OtvButton(
            onClick = onAction,
            modifier = modifier,
        ) {
            Text(actionLabel, color = MaterialTheme.colorScheme.onPrimary)
        }
    }
}

@Composable
private fun RoomAvatar(name: String, host: Boolean = false, self: Boolean = false) {
    val tint = if (host) NavigationAccent else ViewingAccent
    Box(
        Modifier.size(36.dp).background(tint.copy(alpha = .14f), CircleShape).clearAndSetSemantics {},
        contentAlignment = Alignment.Center,
    ) {
        if (self || name.isBlank()) {
            Icon(Icons.Outlined.Person, null, Modifier.size(21.dp), tint)
        } else {
            val initial = name.trimStart().let { it.substring(0, it.offsetByCodePoints(0, 1)) }
            Text(initial.uppercase(), style = MaterialTheme.typography.labelLarge, color = tint, maxLines = 1)
        }
    }
}

@Composable
private fun RoomRequest(
    name: String,
    description: String,
    positiveLabel: String,
    focus: FocusRequester?,
    onAnswer: (Boolean) -> Unit,
) {
    Column(
        Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(16.dp))
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) {
            RoomAvatar(name)
            Column {
                Text(name.ifBlank { stringResource(R.string.watch_together_someone) },
                    style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(description, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val stacked = maxWidth.value < 210 * LocalDensity.current.fontScale
            val buttons: @Composable (Modifier) -> Unit = { button ->
                OtvTonalButton(onClick = { onAnswer(false) }, modifier = button) {
                    Text(stringResource(R.string.watch_together_decline))
                }
                OtvButton(onClick = { onAnswer(true) }, modifier = button.roomFocus(focus)) {
                    Text(positiveLabel, color = MaterialTheme.colorScheme.onPrimary)
                }
            }
            if (stacked) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { buttons(Modifier.weight(1f)) }
            }
        }
    }
}

private fun Modifier.roomFocus(focus: FocusRequester?) = if (focus != null) focusRequester(focus) else this

@Composable
private fun RoomMemberRow(
    member: RoomMemberDto,
    isSelf: Boolean,
    canManage: Boolean,
    expanded: Boolean,
    onExpand: (Boolean) -> Unit,
    actions: WatchTogetherActions,
    focus: FocusRequester?,
) {
    val role = stringResource(
        when {
            member.host -> R.string.watch_together_host
            member.controller -> R.string.watch_together_controller
            else -> R.string.watch_together_viewer
        },
    )
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(10.dp)
    val trigger = remember { FocusRequester() }
    val television = isTelevision()
    fun collapse() {
        if (television) trigger.requestFocus()
        onExpand(false)
    }
    Row(
        Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        RoomAvatar(member.name, member.host, isSelf)
        Text(
            if (isSelf) stringResource(R.string.watch_together_you) else member.name,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.titleMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        val target = if (canManage) {
            Modifier.roomFocus(focus).focusRequester(trigger).focusHighlight(shape)
                .clickable(role = Role.Button) { onExpand(!expanded) }
                .semantics { contentDescription = "${member.name}, $role" }
                .heightIn(min = 48.dp)
        } else Modifier
        Box(target, contentAlignment = Alignment.Center) {
            Row(
                Modifier.background(if (canManage) colors.surfaceContainerHighest else Color.Transparent, shape)
                    .padding(horizontal = 10.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(role, style = MaterialTheme.typography.labelMedium,
                    color = if (member.host) NavigationAccent else if (canManage) colors.onSurface else colors.onSurfaceVariant)
                if (canManage) Icon(if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    null, Modifier.size(18.dp))
            }
        }
    }
    if (canManage && expanded) {
        OtvTonalButton(
            onClick = {
                collapse()
                actions.onSetControl(member.id, !member.controller)
            },
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(if (member.controller) R.string.watch_together_revoke_control else R.string.watch_together_grant_control))
        }
        OtvTextButton(
            onClick = {
                collapse()
                actions.onKick(member.id)
            },
            modifier = Modifier.fillMaxWidth(),
            danger = true,
        ) { Text(stringResource(R.string.watch_together_kick)) }
    }
}

@Composable
internal fun WatchTogetherNoticeOverlay(notice: WatchTogetherNotice) {
    val message = when (notice.kind) {
        WatchTogetherNoticeKind.ADMIN_MESSAGE -> notice.text.orEmpty()
        WatchTogetherNoticeKind.JOIN_REQUEST -> stringResource(
            R.string.watch_together_wants_join,
            notice.text?.ifBlank { stringResource(R.string.watch_together_someone) }
                ?: stringResource(R.string.watch_together_someone),
        )
        WatchTogetherNoticeKind.CONTROL_REQUEST -> stringResource(
            R.string.watch_together_wants_control,
            notice.text?.ifBlank { stringResource(R.string.watch_together_someone) }
                ?: stringResource(R.string.watch_together_someone),
        )
        WatchTogetherNoticeKind.JOINED -> stringResource(R.string.watch_together_joined)
        WatchTogetherNoticeKind.JOIN_DECLINED ->
            stringResource(R.string.watch_together_join_declined)
        WatchTogetherNoticeKind.CONTROL_GRANTED ->
            stringResource(R.string.watch_together_control_granted)
        WatchTogetherNoticeKind.CONTROL_DENIED ->
            stringResource(R.string.watch_together_control_denied)
        WatchTogetherNoticeKind.ROOM_ENDED ->
            stringResource(R.string.watch_together_room_ended)
        WatchTogetherNoticeKind.ACTION_FAILED ->
            stringResource(R.string.watch_together_action_failed)
    }
    // Only an admin message can be long — up to 1000 characters of someone else's
    // words. The rest are our own one-liners, and giving them a scroll container
    // would mean a focusable overlay stealing D-pad focus for a three-second beat.
    val scrollable = notice.kind == WatchTogetherNoticeKind.ADMIN_MESSAGE
    Surface(
        color = Color.Black.copy(alpha = 0.82f),
        contentColor = Color.White,
        shape = RoundedCornerShape(12.dp),
        shadowElevation = 8.dp,
        modifier = Modifier.widthIn(max = 560.dp),
    ) {
        if (scrollable) {
            // Bound the height rather than the line count, so nothing is unreadable:
            // whatever does not fit is scrolled to instead of ellipsised away. Half
            // the screen keeps the video visible behind it. The overlay deliberately
            // does not take focus: a focused scroll container answers Page Up/Down and
            // nothing a remote sends, so it would buy a television nothing while taking
            // the player's own key handling — show controls, seek — out of the dispatch
            // path for the whole dwell. Keying the scroll state to the notice starts a
            // replacement message at its own first line.
            key(notice.id) {
                val scroll = rememberScrollState()
                // Because nothing here takes focus, a remote cannot scroll this by
                // hand, and clipping without even an ellipsis would hide the tail of a
                // long message with no sign it existed. So the text reads itself: it
                // drifts to the end over the same dwell the notice was given, which is
                // already scaled to its length. A message that fits never moves, and a
                // touch drag outranks the animation, so a phone user can still take over.
                LaunchedEffect(scroll.maxValue) {
                    if (scroll.maxValue == 0) return@LaunchedEffect
                    val travelMs = noticeDwellMs(notice.kind, notice.text?.length ?: 0) -
                        READING_LEAD_IN_MS - READING_TAIL_MS
                    delay(READING_LEAD_IN_MS)
                    scroll.animateScrollTo(
                        scroll.maxValue,
                        tween(travelMs.toInt().coerceAtLeast(1), easing = LinearEasing),
                    )
                }
                Text(
                    message,
                    style = MaterialTheme.typography.bodyLarge,
                    modifier = Modifier
                        .heightIn(max = halfContainerHeight())
                        .verticalScroll(scroll)
                        .padding(horizontal = 20.dp, vertical = 14.dp),
                )
            }
        } else {
            Text(
                message,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
            )
        }
    }
}

@Composable
internal fun WatchTogetherLoadingOverlay() {
    Box(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 72.dp), contentAlignment = Alignment.TopCenter) {
        Surface(
            color = Color.Black.copy(alpha = 0.75f),
            contentColor = Color.White,
            shape = RoundedCornerShape(12.dp),
        ) {
            Row(
                Modifier.padding(horizontal = 18.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(20.dp),
                    strokeWidth = 2.dp,
                    color = ViewingAccent,
                )
                Text(stringResource(R.string.watch_together_syncing), style = MaterialTheme.typography.bodyMedium)
            }
        }
    }
}

/** Half the height of the window the overlay is drawn in, not of the physical screen. */
@Composable
private fun halfContainerHeight(): Dp = with(LocalDensity.current) {
    (LocalWindowInfo.current.containerSize.height / 2).toDp()
}
