package top.mlyr.rearsurface.service.servicepage

import android.content.Context
import android.view.Display
import android.view.View
import top.mlyr.rearsurface.presentation.ServicePage
import top.mlyr.rearsurface.wallpaper.WallpaperPack
import top.mlyr.rearsurface.wallpaper.WallpaperRenderer
import top.mlyr.rearsurface.wallpaper.WallpaperRendererFactory

/**
 * The rear display's home page: renders whatever wallpaper pack is currently
 * selected. Changing wallpaper == changing the pack, so "desktop" and
 * "wallpaper" are the same concept — this class only dispatches to the pack's
 * renderer (image / video / functional) and forwards the lifecycle.
 */
class DesktopPage(private val pack: WallpaperPack) : ServicePage("desktop") {

    private var renderer: WallpaperRenderer? = null

    override fun createView(context: Context, display: Display): View {
        val r = WallpaperRendererFactory.create(pack)
        renderer = r
        return r.createView(context, display)
    }

    override fun onDetach() {
        renderer?.onDetach()
        renderer = null
    }

    override fun onDisplayStateChanged(on: Boolean) {
        renderer?.onDisplayStateChanged(on)
    }
}
