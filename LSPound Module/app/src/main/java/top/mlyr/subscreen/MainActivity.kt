package top.mlyr.subscreen

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Message
import android.os.Messenger
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger

class MainActivity : ComponentActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        startForegroundService(Intent(this, SubScreenService::class.java))

        setContent {
            MaterialTheme(
                colorScheme = if (isSystemInDarkTheme()) darkColorScheme() else lightColorScheme()
            ) {
                MainScreen(
                    onSleep = {
                        sendBroadcast(Intent("top.mlyr.subscreen.EVENT_USER_DOUBLE_CLICK"))
                    },
                    onWake = {
                        sendBroadcast(Intent("top.mlyr.subscreen.EVENT_USER_DOUBLE_CLICK"))
                    },
                    onBrightnessChanged = { value, fromUser ->
                        if (fromUser) {
                            val i = Intent("top.mlyr.subscreen.BRIGHTNESS")
                            i.putExtra("value", value)
                            sendBroadcast(i)
                        }
                    },
                    onAutoBrightnessChanged = { enable ->
                        val i = Intent("top.mlyr.subscreen.AUTO_BRIGHTNESS")
                        i.putExtra("enable", enable)
                        sendBroadcast(i)
                    },
                    onKeepAwakeChanged = { on ->
                        val i = Intent(this@MainActivity, SubScreenService::class.java)
                        i.putExtra("keepAwake", on)
                        startService(i)
                    }
                )
            }
        }
    }
}

