package top.mlyr.rearsurface.presentation

import android.content.Context
import android.view.View
import android.widget.FrameLayout

class OverlayPageManager(private val container: FrameLayout) {

    private val overlays = LinkedHashMap<String, Entry>()

    private class Entry(val page: OverlayPage, val view: View)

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

    /**
     * 批量拆除当前所有 overlay。
     *
     * 业务保留：OverlayPage 设计为可 0..N 共存（LinkedHashMap 管理），本接口服务于
     * 需要一次清空全部叠加层（如状态机强制收束、模式切换、页面级全清）的场景。
     * 当前状态机仅用单一 `pendingOverlay`，但后续业务页面（多通知/多卡片叠加）落地后
     * 将需要按批拆除，故保留。
     */
    fun dismissAll() {
        overlays.keys.toList().forEach { dismiss(it) }
    }

    /**
     * 查询指定 id 的 overlay 当前是否在场。
     *
     * 业务保留：供转移决策/幂等保护探测"某 overlay 是否仍显示"（对应旧版
     * `overlayActive` 语义）。当前状态机以 `pendingOverlay != null` 自判，
     * 多 overlay 叠加场景落地后需按 id 精确探测，故保留。
     */
    fun isShowing(id: String) = id in overlays

    fun isEmpty() = overlays.isEmpty()
}
