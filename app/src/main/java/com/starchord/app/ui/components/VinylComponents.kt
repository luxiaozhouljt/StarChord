package com.starchord.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.PlaylistAdd
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.Check
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.QueuePlayNext
import androidx.compose.material.icons.rounded.SkipNext
import androidx.compose.material.icons.rounded.SkipPrevious
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.contentColorFor
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.starchord.app.core.model.AlbumGroup
import com.starchord.app.core.model.ArtistGroup
import com.starchord.app.core.model.AudioQualityInfo
import com.starchord.app.core.model.AudioQualityTier
import com.starchord.app.core.model.Track
import com.starchord.app.data.artworkModelUri
import com.starchord.app.data.firstArtworkModelUri
import com.starchord.app.ui.theme.VinylColors
import kotlin.math.abs

@Composable
internal fun VinylIcon(image: ImageVector, description: String?, tint: Color, size: Dp) {
    Icon(image, description, Modifier.size(size), tint)
}

@Composable
internal fun VinylTitle(text: String, modifier: Modifier = Modifier) {
    Text(text, modifier, style = MaterialTheme.typography.titleLarge, color = VinylColors.Ink)
}

@Composable
internal fun SecondaryText(
    text: String, modifier: Modifier = Modifier, style: TextStyle = MaterialTheme.typography.bodyMedium
) {
    Text(text, modifier, style = style, color = VinylColors.SecondaryInk)
}

@Composable
internal fun SingleLineText(
    text: String, style: TextStyle, modifier: Modifier = Modifier, color: Color = VinylColors.Ink
) {
    Text(text, modifier, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VinylSheet(
    onDismiss: () -> Unit,
    contentColor: Color = contentColorFor(VinylColors.Panel),
    content: @Composable ColumnScope.() -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        containerColor = VinylColors.Panel,
        contentColor = contentColor,
        content = content
    )
}

@Composable
fun VinylDialog(
    title: String,
    onDismissRequest: () -> Unit,
    text: @Composable () -> Unit,
    confirmButton: @Composable () -> Unit,
    dismissButton: (@Composable () -> Unit)? = null
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        containerColor = VinylColors.ElevatedCard,
        shape = RoundedCornerShape(20.dp),
        title = { Text(title, color = VinylColors.Ink) },
        text = text,
        confirmButton = confirmButton,
        dismissButton = dismissButton
    )
}

@Composable
fun RoundIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 40.dp,
    tint: Color = VinylColors.Ink,
    iconSize: Dp = 20.dp
) {
    IconButton(
        onClick = onClick,
        modifier = modifier.size(size).background(VinylColors.Panel, CircleShape)
            .border(0.7.dp, VinylColors.HairlineBorder, CircleShape)
    ) {
        VinylIcon(icon, contentDescription, tint, iconSize)
    }
}

@Composable
fun StarEmptyState(
    icon: ImageVector,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 32.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(VinylColors.AccentContainer),
                contentAlignment = Alignment.Center
            ) {
                VinylIcon(icon, null, VinylColors.Accent, 26.dp)
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
                color = VinylColors.Ink,
                textAlign = TextAlign.Center
            )
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = VinylColors.SecondaryInk,
                    textAlign = TextAlign.Center
                )
            }
            if (!actionLabel.isNullOrBlank() && onAction != null) {
                Spacer(modifier = Modifier.height(4.dp))
                Button(
                    onClick = onAction,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = VinylColors.Accent,
                        contentColor = VinylColors.OnAccent
                    ),
                    shape = RoundedCornerShape(999.dp)
                ) {
                    Text(actionLabel, fontWeight = FontWeight.SemiBold)
                }
            }
        }
    }
}

