package top.mlyr.rearsurface.ui.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.hardware.display.DisplayManager
import android.view.Display
import android.view.View
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Check
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.mlyr.rearsurface.R
import top.mlyr.rearsurface.SubScreenService
import top.mlyr.rearsurface.wallpaper.FunctionalWallpaperRegistry
import top.mlyr.rearsurface.wallpaper.ParamSchema
import top.mlyr.rearsurface.wallpaper.ParamType
import top.mlyr.rearsurface.wallpaper.WallpaperColors
import top.mlyr.rearsurface.wallpaper.WallpaperPack
import top.mlyr.rearsurface.wallpaper.WallpaperRepository
import top.mlyr.rearsurface.wallpaper.WallpaperType
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.util.Locale

/** Back-screen preview output size in pixels. */
private const val PREVIEW_W = 904
private const val PREVIEW_H = 572

/** Color swatches offered by the generic COLOR parameter control. */
private val COLOR_PALETTE = listOf(
    0xFFFFFFFF.toInt(), // white
    0xFFFA5A00.toInt(), // orange
    0xFF000000.toInt(), // black
    0xFF333333.toInt(), // dark gray
    0xFF4FC3F7.toInt(), // light blue
    0xFF1565C0.toInt(), // blue
    0xFF7B1FA2.toInt(), // purple
    0xFFF44336.toInt(), // red
    0xFF4CAF50.toInt(), // green
    0xFFFFEB3B.toInt(), // yellow
)

/**
 * Generic config screen for functional wallpaper packs. Builds a form from the
 * renderer's declared [ParamSchema] list (Kotlin renderers) — the same form
 * will also serve asset renderers later via their manifest params. Params are
 * the only editable part of a published pack (no from-scratch creation).
 */
@Composable
fun FunctionalConfigScreen(
    pack: WallpaperPack,
    bottomInnerPadding: Dp = 0.dp,
    onDone: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val schema = FunctionalWallpaperRegistry.schema(pack.renderer).orEmpty()

    var values by remember(pack.id) { mutableStateOf(loadParamValues(pack, schema)) }
    val previewView = remember { mutableStateOf<View?>(null) }

    /** Serializable params from the current form state (schema-driven). */
    fun buildParamsJson(): JSONObject {
        val json = JSONObject()
        schema.forEach { s ->
            val v = values[s.key]
            when (s.type) {
                ParamType.COLOR -> json.put(
                    s.key,
                    WallpaperColors.toHex(v as? Int ?: defaultValue(s) as Int)
                )
                ParamType.NUMBER -> json.put(
                    s.key,
                    ((v as? Float) ?: (defaultValue(s) as Number).toFloat()).toDouble()
                )
                ParamType.BOOLEAN -> json.put(s.key, v as? Boolean ?: defaultValue(s) as Boolean)
                ParamType.STRING -> json.put(s.key, v as? String ?: defaultValue(s) as String)
            }
        }
        return json
    }

    /** Params JSON string for the live preview; changes rebuild the renderer view. */
    val liveParamsJson = remember(values) { buildParamsJson().toString() }

    /** A code-constructed pack carrying the current form values, for the preview. */
    fun previewPack(): WallpaperPack = WallpaperPack(
        id = "preview",
        name = "preview",
        type = WallpaperType.FUNCTIONAL,
        renderer = pack.renderer,
        paramsJson = liveParamsJson,
    )

    fun reset() {
        values = LinkedHashMap(schema.associate { s ->
            s.key to defaultValue(s)
        })
    }

    fun save() {
        scope.launch {
            val json = buildParamsJson()
            val frame = capturePreview(previewView.value)
            val ok = withContext(Dispatchers.IO) {
                val updated = WallpaperRepository.updateParams(pack.id, json)
                if (updated && frame != null) {
                    // Refresh the on-disk preview so the gallery matches the
                    // edited render (functional packs generate it on save).
                    WallpaperRepository.savePreviewFrame(pack.id, frame)
                }
                updated
            }
            if (ok) {
                WallpaperRepository.setActive(pack.id)
                SubScreenService.requestHomePage()
                onDone()
            } else {
                Toast.makeText(
                    context,
                    context.getString(R.string.wallpaper_editor_save_failed),
                    Toast.LENGTH_SHORT,
                ).show()
            }
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(MiuixTheme.colorScheme.background),
    ) {
        // ── Top bar (below the status bar) ──────────────────────────
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .windowInsetsPadding(WindowInsets.statusBars)
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(text = stringResource(R.string.wallpaper_cancel), onClick = onDone)
            Text(
                text = stringResource(R.string.wallpaper_functional_config_title),
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                modifier = Modifier.weight(1f),
                textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onBackground,
            )
            TextButton(text = stringResource(R.string.wallpaper_editor_reset), onClick = ::reset)
            Spacer(Modifier.width(4.dp))
            Button(onClick = ::save) {
                Text(stringResource(R.string.wallpaper_editor_save))
            }
        }

        // ── Live preview (back-screen frame) ────────────────────────
        // Rebuilds the renderer whenever the form params change, so the user
        // sees the exact effect of every adjustment before saving.
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .aspectRatio(BackScreenAspect)
                .clip(RoundedCornerShape(BackScreenCornerRadius))
                .background(Color.Black)
                .border(
                    1.5.dp,
                    Color.White.copy(alpha = 0.6f),
                    RoundedCornerShape(BackScreenCornerRadius),
                ),
        ) {
            key(liveParamsJson) {
                AndroidView(
                    factory = { ctx ->
                        val dm = ctx.getSystemService(Context.DISPLAY_SERVICE) as? DisplayManager
                        val display = dm?.getDisplay(Display.DEFAULT_DISPLAY)
                        val r = FunctionalWallpaperRegistry.create(previewPack())
                        val v = r?.takeIf { display != null }?.createView(ctx, display!!) ?: View(ctx)
                        previewView.value = v
                        v
                    },
                    update = { v -> previewView.value = v },
                    modifier = Modifier.matchParentSize(),
                )
            }
            CameraOcclusionOverlay(modifier = Modifier.matchParentSize())
        }

        // ── Parameter form ──────────────────────────────────────────
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(18.dp),
        ) {
            if (schema.isEmpty()) {
                Text(
                    text = stringResource(R.string.wallpaper_functional_no_params),
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                    style = MiuixTheme.textStyles.body2,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            schema.forEach { s ->
                when (s.type) {
                    ParamType.COLOR -> ColorParamRow(
                        label = context.getString(s.labelRes),
                        value = values[s.key] as? Int ?: defaultValue(s) as Int,
                        onChange = { values = LinkedHashMap(values).apply { put(s.key, it) } },
                    )
                    ParamType.NUMBER -> NumberParamRow(
                        label = context.getString(s.labelRes),
                        value = (values[s.key] as? Float) ?: (defaultValue(s) as Number).toFloat(),
                        range = s.min..s.max,
                        onChange = { values = LinkedHashMap(values).apply { put(s.key, it) } },
                    )
                    ParamType.BOOLEAN -> BooleanParamRow(
                        label = context.getString(s.labelRes),
                        value = values[s.key] as? Boolean ?: defaultValue(s) as Boolean,
                        onChange = { values = LinkedHashMap(values).apply { put(s.key, it) } },
                    )
                    ParamType.STRING -> StringParamRow(
                        label = context.getString(s.labelRes),
                        value = values[s.key] as? String ?: defaultValue(s) as String,
                        onChange = { values = LinkedHashMap(values).apply { put(s.key, it) } },
                    )
                }
            }
        }

        Spacer(Modifier.height(bottomInnerPadding))
    }
}

