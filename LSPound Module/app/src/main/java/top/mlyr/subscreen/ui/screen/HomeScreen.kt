package top.mlyr.subscreen.ui.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import android.content.Intent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import top.mlyr.subscreen.AppProperties
import top.mlyr.subscreen.ui.components.motion.ArtVisibilityMotion
import top.mlyr.subscreen.ui.icon.AppIcons
import top.mlyr.subscreen.ui.theme.rearAcrylicEffect
import top.mlyr.subscreen.ui.theme.rearAcrylicSource
import top.mlyr.subscreen.ui.theme.rememberAcrylicHazeState
import top.mlyr.subscreen.ui.theme.rememberAcrylicHazeStyle
import top.mlyr.subscreen.utils.RootHelper
import top.mlyr.subscreencenter.R
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val updateInfoHttpClient = OkHttpClient()

private object UpdateInfoCache {
    val lock = Mutex()
    var latestCommitHash: String? = null
}

/**
 * True when the module is active in system_server.
 *
 * The Xposed API is only injected into processes covered by a module scope (ours is
 * `android` only), so Class.forName("de.robv.android.xposed.XposedBridge") always fails
 * inside our own app process even when the module works. Instead we read the activation
 * marker written into Settings.Secure by SubscreenHook when LSPosed loads the module.
 */
fun isModuleActivated(context: android.content.Context): Boolean {
    return try {
        android.provider.Settings.Secure.getInt(
            context.contentResolver, "subscreen_module_active", 0
        ) == 1
    } catch (_: Throwable) {
        false
    }
}

