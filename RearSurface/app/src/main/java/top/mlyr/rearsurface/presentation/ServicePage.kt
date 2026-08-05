package top.mlyr.rearsurface.presentation

import android.content.Context
import android.view.Display
import android.view.View

abstract class ServicePage(val id: String) {
    abstract fun createView(context: Context, display: Display): View
    open fun onAttach(context: Context, display: Display, initialScreenOn: Boolean) {}
    open fun onDetach() {}
    open fun onDisplayStateChanged(on: Boolean) {}
}
