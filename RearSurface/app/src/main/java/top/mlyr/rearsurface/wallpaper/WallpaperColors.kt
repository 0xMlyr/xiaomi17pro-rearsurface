package top.mlyr.rearsurface.wallpaper

/**
 * Color helpers for the wallpaper manifest format.
 */
object WallpaperColors {

    /**
     * Parses "#RRGGBB" or "#AARRGGBB" into an ARGB int. Anything malformed
     * (or a bare "#") falls back to [def]. Wraps both directions for the
     * manifest writer so values round-trip losslessly.
     */
    fun parse(hex: String, def: Int): Int {
        return try {
            when {
                hex.startsWith("#") && hex.length == 9 ->
                    hex.substring(1).toLong(16).toInt()
                hex.startsWith("#") && hex.length == 7 ->
                    0xFF000000.toInt() or hex.substring(1).toLong(16).toInt()
                else -> def
            }
        } catch (_: Throwable) {
            def
        }
    }

    /** Formats an ARGB int as "#AARRGGBB" (lowercase hex). */
    fun toHex(argb: Int): String {
        val a = (argb ushr 24) and 0xFF
        val r = (argb ushr 16) and 0xFF
        val g = (argb ushr 8) and 0xFF
        val b = argb and 0xFF
        return "#" + "%02X%02X%02X%02X".format(a, r, g, b)
    }
}
