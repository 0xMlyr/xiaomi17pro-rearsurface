package top.mlyr.rearsurface.ui.screen

import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import dev.chrisbanes.haze.HazeState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import top.mlyr.rearsurface.AppProperties
import top.mlyr.rearsurface.ui.components.card.SuperCard
import top.mlyr.rearsurface.ui.components.motion.ArtStaggeredReveal
import top.mlyr.rearsurface.ui.icon.AppIcons
import top.mlyr.rearsurface.ui.theme.rearAcrylicEffect
import top.mlyr.rearsurface.ui.theme.rearAcrylicSource
import top.mlyr.rearsurface.ui.theme.rememberAcrylicHazeState
import top.mlyr.rearsurface.ui.theme.rememberAcrylicHazeStyle
import top.mlyr.rearsurface.utils.blend.ColorBlendToken
import top.mlyr.rearsurface.utils.effect.BgEffectBackground
import top.mlyr.rearsurface.utils.other.DeviceConfigTools
import top.mlyr.rearsurface.utils.other.OSVersionTools
import top.mlyr.rearsurface.utils.pageContentPadding
import top.mlyr.rearsurface.R
import top.yukonga.miuix.kmp.basic.BasicComponent
import top.yukonga.miuix.kmp.basic.BasicComponentDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.CardDefaults
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.shapes.SmoothRoundedCornerShape
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.MiuixTheme.colorScheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.PressFeedbackType
import top.yukonga.miuix.kmp.utils.scrollEndHaptic

private val AboutPageHorizontalPadding = 12.dp
private val AboutDeviceInfoCardTopPadding = 20.dp
private val AboutDeviceInfoCardBottomPadding = 12.dp
private val AboutDeviceInfoRowVerticalPadding = 8.dp
private val AboutDeviceInfoHeaderBottomSpacing = 8.dp
private val AboutCardSpacing = 8.dp
private val AboutGradientFadeDistance = 389.dp

// ── Module info & version-update cards (migrated from Home) ──────
private val aboutUpdateHttpClient = OkHttpClient()

private object AboutUpdateInfoCache {
    val lock = Mutex()
    var latestCommitHash: String? = null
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
            val response = aboutUpdateHttpClient.newCall(request).execute()
            if (response.isSuccessful) {
                JSONObject(response.body.string()).optString("sha", "").take(7).ifBlank { null }
            } else {
                null
            }
        }.getOrNull()
    }
}

private data class CreditEntry(
    val titleRes: Int,
    val summaryRes: Int,
    val url: String,
)

private data class AboutVisualTokens(
    val isDarkTheme: Boolean,
    val backgroundColor: Color,
    val cardBlendColors: List<BlendColorEntry>,
    val logoBlendColors: List<BlendColorEntry>,
)

@Composable
private fun rememberAboutVisualTokens(): AboutVisualTokens {
    val surface = colorScheme.surface
    val isDarkTheme = surface.luminance() < 0.5f

    return remember(surface, isDarkTheme) {
        AboutVisualTokens(
            isDarkTheme = isDarkTheme,
            backgroundColor = surface,
            cardBlendColors = aboutCardBlendColors(isDarkTheme),
            logoBlendColors = aboutLogoBlendColors(isDarkTheme),
        )
    }
}

private fun aboutCardBlendColors(isDarkTheme: Boolean): List<BlendColorEntry> {
    return if (isDarkTheme) {
        ColorBlendToken.Overlay_Thin_Light
    } else {
        ColorBlendToken.Pured_Regular_Light
    }
}

private fun aboutLogoBlendColors(isDarkTheme: Boolean): List<BlendColorEntry> {
    return if (isDarkTheme) {
        listOf(
            BlendColorEntry(Color(0xe6a1a1a1), BlurBlendMode.ColorDodge),
            BlendColorEntry(Color(0x4de6e6e6), BlurBlendMode.LinearLight),
            BlendColorEntry(Color(0xff1af500), BlurBlendMode.Lab),
        )
    } else {
        listOf(
            BlendColorEntry(Color(0xcc4a4a4a), BlurBlendMode.ColorBurn),
            BlendColorEntry(Color(0xff4f4f4f), BlurBlendMode.LinearLight),
            BlendColorEntry(Color(0xff1af200), BlurBlendMode.Lab),
        )
    }
}

