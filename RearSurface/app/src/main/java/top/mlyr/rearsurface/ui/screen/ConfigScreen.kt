package top.mlyr.rearsurface.ui.screen

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.provider.Settings
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.material.icons.rounded.KeyboardArrowDown
import androidx.compose.material.icons.rounded.KeyboardArrowUp
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import top.mlyr.rearsurface.AppProperties
import top.mlyr.rearsurface.SubScreenService
import top.mlyr.rearsurface.hook.HookStatus
import top.mlyr.rearsurface.ui.components.card.SuperCard
import top.mlyr.rearsurface.ui.components.motion.ArtRevealItem
import top.mlyr.rearsurface.ui.config.ConfigKeys
import top.mlyr.rearsurface.ui.config.ModuleNavigationBarMode
import top.mlyr.rearsurface.ui.config.PrefsManager.Companion.getPrefsManager
import top.mlyr.rearsurface.ui.icon.AppIcons
import top.mlyr.rearsurface.ui.theme.AppThemeMode
import top.mlyr.rearsurface.ui.theme.rearAcrylicEffect
import top.mlyr.rearsurface.ui.theme.rearAcrylicSource
import top.mlyr.rearsurface.ui.theme.rememberAcrylicHazeState
import top.mlyr.rearsurface.ui.theme.rememberAcrylicHazeStyle
import top.mlyr.rearsurface.utils.RootHelper
import top.mlyr.rearsurface.R
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.ListPopupColumn
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SpinnerDefaults
import top.yukonga.miuix.kmp.basic.SpinnerEntry
import top.yukonga.miuix.kmp.basic.SpinnerItemImpl
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.overlay.OverlayListPopup
import top.yukonga.miuix.kmp.shapes.SmoothRoundedCornerShape
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

/**
 * True when the module is active in system_server.
 *
 * The Xposed API is only injected into processes covered by a module scope (ours is
 * `android` only), so Class.forName("de.robv.android.xposed.XposedBridge") always fails
 * inside our own app process even when the module works. Instead we read the activation
 * marker written into Settings.Secure by SystemServiceHook when LSPosed loads the module.
 */
fun isModuleActivated(context: Context): Boolean {
    return try {
        android.provider.Settings.Secure.getInt(
            context.contentResolver, "rearsurface_module_active", 0
        ) == 1
    } catch (_: Throwable) {
        false
    }
}

