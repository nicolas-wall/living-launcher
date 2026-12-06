package ar.living.launcher

import android.content.Context
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.AbsoluteSizeSpan
import android.text.style.ForegroundColorSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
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
 * (next to the clock), and four weeks below that scroll a week at a time.
 */
class CalendarBoard(root: View) {
    private val ctx: Context = root.context
    private val weekBox: LinearLayout = root.findViewById(R.id.weekBox)
    private val monthTitle: TextView = root.findViewById(R.id.monthTitle)
    private val monthGrid: LinearLayout = root.findViewById(R.id.monthGrid)
    private val es = Locale("es", "AR")
    private val density = ctx.resources.displayMetrics.density

    private var today: LocalDate = LocalDate.now()
    private var events: List<CalEvent> = emptyList()
    /** Weeks scrolled down from the current one. */
    private var offset = 0

    companion object {
        const val WEEK_DAYS = 7L
        private const val WEEKS_SHOWN = 4
        /** How far down the calendar can scroll, in weeks (about six months). */
        const val MAX_OFFSET = 24
        private const val WEEK_COLUMNS = 3
        private const val WEEK_LINES_PER_COLUMN = 6
        private const val CELL_EVENTS = 4
        /** Rows of multi-day bars per week; more than that fall back to one line per day. */
        private const val MAX_LANES = 2
        private const val LANE_DP = 15
        private const val LANE_GAP_DP = 2
        /** Height of the day-number line at the top of each cell. */
        private const val DAY_LABEL_DP = 16
        private const val CELL_TOP_DP = 3
        /** About how many characters of 9.5sp text fit on one line of a day cell. */
        private const val CELL_LINE_CHARS = 22
        private const val ACCENT = 0xFF7FB2FF.toInt()
    }

