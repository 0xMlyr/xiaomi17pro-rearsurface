package top.mlyr.rearsurface.service.servicepage

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import top.mlyr.rearsurface.presentation.ServicePage

/**
 * Business-occupy page showing the mirrored QR code on a plain white page,
 * centered and shifted right ([OFFSET_X_PX]) so it clears the rear camera
 * obstruction zone. Visual layout is fully normalized:
 *
 *   - The CODE is always displayed at the same fixed size ([codeBoxPx]); the
 *     crop's baked 4-module quiet zone is stripped and the ISO/IEC 18004 quiet
 *     zone is instead provided by the surrounding white page — so code size and
 *     layout are pixel-identical across every version (only module density
 *     differs, which is inherent to a QR). The white page margin around the
 *     code is always well beyond the 4-module quiet-zone requirement.
 *
 * The image is pushed by the QR pipeline (system_server full-res crop) at 1fps
 * via [updateQrImage]; the state machine only controls show/hide through the
 * BUSINESS_SERVICE modal. A missing/unknown version (modules <= 0) falls back
 * to the legacy fixed-box FIT_CENTER of the full crop.
 */
class QRCodePage : ServicePage("qr") {

    private var imageView: ImageView? = null
    private var latestBitmap: Bitmap? = null
    private var codeBitmap: Bitmap? = null
    private var latestModules = 0
    private var codeBoxPx = 0
    private var fallbackBoxPx = 0

    companion object {
        private const val BORDER_PX = 3
        private const val QUIET_MODULES = 4        // ISO quiet zone baked into the crop
        private const val MIN_QR_MODULES = 21      // smallest QR version (ISO floor is binding here)
        private const val QUIET_SAFETY_PX = 2      // guard against the integer floor under-shooting ISO
        private const val FALLBACK_FRACTION = 0.75f
        private const val OFFSET_X_PX = 130        // shift the QR right to clear the rear camera (~46dp @ 450dpi)
    }

    override fun createView(context: Context, display: Display): View {
        val size = android.graphics.Point()
        display.getRealSize(size)
        val fullSize = minOf(size.x, size.y)
        computeLayout(fullSize)

        return FrameLayout(context).apply {
            setBackgroundColor(Color.WHITE)
            imageView = ImageView(context).also { iv ->
                iv.setBackgroundColor(Color.WHITE)
                iv.scaleType = ImageView.ScaleType.FIT_CENTER
                val lp = FrameLayout.LayoutParams(computeBox(latestModules), computeBox(latestModules))
                lp.gravity = Gravity.CENTER
                // Shift the QR right so it clears the rear camera obstruction
                // zone. Pure px (no dp conversion); tune OFFSET_X_PX.
                iv.translationX = OFFSET_X_PX.toFloat()
                addView(iv, lp)
                val cached = latestBitmap
                if (cached != null) {
                    val code = displayCode(cached, latestModules)
                    codeBitmap = code
                    iv.setImageBitmap(code)
                }
            }
        }
    }

    /**
     * Fixed display geometry. The ISO white margin W must satisfy
     *   W >= 4 modules = 4 * codeBox/N  with  codeBox = frameInner - 2W
     *   =>  W >= 4 * frameInner / (N + 8)
     * which is most binding for the smallest version. Compute once.
     */
    private fun computeLayout(fullSize: Int) {
        val frameInner = (fullSize - 2 * BORDER_PX).coerceAtLeast(200)
        val w = ((4f * frameInner) / (MIN_QR_MODULES + 2 * QUIET_MODULES) + QUIET_SAFETY_PX).toInt()
        codeBoxPx = (frameInner - 2 * w).coerceAtLeast(120)
        fallbackBoxPx = (fullSize * FALLBACK_FRACTION).toInt().coerceAtLeast(200)
    }

    /** Code display box: fixed for known N; legacy fixed box otherwise. */
    private fun computeBox(modules: Int): Int {
        return if (modules > 0) codeBoxPx else fallbackBoxPx
    }

    /**
     * Strips the crop's quiet zone so only the code is shown inside [codeBoxPx];
     * the ISO quiet zone comes from the white page margin instead. Decoded
     * bitmaps are immutable, so createBitmap copies — the source can be recycled.
     */
    private fun displayCode(src: Bitmap?, modules: Int): Bitmap? {
        if (src == null || modules <= 0) return src
        val total = modules + 2 * QUIET_MODULES
        if (total <= 0) return src
        val frac = modules.toFloat() / total
        val w = src.width
        val h = src.height
        if (w <= 0 || h <= 0) return src
        val sx = (w * (1f - frac) / 2f).toInt().coerceAtLeast(0)
        val sy = (h * (1f - frac) / 2f).toInt().coerceAtLeast(0)
        val sw = (w * frac).toInt().coerceIn(1, w - sx)
        val sh = (h * frac).toInt().coerceIn(1, h - sy)
        return try {
            Bitmap.createBitmap(src, sx, sy, sw, sh)
        } catch (_: Throwable) {
            src
        }
    }

    /** Updates the QR image (main thread). Recycles the previous frames. */
    fun updateQrImage(bmp: Bitmap?, modules: Int) {
        var oldFull = latestBitmap
        val oldCode = codeBitmap
        latestBitmap = bmp
        latestModules = modules

        val box = computeBox(modules)
        val codeBmp = displayCode(bmp, modules)
        codeBitmap = codeBmp
        // Preserve the CENTER gravity — a fresh LayoutParams default is NO_GRAVITY
        // and would drop the code into the top-left corner of the quiet zone.
        imageView?.layoutParams = FrameLayout.LayoutParams(box, box).apply {
            gravity = Gravity.CENTER
        }
        imageView?.setImageBitmap(codeBmp)

        if (oldCode != null && oldCode !== codeBmp) {
            oldCode.recycle()
            if (oldFull === oldCode) oldFull = null   // avoid double recycle
        }
        if (oldFull != null && oldFull !== bmp && oldFull !== codeBmp) {
            oldFull.recycle()
        }
    }

    override fun onDetach() {
        imageView?.setImageDrawable(null)
        imageView = null
        val cb = codeBitmap
        codeBitmap = null
        if (cb != null && cb !== latestBitmap) cb.recycle()
    }
}
