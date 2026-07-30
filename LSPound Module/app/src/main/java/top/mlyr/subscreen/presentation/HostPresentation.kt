package top.mlyr.subscreen.presentation

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import android.widget.FrameLayout

class HostPresentation(private val ctx: Context, private val rearDisplay: Display) :
    Presentation(ctx, rearDisplay) {

    lateinit var pageManager: PageManager

    var isScreenOn = false
        private set

    private lateinit var dm: DisplayManager

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val container = FrameLayout(ctx)
        setContentView(container)
        pageManager = PageManager(container)

        window?.run {
            val wlp = attributes ?: WindowManager.LayoutParams()
            wlp.width = WindowManager.LayoutParams.MATCH_PARENT
            wlp.height = WindowManager.LayoutParams.MATCH_PARENT
            wlp.flags = wlp.flags or WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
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

    fun setupAndShow(page: Page) {
        show()
        pageManager.register(page)
        pageManager.switchTo(page.id, rearDisplay, isScreenOn)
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
                pageManager.getCurrentPage()?.onDisplayStateChanged(nowOn)
            }
        }
    }

    override fun dismiss() {
        pageManager.getCurrentPage()?.onDetach()
        dm.unregisterDisplayListener(displayListener)
        super.dismiss()
    }
}
