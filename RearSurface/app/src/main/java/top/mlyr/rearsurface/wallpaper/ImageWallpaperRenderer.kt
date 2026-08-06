package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.util.Log
import android.view.Display
import android.view.View

/**
 * Static image renderer: delegates to [WallpaperImageView], the same view the
 * editor preview uses, so what you edit is exactly what the back screen shows.
 */
class ImageWallpaperRenderer(private val pack: WallpaperPack) : WallpaperRenderer {

    override fun createView(context: Context, display: Display): View {
        val src = pack.resolveAsset(pack.source)
        if (src == null) {
            Log.w(TAG, "render image id=" + pack.id + ": source asset missing sourceRef=" + pack.source)
        }
        return WallpaperImageView(context).apply {
            bitmap = src?.let { WallpaperImageView.decodeSampled(it, MAX_DECODE_DIM) }
            fillColor = pack.fillColor
            fit = pack.fit
            scale = pack.scale
            rotationDeg = pack.rotationDeg
            tx = pack.tx
            ty = pack.ty
        }
    }

    companion object {
        private const val TAG = "ImageWallpaperRenderer"
        private const val MAX_DECODE_DIM = 2048
    }
}