@Composable
fun MainScreen(
    onSleep: () -> Unit,
    onWake: () -> Unit,
    onBrightnessChanged: (Float, Boolean) -> Unit,
    onAutoBrightnessChanged: (Boolean) -> Unit,
    onKeepAwakeChanged: (Boolean) -> Unit
) {
    var brightness by remember { mutableStateOf(0.5f) }
    var isDragging by remember { mutableStateOf(false) }
    val animatedBrightness by animateFloatAsState(
        targetValue = brightness,
        animationSpec = if (isDragging) snap() else tween(durationMillis = 1600),
        label = "brightness"
    )
    var autoBrightness by remember { mutableStateOf(true) }
    var keepAwake by remember { mutableStateOf(false) }

    val context = LocalContext.current

    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    DisposableEffect(Unit) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: android.content.Context, i: android.content.Intent) {
                if (i.action == "top.mlyr.subscreen.CURRENT_BRIGHTNESS") {
                    val v = i.getFloatExtra("value", 0.5f)
                    if (v >= 0f && v <= 1f) brightness = v
                }
            }
        }
        val f = android.content.IntentFilter().apply {
            addAction("top.mlyr.subscreen.CURRENT_BRIGHTNESS")
        }
        context.registerReceiver(receiver, f, android.content.Context.RECEIVER_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }

    val requestIdCounter = remember { AtomicInteger(0) }
    val handler = remember {
        object : Handler(Looper.getMainLooper()) {
            override fun handleMessage(msg: Message) {
                when (msg.what) {
                    1 -> {
                        val v = msg.data.getFloat("brightness", 0.5f)
                        if (v in 0f..1f) brightness = v
                    }
                }
            }
        }
    }
    val messenger = remember { Messenger(handler) }

    // ── Real-time rear touch log (exploration) ───────────────────
    val touchLog = remember { mutableStateListOf<String>() }

    DisposableEffect(Unit) {
        val receiver = object : android.content.BroadcastReceiver() {
            override fun onReceive(ctx: android.content.Context, i: android.content.Intent) {
                if (i.action == "top.mlyr.subscreen.GESTURE_EVENT") {
                    val line = formatGestureLine(i) ?: return
                    touchLog.add(0, line)
                    while (touchLog.size > 300) touchLog.removeAt(touchLog.size - 1)
                }
            }
        }
        val f = android.content.IntentFilter().apply {
            addAction("top.mlyr.subscreen.GESTURE_EVENT")
        }
        context.registerReceiver(receiver, f, android.content.Context.RECEIVER_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.surface
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(8.dp))

            Text(
                text = "背屏",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center
            )

            Text(
                text = "Xiaomi 17 Pro 背屏控制",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(Modifier.height(24.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Auto Brightness", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = autoBrightness,
                    onCheckedChange = {
                        autoBrightness = it
                        onAutoBrightnessChanged(it)
                        val bi = Intent("top.mlyr.subscreen.GET_BRIGHTNESS")
                        bi.putExtra("replyTo", messenger)
                        bi.putExtra("requestId", requestIdCounter.incrementAndGet())
                        context.sendBroadcast(bi)
                    }
                )
            }

            if (!autoBrightness) {
                Spacer(Modifier.height(8.dp))

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Brightness",
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.width(90.dp)
                    )
                    var wakeFired by remember { mutableStateOf(false) }
                    Slider(
                        value = animatedBrightness,
                        onValueChange = { v ->
                            if (!wakeFired) {
                                onWake()
                                wakeFired = true
                            }
                            isDragging = true
                            brightness = v
                            onBrightnessChanged(v, true)
                        },
                        onValueChangeFinished = {
                            wakeFired = false
                            isDragging = false
                        },
                        valueRange = 0f..1f,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("Keep Awake", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = keepAwake,
                    onCheckedChange = {
                        keepAwake = it
                        onKeepAwakeChanged(it)
                    }
                )
            }

            Spacer(Modifier.height(8.dp))

            val prefs = context.getSharedPreferences("subdashboard", android.content.Context.MODE_PRIVATE)
            var coverBlock by remember {
                mutableStateOf(prefs.getBoolean("cover_block", true))
            }

            // Sync initial value with the hook on app start
            LaunchedEffect(Unit) {
                val i = Intent("top.mlyr.subscreen.COVER_BLOCK")
                i.putExtra("block", coverBlock)
                context.sendBroadcast(i)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("禁用背屏保护", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = coverBlock,
                    onCheckedChange = {
                        coverBlock = it
                        prefs.edit().putBoolean("cover_block", it).apply()
                        val i = Intent("top.mlyr.subscreen.COVER_BLOCK")
                        i.putExtra("block", it)
                        context.sendBroadcast(i)
                    }
                )
            }

            Spacer(Modifier.height(8.dp))

            var keeperEnabled by remember {
                mutableStateOf(prefs.getBoolean("keeper_enabled", false))
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("进程保护", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = keeperEnabled,
                    onCheckedChange = {
                        keeperEnabled = it
                        prefs.edit().putBoolean("keeper_enabled", it).apply()
                        val i = Intent(context, SubScreenService::class.java)
                        i.putExtra("keeper", it)
                        context.startService(i)
                    }
                )
            }

            Spacer(Modifier.height(8.dp))

            var gestureEnabled by remember {
                mutableStateOf(prefs.getBoolean("gesture_enabled", false))
            }

            // Sync initial value with state machine on app start.
            LaunchedEffect(Unit) {
                val i = Intent(context, SubScreenService::class.java)
                i.putExtra("gesture", gestureEnabled)
                context.startService(i)
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("背屏手势", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = gestureEnabled,
                    onCheckedChange = {
                        gestureEnabled = it
                        prefs.edit().putBoolean("gesture_enabled", it).apply()
                        val i = Intent(context, SubScreenService::class.java)
                        i.putExtra("gesture", it)
                        context.startService(i)
                        touchLog.add(0, if (it) "—— 手势捕获已开启 ——" else "—— 手势捕获已关闭 ——")
                    }
                )
            }

            Spacer(Modifier.height(8.dp))

            var gestureGain by remember {
                mutableStateOf(prefs.getFloat("gesture_gain", 1.0f))
            }
            var gestureInvertX by remember {
                mutableStateOf(prefs.getBoolean("gesture_invert_x", false))
            }
            var gestureInvertY by remember {
                mutableStateOf(prefs.getBoolean("gesture_invert_y", false))
            }

            // Sync tuning params to system_server on app start.
            LaunchedEffect(Unit) {
                sendGestureConfig(context, gestureGain, gestureInvertX, gestureInvertY)
            }

            Text(
                text = "背屏手势参数",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "映射增益",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.width(90.dp)
                )
                Slider(
                    value = gestureGain,
                    onValueChange = { gestureGain = it },
                    onValueChangeFinished = {
                        prefs.edit().putFloat("gesture_gain", gestureGain).apply()
                        sendGestureConfig(context, gestureGain, gestureInvertX, gestureInvertY)
                    },
                    valueRange = 0.5f..3.0f,
                    modifier = Modifier.weight(1f)
                )
                Text(
                    text = String.format(Locale.US, "%.1f", gestureGain),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.width(40.dp)
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("左右映射翻转", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = gestureInvertX,
                    onCheckedChange = {
                        gestureInvertX = it
                        prefs.edit().putBoolean("gesture_invert_x", it).apply()
                        sendGestureConfig(context, gestureGain, gestureInvertX, gestureInvertY)
                    }
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("上下映射翻转", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = gestureInvertY,
                    onCheckedChange = {
                        gestureInvertY = it
                        prefs.edit().putBoolean("gesture_invert_y", it).apply()
                        sendGestureConfig(context, gestureGain, gestureInvertX, gestureInvertY)
                    }
                )
            }

            Spacer(Modifier.height(8.dp))

            Text(
                text = "实时触摸日志",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(Modifier.height(4.dp))

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color(0xFF0A0A0A))
                    .padding(8.dp)
            ) {
                if (touchLog.isEmpty()) {
                    Text(
                        text = "开启背屏手势后，在背屏上滑动以捕获触摸事件",
                        color = Color(0xFF757575),
                        fontSize = 12.sp,
                        fontFamily = FontFamily.Monospace
                    )
                } else {
                    Text(
                        text = touchLog.joinToString("\n") { it },
                        color = Color(0xFF00E676),
                        fontSize = 11.sp,
                        fontFamily = FontFamily.Monospace,
                        lineHeight = 14.sp,
                        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                    )
                }
            }

            Spacer(Modifier.height(4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                TextButton(onClick = { touchLog.clear() }) {
                    Text("清空日志")
                }
            }

            Spacer(Modifier.height(8.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        onSleep()
                        scope.launch { snackbarHostState.showSnackbar("ToSleep sent") }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("ToSleep")
                }
                Button(
                    onClick = {
                        onWake()
                        scope.launch { snackbarHostState.showSnackbar("WakeUp sent") }
                    },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("WakeUp")
                }
            }

            Spacer(Modifier.height(8.dp))

            Spacer(Modifier.height(20.dp))
        }
    }
}

