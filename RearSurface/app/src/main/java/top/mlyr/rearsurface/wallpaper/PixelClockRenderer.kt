package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.view.Display
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.tooling.preview.Preview
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import top.mlyr.rearsurface.R
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Built-in functional renderer registry. Keys are referenced by the pack's
 * `renderer` field; all renderers are compiled into the app (external packs
 * never ship code). Kept as a plain map literal — no reflection, so R8 keeps
 * everything referenced naturally.
 */
object FunctionalWallpaperRegistry {
    private val renderers: Map<String, (WallpaperPack) -> WallpaperRenderer> = mapOf(
        "pixelclock" to { pack -> PixelClockRenderer(pack) }
    )

    private val schemas: Map<String, List<ParamSchema>> = mapOf(
        "pixelclock" to PixelClockRenderer.schema
    )

    fun create(pack: WallpaperPack): WallpaperRenderer? = renderers[pack.renderer]?.invoke(pack)

    /** True when a renderer with this key is compiled into the app. */
    fun supports(key: String?): Boolean = key != null && renderers.containsKey(key)

    /** Declared parameter schemas for a renderer key; null when unknown. */
    fun schema(key: String?): List<ParamSchema>? = key?.let { schemas[it] }
}

/**
 * Pixel-clock functional wallpaper (preserved from the pre-v11 DesktopPage).
 * The pack's `params` may override the minute color and dot size.
 */
class PixelClockRenderer(private val pack: WallpaperPack) : WallpaperRenderer {

    companion object {
        /** Declared configurable params; drives the generic functional config form. */
        val schema = listOf(
            ParamSchema("hourColor", R.string.wallpaper_param_hour_color, ParamType.COLOR, "#FFFFFFFF"),
            ParamSchema("minuteColor", R.string.wallpaper_param_minute_color, ParamType.COLOR, "#FFFA5A00"),
            ParamSchema("dotSizeDp", R.string.wallpaper_param_dot_size, ParamType.NUMBER, 3.0, min = 1f, max = 8f),
        )
    }

    override fun createView(context: Context, display: Display): View {
        val p = pack.params()
        val hourColor = p?.optString("hourColor")
            ?.let { WallpaperColors.parse(it, 0xFFFFFFFF.toInt()) }
            ?: 0xFFFFFFFF.toInt()
        val minuteColor = p?.optString("minuteColor")
            ?.let { WallpaperColors.parse(it, 0xFFFA5A00.toInt()) }
            ?: 0xFFFA5A00.toInt()
        val dotSize = p?.optDouble("dotSizeDp", 3.0)?.toFloat() ?: 3f
        return ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent {
                PixelClock(
                    hourColor = Color(hourColor),
                    minuteColor = Color(minuteColor),
                    dotSize = dotSize.dp,
                )
            }
        }
    }
}

private val DIGIT_MAP = mapOf(
    '0' to arrayOf(
        intArrayOf(0, 1, 1, 1, 0),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 1, 1),
        intArrayOf(1, 0, 1, 0, 1),
        intArrayOf(1, 1, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(0, 1, 1, 1, 0),
    ),
    '1' to arrayOf(
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 1, 1, 0, 0),
        intArrayOf(1, 0, 1, 0, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 0, 1, 0, 0),
    ),
    '2' to arrayOf(
        intArrayOf(0, 1, 1, 1, 0),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(0, 0, 0, 1, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 1, 0, 0, 0),
        intArrayOf(1, 0, 0, 0, 0),
        intArrayOf(1, 1, 1, 1, 1),
    ),
    '3' to arrayOf(
        intArrayOf(1, 1, 1, 1, 1),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(0, 0, 0, 1, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 1, 1, 1, 0),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(0, 1, 1, 1, 0),
    ),
    '4' to arrayOf(
        intArrayOf(0, 0, 0, 1, 0),
        intArrayOf(0, 0, 1, 1, 0),
        intArrayOf(0, 1, 0, 1, 0),
        intArrayOf(0, 1, 0, 1, 0),
        intArrayOf(1, 0, 0, 1, 0),
        intArrayOf(1, 0, 0, 1, 0),
        intArrayOf(1, 1, 1, 1, 1),
        intArrayOf(0, 0, 0, 1, 0),
        intArrayOf(0, 0, 0, 1, 0),
    ),
    '5' to arrayOf(
        intArrayOf(1, 1, 1, 1, 1),
        intArrayOf(1, 0, 0, 0, 0),
        intArrayOf(1, 0, 0, 0, 0),
        intArrayOf(1, 1, 1, 1, 0),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(0, 1, 1, 1, 0),
    ),
    '6' to arrayOf(
        intArrayOf(0, 1, 1, 1, 0),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 0),
        intArrayOf(1, 0, 0, 0, 0),
        intArrayOf(1, 1, 1, 1, 0),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(0, 1, 1, 1, 0),
    ),
    '7' to arrayOf(
        intArrayOf(1, 1, 1, 1, 1),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(0, 0, 0, 1, 0),
        intArrayOf(0, 0, 0, 1, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 1, 0, 0, 0),
        intArrayOf(0, 1, 0, 0, 0),
        intArrayOf(0, 1, 0, 0, 0),
    ),
    '8' to arrayOf(
        intArrayOf(0, 1, 1, 1, 0),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(0, 1, 0, 1, 0),
        intArrayOf(0, 0, 1, 0, 0),
        intArrayOf(0, 1, 0, 1, 0),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(0, 1, 1, 1, 0),
    ),
    '9' to arrayOf(
        intArrayOf(0, 1, 1, 1, 0),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(0, 1, 1, 1, 1),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(0, 0, 0, 0, 1),
        intArrayOf(1, 0, 0, 0, 1),
        intArrayOf(0, 1, 1, 1, 0),
    ),
)

