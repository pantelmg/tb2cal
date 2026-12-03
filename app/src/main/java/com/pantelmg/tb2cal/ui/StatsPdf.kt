package com.pantelmg.tb2cal.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.net.Uri
import com.pantelmg.tb2cal.model.Fmt
import com.pantelmg.tb2cal.model.GoogleColors
import com.pantelmg.tb2cal.model.HistoryEntry
import com.pantelmg.tb2cal.model.Plan
import com.pantelmg.tb2cal.model.PlanOccurrence
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.Month
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale

/**
 * Writes the Statistics graph of one period as an A4 PDF: Title, period, total, the stacked-column graph with
 * its axes, the pie of each TimeBlock's share, a table of every TimeBlock name (count, total, share), then the
 * period's TimeBlocks that have a comment (when, time, name, comment). Long
 * tables continue on more pages.
 */
internal object StatsPdf {
    private const val W = 595 // A4 in points
    private const val H = 842
    private const val M = 40f
    private const val DEFAULT_COLOR = 0xFF1565C0.toInt()

    /**
     * "TB2Cal Statistics " + only the period shown: Daily "11 Nov 2026", weekly "09 to 15 Nov 2026" or "27 Oct to 02 Nov 2026"
     * (and "29 Dec 2025 to 04 Jan 2026" across years), monthly "Oct 2026", yearly "2026".
     */
    fun fileName(period: StatsPeriod, start: LocalDate, end: LocalDate): String {
        fun f(d: LocalDate, pattern: String) = d.format(DateTimeFormatter.ofPattern(pattern, Locale.ENGLISH))
        val last = end.minusDays(1)
        val name = when (period) {
            StatsPeriod.DAILY -> f(start, "dd MMM yyyy")
            StatsPeriod.WEEKLY -> when {
                start.year != last.year -> "${f(start, "dd MMM yyyy")} to ${f(last, "dd MMM yyyy")}"
                start.month != last.month -> "${f(start, "dd MMM")} to ${f(last, "dd MMM yyyy")}"
                else -> "${f(start, "dd")} to ${f(last, "dd MMM yyyy")}"
            }
            StatsPeriod.MONTHLY -> f(start, "MMM yyyy")
            StatsPeriod.YEARLY -> "${start.year}"
        }
        return "TB2Cal Statistics $name.pdf"
    }

