package com.music.aalap.data.preferences

/** Android's date type for the shared [WrappedStats.yearEndDue]: in the last week of December (from the 24th) it's this year's; in the first week of January, last year's if not seen yet. */
fun WrappedStats.yearEndDue(today: java.time.LocalDate, shownYear: Int): Int? =
    yearEndDue(today.year, today.monthValue, today.dayOfMonth, shownYear)
