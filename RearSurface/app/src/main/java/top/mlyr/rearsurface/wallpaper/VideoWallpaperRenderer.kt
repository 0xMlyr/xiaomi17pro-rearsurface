package top.mlyr.rearsurface.wallpaper

import android.content.Context
import android.graphics.Matrix
import android.graphics.SurfaceTexture
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.util.Log
import android.view.Display
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import java.io.File

/**
 * Live video renderer: MediaPlayer (loop, muted) on a TextureView, with the
 * pack's fit/scale/rotation/translate applied via TextureView.setTransform.
 *
 * No transcoding: the "unbounded blank + fill color" effect is just the fill
 * color FrameLayout showing through around the transformed video, and the
 * video's rotation metadata is folded into the same TransformMath the image
 * renderer uses, so every content kind shares one transform model.
 */
class VideoWallpaperRenderer(private val pack: WallpaperPack) : WallpaperRenderer {

    private companion object {
        private const val TAG = "VideoWallpaperRenderer"
    }

    private var player: MediaPlayer? = null
    private var textureView: TextureView? = null
    private var rotationMeta = 0
    private var prepared = false
    private var released = false
    private var desiredPlaying = true

    override fun createView(context: Context, display: Display): View {
        val src = pack.resolveAsset(pack.source)
        if (src == null) {
            return FrameLayout(context).apply { setBackgroundColor(pack.fillColor) }
        }
        rotationMeta = readRotation(src)

        val root = FrameLayout(context).apply { setBackgroundColor(pack.fillColor) }
        val tv = TextureView(context)
        textureView = tv
        root.addView(tv, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT,
            FrameLayout.LayoutParams.MATCH_PARENT
        ))

        val mp = MediaPlayer()
        player = mp
        mp.isLooping = pack.loop
        if (pack.muted) {
            mp.setVolume(0f, 0f)
        }

        tv.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                applyTransform()
                if (!released) {
                    mp.setSurface(Surface(surface))
                    if (prepared && desiredPlaying) {
                        runCatching { mp.start() }
                    }
                }
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) {
                // This reports the SurfaceTexture buffer size, which follows the
                // TextureView's own size (TextureView resizes the buffer to its
                // bounds). The transform must therefore map the buffer == view
                // size, which the size-based fit below already accounts for.
                applyTransform()
            }

            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean {
                if (!released) {
                    runCatching { mp.setSurface(null) }
                }
                return true
            }

            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) {}
        }

        mp.setOnPreparedListener { m ->
            prepared = true
            Log.i(TAG, "render video id=" + pack.id + " " + m.videoWidth + "x" + m.videoHeight
                    + " rotationMeta=" + rotationMeta + " src=" + src.path)
            applyTransform()
            if (desiredPlaying) {
                runCatching { m.start() }
            }
        }
        mp.setOnErrorListener { m, what, extra ->
            Log.w(TAG, "render video id=" + pack.id + ": MediaPlayer error what=" + what
                    + " extra=" + extra + " src=" + src.path)
            true
        }
        try {
            mp.setDataSource(src.path)
            mp.prepareAsync()
        } catch (t: Throwable) {
            release()
        }
        return root
    }

    override fun onDisplayStateChanged(on: Boolean) {
        desiredPlaying = on
        if (released) return
        if (on) {
            if (prepared) runCatching { player?.start() }
        } else {
            runCatching { player?.pause() }
        }
    }

    override fun onDetach() {
        release()
    }

    private fun release() {
        if (released) return
        released = true
        prepared = false
        runCatching { player?.stop() }
        runCatching { player?.release() }
        player = null
        textureView = null
    }

    private fun applyTransform() {
        val tv = textureView ?: return
        val parent = tv.parent as? View ?: return
        val rootW = parent.width
        val rootH = parent.height
        if (rootW <= 0 || rootH <= 0) return
        val mp = player ?: return
        val codedW = mp.videoWidth
        val codedH = mp.videoHeight
        if (codedW <= 0 || codedH <= 0) return
        // A portrait-coded frame (codedH > codedW) carrying 90/270 rotation
        // metadata is already in its display orientation on this ROM — the
        // encoder baked the rotation into the pixel dimensions but kept the
        // metadata. Rotating it again would turn a portrait video sideways.
        val portraitCoded = codedH > codedW
        val effectiveMeta = if (portraitCoded && rotationMeta % 180 == 90) 0 else rotationMeta
        val rotated90 = effectiveMeta % 180 == 90
        val effW = if (rotated90) codedH.toFloat() else codedW.toFloat()
        val effH = if (rotated90) codedW.toFloat() else codedH.toFloat()

        // Fit the rotated content to the root, then size the TextureView to the
        // content's display size (centered in the fill-color root, clipped to
        // its bounds). The surface buffer follows the TextureView size.
        val fitScale = when (pack.fit) {
            FitMode.COVER -> maxOf(rootW / effW, rootH / effH)
            FitMode.CONTAIN -> minOf(rootW / effW, rootH / effH)
        }
        val tw = effW * fitScale * pack.scale
        val th = effH * fitScale * pack.scale

        val newLp = FrameLayout.LayoutParams(
            tw.toInt().coerceAtLeast(1), th.toInt().coerceAtLeast(1)
        ).apply { gravity = android.view.Gravity.CENTER }
        val oldLp = tv.layoutParams
        if (oldLp == null || oldLp.width != newLp.width || oldLp.height != newLp.height) {
            tv.layoutParams = newLp
            tv.requestLayout()
        }

        // The buffer holds the video STRETCHED to the TextureView size (this ROM
        // never resizes the buffer to the coded dimensions). So the transform
        // maps buffer -> coded -> rotate -> fit-scale -> centre:
        //   M = T(tw/2 - cw/2, th/2 - ch/2) * S(tw/effW) * R(rot) * T(-cw/2,-ch/2) * diag(cw/tw, ch/th)
        val rotation = pack.rotationDeg + effectiveMeta
        val matrix = Matrix()
        matrix.postScale(codedW / tw, codedH / th)                          // un-stretch buffer -> coded
        matrix.postRotate(rotation, codedW / 2f, codedH / 2f)               // rotate about coded centre
        matrix.postScale(tw / effW, tw / effW, codedW / 2f, codedH / 2f)    // fit (uniform)
        matrix.postTranslate(tw / 2f - codedW / 2f, th / 2f - codedH / 2f)
        Log.d(TAG, "transform root=" + rootW + "x" + rootH
                + " tv=" + tw.toInt() + "x" + th.toInt()
                + " coded=" + codedW + "x" + codedH
                + " rotMeta=" + rotationMeta + " effRot=" + rotation
                + " eff=" + effW.toInt() + "x" + effH.toInt()
                + " fit=" + pack.fit)
        tv.setTransform(matrix)
    }

    private fun readRotation(file: File): Int {
        return try {
            val mmr = MediaMetadataRetriever()
            try {
                mmr.setDataSource(file.path)
                mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)
                    ?.toIntOrNull() ?: 0
            } finally {
                runCatching { mmr.release() }
            }
        } catch (_: Throwable) {
            0
        }
    }
}