private suspend fun fetchLatestCommitHashFromNetwork(): String? {
    return withContext(Dispatchers.IO) {
        runCatching {
            val branchParts = AppProperties.GIT_BRANCH.split("/")
            val owner = branchParts.getOrNull(0) ?: "0xMlyr"
            val repo = branchParts.getOrNull(1) ?: "xiaomi17pro-subscreen-dashboard"
            val branch = branchParts.getOrNull(2)?.takeIf { it.isNotBlank() && it != "unknown" }
                ?: "main"
            val request = Request.Builder()
                .url("https://api.github.com/repos/$owner/$repo/commits/$branch")
                .build()
            val response = updateInfoHttpClient.newCall(request).execute()
            if (response.isSuccessful) {
                JSONObject(response.body.string()).optString("sha", "").take(7).ifBlank { null }
            } else {
                null
            }
        }.getOrNull()
    }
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
private fun rememberStatusCardPalette(
    accent: Color,
    containerStrength: Float = 0.22f,
    iconStrength: Float = 0.86f,
    titleStrength: Float = 0.46f,
    summaryStrength: Float = 0.28f,
): StatusCardPalette {
    val colorScheme = MiuixTheme.colorScheme

    return remember(
        accent,
        colorScheme.surface,
        colorScheme.onSurface,
        colorScheme.onSurfaceVariantSummary,
        containerStrength,
        iconStrength,
        titleStrength,
        summaryStrength,
    ) {
        StatusCardPalette(
            container = lerp(colorScheme.surface, accent, containerStrength),
            icon = lerp(colorScheme.onSurfaceVariantSummary, accent, iconStrength),
            title = lerp(colorScheme.onSurface, accent, titleStrength),
            summary = lerp(colorScheme.onSurfaceVariantSummary, accent, summaryStrength),
        )
    }
}

@Composable
fun HomeScreen(bottomInnerPadding: Dp = 0.dp) {
    val context = LocalContext.current
    val isActivated = remember { isModuleActivated(context) }
    val scrollBehavior = MiuixScrollBehavior()
    val hazeState = rememberAcrylicHazeState()
    val hazeStyle = rememberAcrylicHazeStyle()

    var latestCommitHash by remember { mutableStateOf<String?>(null) }
    var isCheckingUpdate by remember { mutableStateOf(false) }
    var hasRootAccess by remember { mutableStateOf<Boolean?>(null) }

    LaunchedEffect(Unit) {
        if (!UpdateInfoCache.latestCommitHash.isNullOrBlank()) {
            latestCommitHash = UpdateInfoCache.latestCommitHash
            return@LaunchedEffect
        }

        isCheckingUpdate = true
        latestCommitHash = UpdateInfoCache.lock.withLock {
            if (UpdateInfoCache.latestCommitHash.isNullOrBlank()) {
                val fetchedHash = fetchLatestCommitHashFromNetwork()
                if (!fetchedHash.isNullOrBlank()) {
                    UpdateInfoCache.latestCommitHash = fetchedHash
                }
            }
            UpdateInfoCache.latestCommitHash
        }
        isCheckingUpdate = false
    }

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
    val normalizedCurrentHash = AppProperties.GIT_HASH.take(7).lowercase()
    val normalizedLatestHash = latestCommitHash?.take(7)?.lowercase()
    val showUpdateWarning =
        !isCheckingUpdate && !normalizedLatestHash.isNullOrBlank() && normalizedLatestHash != normalizedCurrentHash
    val showRootWarning = hasRootAccess == false
    val rootWarningDelay = 100
    val updateInfoDelay = when {
        showRootWarning -> 150
        else -> 100
    }

    val appTitle = "背屏"
    val moduleVersion = AppProperties.fullVersion
    val releaseChannel = AppProperties.BUILD_CHANNEL
    val versionCodename = AppProperties.PROJECT_APP_VERSION_CODENAME

    Scaffold(
        topBar = {
            TopAppBar(
                modifier = Modifier.rearAcrylicEffect(hazeState, hazeStyle),
                color = Color.Transparent,
                title = appTitle,
                scrollBehavior = scrollBehavior,
            )
        },
        contentWindowInsets = WindowInsets.systemBars,
    ) { paddingValues ->
        var visible by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { visible = true }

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
            overscrollEffect = null,
        ) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    RevealItem(visible = visible, delayMillis = 0) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            WorkingStatusCard(
                                statusTitle = statusTitle,
                                statusVersion = AppProperties.BUILD_NUMBER,
                                activated = isActivated,
                            )

                            if (showRootWarning) {
                                RevealItem(visible = visible, delayMillis = rootWarningDelay) {
                                    RootWarningCard()
                                }
                            }

                            if (showUpdateWarning) {
                                UpdateWarningCard(
                                    currentHash = AppProperties.GIT_HASH.take(7),
                                    latestHash = latestCommitHash?.take(7).orEmpty(),
                                )
                            }
                        }
                    }

                    RevealItem(visible = visible, delayMillis = 50) {
                        ModuleInfoCard(
                            activated = isActivated,
                            moduleVersion = moduleVersion,
                            versionCodename = versionCodename,
                            releaseChannel = releaseChannel,
                        )
                    }

                    RevealItem(visible = visible, delayMillis = updateInfoDelay) {
                        UpdateInfoCard(
                            currentHash = AppProperties.GIT_HASH,
                            latestHash = latestCommitHash,
                            checking = isCheckingUpdate,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RevealItem(
    visible: Boolean,
    delayMillis: Int,
    content: @Composable () -> Unit,
) {
    ArtVisibilityMotion(
        visible = visible,
        delayMillis = delayMillis,
        enterAlphaDurationMillis = 320,
        enterTransformDurationMillis = 420,
        exitAlphaDurationMillis = 120,
        exitTransformDurationMillis = 120,
        hiddenEnterScale = 1f,
        hiddenExitScale = 1f,
        slideDivisor = 8,
    ) {
        content()
    }
}

@Composable
private fun WorkingStatusCard(
    statusTitle: String,
    statusVersion: Int,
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
                    text = androidx.compose.ui.res.stringResource(
                        R.string.home_working_version,
                        statusVersion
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
                    text = androidx.compose.ui.res.stringResource(R.string.home_root_warning_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.title,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = androidx.compose.ui.res.stringResource(R.string.home_root_warning_desc),
                    style = MiuixTheme.textStyles.body2,
                    color = palette.summary,
                )
            }
        }
    }
}

