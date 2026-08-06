package top.mlyr.rearsurface.ui.screen

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlin.math.atan2
import kotlin.math.hypot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.mlyr.rearsurface.R
import top.mlyr.rearsurface.SubScreenService
import top.mlyr.rearsurface.wallpaper.FitMode
import top.mlyr.rearsurface.wallpaper.WallpaperImageView
import top.mlyr.rearsurface.wallpaper.WallpaperPack
import top.mlyr.rearsurface.wallpaper.WallpaperRepository
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val FILL_PRESETS = listOf(
    0xFF000000.toInt(),
    0xFFFFFFFF.toInt(),
    0xFF333333.toInt(),
    0xFF1565C0.toInt(),
    0xFF7B1FA2.toInt(),
)

/**
 * Allowed characters in a wallpaper name: ASCII letters, digits, CJK
 * (Chinese) characters and the underscore. Everything else is rejected.
 */
private fun isAllowedNameChar(ch: Char): Boolean =
    ch in 'a'..'z' || ch in 'A'..'Z' || ch in '0'..'9' || ch == '_' || ch in '\u4e00'..'\u9fff'

private const val MIN_SCALE = 0.2f
private const val MAX_SCALE = 6f
private const val PI_F = 3.1415927f
private const val TWO_PI_F = 6.2831853f
private const val BACK_ASPECT = 904f / 572f
private const val BACK_WIDTH_PX = 904f

/**
 * Rear-display camera module geometry in back-screen pixels (origin top-left,
 * 904x572): the two lens circles, each with radius 121.
 */
private val CAMERA_CIRCLE_CENTERS = listOf(
    Offset(152f, 151f),
    Offset(152f, 421f),
)
private const val CAMERA_CIRCLE_RADIUS = 121f

/**
 * Corner radius of the rear display's physical rounded corners: 97px at the
 * back screen's 450dpi density = 97 * 160 / 450 ≈ 34.5dp. Shared by every
 * back-screen-aspect frame (editor, home preview) so they match the real panel.
 */
internal val BackScreenCornerRadius: Dp = 34.5.dp

/**
 * Image editor: shows the back-screen frame reference box (904:572) and lets
 * the user pan / pinch-zoom / rotate the image freely inside it. The source
 * file is never modified — only the transform parameters (fit, scale,
 * rotation, tx, ty) and the fill color are persisted to the manifest and
 * applied at render time by the same [WallpaperImageView] used here, so the
 * preview is exactly what the back screen shows.
 */
