package top.mlyr.subscreen.service.overlaypage

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.rive.runtime.kotlin.RiveAnimationView
import top.mlyr.subscreen.presentation.OverlayPage
import top.mlyr.subscreencenter.R
import java.io.File
import java.io.FileWriter

class Charging(private val batteryPct: Int) : OverlayPage("charging") {

    companion object {
        private const val TAG = "ChargingDiag"
    }

    private val handler = Handler(Looper.getMainLooper())
    private var pollRunnable: Runnable? = null
    private var logged = false

    private fun diag(context: Context, msg: String) {
        Log.i(TAG, msg)
        try {
            val dir = context.getExternalFilesDir(null) ?: return
            if (!dir.exists()) dir.mkdirs()
            val f = File(dir, "charging_diag.log")
            FileWriter(f, true).use { it.append(msg).append("\n") }
        } catch (t: Throwable) {
            Log.w(TAG, "file log failed: ${t.message}")
        }
    }

    override fun createView(context: Context, display: Display): View {
        val lp = FrameLayout.LayoutParams(570, 90).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = (10 * context.resources.displayMetrics.density).toInt()
        }

        val view = RiveAnimationView(context).apply {
            setRiveResource(R.raw.charging, autoplay = true)
            layoutParams = lp
        }

        val batteryText = "$batteryPct%"
        var attempts = 0
        val setText = object : Runnable {
            override fun run() {
                val artboard = view.controller?.activeArtboard
                if (artboard != null) {
                    if (!logged) {
                        logged = true
                        diag(context, "=== artboard available ===")
                        diag(context, "batteryPct=$batteryPct")
                        diag(context, "artboard class: ${artboard.javaClass.name}")
                        diag(context, "artboard toString: $artboard")
                        try { diag(context, "artboard getName: ${artboard.name}") } catch (t: Throwable) {
                            diag(context, "artboard getName THREW: ${t.javaClass.simpleName}: ${t.message}")
                        }
                        try {
                            diag(context, "getTextRunValue('battery') = ${view.getTextRunValue("battery")}")
                        } catch (t: Throwable) {
                            diag(context, "getTextRunValue('battery') THREW: ${t.javaClass.simpleName}: ${t.message}")
                        }
                        try {
                            diag(context, "getTextRunValue('status') = ${view.getTextRunValue("status")}")
                        } catch (t: Throwable) {
                            diag(context, "getTextRunValue('status') THREW: ${t.javaClass.simpleName}: ${t.message}")
                        }
                        try {
                            view.setTextRunValue("battery", batteryText)
                            view.setTextRunValue("status", "Charging")
                            diag(context, "setTextRunValue OK, wrote battery=$batteryText status=Charging")
                        } catch (t: Throwable) {
                            diag(context, "setTextRunValue THREW: ${t.javaClass.simpleName}: ${t.message}")
                        }
                    } else {
                        // Still attempt writes every poll tick for later re-entry robustness
                        try {
                            view.setTextRunValue("battery", batteryText)
                            view.setTextRunValue("status", "Charging")
                        } catch (_: Throwable) {}
                    }
                } else if (attempts++ < 100) {
                    handler.postDelayed(this, 50)
                }
            }
        }
        pollRunnable = setText
        handler.post(setText)

        return view
    }

    override fun onDismiss(view: View) {
        pollRunnable?.let { handler.removeCallbacks(it) }
        pollRunnable = null
    }
}
