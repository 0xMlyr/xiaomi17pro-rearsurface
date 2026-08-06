package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.view.View
import java.io.File

/**
 * Renders a wallpaper image through the pack's transform (fit + scale +
 * rotation + translate) over the fill color. Used by both the runtime back
 * screen renderer and the editor preview, so the editor is WYSIWYG with the
 * actual wallpaper — the transform parameters are the single source of truth.
 */
class WallpaperImageView(context: Context) : View(context) {

    var bitmap: Bitmap? = null
        set(value) {
            field = value
            invalidate()
        }
    var fillColor: Int = 0xFF000000.toInt()
        set(value) {
            field = value
            invalidate()
        }
    var fit: FitMode = FitMode.COVER
        set(value) {
            field = value
            invalidate()
        }
    var scale: Float = 1f
        set(value) {
            field = value
            invalidate()
        }
    var rotationDeg: Float = 0f
        set(value) {
            field = value
            invalidate()
        }
    var tx: Float = 0f
        set(value) {
            field = value
            invalidate()
        }
    var ty: Float = 0f
        set(value) {
            field = value
            invalidate()
        }

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)

    override fun onDraw(canvas: Canvas) {
        canvas.drawColor(fillColor)
        val b = bitmap ?: return
        if (width <= 0 || height <= 0) return
        val matrix = Matrix().apply {
            setValues(
                TransformMath.fitAndCompute(
                    b.width.toFloat(), b.height.toFloat(),
                    width.toFloat(), height.toFloat(),
                    fit, scale, rotationDeg, tx, ty
                )
            )
        }
        canvas.drawBitmap(b, matrix, paint)
    }

    companion object {
        /** Decodes with inSampleSize so the largest decoded dimension <= maxDim. */
        fun decodeSampled(file: File, maxDim: Int): Bitmap? {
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
                BitmapFactory.decodeFile(
                    file.path,
                    BitmapFactory.Options().apply { inSampleSize = sample }
                )
            } catch (_: Throwable) {
                null
            }
        }
    }
}
