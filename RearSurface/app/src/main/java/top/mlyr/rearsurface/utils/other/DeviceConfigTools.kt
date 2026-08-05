package top.mlyr.rearsurface.utils.other

import android.annotation.SuppressLint
import android.os.Build
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.mlyr.rearsurface.utils.RootHelper.executeRootCommand
import top.mlyr.rearsurface.utils.RootHelper.hasRootAccess

object DeviceConfigTools {

    val androidVersion: String = getSystemProperties("ro.build.version.release")

    /**
     * 设备名需要 Root 获取（persist 属性），无 Root 时显示占位。
     * 内部在 IO 调度器上执行 `su` + getprop，UI 线程可安全调用。
     */
    suspend fun fetchDeviceName(): String = withContext(Dispatchers.IO) {
        if (hasRootAccess()) {
            val (code, name) = executeRootCommand("getprop persist.private.device_name")
            if (code == 0 && name.isNotBlank()) name else "No Root Permission"
        } else {
            "No Root Permission"
        }
    }

    val marketName by lazy {
        val marketName: String = getSystemProperties("ro.product.marketname")
        if (marketName.isNotEmpty()) titleFirstChar(marketName)
        else titleFirstChar(Build.BRAND) + " " + Build.MODEL
    }

    fun titleFirstChar(st: String): String {
        return st.replaceFirstChar {
            if (it.isLowerCase()) it.titlecase() else it.toString()
        }
    }

    @SuppressLint("PrivateApi")
    fun getSystemProperties(key: String): String {
        val ret: String = try {
            Class.forName("android.os.SystemProperties")
                .getDeclaredMethod("get", String::class.java).invoke(null, key) as String
        } catch (iAE: IllegalArgumentException) {
            throw iAE
        } catch (_: Exception) {
            ""
        }
        return ret
    }
}
