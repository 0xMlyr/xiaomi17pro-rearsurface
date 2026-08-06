package top.mlyr.rearsurface.wallpaper

/**
 * The three wallpaper pack content kinds.
 *
 * - IMAGE: a single static image rendered on the rear display.
 * - VIDEO: a looping muted video rendered live (no pre-baked transcoding).
 * - FUNCTIONAL: a built-in code renderer (e.g. the pixel clock), referenced by
 *   the pack's `renderer` key; external packs never ship code.
 */
enum class WallpaperType {
    IMAGE,
    VIDEO,
    FUNCTIONAL
}

/**
 * How the source content is fitted into the target frame before the user
 * transform (scale / rotation / translation) is applied.
 *
 * - COVER: fill the whole frame, cropping overflow (no blank regions).
 * - CONTAIN: fit entirely inside the frame, leaving blank regions that are
 *   painted with the pack's fill color.
 */
enum class FitMode {
    COVER,
    CONTAIN
}
