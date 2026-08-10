package top.mlyr.rearsurface.wallpaper

import org.json.JSONObject
import java.io.File

/**
 * One installed wallpaper resource pack.
 *
 * The canonical on-disk representation is a directory under
 * `filesDir/wallpapers/<id>/` containing:
 *
 *   manifest.json   - this pack's contract (see [fromManifest])
 *   assets/         - image/video source files (functional packs may have none)
 *   thumb.jpg       - gallery thumbnail, generated at import time
 *
 * Built-in functional packs (e.g. the pixel clock) are constructed in code and
 * have a null [baseDir]; disk packs are parsed from their manifest.
 */
data class WallpaperPack(
    val id: String,
    val name: String,
    val version: Int = 1,
    val type: WallpaperType,
    /** Functional renderer key (e.g. "pixelclock"); null for image/video. */
    val renderer: String? = null,
    /** Relative asset path (e.g. "assets/source.jpg"); null for functional. */
    val source: String? = null,
    val fit: FitMode = FitMode.COVER,
    val fillColor: Int = 0xFF000000.toInt(),
    val scale: Float = 1f,
    val rotationDeg: Float = 0f,
    /** Translation in target-normalized units (fraction of target size). */
    val tx: Float = 0f,
    val ty: Float = 0f,
    val loop: Boolean = true,
    val muted: Boolean = true,
    /** True when the manifest failed to parse or referenced assets are gone. */
    val broken: Boolean = false,
    /** On-disk pack directory; null for built-in packs. */
    val baseDir: File? = null,
    /** Raw JSON of the `params` object (functional pack configuration). */
    val paramsJson: String? = null,
) {
    /** Parsed functional params; null when absent or malformed. */
    fun params(): JSONObject? = paramsJson?.let {
        try {
            JSONObject(it)
        } catch (_: Throwable) {
            null
        }
    }

    val isBuiltin: Boolean get() = baseDir == null

    fun thumbFile(): File? = baseDir?.let { d ->
        File(d, "thumb.jpg").takeIf { it.isFile }
    }

    /**
     * Back-screen-sized (904x572) preview rendered through the pack's
     * transform — matches what the rear display shows. Preferred gallery
     * preview source.
     */
    fun previewFile(): File? = baseDir?.let { d ->
        File(d, "preview.jpg").takeIf { it.isFile }
    }

    /**
     * Resolves a manifest asset path against the pack directory, rejecting
     * absolute paths and `..` traversal.
     */
    fun resolveAsset(rel: String?): File? {
        val dir = baseDir ?: return null
        if (rel == null || rel.startsWith("/") || rel.contains("..")) return null
        val f = File(dir, rel)
        return f.takeIf { it.isFile }
    }

    companion object {
        /**
         * Sanitizes a wallpaper name into a safe folder name / id. Any Unicode
         * printable character is allowed (so Chinese names work); only path
         * separators, control characters and the traversal sequence ".." are
         * removed. Never returns empty.
         */
        fun sanitizeName(raw: String): String {
            val sb = StringBuilder()
            for (ch in raw.trim()) {
                when {
                    ch == '/' || ch == '\\' || ch == '\u0000' || Character.isISOControl(ch) ->
                        sb.append('_')
                    else -> sb.append(ch)
                }
            }
            var s = sb.toString()
            while (s.contains("..")) s = s.replace("..", "_")
            s = s.trimEnd('.', ' ')
            if (s.isEmpty()) s = "wallpaper"
            if (s.length > 60) s = s.substring(0, 60)
            return s
        }

        /**
         * Parses a pack directory. A missing/malformed manifest yields a
         * [broken] pack that is still listed (so it can be deleted) but never
         * applied.
         */
        fun fromManifest(dir: File): WallpaperPack {
            val mf = File(dir, "manifest.json")
            if (!mf.isFile) return broken(dir)
            return try {
                val json = JSONObject(mf.readText())
                val id = sanitizeName(json.optString("id").ifEmpty { dir.name })
                val type = when (json.optString("type")) {
                    "image" -> WallpaperType.IMAGE
                    "video" -> WallpaperType.VIDEO
                    "functional" -> WallpaperType.FUNCTIONAL
                    else -> return broken(dir)
                }
                val fit = if (json.optString("fit") == "contain") FitMode.CONTAIN else FitMode.COVER
                val transform = json.optJSONObject("transform")
                val renderer = json.optString("renderer").ifEmpty { null }
                // A functional pack whose renderer is not compiled into this app
                // can never render — mark it broken so it is listed but unusable.
                if (type == WallpaperType.FUNCTIONAL && !FunctionalWallpaperRegistry.supports(renderer)) {
                    return broken(dir)
                }
                WallpaperPack(
                    id = id,
                    name = json.optString("name").ifEmpty { id },
                    version = json.optInt("version", 1),
                    type = type,
                    renderer = renderer,
                    source = json.optString("source").ifEmpty { null },
                    fit = fit,
                    fillColor = WallpaperColors.parse(json.optString("fillColor"), 0xFF000000.toInt()),
                    scale = transform?.optDouble("scale", 1.0)?.toFloat() ?: 1f,
                    rotationDeg = transform?.optDouble("rotation", 0.0)?.toFloat() ?: 0f,
                    tx = transform?.optDouble("tx", 0.0)?.toFloat() ?: 0f,
                    ty = transform?.optDouble("ty", 0.0)?.toFloat() ?: 0f,
                    loop = json.optBoolean("loop", true),
                    muted = json.optBoolean("muted", true),
                    broken = false,
                    baseDir = dir,
                    paramsJson = json.optJSONObject("params")?.toString(),
                )
            } catch (_: Throwable) {
                broken(dir)
            }
        }

        private fun broken(dir: File) = WallpaperPack(
            id = dir.name,
            name = dir.name,
            type = WallpaperType.IMAGE,
            broken = true,
            baseDir = dir,
        )
    }
}
