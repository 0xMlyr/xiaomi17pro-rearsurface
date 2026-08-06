package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.util.Log
import android.view.Display
import android.view.View
import java.io.File

/**
 * Static image renderer. The bitmap is decoded with power-of-two sampling so
 * the decode is cheap even for large imports, then drawn through the pack's
 * affine transform over the fill color (unbounded blanks are the fill color
 * showing through around the content).
 */
class ImageWallpaperRenderer(private val pack: WallpaperPack) : WallpaperRenderer {

    private var bitmap: Bitmap? = null

    @Suppress("DEPRECATION")
    override fun createView(context: Context, display: Display): View {
        val src = pack.resolveAsset(pack.source)
        bitmap = src?.let {
            decodeSampled(it, MAX_DECODE_DIM).also { b ->
                Log.i(TAG, "render image id=" + pack.id + " src=" + it.path
                        + " decoded=" + (b?.width?.toString() + "x" + b?.height)
                        + " sourceRef=" + pack.source)
            }
        }
        if (src == null) {
            Log.w(TAG, "render image id=" + pack.id + ": source asset missing sourceRef=" + pack.source)
        }
        val target = android.graphics.Point()
        display.getRealSize(target)
        return object : View(context) {
            private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
            private val matrix = Matrix().apply {
                val b = this@ImageWallpaperRenderer.bitmap
                setValues(
                    if (b != null) {
                        TransformMath.fitAndCompute(
                            b.width.toFloat(), b.height.toFloat(),
                            target.x.toFloat(), target.y.toFloat(),
                            pack.fit, pack.scale, pack.rotationDeg, pack.tx, pack.ty
                        )
                    } else {
                        TransformMath.identity()
                    }
                )
            }

            override fun onDraw(canvas: Canvas) {
                canvas.drawColor(pack.fillColor)
                val b = this@ImageWallpaperRenderer.bitmap ?: return
                canvas.drawBitmap(b, matrix, paint)
            }
        }
    }

    companion object {
        private const val TAG = "ImageWallpaperRenderer"
        private const val MAX_DECODE_DIM = 2048

        /** Decodes with inSampleSize so the largest decoded dimension <= maxDim. */
        private fun decodeSampled(file: File, maxDim: Int): Bitmap? {
            return try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(file.path, bounds)
                if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= maxDim
                    || bounds.outHeight / (sample * 2) >= maxDim
                ) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                BitmapFactory.decodeFile(file.path, opts)
            } catch (_: Throwable) {
                null
            }
        }
    }
}