@Composable
private fun UpdateWarningCard(currentHash: String, latestHash: String) {
    val context = LocalContext.current
    val palette = customStatusCardPalette(
        container = Color(0xFFFFF3CD),
        icon = Color(0xFFE0A100),
        title = Color(0xFF7A5A00),
        summary = Color(0xFF8A6B00),
    )

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(108.dp),
        colors = CardDefaults.defaultColors(color = palette.container),
        insideMargin = PaddingValues(14.dp),
        onClick = {
            context.startActivity(
                Intent(
                    Intent.ACTION_VIEW,
                    "https://github.com/0xMlyr/xiaomi17pro-subscreen-dashboard/releases"
                        .toUri()
                )
            )
        },
        pressFeedbackType = PressFeedbackType.Tilt,
        showIndication = false,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Icon(
                imageVector = AppIcons.Sync,
                contentDescription = null,
                tint = palette.icon,
                modifier = Modifier
                    .size(108.dp)
                    .align(Alignment.BottomEnd)
                    .offset(x = 50.dp, y = 44.dp),
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = androidx.compose.ui.res.stringResource(R.string.home_update_warning_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = palette.title,
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = androidx.compose.ui.res.stringResource(
                        R.string.home_update_warning_desc,
                        currentHash,
                        latestHash,
                    ),
                    style = MiuixTheme.textStyles.body2,
                    color = palette.summary,
                )
            }
        }
    }
}

@Composable
private fun ModuleInfoCard(
    activated: Boolean,
    moduleVersion: String,
    versionCodename: String,
    releaseChannel: String,
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(16.dp),
    ) {
        InfoLine(
            title = androidx.compose.ui.res.stringResource(R.string.status_card),
            value = if (activated) {
                androidx.compose.ui.res.stringResource(R.string.module_is_activated)
            } else {
                androidx.compose.ui.res.stringResource(R.string.module_not_activated)
            },
        )
        Spacer(modifier = Modifier.height(12.dp))
        InfoLine(
            title = androidx.compose.ui.res.stringResource(R.string.module_version_label),
            value = moduleVersion,
        )
        Spacer(modifier = Modifier.height(12.dp))
        InfoLine(
            title = androidx.compose.ui.res.stringResource(R.string.version_codename_label),
            value = versionCodename,
        )
        Spacer(modifier = Modifier.height(12.dp))
        InfoLine(
            title = androidx.compose.ui.res.stringResource(R.string.home_status_channel),
            value = releaseChannel,
        )
    }
}

@Composable
private fun UpdateInfoCard(currentHash: String, latestHash: String?, checking: Boolean) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        insideMargin = PaddingValues(16.dp),
    ) {
        Text(
            text = androidx.compose.ui.res.stringResource(R.string.home_update_title),
            style = MiuixTheme.textStyles.title3,
        )
        Spacer(modifier = Modifier.height(8.dp))
        InfoLine(
            title = androidx.compose.ui.res.stringResource(R.string.home_update_current),
            value = currentHash,
        )
        Spacer(modifier = Modifier.height(8.dp))
        InfoLine(
            title = androidx.compose.ui.res.stringResource(R.string.home_update_latest),
            value = when {
                checking -> androidx.compose.ui.res.stringResource(R.string.home_update_checking)
                latestHash.isNullOrBlank() -> androidx.compose.ui.res.stringResource(R.string.home_update_unknown)
                else -> latestHash
            },
        )
    }
}

@Composable
fun InfoLine(title: String, value: String, modifier: Modifier = Modifier) {
    Column(modifier = modifier) {
        Text(text = title, style = MiuixTheme.textStyles.headline1)
        Spacer(modifier = Modifier.height(2.dp))
        Text(
            text = value,
            style = MiuixTheme.textStyles.body2,
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
        )
    }
}
