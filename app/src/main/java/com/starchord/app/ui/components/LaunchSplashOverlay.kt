package com.starchord.app.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.starchord.app.R
import com.starchord.app.ui.theme.VinylColors
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.sin

private const val MIN_SPLASH_MS = 700L // End of the last entrance animation (260 + 440 ms).
private const val TAP_SKIP_READY_MS = 380L
private const val FORCE_TAP_SKIP_MS = 1_200L
private const val MAX_SPLASH_MS = 2_000L

/**
 * Plan A: Vinyl Star-Track cold-launch splash overlay.
 * Seamlessly hands off from the Android system SplashScreen on the same obsidian background,
 * reveals delicate rotating vinyl grooves with orbiting starlight around HeadphoneStar,
 * and fades gently into the already-populated Discovery page once library restoration finishes.
 */
@Composable
fun LaunchSplashOverlay(
    isInitializing: Boolean,
    onFinished: () -> Unit
) {
    var entered by remember { mutableStateOf(false) }
    var minElapsed by remember { mutableStateOf(false) }
    var canTapSkip by remember { mutableStateOf(false) }
    var forceTapSkip by remember { mutableStateOf(false) }
    var finishDispatched by remember { mutableStateOf(false) }

    fun finishOnce() {
        if (!finishDispatched) {
            finishDispatched = true
            onFinished()
        }
    }

    LaunchedEffect(Unit) {
        entered = true
        delay(TAP_SKIP_READY_MS)
        canTapSkip = true
        delay(MIN_SPLASH_MS - TAP_SKIP_READY_MS)
        minElapsed = true
        delay(FORCE_TAP_SKIP_MS - MIN_SPLASH_MS)
        forceTapSkip = true
        delay(MAX_SPLASH_MS - FORCE_TAP_SKIP_MS)
        // Hard failsafe: never allow the launch overlay to block the app indefinitely.
        finishOnce()
    }

    LaunchedEffect(minElapsed, isInitializing) {
        if (minElapsed && !isInitializing) {
            finishOnce()
        }
    }

    val ringsAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "splashRingsAlpha"
    )
    val ringsScale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.88f,
        animationSpec = tween(durationMillis = 560, easing = FastOutSlowInEasing),
        label = "splashRingsScale"
    )
    val starScale by animateFloatAsState(
        targetValue = if (entered) 1f else 0.94f,
        animationSpec = tween(durationMillis = 480, easing = FastOutSlowInEasing),
        label = "splashStarScale"
    )
    val wordmarkAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 420, delayMillis = 150, easing = FastOutSlowInEasing),
        label = "splashWordmarkAlpha"
    )
    val wordmarkOffsetY by animateDpAsState(
        targetValue = if (entered) 0.dp else 10.dp,
        animationSpec = tween(durationMillis = 460, delayMillis = 150, easing = FastOutSlowInEasing),
        label = "splashWordmarkOffset"
    )
    val taglineAlpha by animateFloatAsState(
        targetValue = if (entered) 1f else 0f,
        animationSpec = tween(durationMillis = 440, delayMillis = 260, easing = FastOutSlowInEasing),
        label = "splashTaglineAlpha"
    )

    val infiniteTransition = rememberInfiniteTransition(label = "splashOrbit")
    val orbitAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 18_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart
        ),
        label = "splashOrbitAngle"
    )
    val twinkleAlpha by infiniteTransition.animateFloat(
        initialValue = 0.28f,
        targetValue = 0.72f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1_400, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "splashTwinkle"
    )

    val appName = stringResource(R.string.app_name)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(VinylColors.Background)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null
            ) {
                if ((canTapSkip && !isInitializing) || forceTapSkip) finishOnce()
            }
    ) {
        // Soft obsidian-lavender nebula glow behind emblem
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-28).dp)
                .size(320.dp)
                .alpha(ringsAlpha)
                .background(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            VinylColors.Glow.copy(alpha = 0.30f),
                            VinylColors.Purple.copy(alpha = 0.10f),
                            Color.Transparent
                        )
                    )
                )
        )

        Column(
            modifier = Modifier
                .align(Alignment.Center)
                .offset(y = (-22).dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier.size(220.dp),
                contentAlignment = Alignment.Center
            ) {
                // Concentric vinyl star-track grooves & orbiting stardust beads
                val palette = VinylColors
                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .scale(ringsScale)
                        .alpha(ringsAlpha)
                ) {
                    val center = Offset(size.width / 2f, size.height / 2f)
                    val outerRadius = size.minDimension * 0.45f
                    val midRadius = size.minDimension * 0.365f
                    val innerRadius = size.minDimension * 0.285f

                    rotate(degrees = orbitAngle, pivot = center) {
                        drawCircle(
                            brush = Brush.sweepGradient(
                                colorStops = arrayOf(
                                    0.00f to palette.Accent.copy(alpha = 0.46f),
                                    0.32f to palette.Ink.copy(alpha = 0.10f),
                                    0.62f to palette.Rose.copy(alpha = 0.30f),
                                    0.86f to palette.Ink.copy(alpha = 0.08f),
                                    1.00f to palette.Accent.copy(alpha = 0.46f)
                                ),
                                center = center
                            ),
                            radius = outerRadius,
                            center = center,
                            style = Stroke(width = 1.dp.toPx(), cap = StrokeCap.Round)
                        )
                    }

                    drawCircle(
                        color = palette.Ink.copy(alpha = 0.10f),
                        radius = midRadius,
                        center = center,
                        style = Stroke(width = 0.75.dp.toPx())
                    )

                    drawCircle(
                        color = palette.Accent.copy(alpha = 0.18f),
                        radius = innerRadius,
                        center = center,
                        style = Stroke(width = 0.65.dp.toPx())
                    )

                    // Orbiting luminous stardust bead on outer vinyl groove
                    val rad1 = Math.toRadians((orbitAngle - 35f).toDouble())
                    val bead1 = Offset(
                        x = center.x + outerRadius * cos(rad1).toFloat(),
                        y = center.y + outerRadius * sin(rad1).toFloat()
                    )
                    drawCircle(
                        color = palette.Accent.copy(alpha = 0.24f),
                        radius = 6.dp.toPx(),
                        center = bead1
                    )
                    drawCircle(
                        color = palette.DeepAccent,
                        radius = 2.4.dp.toPx(),
                        center = bead1
                    )

                    // Subtle rose stardust bead on middle vinyl groove
                    val rad2 = Math.toRadians((155f - orbitAngle * 0.6f).toDouble())
                    val bead2 = Offset(
                        x = center.x + midRadius * cos(rad2).toFloat(),
                        y = center.y + midRadius * sin(rad2).toFloat()
                    )
                    drawCircle(
                        color = palette.Rose.copy(alpha = 0.72f),
                        radius = 1.6.dp.toPx(),
                        center = bead2
                    )

                    // Subtle twinkling 4-point star glints outside the groove
                    drawFourPointStar(
                        center = Offset(center.x + outerRadius * 0.84f, center.y - outerRadius * 0.76f),
                        radius = 4.2.dp.toPx(),
                        color = palette.Accent.copy(alpha = twinkleAlpha)
                    )
                    drawFourPointStar(
                        center = Offset(center.x - outerRadius * 0.88f, center.y + outerRadius * 0.64f),
                        radius = 3.2.dp.toPx(),
                        color = palette.Rose.copy(alpha = (1f - twinkleAlpha) * 0.75f + 0.15f)
                    )
                    drawCircle(
                        color = palette.Ink.copy(alpha = twinkleAlpha * 0.42f),
                        radius = 1.2.dp.toPx(),
                        center = Offset(center.x - outerRadius * 0.74f, center.y - outerRadius * 0.80f)
                    )
                }

                // Centered HeadphoneStar seamlessly continuing system Splash icon
                HeadphoneStar(
                    modifier = Modifier
                        .size(102.dp)
                        .scale(starScale)
                )
            }

            Spacer(Modifier.height(16.dp))

            Column(
                modifier = Modifier
                    .offset { IntOffset(0, wordmarkOffsetY.roundToPx()) }
                    .alpha(wordmarkAlpha),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = appName,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 27.sp,
                    letterSpacing = 5.sp,
                    color = VinylColors.Ink
                )
                if (!appName.equals("StarChord", ignoreCase = true)) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "StarChord",
                        fontStyle = FontStyle.Italic,
                        fontSize = 13.sp,
                        letterSpacing = 2.sp,
                        color = VinylColors.Accent.copy(alpha = 0.82f)
                    )
                }
            }
        }

        // Poetic restrained footer tagline
        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 36.dp)
                .alpha(taglineAlpha),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(22.dp)
                    .height(0.8.dp)
                    .background(VinylColors.Accent.copy(alpha = 0.32f))
            )
            Text(
                text = "星光入弦，静听此刻",
                fontSize = 12.5.sp,
                letterSpacing = 2.2.sp,
                color = VinylColors.SecondaryInk.copy(alpha = 0.80f)
            )
            Box(
                modifier = Modifier
                    .width(22.dp)
                    .height(0.8.dp)
                    .background(VinylColors.Accent.copy(alpha = 0.32f))
            )
        }
    }
}

private fun DrawScope.drawFourPointStar(
    center: Offset,
    radius: Float,
    color: Color
) {
    val inner = radius * 0.28f
    val path = Path().apply {
        moveTo(center.x, center.y - radius)
        quadraticTo(center.x + inner * 0.25f, center.y - inner * 0.25f, center.x + radius, center.y)
        quadraticTo(center.x + inner * 0.25f, center.y + inner * 0.25f, center.x, center.y + radius)
        quadraticTo(center.x - inner * 0.25f, center.y + inner * 0.25f, center.x - radius, center.y)
        quadraticTo(center.x - inner * 0.25f, center.y - inner * 0.25f, center.x, center.y - radius)
        close()
    }
    drawPath(path = path, color = color)
}
