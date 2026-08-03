package top.mlyr.subscreen.utils.other

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import top.mlyr.subscreen.utils.RootHelper.executeRootCommand
import top.mlyr.subscreen.utils.RootHelper.hasRootAccess

object DeviceConfigTools {

    // 设备名需要 Root 获取（persist 属性），无 Root 时显示占位
    val deviceName: String by lazy {
        if (hasRootAccess()) {
            val (code, name) = executeRootCommand("getprop persist.private.device_name")
            if (code == 0 && name.isNotBlank()) name else "No Root Permission"
        } else {
            "No Root Permission"
        }
    }

    val androidVersion: String = getSystemProperties("ro.build.version.release")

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

    fun getSubScreenVersion(context: Context): String {
        val packageManager = context.packageManager
        return try {
            val packageInfo = packageManager.getPackageInfo("com.xiaomi.subscreencenter", 0)
            packageInfo.versionName.toString()
        } catch (_: Exception) {
            "UNKNOWN"
        }
    }
}