@Composable
fun QualityBadgePill(
    quality: AudioQualityInfo,
    modifier: Modifier = Modifier,
    @Suppress("UNUSED_PARAMETER") onLightSurface: Boolean = false
) {
    val (bg, fg, bordered) = when (quality.tier) {
        AudioQualityTier.HI_RES -> Triple(VinylColors.AccentContainer, VinylColors.DeepAccent, true)
        AudioQualityTier.LOSSLESS_FLAC, AudioQualityTier.LOSSLESS_WAV ->
            Triple(VinylColors.LosslessContainer, VinylColors.LosslessEmerald, false)
        AudioQualityTier.HQ_320 -> Triple(VinylColors.SurfaceHighlight, VinylColors.Ink, false)
        AudioQualityTier.STANDARD_LOSSY, AudioQualityTier.UNKNOWN ->
            Triple(VinylColors.ElevatedCard, VinylColors.SecondaryInk, false)
    }

    Box(
        modifier = modifier
            .clip(RoundedCornerShape(5.dp))
            .background(bg)
            .then(
                if (bordered) Modifier.border(0.6.dp, VinylColors.HairlineBorder, RoundedCornerShape(5.dp))
                else Modifier
            )
            .padding(horizontal = 5.dp, vertical = 1.dp)
    ) {
        Text(
            text = quality.badgeText,
            style = MaterialTheme.typography.labelSmall.copy(fontSize = 9.5.sp),
            color = fg,
            maxLines = 1
        )
    }
}

