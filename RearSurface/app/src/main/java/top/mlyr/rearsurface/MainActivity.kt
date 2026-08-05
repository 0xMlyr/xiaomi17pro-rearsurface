package top.mlyr.rearsurface

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import top.mlyr.rearsurface.ui.components.motion.ArtVisibilityMotion
import top.mlyr.rearsurface.ui.components.navigation.RearNavigationBar
import top.mlyr.rearsurface.ui.config.ConfigKeys
import top.mlyr.rearsurface.ui.config.ModuleNavigationBarMode
import top.mlyr.rearsurface.ui.config.PrefsManager.Companion.getPrefsManager
import top.mlyr.rearsurface.ui.screen.AboutScreen
import top.mlyr.rearsurface.ui.screen.ConfigScreen
import top.mlyr.rearsurface.ui.screen.HomeScreen
import top.mlyr.rearsurface.ui.theme.AppTheme
import top.mlyr.rearsurface.ui.theme.AppThemeMode
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val MainScreenOrder = listOf("home", "config", "about")

class MainActivity : ComponentActivity() {
    // v9.2: tab state lives at Activity level so both cold start (onCreate) and
    // warm start (onNewIntent via singleTop, from the hijacked "妙想背屏" entry)
    // can switch the current screen.
    private val currentScreenState = mutableStateOf("home")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        startForegroundService(Intent(this, SubScreenService::class.java))

        currentScreenState.value = intent.getStringExtra("open_tab")
            ?.takeIf { it in MainScreenOrder } ?: "home"

        val prefsManager = applicationContext.getPrefsManager()

        setContent {
            var themeModeValue by remember {
                mutableIntStateOf(
                    prefsManager.getInt(
                        ConfigKeys.MODULE_THEME_MODE,
                        AppThemeMode.default.value,
                    )
                )
            }
            var navigationBarModeValue by remember {
                mutableIntStateOf(
                    prefsManager.getInt(
                        ConfigKeys.MODULE_NAVIGATION_BAR_MODE,
                        ModuleNavigationBarMode.default.value,
                    )
                )
            }
            var currentScreen by currentScreenState
            var navBarVisible by remember { mutableStateOf(false) }

            LaunchedEffect(Unit) {
                navBarVisible = true
            }

            AppTheme(themeMode = AppThemeMode.fromValue(themeModeValue)) {
                val navigationBarMode = ModuleNavigationBarMode.fromValue(navigationBarModeValue)
                val enableFloatingGlass =
                    navigationBarMode == ModuleNavigationBarMode.FLOATING_GLASS
                val density = LocalDensity.current
                val surfaceColor = MiuixTheme.colorScheme.surface
                val backdrop = rememberLayerBackdrop {
                    drawRect(surfaceColor)
                    drawContent()
                }
                var stableBottomInset by remember { mutableStateOf(0.dp) }

                Scaffold { _ ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .graphicsLayer { clip = true }
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .then(
                                    if (enableFloatingGlass) {
                                        Modifier.layerBackdrop(backdrop)
                                    } else {
                                        Modifier
                                    }
                                )
                        ) {
                            AnimatedContent(
                                targetState = currentScreen,
                                contentKey = { it },
                                transitionSpec = {
                                    val initialIndex =
                                        MainScreenOrder.indexOf(initialState).coerceAtLeast(0)
                                    val targetIndex =
                                        MainScreenOrder.indexOf(targetState).coerceAtLeast(0)
                                    val forward = targetIndex >= initialIndex

                                    fadeIn(
                                        animationSpec = tween(
                                            durationMillis = 210,
                                            delayMillis = 50,
                                            easing = LinearOutSlowInEasing,
                                        )
                                    ) + slideInHorizontally(
                                        animationSpec = tween(
                                            durationMillis = 280,
                                            easing = FastOutSlowInEasing,
                                        )
                                    ) { fullWidth ->
                                        if (forward) fullWidth / 9 else -fullWidth / 9
                                    } togetherWith (
                                            fadeOut(
                                                animationSpec = tween(
                                                    durationMillis = 110,
                                                    easing = FastOutLinearInEasing,
                                                )
                                            ) + slideOutHorizontally(
                                                animationSpec = tween(
                                                    durationMillis = 190,
                                                    easing = FastOutLinearInEasing,
                                                )
                                            ) { fullWidth ->
                                                if (forward) -fullWidth / 12 else fullWidth / 12
                                            }
                                            )
                                },
                                label = "ScreenTransition"
                            ) { screen ->
                                when (screen) {
                                    "home" -> HomeScreen(bottomInnerPadding = stableBottomInset)
                                    "config" -> ConfigScreen(
                                        bottomInnerPadding = stableBottomInset,
                                        onThemeModeChange = { themeModeValue = it },
                                        onNavigationBarModeChange = {
                                            navigationBarModeValue = it
                                        },
                                    )
                                    "about" -> AboutScreen(bottomInnerPadding = stableBottomInset)
                                }
                            }
                        }

                        val navShadowProgress by animateFloatAsState(
                            targetValue = if (navBarVisible) 1f else 0f,
                            animationSpec = tween(
                                durationMillis = if (navBarVisible) 380 else 240,
                                easing = if (navBarVisible) {
                                    FastOutSlowInEasing
                                } else {
                                    FastOutLinearInEasing
                                },
                            ),
                            label = "NavigationShadowProgress",
                        )
                        if (navBarVisible || navShadowProgress > 0.001f) {
                            ArtVisibilityMotion(
                                visible = navBarVisible,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .onGloballyPositioned { coordinates ->
                                        val totalHeight = with(density) {
                                            coordinates.size.height.toDp()
                                        }
                                        if (totalHeight != stableBottomInset) {
                                            stableBottomInset = totalHeight
                                        }
                                    },
                                enterAlphaDurationMillis = 260,
                                enterTransformDurationMillis = 380,
                                exitAlphaDurationMillis = 180,
                                exitTransformDurationMillis = 240,
                                hiddenEnterScale = 1f,
                                hiddenExitScale = 1f,
                                slideDivisor = 3,
                                hiddenOffsetFallback = 28.dp,
                            ) {
                                RearNavigationBar(
                                    currentScreen = currentScreen,
                                    navigationBarMode = navigationBarMode,
                                    backdrop = backdrop,
                                    shadowVisibilityProgress = navShadowProgress,
                                    onScreenSelected = { currentScreen = it },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra("open_tab")
            ?.takeIf { it in MainScreenOrder }
            ?.let { currentScreenState.value = it }
    }
}
