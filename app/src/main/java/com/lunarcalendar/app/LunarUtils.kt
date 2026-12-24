package com.lunarcalendar.app

import com.nlf.calendar.Lunar
import com.nlf.calendar.LunarYear
import com.nlf.calendar.Solar
import java.time.LocalDate
import kotlin.math.abs

/** 农历/节气/节日的查询工具，数据完全离线。 */
object LunarUtils {

    data class Info(
        val lunarYear: Int,
        val lunarMonth: Int,
        val lunarDay: Int,
        val monthName: String,
        val dayName: String,
        val ganZhiYear: String,
        val zodiac: String,
        val jieQi: String,
        val festivals: List<String>,
        val otherFestivals: List<String>,
        /** 是否处于闰月（lunarMonth 为负数）。 */
        val isLeapMonth: Boolean = false,
        /** 对应公历日期，用于按需计算 [specialNote]。 */
        private val date: LocalDate? = null
    ) {
        val monthLabel: String
            // lunar-java 的 monthInChinese 对闰月已带「闰」前缀（如「闰六」），避免拼成「闰闰六月」
            get() = if (lunarMonth < 0 && !monthName.startsWith("闰")) "闰${monthName}月" else "${monthName}月"

        val fullLunarText: String
            get() = "农历${ganZhiYear}年 $monthLabel$dayName"

        val isHighlightDay: Boolean
            get() = jieQi.isNotEmpty() || festivals.isNotEmpty()

        /**
         * 三伏 / 数九 等传统时段标注，例如 "初伏第6天"、"三九第2天"。
         * 只有详情页会用到，首次访问时才计算，月视图格子不必为每个日期多算一遍。
         */
        val specialNote: String?
            by lazy(LazyThreadSafetyMode.NONE) { date?.let { LunarUtils.computeSpecialNote(it) } }
    }

    /** 最多缓存约 5 年的日期，避免左右浏览多年后无界增长。 */
    private const val MAX_CACHE = 2048
    private const val MAX_LUNAR_YEAR_CACHE = 64
    private const val MAX_SOLAR_CACHE = 4096

