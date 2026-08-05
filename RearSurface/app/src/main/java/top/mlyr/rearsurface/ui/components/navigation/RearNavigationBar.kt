package top.mlyr.rearsurface.ui.components.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.Backdrop
import top.mlyr.rearsurface.ui.config.ModuleNavigationBarMode
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme

private const val HOME_ROUTE = "home"
private const val CONFIG_ROUTE = "config"
private const val ABOUT_ROUTE = "about"

@Immutable
private data class NavigationDestination(
    val route: String,
    val label: String,
    val icon: ImageVector,
)

@Composable
fun RearNavigationBar(
    modifier: Modifier = Modifier,
    currentScreen: String,
    navigationBarMode: ModuleNavigationBarMode,
    backdrop: Backdrop,
    shadowVisibilityProgress: Float = 1f,
    onScreenSelected: (String) -> Unit,
) {
    val homeLabel = "主页"
    val configLabel = "设置"
    val aboutLabel = "关于"

    val items = remember(homeLabel, configLabel, aboutLabel) {
        listOf(
            NavigationDestination(route = HOME_ROUTE, label = homeLabel, icon = Icons.Rounded.Home),
            NavigationDestination(route = CONFIG_ROUTE, label = configLabel, icon = Icons.Rounded.Settings),
            NavigationDestination(route = ABOUT_ROUTE, label = aboutLabel, icon = Icons.Rounded.Info),
        )
    }

    val enableGlass = navigationBarMode == ModuleNavigationBarMode.FLOATING_GLASS
    val selectedIndex = items.indexOfFirst { it.route == currentScreen }.coerceAtLeast(0)

    FloatingBottomBar(
        modifier = modifier
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = {},
            )
            .padding(
                bottom = 12.dp + WindowInsets.navigationBars.asPaddingValues()
                    .calculateBottomPadding()
            ),
        selectedIndex = selectedIndex,
        onSelected = {
            onScreenSelected(items[it].route)
        },
        backdrop = backdrop,
        tabsCount = items.size,
        isBlurEnabled = enableGlass,
        shadowVisibilityProgress = shadowVisibilityProgress,
        selectedOverlayModifier = Modifier,
        renderDuplicateContentLayer = true,
        quickGestureModifier = Modifier,
    ) {
        items.forEachIndexed { index, item ->
            FloatingBottomBarItem(
                onClick = {
                    onScreenSelected(items[index].route)
                },
                modifier = Modifier.defaultMinSize(minWidth = 76.dp),
            ) {
                Icon(
                    imageVector = item.icon,
                    contentDescription = item.label,
                    tint = MiuixTheme.colorScheme.onSurface,
                )
                Text(
                    text = item.label,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = MiuixTheme.colorScheme.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Visible,
                )
            }
        }
    }
}
