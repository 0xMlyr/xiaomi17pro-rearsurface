package top.mlyr.rearsurface.wallpaper

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransformMathTest {

    private fun apply(values: FloatArray, x: Float, y: Float): Pair<Float, Float> {
        // Matches android.graphics.Matrix: x' = v0*x + v1*y + v2, y' = v3*x + v4*y + v5.
        val nx = values[0] * x + values[1] * y + values[2]
        val ny = values[3] * x + values[4] * y + values[5]
        return nx to ny
    }

    private fun assertNear(expected: Pair<Float, Float>, actual: Pair<Float, Float>, eps: Float = 0.001f) {
        assertEquals("x mismatch", expected.first, actual.first, eps)
        assertEquals("y mismatch", expected.second, actual.second, eps)
    }

    @Test
    fun `identity when source equals target and no transform`() {
        val v = TransformMath.compute(10f, 10f, 1f, 0f, 10f, 10f, 0f, 0f)
        assertNear(0f to 0f, apply(v, 0f, 0f))
        assertNear(10f to 10f, apply(v, 10f, 10f))
        assertNear(5f to 5f, apply(v, 5f, 5f))
    }

    @Test
    fun `cover crops overflow dimension and fills target`() {
        // 20x10 landscape into 10x10 square: height fills (scale 1), width cropped.
        val v = TransformMath.fitAndCompute(20f, 10f, 10f, 10f, FitMode.COVER, 1f, 0f, 0f, 0f)
        assertNear(-5f to 0f, apply(v, 0f, 0f))       // left edge outside target
        assertNear(15f to 10f, apply(v, 20f, 10f))    // right edge outside target
        assertNear(5f to 5f, apply(v, 10f, 5f))       // source center -> target center
    }

    @Test
    fun `contain fits inside and centers with blank margins`() {
        // 20x10 landscape into 10x10 square: scale 0.5, centered vertically.
        val v = TransformMath.fitAndCompute(20f, 10f, 10f, 10f, FitMode.CONTAIN, 1f, 0f, 0f, 0f)
        assertNear(0f to 2.5f, apply(v, 0f, 0f))
        assertNear(10f to 7.5f, apply(v, 20f, 10f))
        assertNear(5f to 5f, apply(v, 10f, 5f))
    }

    @Test
    fun `rotation 90 about center on square`() {
        val v = TransformMath.compute(10f, 10f, 1f, 90f, 10f, 10f, 0f, 0f)
        assertNear(10f to 0f, apply(v, 0f, 0f))       // TL -> TR
        assertNear(0f to 10f, apply(v, 10f, 10f))     // BR -> BL
        assertNear(5f to 5f, apply(v, 5f, 5f))        // center fixed
    }

    @Test
    fun `translation shifts content by normalized target fraction`() {
        // Move content right by half the target width.
        val v = TransformMath.fitAndCompute(10f, 10f, 10f, 10f, FitMode.CONTAIN, 1f, 0f, 0.5f, 0f)
        assertNear(5f to 0f, apply(v, 0f, 0f))
        assertNear(15f to 10f, apply(v, 10f, 10f))
    }

    @Test
    fun `invalid sizes degrade to identity`() {
        val v = TransformMath.compute(0f, 10f, 1f, 0f, 10f, 10f, 0f, 0f)
        assertTrue(v[0] == 1f && v[4] == 1f)
        assertNear(0f to 0f, apply(v, 0f, 0f))
    }

    @Test
    fun `array layout matches android Matrix setValues convention`() {
        // Identity: scale 1, no rotation, no translation.
        val v = TransformMath.fitAndCompute(10f, 10f, 10f, 10f, FitMode.COVER, 1f, 0f, 0f, 0f)
        assertEquals(1f, v[0], 0f)   // MSCALE_X
        assertEquals(0f, v[1], 0f)   // MSKEW_X
        assertEquals(0f, v[2], 0f)   // MTRANS_X
        assertEquals(0f, v[3], 0f)   // MSKEW_Y
        assertEquals(1f, v[4], 0f)   // MSCALE_Y
        assertEquals(0f, v[5], 0f)   // MTRANS_Y

        // Translation MUST land in MTRANS_X/MTRANS_Y (indices 2 and 5), never in
        // the perspective slots (6/7) — a regression here silently drops the
        // offset and shifts every wallpaper off its centered crop.
        val t = TransformMath.fitAndCompute(10f, 10f, 10f, 10f, FitMode.CONTAIN, 1f, 0f, 0.5f, 0f)
        assertEquals(5f, t[2], 0.001f)  // MTRANS_X = cx offset
        assertEquals(0f, t[5], 0.001f)  // MTRANS_Y = 0
        assertEquals(0f, t[6], 0f)      // MPERSP_0
        assertEquals(0f, t[7], 0f)      // MPERSP_1
        assertEquals(1f, t[8], 0f)      // MPERSP_2
    }
}
