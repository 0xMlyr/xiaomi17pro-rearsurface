package top.mlyr.rearsurface.presentation

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.Display

/**
 * Single-authority state machine for the rear display.
 *
 * Six states driven by Keyguard unlock state (not Display.state):
 *   OFF | OVERLAY_ONLY | SERVICE_ONLY | OVERLAY_ON_SERVICE | GESTURE_MODE | OVERLAY_ON_GESTURE
 */
class RearDisplayStateMachine(
    private val ctx: Context,
    private val host: HostPresentation,
    private val homePageSupplier: (android.view.Display) -> ServicePage
) {
    companion object {
        private const val TAG = "RDSM"
        private const val KEY_POWER_SLEEP = "rearsurface_power_sleep"
    }

    sealed class Event {
        data object UserDoubleClick : Event()
        data class OverlayRequest(
            val page: OverlayPage,
            val durationMs: Long = 4000L
        ) : Event()
        data object OverlayFinished : Event()
        // 占位事件：服务页超时息屏由 OS 系统实现（PMS.dozePowerGroupLocked），
        // 本事件由 `serviceTimeout` 定时器承载但当前从不 post —— 永不实际发出，
        // 仅保留转移语义（SERVICE_ONLY/OVERLAY_ON_SERVICE 分支）备用。
        data object ServiceTimeout : Event()
        data object UserPresent : Event()
        data object UserAway : Event()
        data class ServiceRequest(val page: ServicePage? = null) : Event()
        data object ServiceOff : Event()
    }

    enum class State {
        OFF,
        OVERLAY_ONLY,
        SERVICE_ONLY,
        OVERLAY_ON_SERVICE,
        GESTURE_MODE,
        OVERLAY_ON_GESTURE
    }

    var currentState: State = State.OFF
        private set

    private val isUserPresent: Boolean get() = host.isUserPresent
    private val effectiveUserPresent: Boolean get() = gestureEnabled && isUserPresent
    var gestureEnabled = false
        private set

    fun setGestureEnabled(on: Boolean) {
        if (on == gestureEnabled) return
        gestureEnabled = on
        val old = currentState

        if (on) {
            when (currentState) {
                State.OFF -> if (isUserPresent) {
                    screenOn(); showGestureLayer()
                    currentState = State.GESTURE_MODE
                }
                State.OVERLAY_ONLY -> if (isUserPresent) {
                    showGestureLayer()
                    currentState = State.OVERLAY_ON_GESTURE
                }
                else -> {}
            }
        } else {
            when (currentState) {
                State.GESTURE_MODE -> {
                    dismissGestureLayer(); screenOff()
                    currentState = State.OFF
                }
                State.OVERLAY_ON_GESTURE -> {
                    dismissGestureLayer()
                    currentState = State.OVERLAY_ONLY
                }
                else -> {}
            }
        }

        if (currentState != old) {
            applyKeepAwake(currentState, old)
            notifyState(currentState)
        }
    }
    private val handler = Handler(Looper.getMainLooper())
    private var overlayTimeout: Runnable? = null
    private var serviceTimeout: Runnable? = null
    private var pendingOverlay: OverlayPage? = null
    private var pendingScreenOff = false
    private var skipSleep = false

    private val gestureStates = setOf(State.GESTURE_MODE, State.OVERLAY_ON_GESTURE)

    private fun applyKeepAwake(newState: State, oldState: State) {
        val wasGesture = oldState in gestureStates
        val isGesture = newState in gestureStates
        if (isGesture && !wasGesture) {
            host.setStateKeepAwake(true)
        } else if (!isGesture && wasGesture) {
            host.setStateKeepAwake(false)
        }
    }

    // ── Transition ─────────────────────────────────────────────────

    fun transition(event: Event) {
        val old = currentState
        val display = host.getRearDisplay()

        Log.d(TAG, "event=$event from $old")

        when (old) {
            State.OFF -> when (event) {
                is Event.UserDoubleClick -> {
                    screenOn()
                    showService(homePageSupplier(display))
                    currentState = State.SERVICE_ONLY
                }
                is Event.ServiceRequest -> {
                    screenOn()
                    showService(event.page ?: homePageSupplier(display))
                    currentState = State.SERVICE_ONLY
                }
                is Event.OverlayRequest -> {
                    screenOn()
                    if (effectiveUserPresent) {
                        showGestureLayer()
                        showOverlay(event.page, event.durationMs)
                        currentState = State.OVERLAY_ON_GESTURE
                    } else {
                        showOverlay(event.page, event.durationMs)
                        currentState = State.OVERLAY_ONLY
                    }
                }
                is Event.UserPresent -> {
                    if (gestureEnabled) {
                        screenOn()
                        showGestureLayer()
                        currentState = State.GESTURE_MODE
                    }
                }
                else -> {}
            }

            State.OVERLAY_ONLY -> when (event) {
                is Event.OverlayFinished -> {
                    dismissOverlay()
                    if (effectiveUserPresent) {
                        showGestureLayer()
                        currentState = State.GESTURE_MODE
                    } else {
                        screenOff()
                        currentState = State.OFF
                    }
                }
                is Event.ServiceRequest -> {
                    showService(event.page ?: homePageSupplier(display))
                    currentState = State.OVERLAY_ON_SERVICE
                }
                is Event.ServiceOff -> {
                    dismissOverlay()
                    if (effectiveUserPresent) {
                        showGestureLayer()
                        currentState = State.GESTURE_MODE
                    } else {
                        screenOff()
                        currentState = State.OFF
                    }
                }
                is Event.UserDoubleClick -> {
                    showService(homePageSupplier(display))
                    currentState = State.OVERLAY_ON_SERVICE
                }
                is Event.UserPresent -> {
                    if (gestureEnabled) {
                        showGestureLayer()
                        currentState = State.OVERLAY_ON_GESTURE
                    }
                }
                is Event.UserAway -> {
                    dismissOverlay()
                    screenOff()
                    currentState = State.OFF
                }
                else -> {}
            }

            State.SERVICE_ONLY -> when (event) {
                is Event.OverlayRequest -> {
                    showOverlay(event.page, event.durationMs)
                    currentState = State.OVERLAY_ON_SERVICE
                }
                is Event.ServiceRequest -> {
                    event.page?.let { showService(it) }
                }
                is Event.ServiceOff -> {
                    dismissService()
                    if (effectiveUserPresent) {
                        showGestureLayer()
                        currentState = State.GESTURE_MODE
                    } else {
                        screenOff()
                        currentState = State.OFF
                    }
                }
                is Event.UserDoubleClick, is Event.ServiceTimeout -> {
                    dismissService()
                    if (effectiveUserPresent) {
                        showGestureLayer()
                        currentState = State.GESTURE_MODE
                    } else {
                        screenOff()
                        currentState = State.OFF
                    }
                }
                is Event.UserPresent, is Event.UserAway -> {}
                else -> {}
            }

            State.OVERLAY_ON_SERVICE -> when (event) {
                is Event.OverlayFinished -> {
                    dismissOverlay()
                    currentState = State.SERVICE_ONLY
                }
                is Event.ServiceRequest -> {
                    event.page?.let { showService(it) }
                }
                is Event.ServiceOff -> {
                    dismissOverlay()
                    dismissService()
                    if (effectiveUserPresent) {
                        showGestureLayer()
                        currentState = State.GESTURE_MODE
                    } else {
                        screenOff()
                        currentState = State.OFF
                    }
                }
                is Event.UserDoubleClick, is Event.ServiceTimeout -> {
                    dismissOverlay()
                    dismissService()
                    if (effectiveUserPresent) {
                        showGestureLayer()
                        currentState = State.GESTURE_MODE
                    } else {
                        screenOff()
                        currentState = State.OFF
                    }
                }
                else -> {}
            }

            State.GESTURE_MODE -> when (event) {
                is Event.UserDoubleClick -> {
                    dismissGestureLayer()
                    showService(homePageSupplier(display))
                    currentState = State.SERVICE_ONLY
                }
                is Event.ServiceRequest -> {
                    dismissGestureLayer()
                    showService(event.page ?: homePageSupplier(display))
                    currentState = State.SERVICE_ONLY
                }
                is Event.ServiceOff -> {}
                is Event.OverlayRequest -> {
                    showOverlay(event.page, event.durationMs)
                    currentState = State.OVERLAY_ON_GESTURE
                }
                is Event.UserAway -> {
                    dismissGestureLayer()
                    screenOff()
                    currentState = State.OFF
                }
                else -> {}
            }

            State.OVERLAY_ON_GESTURE -> when (event) {
                is Event.OverlayFinished -> {
                    dismissOverlay()
                    currentState = State.GESTURE_MODE
                }
                is Event.ServiceRequest -> {
                    dismissGestureLayer()
                    showService(event.page ?: homePageSupplier(display))
                    currentState = State.OVERLAY_ON_SERVICE
                }
                is Event.ServiceOff -> {
                    dismissOverlay()
                    currentState = State.GESTURE_MODE
                }
                is Event.UserDoubleClick -> {
                    dismissGestureLayer()
                    showService(homePageSupplier(display))
                    currentState = State.OVERLAY_ON_SERVICE
                }
                is Event.UserAway -> {
                    dismissOverlay()
                    dismissGestureLayer()
                    screenOff()
                    currentState = State.OFF
                }
                else -> {}
            }
        }

        Log.d(TAG, " → $currentState")
        if (currentState != old) {
            applyKeepAwake(currentState, old)
            notifyState(currentState)
        }
    }

    // ── Business request API ────────────────────────────────────────
    // Internal requests from the app's own business logic (e.g. quick
    // on/off buttons). They enter the state machine as events like every
    // other input, so the single-authority rule is preserved.

    /** Wake the rear display and show the given service page (default: home page). */
    fun requestServiceOn(page: ServicePage? = null) {
        transition(Event.ServiceRequest(page))
    }

    /** Collapse all content and fall into the black-screen state. */
    fun requestServiceOff() {
        transition(Event.ServiceOff)
    }

    // ── System-initiated display-off ──────────────────────────────

    fun handleDisplayOff() {
        if (pendingScreenOff) {
            pendingScreenOff = false
            return
        }

        val oldState = currentState
        val powerSleep = readPowerSleepFlag()
        val forceOff = powerSleep || !effectiveUserPresent

        Log.d(TAG, "handleDisplayOff from $currentState powerSleep=$powerSleep forceOff=$forceOff")

        if (forceOff) {
            skipSleep = true
            dismissAllContent()
            currentState = State.OFF
            applyKeepAwake(currentState, oldState)
            notifyState(currentState)
            skipSleep = false
            return
        }

        // Timeout with user still present — wake and stay / enter gesture.
        skipSleep = true; screenOn()
        when (currentState) {
            State.GESTURE_MODE -> {}
            State.OVERLAY_ON_GESTURE -> {}
            State.OVERLAY_ONLY -> {
                showGestureLayer()
                currentState = State.OVERLAY_ON_GESTURE
            }
            State.SERVICE_ONLY -> {
                dismissService(); showGestureLayer()
                currentState = State.GESTURE_MODE
            }
            State.OVERLAY_ON_SERVICE -> {
                dismissOverlay(); dismissService(); showGestureLayer()
                currentState = State.GESTURE_MODE
            }
            State.OFF -> {}
        }
        if (currentState != oldState) {
            applyKeepAwake(currentState, oldState)
            notifyState(currentState)
        }
        skipSleep = false
    }

    // ── Power-sleep flag ───────────────────────────────────────────

    /** Tears down every content layer according to the current state. */
    private fun dismissAllContent() {
        when (currentState) {
            State.GESTURE_MODE -> dismissGestureLayer()
            State.OVERLAY_ON_GESTURE -> { dismissOverlay(); dismissGestureLayer() }
            State.OVERLAY_ONLY -> dismissOverlay()
            State.SERVICE_ONLY, State.OVERLAY_ON_SERVICE -> {
                dismissOverlay(); dismissService()
            }
            State.OFF -> {}
        }
    }

    private fun readPowerSleepFlag(): Boolean {
        // The hook writes rearsurface_power_sleep=1 while holding PMS.mLock, where
        // it may only touch Settings.Secure (a broadcast there would deadlock
        // system_server). We read it here via a real-time query (no in-process
        // cache) and, because the app cannot WRITE_SECURE_SETTINGS, ask the hook
        // to clear it via POWER_SLEEP_CONSUMED (delivered outside any PMS lock).
        return try {
            val c = ctx.contentResolver.query(
                Settings.Secure.CONTENT_URI,
                arrayOf(Settings.Secure.VALUE),
                "${Settings.Secure.NAME}=?",
                arrayOf(KEY_POWER_SLEEP),
                null
            )
            c?.use { c2 ->
                if (c2.moveToFirst()
                    && c2.getInt(c2.getColumnIndexOrThrow(Settings.Secure.VALUE)) != 0
                ) {
                    ctx.sendBroadcast(
                        Intent("top.mlyr.rearsurface.POWER_SLEEP_CONSUMED")
                            .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    )
                    true
                } else {
                    false
                }
            } ?: false
        } catch (_: Throwable) { false }
    }

    // ── Notify Hook ────────────────────────────────────────────────

    private fun notifyState(state: State) {
        try {
            ctx.sendBroadcast(
                Intent("top.mlyr.rearsurface.STATE_SYNC")
                    .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                    .putExtra("state", state.name)
            )
        } catch (_: Throwable) {}
    }

    // ── Actions ────────────────────────────────────────────────────

    private fun screenOn() {
        // A new wake intent cancels any pending (not yet committed) sleep —
        // otherwise a quick on→off→on sequence could leave pendingScreenOff
        // stuck and swallow the next system-initiated screen-off.
        pendingScreenOff = false
        ctx.sendBroadcast(
            Intent("top.mlyr.rearsurface.WAKE")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        )
    }

    private fun screenOff() {
        if (skipSleep) return
        pendingScreenOff = true
        ctx.sendBroadcast(
            Intent("top.mlyr.rearsurface.SLEEP")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        )
    }

    private fun showGestureLayer() {
        host.showGestureLayer()
    }

    private fun dismissGestureLayer() {
        host.dismissGestureLayer()
    }

    private fun showService(page: ServicePage) {
        host.createAndShowServicePage(page)
    }

    private fun dismissService() {
        host.removeServicePage()
    }

    private fun showOverlay(page: OverlayPage, durationMs: Long) {
        pendingOverlay = page
        host.showOverlayPage(page)
        cancelOverlayTimeout()
        if (durationMs > 0) {
            overlayTimeout = Runnable {
                transition(Event.OverlayFinished)
            }
            handler.postDelayed(overlayTimeout!!, durationMs)
        }
    }

    private fun dismissOverlay() {
        cancelOverlayTimeout()
        pendingOverlay?.let { host.dismissOverlayPage(it.id) }
        pendingOverlay = null
    }

    private fun cancelOverlayTimeout() {
        overlayTimeout?.let { handler.removeCallbacks(it) }
        overlayTimeout = null
    }

    private fun cancelServiceTimeout() {
        serviceTimeout?.let { handler.removeCallbacks(it) }
        serviceTimeout = null
    }
}