@Composable
fun CoverArtwork(
    artworkUri: String?,
    contentDescription: String?,
    size: Dp,
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 11.dp,
    placeholderBackground: Color? = null,
    placeholderTint: Color = VinylColors.Accent.copy(alpha = 0.28f)
) {
    val shape = RoundedCornerShape(cornerRadius)
    Box(
        modifier = modifier
            .size(size)
            .clip(shape)
            .background(
                Brush.linearGradient(
                    listOf(
                        placeholderBackground ?: VinylColors.ElevatedCard,
                        placeholderBackground ?: VinylColors.SurfaceHighlight
                    )
                )
            )
            .border(0.5.dp, VinylColors.HairlineBorder, shape),
        contentAlignment = Alignment.Center
    ) {
        VinylIcon(Icons.Rounded.Album, null, placeholderTint, size * 0.42f)
        if (!artworkUri.isNullOrBlank()) {
            AsyncImage(
                model = artworkUri,
                contentDescription = contentDescription,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
fun VinylAlbumSleeveCard(
    album: AlbumGroup,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onQuickPlay: (() -> Unit)? = null
) {
    val cardShape = RoundedCornerShape(18.dp)
    val artShape = RoundedCornerShape(13.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(VinylColors.Panel)
            .border(0.7.dp, VinylColors.HairlineBorder, cardShape)
            .clickable(onClick = onClick)
            .padding(10.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(artShape)
                .background(VinylColors.ElevatedCard)
                .border(0.5.dp, VinylColors.HairlineBorder, artShape),
            contentAlignment = Alignment.Center
        ) {
            VinylIcon(Icons.Rounded.Album, null, VinylColors.Accent.copy(alpha = 0.28f), 42.dp)
            album.tracks.firstArtworkModelUri()?.let { artwork ->
                AsyncImage(
                    model = artwork,
                    contentDescription = album.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(8.dp)
                    .size(36.dp)
                    .shadow(6.dp, CircleShape)
                    .clip(CircleShape)
                    .background(VinylColors.Accent)
                    .clickable(onClick = onQuickPlay ?: onClick),
                contentAlignment = Alignment.Center
            ) {
                VinylIcon(Icons.Rounded.PlayArrow, "播放专辑", VinylColors.OnAccent, 21.dp)
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        SingleLineText(
            album.name,
            MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        )
        Spacer(modifier = Modifier.height(2.dp))
        SingleLineText(album.artist, MaterialTheme.typography.labelMedium, color = VinylColors.SecondaryInk)
    }
}

@Composable
fun ArtistCircleCard(
    artist: ArtistGroup,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val cardShape = RoundedCornerShape(18.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .background(VinylColors.Panel)
            .border(0.7.dp, VinylColors.HairlineBorder, cardShape)
            .clickable(onClick = onClick)
            .padding(10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clip(CircleShape)
                .background(VinylColors.ElevatedCard)
                .border(0.8.dp, VinylColors.HairlineBorder, CircleShape),
            contentAlignment = Alignment.Center
        ) {
            VinylIcon(Icons.Rounded.Person, null, VinylColors.Accent.copy(alpha = 0.34f), 40.dp)
            artist.tracks.firstArtworkModelUri()?.let { artwork ->
                AsyncImage(
                    model = artwork,
                    contentDescription = artist.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        Spacer(modifier = Modifier.height(8.dp))
        SingleLineText(
            artist.name,
            MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        )
        SecondaryText("${artist.tracks.size} 首", style = MaterialTheme.typography.labelSmall)
    }
}

/** Shared by every track list. Search additionally opens the full player on selection. */
class TrackActions(
    private val selectTrack: (List<Track>, Int, Boolean) -> Unit,
    val playAll: (List<Track>) -> Unit,
    val enqueueNext: (Track) -> Unit,
    val toggleFavorite: (Track) -> Unit,
    val addToPlaylist: (Track) -> Unit,
    val download: (String, List<Track>) -> Unit,
    val openAlbum: (AlbumGroup) -> Unit
) {
    fun select(tracks: List<Track>, index: Int, openPlayer: Boolean = false) = selectTrack(tracks, index, openPlayer)
}

/**
 * Unified lightweight full-width track row shared across Discover, Library, Search,
 * Album Detail, Playlists, Favorites, Recents, and Downloads (including multi-select mode).
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun TrackRowItem(
    track: Track,
    isCurrentTrack: Boolean,
    isPlaying: Boolean,
    isFavorite: Boolean,
    onClick: () -> Unit,
    actions: TrackActions,
    modifier: Modifier = Modifier,
    isCachedOffline: Boolean = false,
    allowDownload: Boolean = true,
    extraMenuActionLabel: String? = null,
    onExtraMenuAction: (() -> Unit)? = null,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onLongClick: (() -> Unit)? = null,
    rank: Int? = null,
    listenCount: Int? = null,
    showDivider: Boolean = true,
    titleWeight: FontWeight = FontWeight.Medium
) {
    var menuExpanded by remember(track.stableKey) { mutableStateOf(false) }
    val highlighted = if (selectionMode) isSelected else isCurrentTrack
    val rowShape = RoundedCornerShape(14.dp)

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(rowShape)
                .background(if (highlighted) VinylColors.ActiveRowBg else Color.Transparent)
                .combinedClickable(
                    onClick = onClick,
                    onLongClick = onLongClick
                )
                .heightIn(min = 62.dp)
                .padding(start = 8.dp, end = 4.dp, top = 7.dp, bottom = 7.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (rank != null) {
                Text(
                    text = rank.toString(),
                    style = MaterialTheme.typography.titleMedium,
                    color = if (rank <= 3) VinylColors.Accent else VinylColors.SecondaryInk,
                    modifier = Modifier.padding(end = 10.dp)
                )
            }
            if (selectionMode) {
                SelectionCheckBox(selected = isSelected)
                Spacer(modifier = Modifier.width(10.dp))
            }

            Box {
                CoverArtwork(
                    artworkUri = track.artworkModelUri(),
                    contentDescription = track.title,
                    size = 46.dp,
                    cornerRadius = 11.dp
                )
                if (isCurrentTrack && !selectionMode) {
                    Box(
                        modifier = Modifier
                            .matchParentSize()
                            .clip(RoundedCornerShape(11.dp))
                            .background(VinylColors.ScrimOverlay),
                        contentAlignment = Alignment.Center
                    ) {
                        VinylIcon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            null,
                            Color.White,
                            21.dp
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.width(11.dp))

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = track.title,
                    style = MaterialTheme.typography.titleMedium.copy(
                        fontWeight = if (isCurrentTrack) FontWeight.SemiBold else titleWeight
                    ),
                    color = if (isCurrentTrack && !selectionMode) VinylColors.Accent else VinylColors.Ink,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (listenCount != null) {
                        Text("$listenCount 次", style = MaterialTheme.typography.bodyMedium, color = VinylColors.Accent)
                    } else {
                        QualityBadgePill(quality = track.qualityInfo)
                    }
                    if (isCachedOffline) {
                        VinylIcon(Icons.Rounded.CheckCircleOutline, "已下载", VinylColors.LosslessEmerald, 13.dp)
                    }
                    SingleLineText(
                        "${track.artist} · ${track.album}",
                        MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f, fill = false),
                        color = VinylColors.SecondaryInk
                    )
                }
            }

            if (!selectionMode) {
                IconButton(
                    onClick = { actions.toggleFavorite(track) },
                    modifier = Modifier.size(34.dp)
                ) {
                    VinylIcon(
                        if (isFavorite) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                        if (isFavorite) "取消喜欢" else "收藏",
                        if (isFavorite) VinylColors.Favorite else VinylColors.DimText,
                        18.dp
                    )
                }

                Box {
                    IconButton(
                        onClick = { menuExpanded = true },
                        modifier = Modifier.size(34.dp)
                    ) {
                        VinylIcon(Icons.Rounded.MoreVert, "更多", VinylColors.DimText, 19.dp)
                    }

                    DropdownMenu(
                        expanded = menuExpanded,
                        onDismissRequest = { menuExpanded = false },
                        containerColor = VinylColors.ElevatedCard,
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        DropdownMenuItem(
                            text = { Text("下一首播放", color = VinylColors.Ink) },
                            leadingIcon = {
                                Icon(Icons.Rounded.QueuePlayNext, contentDescription = null, tint = VinylColors.Accent)
                            },
                            onClick = {
                                menuExpanded = false
                                actions.enqueueNext(track)
                            }
                        )
                        DropdownMenuItem(
                            text = { Text("加入歌单", color = VinylColors.Ink) },
                            leadingIcon = {
                                Icon(Icons.AutoMirrored.Rounded.PlaylistAdd, contentDescription = null, tint = VinylColors.SecondaryInk)
                            },
                            onClick = {
                                menuExpanded = false
                                actions.addToPlaylist(track)
                            }
                        )
                        if (track.isRemoteStream && allowDownload) {
                            DropdownMenuItem(
                                text = { Text(if (isCachedOffline) "重新下载" else "下载", color = VinylColors.Ink) },
                                leadingIcon = {
                                    Icon(Icons.Rounded.FileDownload, contentDescription = null, tint = VinylColors.LosslessEmerald)
                                },
                                onClick = {
                                    menuExpanded = false
                                    actions.download(track.title, listOf(track))
                                }
                            )
                        }
                        if (extraMenuActionLabel != null && onExtraMenuAction != null) {
                            DropdownMenuItem(
                                text = { Text(extraMenuActionLabel, color = VinylColors.ErrorCrimson) },
                                onClick = {
                                    menuExpanded = false
                                    onExtraMenuAction()
                                }
                            )
                        }
                    }
                }
            }
        }
        if (showDivider && !highlighted) {
            HorizontalDivider(
                modifier = Modifier.padding(start = if (selectionMode) 96.dp else 65.dp, end = 8.dp),
                thickness = 0.5.dp,
                color = VinylColors.SubtleDivider
            )
        }
    }
}

@Composable
private fun SelectionCheckBox(selected: Boolean) {
    val shape = RoundedCornerShape(6.dp)
    Box(
        modifier = Modifier
            .size(22.dp)
            .clip(shape)
            .background(if (selected) VinylColors.Accent else Color.Transparent)
            .border(
                width = 1.5.dp,
                color = if (selected) VinylColors.Accent else VinylColors.DimText,
                shape = shape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (selected) {
            VinylIcon(Icons.Rounded.Check, "已选中", VinylColors.OnAccent, 14.dp)
        }
    }
}

/**
 * Refined single-layer floating MiniPlayerBar:
 * clean Dock surface + subtle hairline border + lightweight Previous / Accent Play-Pause / Next
 * with swipe-left/right track switching and swipe-up expand gesture.
 */
@Composable
fun MiniPlayerBar(
    track: Track,
    isPlaying: Boolean,
    isBuffering: Boolean,
    positionMs: Long,
    durationMs: Long,
    onExpand: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onSkipNext: () -> Unit,
    onSkipPrevious: () -> Unit,
    modifier: Modifier = Modifier
) {
    val haptic = LocalHapticFeedback.current
    val progress = if (durationMs > 0L) (positionMs.toFloat() / durationMs.toFloat()).coerceIn(0f, 1f) else 0f

    var dragX by remember { mutableFloatStateOf(0f) }
    var dragY by remember { mutableFloatStateOf(0f) }

    Surface(
        shape = RoundedCornerShape(22.dp),
        color = VinylColors.Dock,
        border = BorderStroke(0.7.dp, VinylColors.HairlineBorder),
        shadowElevation = if (VinylColors.isDark) 4.dp else 6.dp,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .pointerInput(track.stableKey) {
                var axis = 0 // 0 = undecided, 1 = horizontal, 2 = vertical
                val slop = 10.dp.toPx()
                val horizThreshold = 54.dp.toPx()
                val vertThreshold = 34.dp.toPx()
                detectDragGestures(
                    onDragStart = {
                        dragX = 0f
                        dragY = 0f
                        axis = 0
                    },
                    onDragCancel = {
                        dragX = 0f
                        dragY = 0f
                        axis = 0
                    },
                    onDragEnd = {
                        if (axis == 1) {
                            if (dragX < -horizThreshold) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSkipNext()
                            } else if (dragX > horizThreshold) {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSkipPrevious()
                            }
                        } else if (axis == 2 && dragY < -vertThreshold) {
                            onExpand()
                        }
                        dragX = 0f
                        dragY = 0f
                        axis = 0
                    },
                    onDrag = { _, dragAmount ->
                        dragX += dragAmount.x
                        dragY += dragAmount.y
                        if (axis == 0 && (abs(dragX) > slop || abs(dragY) > slop)) {
                            axis = if (abs(dragX) > abs(dragY)) 1 else 2
                        }
                    }
                )
            }
            .clickable(onClick = onExpand)
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 8.dp, top = 7.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                CoverArtwork(
                    artworkUri = track.artworkModelUri(),
                    contentDescription = track.title,
                    size = 42.dp,
                    cornerRadius = 11.dp
                )

                Spacer(modifier = Modifier.width(10.dp))

                Column(modifier = Modifier.weight(1f)) {
                    SingleLineText(
                        track.title,
                        MaterialTheme.typography.titleMedium.copy(fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    )
                    SingleLineText(track.artist, MaterialTheme.typography.labelMedium, color = VinylColors.SecondaryInk)
                }

                Spacer(modifier = Modifier.width(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSkipPrevious()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        VinylIcon(Icons.Rounded.SkipPrevious, "上一首", VinylColors.SecondaryInk, 21.dp)
                    }

                    Box(
                        modifier = Modifier
                            .size(38.dp)
                            .clip(CircleShape)
                            .background(VinylColors.Accent)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onTogglePlayPause()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        if (isBuffering) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(32.dp),
                                strokeWidth = 2.dp,
                                color = VinylColors.OnAccent
                            )
                        }
                        VinylIcon(
                            if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                            if (isPlaying) "暂停" else "播放",
                            VinylColors.OnAccent,
                            22.dp
                        )
                    }

                    Box(
                        modifier = Modifier
                            .size(34.dp)
                            .clip(CircleShape)
                            .clickable {
                                haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                onSkipNext()
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        VinylIcon(Icons.Rounded.SkipNext, "下一首", VinylColors.SecondaryInk, 21.dp)
                    }
                }
            }

            val palette = VinylColors
            Canvas(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 14.dp, end = 14.dp, bottom = 6.dp)
                    .height(2.5.dp)
            ) {
                val radius = CornerRadius(size.height / 2f, size.height / 2f)
                drawRoundRect(
                    color = palette.SurfaceHighlight,
                    size = size,
                    cornerRadius = radius
                )
                if (progress > 0f) {
                    drawRoundRect(
                        color = palette.Accent,
                        size = Size(size.width * progress, size.height),
                        cornerRadius = radius
                    )
                }
            }
        }
    }
}