    private fun weekStart(d: LocalDate) = d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY))

    /** First and last day the board needs events for. */
    fun range(today: LocalDate): Pair<LocalDate, LocalDate> {
        val start = weekStart(today)
        return start to start.plusWeeks((MAX_OFFSET + WEEKS_SHOWN).toLong()).minusDays(1)
    }

    fun render(today: LocalDate, events: List<CalEvent>, configured: Boolean) {
        this.today = today
        this.events = events
        renderWeek(configured)
        renderGrid()
    }

    /** Moves the grid [delta] weeks. Returns false when it can't move (already at the top or the end). */
    fun scroll(delta: Int): Boolean {
        val n = (offset + delta).coerceIn(0, MAX_OFFSET)
        if (n == offset) return false
        offset = n
        renderGrid()
        return true
    }

    fun scrollTo(weeks: Int) {
        offset = weeks.coerceIn(0, MAX_OFFSET)
        renderGrid()
    }

    // ---------- this week ----------

    private fun renderWeek(configured: Boolean) {
        weekBox.removeAllViews()
        weekBox.addView(text("ESTA SEMANA", 11f, 0xB3FFFFFF.toInt()).apply {
            letterSpacing = 0.08f
            setPadding(0, 0, 0, dp(4))
        })
        if (!configured) {
            weekBox.addView(text("Falta configurar los calendarios de la familia.", 13f, 0xFFFFFFFF.toInt()))
            return
        }

        // Groups: a header per day that has events (today always), then its events.
        val groups = mutableListOf<List<View>>()
        for (i in 0 until WEEK_DAYS) {
            val day = today.plusDays(i)
            // A multi-day event is listed once: on its first day, or today if it already started.
            val dayEvents = events.filter { it.date == day && (!it.multiDay || day == maxOf(it.first, today)) }
            if (dayEvents.isEmpty() && i != 0L) continue
            val name = when (i) {
                0L -> "Hoy"
                1L -> "Mañana"
                else -> day.dayOfWeek.getDisplayName(TextStyle.FULL, es).replaceFirstChar { it.uppercase() }
            }
            val g = mutableListOf<View>()
            g += text("$name ${day.dayOfMonth}", 13f, if (i == 0L) ACCENT else 0xFFFFFFFF.toInt(), bold = true).apply {
                setPadding(0, dp(3), 0, dp(1))
            }
            if (dayEvents.isEmpty()) g += text("Sin eventos", 12f, 0x80FFFFFF.toInt())
            dayEvents.forEach { g += eventLine(it, 12f, withTime = true) }
            groups += g
        }

        // Columns filled top to bottom; a day is never split between columns.
        val columns = List(WEEK_COLUMNS) { mutableListOf<View>() }
        var c = 0
        for (g in groups) {
            if (columns[c].isNotEmpty() && columns[c].size + g.size > WEEK_LINES_PER_COLUMN) c++
            if (c >= WEEK_COLUMNS) break
            val room = WEEK_LINES_PER_COLUMN - columns[c].size
            if (g.size > room) {
                columns[c] += g.take(room - 1)
                columns[c] += text("+${g.size - room + 1} más", 11f, 0x99FFFFFF.toInt())
            } else columns[c] += g
        }
        val cols = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        columns.forEach { chunk ->
            val col = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            chunk.forEach { col.addView(it) }
            cols.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(12)
            })
        }
        weekBox.addView(cols)
    }

    private fun eventLine(e: CalEvent, size: Float, withTime: Boolean): View {
        val gap = if (size < 11f) " " else "  "
        val time = if (withTime) e.time?.let { String.format(es, "%02d:%02d", it.hour, it.minute) + gap } ?: "" else ""
        val until = if (withTime && e.multiDay && size >= 11f) "  · hasta el " + shortDate(e.last) else ""
        val tv = text("$time${e.title}$until", size, 0xFFFFFFFF.toInt())
        tv.compoundDrawablePadding = dp(5)
        tv.setCompoundDrawablesRelative(dot(e.color, if (size < 11f) 6 else 7), null, null, null)
        return tv
    }

    // ---------- weeks grid ----------

    private fun shortDate(d: LocalDate) =
        "${d.dayOfMonth} " + d.month.getDisplayName(TextStyle.SHORT, es).trimEnd('.')

    private fun monthName(d: LocalDate) =
        d.month.getDisplayName(TextStyle.FULL_STANDALONE, es).replaceFirstChar { it.uppercase() }

    private fun renderGrid() {
        val start = weekStart(today).plusWeeks(offset.toLong())
        val end = start.plusWeeks(WEEKS_SHOWN.toLong()).minusDays(1)

        val title = SpannableStringBuilder()
        title.append(
            when {
                start.month == end.month -> "${monthName(start)} ${start.year}"
                start.year == end.year -> "${monthName(start)} – ${monthName(end)} ${end.year}"
                else -> "${monthName(start)} ${start.year} – ${monthName(end)} ${end.year}"
            }
        )
        val hintStart = title.length
        title.append(if (offset == 0) "     ▼ ver más semanas" else "     ▲▼ semanas · OK vuelve a hoy")
        title.setSpan(AbsoluteSizeSpan(11, true), hintStart, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        title.setSpan(ForegroundColorSpan(0x80FFFFFF.toInt()), hintStart, title.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        monthTitle.text = title

        monthGrid.removeAllViews()
        val head = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (d in DayOfWeek.values()) {
            val tv = text(d.getDisplayName(TextStyle.SHORT, es).trimEnd('.').replaceFirstChar { it.uppercase() },
                11f, 0x99FFFFFF.toInt())
            tv.setPadding(dp(8), 0, 0, dp(2))
            head.addView(tv, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }
        monthGrid.addView(head)

        for (w in 0 until WEEKS_SHOWN) {
            val ws = start.plusWeeks(w.toLong())
            monthGrid.addView(weekRow(ws), LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
    }

    private fun key(e: CalEvent) = Triple(e.title, e.calendar, e.first)

    /**
     * One week: the day cells, and over them the multi-day events drawn as bars
     * that cross the days they last (like Google Calendar), instead of repeating.
     */
    private fun weekRow(ws: LocalDate): View {
        val we = ws.plusDays(6)
        val spans = events.filter { it.multiDay && it.last >= ws && it.first <= we }
            .distinctBy { key(it) }
            .sortedWith(compareBy({ it.first }, { -ChronoUnit.DAYS.between(it.first, it.last) }))
        val lanes = mutableListOf<MutableList<CalEvent>>()
        val overflow = mutableSetOf<Triple<String, String, LocalDate>>()
        for (e in spans) {
            val lane = lanes.firstOrNull { l -> l.none { it.first <= e.last && e.first <= it.last } }
            when {
                lane != null -> lane += e
                lanes.size < MAX_LANES -> lanes += mutableListOf(e)
                else -> overflow += key(e)
            }
        }

        val row = FrameLayout(ctx)
        val cells = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        for (d in 0 until 7L) {
            val day = ws.plusDays(d)
            val singles = events.filter { it.date == day && (!it.multiDay || key(it) in overflow) }
            cells.addView(cell(day, singles, lanes.size),
                LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f).apply {
                    setMargins(dp(2), dp(2), dp(2), dp(2))
                })
        }
        row.addView(cells, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        if (lanes.isNotEmpty()) {
            val bars = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            for (lane in lanes) {
                // Each day gets the same weight as a cell, so the bars line up with the days.
                val line = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
                var cursor = ws
                for (e in lane.sortedBy { it.first }) {
                    val s = maxOf(e.first, ws)
                    val en = minOf(e.last, we)
                    val gap = ChronoUnit.DAYS.between(cursor, s)
                    if (gap > 0) line.addView(View(ctx), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, gap.toFloat()))
                    // Ends line up with the one-day chips inside the cells; where it continues, it runs to the edge.
                    val slot = FrameLayout(ctx).apply {
                        setPadding(dp(if (s > e.first) 2 else 8), 0, dp(if (en < e.last) 2 else 8), 0)
                    }
                    slot.addView(bar(e, s > e.first, en < e.last),
                        FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
                    if (en < today) slot.alpha = 0.45f
                    line.addView(slot, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT,
                        (ChronoUnit.DAYS.between(s, en) + 1).toFloat()))
                    cursor = en.plusDays(1)
                }
                val rest = ChronoUnit.DAYS.between(cursor, we) + 1
                if (rest > 0) line.addView(View(ctx), LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, rest.toFloat()))
                bars.addView(line, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(LANE_DP)).apply {
                    bottomMargin = dp(LANE_GAP_DP)
                })
            }
            row.addView(bars, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(2 + CELL_TOP_DP + DAY_LABEL_DP)
            })
        }
        return row
    }

    /** A multi-day event; square ends where it continues into the previous or next week. */
    private fun bar(e: CalEvent, fromBefore: Boolean, goesOn: Boolean): View {
        val r = dp(4).toFloat()
        val l = if (fromBefore) 0f else r
        val rt = if (goesOn) 0f else r
        return text((if (fromBefore) "‹ " else "") + e.title, 9.5f, 0xFFFFFFFF.toInt()).apply {
            setPadding(dp(6), 0, dp(6), 0)
            background = GradientDrawable().apply {
                cornerRadii = floatArrayOf(l, l, rt, rt, rt, rt, l, l)
                setColor((e.color and 0x00FFFFFF) or 0xB3000000.toInt())
            }
        }
    }

    private fun cell(day: LocalDate, events: List<CalEvent>, lanes: Int): View {
        val past = day < today
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(6), dp(CELL_TOP_DP), dp(6), 0)
            background = GradientDrawable().apply {
                cornerRadius = dp(8).toFloat()
                if (day == today) {
                    // Today stands out: brighter fill and an accent border.
                    setColor(0x4D7FB2FF)
                    setStroke(dp(2), ACCENT)
                } else setColor(0x1AFFFFFF)
            }
            alpha = if (past) 0.45f else 1f
        }
        // Day number; the 1st also says the month, so the scrolling weeks stay clear.
        val label = when {
            day == today -> "Hoy ${day.dayOfMonth}"
            day.dayOfMonth == 1 -> shortDate(day)
            else -> day.dayOfMonth.toString()
        }
        // Room in lines: a chip takes one, a timed event one or two (long titles wrap).
        val room = (CELL_EVENTS - lanes).coerceAtLeast(1)
        val ordered = events.sortedBy { it.time != null }
        fun cost(e: CalEvent) = if (e.time == null || e.title.length + 8 <= CELL_LINE_CHARS) 1 else 2
        val shown = mutableListOf<CalEvent>()
        var used = 0
        for (e in ordered) {
            if (used + cost(e) > room) break
            shown += e
            used += cost(e)
        }
        val hidden = events.size - shown.size
        val top = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        top.addView(text(label, 11f, if (day == today) ACCENT else 0xFFFFFFFF.toInt(), bold = day == today || day.dayOfMonth == 1),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f))
        if (hidden > 0) top.addView(text("+$hidden", 10f, 0xB3FFFFFF.toInt()))
        box.addView(top, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(DAY_LABEL_DP)))
        // Room for the multi-day bars drawn over the cells.
        if (lanes > 0) box.addView(View(ctx), LinearLayout.LayoutParams(1, lanes * dp(LANE_DP + LANE_GAP_DP)))
        // Like Google Calendar: all-day events as painted chips first, then timed ones with a dot and the hour.
        shown.forEach { e ->
            if (e.time == null) {
                box.addView(bar(e, fromBefore = false, goesOn = false),
                    LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, dp(LANE_DP)).apply {
                        bottomMargin = dp(LANE_GAP_DP)
                    })
            } else box.addView(timedLine(e))
        }
        return box
    }

    /** "● 18:30 Title" in a day cell, wrapping to a second line when the title is long. */
    private fun timedLine(e: CalEvent): View {
        val t = e.time!!
        val sb = SpannableStringBuilder("● ")
        sb.setSpan(ForegroundColorSpan(e.color), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.setSpan(AbsoluteSizeSpan(11, true), 0, 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        val timeStart = sb.length
        sb.append(String.format(es, "%02d:%02d ", t.hour, t.minute))
        sb.setSpan(ForegroundColorSpan(0xB3FFFFFF.toInt()), timeStart, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sb.append(e.title)
        return text(sb, 9.5f, 0xFFFFFFFF.toInt()).apply {
            maxLines = 2
            gravity = Gravity.TOP
            setLineSpacing(0f, 0.95f)
        }
    }

    // ---------- helpers ----------

    private fun text(s: CharSequence, sp: Float, color: Int, bold: Boolean = false) = TextView(ctx).apply {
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

    private fun dot(color: Int, size: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setBounds(0, 0, dp(size), dp(size))
    }

    private fun dp(v: Int) = (v * density).toInt()
}
