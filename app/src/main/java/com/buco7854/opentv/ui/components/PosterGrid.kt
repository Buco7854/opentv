package com.buco7854.opentv.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import com.buco7854.opentv.R
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage

class PosterItem(
    val id: String,
    val image: String?,
    val title: String,
    val subtitle: String?,
    /** Quality tags rendered as a badge over the poster (e.g. "4K"). */
    val tags: List<String> = emptyList(),
    val watchProgress: Float? = null,
)

/** Portrait-card grid: the alternative to row lists for movies and series. */
@Composable
fun <T> PosterGrid(
    items: List<T>,
    fallback: ImageVector,
    onClick: (T) -> Unit,
    keyOf: (T) -> String,
    poster: @Composable (T) -> PosterItem,
    hasMore: Boolean = false,
    loadingMore: Boolean = false,
    onLoadMore: () -> Unit = {},
    header: (@Composable () -> Unit)? = null,
    status: (@Composable () -> Unit)? = null,
) {
    val tv = isTelevision()
    LazyVerticalGrid(
        columns = GridCells.Adaptive(minSize = if (tv) 140.dp else 148.dp),
        contentPadding = PaddingValues(horizontal = if (tv) 24.dp else 16.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(if (tv) 12.dp else 20.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        if (header != null) item(key = "catalog-header", contentType = "header", span = { GridItemSpan(maxLineSpan) }) { header() }
        if (status != null || items.isEmpty() && !hasMore) {
            item(key = "catalog-status", contentType = "status", span = { GridItemSpan(maxLineSpan) }) {
                CatalogStatus {
                    if (status != null) status() else EmptyState(stringResource(R.string.browse_empty_category), stringResource(R.string.browse_empty_category_subtitle))
                }
            }
        } else {
            items(items, key = { "catalog-item:${keyOf(it)}" }) { item ->
                PosterCard(item = poster(item), fallback = fallback, onClick = { onClick(item) })
            }
            if (hasMore) {
                item(key = "catalog-page-${items.size}", span = { GridItemSpan(maxLineSpan) }) {
                    LaunchedEffect(items.size, loadingMore) {
                        if (!loadingMore) onLoadMore()
                    }
                    OtvProgressBar(Modifier.fillMaxWidth().padding(vertical = 8.dp))
                }
            }
        }
    }
}

/** Single portrait card, reusable outside the grid container (e.g. favorites). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun PosterCard(
    item: PosterItem,
    fallback: ImageVector,
    onClick: () -> Unit,
    selected: Boolean? = null,
    onLongClick: (() -> Unit)? = null,
) {
    Card(
        shape = RoundedCornerShape(10.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.background),
        border = if (selected == true) BorderStroke(2.dp, MaterialTheme.colorScheme.primary) else null,
        modifier = Modifier
            .focusHighlight(RoundedCornerShape(10.dp))
            .dpadLongClick(onLongClick)
            // Clip before the clickable so the ripple stays inside the rounded corners.
            .clip(RoundedCornerShape(10.dp))
            .combinedClickable(onClick = onClick, onLongClick = onLongClick),
    ) {
                Column {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .aspectRatio(2f / 3f)
                            .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                        contentAlignment = Alignment.Center,
                    ) {
                        if (item.image.isNullOrBlank()) {
                            Icon(
                                fallback,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(36.dp),
                            )
                        } else {
                            AsyncImage(
                                model = item.image,
                                contentDescription = null,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize(),
                            )
                        }
                        item.tags.firstOrNull()?.let { tag ->
                            Box(Modifier.align(Alignment.TopEnd).padding(6.dp)) {
                                QualityBadge(tag)
                            }
                        }
                        ListWatchProgress(item.watchProgress, Modifier.align(Alignment.BottomStart).padding(6.dp))
                        if (selected != null) {
                            Box(Modifier.align(Alignment.TopStart).padding(6.dp)) {
                                SelectCheck(selected)
                            }
                        }
                    }
                    // Fixed min height keeps cards uniform whether or not the title wraps.
                    Column(
                        Modifier
                            .padding(horizontal = if (isTelevision()) 10.dp else 2.dp, vertical = 10.dp)
                            .heightIn(min = if (item.subtitle != null) 56.dp else 40.dp),
                    ) {
                        Text(
                            item.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        item.subtitle?.let {
                            Text(
                                it,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
}