    fun write(
        ctx: Context,
        uri: Uri,
        history: List<HistoryEntry>,
        rows: List<StatRow>,
        period: StatsPeriod,
        periodTitle: String,
        start: LocalDate,
        end: LocalDate,
        /** The TimeBlocks graph and table. */
        includeTimeBlocks: Boolean = true,
        /** Tasks and/or Events: Section title ("Completed tasks"…), or null for none; And the completed ones. */
        planTitle: String? = null,
        planDone: List<PlanOccurrence> = emptyList(),
    ) {
        val locale = Locale.getDefault()
        val doc = PdfDocument()
        try {
            val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF202124.toInt(); textSize = 11f }
            val bold = Paint(text).apply { typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD) }
            val title = Paint(bold).apply { textSize = 20f }
            val gray = Paint(text).apply { color = 0xFF5F6368.toInt(); textSize = 9f }
            val grayRight = Paint(gray).apply { textAlign = Paint.Align.RIGHT }
            val grayCenter = Paint(gray).apply { textAlign = Paint.Align.CENTER }
            val textRight = Paint(text).apply { textAlign = Paint.Align.RIGHT }
            val boldRight = Paint(bold).apply { textAlign = Paint.Align.RIGHT }
            val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFDADCE0.toInt(); strokeWidth = 0.7f }
            val axis = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF9AA0A6.toInt(); strokeWidth = 1f }
            val fill = Paint(Paint.ANTI_ALIAS_FLAG)

            var pageNo = 1
            var page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
            var c: Canvas = page.canvas

            // ---- Header ----
            val total = rows.sumOf { it.totalMs }
            val count = rows.sumOf { it.count }
            c.drawText("TB2Cal · Statistics", M, 60f, title)
            c.drawText("${period.label} · $periodTitle", M, 82f, bold)
            if (includeTimeBlocks) c.drawText("Total: ${Fmt.duration(total)} · $count TimeBlock(s)", M, 100f, text)
            else if (planTitle != null) c.drawText("${planDone.size} completed", M, 100f, text)
            val now = LocalDateTime.now().format(DateTimeFormatter.ofPattern("d MMM yyyy, HH:mm", locale))
            c.drawText("Exported $now", M, 116f, gray)

            val right = W - M
            var y = 140f
            if (includeTimeBlocks) {
            // ---- Graph ----
            val left = M + 40f
            val top = 150f
            val bottom = 420f
            val n = statsBucketCount(period, start, end)
            val buckets = statsBuckets(history, period, start, end)
            val maxMs = (buckets.maxOfOrNull { it.values.sum() } ?: 0L).coerceAtLeast(60_000L)
            val colors = rows.associate { it.key to (GoogleColors.byKey(it.colorKey)?.argb?.toInt() ?: DEFAULT_COLOR) }

            for (f in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                val y = bottom - (bottom - top) * f
                c.drawLine(left, y, right, y, if (f == 0f) axis else line)
                c.drawText(if (f == 0f) "0" else Fmt.duration((maxMs * f).toLong()), left - 6f, y + 3f, grayRight)
            }
            val gap = if (n > 12) 2f else 6f
            val barW = (right - left - gap * (n - 1)) / n
            buckets.forEachIndexed { i, b ->
                val x = left + i * (barW + gap)
                var y = bottom
                rows.forEach { r ->
                    val v = b[r.key] ?: return@forEach
                    val h = (bottom - top) * v / maxMs
                    fill.color = colors[r.key] ?: DEFAULT_COLOR
                    c.drawRect(x, y - h, x + barW, y, fill)
                    y -= h
                }
                val label = xLabel(period, start, i, locale)
                if (label.isNotEmpty()) c.drawText(label, x + barW / 2, bottom + 14f, grayCenter)
            }
            val axisName = when (period) {
                StatsPeriod.DAILY -> "Hour of the day"
                StatsPeriod.WEEKLY -> "Day of the week"
                StatsPeriod.MONTHLY -> "Day of the month"
                StatsPeriod.YEARLY -> "Month"
            }
            c.drawText(axisName, (left + right) / 2, bottom + 30f, grayCenter)

            // ---- Pie: Each TimeBlock's share, clockwise from the top in the table's order ----
            val pieTop = bottom + 50f
            val pieD = 150f
            if (total > 0) {
                val oval = android.graphics.RectF(W / 2f - pieD / 2, pieTop, W / 2f + pieD / 2, pieTop + pieD)
                val cx = W / 2f
                val cy = pieTop + pieD / 2
                val rad = pieD / 2
                var angle = -90f
                val sweeps = rows.map { 360f * it.totalMs / total }
                rows.forEachIndexed { i, r ->
                    fill.color = colors[r.key] ?: DEFAULT_COLOR
                    c.drawArc(oval, angle, sweeps[i], true, fill)
                    angle += sweeps[i]
                }
                if (rows.size > 1) {
                    val sep = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt(); strokeWidth = 1.5f }
                    angle = -90f
                    sweeps.forEach { sw ->
                        val a = Math.toRadians(angle.toDouble())
                        c.drawLine(cx, cy, cx + rad * kotlin.math.cos(a).toFloat(), cy + rad * kotlin.math.sin(a).toFloat(), sep)
                        angle += sw
                    }
                }
                // Percentages inside the slices of 6% and more (the table lists them all).
                val pct = Paint(bold).apply { color = 0xFFFFFFFF.toInt(); textSize = 10f; textAlign = Paint.Align.CENTER }
                angle = -90f
                rows.forEachIndexed { i, r ->
                    val sw = sweeps[i]
                    if (sw >= 360f * 0.06f) {
                        val mid = Math.toRadians((angle + sw / 2).toDouble())
                        val dist = if (rows.size == 1) 0f else rad * 0.62f
                        c.drawText(shareText(r.totalMs, total), cx + dist * kotlin.math.cos(mid).toFloat(),
                            cy + dist * kotlin.math.sin(mid).toFloat() + 3.5f, pct)
                    }
                    angle += sw
                }
            }

            // ---- Table ----
            val colCount = 380f
            val colTotal = 460f
            val colShare = right
            fun header(y: Float) {
                c.drawText("TimeBlock", M + 18f, y, bold)
                c.drawText("Count", colCount, y, boldRight)
                c.drawText("Total", colTotal, y, boldRight)
                c.drawText("Share", colShare, y, boldRight)
                c.drawLine(M, y + 6f, right, y + 6f, axis)
            }
            y = if (total > 0) pieTop + pieD + 40f else bottom + 66f
            header(y)
            y += 24f
            rows.forEach { r ->
                if (y > H - M) {
                    doc.finishPage(page)
                    pageNo++
                    page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
                    c = page.canvas
                    y = M + 20f
                    header(y)
                    y += 24f
                }
                fill.color = colors[r.key] ?: DEFAULT_COLOR
                c.drawRect(M, y - 9f, M + 10f, y + 1f, fill)
                c.drawText(ellipsize(r.name, text, colCount - 50f - (M + 18f)), M + 18f, y, text)
                c.drawText("${r.count}", colCount, y, textRight)
                c.drawText(Fmt.duration(r.totalMs), colTotal, y, textRight)
                val share = if (total > 0) r.totalMs * 100.0 / total else 0.0
                c.drawText(String.format(locale, "%.1f%%", share), colShare, y, textRight)
                c.drawLine(M, y + 6f, right, y + 6f, line)
                y += 20f
            }

            // ---- Comments: Every TimeBlock of the period with a comment, in order (as lived) ----
            val commented = history.filter { h ->
                val d = h.localDay
                !h.note.isNullOrBlank() && !d.isBefore(start) && d.isBefore(end)
            }.sortedBy { it.localStart }
            if (commented.isNotEmpty()) {
                fun nextPage() {
                    doc.finishPage(page)
                    pageNo++
                    page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
                    c = page.canvas
                    y = M + 20f
                }
                y += 26f
                if (y > H - M - 60f) nextPage()
                c.drawText("Comments", M, y, title.let { Paint(it).apply { textSize = 15f } })
                y += 22f
                val when_ = DateTimeFormatter.ofPattern("EEE dd/MM/yy · HH:mm", Locale.ENGLISH)
                commented.forEach { h ->
                    val lines = wrap(h.note ?: "", text, right - (M + 18f))
                    if (y + 16f + lines.size * 14f > H - M) nextPage()
                    fill.color = GoogleColors.byKey(h.colorKey)?.argb?.toInt() ?: DEFAULT_COLOR
                    c.drawRect(M, y - 9f, M + 10f, y + 1f, fill)
                    c.drawText(
                        ellipsize("${h.localStart.format(when_)} · ${Fmt.duration(h.activeMs)} ${h.name}", bold, right - (M + 18f)),
                        M + 18f, y, bold
                    )
                    y += 15f
                    lines.forEach { l ->
                        c.drawText(l, M + 18f, y, text)
                        y += 14f
                    }
                    c.drawLine(M, y - 6f, right, y - 6f, line)
                    y += 10f
                }
            }
            }

            // ---- Completed tasks / events ----
            if (planTitle != null) {
                val colTime = M + 92f
                val colTitle = M + 190f
                fun planHeader(at: Float) {
                    c.drawText("Date", M, at, bold)
                    c.drawText("Time", colTime, at, bold)
                    c.drawText("Title", colTitle, at, bold)
                    c.drawText("Type", right, at, boldRight)
                    c.drawLine(M, at + 6f, right, at + 6f, axis)
                }
                fun newPage() {
                    doc.finishPage(page)
                    pageNo++
                    page = doc.startPage(PdfDocument.PageInfo.Builder(W, H, pageNo).create())
                    c = page.canvas
                    y = M + 20f
                }
                y += if (includeTimeBlocks) 30f else 0f
                if (y > H - M - 60f) newPage()
                c.drawText(planTitle, M, y, title.let { Paint(it).apply { textSize = 15f } })
                y += 24f
                if (planDone.isEmpty()) {
                    c.drawText("None completed in this period.", M, y, gray)
                } else {
                    planHeader(y)
                    y += 24f
                    planDone.forEach { o ->
                        if (y > H - M) {
                            newPage()
                            planHeader(y)
                            y += 24f
                        }
                        val day = o.day ?: Plan.dayOf(o.startMs)
                        c.drawText(Plan.shortDate(day), M, y, text)
                        val time = if (o.day == null) "Done " + java.text.SimpleDateFormat("HH:mm", locale).format(java.util.Date(o.startMs))
                        else Plan.timeText(o.item) ?: "—"
                        c.drawText(ellipsize(time, text, colTitle - colTime - 8f), colTime, y, text)
                        // Kind, with "Added in retrospect" / "Ticked later" when so (Settings: Allow previous day editing).
                        val kind = (Plan.honestyNotes(o.item, o.day) + o.item.kind.label).joinToString(" · ")
                        c.drawText(ellipsize(o.item.title, text, right - textRight.measureText(kind) - 12f - colTitle), colTitle, y, text)
                        c.drawText(kind, right, y, textRight)
                        c.drawLine(M, y + 6f, right, y + 6f, line)
                        y += 20f
                    }
                }
            }
            doc.finishPage(page)

            val out = ctx.contentResolver.openOutputStream(uri) ?: throw IOException("Can't open the file.")
            out.use { doc.writeTo(it) }
        } finally {
            doc.close()
        }
    }

    /** Daily: Every 3rd hour. Weekly: Short day names. Monthly: 1, 5, 10, 15… Yearly: Short month names. */
    private fun xLabel(p: StatsPeriod, start: LocalDate, i: Int, locale: Locale): String = when (p) {
        StatsPeriod.DAILY -> if (i % 3 == 0) "$i:00" else ""
        StatsPeriod.WEEKLY -> start.plusDays(i.toLong()).dayOfWeek.getDisplayName(TextStyle.SHORT, locale)
        StatsPeriod.MONTHLY -> if (i == 0 || (i + 1) % 5 == 0) "${i + 1}" else ""
        StatsPeriod.YEARLY -> Month.of(i + 1).getDisplayName(TextStyle.SHORT, locale)
    }

    /** Splits [s] into lines that fit [width] (words kept whole unless one alone is too wide). */
    private fun wrap(s: String, p: Paint, width: Float): List<String> {
        val out = mutableListOf<String>()
        s.split('\n').forEach { para ->
            var line = ""
            para.split(' ').filter { it.isNotEmpty() }.forEach { w ->
                val tryLine = if (line.isEmpty()) w else "$line $w"
                if (p.measureText(tryLine) <= width) line = tryLine
                else {
                    if (line.isNotEmpty()) out += line
                    line = if (p.measureText(w) <= width) w else ellipsize(w, p, width)
                }
            }
            out += line
        }
        return out.ifEmpty { listOf("") }
    }

    private fun ellipsize(s: String, p: Paint, maxW: Float): String {
        if (p.measureText(s) <= maxW) return s
        var t = s
        while (t.isNotEmpty() && p.measureText("$t…") > maxW) t = t.dropLast(1)
        return "$t…"
    }
}
