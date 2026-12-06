package ar.living.launcher

import android.content.Context
import android.util.Log
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.time.temporal.TemporalAdjusters

/** One calendar to show: a Google Calendar "secret address in iCal format". */
data class CalendarSource(val name: String, val url: String, val color: Int)

/** One occurrence of an event, already in the TV's time zone. */
data class CalEvent(
    val title: String,
    val calendar: String,
    val color: Int,
    val date: LocalDate,
    /** null for all-day events. */
    val time: LocalDateTime?,
    /** First and last day of the whole event (the same as [date] for one-day events). */
    val first: LocalDate = date,
    val last: LocalDate = date,
) {
    val multiDay get() = last > first
}

/**
 * Minimal iCalendar (.ics) reader: single and recurring events (DAILY/WEEKLY/
 * MONTHLY/YEARLY with INTERVAL, COUNT, UNTIL, BYDAY), EXDATE, moved or cancelled
 * occurrences (RECURRENCE-ID). Enough for Google Calendar family calendars.
 */
object CalendarFeed {
    private const val TAG = "LivingCalendar"
    private const val CACHE_MS = 15 * 60_000L
    private val zone: ZoneId = ZoneId.systemDefault()

    private class Prop(val name: String, val params: Map<String, String>, val value: String)

    private class VEvent(val props: List<Prop>) {
        fun get(n: String) = props.firstOrNull { it.name == n }
        fun all(n: String) = props.filter { it.name == n }
    }

    /** Blocking. Occurrences of all calendars between [from] and [to] (inclusive), sorted. */
    fun load(ctx: Context, sources: List<CalendarSource>, from: LocalDate, to: LocalDate): List<CalEvent> =
        sources.flatMap { src ->
            try {
                expand(parse(text(ctx, src)), src, from, to)
            } catch (e: Exception) {
                Log.w(TAG, "calendar ${src.name} failed", e)
                emptyList()
            }
        }.sortedWith(compareBy({ it.date }, { it.time == null }, { it.time }, { it.title }))

    /** The .ics text, cached for a while; the last copy is kept if the network fails. */
    private fun text(ctx: Context, src: CalendarSource): String {
        if (src.url.startsWith("file:")) return File(src.url.removePrefix("file:")).readText()
        val cache = File(ctx.cacheDir, "cal_${src.url.hashCode()}.ics")
        if (cache.exists() && System.currentTimeMillis() - cache.lastModified() < CACHE_MS) return cache.readText()
        return try {
            val c = URL(src.url).openConnection() as HttpURLConnection
            c.connectTimeout = 10_000
            c.readTimeout = 20_000
            val body = try {
                if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
                c.inputStream.use { String(it.readBytes(), Charsets.UTF_8) }
            } finally {
                c.disconnect()
            }
            cache.writeText(body)
            body
        } catch (e: Exception) {
            if (cache.exists()) cache.readText() else throw e
        }
    }

    // ---------- parsing ----------

    private fun parse(ics: String): List<VEvent> {
        // Unfold: a line starting with a space or tab continues the previous one.
        val lines = mutableListOf<String>()
        for (raw in ics.split("\r\n", "\n")) {
            if ((raw.startsWith(" ") || raw.startsWith("\t")) && lines.isNotEmpty()) {
                lines[lines.size - 1] = lines.last() + raw.substring(1)
            } else lines += raw
        }
        val events = mutableListOf<VEvent>()
        var cur: MutableList<Prop>? = null
        var depth = 0
        for (l in lines) {
            when {
                l == "BEGIN:VEVENT" -> { cur = mutableListOf(); depth = 0 }
                l == "END:VEVENT" -> { cur?.let { events += VEvent(it) }; cur = null }
                cur != null && l.startsWith("BEGIN:") -> depth++ // VALARM inside the event
                cur != null && l.startsWith("END:") -> depth--
                cur != null && depth == 0 -> parseProp(l)?.let { cur!!.add(it) }
            }
        }
        return events
    }

