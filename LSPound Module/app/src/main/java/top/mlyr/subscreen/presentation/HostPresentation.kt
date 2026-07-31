package top.mlyr.subscreen.presentation

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.setViewTreeSavedStateRegistryOwner

class HostPresentation(private val ctx: Context, private val rearDisplay: Display) :
    Presentation(ctx, rearDisplay), LifecycleOwner, SavedStateRegistryOwner {

    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)

    override val lifecycle: Lifecycle
        get() = lifecycleRegistry

    override val savedStateRegistry
        get() = savedStateController.savedStateRegistry

    lateinit var servicePageManager: ServicePageManager
    lateinit var overlayPageManager: OverlayPageManager

    var isScreenOn = false
        private set

    private var overlayStandaloneMode = false

    private lateinit var dm: DisplayManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        savedStateController.performRestore(savedInstanceState)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED

        val root = FrameLayout(ctx)
        root.setViewTreeLifecycleOwner(this)
        root.setViewTreeSavedStateRegistryOwner(this)
        setContentView(root)

        val appLayer = FrameLayout(ctx)
        root.addView(appLayer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        servicePageManager = ServicePageManager(appLayer)

        val overlayLayer = FrameLayout(ctx)
        overlayLayer.visibility = View.GONE
        root.addView(overlayLayer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        overlayPageManager = OverlayPageManager(overlayLayer)

        window?.run {
            val wlp = attributes ?: WindowManager.LayoutParams()
            wlp.width = WindowManager.LayoutParams.MATCH_PARENT
            wlp.height = WindowManager.LayoutParams.MATCH_PARENT
            attributes = wlp
        }

        dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        isScreenOn = rearDisplay.state == Display.STATE_ON
        dm.registerDisplayListener(displayListener, null)
    }

    fun setKeepAwake(on: Boolean) {
        val w = window ?: return
        if (on) w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    fun setupAndShow(page: ServicePage) {
        show()
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
        lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        servicePageManager.register(page)
        servicePageManager.switchTo(page.id, rearDisplay, isScreenOn)
    }

    fun enableOverlayStandaloneMode() {
        overlayStandaloneMode = true
        overlayPageManager.setStandaloneMode(true)
    }

    fun disableOverlayStandaloneMode() {
        if (!overlayStandaloneMode) return
        overlayStandaloneMode = false
        overlayPageManager.setStandaloneMode(false)
        if (isScreenOn) {
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
        servicePageManager.getCurrentPage()?.onDisplayStateChanged(isScreenOn)
    }

    fun getRearDisplay(): Display = rearDisplay

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            if (id != rearDisplay.displayId) return
            val nowOn = rearDisplay.state == Display.STATE_ON
            if (nowOn != isScreenOn) {
                isScreenOn = nowOn

                if (overlayStandaloneMode) {
                    if (!nowOn) {
                        // Screen → OFF: the overlay session is done, exit standalone mode
                        overlayStandaloneMode = false
                        overlayPageManager.setStandaloneMode(false)
                        lifecycleRegistry.currentState = Lifecycle.State.STARTED
                        servicePageManager.getCurrentPage()?.onDisplayStateChanged(false)
                    }
                    // Skip ServicePage lifecycle while in standalone mode
                    return
                }

                if (nowOn) {
                    lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                } else {
                    lifecycleRegistry.currentState = Lifecycle.State.STARTED
                }
                servicePageManager.getCurrentPage()?.onDisplayStateChanged(nowOn)
            }
        }
    }

    override fun dismiss() {
        servicePageManager.getCurrentPage()?.onDetach()
        dm.unregisterDisplayListener(displayListener)
        lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        super.dismiss()
    }
}
