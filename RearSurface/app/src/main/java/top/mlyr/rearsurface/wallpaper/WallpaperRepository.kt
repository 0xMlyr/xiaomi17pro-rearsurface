package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.net.Uri
import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import top.mlyr.rearsurface.R
import top.mlyr.rearsurface.presentation.ServicePage
import top.mlyr.rearsurface.service.servicepage.DesktopPage
import java.io.File

/**
 * Single app-process authority for installed wallpaper packs: disk scanning,
 * built-in packs, active selection persistence, media/zip import and delete.
 *
 * Initialized from both SubScreenService.onCreate and MainActivity.onCreate
 * (idempotent). The flows are the data source for the home gallery.
 */
object WallpaperRepository {

    private const val TAG = "WallpaperRepo"
    private const val PREFS = "rearsurface"
    private const val KEY_ACTIVE = "active_wallpaper_id"
    const val DEFAULT_PACK_ID = "builtin.pixelclock"

    private var context: Context? = null
    private var initialized = false

    private val _packs = MutableStateFlow<List<WallpaperPack>>(emptyList())
    val packs: StateFlow<List<WallpaperPack>> = _packs

    private val _activeId = MutableStateFlow(DEFAULT_PACK_ID)
    val activeId: StateFlow<String> = _activeId

    private val _activePack = MutableStateFlow<WallpaperPack?>(null)
    val activePack: StateFlow<WallpaperPack?> = _activePack

    /** Idempotent init. Safe to call from both the service and the activity. */
    fun init(appContext: Context) {
        if (initialized) return
        context = appContext.applicationContext
        initialized = true
        _activeId.value = prefs().getString(KEY_ACTIVE, DEFAULT_PACK_ID) ?: DEFAULT_PACK_ID
        refresh()
        Log.i(TAG, "init: active=" + _activeId.value + " packs=" + _packs.value.size)
    }

    private fun prefs(): android.content.SharedPreferences =
        context!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun baseDir(): File = File(context!!.filesDir, "wallpapers")

    /** Re-scans disk packs and recomputes the active pack. */
    fun refresh() {
        val dir = baseDir()
        val disk = runCatching {
            dir.listFiles()
                ?.filter { it.isDirectory }
                ?.mapNotNull { WallpaperPack.fromManifest(it) }
                ?: emptyList()
        }.getOrDefault(emptyList())
        val all = builtInPacks() + disk
        _packs.value = all
        _activePack.value = all.firstOrNull { it.id == _activeId.value }
            ?: builtInPacks().firstOrNull()
    }

    private fun builtInPacks(): List<WallpaperPack> {
        val ctx = context ?: return emptyList()
        return listOf(
            WallpaperPack(
                id = DEFAULT_PACK_ID,
                name = ctx.getString(R.string.wallpaper_builtin_pixelclock_name),
                version = 1,
                type = WallpaperType.FUNCTIONAL,
                renderer = "pixelclock",
                paramsJson = "{\"minuteColor\":\"#FFFA5A00\",\"dotSizeDp\":3.0}"
            )
        )
    }

    /** Selects and persists the active pack id (no-op for unknown ids). */
    fun setActive(id: String) {
        if (_packs.value.none { it.id == id }) return
        _activeId.value = id
        prefs().edit().putString(KEY_ACTIVE, id).apply()
        _activePack.value = _packs.value.firstOrNull { it.id == id }
    }

    /** The ServicePage to show for the current selection (used by the home path). */
    fun activePackPage(): ServicePage = DesktopPage(activePackSafe())

    private fun activePackSafe(): WallpaperPack {
        _activePack.value?.let { return it }
        return builtInPacks().firstOrNull() ?: WallpaperPack(
            id = DEFAULT_PACK_ID,
            name = "pixelclock",
            type = WallpaperType.FUNCTIONAL,
            renderer = "pixelclock"
        )
    }

    /** Imports a single image/video; auto-selects it on success. */
    fun importMedia(uri: Uri): Boolean {
        val ctx = context ?: return false
        val pack = WallpaperImporter.importMedia(ctx, baseDir(), uri)
        if (pack == null) {
            Log.w(TAG, "importMedia: FAILED uri=$uri")
            return false
        }
        Log.i(TAG, "importMedia: OK id=" + pack.id + " type=" + pack.type + " name=" + pack.name)
        refresh()
        setActive(pack.id)
        return true
    }

    /** Imports a resource-pack zip; auto-selects it on success. */
    fun importZip(uri: Uri): Boolean {
        val ctx = context ?: return false
        val pack = WallpaperImporter.importZip(ctx, baseDir(), uri)
        if (pack == null) {
            Log.w(TAG, "importZip: FAILED uri=$uri")
            return false
        }
        Log.i(TAG, "importZip: OK id=" + pack.id + " type=" + pack.type)
        refresh()
        setActive(pack.id)
        return true
    }

    /** Deletes a disk pack; falls back to the default when it was active. */
    fun delete(id: String): Boolean {
        if (id == DEFAULT_PACK_ID) return false
        val pack = _packs.value.firstOrNull { it.id == id } ?: return false
        val dir = pack.baseDir ?: return false
        runCatching { dir.deleteRecursively() }
        refresh()
        if (_activeId.value == id) {
            setActive(DEFAULT_PACK_ID)
        }
        return true
    }
}
