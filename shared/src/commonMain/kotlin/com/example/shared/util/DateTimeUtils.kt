package com.example.shared.util

import com.example.shared.currentLocalDateTimeIso

data class BookingDateOption(
    val isoDate: String,
    val dayOfWeek: String,
    val dayNumber: String,
    val monthName: String,
    val fullLabel: String
)

private fun isLeapYear(y: Int) = (y % 4 == 0 && y % 100 != 0) || (y % 400 == 0)

private fun daysInMonth(month: Int, year: Int): Int = when (month) {
    2 -> if (isLeapYear(year)) 29 else 28
    4, 6, 9, 11 -> 30
    else -> 31
}

private val ISO_DATE_REGEX = Regex("""\d{4}-\d{2}-\d{2}""")
private val TIME_REGEX = Regex("""(\d{1,2}):(\d{2})""")

/** Fecha local de hoy (YYYY-MM-DD). */
fun todayIso(): String = currentLocalDateTimeIso().substringBefore("T")

fun isValidIsoDate(date: String): Boolean {
    if (!ISO_DATE_REGEX.matches(date)) return false
    val (year, month, day) = date.split("-").map { it.toInt() }
    return month in 1..12 && day in 1..daysInMonth(month, year)
}

/** Convierte "9:00" o "09:00" en minutos desde medianoche; null si no es una hora válida. */
fun parseTimeToMinutes(time: String): Int? {
    val match = TIME_REGEX.matchEntire(time.trim()) ?: return null
    val hours = match.groupValues[1].toInt()
    val minutes = match.groupValues[2].toInt()
    return if (hours in 0..23 && minutes in 0..59) hours * 60 + minutes else null
}

/** Normaliza una hora a HH:mm; null si no es válida. */
fun normalizeTime(time: String): String? = parseTimeToMinutes(time)?.let { total ->
    "${(total / 60).toString().padStart(2, '0')}:${(total % 60).toString().padStart(2, '0')}"
}

/** Suma (o resta) días a una fecha YYYY-MM-DD válida. */
fun plusDaysIso(date: String, days: Int): String {
    var (year, month, day) = date.split("-").map { it.toInt() }
    repeat(if (days > 0) days else 0) {
        day++
        if (day > daysInMonth(month, year)) {
            day = 1
            month++
            if (month > 12) {
                month = 1
                year++
            }
        }
    }
    repeat(if (days < 0) -days else 0) {
        day--
        if (day < 1) {
            month--
            if (month < 1) {
                month = 12
                year--
            }
            day = daysInMonth(month, year)
        }
    }
    return "$year-${month.toString().padStart(2, '0')}-${day.toString().padStart(2, '0')}"
}

// Sakamoto's algorithm for day of week (0 = Sunday, 1 = Monday, etc.)
private fun dayOfWeekIndex(y: Int, m: Int, d: Int): Int {
    val t = listOf(0, 3, 2, 5, 0, 3, 5, 1, 4, 6, 2, 4)
    val adjustedYear = if (m < 3) y - 1 else y
    return (adjustedYear + adjustedYear / 4 - adjustedYear / 100 + adjustedYear / 400 + t[m - 1] + d) % 7
}

/** Genera [count] días consecutivos a partir de [startDateIso] (por defecto, hoy). */
fun generateBookingDays(startDateIso: String = todayIso(), count: Int = 14): List<BookingDateOption> {
    val dayNames = listOf("Dom", "Lun", "Mar", "Mié", "Jue", "Vie", "Sáb")
    val monthNames = listOf("Ene", "Feb", "Mar", "Abr", "May", "Jun", "Jul", "Ago", "Sep", "Oct", "Nov", "Dic")

    return (0 until count).map { offset ->
        val iso = plusDaysIso(startDateIso, offset)
        val (year, month, day) = iso.split("-").map { it.toInt() }
        val dow = dayNames[dayOfWeekIndex(year, month, day)]
        val dayNumber = day.toString().padStart(2, '0')
        val mon = monthNames[month - 1]
        BookingDateOption(
            isoDate = iso,
            dayOfWeek = dow,
            dayNumber = dayNumber,
            monthName = mon,
            fullLabel = "$dow $dayNumber $mon"
        )
    }
}
