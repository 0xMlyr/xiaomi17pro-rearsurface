package top.mlyr.rearsurface.service.servicepage

import android.content.Context
import android.view.Display
import android.view.View
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import top.mlyr.rearsurface.AppProperties
import top.mlyr.rearsurface.R
import top.mlyr.rearsurface.SubScreenService
import top.mlyr.rearsurface.presentation.ServicePage
import top.mlyr.rearsurface.utils.effect.BgEffectBackground
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurBlendMode
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.isRuntimeShaderSupported
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.shapes.SmoothRoundedCornerShape

/**
 * Startup splash: full-screen branded page shown once after the service starts
 * (also on keeper pull-up). Plays a fixed 5s sequence — overall fade-in,
 * continuous flowing-light background, then overall fade-out — and finally
 * self-transitions to the desktop page via the state machine's ServiceRequest.
 *
 * Layout is deliberately dark/OLED-first: black base, the AGSL flowing-light
 * shader (with graceful non-GPU fallback), the logo mask with the About-style
 * backdrop blur, the app name and the full version string.
 */
class LaunchPage : ServicePage("launch") {

    override fun createView(context: Context, display: Display): View {
        return ComposeView(context).apply {
            setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
            setContent { LaunchSplash() }
        }
    }

    override fun onDetach() {}
}

/** Dark flowing-light blend colors for the logo, mirroring the About page. */
private val launchLogoBlendColors = listOf(
    BlendColorEntry(Color(0xE6A1A1A1), BlurBlendMode.ColorDodge),
    BlendColorEntry(Color(0x4DE6E6E6), BlurBlendMode.LinearLight),
    BlendColorEntry(Color(0xFF1AF500), BlurBlendMode.Lab),
)

@Composable
private fun LaunchSplash() {
    val shaderOk = remember { isRuntimeShaderSupported() }
    val backdrop = rememberLayerBackdrop()
    val bgAlpha = remember { Animatable(0f) }
    val contentAlpha = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        // Timeline (5000ms total):
        //   0→600ms   background flows in
        //   600→1000ms content (logo + name) fades in
        //   1000→3600ms hold, background keeps flowing
        //   3600→4300ms content fades out
        //   4300→5000ms background fades out to black
        bgAlpha.animateTo(1f, tween(600, easing = LinearOutSlowInEasing))
        contentAlpha.animateTo(1f, tween(400, easing = LinearOutSlowInEasing))
        delay(2600)
        contentAlpha.animateTo(0f, tween(700, easing = FastOutLinearInEasing))
        bgAlpha.animateTo(0f, tween(700, easing = FastOutLinearInEasing))
        // Page fully detached here (composition disposed) if the user already
        // dismissed it — the pending switch dies with the composition.
        // End of the facade phase: restore the auto-brightness toggle captured
        // before playback, then hand over to the desktop page.
        SubScreenService.onLaunchFinished()
        SubScreenService.requestServiceOn(DesktopPage())
    }

    BgEffectBackground(
        dynamicBackground = true,
        modifier = Modifier.fillMaxSize(),
        bgModifier = Modifier.layerBackdrop(backdrop),
        backgroundColor = Color.Black,
        isDarkTheme = true,
        isFullSize = true,
        alpha = { bgAlpha.value },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .offset(x = 40.dp)
                .graphicsLayer {
                    val t = contentAlpha.value
                    alpha = t
                    val s = 0.96f + 0.04f * t
                    scaleX = s
                    scaleY = s
                },
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_logo_mask),
                contentDescription = null,
                modifier = Modifier
                    .size(62.dp)
                    .then(
                        if (shaderOk) {
                            Modifier.textureBlur(
                                backdrop = backdrop,
                                shape = SmoothRoundedCornerShape(24.dp),
                                blurRadius = 80f,
                                colors = BlurColors(blendColors = launchLogoBlendColors),
                                contentBlendMode = BlendMode.DstIn,
                                enabled = true,
                            )
                        } else {
                            Modifier
                        }
                    ),
            )
            Spacer(Modifier.height(5.dp))
            Text(
                text = stringResource(R.string.app_name),
                color = Color.White,
                fontWeight = FontWeight.Bold,
                fontSize = 20.sp,
                modifier = Modifier.then(
                    if (shaderOk) {
                        Modifier.textureBlur(
                            backdrop = backdrop,
                            shape = SmoothRoundedCornerShape(16.dp),
                            blurRadius = 80f,
                            colors = BlurColors(blendColors = launchLogoBlendColors),
                            contentBlendMode = BlendMode.DstIn,
                            enabled = true,
                        )
                    } else {
                        Modifier
                    }
                ),
            )
            Spacer(Modifier.height(3.dp))
            Text(
                text = AppProperties.fullVersion,
                color = Color.White.copy(alpha = 0.6f),
                fontSize = 9.sp,
                textAlign = TextAlign.Center,
            )
        }
    }
}