/**
 * Captures the live preview view (already composed on screen) and scales it to
 * the back-screen size. Must run on the main thread (View.draw).
 */
private fun capturePreview(view: View?): Bitmap? {
    if (view == null || view.width <= 0 || view.height <= 0) return null
    return try {
        val src = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(src))
        if (src.width == PREVIEW_W && src.height == PREVIEW_H) src
        else Bitmap.createScaledBitmap(src, PREVIEW_W, PREVIEW_H, true)
    } catch (_: Throwable) {
        null
    }
}

/** Schema default for a param, normalized to the in-form value kind. */
private fun defaultValue(s: ParamSchema): Any = when (s.type) {
    ParamType.COLOR -> WallpaperColors.parse(s.default as String, 0xFF000000.toInt())
    ParamType.NUMBER -> (s.default as Number).toFloat()
    ParamType.BOOLEAN -> s.default as Boolean
    ParamType.STRING -> s.default as String
}

/** Loads the pack's current params, falling back to schema defaults. */
private fun loadParamValues(pack: WallpaperPack, schema: List<ParamSchema>): LinkedHashMap<String, Any> {
    val p = pack.params()
    return LinkedHashMap<String, Any>().apply {
        for (s in schema) {
            val raw = p?.opt(s.key)
            put(s.key, when (s.type) {
                ParamType.COLOR -> WallpaperColors.parse(
                    raw as? String ?: (s.default as String),
                    0xFF000000.toInt(),
                )
                ParamType.NUMBER -> (raw as? Number)?.toFloat() ?: (s.default as Number).toFloat()
                ParamType.BOOLEAN -> raw as? Boolean ?: (s.default as Boolean)
                ParamType.STRING -> raw as? String ?: (s.default as String)
            })
        }
    }
}

@Composable
private fun ColorParamRow(
    label: String,
    value: Int,
    onChange: (Int) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onBackground,
        )
        Spacer(Modifier.height(10.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            COLOR_PALETTE.forEach { c ->
                val selected = c == value
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(Color(c))
                        .border(
                            width = if (selected) 2.5.dp else 1.dp,
                            color = if (selected) {
                                MiuixTheme.colorScheme.primary
                            } else {
                                Color.White.copy(alpha = 0.4f)
                            },
                            shape = CircleShape,
                        )
                        .clickable { onChange(c) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        androidx.compose.foundation.Image(
                            imageVector = Icons.Rounded.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(
                                if (c == 0xFFFFFFFF.toInt()) Color.Black else Color.White
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NumberParamRow(
    label: String,
    value: Float,
    range: ClosedFloatingPointRange<Float>,
    onChange: (Float) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = label,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                color = MiuixTheme.colorScheme.onBackground,
            )
            Spacer(Modifier.weight(1f))
            Text(
                text = String.format(Locale.US, "%.1f", value),
                fontSize = 14.sp,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
        }
        Spacer(Modifier.height(4.dp))
        Slider(
            value = value.coerceIn(range),
            onValueChange = onChange,
            valueRange = range,
        )
    }
}

@Composable
private fun BooleanParamRow(
    label: String,
    value: Boolean,
    onChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = MiuixTheme.colorScheme.onBackground,
            modifier = Modifier.weight(1f),
        )
        Switch(checked = value, onCheckedChange = onChange)
    }
}

@Composable
private fun StringParamRow(
    label: String,
    value: String,
    onChange: (String) -> Unit,
) {
    TextField(
        value = value,
        onValueChange = onChange,
        label = label,
        modifier = Modifier.fillMaxWidth(),
    )
}
