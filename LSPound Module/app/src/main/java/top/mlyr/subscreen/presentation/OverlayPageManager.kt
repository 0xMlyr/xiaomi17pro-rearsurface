package top.mlyr.subscreen.presentation

import android.content.Context
import android.graphics.Color
import android.view.View
import android.widget.FrameLayout

class OverlayPageManager(private val container: FrameLayout) {

    private val overlays = LinkedHashMap<String, Entry>()

    private class Entry(val page: OverlayPage, val view: View)

    fun setStandaloneMode(on: Boolean) {
        if (on) {
            container.setBackgroundColor(Color.BLACK)
        } else {
            container.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        }
    }

    fun show(page: OverlayPage, context: Context, display: android.view.Display) {
        dismiss(page.id)

        val view = page.createView(context, display)
        container.addView(view)
        overlays[page.id] = Entry(page, view)
        container.visibility = View.VISIBLE

        page.onShow(view)
    }

    fun dismiss(id: String) {
        val entry = overlays.remove(id) ?: return
        entry.page.onDismiss(entry.view)
        container.removeView(entry.view)
        if (overlays.isEmpty()) container.visibility = View.GONE
    }

    fun dismissAll() {
        overlays.keys.toList().forEach { dismiss(it) }
    }

    fun isShowing(id: String) = id in overlays

    fun isEmpty() = overlays.isEmpty()
}