@Composable
fun WallpaperEditorScreen(
    pack: WallpaperPack,
    bottomInnerPadding: Dp = 0.dp,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()

    var fit by remember(pack.id) { mutableStateOf(pack.fit) }
    var scale by remember(pack.id) { mutableFloatStateOf(pack.scale) }
    var rotationDeg by remember(pack.id) { mutableFloatStateOf(pack.rotationDeg) }
    var tx by remember(pack.id) { mutableFloatStateOf(pack.tx) }
    var ty by remember(pack.id) { mutableFloatStateOf(pack.ty) }
    var fillColor by remember(pack.id) { mutableIntStateOf(pack.fillColor) }
    var name by remember(pack.id) { mutableStateOf(pack.name) }
    var bitmap by remember(pack.id) { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(pack.id) {
        bitmap = withContext(Dispatchers.IO) {
            pack.resolveAsset(pack.source)?.let { WallpaperImageView.decodeSampled(it, 2048) }
        }
    }

    var frameW by remember { mutableIntStateOf(1) }
    var frameH by remember { mutableIntStateOf(1) }

    fun reset() {
        fit = FitMode.COVER
        scale = 1f
        rotationDeg = 0f
        tx = 0f
        ty = 0f
        fillColor = 0xFF000000.toInt()
    }

    fun save() {
        scope.launch {
            val newId = withContext(Dispatchers.IO) {
                WallpaperRepository.savePack(
                    pack.id, name, fit, scale, rotationDeg, tx, ty, fillColor
                )
            }
            if (newId != null) {
                WallpaperRepository.setActive(newId)
                SubScreenService.requestHomePage()
                onDone()
            } else {
                Toast.makeText(
                    context,
                    context.getString(R.string.wallpaper_editor_save_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.background),
    ) {
        // ── Top bar (below the status bar) ──────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(text = stringResource(R.string.wallpaper_cancel), onClick = onDone)
            Text(
                text = stringResource(R.string.wallpaper_editor_title),
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onBackground,
            )
            TextButton(text = stringResource(R.string.wallpaper_editor_reset), onClick = ::reset)
            Spacer(Modifier.width(4.dp))
            Button(onClick = ::save) {
                Text(stringResource(R.string.wallpaper_editor_save))
            }
        }

        // ── Centered editing area (frame + controls) ────────────────
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
        // ── Frame reference box (back-screen aspect) ────────────────
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .aspectRatio(BACK_ASPECT)
                .clip(RoundedCornerShape(BackScreenCornerRadius))
                .background(Color(fillColor))
                .border(
                    1.5.dp,
                    Color.White.copy(alpha = 0.6f),
                    RoundedCornerShape(BackScreenCornerRadius),
                )
                .onSizeChanged { frameW = it.width; frameH = it.height }
                .pointerInput(pack.id) {
                    awaitEachGesture {
                        var axisA = -1L
                        var axisB = -1L
                        var haveAxis = false
                        var haveAngle = false
                        var lastAngle = 0f
                        var lastDist = 0f

                        awaitFirstDown(requireUnconsumed = false)

                        do {
                            val event = awaitPointerEvent()
                            val down = event.changes.filter { it.pressed }

                            // Pan: average per-pointer movement between events
                            // (position - previousPosition). Using the centroid
                            // POSITION instead would jump whenever the finger
                            // count changes — a new finger's location shifts the
                            // centroid abruptly (and lifting one does too).
                            // Per-pointer deltas are robust: a freshly-down
                            // pointer's previous position equals its current
                            // one (contributes 0) and lifting a finger just
                            // leaves the remaining fingers' real movements.
                            if (down.isNotEmpty()) {
                                var dx = 0f
                                var dy = 0f
                                down.forEach { c ->
                                    dx += c.position.x - c.previousPosition.x
                                    dy += c.position.y - c.previousPosition.y
                                }
                                tx += (dx / down.size) / frameW
                                ty += (dy / down.size) / frameH
                            }

                            // Rotation + zoom: the vector between two STABLE
                            // pointer ids (their order can otherwise flip and
                            // cause ±180° jumps). The first two-finger event
                            // only establishes the baseline angle, so landing
                            // the second finger never rotates the image.
                            if (down.size >= 2) {
                                if (!haveAxis) {
                                    axisA = down[0].id.value
                                    axisB = down[1].id.value
                                    haveAxis = true
                                }
                                val a = down.find { it.id.value == axisA } ?: down[0]
                                val b = down.find { it.id.value == axisB } ?: down[1]
                                if (a.id != b.id) {
                                    val angle = atan2(
                                        b.position.y - a.position.y,
                                        b.position.x - a.position.x
                                    ).toFloat()
                                    val dist = hypot(
                                        b.position.x - a.position.x,
                                        b.position.y - a.position.y
                                    ).toFloat()
                                    if (haveAngle) {
                                        var d = angle - lastAngle
                                        while (d > PI_F) d -= TWO_PI_F
                                        while (d < -PI_F) d += TWO_PI_F
                                        rotationDeg =
                                            (rotationDeg + Math.toDegrees(d.toDouble()).toFloat()) % 360f
                                        if (lastDist > 0f) {
                                            scale = (scale * (dist / lastDist)).coerceIn(MIN_SCALE, MAX_SCALE)
                                        }
                                    } else {
                                        haveAngle = true
                                    }
                                    lastAngle = angle
                                    lastDist = dist
                                }
                            } else {
                                haveAxis = false
                            }
                        } while (event.changes.any { it.pressed })
                    }
                },
        ) {
            AndroidView(
                factory = { ctx -> WallpaperImageView(ctx) },
                modifier = Modifier.matchParentSize(),
                update = { view ->
                    view.bitmap = bitmap
                    view.fillColor = fillColor
                    view.fit = fit
                    view.scale = scale
                    view.rotationDeg = rotationDeg
                    view.tx = tx
                    view.ty = ty
                },
            )

            // Camera-occlusion overlay: the back screen's camera module
            // physically covers part of the panel, so the preview shows it. The
            // frame on screen is a uniform scale of the 904x572 back screen, so
            // back-pixel geometry maps linearly (scale = frameW / 904).
            Canvas(modifier = Modifier.matchParentSize()) {
                val scale = size.width / BACK_WIDTH_PX
                val strokeWidth = 1.5.dp.toPx()
                CAMERA_CIRCLE_CENTERS.forEach { c ->
                    val center = Offset(c.x * scale, c.y * scale)
                    val radius = CAMERA_CIRCLE_RADIUS * scale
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

        Text(
            text = stringResource(R.string.wallpaper_editor_hint),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            style = MiuixTheme.textStyles.body2,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
        )

        // ── Fill color ──────────────────────────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                text = stringResource(R.string.wallpaper_editor_fill),
                fontSize = 13.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            FILL_PRESETS.forEach { c ->
                val selected = c == fillColor
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(Color(c))
                        .border(
                            width = if (selected) 2.5.dp else 1.dp,
                            color = if (selected) MiuixTheme.colorScheme.primary else Color.White.copy(alpha = 0.4f),
                            shape = CircleShape,
                        )
                        .clickable { fillColor = c },
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Image(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(
                                if (c == 0xFFFFFFFF.toInt()) Color.Black else Color.White
                            ),
                        )
                    }
                }
            }
        }

        // ── Name ────────────────────────────────────────────────────
        TextField(
            value = name,
            onValueChange = { raw ->
                // Restrict input to letters / digits / CJK / underscore: reject
                // the rest and tell the user why the characters were dropped.
                val filtered = raw.filter(::isAllowedNameChar)
                if (filtered != raw) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.wallpaper_editor_name_invalid),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
                name = filtered
            },
            label = stringResource(R.string.wallpaper_editor_name_label),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 6.dp),
        )
        }

        Spacer(Modifier.height(bottomInnerPadding))
    }
}
