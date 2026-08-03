package top.mlyr.subscreen.ui.config

import android.content.Context
import android.content.SharedPreferences

/**
 * SharedPreferences-based persistent store. Replaces REAREye's
 * YukiHookPrefsBridge wrapper so the UI never touches the Xposed API.
 */
class PrefsManager(val prefs: SharedPreferences) {

    fun getBoolean(key: String, defValue: Boolean): Boolean {
        return prefs.getBoolean(key, defValue)
    }

    fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    fun getStringSet(key: String, defValue: Set<String>): Set<String> {
        return prefs.getStringSet(key, defValue) ?: defValue
    }

    fun putStringSet(key: String, value: Set<String>) {
        prefs.edit().putStringSet(key, value).apply()
    }

    fun getString(key: String, defValue: String = ""): String {
        return prefs.getString(key, defValue) ?: defValue
    }

    fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    fun getInt(key: String, defValue: Int): Int {
        return prefs.getInt(key, defValue)
    }

    fun putInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).apply()
    }

    fun getFloat(key: String, defValue: Float): Float {
        return prefs.getFloat(key, defValue)
    }

    fun putFloat(key: String, value: Float) {
        prefs.edit().putFloat(key, value).apply()
    }

    fun getRequirementValue(key: String): Any? {
        if (!prefs.contains(key)) return null
        return prefs.all[key]
    }

    companion object {
        const val PREFS_NAME = "subdashboard"
        fun Context.getPrefsManager(): PrefsManager = PrefsManager(
            getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        )
    }
}