@Composable
fun PixelClock(
    dotSize: Dp = 3.dp,
    gap: Dp = 1.dp,
    charGap: Dp = 3.dp,
    hourColor: Color = Color.White,
    minuteColor: Color = Color(0xFFFA5A00),
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val hourFmt = remember { SimpleDateFormat("HH", Locale.getDefault()) }
    val minuteFmt = remember { SimpleDateFormat("mm", Locale.getDefault()) }
    // Initialize to the real time so the first frame is never the placeholder
    // "00" (a recreated preview view used to flash 00 until the ticker ran).
    var hour by remember { mutableStateOf(hourFmt.format(Date())) }
    var minute by remember { mutableStateOf(minuteFmt.format(Date())) }

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = Date()
                hour = hourFmt.format(now)
                minute = minuteFmt.format(now)
                kotlinx.coroutines.delay(500)
            }
        }
    }

    Box(
        modifier = Modifier.fillMaxSize().background(Color.Black),
        contentAlignment = Alignment.CenterEnd
    ) {
        Column(
            modifier = Modifier.padding(end = 20.dp),
            horizontalAlignment = Alignment.End
        ) {
            val shiftHourUnit = hour.lastOrNull() == '1'
            PixelRow(
                text = hour,
                dotSize = dotSize,
                gap = gap,
                charGap = charGap,
                color = hourColor,
                shiftLastDigit = shiftHourUnit,
            )
            Spacer(Modifier.height(10.dp))
            val shiftMinuteUnit = minute.lastOrNull() == '1'
            PixelRow(
                text = minute,
                dotSize = dotSize,
                gap = gap,
                charGap = charGap,
                color = minuteColor,
                shiftLastDigit = shiftMinuteUnit,
            )
        }
    }
}

@Composable
private fun PixelRow(
    text: String,
    dotSize: Dp,
    gap: Dp,
    charGap: Dp,
    color: Color,
    shiftLastDigit: Boolean = false,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        for (i in text.indices) {
            val shiftCol = if (shiftLastDigit && i == text.lastIndex) 1 else 0
            PixelDigit(digit = text[i], dotSize = dotSize, gap = gap, color = color, shiftCol = shiftCol)
            if (i < text.lastIndex) Spacer(Modifier.width(charGap))
        }
    }
}

@Composable
private fun PixelDigit(
    digit: Char,
    dotSize: Dp,
    gap: Dp,
    color: Color,
    shiftCol: Int = 0,
) {
    val matrix = DIGIT_MAP[digit] ?: return

    Canvas(modifier = Modifier.size(
        width = dotSize * 5 + gap * 4,
        height = dotSize * 9 + gap * 8,
    )) {
        val dotPx = dotSize.toPx()
        val step = dotPx + gap.toPx()
        for (row in 0..8) {
            for (col in 0..4) {
                if (matrix[row][col] == 1) {
                    drawRect(
                        color = color,
                        topLeft = Offset((col + shiftCol) * step, row * step),
                        size = Size(dotPx, dotPx),
                    )
                }
            }
        }
    }
}

@Preview(
    showBackground = true,
    backgroundColor = 0xFF000000,
    device = "spec:width=321dp,height=203dp,dpi=450"
)
@Composable
private fun PixelClockPreview() {
    PixelClock()
}