@Composable
fun ConfigScreen(
    bottomInnerPadding: androidx.compose.ui.unit.Dp = 0.dp,
    onThemeModeChange: (Int) -> Unit = {},
    onNavigationBarModeChange: (Int) -> Unit = {},
) {
    val scrollBehavior = MiuixScrollBehavior()
    val context = LocalContext.current
    val hazeState = rememberAcrylicHazeState()
    val hazeStyle = rememberAcrylicHazeStyle()
    val prefsManager = remember { context.getPrefsManager() }

    val isActivated = remember { isModuleActivated(context) }
    var hasRootAccess by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(Unit) {
        hasRootAccess = withContext(Dispatchers.IO) {
            RootHelper.hasRootAccess()
        }
    }

    val statusTitle = if (isActivated) {
        context.getString(R.string.home_status_working)
    } else {
        context.getString(R.string.home_status_inactive)
    }
    val showRootWarning = hasRootAccess == false

    // Hook 注入状态卡（设置页底部卡片），数据源每 5s 刷新
    var hookStatuses by remember { mutableStateOf<List<HookStatusEntry>>(emptyList()) }
    LaunchedEffect(Unit) {
        while (true) {
            hookStatuses = readHookStatus(context)
            delay(5000)
        }
    }

    // 初始化亮度状态
    var brightness by remember { mutableStateOf(0.5f) }
    var autoBrightness by remember { mutableStateOf(true) }
    var keepAwake by remember { mutableStateOf(prefsManager.getBoolean("keep_awake", false)) }
    var coverBlock by remember { mutableStateOf(prefsManager.getBoolean("cover_block", true)) }
    var gestureEnabled by remember { mutableStateOf(prefsManager.getBoolean("gesture_enabled", false)) }
    var gestureGain by remember { mutableStateOf(prefsManager.getFloat("gesture_gain", 2.5f)) }
    var gestureInvertX by remember { mutableStateOf(prefsManager.getBoolean("gesture_invert_x", false)) }
    var gestureInvertY by remember { mutableStateOf(prefsManager.getBoolean("gesture_invert_y", false)) }
    var qrScanEnabled by remember { mutableStateOf(prefsManager.getBoolean("qr_scan_enabled", false)) }

    val themeModeValue = prefsManager.getInt(ConfigKeys.MODULE_THEME_MODE, AppThemeMode.default.value)
    var showThemePicker by remember { mutableStateOf(false) }
    val navModeValue = prefsManager.getInt(ConfigKeys.MODULE_NAVIGATION_BAR_MODE, ModuleNavigationBarMode.default.value)
    var showNavModePicker by remember { mutableStateOf(false) }

    val requestIdCounter = remember { AtomicInteger(0) }
    // Only the newest GET_BRIGHTNESS reply may update the slider: out-of-order
    // replies from rapid auto-brightness toggles would otherwise show stale values.
    var lastRequestId by remember { mutableIntStateOf(0) }
    val handler = remember {
        object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    1 -> {
                        if (msg.arg1 != lastRequestId) return
                        val v = msg.data.getFloat("brightness", 0.5f)
                        if (v in 0f..1f) brightness = v
                    }
                }
            }
        }
    }
    val messenger = remember { Messenger(handler) }

    // 同步初始状态到 Service/Hook
    LaunchedEffect(Unit) {
        val i = Intent("top.mlyr.rearsurface.COVER_BLOCK")
        i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        i.putExtra("block", coverBlock)
        context.sendBroadcast(i)

        val g = Intent(context, SubScreenService::class.java)
        g.putExtra("gesture", gestureEnabled)
        context.startService(g)

        sendGestureConfig(context, gestureGain, gestureInvertX, gestureInvertY)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                modifier = Modifier.rearAcrylicEffect(hazeState, hazeStyle),
                color = Color.Transparent,
                title = context.getString(R.string.configuration_navigation),
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = WindowInsets.systemBars,
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .rearAcrylicSource(hazeState)
                .padding(horizontal = 12.dp),
            contentPadding = PaddingValues(
                top = paddingValues.calculateTopPadding() + 12.dp,
                bottom = paddingValues.calculateBottomPadding() + bottomInnerPadding + 12.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(8.dp),
            overscrollEffect = null,
        ) {
            item {
                ArtRevealItem(visible = true, delayMillis = 0) {
                    WorkingStatusCard(
                        statusTitle = statusTitle,
                        versionName = AppProperties.PROJECT_APP_VERSION_NAME,
                        buildNumber = AppProperties.BUILD_NUMBER,
                        activated = isActivated,
                    )
                }
            }

            if (showRootWarning) {
                item {
                    ArtRevealItem(visible = true, delayMillis = 40) {
                        RootWarningCard()
                    }
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 0) {
                    ConfigSectionTitle(text = context.getString(R.string.config_group_rear_power))
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 80) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperCard(
                            title = context.getString(R.string.config_auto_brightness_title),
                            summary = context.getString(R.string.config_auto_brightness_desc),
                            startAction = {
                                Icon(imageVector = AppIcons.AutoMode, contentDescription = null)
                            },
                            endActions = {
                                Switch(
                                    checked = autoBrightness,
                                    onCheckedChange = {
                                        autoBrightness = it
                                        val bi = Intent("top.mlyr.rearsurface.AUTO_BRIGHTNESS")
                                        bi.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                                        bi.putExtra("enable", it)
                                        context.sendBroadcast(bi)
                                        val gi = Intent("top.mlyr.rearsurface.GET_BRIGHTNESS")
                                        gi.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                                        val reqId = requestIdCounter.incrementAndGet()
                                        lastRequestId = reqId
                                        gi.putExtra("replyTo", messenger)
                                        gi.putExtra("requestId", reqId)
                                        context.sendBroadcast(gi)
                                    }
                                )
                            },
                        )
                    }
                }
            }

            if (!autoBrightness) {
                item {
                    ArtRevealItem(visible = true, delayMillis = 90) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Icon(imageVector = AppIcons.BrightnessHigh, contentDescription = null)
                                    Text(
                                        text = context.getString(R.string.config_brightness_title),
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Medium,
                                    )
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                var wakeFired by remember { mutableStateOf(false) }
                                Slider(
                                    value = brightness,
                                    onValueChange = {
                                        if (!wakeFired) {
                                            wakeFired = true
                                            val w = Intent("top.mlyr.rearsurface.EVENT_USER_DOUBLE_CLICK")
                                            w.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                                            context.sendBroadcast(w)
                                        }
                                        brightness = it
                                        val i = Intent("top.mlyr.rearsurface.BRIGHTNESS")
                                        i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                                        i.putExtra("value", it)
                                        context.sendBroadcast(i)
                                    },
                                    onValueChangeFinished = {
                                        wakeFired = false
                                    },
                                    valueRange = 0f..1f,
                                )
                            }
                        }
                    }
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 100) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperCard(
                            title = context.getString(R.string.config_keep_awake_title),
                            summary = context.getString(R.string.config_keep_awake_desc),
                            startAction = {
                                Icon(imageVector = Icons.Rounded.Lock, contentDescription = null)
                            },
                            endActions = {
                                Switch(
                                    checked = keepAwake,
                                    onCheckedChange = {
                                        keepAwake = it
                                        val i = Intent(context, SubScreenService::class.java)
                                        i.putExtra("keepAwake", it)
                                        context.startService(i)
                                    }
                                )
                            },
                        )
                    }
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 120) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperCard(
                            title = context.getString(R.string.config_cover_block_title),
                            summary = context.getString(R.string.config_cover_block_desc),
                            startAction = {
                                Icon(imageVector = AppIcons.Security, contentDescription = null)
                            },
                            endActions = {
                                Switch(
                                    checked = coverBlock,
                                    onCheckedChange = {
                                        coverBlock = it
                                        prefsManager.putBoolean("cover_block", it)
                                        val i = Intent("top.mlyr.rearsurface.COVER_BLOCK")
                                        i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                                        i.putExtra("block", it)
                                        context.sendBroadcast(i)
                                    }
                                )
                            },
                        )
                    }
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 140) {
                    ConfigSectionTitle(text = context.getString(R.string.config_group_gesture))
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 200) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperCard(
                            title = context.getString(R.string.config_gesture_title),
                            summary = context.getString(R.string.config_gesture_desc),
                            startAction = {
                                Icon(imageVector = AppIcons.TouchApp, contentDescription = null)
                            },
                            endActions = {
                                Switch(
                                    checked = gestureEnabled,
                                    onCheckedChange = {
                                        gestureEnabled = it
                                        prefsManager.putBoolean("gesture_enabled", it)
                                        val i = Intent(context, SubScreenService::class.java)
                                        i.putExtra("gesture", it)
                                        context.startService(i)
                                    }
                                )
                            },
                        )
                    }
                }
            }

            if (gestureEnabled) {
                item {
                    ArtRevealItem(visible = true, delayMillis = 210) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SmoothRoundedCornerShape(12.dp))
                                .background(Color(0xFF2A1215))
                                .border(
                                    width = 1.dp,
                                    color = Color(0xFF8B3A3A),
                                    shape = SmoothRoundedCornerShape(12.dp),
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = context.getString(R.string.config_gesture_tips),
                                color = Color(0xFFE8C9C9),
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }

                item {
                    ArtRevealItem(visible = true, delayMillis = 220) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            Column(modifier = Modifier.padding(16.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(imageVector = AppIcons.SmartToy, contentDescription = null)
                                    Text(
                                        text = context.getString(R.string.config_gesture_gain_title),
                                        fontSize = 17.sp,
                                        fontWeight = FontWeight.Medium,
                                        modifier = Modifier.padding(start = 12.dp),
                                    )
                                }
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = context.getString(R.string.config_gesture_gain_desc),
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Slider(
                                    value = gestureGain,
                                    onValueChange = { gestureGain = it },
                                    onValueChangeFinished = {
                                        prefsManager.putFloat("gesture_gain", gestureGain)
                                        sendGestureConfig(context, gestureGain, gestureInvertX, gestureInvertY)
                                    },
                                    valueRange = 0f..5f,
                                )
                                Text(
                                    text = String.format(Locale.US, "%.1f", gestureGain),
                                    style = MiuixTheme.textStyles.body2,
                                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                    modifier = Modifier.align(Alignment.End),
                                )
                            }
                        }
                    }
                }

                item {
                    ArtRevealItem(visible = true, delayMillis = 240) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            SuperCard(
                                title = context.getString(R.string.config_gesture_invert_x_title),
                                summary = context.getString(R.string.config_gesture_invert_x_desc),
                                startAction = {
                                    Icon(imageVector = AppIcons.SwapHoriz, contentDescription = null)
                                },
                                endActions = {
                                    Switch(
                                        checked = gestureInvertX,
                                        onCheckedChange = {
                                            gestureInvertX = it
                                            prefsManager.putBoolean("gesture_invert_x", it)
                                            sendGestureConfig(context, gestureGain, gestureInvertX, gestureInvertY)
                                        }
                                    )
                                },
                            )
                        }
                    }
                }

                item {
                    ArtRevealItem(visible = true, delayMillis = 260) {
                        Card(modifier = Modifier.fillMaxWidth()) {
                            SuperCard(
                                title = context.getString(R.string.config_gesture_invert_y_title),
                                summary = context.getString(R.string.config_gesture_invert_y_desc),
                                startAction = {
                                    Icon(imageVector = AppIcons.SwapVert, contentDescription = null)
                                },
                                endActions = {
                                    Switch(
                                        checked = gestureInvertY,
                                        onCheckedChange = {
                                            gestureInvertY = it
                                            prefsManager.putBoolean("gesture_invert_y", it)
                                            sendGestureConfig(context, gestureGain, gestureInvertX, gestureInvertY)
                                        }
                                    )
                                },
                            )
                        }
                    }
                }

            }

            item {
                ArtRevealItem(visible = true, delayMillis = 160) {
                    ConfigSectionTitle(text = context.getString(R.string.config_group_qr_mirror))
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 180) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperCard(
                            title = context.getString(R.string.config_qr_mirror_title),
                            summary = context.getString(R.string.config_qr_mirror_desc),
                            startAction = {
                                Icon(imageVector = AppIcons.Sync, contentDescription = null)
                            },
                            endActions = {
                                Switch(
                                    checked = qrScanEnabled,
                                    onCheckedChange = {
                                        qrScanEnabled = it
                                        prefsManager.putBoolean("qr_scan_enabled", it)
                                        val i = Intent(context, SubScreenService::class.java)
                                        i.putExtra("qrScan", it)
                                        context.startService(i)
                                    }
                                )
                            },
                        )
                    }
                }
            }

            if (qrScanEnabled) {
                item {
                    ArtRevealItem(visible = true, delayMillis = 190) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(SmoothRoundedCornerShape(12.dp))
                                .background(Color(0xFF2A1215))
                                .border(
                                    width = 1.dp,
                                    color = Color(0xFF8B3A3A),
                                    shape = SmoothRoundedCornerShape(12.dp),
                                )
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                        ) {
                            Text(
                                text = context.getString(R.string.config_qr_mirror_tips),
                                color = Color(0xFFE8C9C9),
                                fontSize = 12.sp,
                                lineHeight = 18.sp,
                            )
                        }
                    }
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 200) {
                    ConfigSectionTitle(text = context.getString(R.string.config_group_other))
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 200) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperCard(
                            title = context.getString(R.string.config_official_subscreen_screenshot_title),
                            summary = context.getString(R.string.config_official_subscreen_screenshot_desc),
                            startAction = {
                                Icon(imageVector = Icons.Rounded.Settings, contentDescription = null)
                            },
                            onClick = {
                                val i = Intent("miui.intent.action.SCREENSHOT_REAR_SETTINGS")
                                i.setPackage("com.miui.screenshot")
                                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                context.startActivity(i)
                            },
                        )
                    }
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 220) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperCard(
                            title = context.getString(R.string.config_theme_mode_title),
                            summary = context.getString(R.string.config_theme_mode_desc),
                            startAction = {
                                Icon(imageVector = AppIcons.DarkMode, contentDescription = null)
                            },
                            onClick = { showThemePicker = true },
                        )
                    }
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 240) {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        SuperCard(
                            title = context.getString(R.string.config_navbar_mode_title),
                            summary = context.getString(R.string.config_navbar_mode_desc),
                            startAction = {
                                Icon(imageVector = AppIcons.LightMode, contentDescription = null)
                            },
                            onClick = { showNavModePicker = true },
                        )
                    }
                }
            }

            item {
                ArtRevealItem(visible = true, delayMillis = 300) {
                    HookStatusCard(statuses = hookStatuses)
                }
            }
        }
    }

    if (showThemePicker) {
        OverlayListPopup(
            show = showThemePicker,
            onDismissRequest = { showThemePicker = false },
        ) {
            ListPopupColumn {
                AppThemeMode.entries.forEach { mode ->
                    SpinnerItemImpl(
                        entry = SpinnerEntry(
                            title = context.getString(mode.titleRes)
                        ),
                        entryCount = AppThemeMode.entries.size,
                        isSelected = mode.value == themeModeValue,
                        index = AppThemeMode.entries.indexOf(mode),
                        spinnerColors = SpinnerDefaults.spinnerColors(),
                        onSelectedIndexChange = {
                            showThemePicker = false
                            prefsManager.putInt(ConfigKeys.MODULE_THEME_MODE, mode.value)
                            onThemeModeChange(mode.value)
                        },
                    )
                }
            }
        }
    }

    if (showNavModePicker) {
        OverlayListPopup(
            show = showNavModePicker,
            onDismissRequest = { showNavModePicker = false },
        ) {
            ListPopupColumn {
                ModuleNavigationBarMode.entries.forEach { mode ->
                    SpinnerItemImpl(
                        entry = SpinnerEntry(
                            title = mode.title
                        ),
                        entryCount = ModuleNavigationBarMode.entries.size,
                        isSelected = mode.value == navModeValue,
                        index = ModuleNavigationBarMode.entries.indexOf(mode),
                        spinnerColors = SpinnerDefaults.spinnerColors(),
                        onSelectedIndexChange = {
                            showNavModePicker = false
                            prefsManager.putInt(ConfigKeys.MODULE_NAVIGATION_BAR_MODE, mode.value)
                            onNavigationBarModeChange(mode.value)
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ConfigSectionTitle(text: String) {
    Text(
        text = text,
        fontSize = 14.sp,
        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 4.dp, top = 4.dp),
    )
}

/** Sends gesture tuning params to system_server's gesture service. */
private fun sendGestureConfig(
    context: Context,
    gain: Float,
    invertX: Boolean,
    invertY: Boolean
) {
    val i = Intent("top.mlyr.rearsurface.GESTURE_CONFIG")
    i.addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
    i.putExtra("gain", gain)
    i.putExtra("invertX", invertX)
    i.putExtra("invertY", invertY)
    context.sendBroadcast(i)
}

@Immutable
private data class StatusCardPalette(
    val container: Color,
    val icon: Color,
    val title: Color,
    val summary: Color,
)

private fun customStatusCardPalette(
    container: Color,
    icon: Color,
    title: Color,
    summary: Color,
): StatusCardPalette {
    return StatusCardPalette(container, icon, title, summary)
}

@Composable
private fun WorkingStatusCard(
    statusTitle: String,
    versionName: String,
    buildNumber: Int,
    activated: Boolean,
) {
    val palette = when {
        !activated -> customStatusCardPalette(
            container = Color(0xFFF8E2E2),
            icon = Color(0xFFE06767),
            title = Color(0xFF7A2A2A),
            summary = Color(0xFF9A4D4D),
        )

        else -> customStatusCardPalette(
            container = Color(0xFFDFFAE4),
            icon = Color(0xFF36D167),
            title = Color(0xFF1E5A31),
            summary = Color(0xFF2C7D45),
        )
    }

    val statusIcon = if (activated) Icons.Outlined.CheckCircle else Icons.Outlined.Warning

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(190.dp),
        colors = CardDefaults.defaultColors(color = palette.container),
        insideMargin = PaddingValues(14.dp),
        pressFeedbackType = PressFeedbackType.Tilt,
        showIndication = false,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = statusIcon,
                contentDescription = null,
                tint = palette.icon,
                modifier = Modifier
                    .size(198.dp)
                    .align(Alignment.BottomEnd)
                    .offset(x = 72.dp, y = 56.dp),
            )
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = statusTitle,
                    fontSize = 21.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.title,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(
                        R.string.home_working_version,
                        versionName,
                        buildNumber,
                    ),
                    style = MiuixTheme.textStyles.body2,
                    color = palette.summary,
                )
            }
        }
    }
}

