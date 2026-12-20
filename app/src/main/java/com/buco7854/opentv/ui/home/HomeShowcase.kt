package com.buco7854.opentv.ui.home

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.buco7854.opentv.R
import com.buco7854.opentv.core.model.ChannelKind
import com.buco7854.opentv.source.CatalogItem
import com.buco7854.opentv.source.encode
import com.buco7854.opentv.ui.components.OtvTextButton
import com.buco7854.opentv.ui.components.RequestInitialFocusOnTv
import com.buco7854.opentv.ui.components.WatchProgressBar
import com.buco7854.opentv.ui.components.focusHighlight
import com.buco7854.opentv.ui.components.isTelevision
import com.buco7854.opentv.ui.components.kindLabel
import com.buco7854.opentv.ui.details.episodeTag
import com.buco7854.opentv.ui.details.formatDuration
import com.buco7854.opentv.ui.theme.NavigationAccent
import kotlinx.coroutines.launch

private val Tile = RoundedCornerShape(12.dp)
private val Backdrop = Color(0xFF0D0E11)
private val Scrim = Color.White.copy(alpha = .14f)
private val TileColors = listOf(0xFF962F26, 0xFF205A92, 0xFF93532B, 0xFF166960, 0xFF734182, 0xFF414486)
    .map { Color(it) }

private enum class HeroLayout(val alignment: Alignment, val textWidth: Float, val top: Dp, val bottom: Dp) {
    Phone(Alignment.BottomCenter, 1f, 124.dp, 24.dp),
    Wide(Alignment.CenterStart, .62f, 84.dp, 54.dp),
    // Keep the carousel controls level with Play so Down moves directly to the shelf.
    Television(Alignment.BottomStart, .70f, 76.dp, 16.dp);

    fun height(screenHeight: Dp) = when (this) {
        Television -> (screenHeight * .53f).coerceIn(240.dp, 386.dp)
        Wide -> 386.dp
        Phone -> (screenHeight * .46f).coerceIn(310.dp, 368.dp)
    }
}

@Composable
private fun heroLayout(width: Dp) = when {
    isTelevision() && width >= 560.dp -> HeroLayout.Television
    width >= 640.dp -> HeroLayout.Wide
    else -> HeroLayout.Phone
}

/** Match the eventual hero and shelf without exposing fake titles or focus targets. */
@Composable
internal fun HomePending(modifier: Modifier = Modifier) {
    val label = stringResource(R.string.common_loading)
    BoxWithConstraints(modifier.fillMaxWidth().semantics {
        contentDescription = label
        progressBarRangeInfo = ProgressBarRangeInfo.Indeterminate
    }) {
        val layout = heroLayout(maxWidth)
        val phone = layout == HeroLayout.Phone
        val inset = if (phone) 16.dp else 24.dp
        val available = maxWidth - inset * 2
        val colors = MaterialTheme.colorScheme
        val bar = Modifier.background(colors.surfaceContainerHigh, Tile)
        Column(Modifier.fillMaxWidth().background(colors.background)) {
            Column(
                Modifier.fillMaxWidth().height(layout.height(LocalConfiguration.current.screenHeightDp.dp))
                    .background(Brush.verticalGradient(listOf(colors.surfaceContainer, colors.background)))
                    .padding(horizontal = inset, vertical = 48.dp),
                horizontalAlignment = if (phone) Alignment.CenterHorizontally else Alignment.Start,
                verticalArrangement = Arrangement.spacedBy(16.dp, if (phone) Alignment.Bottom else Alignment.CenterVertically),
            ) {
                Spacer(Modifier.widthIn(max = 420.dp).fillMaxWidth(.65f).height(32.dp).then(bar))
                Spacer(Modifier.widthIn(max = 220.dp).fillMaxWidth(.38f).height(14.dp).then(bar))
                Spacer(Modifier.widthIn(max = 280.dp).fillMaxWidth(.48f).height(48.dp).background(colors.surfaceContainerHigh, CircleShape))
            }
            Spacer(Modifier.padding(start = inset, top = 32.dp, bottom = 22.dp).size(174.dp, 20.dp).then(bar))
            val previewWidth = (available * .76f).coerceAtMost(310.dp)
            Row(Modifier.padding(start = inset, end = if (phone) 0.dp else inset),
                horizontalArrangement = Arrangement.spacedBy(if (phone) 12.dp else 18.dp)) {
                if (phone) {
                    val card = Modifier.height(previewWidth * 9 / 16).background(colors.surfaceContainer, Tile)
                    Spacer(Modifier.width(previewWidth).then(card))
                    Spacer(Modifier.weight(1f).then(card))
                } else {
                    repeat(4) { Spacer(Modifier.weight(1f).aspectRatio(16f / 9).background(colors.surfaceContainer, Tile)) }
                }
            }
        }
    }
}