@Composable
fun AboutScreen(bottomInnerPadding: Dp = 0.dp) {
    val lazyListState = rememberLazyListState()

    var animateRootContent by remember { mutableStateOf(true) }

    val entries = remember {
        listOf(
            CreditEntry(
                titleRes = R.string.credits_github_title,
                summaryRes = R.string.credits_github_desc,
                url = "https://github.com/0xMlyr/xiaomi17pro-subscreen-dashboard",
            ),
        )
    }

    BackHandler(enabled = false) {}

    AboutRootPage(
        bottomInnerPadding = bottomInnerPadding,
        entries = entries,
        lazyListState = lazyListState,
        animateEnter = animateRootContent,
    )
}

@Composable
private fun AboutRootPage(
    bottomInnerPadding: Dp,
    entries: List<CreditEntry>,
    lazyListState: LazyListState,
    animateEnter: Boolean,
) {
    val scrollBehavior = MiuixScrollBehavior()
    val hazeState = rememberAcrylicHazeState()
    val gradientFadeDistancePx = with(LocalDensity.current) {
        AboutGradientFadeDistance.toPx().coerceAtLeast(1f)
    }
    val scrollProgress by remember(lazyListState, gradientFadeDistancePx) {
        derivedStateOf {
            val index = lazyListState.firstVisibleItemIndex
            val offset = lazyListState.firstVisibleItemScrollOffset

            if (index > 0) {
                1f
            } else {
                (offset.toFloat() / gradientFadeDistancePx).coerceIn(0f, 1f)
            }
        }
    }

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = stringResource(R.string.about_navigation),
                scrollBehavior = scrollBehavior,
                color = colorScheme.surface.copy(alpha = if (scrollProgress == 1f) 1f else 0f),
                titleColor = colorScheme.onSurface.copy(alpha = scrollProgress),
                defaultWindowInsetsPadding = false,
                navigationIconPadding = 12.dp,
            )
        }
    ) { paddingValues ->
        AboutRootContent(
            bottomInnerPadding = bottomInnerPadding,
            paddingValues = paddingValues,
            scrollBehavior = scrollBehavior,
            hazeState = hazeState,
            entries = entries,
            scrollProgress = scrollProgress,
            lazyListState = lazyListState,
            animateEnter = animateEnter,
        )
    }
}

