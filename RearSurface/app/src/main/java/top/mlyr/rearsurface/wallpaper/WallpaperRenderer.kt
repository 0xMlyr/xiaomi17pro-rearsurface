package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.view.Display
import android.view.View

/**
 * Renders a wallpaper pack's content into a View hosted by the HostPresentation
 * service layer. The renderer owns its lifecycle: [onDetach] must release any
 * native resources (video player, bitmaps held for long), and
 * [onDisplayStateChanged] lets media wallpapers pause when the rear display
 * goes off.
 */
interface WallpaperRenderer {
    fun createView(context: Context, display: Display): View

    fun onDetach() {}

    fun onDisplayStateChanged(on: Boolean) {}
}

/** Builds the renderer matching a pack's type (with functional dispatch). */
object WallpaperRendererFactory {
    fun create(pack: WallpaperPack): WallpaperRenderer {
        if (pack.type == WallpaperType.FUNCTIONAL) {
            FunctionalWallpaperRegistry.create(pack)?.let { return it }
        }
        return when (pack.type) {
            WallpaperType.VIDEO -> VideoWallpaperRenderer(pack)
            else -> ImageWallpaperRenderer(pack)
        }
    }
}
