package top.mlyr.rearsurface.ui.config

object ConfigKeys {
    const val MODULE_THEME_MODE = "module_theme_mode"
    const val MODULE_NAVIGATION_BAR_MODE = "module_navigation_bar_mode"
    const val MODULE_FAVORITE_CONFIG_NODES = "module_favorite_config_nodes"
}

enum class ModuleNavigationBarMode(val value: Int, val title: String) {
    FLOATING(0, "悬浮"),
    FLOATING_GLASS(1, "悬浮玻璃"),
    ;

    companion object {
        val default = FLOATING
        fun fromValue(value: Int): ModuleNavigationBarMode {
            return entries.firstOrNull { it.value == value } ?: default
        }
    }
}