@Composable
private fun RootWarningCard() {
    val palette = customStatusCardPalette(
        container = Color(0xFFFDE9E9),
        icon = Color(0xFFD94B4B),
        title = Color(0xFF8C1F1F),
        summary = Color(0xFFA63737),
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(108.dp),
        colors = CardDefaults.defaultColors(color = palette.container),
        insideMargin = PaddingValues(14.dp),
        pressFeedbackType = PressFeedbackType.Tilt,
        showIndication = false,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = AppIcons.DoNotDisturb,
                contentDescription = null,
                tint = palette.icon,
                modifier = Modifier
                    .size(108.dp)
                    .align(Alignment.BottomEnd)
                    .offset(x = 50.dp, y = 42.dp),
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.home_root_warning_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.title,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(R.string.home_root_warning_desc),
                    style = MiuixTheme.textStyles.body2,
                    color = palette.summary,
                )
            }
        }
    }
}

// Hook 状态卡片（调试）

private data class HookStatusEntry(
    val tag: String,
    val state: String,
    val reason: String,
)

/** Reads + merges the hook-status stores written by the injected processes. */
private fun readHookStatus(context: Context): List<HookStatusEntry> {
    val merged = LinkedHashMap<String, HookStatusEntry>()
    for (key in listOf(HookStatus.KEY_SYSTEM, HookStatus.KEY_SETTINGS)) {
        val value = querySecure(context, key) ?: continue
        for (row in HookStatus.parse(value)) {
            if (row.size < 2) continue
            merged[row[0]] = HookStatusEntry(row[0], row[1], if (row.size > 2) row[2] else "")
        }
    }
    return merged.values.toList()
}

