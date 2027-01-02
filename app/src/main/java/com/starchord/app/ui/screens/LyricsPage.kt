package com.starchord.app.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starchord.app.core.lyrics.LrcParser
import com.starchord.app.core.model.LyricLine
import com.starchord.app.core.model.Track
import com.starchord.app.ui.components.SingleLineText
import com.starchord.app.ui.components.VinylIcon
import com.starchord.app.ui.theme.VinylColors
import kotlin.math.abs
import kotlinx.coroutines.delay

@Composable
internal fun LyricsPage(
    track: Track,
    lines: List<LyricLine>,
    positionMs: Long,
    isLoading: Boolean,
    error: String?,
    onRetry: () -> Unit,
    remote: Boolean,
    onSeekTo: (Long) -> Unit,
    onImportLyrics: () -> Unit,
    hasError: Boolean,
    modifier: Modifier = Modifier,
    playback: @Composable () -> Unit
) {
    val lyrics: @Composable (Modifier) -> Unit = { bounds ->
        key(track.stableKey) {
            Column(
                modifier = bounds.then(modifier).padding(horizontal = 20.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                val caption = listOf(track.title, track.artist).filter { it.isNotBlank() }.joinToString(" · ")
                if (lines.isNotEmpty()) {
                    SyncedLyrics(caption, lines, positionMs, onSeekTo)
                } else {
                    LyricsCaption(caption)
                    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                        if (isLoading) {
                            CircularProgressIndicator(color = VinylColors.Accent, strokeWidth = 2.dp)
                        } else {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(error ?: "暂无歌词", style = MaterialTheme.typography.titleMedium, color = VinylColors.SecondaryInk)
                                if (remote || error != null) {
                                    TextButton(onClick = onRetry) { Text("重新加载歌词") }
                                }
                                TextButton(onClick = onImportLyrics) { Text("导入 LRC 歌词") }
                            }
                        }
                    }
                }
            }
        }
    }
    BoxWithConstraints(Modifier.widthIn(max = 1000.dp).fillMaxSize(), contentAlignment = Alignment.Center) {
        if (maxWidth >= 600.dp && maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
                lyrics(Modifier.weight(1f).fillMaxHeight())
                Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(horizontal = 16.dp)) {
                    playback()
                }
            }
        } else {
            // The lyrics take all remaining height. Only very short windows need an outer scroll.
            val minHeight = if (hasError) 444.dp else 368.dp
            Column(
                Modifier.widthIn(max = 530.dp).fillMaxWidth()
                    .verticalScroll(rememberScrollState()).height(maxHeight.coerceAtLeast(minHeight))
            ) {
                lyrics(Modifier.weight(1f).fillMaxWidth())
                Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                    HorizontalDivider(color = VinylColors.SubtleDivider, thickness = 0.6.dp)
                    playback()
                }
            }
        }
    }
}

@Composable
private fun LyricsCaption(caption: String) {
    Box(Modifier.fillMaxWidth().heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
        SingleLineText(caption, MaterialTheme.typography.bodyLarge, color = VinylColors.SecondaryInk)
    }
    HorizontalDivider(color = VinylColors.SubtleDivider, thickness = 0.6.dp)
}

@Composable
private fun SyncedLyrics(
    caption: String,
    lines: List<LyricLine>,
    positionMs: Long,
    onSeekTo: (Long) -> Unit
) {
    val activeIndex = LrcParser.findActiveLineIndex(lines, positionMs)
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = activeIndex.coerceAtLeast(0))
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    var previewing by remember { mutableStateOf(false) }
    LaunchedEffect(isDragged, listState.isScrollInProgress) {
        if (isDragged) {
            previewing = true
        } else if (previewing && !listState.isScrollInProgress) {
            delay(3_500L)
            previewing = false
        }
    }
    val previewIndex by remember(listState) {
        derivedStateOf {
            val layout = listState.layoutInfo
            val center = (layout.viewportStartOffset + layout.viewportEndOffset) / 2
            layout.visibleItemsInfo.minByOrNull { abs(it.offset + it.size / 2 - center) }?.index ?: -1
        }
    }
    fun seek(line: LyricLine) {
        previewing = false
        onSeekTo(line.timeMs)
    }
    val preview = if (previewing) lines.getOrNull(previewIndex) else null
    LyricsCaption(caption)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val density = LocalDensity.current
        val viewport = with(density) { maxHeight.roundToPx() }
        LaunchedEffect(activeIndex, previewing, maxWidth, viewport, density.fontScale) {
            if (!previewing) listState.centerLyric(activeIndex.coerceAtLeast(0), viewport)
        }
        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = maxHeight / 2),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            itemsIndexed(lines, key = { index, line -> "${index}_${line.timeMs}" }) { index, line ->
                val active = index == activeIndex
                val selected = previewing && index == previewIndex
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .then(if (selected) Modifier.background(VinylColors.ActiveRowBg) else Modifier)
                        .clickable(onClickLabel = "从这句播放") { seek(line) }
                        .padding(horizontal = 36.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text(
                        line.primaryText,
                        textAlign = TextAlign.Center,
                        style = MaterialTheme.typography.headlineMedium,
                        fontSize = if (active) 22.sp else 18.sp,
                        fontWeight = if (active || selected) FontWeight.Bold else FontWeight.Medium,
                        lineHeight = 31.sp,
                        color = when {
                            active -> VinylColors.Accent
                            selected -> VinylColors.Ink
                            abs(index - activeIndex) == 1 -> VinylColors.Ink.copy(alpha = 0.78f)
                            else -> VinylColors.DimText
                        }
                    )
                    line.secondaryText?.takeIf { it.isNotBlank() }?.let { translation ->
                        Text(
                            translation,
                            textAlign = TextAlign.Center,
                            style = MaterialTheme.typography.bodyMedium,
                            lineHeight = 21.sp,
                            color = VinylColors.SecondaryInk
                        )
                    }
                }
            }
        }

        // Center horizontal seek cursor line when scrolling lyrics
        AnimatedVisibility(
            visible = previewing && preview != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
        ) {
            preview?.let { target ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = VinylColors.Panel.copy(alpha = 0.94f),
                        border = BorderStroke(0.8.dp, VinylColors.Accent.copy(alpha = 0.65f))
                    ) {
                        Text(
                            text = Track.formatDuration(target.timeMs),
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 11.sp
                            ),
                            color = VinylColors.Accent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }

                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(1.2.dp)
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        VinylColors.Accent.copy(alpha = 0.72f),
                                        VinylColors.Accent.copy(alpha = 0.14f),
                                        VinylColors.Accent.copy(alpha = 0.72f)
                                    )
                                )
                            )
                    )

                    Box(
                        modifier = Modifier
                            .size(32.dp)
                            .clip(CircleShape)
                            .background(VinylColors.Accent)
                            .clickable(
                                role = Role.Button,
                                onClickLabel = "跳转至 ${Track.formatDuration(target.timeMs)}"
                            ) { seek(target) },
                        contentAlignment = Alignment.Center
                    ) {
                        VinylIcon(Icons.Rounded.PlayArrow, "跳转播放", VinylColors.OnAccent, 20.dp)
                    }
                }
            }
        }
    }
}

private suspend fun LazyListState.centerLyric(index: Int, viewport: Int) {
    // The leading padding puts the start of an item at mid-screen. Measure the actual row
    // before centering it so wrapping and translations get their full share of space.
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem(index)
    val row = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return
    animateScrollToItem(index, row.size.coerceAtMost(viewport) / 2)
}