@Composable
internal fun HomeShowcase(
    feed: HomeFeed,
    onSearch: () -> Unit,
    onLive: () -> Unit,
    onPlay: (CatalogItem) -> Unit,
    onOpen: (CatalogItem) -> Unit,
    onFavorite: (CatalogItem, Boolean) -> Unit,
    onRetry: () -> Unit,
    onSignIn: () -> Unit,
) = key(feed.source.encode()) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val width = maxWidth
        val layout = heroLayout(width)
        val tv = layout == HeroLayout.Television
        val wide = layout != HeroLayout.Phone
        val inset = if (wide) 24.dp else 16.dp
        val gap = if (wide) 18.dp else 12.dp
        val available = width - inset * 2
        // Clip the shelf at the TV gutters so a sliver of the next title never sits at the screen edge.
        val shelf = if (tv) Modifier.padding(horizontal = inset) else Modifier
        val shelfPadding = PaddingValues(horizontal = if (tv) 0.dp else inset)
        val featured = feed.featured
        if (featured.isEmpty() && (feed.loading || feed.loadingLive) && !feed.signedOut && !feed.failed) {
            HomePending()
            return@BoxWithConstraints
        }
        Column(Modifier.fillMaxWidth().padding(bottom = 16.dp)) {
            Box(Modifier.fillMaxWidth()) {
                if (featured.isNotEmpty()) {
                    val pager = rememberPagerState(pageCount = { featured.size })
                    val scope = rememberCoroutineScope()
                    HorizontalPager(
                        state = pager,
                        key = { featured[it].item.ref.homeKey },
                        modifier = Modifier.fillMaxWidth(),
                    ) { index ->
                        val title = featured[index]
                        val item = title.item
                        Hero(
                            title = title, layout = layout, inset = inset, selected = pager.currentPage == index,
                            hasIndicators = featured.size > 1,
                            favorite = feed.favorites?.contains(item.ref.homeKey)?.takeUnless { item.kind == ChannelKind.SERIES },
                            onPlay = { onPlay(item) },
                            onDetails = { if (item.kind == ChannelKind.LIVE) onLive() else onOpen(item) },
                            onFavorite = { onFavorite(item, it) },
                        )
                    }
                    if (featured.size > 1) {
                        Row(
                            Modifier.align(if (wide) Alignment.BottomEnd else Alignment.BottomCenter)
                                .padding(horizontal = inset, vertical = if (tv) 18.dp else 4.dp),
                        ) {
                            repeat(featured.size) { i ->
                                val active = pager.currentPage == i
                                Box(
                                    Modifier.size(44.dp).focusHighlight(CircleShape).clip(CircleShape)
                                        .clickable(
                                            role = Role.Button,
                                            onClickLabel = stringResource(R.string.home_featured, i + 1),
                                            onClick = { scope.launch { pager.animateScrollToPage(i) } },
                                        ),
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Box(
                                        Modifier.size(if (active) 24.dp else 7.dp, 7.dp)
                                            .background(Color.White.copy(alpha = if (active) 1f else .5f), CircleShape),
                                    )
                                }
                            }
                        }
                    }
                }
                // Compact layouts already have a persistent Search destination in the dock.
                val searchInk = if (featured.isEmpty()) MaterialTheme.colorScheme.onSurface else Color.White
                if (wide) Row(
                    Modifier.padding(horizontal = inset, vertical = if (tv) 18.dp else 12.dp).widthIn(max = 370.dp)
                        .fillMaxWidth().heightIn(min = 46.dp).focusHighlight(CircleShape).clip(CircleShape)
                        .background(if (featured.isEmpty()) MaterialTheme.colorScheme.surfaceContainer else Color.Black.copy(alpha = .42f))
                        .border(1.dp, searchInk.copy(alpha = .18f), CircleShape)
                        .clickable(role = Role.Button, onClick = onSearch)
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.spacedBy(9.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(Icons.Outlined.Search, contentDescription = null, tint = searchInk, modifier = Modifier.size(19.dp))
                    Text(stringResource(R.string.home_search), color = searchInk, style = MaterialTheme.typography.bodyMedium,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            if (feed.recent.isNotEmpty()) {
                var expanded by rememberSaveable { mutableStateOf(false) }
                val count = when {
                    tv -> ((available + gap) / 176.dp).toInt().coerceIn(3, 5)
                    wide -> 4
                    else -> 2
                }
                val columnWidth = (available - gap * (count - 1)) / count
                val tileWidth = when {
                    wide -> columnWidth
                    feed.recent.size == 1 -> available.coerceAtMost(400.dp)
                    else -> (available * .76f).coerceAtMost(310.dp)
                }
                RowHeading(
                    stringResource(R.string.home_continue), inset,
                    if (feed.recent.size > 1) stringResource(if (expanded) R.string.common_collapse else R.string.home_view_all) else null,
                ) { expanded = !expanded }
                if (expanded) {
                    feed.recent.chunked(count).forEach { entries ->
                        Row(Modifier.fillMaxWidth().padding(horizontal = inset, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(gap)) {
                            entries.forEach { entry ->
                                ResumeCard(entry, columnWidth) { onPlay(entry.item) }
                            }
                        }
                    }
                } else {
                    LazyRow(shelf, contentPadding = shelfPadding, horizontalArrangement = Arrangement.spacedBy(gap)) {
                        items(feed.recent, key = { it.item.ref.homeKey }) { entry ->
                            ResumeCard(entry, tileWidth) { onPlay(entry.item) }
                        }
                    }
                }
            }
            if (feed.live.isNotEmpty() || (feed.loadingLive && !feed.failed)) {
                RowHeading(stringResource(R.string.home_on_now), inset, stringResource(R.string.home_guide), onLive)
                val widthPerChannel = when {
                    tv -> {
                        val columns = ((available + gap) / 160.dp).toInt().coerceIn(3, 6)
                        (available - gap * (columns - 1)) / columns
                    }
                    wide -> ((available - gap * 5) / 6).coerceAtLeast(132.dp)
                    else -> (available * .45f).coerceIn(150.dp, 200.dp)
                }
                LazyRow(shelf, contentPadding = shelfPadding, horizontalArrangement = Arrangement.spacedBy(gap)) {
                    if (feed.loadingLive && feed.live.isEmpty()) {
                        items(6) {
                            Spacer(Modifier.width(widthPerChannel).height(150.dp)
                                .background(MaterialTheme.colorScheme.surfaceContainer, Tile))
                        }
                    }
                    items(feed.live, key = { it.ref.homeKey }) { item ->
                        LiveCard(item, widthPerChannel, feed.favorites?.contains(item.ref.homeKey) == true) { onPlay(item) }
                    }
                }
            }
            if (feed.signedOut || (feed.failed && !feed.loading && featured.isEmpty())) {
                Column(Modifier.padding(horizontal = inset, vertical = 12.dp)) {
                    Text(stringResource(if (feed.signedOut) R.string.source_signed_out_title else R.string.source_load_failed))
                    OtvTextButton(onClick = if (feed.signedOut) onSignIn else onRetry) {
                        Text(stringResource(if (feed.signedOut) R.string.hub_sign_in_again else R.string.common_retry))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun Hero(
    title: HomeTitle,
    layout: HeroLayout,
    inset: Dp,
    selected: Boolean,
    hasIndicators: Boolean,
    favorite: Boolean?,
    onPlay: () -> Unit,
    onDetails: () -> Unit,
    onFavorite: (Boolean) -> Unit,
) {
    val item = title.item
    val isLive = item.kind == ChannelKind.LIVE
    val config = LocalConfiguration.current
    val wide = layout != HeroLayout.Phone
    val tv = layout == HeroLayout.Television
    val compact = !wide && config.screenWidthDp < 360
    val height = layout.height(config.screenHeightDp.dp)
    val shortTv = tv && config.screenHeightDp < 640
    val (titleSize, titleHeight) = when {
        shortTv -> 31.sp to 36.sp
        wide -> 38.sp to 44.sp
        compact -> 25.sp to 29.sp
        else -> 29.sp to 34.sp
    }
    val focus = remember { FocusRequester() }
    if (selected) RequestInitialFocusOnTv(focus)
    Box(
        Modifier.fillMaxWidth().heightIn(min = height)
            .background(Brush.linearGradient(listOf(Color(0xFF572E22), Backdrop))),
        contentAlignment = layout.alignment,
    ) {
        if (!item.imageUrl.isNullOrBlank()) {
            val context = LocalContext.current
            AsyncImage(
                model = remember(context, item.imageUrl) {
                    ImageRequest.Builder(context).data(item.imageUrl).crossfade(200).build()
                },
                contentDescription = null,
                contentScale = if (isLive) ContentScale.Fit else ContentScale.Crop,
                alignment = androidx.compose.ui.BiasAlignment(0f, -.6f),
                modifier = Modifier.matchParentSize().then(if (wide) Modifier.padding(start = 180.dp) else Modifier),
            )
        }
        Box(
            Modifier.matchParentSize()
                .background(Brush.verticalGradient(0f to Color.Black.copy(alpha = .44f),
                    .32f to Color.Transparent, .68f to Backdrop.copy(alpha = .73f), 1f to Backdrop))
                .then(if (wide) Modifier.background(Brush.horizontalGradient(
                    0f to Backdrop, .48f to Backdrop.copy(alpha = .76f), 1f to Color.Transparent)) else Modifier),
        )
        Column(
            Modifier.fillMaxWidth(layout.textWidth)
                .padding(start = inset, end = inset, top = layout.top,
                    bottom = if (!wide && hasIndicators) 54.dp else layout.bottom),
            horizontalAlignment = if (wide) Alignment.Start else Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (shortTv) 8.dp else 10.dp),
        ) {
            Text(item.title, fontWeight = FontWeight.Bold, color = Color.White,
                fontSize = titleSize, lineHeight = titleHeight,
                letterSpacing = (-1).sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                textAlign = if (wide) TextAlign.Start else TextAlign.Center)
            val context = listOfNotNull(
                item.airDate?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) },
                episodeTag(item) ?: item.genre ?: kindLabel(item.kind),
                title.remainingMs?.let { timeLeft(it) } ?: item.durationSecs?.takeIf { it > 0 }?.let(::formatDuration),
            )
            Text(context.joinToString("   ·   "), style = MaterialTheme.typography.bodyMedium, color = Color.White.copy(alpha = .9f),
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (wide && !title.description.isNullOrBlank()) {
                Text(title.description, maxLines = if (tv && config.screenHeightDp < 510) 1 else 2,
                    overflow = TextOverflow.Ellipsis,
                    style = if (shortTv) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
                    color = Color.White.copy(alpha = .86f))
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp, if (wide) Alignment.Start else Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                HeroAction(
                    stringResource(if (title.remainingMs != null) R.string.common_resume else R.string.common_play),
                    Modifier.focusRequester(focus), primary = true, onClick = onPlay,
                ) { Icon(Icons.Rounded.PlayArrow, null, Modifier.size(20.dp)) }
                HeroAction(stringResource(if (isLive) R.string.home_guide else R.string.home_details), onClick = onDetails) {
                    if (!compact || favorite == null) Icon(Icons.Outlined.Info, null, Modifier.size(19.dp))
                }
                if (favorite != null) {
                    Box(
                        Modifier.size(48.dp).focusHighlight(CircleShape).clip(CircleShape).background(Scrim)
                            .clickable(role = Role.Button) { onFavorite(!favorite) },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            if (favorite) Icons.Rounded.Favorite else Icons.Outlined.FavoriteBorder,
                            stringResource(if (favorite) R.string.common_remove_favorite else R.string.common_add_favorite),
                            tint = if (favorite) Color(0xFFFF9575) else Color.White,
                            modifier = Modifier.size(21.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroAction(
    label: String, modifier: Modifier = Modifier, primary: Boolean = false,
    onClick: () -> Unit, icon: @Composable () -> Unit,
) {
    Row(
        modifier.heightIn(min = 48.dp).focusHighlight(CircleShape).clip(CircleShape)
            .background(if (primary) Color.White else Scrim)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = 10.dp, horizontal = if (LocalConfiguration.current.screenWidthDp < 360) 12.dp else 15.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(androidx.compose.material3.LocalContentColor provides if (primary) Backdrop else Color.White) {
            icon()
            Text(label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun RowHeading(label: String, inset: Dp, action: String?, onClick: () -> Unit) {
    val tv = isTelevision()
    Row(
        Modifier.fillMaxWidth().padding(start = inset, end = inset, top = if (tv) 12.dp else 20.dp, bottom = 8.dp).heightIn(min = 48.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        HomeHeading(label, Modifier.weight(1f))
        if (action != null) {
            Row(
                Modifier.focusHighlight(Tile).clip(Tile).clickable(role = Role.Button, onClick = onClick)
                    .heightIn(min = 48.dp).padding(horizontal = if (tv) 12.dp else 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(action, color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.labelLarge)
                Icon(Icons.AutoMirrored.Outlined.KeyboardArrowRight, null, Modifier.size(18.dp), tint = NavigationAccent)
            }
        }
    }
}

@Composable
internal fun HomeHeading(label: String, modifier: Modifier = Modifier) {
    val width = LocalConfiguration.current.screenWidthDp
    val size = when {
        width < 360 -> 18
        width < 640 -> 20
        else -> 24
    }
    Text(label, modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge,
        fontSize = size.sp, lineHeight = (size + 6).sp, letterSpacing = (-.6).sp,
        fontWeight = FontWeight.SemiBold)
}

@Composable
private fun timeLeft(ms: Long): String =
    stringResource(R.string.home_left, formatDuration(((ms + 59_999) / 60_000).toInt() * 60))

@Composable
private fun ResumeCard(title: HomeTitle, width: Dp, onClick: () -> Unit) {
    val item = title.item
    val tv = isTelevision()
    val textInset = if (tv) 10.dp else 0.dp
    Column(
        Modifier.width(width).focusHighlight(Tile).clip(Tile)
            .then(if (tv) Modifier.background(MaterialTheme.colorScheme.surfaceContainer) else Modifier)
            .clickable(role = Role.Button, onClick = onClick),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(16f / 9).clip(Tile)
                .background(Brush.linearGradient(listOf(Color(0xFF393D49), Backdrop))),
            contentAlignment = Alignment.Center,
        ) {
            if (item.imageUrl.isNullOrBlank()) {
                Icon(Icons.Outlined.Movie, null, Modifier.size(36.dp), tint = Color.White.copy(alpha = .35f))
            } else {
                AsyncImage(item.imageUrl, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            }
            Box(
                Modifier.align(Alignment.BottomStart).padding(10.dp).size(32.dp)
                    .background(Color.Black.copy(alpha = .62f), CircleShape).border(1.dp, Scrim, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Rounded.PlayArrow, null, Modifier.size(18.dp), tint = Color.White)
            }
            item.progress?.let { WatchProgressBar(it, Modifier.align(Alignment.BottomCenter).fillMaxWidth()) }
        }
        Text(item.title, Modifier.padding(start = textInset, end = textInset, top = if (tv) 8.dp else 10.dp, bottom = 4.dp),
            style = if (tv) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
            minLines = if (tv) 2 else 1, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Text(listOfNotNull(episodeTag(item), title.remainingMs?.let { timeLeft(it) }).joinToString(" · "),
            modifier = Modifier.padding(start = textInset, end = textInset, bottom = textInset),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun LiveCard(item: CatalogItem, width: Dp, favorite: Boolean, onPlay: () -> Unit) {
    val color = TileColors[item.title.hashCode().mod(TileColors.size)]
    Column(
        Modifier.width(width).focusHighlight(Tile).clip(Tile).background(MaterialTheme.colorScheme.surfaceContainer)
            .clickable(role = Role.Button, onClick = onPlay),
    ) {
        Box(
            Modifier.fillMaxWidth().aspectRatio(1.95f)
                .background(Brush.linearGradient(listOf(color, color.copy(alpha = .67f)))),
            contentAlignment = Alignment.Center,
        ) {
            if (item.imageUrl.isNullOrBlank()) {
                Icon(Icons.Outlined.LiveTv, null, tint = Color.White)
            } else {
                AsyncImage(item.imageUrl, contentDescription = null, modifier = Modifier.fillMaxSize().padding(13.dp),
                    contentScale = ContentScale.Fit)
            }
            if (favorite) Icon(Icons.Rounded.Favorite, null,
                Modifier.align(Alignment.TopEnd).padding(7.dp).size(14.dp), tint = Color.White)
        }
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(item.nowAiring?.title ?: item.title, style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(if (item.nowAiring != null) item.title else item.group ?: kindLabel(item.kind),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}
