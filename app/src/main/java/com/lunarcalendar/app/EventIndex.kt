package com.lunarcalendar.app

import java.time.LocalDate

/**
 * 一组事件的发生日期索引：按「年」懒加载并缓存，把月/年/周/日视图与「近期」里
 * 反复扫描全部事件（尤其是农历生日反复做农历转公历）的开销降下来。
 *
 * 结果完全由 [Occurrences.datesIn] 得出，与逐日调用 [Occurrences.occursOn] 等价。
 * 事件列表变化时调用方应重新创建新的索引（Compose 里用 remember(enabledEvents)）。
 */
class EventIndex(private val events: List<CalEvent>) {

    private val years = object : LinkedHashMap<Int, Map<LocalDate, List<CalEvent>>>(8, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, Map<LocalDate, List<CalEvent>>>?): Boolean =
            size > MAX_CACHED_YEARS
    }

    val hasEvents: Boolean get() = events.isNotEmpty()

    @Synchronized
    private fun yearMap(year: Int): Map<LocalDate, List<CalEvent>> {
        years[year]?.let { return it }
        val grouped = HashMap<LocalDate, MutableList<CalEvent>>()
        for (event in events) {
            for (date in Occurrences.datesIn(event, year)) {
                grouped.getOrPut(date) { ArrayList(2) }.add(event)
            }
        }
        val frozen = grouped.mapValues { (_, list) ->
            list.sortedWith(compareBy<CalEvent>({ it.timeMinutes }, { it.title }))
        }
        years[year] = frozen
        return frozen
    }

    /** 某一天的全部发生事件，按开始时间升序。 */
    fun on(date: LocalDate): List<CalEvent> = yearMap(date.year)[date].orEmpty()

    /** [start, end] 闭区间内所有日期 → 事件列表（只包含有事件的日期）。 */
    fun inRange(start: LocalDate, end: LocalDate): Map<LocalDate, List<CalEvent>> {
        if (end < start) return emptyMap()
        val result = HashMap<LocalDate, List<CalEvent>>()
        for (year in start.year..end.year) {
            for ((date, list) in yearMap(year)) {
                if (date >= start && date <= end) result[date] = list
            }
        }
        return result
    }

    /** [start, end] 内出现过的日期集合（供打点 / 年视图使用）。 */
    fun datesIn(start: LocalDate, end: LocalDate): Set<LocalDate> = inRange(start, end).keys

    fun datesIn(years: IntRange): Set<LocalDate> =
        if (years.isEmpty()) emptySet()
        else datesIn(LocalDate.of(years.first, 1, 1), LocalDate.of(years.last, 12, 31))

    companion object {
        private const val MAX_CACHED_YEARS = 16
    }
}
