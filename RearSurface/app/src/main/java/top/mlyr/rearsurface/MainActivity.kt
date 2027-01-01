package top.mlyr.rearsurface

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import kotlinx.coroutines.delay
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
import top.mlyr.rearsurface.wallpaper.WallpaperRepository
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

private val MainScreenOrder = listOf("home", "config", "about")

/** 首启引导是否已展示过的持久化键。 */
private const val KEY_FIRST_LAUNCH_DONE = "first_launch_done"

class MainActivity : ComponentActivity() {
    // v9.2: tab state lives at Activity level so both cold start (onCreate) and
    // warm start (onNewIntent via singleTop, from the hijacked "妙想背屏" entry)
    // can switch the current screen.
    private val currentScreenState = mutableStateOf("home")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        startForegroundService(Intent(this, SubScreenService::class.java))
        WallpaperRepository.init(applicationContext)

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

            // ── 首启引导：通知权限授权 + 首次使用提示 ───────────────
            var showWelcome by remember {
                mutableStateOf(!prefsManager.getBoolean(KEY_FIRST_LAUNCH_DONE, false))
            }
            var countdown by remember { mutableIntStateOf(5) }
            val closeEnabled = countdown == 0
            var needsNotifPermission by remember {
                mutableStateOf(
                    Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                        checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                        PackageManager.PERMISSION_GRANTED
                )
            }
            val notifPermissionLauncher = rememberLauncherForActivityResult(
                ActivityResultContracts.RequestPermission()
            ) { granted ->
                needsNotifPermission = !granted
            }

            LaunchedEffect(showWelcome) {
                if (!showWelcome) return@LaunchedEffect
                countdown = 5
                while (countdown > 0) {
                    delay(1000)
                    countdown--
                }
            }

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
                if (showWelcome) {
                    FirstLaunchDialog(
                        closeEnabled = closeEnabled,
                        countdown = countdown,
                        needsPermission = needsNotifPermission,
                        onGrantPermission = {
                            notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        },
                        onDismiss = {
                            prefsManager.putBoolean(KEY_FIRST_LAUNCH_DONE, true)
                            showWelcome = false
                        },
                    )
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

/**
 * 首启引导弹窗：引导授权通知权限 + 首次使用提示。
 * 仅首次启动显示一次；关闭按钮 5s 倒计时后可用。
 */
@Composable
private fun FirstLaunchDialog(
    closeEnabled: Boolean,
    countdown: Int,
    needsPermission: Boolean,
    onGrantPermission: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(
        onDismissRequest = { if (closeEnabled) onDismiss() },
        properties = DialogProperties(
            dismissOnBackPress = false,
            dismissOnClickOutside = false,
        ),
    ) {
        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.welcome_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onBackground,
                    modifier = Modifier.fillMaxWidth(),
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = stringResource(R.string.welcome_tips),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                if (needsPermission) {
                    Button(
                        onClick = onGrantPermission,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text(stringResource(R.string.welcome_grant))
                    }
                }
                TextButton(
                    text = if (closeEnabled) {
                        stringResource(R.string.welcome_start)
                    } else {
                        stringResource(R.string.welcome_close_countdown, countdown)
                    },
                    onClick = onDismiss,
                    enabled = closeEnabled,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}
