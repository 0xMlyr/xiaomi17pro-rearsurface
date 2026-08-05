package top.mlyr.rearsurface.presentation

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

    fun getCurrentPage(): ServicePage? = currentPage

    /**
     * 当前激活 ServicePage 的 id。
     *
     * 业务保留：供页面轮换/路由定位使用（对应旧版 `cyclePage()` 在
     * `PAGE_IDS` 数组中按当前 id 计算下一页的语义），也是"避免重复 switch 到
     * 同一 id 页面"的定位查询。后续业务 servicepage 接入切换机制时需要，故保留。
     */
    fun getCurrentId(): String? = currentPage?.id

    fun clear() {
        currentPage?.onDetach()
        container.removeAllViews()
        currentPage = null
    }
}
