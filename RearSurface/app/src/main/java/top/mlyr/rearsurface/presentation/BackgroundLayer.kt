package top.mlyr.rearsurface.presentation

import android.content.Context
import android.graphics.Color
import android.widget.FrameLayout

/**
 * Permanent bottom-most layer behind all content.
 * Always present, always black, never interactive.
 */
fun createBackgroundLayer(context: Context): FrameLayout {
    return FrameLayout(context).apply {
        setBackgroundColor(Color.BLACK)
        isClickable = false
        isFocusable = false
        isFocusableInTouchMode = false
        importantForAccessibility = android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
}
