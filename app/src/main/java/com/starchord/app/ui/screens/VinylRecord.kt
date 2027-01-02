package com.starchord.app.ui.screens

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import com.starchord.app.ui.components.HeadphoneStar
import com.starchord.app.ui.theme.VinylColors

/**
 * Refined Hi-Fi turntable vinyl record player:
 * - Restrained obsidian vinyl platter with realistic sheen & subtle concentric micro-grooves
 * - Theme-aware subtle outer hairline & starlight violet inner accent ring (clean in both dark & light modes)
 * - Animated brushed-metallic tonearm + stylus
 * - Prominent signature HeadphoneStar mascot badge in the bottom-right corner.
 */
@Composable
internal fun RecordPlayer(artworkUri: String?, playing: Boolean, diameter: Dp) {
    val palette = VinylColors
    val labelRim = if (palette.isDark) Color(0xFFA387C6) else Color(0xFFB391CF)
    val labelBackground = if (palette.isDark) {
        listOf(Color(0xFF332640), Color(0xFF1F172A))
    } else {
        listOf(Color(0xFF4A335D), Color(0xFF2B2336))
    }
    val angle = remember(artworkUri) { Animatable(0f) }
    LaunchedEffect(angle, playing) {
        if (playing) {
            angle.animateTo(
                angle.value + 360f,
                animationSpec = infiniteRepeatable(tween(28_000, easing = LinearEasing))
            )
        }
    }

    // Tonearm angle around top-right pivot:
    // -8° lands stylus squarely on the dark vinyl grooves;
    // -24° parks stylus cleanly off the disc rim.
    val armRotation by animateFloatAsState(
        targetValue = if (playing) -8f else -24f,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "tonearm"
    )

    Box(
        modifier = Modifier
            .size(diameter)
            .drawWithCache {
                val r = size.minDimension / 2f
                val haloAlpha = if (palette.isDark) 0.14f else 0.10f
                val halo = Brush.radialGradient(
                    listOf(palette.Accent.copy(alpha = haloAlpha), Color.Transparent),
                    radius = r
                )
                val disc = Brush.sweepGradient(
                    listOf(
                        Color(0xFF1A1822), Color(0xFF393446), Color(0xFF100F16),
                        Color(0xFF2B2736), Color(0xFF13121B), Color(0xFF363143),
                        Color(0xFF14131C), Color(0xFF24212D), Color(0xFF1A1822)
                    )
                )
                val outerRingStroke = Stroke(width = 1.2.dp.toPx())
                val groove = Stroke((0.55.dp.toPx()).coerceAtLeast(0.8f))
                val innerAccentRing = Stroke(width = (r * 0.014f).coerceAtLeast(1.5.dp.toPx()))
                onDrawBehind {
                    drawCircle(halo, r)
                    // Delicate outer orbit hairline
                    drawCircle(
                        color = palette.Accent.copy(alpha = if (palette.isDark) 0.28f else 0.24f),
                        radius = r * 0.915f,
                        style = outerRingStroke
                    )
                    // Cast shadow beneath platter (especially refined in light mode)
                    drawCircle(
                        color = if (palette.isDark) Color(0x44000000) else Color(0x1E1B1824),
                        radius = r * 0.875f,
                        center = Offset(center.x, center.y + 4.dp.toPx())
                    )
                    // Main vinyl disc
                    drawCircle(disc, r * 0.865f)
                    drawCircle(
                        color = Color(0x1EFFFFFF),
                        radius = r * 0.865f,
                        style = outerRingStroke
                    )
                    // Delicate concentric vinyl grooves
                    repeat(10) { i ->
                        val alpha = if (i % 2 == 0) 0.10f else 0.06f
                        drawCircle(
                            Color.White.copy(alpha = alpha),
                            r * (0.672f + i * 0.018f),
                            style = groove
                        )
                    }
                    // Inner label well & restrained starlight violet rim
                    drawCircle(Color(0xFF14131A), r * 0.652f)
                    drawCircle(
                        color = labelRim,
                        radius = r * 0.642f,
                        style = innerAccentRing
                    )
                }
            },
        contentAlignment = Alignment.Center
    ) {
        // Spinning circular artwork center label + realistic center spindle pin
        Box(
            modifier = Modifier
                .fillMaxSize(0.625f)
                .graphicsLayer { rotationZ = angle.value }
                .clip(CircleShape)
                .background(Brush.linearGradient(labelBackground)),
            contentAlignment = Alignment.Center
        ) {
            if (!artworkUri.isNullOrBlank()) {
                AsyncImage(
                    model = artworkUri,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            } else {
                HeadphoneStar(Modifier.fillMaxSize(0.74f))
            }
            // Subtle center spindle ring for authentic turntable depth
            Canvas(Modifier.size(diameter * 0.074f)) {
                val sr = size.minDimension / 2f
                drawCircle(Color(0xD814131A), sr)
                val spindleRim = if (palette.isDark) palette.DeepAccent.copy(alpha = 0.72f) else Color(0xFFC8B4D5)
                drawCircle(spindleRim, sr * 0.56f, style = Stroke(sr * 0.16f))
                drawCircle(Color(0xFF0A090F), sr * 0.34f)
            }
        }

        // Prominent, unclipped HeadphoneStar mascot badge at bottom-right
        if (!artworkUri.isNullOrBlank()) {
            HeadphoneStar(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = diameter * 0.008f, bottom = diameter * 0.008f)
                    .size(diameter * 0.265f)
                    .rotate(11f)
            )
        }

        // Animated Hi-Fi metallic tonearm + stylus mounted at top-right
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.minDimension
            val pivot = Offset(w * 0.872f, w * 0.118f)
            val shadowDelta = Offset(w * 0.007f, w * 0.013f)

            rotate(degrees = armRotation, pivot = pivot) {
                val tail = Offset(pivot.x, pivot.y - w * 0.066f)
                val elbow = Offset(pivot.x, pivot.y + w * 0.230f)
                val headshellTop = Offset(pivot.x - w * 0.034f, pivot.y + w * 0.306f)
                val stylusTip = Offset(pivot.x - w * 0.049f, pivot.y + w * 0.348f)

                val armPath = Path().apply {
                    moveTo(tail.x, tail.y)
                    lineTo(elbow.x, elbow.y)
                    lineTo(headshellTop.x, headshellTop.y)
                }
                val shadowPath = Path().apply {
                    moveTo(tail.x + shadowDelta.x, tail.y + shadowDelta.y)
                    lineTo(elbow.x + shadowDelta.x, elbow.y + shadowDelta.y)
                    lineTo(headshellTop.x + shadowDelta.x, headshellTop.y + shadowDelta.y)
                }

                // Soft cast shadow under tonearm
                drawPath(
                    path = shadowPath,
                    color = Color(if (palette.isDark) 0x50000000 else 0x26000000),
                    style = Stroke(width = w * 0.021f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )

                // Brushed-metallic arm tube
                drawPath(
                    path = armPath,
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFFC5BFCF), Color(0xFFF3EFF9), Color(0xFF8B8498)),
                        start = Offset(pivot.x - w * 0.02f, tail.y),
                        end = Offset(pivot.x + w * 0.02f, headshellTop.y)
                    ),
                    style = Stroke(width = w * 0.016f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )
                drawPath(
                    path = armPath,
                    color = Color(0x80FFFFFF),
                    style = Stroke(width = w * 0.004f, cap = StrokeCap.Round, join = StrokeJoin.Round)
                )

                // Rear counterweight cylinder
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        listOf(Color(0xFF2B2834), Color(0xFF524B60), Color(0xFF1F1C26)),
                        startX = tail.x - w * 0.021f,
                        endX = tail.x + w * 0.021f
                    ),
                    topLeft = Offset(tail.x - w * 0.021f, tail.y - w * 0.025f),
                    size = Size(w * 0.042f, w * 0.044f),
                    cornerRadius = CornerRadius(w * 0.01f, w * 0.01f)
                )

                // Angled cartridge headshell & stylus needle
                rotate(degrees = 24f, pivot = headshellTop) {
                    val shellW = w * 0.035f
                    val shellH = w * 0.060f
                    drawRoundRect(
                        color = Color(if (palette.isDark) 0x50000000 else 0x24000000),
                        topLeft = Offset(headshellTop.x - shellW / 2f + shadowDelta.x * 0.7f, headshellTop.y - w * 0.006f + shadowDelta.y * 0.7f),
                        size = Size(shellW, shellH),
                        cornerRadius = CornerRadius(w * 0.010f, w * 0.010f)
                    )
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            listOf(Color(0xFF3A3548), Color(0xFF1C1924)),
                            startY = headshellTop.y,
                            endY = headshellTop.y + shellH
                        ),
                        topLeft = Offset(headshellTop.x - shellW / 2f, headshellTop.y - w * 0.006f),
                        size = Size(shellW, shellH),
                        cornerRadius = CornerRadius(w * 0.010f, w * 0.010f)
                    )
                    drawRoundRect(
                        color = palette.Accent.copy(alpha = 0.55f),
                        topLeft = Offset(headshellTop.x - shellW / 2f, headshellTop.y - w * 0.006f),
                        size = Size(shellW, shellH),
                        cornerRadius = CornerRadius(w * 0.010f, w * 0.010f),
                        style = Stroke(width = w * 0.003f)
                    )
                    // Finger lift tab
                    drawLine(
                        color = Color(0xFFE7E1F0),
                        start = Offset(headshellTop.x + shellW / 2f, headshellTop.y + shellH * 0.42f),
                        end = Offset(headshellTop.x + shellW / 2f + w * 0.019f, headshellTop.y + shellH * 0.30f),
                        strokeWidth = w * 0.006f,
                        cap = StrokeCap.Round
                    )
                    // Restrained stylus indicator
                    drawCircle(
                        color = if (playing) palette.Accent else palette.SecondaryInk.copy(alpha = 0.75f),
                        radius = w * 0.0062f,
                        center = Offset(headshellTop.x, headshellTop.y + shellH * 0.76f)
                    )
                }

                if (playing) {
                    drawCircle(
                        color = palette.Accent.copy(alpha = 0.28f),
                        radius = w * 0.014f,
                        center = stylusTip
                    )
                }
            }

            // Stationary metallic pivot gimbal base
            val baseR = w * 0.060f
            drawCircle(
                Color(if (palette.isDark) 0x55000000 else 0x22000000),
                baseR * 1.10f,
                center = pivot + Offset(0f, w * 0.007f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFF454054), Color(0xFF211E2A), Color(0xFF131118)),
                    center = pivot - Offset(baseR * 0.25f, baseR * 0.25f),
                    radius = baseR * 1.3f
                ),
                radius = baseR,
                center = pivot
            )
            drawCircle(
                color = palette.Accent.copy(alpha = 0.45f),
                radius = baseR,
                center = pivot,
                style = Stroke(width = w * 0.0036f)
            )
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(Color(0xFFF3EEF8), Color(0xFF8C849A)),
                    center = pivot - Offset(baseR * 0.18f, baseR * 0.18f),
                    radius = baseR * 0.65f
                ),
                radius = baseR * 0.44f,
                center = pivot
            )
            drawCircle(Color(0xFF1A1722), baseR * 0.17f, center = pivot)
        }
    }
}
