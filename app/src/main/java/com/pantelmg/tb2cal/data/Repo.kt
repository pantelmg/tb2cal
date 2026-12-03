package com.pantelmg.tb2cal.data

import android.content.Context
import android.content.SharedPreferences
import com.pantelmg.tb2cal.model.BlockType
import com.pantelmg.tb2cal.model.CompletedBlock
import com.pantelmg.tb2cal.model.Goal
import com.pantelmg.tb2cal.model.HistoryEntry
import com.pantelmg.tb2cal.model.PlanItem
import com.pantelmg.tb2cal.model.Session
import com.pantelmg.tb2cal.model.Settings
import com.pantelmg.tb2cal.widget.MonthWidget
import com.pantelmg.tb2cal.widget.PlanWidget
import com.pantelmg.tb2cal.widget.TB2CalWidget
import com.pantelmg.tb2cal.widget.Widgets
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** All persisted state, exposed as flows for the UI. Every change also refreshes the widget. */
object Repo {
    private lateinit var sp: SharedPreferences
    private lateinit var appCtx: Context
    private val lock = Any()

    val blocks = MutableStateFlow<List<BlockType>>(emptyList())
    val settings = MutableStateFlow(Settings())
    val pending = MutableStateFlow<List<CompletedBlock>>(emptyList())
    val history = MutableStateFlow<List<HistoryEntry>>(emptyList())
    val goals = MutableStateFlow<List<Goal>>(emptyList())
    /** Tasks and Events. */
    val items = MutableStateFlow<List<PlanItem>>(emptyList())

    fun init(ctx: Context) {
        synchronized(lock) {
            if (::sp.isInitialized) return
            appCtx = ctx.applicationContext
            sp = appCtx.getSharedPreferences("tb2cal", Context.MODE_PRIVATE)
            blocks.value = readList("blocks") { BlockType.fromJson(it) } ?: listOf(
                BlockType(UUID.randomUUID().toString(), "study", "7"),
                BlockType(UUID.randomUUID().toString(), "workout", "11"),
            ).also { writeList("blocks", it) { b -> b.toJson() } }
            settings.value = sp.getString("settings", null)
                ?.let { runCatching { Settings.fromJson(JSONObject(it)) }.getOrNull() } ?: Settings()
            // TimeBlocks recorded before zones were kept: The phone's zone now (once).
            if (settings.value.legacyZone.isEmpty()) {
                settings.value = settings.value.copy(legacyZone = java.util.TimeZone.getDefault().id)
                sp.edit().putString("settings", settings.value.toJson().toString()).apply()
            }
            applyZone(settings.value)
            // Registered items nobody closed with DONE (for example, auto-registered) are dropped after a day.
            val dayAgo = System.currentTimeMillis() - 24L * 3_600_000
            pending.value = (readList("pending") { CompletedBlock.fromJson(it) } ?: emptyList())
                .filterNot { it.registered && it.endWallMs < dayAgo }
            history.value = readList("history") { HistoryEntry.fromJson(it) } ?: emptyList()
            goals.value = readList("goals") { Goal.fromJson(it) } ?: emptyList()
            items.value = readList("items") { PlanItem.fromJson(it) } ?: emptyList()
            orders.value = runCatching {
                val o = JSONObject(sp.getString("orders", null) ?: "{}")
                o.keys().asSequence().associate { k ->
                    val a = o.getJSONArray(k)
                    k.toLong() to List(a.length()) { a.getString(it) }
                }
            }.getOrDefault(emptyMap())
        }
    }

    // ---- Reordered day lists (Settings: Allow reordering): Day → entry keys in the chosen order ----
    val orders = MutableStateFlow<Map<Long, List<String>>>(emptyMap())

    fun setOrder(day: Long, keys: List<String>) {
        synchronized(lock) {
            // Kept for the last 90 days and later ones.
            val keepFrom = java.time.LocalDate.now().toEpochDay() - 90
            val m = orders.value.filterKeys { it >= keepFrom } + (day to keys)
            orders.value = m
            writeOrders(m)
        }
        changed()
    }

    /** One day back to its normal order. */
    fun clearOrder(day: Long) {
        synchronized(lock) {
            if (day !in orders.value) return
            val m = orders.value - day
            orders.value = m
            writeOrders(m)
        }
        changed()
    }

    /** Back to the normal order everywhere. */
    fun clearOrders() {
        synchronized(lock) {
            if (orders.value.isEmpty()) return
            orders.value = emptyMap()
            writeOrders(emptyMap())
        }
    }

    private fun writeOrders(m: Map<Long, List<String>>) {
        val o = JSONObject()
        m.forEach { (d, keys) -> o.put(d.toString(), JSONArray(keys)) }
        sp.edit().putString("orders", o.toString()).apply()
    }

    // ---- Blocks ----
    fun setBlocks(list: List<BlockType>) {
        synchronized(lock) {
            blocks.value = list
            writeList("blocks", list) { it.toJson() }
        }
        changed()
    }

