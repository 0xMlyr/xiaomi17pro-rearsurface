package top.mlyr.rearsurface.ui.screen

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Share
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.mlyr.rearsurface.R
import top.mlyr.rearsurface.SubScreenService
import top.mlyr.rearsurface.wallpaper.WallpaperPack
import top.mlyr.rearsurface.wallpaper.WallpaperRepository
import top.mlyr.rearsurface.wallpaper.WallpaperType
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * Home tab: a gallery-style wallpaper picker for the rear display.
 *
 * Each pack is shown as a full preview page; tapping a pack applies it to the
 * back screen immediately (same process, so selection == live preview).
 * Import accepts a single image/video via the system photo picker, or a
 * resource-pack zip.
 */
@Composable
fun HomeScreen(bottomInnerPadding: Dp = 0.dp) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val packs by WallpaperRepository.packs.collectAsState()
    val activeId by WallpaperRepository.activeId.collectAsState()
    var busy by remember { mutableStateOf(false) }
    var pendingDelete by remember { mutableStateOf<WallpaperPack?>(null) }
    var editingPack by remember { mutableStateOf<WallpaperPack?>(null) }
    var editingConfigPack by remember { mutableStateOf<WallpaperPack?>(null) }
    var pendingExport by remember { mutableStateOf<WallpaperPack?>(null) }

    val mediaPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            startImport(context, scope, uri, zip = false, onBusy = { busy = it }, onImageImported = { editingPack = it })
        }
    }
    val zipPicker = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri != null) {
            startImport(context, scope, uri, zip = true, onBusy = { busy = it }, onImageImported = { editingPack = it })
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/zip")
    ) { uri ->
        val pack = pendingExport
        pendingExport = null
        if (uri != null && pack != null) {
            scope.launch {
                val ok = withContext(Dispatchers.IO) { WallpaperRepository.exportPack(pack.id, uri) }
                if (!ok) {
                    Toast.makeText(
                        context,
                        context.getString(R.string.wallpaper_export_failed),
                        Toast.LENGTH_SHORT,
                    ).show()
                }
            }
        }
    }

    val importMedia = {
        mediaPicker.launch(
            PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)
        )
    }
    val importZip = { zipPicker.launch("application/zip") }

    val onExport = { pack: WallpaperPack ->
        pendingExport = pack
        exportLauncher.launch(pack.name + ".zip")
    }

    if (editingPack != null) {
        WallpaperEditorScreen(
            pack = editingPack!!,
            bottomInnerPadding = bottomInnerPadding,
            onDone = { editingPack = null },
        )
        return
    }

    if (editingConfigPack != null) {
        FunctionalConfigScreen(
            pack = editingConfigPack!!,
            bottomInnerPadding = bottomInnerPadding,
            onDone = { editingConfigPack = null },
        )
        return
    }

    Scaffold(
        topBar = { TopAppBar(title = stringResource(R.string.app_name)) },
        contentWindowInsets = WindowInsets.systemBars,
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding)) {
            if (packs.isEmpty()) {
                EmptyWallpaperState(
                    onImportMedia = importMedia,
                    onImportZip = importZip,
                )
            } else {
                val pagerState = rememberPagerState(
                    initialPage = packs.indexOfFirst { it.id == activeId }.coerceAtLeast(0)
                ) { packs.size }
                LaunchedEffect(activeId) {
                    val idx = packs.indexOfFirst { it.id == activeId }
                    if (idx >= 0 && idx != pagerState.currentPage) {
                        pagerState.scrollToPage(idx)
                    }
                }
                Column(Modifier.fillMaxSize()) {
                    HorizontalPager(
                        state = pagerState,
                        modifier = Modifier.weight(1f)
                    ) { page ->
                        val pack = packs[page]
                        WallpaperPreviewCard(
                            pack = pack,
                            active = pack.id == activeId,
                            onApply = {
                                // Re-applying the already-active pack would tear
                                // down and re-create the page (flicker); only
                                // request a render when the selection changes.
                                val wasActive = WallpaperRepository.activeId.value == pack.id
                                WallpaperRepository.setActive(pack.id)
                                if (!wasActive) SubScreenService.requestHomePage()
                            },
                            onEdit = {
                                when (pack.type) {
                                    WallpaperType.IMAGE -> editingPack = pack
                                    WallpaperType.FUNCTIONAL -> editingConfigPack = pack
                                    else -> {}
                                }
                            },
                            onExport = { onExport(pack) },
                            onDelete = { pendingDelete = pack },
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 16.dp, vertical = 8.dp),
                        )
                    }
                    ImportBar(
                        onImportMedia = importMedia,
                        onImportZip = importZip,
                        enabled = !busy,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp)
                            .padding(bottom = bottomInnerPadding + 8.dp),
                    )
                }
            }
            if (busy) {
                Box(Modifier.align(Alignment.Center)) {
                    BusyOverlay()
                }
            }
        }
    }

    pendingDelete?.let { pack ->
        DeleteConfirmDialog(
            pack = pack,
            onConfirm = {
                scope.launch {
                    busy = true
                    val wasActive = pack.id == activeId
                    withContext(Dispatchers.IO) { WallpaperRepository.delete(pack.id) }
                    busy = false
                    if (wasActive) SubScreenService.requestHomePage()
                }
                pendingDelete = null
            },
            onDismiss = { pendingDelete = null },
        )
    }
}