/** Sends gesture tuning params to system_server's gesture service. */
private fun sendGestureConfig(
    context: android.content.Context,
    gain: Float,
    invertX: Boolean,
    invertY: Boolean
) {
    val i = Intent("top.mlyr.subscreen.GESTURE_CONFIG")
    i.putExtra("gain", gain)
    i.putExtra("invertX", invertX)
    i.putExtra("invertY", invertY)
    context.sendBroadcast(i)
}

/** Formats a GESTURE_EVENT broadcast into a log line. */
private fun formatGestureLine(intent: Intent): String? {
    val type = intent.getStringExtra("type") ?: return null
    val timeText = SimpleDateFormat("HH:mm:ss.SSS", Locale.getDefault())
        .format(Date(System.currentTimeMillis()))
    return when (type) {
        "DOWN", "UP", "MOVE" -> {
            val x = intent.getFloatExtra("x", 0f)
            val y = intent.getFloatExtra("y", 0f)
            "$timeText $type (${x.toInt()}, ${y.toInt()})"
        }
        "GESTURE" -> {
            val sx = intent.getFloatExtra("startX", 0f)
            val sy = intent.getFloatExtra("startY", 0f)
            val ex = intent.getFloatExtra("endX", 0f)
            val ey = intent.getFloatExtra("endY", 0f)
            val dur = intent.getLongExtra("dur", 0L)
            val dx = intent.getFloatExtra("dx", 0f)
            val dy = intent.getFloatExtra("dy", 0f)
            "$timeText GESTURE start(${sx.toInt()}, ${sy.toInt()}) -> end(${ex.toInt()}, ${ey.toInt()}) dur=${dur}ms d=(${dx.toInt()}, ${dy.toInt()})"
        }
        else -> null
    }
}