package com.starchord.app.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.starchord.app.R

@Composable
internal fun HeadphoneStar(modifier: Modifier = Modifier) {
    // The adaptive icon includes a clear margin for launcher masks.
    BoxWithConstraints(modifier, contentAlignment = Alignment.Center) {
        Image(
            painter = painterResource(R.drawable.ic_headphone_star),
            contentDescription = null,
            modifier = Modifier.requiredSize(minOf(maxWidth, maxHeight) * 1.54f)
        )
    }
}

@Composable
internal fun StarOrbit(modifier: Modifier, color: Color) {
    Canvas(modifier) {
        rotate(-22f) {
            val stroke = Stroke(0.8.dp.toPx())
            drawOval(
                color = color.copy(alpha = 0.38f),
                topLeft = Offset(size.width * 0.035f, size.height * 0.22f),
                size = Size(size.width * 0.93f, size.height * 0.56f),
                style = stroke
            )
            drawOval(
                color = color.copy(alpha = 0.26f),
                topLeft = Offset(size.width * 0.075f, size.height * 0.28f),
                size = Size(size.width * 0.85f, size.height * 0.44f),
                style = stroke
            )
        }

        fun sparkle(x: Float, y: Float, radius: Float) {
            val origin = Offset(size.width * x, size.height * y)
            val inset = radius * 0.24f
            val star = Path().apply {
                moveTo(origin.x, origin.y - radius)
                lineTo(origin.x + inset, origin.y - inset)
                lineTo(origin.x + radius, origin.y)
                lineTo(origin.x + inset, origin.y + inset)
                lineTo(origin.x, origin.y + radius)
                lineTo(origin.x - inset, origin.y + inset)
                lineTo(origin.x - radius, origin.y)
                lineTo(origin.x - inset, origin.y - inset)
                close()
            }
            drawPath(star, color.copy(alpha = 0.82f))
        }

        sparkle(0.14f, 0.34f, 3.dp.toPx())
        sparkle(0.86f, 0.12f, 5.dp.toPx())
        sparkle(0.92f, 0.64f, 3.dp.toPx())
    }
}