    private fun parseProp(line: String): Prop? {
        val colon = findValueColon(line)
        if (colon < 0) return null
        val head = line.substring(0, colon).split(";")
        val params = head.drop(1).mapNotNull {
            val eq = it.indexOf('=')
            if (eq < 0) null else it.substring(0, eq).uppercase() to it.substring(eq + 1).trim('"')
        }.toMap()
        return Prop(head[0].uppercase(), params, line.substring(colon + 1))
    }

    /** First ':' that is not inside a quoted parameter value. */
    private fun findValueColon(line: String): Int {
        var quoted = false
        for (i in line.indices) {
            when (line[i]) {
                '"' -> quoted = !quoted
                ':' -> if (!quoted) return i
            }
        }
        return -1
    }

    private fun unescape(s: String) =
        s.replace("\\n", " ").replace("\\N", " ").replace("\\,", ",").replace("\\;", ";").replace("\\\\", "\\")

    /** A DATE or DATE-TIME value; DATE-TIMEs are converted to the TV's zone. */
    private class When(val date: LocalDate, val time: LocalDateTime?) {
        val allDay get() = time == null
        fun key(): String = time?.toString() ?: date.toString()
    }

    private fun parseWhen(p: Prop?): When? = p?.let { parseWhen(it.value, it.params) }

