package com.pantelmg.tb2cal.model

import java.time.ZoneId
import java.util.TimeZone

/**
 * The app's time zone (Settings: Follow the phone's time zone).
 *  - ON (default): The phone's zone, whatever it is: Tasks, Events and reminders keep their clock times in a new
 *    zone (09:00 rings at 09:00 there), and are back at once when the phone's zone is.
 *  - OFF: The home zone ([home], the phone's zone when it was turned OFF), wherever the phone is: The whole app
 *    (times shown, reminders, TB2Cal's phone calendar) stays on home time.
 * Completed TimeBlocks don't depend on it: Each keeps the zone it was lived in (see [HistoryEntry.zone]).
 */
object AppTime {
    /** Home zone id while the setting is OFF; null: Follow the phone. */
    @Volatile var home: String? = null
    /** The zone of TimeBlocks recorded before zones were kept (the phone's zone when this version first ran). */
    @Volatile var legacy: String? = null
    @Volatile private var forced = false

    /**
     * Keeps this process on the app's zone. Android can put the process back on the phone's zone when the phone's
     * zone changes, so it's checked again wherever days and times are worked out (cheap when nothing changed).
     */
    fun ensure() {
        val h = home
        if (h == null) {
            if (forced) synchronized(this) {
                if (forced) {
                    forced = false
                    TimeZone.setDefault(null) // Back to the phone's zone.
                }
            }
            return
        }
        if (!forced || TimeZone.getDefault().id != h) synchronized(this) {
            if (TimeZone.getDefault().id != h) TimeZone.setDefault(TimeZone.getTimeZone(h))
            forced = true
        }
    }

    /** The app's zone now. */
    fun zone(): ZoneId {
        ensure()
        return ZoneId.systemDefault()
    }

    /** A recorded zone id, or (none or unknown) the zone of older records. */
    fun zoneOf(id: String?): ZoneId =
        id?.let { runCatching { ZoneId.of(it) }.getOrNull() }
            ?: legacy?.let { runCatching { ZoneId.of(it) }.getOrNull() }
            ?: zone()
}
