package top.mlyr.subscreen.service.overlaypage

import android.animation.ValueAnimator
import android.content.Context
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.RenderMode
import top.mlyr.subscreen.presentation.OverlayPage

class Charging(batteryPct: Int) : OverlayPage("charging") {

    override fun createView(context: Context, display: Display): View {
        val lp = FrameLayout.LayoutParams(570, 90).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            topMargin = 0
        }

        return LottieAnimationView(context).apply {
            setAnimation("charging_1.json")
            renderMode = RenderMode.AUTOMATIC
            repeatCount = 0
            playAnimation()
            layoutParams = lp
        }
    }
}
