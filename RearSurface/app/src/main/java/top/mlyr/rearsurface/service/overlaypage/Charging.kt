package top.mlyr.rearsurface.service.overlaypage

import android.content.Context
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import app.rive.runtime.kotlin.RiveAnimationView
import app.rive.runtime.kotlin.controllers.RiveFileController
import app.rive.runtime.kotlin.core.PlayableInstance
import top.mlyr.rearsurface.presentation.OverlayPage
import top.mlyr.rearsurface.R

class Charging(private val batteryPct: Int) : OverlayPage("charging") {

    private var listener: RiveFileController.Listener? = null

    override fun createView(context: Context, display: Display): View {
        val lp = FrameLayout.LayoutParams(570, 90).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = (10 * context.resources.displayMetrics.density).toInt()
        }

        val view: RiveAnimationView
        try {
            // setRiveResource on a raw resource loads synchronously: on return the
            // controller already has its file + active artboard set up, so the text
            // listener can be registered right away — no polling for readiness needed.
            view = RiveAnimationView(context).apply {
                setRiveResource(R.raw.charging, autoplay = true)
                layoutParams = lp
            }
        } catch (_: Throwable) {
            // A Rive load failure must never crash the service: createView runs on
            // the main thread and the kernel keeper would restart the process only
            // to crash again — an endless loop. Fall back to a plain empty frame.
            return FrameLayout(context).apply { layoutParams = lp }
        }

        val batteryText = "$batteryPct%"
        var textSet = false
        val l = object : RiveFileController.Listener {
            private fun setOnce() {
                if (textSet) return
                textSet = true
                try {
                    view.setTextRunValue("battery", batteryText)
                    view.setTextRunValue("status", "充电中")
                } catch (_: Throwable) {
                    textSet = false
                }
            }

            override fun notifyPlay(animation: PlayableInstance) = setOnce()
            override fun notifyAdvance(elapsed: Float) = setOnce()
            override fun notifyPause(animation: PlayableInstance) {}
            override fun notifyStop(animation: PlayableInstance) {}
            override fun notifyLoop(animation: PlayableInstance) {}
            override fun notifyStateChanged(stateMachineName: String, stateName: String) {}
        }
        try { view.registerListener(l) } catch (_: Throwable) {}
        listener = l

        return view
    }

    override fun onDismiss(view: View) {
        val rv = view as? RiveAnimationView ?: return
        try { rv.stop() } catch (_: Throwable) {}
        listener?.let {
            try { rv.unregisterListener(it) } catch (_: Throwable) {}
        }
        listener = null
        // No manual controller.release() here: it would race Rive's own
        // reference counting (renderer holds +1 while the view is still
        // attached, so a release inside onDismiss could trip its
        // `require(!isActive)` guard). Rive's RiveViewLifecycleObserver
        // (on Presentation DESTROYED) and renderer dispose own the lifecycle.
    }
}
