package top.mlyr.rearsurface.service.servicepage

import android.content.Context
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.Display
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import top.mlyr.rearsurface.presentation.ServicePage
import java.io.BufferedReader
import java.io.File
import java.io.FileReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 备用系统监控仪表盘（CPU/温度/RAM/Swap/公网 IP）。
 *
 * 业务保留：当前主要 servicepage（DesktopPage）尚未开发完善的页面切换机制，
 * 本页暂不可达（未 register）。待主页面开发完成后，通过
 * ServicePageManager.register + switchTo("dashboard") 接入即可。
 */
class DashboardPage : ServicePage("dashboard") {

    private var timeView: TextView? = null
    private var cpuView: TextView? = null
    private var tempView: TextView? = null
    private var memView: TextView? = null
    private var swapView: TextView? = null
    private var ipView: TextView? = null

    private var mainHandler: Handler? = null
    private var workerThread: HandlerThread? = null
    private var workerHandler: Handler? = null
    private var dm: DisplayManager? = null
    private lateinit var display: Display

    @Volatile private var screenOn = false
    @Volatile private var refreshing = false

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(id: Int) {}
        override fun onDisplayRemoved(id: Int) {}
        override fun onDisplayChanged(id: Int) {
            if (id != display.displayId) return
            val wasOn = screenOn
            screenOn = display.state == Display.STATE_ON
            if (!wasOn && screenOn) startRefreshLoops()
            if (!screenOn) refreshing = false
        }
    }

    override fun createView(context: Context, display: Display): View {
        val cutoutLeft = display.cutout?.safeInsetLeft ?: 0
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            setBackgroundColor(0xFF000000.toInt())
            val pad = dpToPx(context, 16)
            setPadding(pad + cutoutLeft, pad, pad, pad)
        }

        timeView = TextView(context).apply {
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 36f
            setTypeface(null, Typeface.BOLD)
            text = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
            gravity = Gravity.CENTER
        }
        root.addView(timeView, matchWrapLP())

        cpuView = addMetricRow(context, root, "CPU", "---")
        tempView = addMetricRow(context, root, "TEMP", "---")
        memView = addMetricRow(context, root, "RAM", "---")
        swapView = addMetricRow(context, root, "SWAP", "---")
        ipView = addMetricRow(context, root, "IP", "---")

        root.addView(TextView(context), LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1.0f))

        root.addView(TextView(context).apply {
            text = "RearSurface"
            setTextColor(0xFF00E676.toInt())
            textSize = 12f
            gravity = Gravity.CENTER
        }, matchWrapLP())

        return root
    }

    override fun onAttach(context: Context, display: Display, initialScreenOn: Boolean) {
        this.display = display
        this.screenOn = initialScreenOn

        mainHandler = Handler(Looper.getMainLooper())

        workerThread = HandlerThread("RearSurface-Worker").also { it.start() }
        workerHandler = Handler(workerThread!!.looper)

        dm = context.getSystemService(Context.DISPLAY_SERVICE) as DisplayManager
        dm?.registerDisplayListener(displayListener, mainHandler)

        startTimeTicker()
        if (screenOn) startRefreshLoops()
    }

    override fun onDetach() {
        refreshing = false
        screenOn = false

        mainHandler?.removeCallbacksAndMessages(null)

        try { dm?.unregisterDisplayListener(displayListener) } catch (_: Throwable) {}
        dm = null

        workerThread?.quitSafely()
        workerThread = null
        workerHandler = null
        mainHandler = null

        timeView = null
        cpuView = null
        tempView = null
        memView = null
        swapView = null
        ipView = null
    }

    override fun onDisplayStateChanged(on: Boolean) {
        // DisplayListener handles this, but keep hook for external triggers
    }

    private fun startRefreshLoops() {
        if (refreshing) return
        refreshing = true
        val wh = workerHandler ?: return
        wh.post { refreshMemInfo() }
        wh.post { refreshThermal() }
        wh.post { refreshCpuLoop() }
        wh.post { refreshIpLoop() }
    }

    private fun startTimeTicker() {
        val mh = mainHandler ?: return
        val runnable = object : Runnable {
            override fun run() {
                try {
                    timeView?.text = SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date())
                } catch (_: Throwable) {}
                mh.postDelayed(this, 1000)
            }
        }
        mh.post(runnable)
    }

    private fun refreshCpuLoop() {
        val wh = workerHandler ?: return
        try {
            val s1 = readCpuStat() ?: run {
                if (screenOn) wh.postDelayed({ refreshCpuLoop() }, 2000)
                return
            }
            wh.postDelayed({
                try {
                    val s2 = readCpuStat() ?: run {
                        if (screenOn) wh.post({ refreshCpuLoop() })
                        return@postDelayed
                    }
                    val total = s2[0] - s1[0]
                    val idle = s2[1] - s1[1]
                    val text = if (total > 0)
                        String.format(Locale.US, "%.0f%%", (1.0f - idle / total) * 100.0f)
                    else "---"
                    mainHandler?.post { cpuView?.text = text }
                } catch (_: Throwable) {}
                if (screenOn) wh.postDelayed({ refreshCpuLoop() }, 2000)
            }, 1000)
        } catch (_: Throwable) {}
    }

    private fun refreshMemInfo() {
        val wh = workerHandler ?: return
        try {
            var memTotal = 0L
            var memAvail = 0L
            var swapTotal = 0L
            var swapFree = 0L
            val r = BufferedReader(FileReader("/proc/meminfo"))
            var line: String?
            while (r.readLine().also { line = it } != null) {
                when {
                    memTotal == 0L && line!!.startsWith("MemTotal:") -> memTotal = parseKb(line!!)
                    memAvail == 0L && line!!.startsWith("MemAvailable:") -> memAvail = parseKb(line!!)
                    swapTotal == 0L && line!!.startsWith("SwapTotal:") -> swapTotal = parseKb(line!!)
                    swapFree == 0L && line!!.startsWith("SwapFree:") -> swapFree = parseKb(line!!)
                }
            }
            r.close()
            val m = formatSize(memTotal - memAvail) + " / " + formatSize(memTotal)
            val s = formatSize(swapTotal - swapFree) + " / " + formatSize(swapTotal)
            mainHandler?.post { memView?.text = m; swapView?.text = s }
        } catch (_: Throwable) {}
        if (screenOn) wh.postDelayed({ refreshMemInfo() }, 3000)
    }

    private fun refreshThermal() {
        val wh = workerHandler ?: return
        try {
            val thermalDir = File("/sys/class/thermal")
            val zones = thermalDir.listFiles() ?: return
            for (zone in zones) {
                if (!zone.name.startsWith("thermal_zone")) continue
                val typeFile = File(zone, "type")
                if (!typeFile.exists()) continue
                val type = readFirstLine(typeFile)?.lowercase() ?: continue
                if (!(type.contains("cpu") || type.contains("soc")
                            || type.contains("tsens") || type.contains("ddr")
                            || type.contains("battery") || type.contains("gpu"))) continue
                val tempFile = File(zone, "temp")
                if (!tempFile.exists()) continue
                val ts = readFirstLine(tempFile) ?: continue
                if (ts.isEmpty()) continue
                var temp = ts.trim().toFloat()
                if (temp > 1000) temp /= 1000.0f
                val tt = String.format(Locale.US, "%.0f\u00B0C", temp)
                mainHandler?.post { tempView?.text = tt }
                break
            }
        } catch (_: Throwable) {}
        if (screenOn) wh.postDelayed({ refreshThermal() }, 3000)
    }

    private fun refreshIpLoop() {
        val wh = workerHandler ?: return
        val ip = fetchPublicIp()
        if (ip != null) mainHandler?.post { ipView?.text = ip }
        if (screenOn) wh.postDelayed({ refreshIpLoop() }, 30000)
    }

    private fun readCpuStat(): FloatArray? {
        return try {
            val r = BufferedReader(FileReader("/proc/stat"))
            val line = r.readLine()
            r.close()
            if (line != null && line.startsWith("cpu ")) {
                val parts = line.trim().split("\\s+".toRegex())
                var total = 0L
                var idle = 0L
                for (i in 1 until parts.size) {
                    val v = parts[i].toLong()
                    total += v
                    if (i == 4 || i == 5) idle += v
                }
                floatArrayOf(total.toFloat(), idle.toFloat())
            } else null
        } catch (_: Throwable) { null }
    }

    private fun parseKb(line: String): Long {
        val parts = line.trim().split("\\s+".toRegex())
        return if (parts.size >= 2) parts[1].toLong() * 1024 else 0
    }

    private fun formatSize(bytes: Long): String {
        return if (bytes >= 1073741824L)
            String.format(Locale.US, "%.1fG", bytes / 1073741824.0)
        else String.format(Locale.US, "%.0fM", bytes / 1048576.0)
    }

    private fun readFirstLine(file: File): String? {
        return try {
            val r = BufferedReader(FileReader(file))
            val line = r.readLine()
            r.close()
            line
        } catch (_: Throwable) { null }
    }

    private fun fetchPublicIp(): String? {
        return try {
            val url = URL("https://api.ipify.org")
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 3000
            conn.readTimeout = 3000
            val r = BufferedReader(InputStreamReader(conn.inputStream))
            val ip = r.readLine()
            r.close()
            conn.disconnect()
            if (ip != null && ip.isNotEmpty()) ip else null
        } catch (_: Throwable) { null }
    }

    private fun addMetricRow(ctx: Context, parent: LinearLayout, label: String, value: String): TextView {
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val rlp = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
        rlp.topMargin = dpToPx(ctx, 4)

        val lv = TextView(ctx).apply {
            text = label
            setTextColor(0xFF757575.toInt())
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
        }
        row.addView(lv, LinearLayout.LayoutParams(dpToPx(ctx, 50), LinearLayout.LayoutParams.WRAP_CONTENT))

        val vv = TextView(ctx).apply {
            text = value
            setTextColor(0xFFFFFFFF.toInt())
            textSize = 14f
            typeface = Typeface.MONOSPACE
            gravity = Gravity.END
        }
        row.addView(vv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1.0f))
        parent.addView(row, rlp)
        return vv
    }

    private fun matchWrapLP() = LinearLayout.LayoutParams(
        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)

    private fun dpToPx(ctx: Context, dp: Int) = (dp * ctx.resources.displayMetrics.density).toInt()
}