    // ---- Goals ----
    fun setGoal(period: String, nameKey: String, startDay: Long, minutes: Int, onward: Boolean) {
        synchronized(lock) {
            val list = Goal.set(goals.value, period, nameKey, startDay, minutes, onward)
            goals.value = list
            writeList("goals", list) { it.toJson() }
        }
    }

    /** Preferences import: Replaces all goals. */
    fun setGoals(list: List<Goal>) {
        synchronized(lock) {
            goals.value = list
            writeList("goals", list) { it.toJson() }
        }
    }

    // ---- Tasks and Events (Plans does the calendar sync, reminders and widgets around these) ----
    fun putItem(item: PlanItem) {
        synchronized(lock) {
            val list = if (items.value.any { it.id == item.id }) items.value.map { if (it.id == item.id) item else it }
            else items.value + item
            items.value = list
            writeList("items", list) { it.toJson() }
        }
        changed()
    }

    /** Changes one item based on its latest saved state. Returns the new item (null if it's gone). */
    fun updateItem(id: String, f: (PlanItem) -> PlanItem): PlanItem? {
        var out: PlanItem? = null
        synchronized(lock) {
            val list = items.value.map { if (it.id == id) f(it).also { n -> out = n } else it }
            items.value = list
            writeList("items", list) { it.toJson() }
        }
        changed()
        return out
    }

    fun removeItem(id: String) {
        synchronized(lock) {
            val list = items.value.filterNot { it.id == id }
            items.value = list
            writeList("items", list) { it.toJson() }
        }
        changed()
    }

    // ---- Settings ----
    /** Settings: Follow the phone's time zone (and the older TimeBlocks' zone). */
    private fun applyZone(s: Settings) {
        com.pantelmg.tb2cal.model.AppTime.legacy = s.legacyZone.ifEmpty { null }
        com.pantelmg.tb2cal.model.AppTime.home = if (s.followZone) null else s.homeZone.ifEmpty { null }
        com.pantelmg.tb2cal.model.AppTime.ensure()
    }

    fun updateSettings(f: (Settings) -> Settings) {
        synchronized(lock) {
            val old = settings.value
            val s = f(old)
            settings.value = s
            if (old.followZone != s.followZone || old.homeZone != s.homeZone || old.legacyZone != s.legacyZone) applyZone(s)
            sp.edit().putString("settings", s.toJson().toString()).apply()
            // Turning reordering off puts every list back in its normal order. (Other switches, like Import from your
            // Gmail or TB Total, keep the orders: Missing entries are skipped, new ones take their normal place.)
            if (old.allowReorder && !s.allowReorder) clearOrders()
        }
        changed()
    }

    // ---- Session ----
    fun loadSession(): Session = sp.getString("session", null)
        ?.let { runCatching { Session.fromJson(JSONObject(it)) }.getOrNull() } ?: Session()

    fun saveSession(s: Session) {
        sp.edit().putString("session", s.toJson().toString()).commit()
        changed()
    }

    // ---- Pending completions ----
    /**
     * Records a completion in one atomic write: The pending item, its statistics entry and the
     * now-idle session. A crash can't leave the session "running" with the completion already
     * saved (which would complete it a second time). The same session is never added twice.
     */
    fun commitCompletion(c: CompletedBlock, h: HistoryEntry?, idle: Session): Boolean {
        val added: Boolean
        synchronized(lock) {
            added = pending.value.none { it.sameSession(c) }
            val newPending = if (added) pending.value + c else pending.value
            // (No entry yet for one that crossed midnight: It's added once its day is picked.) Records are kept for good.
            val newHistory = if (h == null || history.value.any { it.startWallMs == h.startWallMs && it.name == h.name }) history.value
            else history.value + h
            sp.edit()
                .putString("pending", toArray(newPending) { it.toJson() })
                .putString("history", toArray(newHistory) { it.toJson() })
                .putString("session", idle.toJson().toString())
                .commit()
            pending.value = newPending
            history.value = newHistory
        }
        changed()
        return added
    }

    fun findPending(id: String): CompletedBlock? = pending.value.firstOrNull { it.id == id }

    /**
     * A TimeBlock that crossed midnight goes on [day] (its start or end day): It joins the records (Calendar,
     * Statistics, Goals) there, and can then be added to the phone's calendar (with its real times). Once only.
     */
    fun chooseDay(id: String, day: Long): Boolean {
        synchronized(lock) {
            val c = pending.value.firstOrNull { it.id == id } ?: return false
            if (!c.needsDay || (day != c.startDay && day != c.endDay)) return false
            val list = pending.value.map { if (it.id == id) it.copy(chosenDay = day) else it }
            val h = HistoryEntry(c.name, c.colorKey, c.startWallMs, c.activeMs, day, c.zone, c.endWallMs)
            val newHistory = if (history.value.any { it.startWallMs == h.startWallMs && it.name == h.name }) history.value
            else history.value + h
            sp.edit()
                .putString("pending", toArray(list) { it.toJson() })
                .putString("history", toArray(newHistory) { it.toJson() })
                .commit()
            pending.value = list
            history.value = newHistory
        }
        changed()
        return true
    }

