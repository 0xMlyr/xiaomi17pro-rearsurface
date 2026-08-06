package top.mlyr.rearsurface.presentation

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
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

    var onDisplayOffCallback: Runnable? = null

    private lateinit var dm: DisplayManager
    private lateinit var gestureLayer: FrameLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        savedStateController.performRestore(savedInstanceState)
        lifecycleRegistry.currentState = Lifecycle.State.CREATED

        window?.setBackgroundDrawable(ColorDrawable(Color.BLACK))

        val root = FrameLayout(ctx)
        root.setViewTreeLifecycleOwner(this)
        root.setViewTreeSavedStateRegistryOwner(this)

        root.addView(createBackgroundLayer(ctx), FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        setContentView(root)

        val appLayer = FrameLayout(ctx)
        root.addView(appLayer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        servicePageManager = ServicePageManager(appLayer)

        gestureLayer = FrameLayout(ctx).apply {
            visibility = View.GONE
            setBackgroundColor(Color.BLACK)
        }
        root.addView(gestureLayer, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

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

    fun setup() {
        show()
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
    }

    fun createAndShowServicePage(page: ServicePage) {
        if (!this::servicePageManager.isInitialized) return
        servicePageManager.register(page)
        servicePageManager.switchTo(page.id, rearDisplay, isScreenOn)
        if (isScreenOn) {
            lifecycleRegistry.currentState = Lifecycle.State.RESUMED
        }
    }

    fun removeServicePage() {
        if (!this::servicePageManager.isInitialized) return
        servicePageManager.clear()
        lifecycleRegistry.currentState = Lifecycle.State.STARTED
    }

    fun showOverlayPage(page: OverlayPage) {
        if (!this::overlayPageManager.isInitialized) return
        overlayPageManager.show(page, ctx, rearDisplay)
    }

    fun dismissOverlayPage(id: String) {
        if (!this::overlayPageManager.isInitialized) return
        overlayPageManager.dismiss(id)
    }

    fun showGestureLayer() {
        // Pure black full screen: the gesture layer is intentionally invisible
        // (visual equivalent of OFF) — only the digitizer stays active.
        gestureLayer.visibility = View.VISIBLE
    }

    fun dismissGestureLayer() {
        gestureLayer.removeAllViews()
        gestureLayer.visibility = View.GONE
    }

    /** User's explicit keep-awake preference (persisted across restarts). */
    private var userKeepAwake = false

    /** State-machine keep-awake demand (gesture family). */
    private var stateKeepAwake = false

    /**
     * User-controlled keep-awake (UI switch). Independent of the state
     * machine's own demand — never clobbered by gesture-state transitions.
     */
    fun setUserKeepAwake(on: Boolean) {
        if (userKeepAwake == on) return
        userKeepAwake = on
        applyKeepAwakeFlag()
    }

    /**
     * State-machine keep-awake demand (FLAG_KEEP_SCREEN_ON while in the
     * gesture family). Combined with the user setting via OR — leaving a
     * gesture state only releases the state-machine demand, never the
     * user's explicit setting.
     */
    fun setStateKeepAwake(on: Boolean) {
        if (stateKeepAwake == on) return
        stateKeepAwake = on
        applyKeepAwakeFlag()
    }

    private fun applyKeepAwakeFlag() {
        val w = window ?: return
        if (userKeepAwake || stateKeepAwake) {
            w.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        } else {
            w.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
    }

    fun getRearDisplay(): Display = rearDisplay

    /** Currently attached service page (null when none), for occupy-restore. */
    fun getCurrentServicePage(): ServicePage? =
        if (this::servicePageManager.isInitialized) servicePageManager.getCurrentPage() else null

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            if (id != rearDisplay.displayId) return
            val nowOn = rearDisplay.state == Display.STATE_ON
            if (nowOn != isScreenOn) {
                isScreenOn = nowOn
                if (nowOn) {
                    lifecycleRegistry.currentState = Lifecycle.State.RESUMED
                } else {
                    lifecycleRegistry.currentState = Lifecycle.State.STARTED
                    onDisplayOffCallback?.run()
                }
                servicePageManager.getCurrentPage()?.onDisplayStateChanged(nowOn)
            }
        }
    }

    private var dismissed = false

    override fun dismiss() {
        if (dismissed) return
        dismissed = true
        // onCreate may not have completed (e.g. show() failed); guard the
        // lateinit fields and make dismiss idempotent so onDestroy can never
        // crash on a half-constructed Presentation.
        if (this::servicePageManager.isInitialized) {
            servicePageManager.getCurrentPage()?.onDetach()
        }
        if (this::dm.isInitialized) {
            try { dm.unregisterDisplayListener(displayListener) } catch (_: Throwable) {}
        }
        try {
            lifecycleRegistry.currentState = Lifecycle.State.DESTROYED
        } catch (_: Throwable) {}
        try { super.dismiss() } catch (_: Throwable) {}
    }
}
