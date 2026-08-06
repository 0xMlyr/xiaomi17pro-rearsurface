package top.mlyr.rearsurface.wallpaper

import kotlin.math.cos
import kotlin.math.sin

/**
 * Pure affine-transform math shared by the image renderer, the video renderer
 * and (later) the wallpaper editor. No android.graphics.Matrix here so the
 * results are JVM unit-testable.
 *
 * The returned array is in android.graphics.Matrix.setValues() layout
 * (row-major point transform, last row perspective 0,0,1):
 *   values = [MSCALE_X, MSKEW_X, MTRANS_X, MSKEW_Y, MSCALE_Y, MTRANS_Y, 0, 0, 1]
 *   x' = values[0]*x + values[1]*y + values[2]
 *   y' = values[3]*x + values[4]*y + values[5]
 *
 * Model: the source rect (0,0)-(sw,sh) is first translated so its center sits
 * at the origin, then scaled by `scale`, rotated by `rotationDeg` around that
 * center, then translated so the rotated center lands at the target center
 * plus the normalized offset (tx,ty) * target size. The fit scale is applied
 * first so the resulting scale = fitScale * userScale.
 */
object TransformMath {

    /** Identity matrix (source maps 1:1 onto target). */
    fun identity(): FloatArray = floatArrayOf(
        1f, 0f, 0f,
        0f, 1f, 0f,
        0f, 0f, 1f
    )

    /**
     * Core: compose the transform with an already-computed scale.
     *
     * @param sw,sh source rect size (pixels)
     * @param scale the final scale factor (fit scale already applied by caller)
     * @param rotationDeg rotation around the source center (degrees, clockwise)
     * @param tw,th target rect size (pixels)
     * @param tx,ty translation in target-normalized units (fraction of tw/th)
     */
    fun compute(
        sw: Float,
        sh: Float,
        scale: Float,
        rotationDeg: Float,
        tw: Float,
        th: Float,
        tx: Float,
        ty: Float
    ): FloatArray {
        if (sw <= 0f || sh <= 0f || tw <= 0f || th <= 0f) return identity()
        val s = scale
        val cx = tw / 2f + tx * tw
        val cy = th / 2f + ty * th
        val rad = Math.toRadians(rotationDeg.toDouble())
        val cos = cos(rad).toFloat()
        val sin = sin(rad).toFloat()

        // M = T(cx,cy) * R(rot) * S(s) * T(-sw/2,-sh/2)
        val m11 = s * cos
        val m12 = -s * sin
        val m21 = s * sin
        val m22 = s * cos
        val m13 = cx - s * (cos * sw / 2f - sin * sh / 2f)
        val m23 = cy - s * (sin * sw / 2f + cos * sh / 2f)

        // android.graphics.Matrix.setValues() layout (row-major point transform):
        //   x' = v[0]*x + v[1]*y + v[2]      (MSCALE_X, MSKEW_X, MTRANS_X)
        //   y' = v[3]*x + v[4]*y + v[5]      (MSKEW_Y, MSCALE_Y, MTRANS_Y)
        //   last row = perspective (0,0,1).
        return floatArrayOf(
            m11, m12, m13,
            m21, m22, m23,
            0f, 0f, 1f
        )
    }

    /**
     * Convenience for content without rotation metadata (images): computes the
     * fit scale from the source and target sizes, then delegates to [compute].
     */
    fun fitAndCompute(
        sw: Float,
        sh: Float,
        tw: Float,
        th: Float,
        fit: FitMode,
        userScale: Float,
        rotationDeg: Float,
        tx: Float,
        ty: Float
    ): FloatArray {
        if (sw <= 0f || sh <= 0f || tw <= 0f || th <= 0f) return identity()
        val fitScale = when (fit) {
            FitMode.COVER -> maxOf(tw / sw, th / sh)
            FitMode.CONTAIN -> minOf(tw / sw, th / sh)
        }
        return compute(sw, sh, fitScale * userScale, rotationDeg, tw, th, tx, ty)
    }
}
