package ar.living.launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.format.TextStyle
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters
import java.util.Locale

/**
 * Family calendar shown instead of the photos: this week's events at the top
 * (next to the clock), the month grid below.
 */
class CalendarBoard(root: View) {
    private val ctx: Context = root.context
    private val weekBox: LinearLayout = root.findViewById(R.id.weekBox)
    private val monthTitle: TextView = root.findViewById(R.id.monthTitle)
    private val monthGrid: LinearLayout = root.findViewById(R.id.monthGrid)
    private val es = Locale("es", "AR")
    private val density = ctx.resources.displayMetrics.density

    companion object {
        const val WEEK_DAYS = 7L
        private const val WEEK_LINES_PER_COLUMN = 8
        private const val ACCENT = 0xFF7FB2FF.toInt()
    }

    /** First and last day the board needs events for. */
    fun range(today: LocalDate): Pair<LocalDate, LocalDate> {
        val (gridStart, gridEnd) = grid(today)
        return minOf(gridStart, today) to maxOf(gridEnd, today.plusDays(WEEK_DAYS - 1))
    }

    private fun grid(today: LocalDate): Pair<LocalDate, LocalDate> {
        val first = today.withDayOfMonth(1)
        val start = first.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))
        val last = today.withDayOfMonth(today.lengthOfMonth())
        val end = last.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        return start to end
    }

    fun render(today: LocalDate, events: List<CalEvent>, configured: Boolean) {
        renderWeek(today, events, configured)
        renderMonth(today, events)
    }

    // ---------- this week ----------

    private fun renderWeek(today: LocalDate, events: List<CalEvent>, configured: Boolean) {
        weekBox.removeAllViews()
        val header = text("ESTA SEMANA", 12f, 0xB3FFFFFF.toInt(), bold = false).apply {
            letterSpacing = 0.08f
            setPadding(0, 0, 0, dp(6))
        }
        weekBox.addView(header)
        if (!configured) {
            weekBox.addView(text("Falta configurar los calendarios de la familia.", 15f, 0xFFFFFFFF.toInt()))
            return
        }

        // Groups: a header per day that has events (today always), then its events.
        val groups = mutableListOf<MutableList<View>>()
        for (i in 0 until WEEK_DAYS) {
            val day = today.plusDays(i)
            val dayEvents = events.filter { it.date == day }
            if (dayEvents.isEmpty() && i != 0L) continue
            val name = when (i) {
                0L -> "Hoy"
                1L -> "Mañana"
                else -> day.dayOfWeek.getDisplayName(TextStyle.FULL, es).replaceFirstChar { it.uppercase() }
            }
            val g = mutableListOf<View>()
            g += text("$name ${day.dayOfMonth}", 14f, if (i == 0L) ACCENT else 0xFFFFFFFF.toInt(), bold = true).apply {
                setPadding(0, dp(4), 0, dp(1))
            }
            if (dayEvents.isEmpty()) g += text("Sin eventos", 13f, 0x80FFFFFF.toInt())
            dayEvents.forEach { g += eventLine(it, 13f, withTime = true) }
            groups += g
        }

        // Two columns, filled top to bottom; a day is never split between columns.
        val columns = listOf(mutableListOf<View>(), mutableListOf())
        var c = 0
        for (g in groups) {
            if (columns[c].isNotEmpty() && columns[c].size + g.size > WEEK_LINES_PER_COLUMN) c++
            if (c > 1) break
            val room = WEEK_LINES_PER_COLUMN - columns[c].size
            if (g.size > room) {
                columns[c] += g.take(room - 1)
                columns[c] += text("+${g.size - room} más", 12f, 0x99FFFFFF.toInt())
            } else columns[c] += g
        }
        val cols = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        columns.filter { it.isNotEmpty() }.forEach { chunk ->
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            chunk.forEach { col.addView(it) }
            cols.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(16)
            })
        }
        weekBox.addView(cols)
    }

    private fun eventLine(e: CalEvent, size: Float, withTime: Boolean): View {
        val time = e.time?.let { String.format(es, "%02d:%02d  ", it.hour, it.minute) } ?: ""
        val tv = text(if (withTime) "$time${e.title}" else e.title, size, 0xFFFFFFFF.toInt())
        tv.compoundDrawablePadding = dp(6)
        tv.setCompoundDrawablesRelative(dot(e.color), null, null, null)
        return tv
    }

    // ---------- month ----------

    private fun renderMonth(today: LocalDate, events: List<CalEvent>) {
        val month = today.month.getDisplayName(TextStyle.FULL_STANDALONE, es).replaceFirstChar { it.uppercase() }
        monthTitle.text = "$month ${today.year}"
        monthGrid.removeAllViews()

        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (d in DayOfWeek.values()) {
            val tv = text(d.getDisplayName(TextStyle.SHORT, es).trimEnd('.').replaceFirstChar { it.uppercase() },
                12f, 0x99FFFFFF.toInt())
            tv.setPadding(dp(8), 0, 0, dp(2))
            head.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        monthGrid.addView(head)

        val (start, end) = grid(today)
        val weeks = (ChronoUnit.DAYS.between(start, end) + 1) / 7
        val byDay = events.groupBy { it.date }
        val perCell = if (weeks >= 6) 1 else 2
        for (w in 0 until weeks) {
            val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (d in 0 until 7L) {
                val day = start.plusDays(w * 7 + d)
                row.addView(cell(day, today, byDay[day].orEmpty(), perCell),
                    LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                        setMargins(dp(2), dp(2), dp(2), dp(2))
                    })
            }
            monthGrid.addView(row, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    private fun cell(day: LocalDate, today: LocalDate, events: List<CalEvent>, perCell: Int): View {
        val inMonth = day.month == today.month
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(2), dp(6), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                setColor(if (day == today) 0x337FB2FF else if (inMonth) 0x1AFFFFFF else 0x08FFFFFF)
            }
            alpha = if (inMonth) 1f else 0.45f
        }
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(text(day.dayOfMonth.toString(), 12f, if (day == today) ACCENT else 0xFFFFFFFF.toInt(), bold = day == today),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        if (events.size > perCell) top.addView(text("+${events.size - perCell}", 11f, 0xB3FFFFFF.toInt()))
        box.addView(top)
        events.take(perCell).forEach { box.addView(eventLine(it, 10f, withTime = false)) }
        return box
    }

    // ---------- helpers ----------

    private fun text(s: String, sp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
        text = s
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(color)
        maxLines = 1
        ellipsize = TextUtils.TruncateAt.END
        gravity = Gravity.CENTER_VERTICAL
        includeFontPadding = false
        setPadding(0, dp(1), 0, dp(1))
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setShadowLayer(6f, 0f, 0f, 0x99000000.toInt())
    }

    private fun dot(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setSize(dp(8), dp(8))
        setBounds(0, 0, dp(8), dp(8))
    }

    private fun dp(v: Int) = (v * density).toInt()
}
