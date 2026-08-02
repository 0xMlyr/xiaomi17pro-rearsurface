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
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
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
    val lifecycle = LocalLifecycleOwner.current.lifecycle

    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                if (autoBrightness && !isDragging) {
                    val bi = Intent("top.mlyr.subscreen.GET_BRIGHTNESS")
                    bi.putExtra("replyTo", messenger)
                    bi.putExtra("requestId", requestIdCounter.incrementAndGet())
                    context.sendBroadcast(bi)
                }
                delay(2000)
            }
        }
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
                    enabled = !autoBrightness,
                    modifier = Modifier.weight(1f)
                )
            }

            Spacer(Modifier.height(8.dp))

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
                    }
                )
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