@Composable
private fun WallpaperPreviewCard(
    pack: WallpaperPack,
    active: Boolean,
    onApply: () -> Unit,
    onEdit: () -> Unit,
    onExport: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val thumb = packThumbnail(pack)
    Box(modifier = modifier) {
        // Back-screen-aspect (904:572) preview box, centered — shows the pack
        // exactly as it appears on the rear display (preview.jpg is rendered
        // through the same transform).
        Box(
            modifier = Modifier
                .align(Alignment.Center)
                .fillMaxWidth()
                .aspectRatio(904f / 572f)
                .clip(RoundedCornerShape(BackScreenCornerRadius))
                .background(MiuixTheme.colorScheme.surface)
                .clickable(enabled = !pack.broken, onClick = onApply)
        ) {
            if (thumb != null) {
                Image(
                    bitmap = thumb.asImageBitmap(),
                    contentDescription = pack.name,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            } else {
                // No preview image (e.g. functional packs without a shipped
                // preview.jpg): show the pack name so the card stays readable.
                Box(
                    modifier = Modifier.fillMaxSize().background(Color(0xFF141414)),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = pack.name.ifEmpty { "?" },
                        color = Color.White.copy(alpha = 0.7f),
                        fontSize = 26.sp,
                        fontWeight = FontWeight.Bold,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        modifier = Modifier.padding(16.dp),
                    )
                }
            }
            Row(
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .fillMaxWidth()
                    .background(Color.Black.copy(alpha = 0.55f))
                    .padding(horizontal = 16.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = pack.name,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 15.sp,
                    maxLines = 1,
                    modifier = Modifier.weight(1f),
                )
                if (pack.broken) {
                    Text(
                        text = stringResource(R.string.wallpaper_broken),
                        color = Color(0xFFFFB74D),
                        fontSize = 12.sp,
                    )
                } else if (active) {
                    Text(
                        text = stringResource(R.string.wallpaper_active),
                        color = Color(0xFF4FC3F7),
                        fontSize = 12.sp,
                    )
                }
            }
            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (pack.type == WallpaperType.IMAGE || pack.type == WallpaperType.FUNCTIONAL) {
                    ActionButton(
                        icon = Icons.Rounded.Edit,
                        contentDesc = stringResource(R.string.wallpaper_edit),
                        onClick = onEdit,
                    )
                }
                if (!pack.isBuiltin) {
                    ActionButton(
                        icon = Icons.Rounded.Share,
                        contentDesc = stringResource(R.string.wallpaper_export),
                        onClick = onExport,
                    )
                    ActionButton(
                        icon = Icons.Rounded.Delete,
                        contentDesc = stringResource(R.string.wallpaper_delete),
                        onClick = onDelete,
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    contentDesc: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(50))
            .background(Color.Black.copy(alpha = 0.5f))
            .clickable(onClick = onClick)
            .padding(10.dp),
    ) {
        Image(
            imageVector = icon,
            contentDescription = contentDesc,
            colorFilter = androidx.compose.ui.graphics.ColorFilter.tint(Color.White),
        )
    }
}

@Composable
private fun EmptyWallpaperState(
    onImportMedia: () -> Unit,
    onImportZip: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            text = stringResource(R.string.wallpaper_empty),
            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            style = MiuixTheme.textStyles.body2,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(24.dp))
        ImportBar(
            onImportMedia = onImportMedia,
            onImportZip = onImportZip,
            enabled = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ImportBar(
    onImportMedia: () -> Unit,
    onImportZip: () -> Unit,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Row(modifier = modifier, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(onClick = onImportMedia, enabled = enabled, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.wallpaper_import_media))
        }
        Button(onClick = onImportZip, enabled = enabled, modifier = Modifier.weight(1f)) {
            Text(stringResource(R.string.wallpaper_import_zip))
        }
    }
}

@Composable
private fun BusyOverlay(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(12.dp))
            .background(Color.Black.copy(alpha = 0.6f))
            .padding(16.dp),
    ) {
        Text(
            text = stringResource(R.string.wallpaper_importing),
            color = Color.White,
        )
    }
}

