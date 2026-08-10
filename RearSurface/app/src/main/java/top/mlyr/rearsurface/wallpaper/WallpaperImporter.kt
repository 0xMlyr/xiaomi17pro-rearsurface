package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import android.util.Log
import org.json.JSONObject
import top.mlyr.rearsurface.R
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Builds wallpaper packs on disk from a content URI (image/video) or a
 * resource-pack zip. Both paths converge on the canonical directory layout
 * (`manifest.json` + `assets/` + `preview.jpg`) under the app's external
 * files dir.
 */
object WallpaperImporter {

    private const val TAG = "WallpaperImporter"
    private const val MAX_RENDER_DIM = 1808
    private const val THUMB_WIDTH = 640
    private const val PREVIEW_W = 904
    private const val PREVIEW_H = 572
    private const val MAX_MEDIA_BYTES = 512L * 1024 * 1024
    private const val MAX_ZIP_BYTES = 100L * 1024 * 1024
    private const val MAX_ZIP_ENTRIES = 512

    /**
     * Imports a single image or video from a content [uri] into [baseDir].
     * Runs on the caller's thread (call from a background thread). Returns the
     * parsed pack, or null on failure (partial directories are cleaned up).
     */
    fun importMedia(context: Context, baseDir: File, uri: Uri): WallpaperPack? {
        // The wallpaper name IS its folder name (Unicode/Chinese supported);
        // derive a sensible default from the file's display name, deduped.
        val name = uniqueName(baseDir, defaultName(context, uri))
        val dir = File(baseDir, name)
        if (!dir.mkdirs()) {
            Log.w(TAG, "importMedia: mkdirs failed name=$name base=$baseDir")
            return null
        }
        File(dir, "assets").mkdirs()
        try {
            val mime = context.contentResolver.getType(uri)
            val isImage = mime == null || mime.startsWith("image/")
            Log.i(TAG, "importMedia: name=$name mime=$mime isImage=$isImage uri=$uri")
            val dest = File(dir, if (isImage) "assets/source.jpg" else "assets/source.mp4")
            if (!copyStream(context, uri, dest)) {
                Log.w(TAG, "importMedia: copyStream FAILED uri=$uri")
                return cleanup(dir)
            }
            Log.i(TAG, "importMedia: copied size=" + dest.length() + " to " + dest.path)
            if (isImage) {
                reencodeImage(dest)
                Log.i(TAG, "importMedia: reencoded size=" + dest.length())
            } else {
                makeVideoThumb(dest, File(dir, "thumb.jpg"))
                Log.i(TAG, "importMedia: video thumb exists=" + File(dir, "thumb.jpg").isFile)
            }
            writeManifest(
                dir, name, name,
                if (isImage) WallpaperType.IMAGE else WallpaperType.VIDEO,
                "assets/" + dest.name
            )
            if (isImage) {
                generatePreview(dir, FitMode.COVER, 1f, 0f, 0f, 0f, 0xFF000000.toInt())
            }
            Log.i(TAG, "importMedia: manifest written, dir=" + dir.list()?.contentToString())
            return WallpaperPack.fromManifest(dir)
        } catch (t: Throwable) {
            Log.w(TAG, "importMedia failed: " + t.message)
            return cleanup(dir)
        }
    }

    /**
     * Imports a resource-pack zip from a content [uri]. The zip must contain a
     * root-level manifest.json; every entry path is validated against
     * traversal, total size and entry-count caps before extraction.
     */
    fun importZip(context: Context, baseDir: File, uri: Uri): WallpaperPack? {
        val staging = File(baseDir, "staging_${System.currentTimeMillis()}.zip")
        if (!copyStream(context, uri, staging)) return null
        return try {
            extractZip(staging, baseDir)
        } catch (t: Throwable) {
            Log.w(TAG, "importZip failed: " + t.message)
            null
        } finally {
            staging.delete()
        }
    }

