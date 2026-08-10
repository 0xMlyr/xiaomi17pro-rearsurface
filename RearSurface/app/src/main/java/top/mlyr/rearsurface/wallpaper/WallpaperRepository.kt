package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.graphics.Bitmap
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
    private const val KEY_BUILTIN_PIXELCLOCK_PARAMS = "builtin_pixelclock_params"
    private const val DEFAULT_PIXELCLOCK_PARAMS =
        "{\"hourColor\":\"#FFFFFFFF\",\"minuteColor\":\"#FFFA5A00\",\"dotSizeDp\":3.0}"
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
        // Drop the legacy internal storage: all packs now live in the
        // app-specific external files dir (getExternalFilesDir).
        runCatching { File(context!!.filesDir, "wallpapers").deleteRecursively() }
        _activeId.value = prefs().getString(KEY_ACTIVE, DEFAULT_PACK_ID) ?: DEFAULT_PACK_ID
        refresh()
        Log.i(TAG, "init: active=" + _activeId.value + " packs=" + _packs.value.size)
    }

    private fun prefs(): android.content.SharedPreferences =
        context!!.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /**
     * App-specific external files dir:
     * /storage/emulated/0/Android/data/<pkg>/files/wallpapers/
     * User-accessible on this device (MIUI file manager / root / MTP), follows
     * scoped-storage convention, needs no storage permission, and is
     * auto-cleaned on uninstall.
     */
    private fun baseDir(): File =
        context!!.getExternalFilesDir("wallpapers") ?: File(context!!.filesDir, "wallpapers")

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
        // The pixel clock is the APK's default desktop: built-in, never
        // deletable, but its params are user-editable (persisted in prefs since
        // a built-in pack has no manifest on disk).
        val params = prefs().getString(KEY_BUILTIN_PIXELCLOCK_PARAMS, null)
            ?: DEFAULT_PIXELCLOCK_PARAMS
        return listOf(
            WallpaperPack(
                id = DEFAULT_PACK_ID,
                name = ctx.getString(R.string.wallpaper_builtin_pixelclock_name),
                version = 1,
                type = WallpaperType.FUNCTIONAL,
                renderer = "pixelclock",
                paramsJson = params,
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

    /**
     * Imports a single image/video and returns the new pack (not auto-selected —
     * the caller decides, e.g. opening the image editor first).
     */
    fun importMedia(uri: Uri): WallpaperPack? {
        val ctx = context ?: return null
        val pack = WallpaperImporter.importMedia(ctx, baseDir(), uri)
        if (pack == null) {
            Log.w(TAG, "importMedia: FAILED uri=$uri")
            return null
        }
        Log.i(TAG, "importMedia: OK id=" + pack.id + " type=" + pack.type + " name=" + pack.name)
        refresh()
        return pack
    }

    /** Imports a resource-pack zip and returns the new pack. */
    fun importZip(uri: Uri): WallpaperPack? {
        val ctx = context ?: return null
        val pack = WallpaperImporter.importZip(ctx, baseDir(), uri)
        if (pack == null) {
            Log.w(TAG, "importZip: FAILED uri=$uri")
            return null
        }
        Log.i(TAG, "importZip: OK id=" + pack.id + " type=" + pack.type)
        refresh()
        return pack
    }

    /** Persists edited display parameters into the pack's manifest. */
    fun updateTransform(
        id: String,
        fit: FitMode,
        scale: Float,
        rotationDeg: Float,
        tx: Float,
        ty: Float,
        fillColor: Int
    ): Boolean {
        val dir = _packs.value.firstOrNull { it.id == id }?.baseDir ?: return false
        val ok = WallpaperImporter.updateManifestTransform(dir, fit, scale, rotationDeg, tx, ty, fillColor)
        if (ok) refresh()
        return ok
    }

    /**
     * Renames a pack: renames its folder (the folder name IS the wallpaper
     * name, Unicode/Chinese supported) and rewrites the manifest id/name.
     * Updates the active selection when the renamed pack was active.
     *
     * @return the new id, or null when the rename failed.
     */
    fun rename(id: String, newName: String): String? {
        val pack = _packs.value.firstOrNull { it.id == id } ?: return null
        val dir = pack.baseDir ?: return null
        val safe = WallpaperPack.sanitizeName(newName)
        if (safe.isEmpty() || safe == id) return id
        if (_packs.value.any { it.id == safe }) return null
        val newDir = File(baseDir(), safe)
        if (newDir.exists()) return null
        if (!dir.renameTo(newDir)) return null
        if (!WallpaperImporter.updateManifestIdentity(newDir, safe, safe)) {
            // Roll back the folder rename so the pack stays consistent.
            newDir.renameTo(dir)
            return null
        }
        val wasActive = _activeId.value == id
        refresh()
        if (wasActive) setActive(safe)
        return safe
    }

    /**
     * Editor save: rename (when the name changed) then persist the display
     * parameters. @return the effective (possibly renamed) id, or null on failure.
     */
    fun savePack(
        id: String,
        newName: String,
        fit: FitMode,
        scale: Float,
        rotationDeg: Float,
        tx: Float,
        ty: Float,
        fillColor: Int
    ): String? {
        val safe = WallpaperPack.sanitizeName(newName)
        val current = if (safe == id) id else rename(id, safe) ?: return null
        return if (updateTransform(current, fit, scale, rotationDeg, tx, ty, fillColor)) current else null
    }

    /**
     * Persists edited functional params. Built-in code packs have no manifest,
     * so their params are stored in prefs; disk packs are written to the
     * manifest as usual.
     */
    fun updateParams(id: String, params: org.json.JSONObject): Boolean {
        val pack = _packs.value.firstOrNull { it.id == id } ?: return false
        val dir = pack.baseDir
        if (dir == null) {
            if (id != DEFAULT_PACK_ID) return false
            prefs().edit().putString(KEY_BUILTIN_PIXELCLOCK_PARAMS, params.toString()).apply()
            refresh()
            return true
        }
        val ok = WallpaperImporter.updateManifestParams(dir, params)
        if (ok) refresh()
        return ok
    }

    /** Persists a rendered frame as the pack's preview.jpg (functional packs). */
    fun savePreviewFrame(id: String, frame: Bitmap): Boolean {
        val dir = _packs.value.firstOrNull { it.id == id }?.baseDir ?: return false
        return WallpaperImporter.saveFunctionalPreview(dir, frame)
    }

    /** Exports a pack directory as a zip to a SAF content [uri]. */
    fun exportPack(id: String, uri: Uri): Boolean {
        val ctx = context ?: return false
        val dir = _packs.value.firstOrNull { it.id == id }?.baseDir ?: return false
        return WallpaperImporter.exportZip(dir, uri, ctx)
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
