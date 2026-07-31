package top.mlyr.subscreen.presentation

import android.util.Log
import android.view.ViewGroup

class ServicePageManager(private val container: ViewGroup) {

    private val pages = mutableMapOf<String, ServicePage>()
    private var currentId: String? = null

    fun register(page: ServicePage) {
        pages[page.id] = page
    }

    fun switchTo(id: String, display: android.view.Display, initialScreenOn: Boolean = true) {
        if (id == currentId) return
        val newPage = pages[id] ?: return

        val oldPage = currentId?.let { pages[it] }
        oldPage?.onDetach()

        container.removeAllViews()

        val view = newPage.createView(container.context, display)
        container.addView(view)

        newPage.onAttach(container.context, display, initialScreenOn)
        currentId = id
        Log.d("PageManager", "switched to: $id")
    }

    fun getCurrentId(): String? = currentId

    fun getCurrentPage(): ServicePage? = currentId?.let { pages[it] }
}
