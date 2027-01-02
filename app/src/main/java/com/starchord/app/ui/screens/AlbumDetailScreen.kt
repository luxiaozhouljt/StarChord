package com.starchord.app.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Album
import androidx.compose.material.icons.rounded.CheckCircleOutline
import androidx.compose.material.icons.rounded.FileDownload
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Shuffle
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import com.starchord.app.core.model.AlbumGroup
import com.starchord.app.core.model.Track
import com.starchord.app.data.firstArtworkModelUri
import com.starchord.app.ui.components.VinylIcon
import com.starchord.app.ui.components.RoundIconButton
import com.starchord.app.ui.components.TrackActions
import com.starchord.app.ui.components.TrackRowItem
import com.starchord.app.ui.theme.VinylColors
import com.starchord.app.viewmodel.MusicUiState

@Composable
fun AlbumDetailScreen(
    album: AlbumGroup,
    uiState: MusicUiState,
    onBack: () -> Unit,
    actions: TrackActions,
) {
    val hasRemoteTracks = album.tracks.any { it.isRemoteStream }
    val allAlbumCached = hasRemoteTracks && album.tracks.filter { it.isRemoteStream }
        .all { it.stableKey in uiState.cachedTrackKeys }
    val isCachingThisAlbum = uiState.preCacheProgress.active &&
        album.tracks.any { it.stableKey in uiState.preCacheProgress.trackKeys }

    val totalDurationText = remember(album.tracks) {
        val totalSec = album.tracks.sumOf { it.durationMs } / 1000L
        val mins = totalSec / 60L
        val secs = totalSec % 60L
        if (mins > 0L) "${mins}分${secs}秒" else ""
    }

    Surface(Modifier.fillMaxSize(), color = VinylColors.Background) {
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 28.dp)
        ) {
            item(key = "album_hero") {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(340.dp)
                ) {
                    // Full-bleed album cover
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(VinylColors.ElevatedCard),
                        contentAlignment = Alignment.Center
                    ) {
                        VinylIcon(Icons.Rounded.Album, null, VinylColors.Accent.copy(alpha = 0.25f), 84.dp)
                        album.tracks.firstArtworkModelUri()?.let { artwork ->
                            AsyncImage(
                                model = artwork,
                                contentDescription = album.name,
                                contentScale = ContentScale.Crop,
                                modifier = Modifier.fillMaxSize()
                            )
                        }
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to VinylColors.Background.copy(alpha = 0.86f),
                                        0.35f to Color.Transparent,
                                        0.68f to VinylColors.Background.copy(alpha = 0.94f),
                                        1.0f to VinylColors.Background
                                    )
                                )
                            )
                    )

                    // Top Navigation Row (< Back left, Offline Cache right)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .statusBarsPadding()
                            .padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RoundIconButton(
                            icon = Icons.AutoMirrored.Rounded.ArrowBack,
                            contentDescription = "返回",
                            onClick = onBack,
                            size = 40.dp
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (hasRemoteTracks) {
                            Box(
                                modifier = Modifier
                                    .size(40.dp)
                                    .clip(CircleShape)
                                    .background(VinylColors.Panel.copy(alpha = 0.88f))
                                    .border(
                                        0.8.dp,
                                        if (allAlbumCached) VinylColors.LosslessEmerald else VinylColors.HairlineBorder,
                                        CircleShape
                                    )
                                    .clickable(enabled = !uiState.preCacheProgress.active) {
                                        actions.download(album.name, album.tracks)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                if (isCachingThisAlbum) {
                                    CircularProgressIndicator(
                                        modifier = Modifier.size(19.dp),
                                        strokeWidth = 2.dp,
                                        color = VinylColors.Accent
                                    )
                                } else {
                                    VinylIcon(
                                        if (allAlbumCached) Icons.Rounded.CheckCircleOutline else Icons.Rounded.FileDownload,
                                        if (allAlbumCached) "专辑已下载" else "下载整张专辑",
                                        if (allAlbumCached) VinylColors.LosslessEmerald else VinylColors.Ink,
                                        19.dp
                                    )
                                }
                            }
                        }
                    }

                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomStart)
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 10.dp)
                    ) {
                        Text(
                            text = album.name,
                            style = MaterialTheme.typography.headlineMedium.copy(
                                fontSize = 27.sp,
                                fontWeight = FontWeight.Bold
                            ),
                            color = VinylColors.Ink,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = buildString {
                                append(album.artist)
                                if (album.year > 0) append(" · ${album.year}")
                                append(" · ${album.sourceLabel}")
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = VinylColors.SecondaryInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.height(14.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = buildString {
                                    append("${album.tracks.size} 首")
                                    if (totalDurationText.isNotEmpty()) append(" · $totalDurationText")
                                    if (isCachingThisAlbum) append(" · 下载 ${uiState.preCacheProgress.overallPercent}%")
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isCachingThisAlbum) VinylColors.Accent else VinylColors.SecondaryInk,
                                modifier = Modifier.weight(1f)
                            )

                            Box(
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(CircleShape)
                                    .background(VinylColors.Panel)
                                    .border(0.8.dp, VinylColors.HairlineBorder, CircleShape)
                                    .clickable {
                                        val shuffled = album.tracks.shuffled()
                                        actions.playAll(shuffled)
                                    },
                                contentAlignment = Alignment.Center
                            ) {
                                VinylIcon(Icons.Rounded.Shuffle, "随机播放", VinylColors.Ink, 19.dp)
                            }

                            Spacer(modifier = Modifier.width(12.dp))

                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(CircleShape)
                                    .background(VinylColors.Accent)
                                    .clickable { actions.playAll(album.tracks) },
                                contentAlignment = Alignment.Center
                            ) {
                                VinylIcon(Icons.Rounded.PlayArrow, "播放全部", VinylColors.OnAccent, 28.dp)
                            }
                        }
                    }
                }
            }

            item(key = "album_gap") { Spacer(modifier = Modifier.height(8.dp)) }

            itemsIndexed(
                items = album.tracks,
                key = { idx, track -> "albdet_${album.key}_${track.stableKey}_$idx" }
            ) { idx, track ->
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    TrackRowItem(
                        track = track,
                        isCurrentTrack = uiState.currentTrack?.stableKey == track.stableKey,
                        isPlaying = uiState.isPlaying,
                        isFavorite = track.stableKey in uiState.favoriteKeys,
                        isCachedOffline = track.stableKey in uiState.cachedTrackKeys,
                        onClick = { actions.select(album.tracks, idx) },
                        actions = actions,
                        showDivider = idx < album.tracks.lastIndex
                    )
                }
            }
        }
    }
}
