package top.mlyr.rearsurface.presentation

import android.content.Context
import android.view.Display
import android.view.View

abstract class OverlayPage(val id: String) {
    abstract fun createView(context: Context, display: Display): View
    open fun onShow(view: View) {}
    open fun onDismiss(view: View) {}
}