    private val cache = object : LinkedHashMap<LocalDate, Info>(MAX_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<LocalDate, Info>?): Boolean =
            size > MAX_CACHE
    }

    /** 农历年（含闰月 / 每月天数表）按年复用，避免每次换算都重新构造。 */
    private val lunarYearCache = object : LinkedHashMap<Int, LunarYear>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Int, LunarYear>?): Boolean =
            size > MAX_LUNAR_YEAR_CACHE
    }

    /** 农历 → 公历结果缓存：年视图 / 周视图反复查询同一批农历生日时会命中。 */
    private val solarCache = object : LinkedHashMap<Long, LocalDate>(MAX_SOLAR_CACHE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, LocalDate>?): Boolean =
            size > MAX_SOLAR_CACHE
    }

    @Synchronized
    private fun lunarYear(year: Int): LunarYear? = runCatching {
        lunarYearCache[year] ?: LunarYear.fromYear(year).also { lunarYearCache[year] = it }
    }.getOrNull()

    @Synchronized
    fun info(date: LocalDate): Info {
        cache[date]?.let { return it }
        val solar = Solar.fromYmd(date.year, date.monthValue, date.dayOfMonth)
        val lunar = solar.lunar
        val info = Info(
            lunarYear = lunar.year,
            lunarMonth = lunar.month,
            lunarDay = lunar.day,
            monthName = lunar.monthInChinese,
            dayName = lunar.dayInChinese,
            ganZhiYear = lunar.yearInGanZhi,
            zodiac = lunar.yearShengXiao,
            jieQi = lunar.jieQi,
            festivals = (lunar.festivals + solar.festivals).distinct(),
            otherFestivals = lunar.otherFestivals.distinct(),
            isLeapMonth = lunar.month < 0,
            date = date
        )
        cache[date] = info
        return info
    }

    /**
     * 后台线程预热指定日期的农历信息（例如当前月前后各一月），
     * 这样左右滑动月视图时不会在渲染帧里首次计算农历。
     */
    fun prewarm(dates: Iterable<LocalDate>) {
        for (date in dates) {
            runCatching { info(date) }
        }
    }

    /** 三伏 / 数九 由 lunar-java 自带算法给出，非这两个时段时返回 null。 */
    internal fun computeSpecialNote(date: LocalDate): String? = runCatching {
        val lunar = Solar.fromYmd(date.year, date.monthValue, date.dayOfMonth).lunar
        val fu = runCatching { lunar.fu }.getOrNull()
        if (fu != null) return@runCatching "${fu.name}第${fu.index}天"
        val shuJiu = runCatching { lunar.shuJiu }.getOrNull()
        if (shuJiu != null) return@runCatching "${shuJiu.name}第${shuJiu.index}天"
        null
    }.getOrNull()

    /** 日历格子里的农历小字：节日 > 节气 > 初一显示月份 > 农历日。 */
    fun gridLabel(info: Info): String = when {
        info.festivals.isNotEmpty() -> info.festivals.first()
        info.jieQi.isNotEmpty() -> info.jieQi
        info.lunarDay == 1 -> info.monthLabel
        else -> info.dayName
    }

    /**
     * 农历 -> 阳历。
     *
     * [month] 为负数表示闰月；若该农历年没有这个闰月，则退化为同名平月。
     * 若该月没有 30 天，则把日期收敛到当月最后一天。
     */
    fun solarFromLunar(lunarYear: Int, month: Int, day: Int): LocalDate? {
        if (month == 0 || day <= 0) return null
        val key = (lunarYear.toLong() shl 20) or
            ((month.coerceIn(-12, 12) + 12).toLong() shl 10) or
            day.toLong().coerceIn(1, 63)
        synchronized(this) { solarCache[key]?.let { return it } }
        val leap = month < 0
        val monthNumber = abs(month)
        val year = lunarYear(lunarYear) ?: return null
        val leapMonth = runCatching { year.leapMonth }.getOrDefault(0)
        val useMonth = if (leap && leapMonth != monthNumber) monthNumber else month

        var useDay = day
        val dayCount = runCatching { year.getMonth(useMonth)?.dayCount }.getOrNull()
        if (dayCount != null && useDay > dayCount) useDay = dayCount

        val result = runCatching {
            val solar = Lunar.fromYmd(lunarYear, useMonth, useDay).solar
            LocalDate.of(solar.year, solar.month, solar.day)
        }.getOrNull() ?: return null
        synchronized(this) { solarCache[key] = result }
        return result
    }

    private val plainMonthNames: List<String> by lazy {
        (1..12).map { m ->
            runCatching { Lunar.fromYmd(2000, m, 1).monthInChinese }.getOrDefault(m.toString())
        }
    }

    private val lunarDayNames: List<String> by lazy {
        (1..30).map { d ->
            (1998..2002).asSequence()
                .flatMap { y -> (1..12).asSequence().map { m -> y to m } }
                .mapNotNull { (y, m) -> runCatching { Lunar.fromYmd(y, m, d).dayInChinese }.getOrNull() }
                .firstOrNull() ?: d.toString()
        }
    }

    /** 农历月名（含闰月前缀），与具体年份无关：10->"十月"，-2->"闰二月"。 */
    fun monthLabelOf(month: Int): String {
        val name = plainMonthNames[abs(month).coerceIn(1, 12) - 1]
        return if (month < 0) "闰${name}月" else "${name}月"
    }

    /** 农历日名，与年月无关：1->"初一"，15->"十五"，30->"三十"。 */
    fun dayNameOf(day: Int): String = lunarDayNames[day.coerceIn(1, 30) - 1]

    /** 生成农历重复事件的文字描述，例如 "每年 农历十月十五"。 */
    fun lunarRuleText(year: Int, month: Int, day: Int): String =
        "每年 农历${monthLabelOf(month)}${dayNameOf(day)}"

    /**
     * 距下一个节气（24 节气，含中气）的名称与天数。
     * 当天正好是节气时返回 (名称, 0)。库异常时返回 null。
     */
    fun nextSolarTerm(from: LocalDate): Pair<String, Int>? = runCatching {
        val lunar = Solar.fromYmd(from.year, from.monthValue, from.dayOfMonth).lunar
        val jq = lunar.nextJieQi
        val solar = jq.solar
        val target = LocalDate.of(solar.year, solar.month, solar.day)
        jq.name to java.time.temporal.ChronoUnit.DAYS.between(from, target).toInt()
    }.getOrNull()
}