@Composable
private fun AboutRootContent(
    bottomInnerPadding: Dp,
    paddingValues: PaddingValues,
    scrollBehavior: ScrollBehavior,
    hazeState: HazeState,
    entries: List<CreditEntry>,
    scrollProgress: Float,
    lazyListState: LazyListState,
    animateEnter: Boolean,
) {
    val context = LocalContext.current
    val visualTokens = rememberAboutVisualTokens()

    val backdrop = rememberLayerBackdrop()

    var latestCommitHash by remember { mutableStateOf<String?>(null) }
    var isCheckingUpdate by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        if (!AboutUpdateInfoCache.latestCommitHash.isNullOrBlank()) {
            latestCommitHash = AboutUpdateInfoCache.latestCommitHash
            return@LaunchedEffect
        }
        isCheckingUpdate = true
        latestCommitHash = AboutUpdateInfoCache.lock.withLock {
            if (AboutUpdateInfoCache.latestCommitHash.isNullOrBlank()) {
                val fetchedHash = fetchLatestCommitHashFromNetwork()
                if (!fetchedHash.isNullOrBlank()) {
                    AboutUpdateInfoCache.latestCommitHash = fetchedHash
                }
            }
            AboutUpdateInfoCache.latestCommitHash
        }
        isCheckingUpdate = false
    }

    val normalizedCurrentHash = AppProperties.GIT_HASH.take(7).lowercase()
    val normalizedLatestHash = latestCommitHash?.take(7)?.lowercase()
    val showUpdateWarning =
        !isCheckingUpdate && !normalizedLatestHash.isNullOrBlank() &&
            normalizedLatestHash != normalizedCurrentHash
    val moduleVersion = "${AppProperties.PROJECT_APP_VERSION_NAME} (r${AppProperties.BUILD_NUMBER})"
    val releaseChannel = AppProperties.BUILD_CHANNEL

    val scrollPadding = pageContentPadding(
        paddingValues,
        paddingValues,
        false,
        extraStart = WindowInsets.displayCutout.asPaddingValues()
            .calculateLeftPadding(LayoutDirection.Ltr),
        extraEnd = WindowInsets.displayCutout.asPaddingValues()
            .calculateRightPadding(LayoutDirection.Ltr),
    )
    val logoPadding = pageContentPadding(
        paddingValues,
        paddingValues,
        false,
        extraTop = 10.dp,
        extraStart = WindowInsets.displayCutout.asPaddingValues()
            .calculateLeftPadding(LayoutDirection.Ltr),
        extraEnd = WindowInsets.displayCutout.asPaddingValues()
            .calculateRightPadding(LayoutDirection.Ltr),
    )

    val density = LocalDensity.current
    var logoHeightDp by remember { mutableStateOf(200.dp) }
    var logoAreaY by remember { mutableFloatStateOf(0f) }
    var iconY by remember { mutableFloatStateOf(0f) }
    var projectNameY by remember { mutableFloatStateOf(0f) }
    var versionCodeY by remember { mutableFloatStateOf(0f) }

    var iconProgress by remember { mutableFloatStateOf(0f) }
    var projectNameProgress by remember { mutableFloatStateOf(0f) }
    var versionCodeProgress by remember { mutableFloatStateOf(0f) }
    var initialLogoAreaY by remember { mutableFloatStateOf(0f) }
    val runtimeShaderSupported = remember { isRuntimeShaderSupported() }

    LaunchedEffect(lazyListState) {
        snapshotFlow { lazyListState.firstVisibleItemScrollOffset }
            .onEach { offset ->
                if (lazyListState.firstVisibleItemIndex > 0) {
                    if (iconProgress != 1f) iconProgress = 1f
                    if (projectNameProgress != 1f) projectNameProgress = 1f
                    return@onEach
                }

                if (initialLogoAreaY == 0f && logoAreaY > 0f) {
                    initialLogoAreaY = logoAreaY
                }
                val refLogoAreaY = if (initialLogoAreaY > 0f) initialLogoAreaY else logoAreaY

                val stage1TotalLength = refLogoAreaY - versionCodeY
                val stage2TotalLength = versionCodeY - projectNameY
                val stage3TotalLength = projectNameY - iconY

                val versionCodeDelay = stage1TotalLength * 0.5f
                versionCodeProgress =
                    ((offset.toFloat() - versionCodeDelay) / (stage1TotalLength - versionCodeDelay).coerceAtLeast(
                        1f
                    ))
                        .coerceIn(0f, 1f)
                projectNameProgress =
                    ((offset.toFloat() - stage1TotalLength) / stage2TotalLength.coerceAtLeast(1f))
                        .coerceIn(0f, 1f)
                iconProgress =
                    ((offset.toFloat() - stage1TotalLength - stage2TotalLength) / stage3TotalLength.coerceAtLeast(
                        1f
                    ))
                        .coerceIn(0f, 1f)
            }
            .collect { }
    }
    BgEffectBackground(
        dynamicBackground = runtimeShaderSupported,
        modifier = Modifier.fillMaxSize(),
        bgModifier = Modifier.layerBackdrop(backdrop),
        backgroundColor = visualTokens.backgroundColor,
        isDarkTheme = visualTokens.isDarkTheme,
        effectBackground = runtimeShaderSupported,
        alpha = { 1f - scrollProgress },
    ) {
        // Logo 固定悬浮在 LazyColumn 下方
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    top = logoPadding.calculateTopPadding() + 52.dp,
                    start = logoPadding.calculateLeftPadding(LayoutDirection.Ltr),
                    end = logoPadding.calculateRightPadding(LayoutDirection.Ltr),
                )
                .onSizeChanged { size ->
                    with(density) { logoHeightDp = size.height.toDp() }
                },
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier
                    .size(90.dp)
                    .graphicsLayer {
                        alpha = 1 - iconProgress
                        scaleX = 1 - (iconProgress * 0.05f)
                        scaleY = 1 - (iconProgress * 0.05f)
                    }
                    .onGloballyPositioned { coordinates ->
                        if (iconY != 0f) return@onGloballyPositioned
                        val y = coordinates.positionInWindow().y
                        val size = coordinates.size
                        iconY = y + size.height
                    },
            ) {
                Image(
                    modifier = Modifier
                        .size(90.dp)
                        .textureBlur(
                            backdrop = backdrop,
                            shape = SmoothRoundedCornerShape(24.dp),
                            blurRadius = 150f,
                            colors = BlurColors(
                                blendColors = visualTokens.logoBlendColors,
                            ),
                            contentBlendMode = BlendMode.DstOut,
                            enabled = true,
                        ),
                    painter = painterResource(R.drawable.ic_logo_mask),
                    contentDescription = null,
                )
            }

            // 应用名称（带 textureBlur + 消失动画）
            Text(
                modifier = Modifier
                    .padding(top = 12.dp, bottom = 5.dp)
                    .onGloballyPositioned { coordinates ->
                        if (projectNameY != 0f) return@onGloballyPositioned
                        val y = coordinates.positionInWindow().y
                        val size = coordinates.size
                        projectNameY = y + size.height
                    }
                    .graphicsLayer {
                        alpha = 1 - projectNameProgress
                        scaleX = 1 - (projectNameProgress * 0.05f)
                        scaleY = 1 - (projectNameProgress * 0.05f)
                    }
                    .textureBlur(
                        backdrop = backdrop,
                        shape = SmoothRoundedCornerShape(16.dp),
                        blurRadius = 150f,
                        colors = BlurColors(
                            blendColors = visualTokens.logoBlendColors,
                        ),
                        contentBlendMode = BlendMode.DstIn,
                        enabled = true,
                    ),
                text = stringResource(R.string.app_name),
                color = colorScheme.onBackground,
                fontWeight = FontWeight.Bold,
                fontSize = 35.sp,
            )

            // 版本号 graphicsLayer 动画 + onGloballyPositioned 追踪
            Text(
                modifier = Modifier
                    .fillMaxWidth()
                    .graphicsLayer {
                        alpha = 1 - versionCodeProgress
                        scaleX = 1 - (versionCodeProgress * 0.05f)
                        scaleY = 1 - (versionCodeProgress * 0.05f)
                    }
                    .onGloballyPositioned { coordinates ->
                        if (versionCodeY != 0f) return@onGloballyPositioned
                        val y = coordinates.positionInWindow().y
                        val size = coordinates.size
                        versionCodeY = y + size.height
                    },
                color = colorScheme.onSurfaceVariantSummary,
                text = rememberVersionText(),
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
            )
        }

        LazyColumn(
            state = lazyListState,
            modifier = Modifier
                .fillMaxSize()
                .scrollEndHaptic()
                .overScrollVertical()
                .nestedScroll(scrollBehavior.nestedScrollConnection)
                .rearAcrylicSource(hazeState)
                .padding(horizontal = AboutPageHorizontalPadding),
            contentPadding = PaddingValues(
                top = scrollPadding.calculateTopPadding(),
                bottom = paddingValues.calculateBottomPadding() + bottomInnerPadding,
            ),
        ) {
            item(key = "logoSpacer") {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .height(
                            logoHeightDp + 52.dp + logoPadding.calculateTopPadding() - scrollPadding.calculateTopPadding() + 126.dp,
                        )
                        .onGloballyPositioned { coordinates ->
                            val y = coordinates.positionInWindow().y
                            val size = coordinates.size
                            logoAreaY = y + size.height
                        },
                    contentAlignment = Alignment.TopCenter,
                    content = { },
                )
            }

            item(key = "content") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = scrollPadding.calculateBottomPadding()),
                    verticalArrangement = Arrangement.spacedBy(AboutCardSpacing),
                ) {
                    AboutDeviceInfoCard(
                        context = context,
                        backdrop = backdrop,
                        visualTokens = visualTokens,
                        animateEnter = animateEnter,
                    )

                    AboutReveal(
                        enabled = animateEnter,
                        revealKey = "module_info_card",
                        delayMillis = 18,
                    ) {
                        AboutModuleInfoCard(
                            backdrop = backdrop,
                            visualTokens = visualTokens,
                            activated = isModuleActivated(context),
                            moduleVersion = moduleVersion,
                            releaseChannel = releaseChannel,
                            currentHash = AppProperties.GIT_HASH,
                            latestHash = latestCommitHash,
                            checking = isCheckingUpdate,
                        )
                    }

                    if (showUpdateWarning) {
                        AboutReveal(
                            enabled = animateEnter,
                            revealKey = "update_warning_card",
                            delayMillis = 54,
                        ) {
                            AboutUpdateWarningCard(
                                currentHash = AppProperties.GIT_HASH.take(7),
                                latestHash = latestCommitHash?.take(7).orEmpty(),
                            )
                        }
                    }

                    Column(
                        verticalArrangement = Arrangement.spacedBy(AboutCardSpacing),
                    ) {
                        entries.forEachIndexed { index, entry ->
                            AboutReveal(
                                enabled = animateEnter,
                                revealKey = entry.url,
                                delayMillis = (54 + index * 18).coerceAtMost(150),
                            ) {
                                Card(
                                    modifier = Modifier
                                        .textureBlur(
                                            backdrop = backdrop,
                                            shape = SmoothRoundedCornerShape(16.dp),
                                            blurRadius = 60f,
                                            noiseCoefficient = 0.001f,
                                            colors = BlurColors(
                                                blendColors = visualTokens.cardBlendColors,
                                                brightness = 0f,
                                                contrast = 1f,
                                                saturation = 1f,
                                            ),
                                            enabled = true,
                                        ),
                                    colors = CardDefaults.defaultColors(
                                        Color.Transparent,
                                        Color.Transparent,
                                    ),
                                ) {
                                    SuperCard(
                                        title = stringResource(entry.titleRes),
                                        summary = stringResource(entry.summaryRes),
                                        onClick = {
                                            context.startActivity(
                                                Intent(
                                                    Intent.ACTION_VIEW,
                                                    entry.url.toUri()
                                                )
                                            )
                                        },
                                        endActions = {
                                            Icon(
                                                imageVector = MiuixIcons.Link,
                                                tint = colorScheme.onSurface,
                                                contentDescription = null
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                }
            }

            item(key = "footer") {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = "Copyright by MLYR 2026",
                        fontSize = 11.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                    )
                    Text(
                        text = "www.mlyr.top",
                        fontSize = 11.sp,
                        color = colorScheme.onSurfaceVariantSummary,
                        modifier = Modifier
                            .clip(SmoothRoundedCornerShape(4.dp))
                            .clickable {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, "https://www.mlyr.top".toUri())
                                )
                            }
                            .padding(4.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun AboutDeviceInfoCard(
    context: android.content.Context,
    backdrop: top.yukonga.miuix.kmp.blur.LayerBackdrop,
    visualTokens: AboutVisualTokens,
    animateEnter: Boolean,
) {
    // Device name requires root (su getprop) — load it off the main thread.
    var deviceName by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) {
        deviceName = DeviceConfigTools.fetchDeviceName()
    }
    AboutReveal(
        enabled = animateEnter,
        revealKey = "device_info_card",
        delayMillis = 0,
    ) {
        val layoutDirection = LocalLayoutDirection.current
        val deviceInfoCardPadding = PaddingValues(
            start = BasicComponentDefaults.InsideMargin.calculateStartPadding(layoutDirection),
            top = AboutDeviceInfoCardTopPadding,
            end = BasicComponentDefaults.InsideMargin.calculateEndPadding(layoutDirection),
            bottom = AboutDeviceInfoCardBottomPadding,
        )
        val deviceInfoRowPadding = PaddingValues(vertical = AboutDeviceInfoRowVerticalPadding)

        Card(
            modifier = Modifier
                .textureBlur(
                    backdrop = backdrop,
                    shape = SmoothRoundedCornerShape(16.dp),
                    blurRadius = 60f,
                    noiseCoefficient = 0.001f,
                    colors = BlurColors(
                        blendColors = visualTokens.cardBlendColors,
                        brightness = 0f,
                        contrast = 1f,
                        saturation = 1f,
                    ),
                    enabled = true,
                ),
            colors = CardDefaults.defaultColors(
                Color.Transparent,
                Color.Transparent,
            ),
        ) {
            Column(
                modifier = Modifier.padding(deviceInfoCardPadding),
            ) {
                Text(
                    text = deviceName ?: "…",
                    modifier = Modifier.padding(bottom = AboutDeviceInfoHeaderBottomSpacing),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.Medium,
                    color = BasicComponentDefaults.titleColor().color,
                )

                BasicComponent(
                    title = stringResource(R.string.device_name),
                    summary = DeviceConfigTools.marketName,
                    insideMargin = deviceInfoRowPadding,
                )

                BasicComponent(
                    title = stringResource(R.string.android_version),
                    summary = "Android " + DeviceConfigTools.androidVersion,
                    insideMargin = deviceInfoRowPadding,
                )

                BasicComponent(
                    title = stringResource(R.string.os_version),
                    summary = OSVersionTools.addVersionSuffix(context),
                    insideMargin = deviceInfoRowPadding,
                )
            }
        }
    }
}

@Composable
private fun AboutReveal(
    enabled: Boolean,
    revealKey: Any,
    delayMillis: Int,
    content: @Composable () -> Unit,
) {
    if (enabled) {
        ArtStaggeredReveal(
            visible = true,
            revealKey = revealKey,
            delayMillis = delayMillis,
            content = content,
        )
    } else {
        content()
    }
}

@Composable
private fun rememberVersionText(): String {
    return AppProperties.fullVersion
}

/** Blur-style card wrapper matching the About page's textureBlur look. */
@Composable
private fun AboutBlurCard(
    backdrop: LayerBackdrop,
    visualTokens: AboutVisualTokens,
    content: @Composable ColumnScope.() -> Unit,
) {
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .textureBlur(
                backdrop = backdrop,
                shape = SmoothRoundedCornerShape(16.dp),
                blurRadius = 60f,
                noiseCoefficient = 0.001f,
                colors = BlurColors(
                    blendColors = visualTokens.cardBlendColors,
                    brightness = 0f,
                    contrast = 1f,
                    saturation = 1f,
                ),
                enabled = true,
            ),
        colors = CardDefaults.defaultColors(
            Color.Transparent,
            Color.Transparent,
        ),
    ) {
        content()
    }
}

@Composable
private fun AboutModuleInfoCard(
    backdrop: LayerBackdrop,
    visualTokens: AboutVisualTokens,
    activated: Boolean,
    moduleVersion: String,
    releaseChannel: String,
    currentHash: String,
    latestHash: String?,
    checking: Boolean,
) {
    val layoutDirection = LocalLayoutDirection.current
    val cardPadding = PaddingValues(
        start = BasicComponentDefaults.InsideMargin.calculateStartPadding(layoutDirection),
        top = AboutDeviceInfoRowVerticalPadding,
        end = BasicComponentDefaults.InsideMargin.calculateEndPadding(layoutDirection),
        bottom = AboutDeviceInfoRowVerticalPadding,
    )
    val rowPadding = PaddingValues(vertical = AboutDeviceInfoRowVerticalPadding)
    AboutBlurCard(
        backdrop = backdrop,
        visualTokens = visualTokens,
    ) {
        Column(modifier = Modifier.padding(cardPadding)) {
            BasicComponent(
                title = stringResource(R.string.status_card),
                summary = if (activated) {
                    stringResource(R.string.module_is_activated)
                } else {
                    stringResource(R.string.module_not_activated)
                },
                insideMargin = rowPadding,
            )
            BasicComponent(
                title = stringResource(R.string.module_version_label),
                summary = moduleVersion,
                insideMargin = rowPadding,
            )
            BasicComponent(
                title = stringResource(R.string.home_status_channel),
                summary = releaseChannel,
                insideMargin = rowPadding,
            )
            BasicComponent(
                title = stringResource(R.string.home_update_current),
                summary = currentHash,
                insideMargin = rowPadding,
            )
            BasicComponent(
                title = stringResource(R.string.home_update_latest),
                summary = when {
                    checking -> stringResource(R.string.home_update_checking)
                    latestHash.isNullOrBlank() -> stringResource(R.string.home_update_unknown)
                    else -> latestHash
                },
                insideMargin = rowPadding,
            )
        }
    }
}

@Composable
private fun AboutUpdateWarningCard(
    currentHash: String,
    latestHash: String,
) {
    val context = LocalContext.current
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .height(108.dp),
        colors = CardDefaults.defaultColors(color = Color(0xFFFFF3CD)),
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
                tint = Color(0xFFE0A100),
                modifier = Modifier
                    .size(108.dp)
                    .align(Alignment.BottomEnd)
                    .offset(x = 50.dp, y = 44.dp),
            )

            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = stringResource(R.string.home_update_warning_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = Color(0xFF7A5A00),
                )
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = stringResource(
                        R.string.home_update_warning_desc,
                        currentHash,
                        latestHash,
                    ),
                    style = MiuixTheme.textStyles.body2,
                    color = Color(0xFF8A6B00),
                )
            }
        }
    }
}
