package com.pantelmg.tb2cal.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import com.pantelmg.tb2cal.calendar.CalendarWriter
import com.pantelmg.tb2cal.data.Repo
import com.pantelmg.tb2cal.model.AppTime
import com.pantelmg.tb2cal.plan.Plans
import com.pantelmg.tb2cal.plan.Reminders
import com.pantelmg.tb2cal.widget.TB2CalWidget
import com.pantelmg.tb2cal.widget.Widgets

/**
 * Keeps everything planned on the app's time zone (Settings: Follow the phone's time zone): After the phone's zone
 * or clock changes, or the setting does, reminders, the widgets and TB2Cal's Events in the phone's calendar are
 * placed again (so coming back home puts them back at once). Completed TimeBlocks never move.
 */
object TimeZoneSync {
    /** [events]: Also re-write TB2Cal's Events in the phone's calendar (a zone change, not just the clock). */
    fun resync(ctx: Context, events: Boolean) {
        val app = ctx.applicationContext
        Repo.init(app)
        AppTime.ensure()
        runCatching { Reminders.schedule(app) }
        if (events && CalendarWriter.hasPermission(app)) runCatching { Plans.resyncEvents(app) }
        Widgets.refreshSoon(app)
        runCatching { TB2CalWidget.refresh(app) }
    }
}

/** The phone's time zone or clock changed (also while TB2Cal is closed). */
class TimeChangeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        val zoneChanged = intent.action == Intent.ACTION_TIMEZONE_CHANGED
        TimeZoneSync.resync(app, events = zoneChanged)
        // Staying on home time: Android may move this process to the phone's new zone a moment later; Back to home
        // time, and the widgets drawn again.
        if (AppTime.home != null) {
            Handler(Looper.getMainLooper()).postDelayed({
                AppTime.ensure()
                Widgets.refreshSoon(app)
                runCatching { TB2CalWidget.refresh(app) }
            }, 1_500)
        }
    }
}
