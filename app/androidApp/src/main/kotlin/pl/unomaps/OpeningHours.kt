package pl.unomaps

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.temporal.ChronoUnit

/*
 * Reads the common forms of OpenStreetMap `opening_hours`: "24/7", and rules such as
 * "Mo-Fr 06:00-22:00; Sa,Su 08:00-20:00; PH off", including ranges past midnight.
 * Anything else (months, weeks, sunrise, comments, "+") gives null: better no answer than a wrong one.
 */

private val DAYS = listOf("Mo", "Tu", "We", "Th", "Fr", "Sa", "Su")
private val TIMES = Regex("""(\d{1,2}):(\d{2})-(\d{1,2}):(\d{2})""")

/** `days` is null when the rule names none, so it covers every day. */
private class Rule(val days: Set<DayOfWeek>?, val holidays: Boolean, val open: List<IntRange>)

private fun parseDays(text: String): Pair<Set<DayOfWeek>, Boolean>? {
    val days = mutableSetOf<DayOfWeek>()
    var holidays = false
    for (part in text.split(',')) {
        if (part == "PH") {
            holidays = true
            continue
        }
        val ends = part.split('-').map { DAYS.indexOf(it) }
        if (ends.size > 2 || ends.any { it < 0 }) return null
        var day = ends.first()
        days += DayOfWeek.of(day + 1)
        while (day != ends.last()) {
            day = (day + 1) % 7
            days += DayOfWeek.of(day + 1)
        }
    }
    return days to holidays
}

/** Minutes from midnight; a range ending at or before its start runs into the next day. */
private fun parseTimes(text: String): List<IntRange>? = text.split(',').map { range ->
    val (h1, m1, h2, m2) = TIMES.matchEntire(range)?.destructured ?: return null
    if (h1.toInt() > 24 || h2.toInt() > 24 || m1.toInt() > 59 || m2.toInt() > 59) return null
    val start = h1.toInt() * 60 + m1.toInt()
    var end = h2.toInt() * 60 + m2.toInt()
    if (end <= start) end += 24 * 60
    start until end
}

private fun parseRule(text: String): Rule? {
    // "Mo - Su" and "08:00-12:00, 13:00-17:00" are common: close up the spaces around , and -.
    val words = text.replace(Regex("\\s*([,-])\\s*"), "$1").split(Regex("\\s+"))
    if (words.size > 2) return null
    val timesOnly = words.size == 1 && (words[0].first().isDigit() || words[0] == "off" || words[0] == "closed")
    val hours = if (timesOnly) words[0] else words.getOrNull(1) ?: return null
    val (days, holidays) = if (timesOnly) null to false else parseDays(words[0]) ?: return null
    val open = if (hours == "off" || hours == "closed") emptyList() else parseTimes(hours) ?: return null
    return Rule(days, holidays, open)
}

/** Polish public holidays: the fixed ones and those that move with Easter. */
fun isPolishHoliday(date: LocalDate): Boolean {
    val fixed = setOf(1 to 1, 1 to 6, 5 to 1, 5 to 3, 8 to 15, 11 to 1, 11 to 11, 12 to 24, 12 to 25, 12 to 26)
    if (date.monthValue to date.dayOfMonth in fixed) return true
    // Anonymous Gregorian computus.
    val y = date.year
    val a = y % 19
    val b = y / 100
    val c = y % 100
    val h = (19 * a + b - b / 4 - (b - (b + 8) / 25 + 1) / 3 + 15) % 30
    val l = (32 + 2 * (b % 4) + 2 * (c / 4) - h - c % 4) % 7
    val m = (a + 11 * h + 22 * l) / 451
    val easter = LocalDate.of(y, (h + l - 7 * m + 114) / 31, (h + l - 7 * m + 114) % 31 + 1)
    return ChronoUnit.DAYS.between(easter, date).toInt() in setOf(0, 1, 49, 60)
}

/** The rules of a value, or null if any part of it is not understood. */
private fun parseHours(hours: String): List<Rule>? {
    val rules = hours.split(';').map { it.trim() }.filter { it.isNotEmpty() }.map { parseRule(it) ?: return null }
    return rules.ifEmpty { null }
}

private fun openOn(rules: List<Rule>, date: LocalDate): List<IntRange>? {
    // What happens on a holiday is only known if the mapper said so.
    if (isPolishHoliday(date)) return rules.lastOrNull { it.holidays }?.open
    // A later rule replaces earlier ones for the days it names; a day no rule names is closed.
    return rules.lastOrNull { it.days == null || date.dayOfWeek in it.days }?.open.orEmpty()
}

/** Whether a place with these hours is open at `now`, or null if that cannot be told. */
fun isOpen(hours: String, now: LocalDateTime): Boolean? {
    val text = hours.trim()
    if (text == "24/7") return true
    val rules = parseHours(text) ?: return null
    val minute = now.hour * 60 + now.minute
    if (openOn(rules, now.toLocalDate().minusDays(1))?.any { minute + 24 * 60 in it } == true) return true
    return openOn(rules, now.toLocalDate())?.any { minute in it }
}

/** Open or closed, and when that changes; `change` is null where it does not within a week. */
data class Opening(val open: Boolean, val change: LocalDateTime?)

fun opening(hours: String, now: LocalDateTime): Opening? {
    val open = isOpen(hours, now) ?: return null
    val rules = parseHours(hours.trim()) ?: return Opening(open, null)
    // Every stretch from yesterday on, those that touch made into one: a night that runs past midnight closes once.
    val spans = mutableListOf<Pair<LocalDateTime, LocalDateTime>>()
    for (day in -1L..8L) {
        val date = now.toLocalDate().plusDays(day)
        val midnight = date.atStartOfDay()
        for (range in openOn(rules, date).orEmpty().sortedBy { it.first }) {
            val from = midnight.plusMinutes(range.first.toLong())
            val to = midnight.plusMinutes(range.last + 1L)
            val last = spans.lastOrNull()
            if (last != null && !from.isAfter(last.second)) spans[spans.lastIndex] = last.first to maxOf(last.second, to)
            else spans += from to to
        }
    }
    val change = if (open) spans.firstOrNull { !now.isBefore(it.first) && now.isBefore(it.second) }?.second
    else spans.firstOrNull { it.first.isAfter(now) }?.first
    return Opening(open, change?.takeIf { it.isBefore(now.plusDays(7)) })
}

/** The usual week, Monday first: each day's hours as written on a door, empty when closed. Null if not understood. */
fun week(hours: String): List<Pair<DayOfWeek, String>>? {
    val text = hours.trim()
    if (text == "24/7") return DayOfWeek.entries.map { it to "00:00–24:00" }
    val rules = parseHours(text) ?: return null
    fun clock(minute: Int) = "%02d:%02d".format(if (minute == 24 * 60) 24 else minute / 60 % 24, minute % 60)
    return DayOfWeek.entries.map { day ->
        val open = rules.lastOrNull { it.days == null || day in it.days }?.open.orEmpty()
        day to open.joinToString(", ") { "${clock(it.first)}–${clock(it.last + 1)}" }
    }
}

/** Days in a row with the same hours, to be said once: Monday to Friday. */
data class Days(val from: DayOfWeek, val to: DayOfWeek, val open: String) {
    operator fun contains(day: DayOfWeek) = day in from..to
}

fun grouped(week: List<Pair<DayOfWeek, String>>): List<Days> = week.fold(emptyList()) { said, (day, open) ->
    val last = said.lastOrNull()
    if (last?.open == open) said.dropLast(1) + last.copy(to = day) else said + Days(day, day, open)
}
