package top.mlyr.rearsurface.ui.screen

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.systemBars
import androidx.compose.runtime.Composable
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.TopAppBar

/**
 * 主页：预留页面，后续用于实质性业务 UI。
 */
@Composable
fun HomeScreen(bottomInnerPadding: Dp = 0.dp) {
    Scaffold(
        topBar = {
            TopAppBar(
                title = "RearSurface",
            )
        },
        contentWindowInsets = WindowInsets.systemBars,
    ) { }
}
