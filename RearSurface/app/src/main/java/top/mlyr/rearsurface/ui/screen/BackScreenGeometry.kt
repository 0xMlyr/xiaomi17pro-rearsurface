package top.mlyr.rearsurface.ui.screen

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Back-screen aspect ratio (904x572). */
internal val BackScreenAspect = 904f / 572f

/** Back-screen width in its own pixels, origin for overlay geometry. */
internal const val BackScreenWidthPx = 904f

/**
 * Corner radius of the rear display's physical rounded corners: 97px at the
 * back screen's 450dpi density = 97 * 160 / 450 ≈ 34.5dp. Shared by every
 * back-screen-aspect frame (editor, config preview, home) so they match the
 * real panel.
 */
internal val BackScreenCornerRadius: Dp = 34.5.dp

/**
 * Rear-display camera module geometry in back-screen pixels (origin top-left,
 * 904x572): the two lens circles, each with radius 121.
 */
private val cameraCircleCenters = listOf(
    Offset(152f, 151f),
    Offset(152f, 421f),
)
private const val cameraCircleRadius = 121f

/**
 * Overlays the rear-display camera occlusion area onto a back-screen-aspect
 * frame. Centers/radius are in back-screen pixels and mapped linearly to the
 * frame's on-screen size (scale = frameW / 904).
 */
@Composable
fun CameraOcclusionOverlay(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val scale = size.width / BackScreenWidthPx
        val strokeWidth = 1.5.dp.toPx()
        cameraCircleCenters.forEach { c ->
            val center = Offset(c.x * scale, c.y * scale)
            val radius = cameraCircleRadius * scale
            drawCircle(
                color = Color.White.copy(alpha = 0.3f),
                radius = radius,
                center = center,
            )
            drawCircle(
                color = Color.White.copy(alpha = 0.6f),
                radius = radius,
                center = center,
                style = Stroke(width = strokeWidth),
            )
        }
    }
}