    /** Changes one pending item based on its latest saved state (never a stale copy). */
    fun updatePending(id: String, f: (CompletedBlock) -> CompletedBlock) {
        synchronized(lock) {
            val list = pending.value.map { if (it.id == id) f(it) else it }
            pending.value = list
            writeList("pending", list) { it.toJson() }
        }
        changed()
    }

    fun removePending(id: String) = setPending(pending.value.filterNot { it.id == id })

    fun removeTransferred() = setPending(pending.value.filterNot { it.registered })

    // ---- History (statistics) ----
    /**
     * A TimeBlock that crossed midnight goes to its other day ([day]: its start or end day, as lived): It then
     * counts there in the Calendar, Statistics and Goals. The phone's calendar event keeps its real times.
     */
    fun moveHistoryEntry(name: String, startWallMs: Long, day: Long) {
        synchronized(lock) {
            val list = history.value.map { h ->
                if (h.name != name || h.startWallMs != startWallMs) h
                else if (day != h.livedStartDay && day != h.livedEndDay) h
                else h.copy(day = if (day == h.livedStartDay) null else day)
            }
            if (list == history.value) return
            writeList("history", list) { it.toJson() }
            history.value = list
        }
        changed()
    }

    /** A TimeBlock's comment ([note] null: Removed). Allowed on any day: It's a note, not the record. */
    fun setHistoryNote(name: String, startWallMs: Long, note: String?) {
        synchronized(lock) {
            val list = history.value.map { h ->
                if (h.name == name && h.startWallMs == startWallMs) h.copy(note = note?.trim()?.ifEmpty { null }) else h
            }
            if (list == history.value) return
            writeList("history", list) { it.toJson() }
            history.value = list
        }
        changed()
    }

    /** Records are kept for good (the past is history). */
    fun addHistory(e: HistoryEntry) {
        synchronized(lock) {
            val list = history.value + e
            history.value = list
            writeList("history", list) { it.toJson() }
        }
    }

    /**
     * Deletes one statistic: Every TimeBlock with this name (case and spacing ignored) that counts on a day in
     * [from, toExclusive). Longer periods containing them shrink by the same amount automatically.
     */
    fun removeHistory(nameKey: String, from: java.time.LocalDate, toExclusive: java.time.LocalDate) {
        synchronized(lock) {
            val list = history.value.filterNot {
                val d = it.localDay
                it.name.trim().lowercase() == nameKey && !d.isBefore(from) && d.isBefore(toExclusive)
            }
            history.value = list
            writeList("history", list) { it.toJson() }
        }
        changed()
    }

    /** Data management: Adds imported TimeBlocks (one write). */
    fun addHistoryAll(list: List<HistoryEntry>) {
        synchronized(lock) {
            val all = (history.value + list).sortedBy { it.startWallMs }
            history.value = all
            writeList("history", all) { it.toJson() }
        }
        changed()
    }

    /** Data management: Deletes these TimeBlocks from the records (one write). */
    fun removeHistoryEntries(list: List<HistoryEntry>) {
        val keys = list.map { it.name to it.startWallMs }.toSet()
        synchronized(lock) {
            val all = history.value.filterNot { (it.name to it.startWallMs) in keys }
            history.value = all
            writeList("history", all) { it.toJson() }
        }
        changed()
    }

    /** Deletes one completed TimeBlock from the records (Calendar tab bin). */
    fun removeHistoryEntry(name: String, startWallMs: Long) {
        synchronized(lock) {
            val list = history.value.filterNot { it.name == name && it.startWallMs == startWallMs }
            history.value = list
            writeList("history", list) { it.toJson() }
        }
        changed()
    }

    private fun setPending(list: List<CompletedBlock>) {
        synchronized(lock) {
            pending.value = list
            writeList("pending", list) { it.toJson() }
        }
        changed()
    }

    // ---- Helpers ----
    private fun changed() {
        if (::appCtx.isInitialized) {
            // The TimeBlock manager is quick (no calendar reads): Right away. The others: In the background.
            runCatching { TB2CalWidget.refresh(appCtx) }
            Widgets.refreshSoon(appCtx)
        }
    }

    private fun <T> readList(key: String, parse: (JSONObject) -> T): List<T>? {
        val raw = sp.getString(key, null) ?: return null
        return runCatching {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { parse(arr.getJSONObject(it)) }
        }.getOrNull()
    }

    private fun <T> toArray(list: List<T>, toJson: (T) -> JSONObject): String {
        val arr = JSONArray()
        list.forEach { arr.put(toJson(it)) }
        return arr.toString()
    }

    /**
     * Saves a list. Completed TimeBlocks ("pending", "history") are written to disk before returning, so they're never
     * lost; Everything else (TimeBlock list, goals, Tasks/Events) is written in the background, so taps stay instant.
     */
    private fun <T> writeList(key: String, list: List<T>, toJson: (T) -> JSONObject) {
        val e = sp.edit().putString(key, toArray(list, toJson))
        if (key == "pending" || key == "history") e.commit() else e.apply()
    }
}
