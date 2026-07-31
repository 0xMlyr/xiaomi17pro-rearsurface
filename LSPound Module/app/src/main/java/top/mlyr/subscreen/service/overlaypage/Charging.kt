package top.mlyr.subscreen.service.overlaypage

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.rive.runtime.kotlin.RiveAnimationView
import top.mlyr.subscreen.presentation.OverlayPage
import top.mlyr.subscreencenter.R

class Charging(private val batteryPct: Int) : OverlayPage("charging") {

    override fun createView(context: Context, display: Display): View {
        val lp = FrameLayout.LayoutParams(570, 90).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = (10 * context.resources.displayMetrics.density).toInt()
        }

        val view = RiveAnimationView(context).apply {
            setRiveResource(R.raw.charging, autoplay = true)
            layoutParams = lp
        }

        // The Rive file loads asynchronously; setTextRunValue is a no-op until
        // the artboard is available, so poll for it before writing the value.
        val batteryText = "$batteryPct%"
        val handler = Handler(Looper.getMainLooper())
        var attempts = 0
        val setText = object : Runnable {
            override fun run() {
                if (view.controller?.activeArtboard != null) {
                    try {
                        view.setTextRunValue("battery", batteryText)
                        view.setTextRunValue("status", "Charging")
                    } catch (_: Throwable) {}
                } else if (attempts++ < 100) {
                    handler.postDelayed(this, 50)
                }
            }
        }
        handler.post(setText)

        return view
    }
}