@Composable
private fun DeleteConfirmDialog(
    pack: WallpaperPack,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    Dialog(onDismissRequest = onDismiss) {
        Card(modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp)) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = stringResource(R.string.wallpaper_delete_title),
                    fontSize = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = MiuixTheme.colorScheme.onBackground,
                )
                Text(
                    text = stringResource(R.string.wallpaper_delete_confirm, pack.name),
                    style = MiuixTheme.textStyles.body2,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(text = stringResource(R.string.wallpaper_cancel), onClick = onDismiss)
                    Spacer(Modifier.width(8.dp))
                    Button(onClick = onConfirm) {
                        Text(stringResource(R.string.wallpaper_delete))
                    }
                }
            }
        }
    }
}

/** Decodes the pack preview (or thumbnail fallback) off the main thread. */
@Composable
private fun packThumbnail(pack: WallpaperPack): Bitmap? {
    var bmp by remember(pack.id) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(pack.id) {
        bmp = withContext(Dispatchers.IO) {
            val f = pack.previewFile() ?: pack.thumbFile() ?: return@withContext null
            runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(f.path, bounds)
                var sample = 1
                while (bounds.outWidth / (sample * 2) >= 720 || bounds.outHeight / (sample * 2) >= 720) {
                    sample *= 2
                }
                BitmapFactory.decodeFile(f.path, BitmapFactory.Options().apply { inSampleSize = sample })
            }.getOrNull()
        }
    }
    return bmp
}

/**
 * Runs an import off the main thread. A media-picked image opens the editor
 * (onImageImported); everything else (video, zip pack) applies immediately.
 */
private fun startImport(
    context: Context,
    scope: CoroutineScope,
    uri: Uri,
    zip: Boolean,
    onBusy: (Boolean) -> Unit,
    onImageImported: (WallpaperPack) -> Unit,
) {
    scope.launch {
        onBusy(true)
        val pack = withContext(Dispatchers.IO) {
            if (zip) WallpaperRepository.importZip(uri) else WallpaperRepository.importMedia(uri)
        }
        onBusy(false)
        if (pack == null) {
            Toast.makeText(
                context,
                context.getString(R.string.wallpaper_import_failed),
                Toast.LENGTH_SHORT,
            ).show()
        } else if (!zip && pack.type == WallpaperType.IMAGE) {
            onImageImported(pack)
        } else {
            WallpaperRepository.setActive(pack.id)
            SubScreenService.requestHomePage()
        }
    }
}
