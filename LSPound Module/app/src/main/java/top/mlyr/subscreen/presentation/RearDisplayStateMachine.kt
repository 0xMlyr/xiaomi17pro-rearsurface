package top.mlyr.subscreen.presentation

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Display

/**
 * Single-authority state machine for the rear display. No other object may
 * modify display power state, create or destroy pages, or change lifecycle.
 *
 * Four logical states: OFF | OVERLAY_ONLY | SERVICE_ONLY | OVERLAY_ON_SERVICE
 */
class RearDisplayStateMachine(
    private val ctx: Context,
    private val host: HostPresentation,
    private val homePageSupplier: (android.view.Display) -> ServicePage
) {
    companion object {
        private const val TAG = "RDSM"
    }

    sealed class Event {
        data object UserDoubleClick : Event()
        data class OverlayRequest(
            val page: OverlayPage,
            val durationMs: Long = 4000L
        ) : Event()
        data object OverlayFinished : Event()
        data object ServiceTimeout : Event()
    }

    enum class State {
        OFF,
        OVERLAY_ONLY,
        SERVICE_ONLY,
        OVERLAY_ON_SERVICE
    }

    var currentState: State = State.OFF
        private set

    private val handler = Handler(Looper.getMainLooper())
    private var overlayTimeout: Runnable? = null
    private var serviceTimeout: Runnable? = null
    private var pendingOverlay: OverlayPage? = null
    private var pendingScreenOff = false
    private var skipSleep = false

    fun transition(event: Event) {
        val old = currentState
        val display = host.getRearDisplay()
        val screenOn = host.isScreenOn

        Log.d(TAG, "event=$event from $old")

        when (old) {
            State.OFF -> when (event) {
                is Event.UserDoubleClick -> {
                    screenOn()
                    showService(homePageSupplier(display))
                    currentState = State.SERVICE_ONLY
                }

                is Event.OverlayRequest -> {
                    screenOn()
                    showOverlay(event.page, event.durationMs)
                    currentState = State.OVERLAY_ONLY
                }

                else -> {}
            }

            State.OVERLAY_ONLY -> when (event) {
                is Event.OverlayFinished -> {
                    dismissOverlay()
                    screenOff()
                    currentState = State.OFF
                }

                is Event.UserDoubleClick -> {
                    showService(homePageSupplier(display))
                    currentState = State.OVERLAY_ON_SERVICE
                }
                else -> {}
            }

            State.SERVICE_ONLY -> when (event) {
                is Event.OverlayRequest -> {
                    showOverlay(event.page, event.durationMs)
                    currentState = State.OVERLAY_ON_SERVICE
                }
                is Event.UserDoubleClick, is Event.ServiceTimeout -> {
                    dismissService()
                    screenOff()
                    currentState = State.OFF
                }
                else -> {}
            }

            State.OVERLAY_ON_SERVICE -> when (event) {
                is Event.OverlayFinished -> {
                    dismissOverlay()
                    currentState = State.SERVICE_ONLY
                }
                is Event.UserDoubleClick, is Event.ServiceTimeout -> {
                    dismissOverlay()
                    dismissService()
                    screenOff()
                    currentState = State.OFF
                }
                else -> {}
            }
        }

        Log.d(TAG, " → $currentState")
        if (currentState != old) {
            notifyState(currentState)
        }
    }

    private fun notifyState(state: State) {
        try {
            ctx.sendBroadcast(
                Intent("top.mlyr.subscreen.STATE_SYNC").putExtra("state", state.name)
            )
        } catch (_: Throwable) {}
    }

    // ── Actions ────────────────────────────────────────────────

    private fun screenOn() {
        ctx.sendBroadcast(Intent("top.mlyr.subscreen.WAKE"))
    }

    private fun screenOff() {
        if (skipSleep) return
        pendingScreenOff = true
        ctx.sendBroadcast(Intent("top.mlyr.subscreen.SLEEP"))
    }

    fun handleDisplayOff() {
        if (pendingScreenOff) {
            pendingScreenOff = false
            return
        }
        cancelOverlayTimeout()
        skipSleep = true
        when (currentState) {
            State.OVERLAY_ONLY -> transition(Event.OverlayFinished)
            State.SERVICE_ONLY -> transition(Event.ServiceTimeout)
            State.OVERLAY_ON_SERVICE -> transition(Event.ServiceTimeout)
            State.OFF -> {}
        }
        skipSleep = false
    }

    private fun showService(page: ServicePage) {
        host.createAndShowServicePage(page)
        startServiceTimeout()
    }

    private fun dismissService() {
        cancelServiceTimeout()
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

    private fun startServiceTimeout() {
        // Placeholder: auto-sleep after inactivity (not yet implemented)
    }

    private fun cancelServiceTimeout() {
        serviceTimeout?.let { handler.removeCallbacks(it) }
        serviceTimeout = null
    }

    private fun cancelOverlayTimeout() {
        overlayTimeout?.let { handler.removeCallbacks(it) }
        overlayTimeout = null
    }
}