    private fun parseWhen(value: String, params: Map<String, String>): When? = try {
        val v = value.trim()
        if (params["VALUE"] == "DATE" || v.length == 8) {
            When(LocalDate.parse(v, DateTimeFormatter.BASIC_ISO_DATE), null)
        } else {
            val ldt = LocalDateTime.parse(v.removeSuffix("Z"), DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
            val src: ZoneId = when {
                v.endsWith("Z") -> ZoneOffset.UTC
                params["TZID"] != null -> try { ZoneId.of(params["TZID"]) } catch (e: Exception) { zone }
                else -> zone
            }
            val local = ldt.atZone(src).withZoneSameInstant(zone).toLocalDateTime()
            When(local.toLocalDate(), local)
        }
    } catch (e: Exception) {
        null
    }

    // ---------- expansion ----------

    private fun expand(events: List<VEvent>, src: CalendarSource, from: LocalDate, to: LocalDate): List<CalEvent> {
        val out = mutableListOf<CalEvent>()
        // Occurrences moved or cancelled individually: uid -> original start keys.
        val overridden = events.filter { it.get("RECURRENCE-ID") != null }
            .groupBy({ it.get("UID")?.value }, { parseWhen(it.get("RECURRENCE-ID"))?.key() })

        for (ev in events) {
            if (ev.get("STATUS")?.value == "CANCELLED") continue
            val start = parseWhen(ev.get("DTSTART")) ?: continue
            val end = parseWhen(ev.get("DTEND"))
            val title = unescape(ev.get("SUMMARY")?.value ?: "(sin título)")
            // All-day events can span days: DTEND is exclusive.
            val days = if (start.allDay && end != null) ChronoUnit.DAYS.between(start.date, end.date).coerceIn(1, 60) else 1

            fun emit(w: When) {
                for (d in 0 until days) {
                    val date = w.date.plusDays(d)
                    if (date < from || date > to) continue
                    out += CalEvent(title, src.name, src.color, date, if (d == 0L) w.time else null,
                        w.date, w.date.plusDays(days - 1))
                }
            }

            val rrule = ev.get("RRULE")?.value
            if (rrule == null || ev.get("RECURRENCE-ID") != null) {
                emit(start)
                continue
            }
            val skip = ev.all("EXDATE").flatMap { p -> p.value.split(",").mapNotNull { parseWhen(it, p.params)?.key() } }.toMutableSet()
            overridden[ev.get("UID")?.value]?.filterNotNull()?.let { skip += it }
            for (w in occurrences(start, rrule, to)) {
                if (w.key() !in skip) emit(w)
            }
        }
        return out
    }

    private fun occurrences(start: When, rule: String, to: LocalDate): Sequence<When> = sequence {
        val r = rule.split(";").mapNotNull {
            val eq = it.indexOf('=')
            if (eq < 0) null else it.substring(0, eq).uppercase() to it.substring(eq + 1)
        }.toMap()
        val freq = r["FREQ"] ?: return@sequence
        val interval = r["INTERVAL"]?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val count = r["COUNT"]?.toIntOrNull()
        val until = r["UNTIL"]?.let { parseWhen(it, emptyMap())?.date }
        val byDay = r["BYDAY"]?.split(",")?.filter { it.isNotBlank() }.orEmpty()
        val time = start.time?.toLocalTime()

        fun at(d: LocalDate) = When(d, time?.let { d.atTime(it) })

        var emitted = 0
        var guard = 0
        fun ok(d: LocalDate) = (until == null || d <= until) && (count == null || emitted < count)

        when (freq) {
            "WEEKLY" -> {
                // Weeks start on WKST (Google uses SU or MO); it matters for INTERVAL=2.
                val wkst = r["WKST"]?.let { dow(it) } ?: DayOfWeek.MONDAY
                fun offset(d: DayOfWeek) = ((d.value - wkst.value + 7) % 7).toLong()
                val days = (if (byDay.isEmpty()) listOf(start.date.dayOfWeek) else byDay.mapNotNull { dow(it.takeLast(2)) })
                    .sortedBy { offset(it) }
                var weekStart = start.date.with(TemporalAdjusters.previousOrSame(wkst))
                while (weekStart <= to && guard++ < 3000) {
                    for (dw in days) {
                        val d = weekStart.plusDays(offset(dw))
                        if (d < start.date) continue
                        if (!ok(d) || d > to) return@sequence
                        emitted++
                        yield(at(d))
                    }
                    weekStart = weekStart.plusWeeks(interval.toLong())
                }
            }
            "MONTHLY" -> {
                var month = start.date.withDayOfMonth(1)
                while (month <= to && guard++ < 1200) {
                    val d: LocalDate? = if (byDay.isNotEmpty()) nthWeekday(month, byDay[0])
                    else start.date.dayOfMonth.takeIf { it <= month.lengthOfMonth() }?.let { month.withDayOfMonth(it) }
                    if (d != null && d >= start.date) {
                        if (!ok(d) || d > to) return@sequence
                        emitted++
                        yield(at(d))
                    }
                    month = month.plusMonths(interval.toLong())
                }
            }
            "YEARLY", "DAILY" -> {
                var d = start.date
                while (d <= to && guard++ < 20000) {
                    if (!ok(d)) return@sequence
                    emitted++
                    yield(at(d))
                    d = if (freq == "YEARLY") start.date.plusYears(interval.toLong() * emitted) else d.plusDays(interval.toLong())
                }
            }
        }
    }

    private fun dow(s: String): DayOfWeek? = when (s) {
        "MO" -> DayOfWeek.MONDAY
        "TU" -> DayOfWeek.TUESDAY
        "WE" -> DayOfWeek.WEDNESDAY
        "TH" -> DayOfWeek.THURSDAY
        "FR" -> DayOfWeek.FRIDAY
        "SA" -> DayOfWeek.SATURDAY
        "SU" -> DayOfWeek.SUNDAY
        else -> null
    }

    /** "2MO" = second Monday of the month, "-1FR" = last Friday. */
    private fun nthWeekday(month: LocalDate, spec: String): LocalDate? {
        val d = dow(spec.takeLast(2)) ?: return null
        val n = spec.dropLast(2).toIntOrNull() ?: 1
        val r = if (n > 0) month.with(TemporalAdjusters.dayOfWeekInMonth(n, d))
        else month.with(TemporalAdjusters.lastInMonth(d)).minusWeeks((-n - 1).toLong())
        return r.takeIf { it.month == month.month }
    }
}