    /**
     * Rewrites a pack's display parameters into its manifest. No source
     * processing — the transform is applied at render time.
     */
    fun updateManifestTransform(
        dir: File,
        fit: FitMode,
        scale: Float,
        rotationDeg: Float,
        tx: Float,
        ty: Float,
        fillColor: Int
    ): Boolean {
        return try {
            val mf = File(dir, "manifest.json")
            val json = JSONObject(mf.readText())
            json.put("fit", if (fit == FitMode.CONTAIN) "contain" else "cover")
            json.put("fillColor", WallpaperColors.toHex(fillColor))
            json.put(
                "transform",
                JSONObject()
                    .put("scale", scale.toDouble())
                    .put("rotation", rotationDeg.toDouble())
                    .put("tx", tx.toDouble())
                    .put("ty", ty.toDouble())
            )
            writeManifestFile(mf, json)
            // Keep the on-disk preview in sync with what the back screen renders.
            generatePreview(dir, fit, scale, rotationDeg, tx, ty, fillColor)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "updateManifestTransform failed: " + t.message)
            false
        }
    }

    /**
     * Writes a captured render frame (functional pack) as the pack's preview.jpg.
     * The caller captures the frame (e.g. from the live config preview view); it
     * must already be the back-screen size 904x572.
     */
    fun saveFunctionalPreview(dir: File, frame: Bitmap): Boolean {
        return try {
            FileOutputStream(File(dir, "preview.jpg")).use { out ->
                frame.compress(Bitmap.CompressFormat.JPEG, 90, out)
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "saveFunctionalPreview failed: " + t.message)
            false
        }
    }

    /**
     * Renders the pack's source through the transform into a back-screen-sized
     * (904x572) preview.jpg, matching exactly what the rear display shows.
     */
    fun generatePreview(
        dir: File,
        fit: FitMode,
        scale: Float,
        rotationDeg: Float,
        tx: Float,
        ty: Float,
        fillColor: Int
    ): Boolean {
        return try {
            val mf = File(dir, "manifest.json")
            val json = JSONObject(mf.readText())
            val srcRel = json.optString("source").ifEmpty { return false }
            val src = File(dir, srcRel)
            if (!src.isFile) return false
            val bmp = WallpaperImageView.decodeSampled(src, 2048) ?: return false
            try {
                val out = Bitmap.createBitmap(PREVIEW_W, PREVIEW_H, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(out)
                canvas.drawColor(fillColor)
                val matrix = Matrix().apply {
                    setValues(
                        TransformMath.fitAndCompute(
                            bmp.width.toFloat(), bmp.height.toFloat(),
                            PREVIEW_W.toFloat(), PREVIEW_H.toFloat(),
                            fit, scale, rotationDeg, tx, ty
                        )
                    )
                }
                val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                canvas.drawBitmap(bmp, matrix, paint)
                FileOutputStream(File(dir, "preview.jpg"))
                    .use { out.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                true
            } finally {
                bmp.recycle()
            }
        } catch (t: Throwable) {
            Log.w(TAG, "generatePreview failed: " + t.message)
            false
        }
    }

    /** Exports a pack directory as a zip to a SAF content [uri]. */
    fun exportZip(dir: File, uri: Uri, context: Context): Boolean {
        return try {
            val out = context.contentResolver.openOutputStream(uri) ?: return false
            ZipOutputStream(BufferedOutputStream(out)).use { zos ->
                dir.walkTopDown().filter { it.isFile }.forEach { f ->
                    val rel = f.relativeTo(dir).path.replace(File.separatorChar, '/')
                    zos.putNextEntry(ZipEntry(rel))
                    f.inputStream().use { it.copyTo(zos) }
                    zos.closeEntry()
                }
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "exportZip failed: " + t.message)
            false
        }
    }

    /**
     * Rewrites a functional pack's `params` object into its manifest (atomic).
     * The renderer reads the params at render time, so no other processing.
     */
    fun updateManifestParams(dir: File, params: JSONObject): Boolean {
        return try {
            val mf = File(dir, "manifest.json")
            val json = JSONObject(mf.readText())
            json.put("params", params)
            writeManifestFile(mf, json)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "updateManifestParams failed: " + t.message)
            false
        }
    }

    /** Rewrites a pack's identity (id + name) into its manifest, after a rename. */
    fun updateManifestIdentity(dir: File, id: String, name: String): Boolean {
        return try {
            val mf = File(dir, "manifest.json")
            val json = JSONObject(mf.readText())
            json.put("id", id)
            json.put("name", name)
            writeManifestFile(mf, json)
            true
        } catch (t: Throwable) {
            Log.w(TAG, "updateManifestIdentity failed: " + t.message)
            false
        }
    }

    // ── Zip extraction ─────────────────────────────────────────────

    private fun extractZip(zipFile: File, baseDir: File): WallpaperPack? {
        ZipFile(zipFile).use { zf ->
            val entries = zf.entries().asSequence()
                .filter { !it.isDirectory }
                .toList()
            if (entries.isEmpty()) throw IllegalArgumentException("empty zip")
            if (entries.size > MAX_ZIP_ENTRIES) throw IllegalArgumentException("too many entries")

            var total = 0L
            for (e in entries) {
                if (e.size < 0 || total + e.size > MAX_ZIP_BYTES) {
                    throw IllegalArgumentException("zip too large")
                }
                total += e.size
                val name = e.name
                if (name.startsWith("/") || name.split('/').any { it == ".." }) {
                    throw IllegalArgumentException("unsafe path: $name")
                }
            }

            val manifestEntry = entries.firstOrNull { it.name == "manifest.json" }
                ?: entries.firstOrNull { it.name.endsWith("/manifest.json") }
                ?: throw IllegalArgumentException("missing manifest.json")
            // Tolerate zips whose content lives under one top-level folder
            // (e.g. created by zipping the pack directory itself): strip the
            // folder prefix so extraction always lands at the pack root.
            val prefix = if (manifestEntry.name == "manifest.json") {
                ""
            } else {
                manifestEntry.name.removeSuffix("manifest.json")
            }
            val manifestText = zf.getInputStream(manifestEntry)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val json = JSONObject(manifestText)
            // The pack identity is its folder name (Unicode/Chinese supported).
            val rawId = json.optString("id").ifBlank { json.optString("name") }
            if (rawId.isBlank()) throw IllegalArgumentException("bad pack id")
            val id = WallpaperPack.sanitizeName(rawId)
            val typeStr = json.optString("type")

            val dir = File(baseDir, id)
            if (dir.exists()) dir.deleteRecursively()
            if (!dir.mkdirs()) throw IllegalArgumentException("cannot create pack dir")

            for (e in entries) {
                val relName = if (prefix.isEmpty()) {
                    e.name
                } else {
                    if (!e.name.startsWith(prefix)) {
                        throw IllegalArgumentException("mixed zip layout: " + e.name)
                    }
                    e.name.removePrefix(prefix)
                }
                val target = File(dir, relName)
                val canon = target.canonicalPath
                if (!canon.startsWith(dir.canonicalPath + File.separator)) {
                    throw IllegalArgumentException("unsafe path: " + e.name)
                }
                target.parentFile?.mkdirs()
                zf.getInputStream(e).use { input ->
                    target.outputStream().use { o -> input.copyTo(o) }
                }
            }

            // Referenced source must exist.
            val src = json.optString("source").ifEmpty { null }
            if ((typeStr == "image" || typeStr == "video") && (src == null || !File(dir, src).isFile)) {
                throw IllegalArgumentException("source asset missing")
            }

            // Generate a preview (image, rendered through the transform) or a
            // frame thumbnail (video) when the pack did not ship one.
            if (typeStr == "image") {
                val preview = File(dir, "preview.jpg")
                if (!preview.isFile) {
                    val fit = if (json.optString("fit") == "contain") FitMode.CONTAIN else FitMode.COVER
                    val t = json.optJSONObject("transform")
                    val scale = t?.optDouble("scale", 1.0)?.toFloat() ?: 1f
                    val rot = t?.optDouble("rotation", 0.0)?.toFloat() ?: 0f
                    val tx = t?.optDouble("tx", 0.0)?.toFloat() ?: 0f
                    val ty = t?.optDouble("ty", 0.0)?.toFloat() ?: 0f
                    val fill = WallpaperColors.parse(json.optString("fillColor"), 0xFF000000.toInt())
                    runCatching { generatePreview(dir, fit, scale, rot, tx, ty, fill) }
                }
            } else if (typeStr == "video") {
                val thumb = File(dir, "thumb.jpg")
                if (!thumb.isFile) {
                    runCatching { src?.let { makeVideoThumb(File(dir, it), thumb) } }
                }
            }
            return WallpaperPack.fromManifest(dir)
        }
    }

    // ── Manifest ───────────────────────────────────────────────────

    private fun writeManifest(
        dir: File,
        id: String,
        name: String,
        type: WallpaperType,
        source: String?
    ) {
        val transform = JSONObject()
            .put("scale", 1.0)
            .put("rotation", 0)
            .put("tx", 0)
            .put("ty", 0)
        val json = JSONObject()
            .put("id", id)
            .put("name", name)
            .put("version", 1)
            .put("type", type.name.lowercase())
            .put("source", source)
            .put("fit", "cover")
            .put("fillColor", "#FF000000")
            .put("transform", transform)
            .put("loop", true)
            .put("muted", true)
        val f = File(dir, "manifest.json")
        writeManifestFile(f, json)
    }

    /**
     * Atomically writes a manifest: writes to a `.tmp` sibling first, then
     * renames over the target (same directory → same filesystem, rename is
     * atomic). A crash mid-write can never leave a truncated manifest that
     * marks the pack `broken`; the rename also preserves the file owner/mode.
     */
    private fun writeManifestFile(mf: File, json: JSONObject) {
        val tmp = File(mf.parentFile, mf.name + ".tmp")
        tmp.writeText(json.toString(2), Charsets.UTF_8)
        if (!tmp.renameTo(mf)) {
            mf.delete()
            if (!tmp.renameTo(mf)) {
                tmp.delete()
                throw java.io.IOException("manifest atomic write failed")
            }
        }
    }

    // ── Image processing ───────────────────────────────────────────

    /** Re-encodes the imported image to <= MAX_RENDER_DIM (JPEG, PNG when alpha). */
    private fun reencodeImage(file: File) {
        try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return
            var bmp = BitmapFactory.decodeFile(
                file.path,
                BitmapFactory.Options().apply { inSampleSize = pickSample(bounds.outWidth, bounds.outHeight) }
            ) ?: return
            bmp = applyExifRotation(bmp, file)
            val s = minOf(1f, MAX_RENDER_DIM.toFloat() / maxOf(bmp.width, bmp.height))
            if (s < 1f) {
                val w = (bmp.width * s).toInt().coerceAtLeast(1)
                val h = (bmp.height * s).toInt().coerceAtLeast(1)
                val scaled = Bitmap.createScaledBitmap(bmp, w, h, true)
                if (scaled !== bmp) bmp.recycle()
                bmp = scaled
            }
            val tmp = File(file.parent, file.name + ".tmp")
            FileOutputStream(tmp).use { out ->
                if (bmp.hasAlpha()) {
                    bmp.compress(Bitmap.CompressFormat.PNG, 100, out)
                } else {
                    bmp.compress(Bitmap.CompressFormat.JPEG, 95, out)
                }
            }
            bmp.recycle()
            if (!tmp.renameTo(file)) {
                file.delete()
                tmp.renameTo(file)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "reencodeImage failed: " + t.message)
        }
    }

    private fun pickSample(w: Int, h: Int): Int {
        var sample = 1
        while (w / (sample * 2) >= MAX_RENDER_DIM || h / (sample * 2) >= MAX_RENDER_DIM) {
            sample *= 2
        }
        return sample
    }

    private fun applyExifRotation(bmp: Bitmap, file: File): Bitmap {
        return try {
            val ei = ExifInterface(file.path)
            when (ei.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                ExifInterface.ORIENTATION_ROTATE_90 -> rotate(bmp, 90f)
                ExifInterface.ORIENTATION_ROTATE_180 -> rotate(bmp, 180f)
                ExifInterface.ORIENTATION_ROTATE_270 -> rotate(bmp, 270f)
                else -> bmp
            }
        } catch (_: Throwable) {
            bmp
        }
    }

    private fun rotate(bmp: Bitmap, deg: Float): Bitmap {
        val m = Matrix().apply { postRotate(deg) }
        val out = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
        if (out !== bmp) bmp.recycle()
        return out
    }

    // ── Video thumbnail ────────────────────────────────────────────

    private fun makeVideoThumb(src: File, dst: File) {
        val mmr = MediaMetadataRetriever()
        try {
            mmr.setDataSource(src.path)
            val frame = mmr.getFrameAtTime(-1) ?: return
            val s = minOf(1f, THUMB_WIDTH.toFloat() / frame.width)
            val w = (frame.width * s).toInt().coerceAtLeast(1)
            val h = (frame.height * s).toInt().coerceAtLeast(1)
            val out = if (w == frame.width && h == frame.height) {
                frame
            } else {
                Bitmap.createScaledBitmap(frame, w, h, true).also { frame.recycle() }
            }
            FileOutputStream(dst).use { out.compress(Bitmap.CompressFormat.JPEG, 80, it) }
            if (out !== frame) out.recycle()
        } catch (t: Throwable) {
            Log.w(TAG, "makeVideoThumb failed: " + t.message)
        } finally {
            runCatching { mmr.release() }
        }
    }

    // ── Utils ──────────────────────────────────────────────────────

    /** Default wallpaper name from the file's display name (extension stripped). */
    private fun defaultName(context: Context, uri: Uri): String {
        val display = displayName(context, uri)
        val base = if (display != null) display.substringBeforeLast('.', display).trim() else ""
        val fallback = context.getString(R.string.wallpaper_default_name)
        return WallpaperPack.sanitizeName(base).ifEmpty { fallback }
    }

    /** Ensures a unique folder name by appending a counter on collision. */
    private fun uniqueName(baseDir: File, name: String): String {
        var candidate = name
        var i = 1
        while (File(baseDir, candidate).exists()) {
            candidate = "$name$i"
            i++
        }
        return candidate
    }

    private fun copyStream(context: Context, uri: Uri, dest: File): Boolean {
        return try {
            val input = context.contentResolver.openInputStream(uri)
                ?: run {
                    Log.w(TAG, "copyStream: openInputStream returned null uri=$uri")
                    return false
                }
            input.use { i ->
                dest.outputStream().use { o ->
                    var total = 0L
                    val buf = ByteArray(64 * 1024)
                    while (true) {
                        val n = i.read(buf)
                        if (n < 0) break
                        total += n
                        if (total > MAX_MEDIA_BYTES) {
                            Log.w(TAG, "copyStream: exceeds cap uri=$uri")
                            return false
                        }
                        o.write(buf, 0, n)
                    }
                }
            }
            true
        } catch (t: Throwable) {
            Log.w(TAG, "copyStream failed: " + t.message)
            false
        }
    }

    private fun displayName(context: Context, uri: Uri): String? {
        return try {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
        } catch (_: Throwable) {
            null
        }
    }

    private fun cleanup(dir: File): WallpaperPack? {
        dir.deleteRecursively()
        return null
    }
}