/** Cache-bypassing read of a Settings.Secure value (NameValueCache gotcha). */
private fun querySecure(context: Context, name: String): String? {
    return try {
        val c = context.contentResolver.query(
            Settings.Secure.CONTENT_URI,
            arrayOf(Settings.Secure.VALUE),
            "${Settings.Secure.NAME}=?",
            arrayOf(name),
            null
        )
        c?.use { cc ->
            if (cc.moveToFirst()) {
                cc.getString(cc.getColumnIndexOrThrow(Settings.Secure.VALUE))
            } else {
                null
            }
        }
    } catch (_: Throwable) {
        null
    }
}

@Composable
private fun HookStatusCard(statuses: List<HookStatusEntry>) {
    val context = LocalContext.current
    var expanded by remember { mutableStateOf(false) }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(animationSpec = spring(stiffness = Spring.StiffnessMediumLow))
                .clickable { expanded = !expanded },
        ) {
Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = AppIcons.Handshake,
                    contentDescription = null,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = context.getString(R.string.config_hook_status_title),
                    fontSize = 17.sp,
                    fontWeight = FontWeight.Medium,
                    color = MiuixTheme.colorScheme.onBackground,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) {
                        Icons.Rounded.KeyboardArrowUp
                    } else {
                        Icons.Rounded.KeyboardArrowDown
                    },
                    contentDescription = null,
                    tint = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    modifier = Modifier.size(18.dp),
                )
            }
            if (expanded) {
                if (statuses.isEmpty()) {
                    Text(
                        text = context.getString(R.string.config_hook_status_empty),
                        style = MiuixTheme.textStyles.body2,
                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                } else {
                    Column(
                        modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        statuses.forEach { e ->
                            Row(verticalAlignment = Alignment.CenterVertically) {
Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = e.tag,
                                        fontSize = 11.sp,
                                        fontFamily = FontFamily.Monospace,
                                        color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (e.reason.isNotEmpty()) {
                                        Text(
                                            text = e.reason,
                                            fontSize = 10.sp,
                                            fontFamily = FontFamily.Monospace,
                                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                Text(
                                    text = when (e.state) {
                                        HookStatus.STATE_OK -> "installed"
                                        HookStatus.STATE_ERR -> "err"
                                        HookStatus.STATE_RETRY -> "retrying"
                                        HookStatus.STATE_PENDING -> "pending"
                                        else -> e.state
                                    },
                                    fontSize = 11.sp,
                                    fontFamily = FontFamily.Monospace,
                                    color = hookStateColor(e.state),
                                    modifier = Modifier.padding(start = 8.dp),
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun hookStateColor(state: String): Color {
    return when (state) {
        HookStatus.STATE_OK -> Color(0xFF36A05B)
        HookStatus.STATE_ERR -> Color(0xFFD94B4B)
        HookStatus.STATE_RETRY, HookStatus.STATE_PENDING -> Color(0xFFE0A100)
        else -> Color(0xFF888888)
    }
}
