package top.mlyr.subscreen.presentation

import android.util.Log
import android.view.ViewGroup
import android.widget.FrameLayout

class ServicePageManager(private val container: ViewGroup) {

    private val pages = mutableMapOf<String, ServicePage>()
    private var currentPage: ServicePage? = null

    fun register(page: ServicePage) {
        pages[page.id] = page
    }

    fun switchTo(id: String, display: android.view.Display, initialScreenOn: Boolean = true) {
        val newPage = pages[id] ?: return
        // Short-circuit only when the SAME instance is already active. A re-registered
        // page with the same id is a different instance: it must tear down the old one
        // (onDetach) and attach the new one, or the old page leaks its resources while
        // clear() would detach the never-attached replacement.
        if (newPage === currentPage) return

        currentPage?.onDetach()

        container.removeAllViews()

        val view = newPage.createView(container.context, display)
        container.addView(view, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        newPage.onAttach(container.context, display, initialScreenOn)
        currentPage = newPage
        Log.d("PageManager", "switched to: $id")
    }

    fun getCurrentId(): String? = currentPage?.id

    fun getCurrentPage(): ServicePage? = currentPage

    fun clear() {
        currentPage?.onDetach()
        container.removeAllViews()
        currentPage = null
    }
}
