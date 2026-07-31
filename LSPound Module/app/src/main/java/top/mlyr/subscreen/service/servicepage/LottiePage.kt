package top.mlyr.subscreen.service.servicepage

import android.content.Context
import android.graphics.Color
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.RenderMode
import top.mlyr.subscreen.presentation.ServicePage

class LottiePage : ServicePage("lottie") {

    companion object {
        val FILES = arrayOf(
            "face_scan_fail.json",
            "face_scan_open.json",
            "face_scan_success.json",
            "gesture_assistant_active.json",
            "gesture_click.json",
            "gesture_double_click.json",
            "guide_assistant_deactivate.json",
            "guide_assistant_switch.json",
            "guide_camera_animation.json",
            "guide_done.json",
            "guide_left_tail.json",
            "guide_long_press.json",
            "guide_main_panel_animation.json",
            "guide_screen_on_off_animation.json",
            "guide_smart_assistant_animation.json",
            "guide_swipe_left.json",
            "guide_swipe_right.json",
        )
    }

    private var lottieView: LottieAnimationView? = null
    private var labelView: TextView? = null
    private var index = 0
    private var container: FrameLayout? = null

    override fun createView(context: Context, display: Display): View {
        val cutoutLeft = display.cutout?.safeInsetLeft ?: 0
        container = FrameLayout(context).apply {
            setBackgroundColor(Color.BLACK)
            val pad = (16 * context.resources.displayMetrics.density).toInt()
            setPadding(pad + cutoutLeft, pad, pad, pad)
        }

        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
        }
        container!!.addView(inner, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        lottieView = LottieAnimationView(context).apply {
            setAnimation("lottie/${FILES[0]}")
            renderMode = RenderMode.AUTOMATIC
            repeatCount = Int.MAX_VALUE
            playAnimation()
            layoutParams = LinearLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, 0, 1.0f)
        }
        inner.addView(lottieView)

        labelView = TextView(context).apply {
            text = "[1/17] ${FILES[0]}"
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 11f
            gravity = Gravity.CENTER
            setPadding(0, dpToPx(context, 8), 0, 0)
        }
        inner.addView(labelView, LinearLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))

        container!!.setOnClickListener {
            index = (index + 1) % FILES.size
            showCurrent()
        }

        return container!!
    }

    private fun showCurrent() {
        val file = "lottie/${FILES[index]}"
        lottieView?.apply {
            cancelAnimation()
            setAnimation(file)
            repeatCount = Int.MAX_VALUE
            playAnimation()
        }
        labelView?.text = "[${index + 1}/${FILES.size}] ${FILES[index]}"
    }

    override fun onDetach() {
        lottieView?.cancelAnimation()
        lottieView = null
        labelView = null
        container = null
    }

    private fun dpToPx(ctx: Context, dp: Int) = (dp * ctx.resources.displayMetrics.density).toInt()
}
