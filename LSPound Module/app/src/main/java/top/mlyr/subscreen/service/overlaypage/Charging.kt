package top.mlyr.subscreen.service.overlaypage

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.rive.runtime.kotlin.RiveAnimationView
import app.rive.runtime.kotlin.controllers.RiveFileController
import app.rive.runtime.kotlin.core.PlayableInstance
import top.mlyr.subscreen.presentation.OverlayPage
import top.mlyr.subscreencenter.R

class Charging(private val batteryPct: Int) : OverlayPage("charging") {

    private val handler = Handler(Looper.getMainLooper())
    private var listenerRegistered = false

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
        val waitCtrl = object : Runnable {
            override fun run() {
                val ctrl = view.controller
                if (ctrl != null) {
                    registerListener(view, batteryText)
                } else if (attempts++ < 100) {
                    handler.postDelayed(this, 50)
                }
            }
        }
        handler.post(waitCtrl)

        return view
    }

    private fun registerListener(view: RiveAnimationView, batteryText: String) {
        if (listenerRegistered) return
        listenerRegistered = true
        view.registerListener(object : RiveFileController.Listener {
            private var textSet = false

            override fun notifyPlay(playable: PlayableInstance) {
                if (!textSet) {
                    textSet = true
                    setText(view, batteryText)
                }
            }
            override fun notifyAdvance(elapsed: Float) {
                if (!textSet) {
                    textSet = true
                    setText(view, batteryText)
                }
            }

            override fun notifyPause(playable: PlayableInstance) {}
            override fun notifyStop(playable: PlayableInstance) {}
            override fun notifyLoop(playable: PlayableInstance) {}
            override fun notifyStateChanged(inputName: String, value: String) {}
        })
    }

    private fun setText(view: RiveAnimationView, batteryText: String) {
        try {
            view.setTextRunValue("battery", batteryText)
            view.setTextRunValue("status", "充电中")
        } catch (_: Throwable) {}
    }

    override fun onDismiss(view: View) {
        val rv = view as? RiveAnimationView ?: return
        try { rv.stop() } catch (_: Throwable) {}
        try { rv.controller?.release() } catch (_: Throwable) {}
    }
}
