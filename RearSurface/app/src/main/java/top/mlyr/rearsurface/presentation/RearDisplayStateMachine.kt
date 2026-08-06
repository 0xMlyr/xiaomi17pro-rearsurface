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
 * Seven states driven by Keyguard unlock state (not Display.state):
 *   OFF | OVERLAY_ONLY | SERVICE_ONLY | OVERLAY_ON_SERVICE | GESTURE_MODE |
 *   OVERLAY_ON_GESTURE | BUSINESS_SERVICE
 * BUSINESS_SERVICE is a modal "business page temporarily takes over the rear
 * display": overlays are suppressed, and the business exit (requestServiceOff)
 * restores the prior state/page; user/system off-intent (double-tap, power,
 * display-off) discards the stack and falls to the nearest black state.
 */
class RearDisplayStateMachine(
    private val ctx: Context,
    private val host: HostPresentation,
    private val homePageSupplier: (android.view.Display) -> ServicePage,
    /**
     * Live source of "is the user present" (device unlocked). Queried at every
     * decision point instead of trusting a broadcast-synced cache — a stale
     * cache (ACTION_USER_PRESENT delayed/dropped) previously broke the
     * BUSINESS_SERVICE prior-state restore (v10.1 Bug 1).
     */
    private val keyguardProvider: () -> Boolean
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
        /**
         * An external business session started (e.g. the QR scanner found a code
         * on the main display). Occupies the rear display in ANY state; while
         * already occupied it replaces the occupying page.
         */
        data class BusinessStart(val page: ServicePage) : Event()
        /** The external business session ended (code lost / locked). */
        data object BusinessEnd : Event()
    }

    enum class State {
        OFF,
        OVERLAY_ONLY,
        SERVICE_ONLY,
        OVERLAY_ON_SERVICE,
        GESTURE_MODE,
        OVERLAY_ON_GESTURE,
        BUSINESS_SERVICE
    }

    var currentState: State = State.OFF
        private set

    /**
     * True when the user is actively using the device. Queried LIVE at decision
     * time from the injected keyguard provider — never a broadcast-synced cache.
     * A stale cached value (e.g. ACTION_USER_PRESENT never delivered) previously
     * stuck this at false and broke BUSINESS_SERVICE restore (v10.1 Bug 1).
     */
    private val isUserPresent: Boolean get() = keyguardProvider()
    private val effectiveUserPresent: Boolean get() = gestureEnabled && isUserPresent
    var gestureEnabled = false
        private set

    fun setGestureEnabled(on: Boolean) {
        if (on == gestureEnabled) return
        gestureEnabled = on
        lastTrigger = "gestureEnabled=$on"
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

        finalizeStateChange(old)
    }
    private val handler = Handler(Looper.getMainLooper())
    private var overlayTimeout: Runnable? = null
    private var serviceTimeout: Runnable? = null
    private var pendingOverlay: OverlayPage? = null

    /**
     * Ownership/processing state of the rear-display sleep path. Replaces the
     * former `pendingScreenOff` / `skipSleep` pair with one documented intent:
     *   NONE       — no pending sleep intent.
     *   OWNED      — we sent the SLEEP broadcast; the next display-off callback is ours.
     *   PROCESSING — inside [handleDisplayOff]: suppress any nested sleep emission.
     */
    private var sleepIntent = SleepIntent.NONE

    private enum class SleepIntent { NONE, OWNED, PROCESSING }

    /**
     * Page of the currently active external business session (e.g. the QR
     * mirror). Non-null while the session is present. While present but NOT
     * displayed, a UserDoubleClick re-enters the occupy modal instead of the
     * normal semantics; while displayed, the double-click dismisses it.
     * This lifts the app-side `qrPresent` coordination flag into the state
     * machine (v10.1 coordination-spill cleanup).
     */
    private var sessionPage: ServicePage? = null

    /** Short cause of the most recent transition, for the unified STATE log line. */
    private var lastTrigger: String? = null

    private val keepAwakeStates = setOf(
        State.GESTURE_MODE, State.OVERLAY_ON_GESTURE, State.BUSINESS_SERVICE
    )

    // Business-occupy modal state: snapshots the prior context and restores it
    // on business exit; user/system off-intent discards it.
    private data class PriorStack(val state: State, val page: ServicePage?)

    private var priorStack: PriorStack? = null

    /** Notified on every entry/exit of BUSINESS_SERVICE (page-level side effects). */
    var onOccupyChanged: ((Boolean, ServicePage?) -> Unit)? = null

    private fun applyKeepAwake(newState: State, oldState: State) {
        val wasKeepAwake = oldState in keepAwakeStates
        val isKeepAwake = newState in keepAwakeStates
        if (isKeepAwake && !wasKeepAwake) {
            host.setStateKeepAwake(true)
        } else if (!isKeepAwake && wasKeepAwake) {
            host.setStateKeepAwake(false)
        }
    }

    // ── Transition ─────────────────────────────────────────────────

    fun transition(event: Event) {
        val old = currentState
        lastTrigger = eventName(event)

        // Business-session double-click: while an external business session
        // (e.g. QR mirror) is present but not displayed, a double-click re-enters
        // the occupy modal instead of the normal double-click semantics. Gated on
        // the live unlock state: with the main screen off (locked) the back
        // screen is understood as being used standalone, so the double-click is
        // never hijacked into the business modal.
        if (event is Event.UserDoubleClick && sessionPage != null
            && keyguardProvider() && currentState != State.BUSINESS_SERVICE) {
            occupyPage(sessionPage!!)
            return
        }

        // Business-session lifecycle, driven by the scanner / external source:
        // BusinessStart occupies in ANY state; BusinessEnd ends the session and
        // (when occupied) restores the prior context.
        if (event is Event.BusinessStart) {
            sessionPage = event.page
            if (currentState == State.BUSINESS_SERVICE) {
                showService(event.page)   // replace page, stay occupied
            } else {
                occupyPage(event.page)
            }
            return
        }
        if (event is Event.BusinessEnd) {
            sessionPage = null
            if (currentState == State.BUSINESS_SERVICE) {
                exitOccupied(restore = true)
                finalizeStateChange(old)
            }
            return
        }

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

            State.BUSINESS_SERVICE -> when (event) {
                is Event.OverlayRequest -> {}
                is Event.ServiceRequest -> {
                    // Occupied modal: a page request replaces the occupying page
                    // (staying occupied); an empty request is ignored so ordinary
                    // business like the quick on-button cannot break the modal.
                    event.page?.let { showService(it) }
                }
                is Event.UserDoubleClick -> exitOccupied(restore = false)
                is Event.ServiceOff -> exitOccupied(restore = true)
                is Event.UserPresent, is Event.UserAway -> {}
                else -> {}
            }
        }

        finalizeStateChange(old)
    }

    // ── Business request API ────────────────────────────────────────
    // Internal requests from the app's own business logic (e.g. quick
    // on/off buttons). They enter the state machine as events like every
    // other input, so the single-authority rule is preserved.

    /** Wake the rear display and show the given service page (default: home page). */
    fun requestServiceOn(page: ServicePage? = null) {
        transition(Event.ServiceRequest(page))
    }

    /**
     * Occupy the rear display with a business page (modal). Overlays are
     * suppressed while occupied; requestServiceOff() restores the prior state
     * or page. User/system off-intent (double-tap, power, display-off) discards
     * the stack and falls to the nearest black state (GESTURE_MODE / OFF).
     */
    /** Occupies the rear display with a business page — shortcut for BusinessStart. */
    fun requestServiceOccupy(page: ServicePage) {
        transition(Event.BusinessStart(page))
    }

    /** Enters the BUSINESS_SERVICE modal with the given page. */
    private fun occupyPage(page: ServicePage) {
        priorStack = PriorStack(currentState, host.getCurrentServicePage())
        val old = currentState
        dismissAllContent()
        screenOn()
        showService(page)
        currentState = State.BUSINESS_SERVICE
        finalizeStateChange(old)
        onOccupyChanged?.invoke(true, page)
    }

    /**
     * Collapse all content and fall into the black-screen state. When in
     * BUSINESS_SERVICE this is the business exit: restore the prior context.
     */
    fun requestServiceOff() {
        if (currentState == State.BUSINESS_SERVICE) {
            lastTrigger = "ServiceOff"
            val old = currentState
            exitOccupied(restore = true)
            finalizeStateChange(old)
        } else {
            transition(Event.ServiceOff)
        }
    }

    // ── System-initiated display-off ──────────────────────────────

    fun handleDisplayOff() {
        if (sleepIntent == SleepIntent.OWNED) {
            sleepIntent = SleepIntent.NONE
            return
        }

        val oldState = currentState
        val powerSleep = readPowerSleepFlag()
        val forceOff = powerSleep || !effectiveUserPresent
        lastTrigger = if (forceOff) "displayOff:forceOff" else "displayOff:timeout"

        Log.d(TAG, "handleDisplayOff from $currentState powerSleep=$powerSleep forceOff=$forceOff")

        // While processing a system-initiated off we must not emit a nested
        // sleep (it would set OWNED and then be mis-consumed). A try/finally
        // guarantees the guard is always released even on an unexpected throw.
        sleepIntent = SleepIntent.PROCESSING
        try {
            if (forceOff) {
                dismissAllContent()
                currentState = State.OFF
                finalizeStateChange(oldState)
                return
            }

            // Timeout with user still present — wake and stay / enter gesture.
            screenOn()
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
                State.BUSINESS_SERVICE -> {
                    exitOccupied(restore = false)
                }
                State.OFF -> {}
            }
            finalizeStateChange(oldState)
        } finally {
            sleepIntent = SleepIntent.NONE
        }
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
            State.BUSINESS_SERVICE -> clearOccupyResources()
            State.OFF -> {}
        }
    }

    /**
     * Exits BUSINESS_SERVICE. restore=true (business end) restores the prior
     * context when the user is present; restore=false (user/system off-intent)
     * and absent users fall to the nearest black state.
     */
    private fun exitOccupied(restore: Boolean) {
        val stack = priorStack
        clearOccupyResources()
        if (restore && stack != null && isUserPresent) {
            when (stack.state) {
                State.OFF -> { screenOff(); currentState = State.OFF }
                State.GESTURE_MODE, State.OVERLAY_ON_GESTURE, State.OVERLAY_ONLY -> {
                    // The gesture layer is only meaningful when the gesture service is on.
                    if (gestureEnabled) {
                        showGestureLayer()
                        currentState = State.GESTURE_MODE
                    } else {
                        screenOff()
                        currentState = State.OFF
                    }
                }
                State.SERVICE_ONLY, State.OVERLAY_ON_SERVICE -> {
                    stack.page?.let { showService(it) }
                    currentState = State.SERVICE_ONLY
                }
                else -> { screenOff(); currentState = State.OFF }
            }
        } else {
            if (effectiveUserPresent) {
                showGestureLayer()
                currentState = State.GESTURE_MODE
            } else {
                screenOff()
                currentState = State.OFF
            }
        }
    }

    /** Removes the occupy page and clears the occupy modal state. */
    private fun clearOccupyResources() {
        dismissService()
        priorStack = null
        onOccupyChanged?.invoke(false, null)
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

    /** Compact event name for the STATE log line (page-bearing events include id). */
    private fun eventName(event: Event): String = when (event) {
        is Event.ServiceRequest -> "ServiceRequest(${event.page?.id})"
        is Event.BusinessStart -> "BusinessStart(${event.page.id})"
        else -> event::class.simpleName ?: "Event"
    }

    /**
     * Single state-change bookkeeping entry: keep-awake demand, timer sweep and
     * hook notification. Every path that mutates [currentState] must go through
     * here so no transition ever leaves stale timers or missing notifications.
     * Emits the unified, greppable state-transition log line (tag RDSM).
     */
    private fun finalizeStateChange(old: State) {
        if (currentState == old) return
        Log.d(TAG, "STATE ${old.name} -> ${currentState.name} | ${lastTrigger ?: "?"}")
        applyKeepAwake(currentState, old)
        sweepTimers()
        notifyState(currentState)
    }

    /** Drops timers that no longer apply to the current state. */
    private fun sweepTimers() {
        val hasOverlay = currentState == State.OVERLAY_ONLY
                || currentState == State.OVERLAY_ON_SERVICE
                || currentState == State.OVERLAY_ON_GESTURE
        if (!hasOverlay) cancelOverlayTimeout()
        val hasService = currentState == State.SERVICE_ONLY
                || currentState == State.OVERLAY_ON_SERVICE
                || currentState == State.BUSINESS_SERVICE
        if (!hasService) cancelServiceTimeout()
    }

    // ── Actions ────────────────────────────────────────────────────

    private fun screenOn() {
        // A new wake intent cancels any pending (not yet committed) sleep —
        // otherwise a quick on→off→on sequence could leave the OWNED intent
        // stuck and swallow the next system-initiated screen-off. During
        // [handleDisplayOff] processing the intent is left untouched.
        if (sleepIntent != SleepIntent.PROCESSING) sleepIntent = SleepIntent.NONE
        ctx.sendBroadcast(
            Intent("top.mlyr.rearsurface.WAKE")
                .addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
        )
    }

    private fun screenOff() {
        if (sleepIntent == SleepIntent.PROCESSING) return
        sleepIntent = SleepIntent.OWNED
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
