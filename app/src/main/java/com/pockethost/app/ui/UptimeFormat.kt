package com.pockethost.app.ui

import android.content.Context
import com.pockethost.app.R

/** Server uptime as a short, translated text ("12 min", "3 h 5 min"). */
object UptimeFormat {
    fun format(context: Context, millis: Long): String {
        if (millis < 0) return "—"
        val minutes = millis / 60000
        if (minutes < 1) return context.getString(R.string.uptime_just_now)
        if (minutes < 60) return context.getString(R.string.uptime_m, minutes.toInt())
        val hours = minutes / 60
        if (hours < 24) return context.getString(R.string.uptime_hm, hours.toInt(), (minutes % 60).toInt())
        return context.getString(R.string.uptime_dh, (hours / 24).toInt(), (hours % 24).toInt())
    }
}
