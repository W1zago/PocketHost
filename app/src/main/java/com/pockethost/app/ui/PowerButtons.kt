package com.pockethost.app.ui

import android.view.View
import com.pockethost.core.model.ServerStatus

/**
 * Start and Stop share one slot: only the action that makes sense right now is shown,
 * so a running server never offers a dead "Start" button. Restart is dimmed when
 * the server is not running (the button styles use fixed tints, so the disabled
 * look comes from alpha).
 */
object PowerButtons {
    private const val DISABLED_ALPHA = 0.38f

    fun apply(status: ServerStatus, start: View, stop: View, restart: View) {
        val showStart = status == ServerStatus.STOPPED || status == ServerStatus.ERROR
        start.visibility = if (showStart) View.VISIBLE else View.GONE
        stop.visibility = if (showStart) View.GONE else View.VISIBLE
        setActive(start, showStart)
        setActive(stop, status == ServerStatus.RUNNING || status == ServerStatus.STARTING)
        setActive(restart, status == ServerStatus.RUNNING)
    }

    fun setActive(view: View, active: Boolean) {
        view.isEnabled = active
        view.alpha = if (active) 1f else DISABLED_ALPHA
    }
}
