package top.mlyr.rearsurface.service.servicepage

import android.content.Context
import android.view.Display
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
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
import top.mlyr.rearsurface.presentation.ServicePage
import java.text.SimpleDateFormat
import java.util.*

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

class DesktopPage : ServicePage("desktop") {

    override fun createView(context: Context, display: Display): View {
        return ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { PixelClock() }
        }
    }

    override fun onDetach() {}
}

@Composable
fun PixelClock(
    dotSize: Dp = 3.dp,
    gap: Dp = 1.dp,
    charGap: Dp = 3.dp,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var hour by remember { mutableStateOf("00") }
    var minute by remember { mutableStateOf("00") }
    val hourFmt = remember { SimpleDateFormat("HH", Locale.getDefault()) }
    val minuteFmt = remember { SimpleDateFormat("mm", Locale.getDefault()) }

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
                color = Color.White,
                shiftLastDigit = shiftHourUnit,
            )
            Spacer(Modifier.height(10.dp))
            val shiftMinuteUnit = minute.lastOrNull() == '1'
            PixelRow(
                text = minute,
                dotSize = dotSize,
                gap = gap,
                charGap = charGap,
                color = Color(0xFFFA5A00),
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
