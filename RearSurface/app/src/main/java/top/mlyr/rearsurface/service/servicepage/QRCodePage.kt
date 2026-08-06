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
 * Business-occupy page showing the mirrored QR code: white background with the
 * code centered. The image is pushed by the QR pipeline (system_server full-res
 * crop) at 1fps via [updateQrImage]; the state machine only controls show/hide
 * through the BUSINESS_SERVICE modal. The latest frame is buffered so a
 * re-attached page still shows a code until the next frame arrives.
 */
class QRCodePage : ServicePage("qr") {

    private var imageView: ImageView? = null
    private var latestBitmap: Bitmap? = null

    override fun createView(context: Context, display: Display): View {
        return FrameLayout(context).apply {
            setBackgroundColor(Color.WHITE)
            imageView = ImageView(context).also { iv ->
                iv.setBackgroundColor(Color.WHITE)
                val lp = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT,
                    FrameLayout.LayoutParams.WRAP_CONTENT
                )
                lp.gravity = Gravity.CENTER
                addView(iv, lp)
                latestBitmap?.let { iv.setImageBitmap(it) }
            }
        }
    }

    /** Updates the QR image (main thread). Recycles the previous frame. */
    fun updateQrImage(bmp: Bitmap?) {
        val old = latestBitmap
        latestBitmap = bmp
        imageView?.setImageBitmap(bmp)
        if (old != null && old !== bmp) old.recycle()
    }

    override fun onDetach() {
        imageView?.setImageDrawable(null)
        imageView = null
    }
}
