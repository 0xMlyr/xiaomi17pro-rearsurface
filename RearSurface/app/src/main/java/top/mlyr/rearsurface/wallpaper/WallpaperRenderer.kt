package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.view.Display
import android.view.View

/** Value kind of a functional renderer parameter. */
enum class ParamType {
    STRING,
    NUMBER,
    BOOLEAN,
    COLOR,
}

/**
 * Declarative description of one configurable parameter of a functional
 * renderer. The generic config form builds controls from these, and the pack's
 * `params` JSON is the instantiated values. Renderers expose their schemas via
 * [FunctionalWallpaperRegistry.schema].
 */
data class ParamSchema(
    val key: String,
    /** String resource id of the human-readable label (Chinese via strings.xml). */
    val labelRes: Int,
    val type: ParamType,
    /** Fallback value used when the pack's params omit this key. */
    val default: Any,
    /** Range for NUMBER params. */
    val min: Float = 0f,
    val max: Float = 100f,
)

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
