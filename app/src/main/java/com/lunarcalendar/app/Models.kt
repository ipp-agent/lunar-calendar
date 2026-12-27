package com.lunarcalendar.app

import org.json.JSONArray
import org.json.JSONObject
import java.time.LocalDate
import java.util.UUID

/** 提醒名称、待办内容与备注的最大字数。 */
const val MAX_TEXT_LENGTH = 50

/** 一天中的分钟数 → "HH:mm"，避免 `String.format` 在列表 / 月视图里反复创建 Formatter。 */
fun formatMinutes(minutes: Int): String {
    val clamped = minutes.coerceIn(0, 24 * 60 - 1)
    val hour = clamped / 60
    val minute = clamped % 60
    val text = StringBuilder(5)
    if (hour < 10) text.append('0')
    text.append(hour).append(':')
    if (minute < 10) text.append('0')
    text.append(minute)
    return text.toString()
}

/**
 * 事件/提醒的预设颜色（ARGB int）。
 * 主题 null 时用日历主色；用户可选 8 个预设色。
 */
object EventColors {
    val PRESETS = listOf(
        0xFFB3261E.toInt(), // 红
        0xFFD97706.toInt(), // 橙
        0xFFCA8A04.toInt(), // 黄
        0xFF059669.toInt(), // 绿
        0xFF0284C7.toInt(), // 蓝
        0xFF7C3AED.toInt(), // 紫
        0xFFDB2777.toInt(), // 粉
        0xFF475569.toInt(), // 灰
    )

    /** 颜色 → 人类可读名，仅用于无障碍标签。 */
    val LABELS = listOf("红", "橙", "黄", "绿", "蓝", "紫", "粉", "灰")

    /** [color] 为 null 时返回主题默认色；否则返回原值。 */
    fun resolve(color: Int?, fallback: Long): Long = (color?.toLong() ?: fallback) and 0xFFFFFFFFL
}

enum class RepeatUnit { DAY, WEEK, MONTH }

/** 自定义重复规则：从事件日期起，每 [interval] 天 / 周 / 月重复一次。 */
data class RepeatRule(val unit: RepeatUnit, val interval: Int = 1) {
    val text: String
        get() = when (unit) {
            RepeatUnit.DAY -> if (interval == 1) "每天" else "每 $interval 天"
            RepeatUnit.WEEK -> if (interval == 1) "每周" else "每 $interval 周"
            RepeatUnit.MONTH -> if (interval == 1) "每月" else "每 $interval 月"
        }
}

/** 提前提醒：在事件发生前 [daysBefore] 天的 [timeMinutes]（当天 0 点起的分钟数）提醒。 */
data class AdvanceReminder(
    val daysBefore: Int,
    val timeMinutes: Int
) {
    val timeText: String
        get() = "%02d:%02d".format(timeMinutes / 60, timeMinutes % 60)
}

enum class EventType {
    /** 一次性日程 */
    ONCE,

    /** 每年按阳历重复（阳历生日） */
    YEARLY_SOLAR,

    /** 每年按农历重复（农历生日） */
    YEARLY_LUNAR,

    /** 纪念日：每年重复，同时显示「已经 X 天」（从原始事件日期算到今天的累计天数） */
    ANNIVERSARY
}

/**
 * 事件/提醒。
 *
 * - [EventType.ONCE] / [EventType.YEARLY_SOLAR]：[year]/[month]/[day] 是阳历日期。
 * - [EventType.YEARLY_LUNAR]：[year] 是农历年，[month] 是农历月（负数表示闰月），[day] 是农历日。
 */
data class CalEvent(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val type: EventType,
    val year: Int,
    val month: Int,
    val day: Int,
    val timeMinutes: Int = 9 * 60,
    val note: String = "",
    val enabled: Boolean = true,
    /** 预设颜色（ARGB int）；null 表示跟随主题主色。 */
    val color: Int? = null,
    /** 提前提醒列表（最多 7 条，分别对应 1~7 天前）。 */
    val advanceReminders: List<AdvanceReminder> = emptyList(),
    /** 自定义重复规则；仅对 [EventType.ONCE] 生效，null 表示不重复。 */
    val repeat: RepeatRule? = null,
    /** 结束时间（当天 0 点起的分钟数）；null 或 <= [timeMinutes] 表示不设时长。 */
    val endTimeMinutes: Int? = null,
    /** 生日忽略出生年份：为 true 时 [year] 置 0，且不再计算岁数。 */
    val ignoreYear: Boolean = false
) {
    val timeText: String
        get() = formatMinutes(timeMinutes)

    /** 结束时刻文本；未设置或早于开始时间时为 null。 */
    val endTimeText: String?
        get() = endTimeMinutes?.takeIf { it > timeMinutes && it < 24 * 60 }?.let(::formatMinutes)

    /** "09:00–10:30" 或只有开始时间 "09:00"。 */
    val timeRangeText: String
        get() = endTimeText?.let { "$timeText–$it" } ?: timeText

    /** 时间轴排布用的结束分钟：未设时长时默认占 1 小时，至少 15 分钟。 */
    val effectiveEndMinutes: Int
        get() {
            val start = timeMinutes.coerceIn(0, 24 * 60 - 1)
            val fallback = (start + 60).coerceAtMost(24 * 60)
            return (endTimeMinutes?.takeIf { it > start } ?: fallback).coerceAtMost(24 * 60)
        }

    fun toJson(): JSONObject = JSONObject().apply {
        put("id", id)
        put("title", title)
        put("type", type.name)
        put("year", year)
        put("month", month)
        put("day", day)
        put("time", timeMinutes)
        put("note", note)
        put("enabled", enabled)
        color?.let { put("color", it) }
        endTimeMinutes?.takeIf { it > timeMinutes }.let { if (it != null) put("end", it) }
        if (ignoreYear) put("iy", true)
        repeat?.let { put("rep", JSONObject().put("u", it.unit.name).put("n", it.interval)) }
        if (advanceReminders.isNotEmpty()) {
            put("advance", JSONArray().apply {
                advanceReminders.forEach { item ->
                    put(JSONObject().put("d", item.daysBefore).put("t", item.timeMinutes))
                }
            })
        }
    }

    companion object {
        fun fromJson(obj: JSONObject): CalEvent? = runCatching {
            val advance = obj.optJSONArray("advance")?.let { arr ->
                (0 until arr.length()).mapNotNull { i ->
                    val item = arr.optJSONObject(i) ?: return@mapNotNull null
                    AdvanceReminder(
                        daysBefore = item.optInt("d").coerceIn(1, 7),
                        timeMinutes = item.optInt("t", 9 * 60).coerceIn(0, 24 * 60 - 1)
                    )
                }.distinctBy { it.daysBefore }.sortedBy { it.daysBefore }
            } ?: emptyList()
            val repeat = obj.optJSONObject("rep")?.let { item ->
                runCatching {
                    RepeatRule(
                        unit = RepeatUnit.valueOf(item.optString("u", RepeatUnit.DAY.name)),
                        interval = item.optInt("n", 1).coerceIn(1, 365)
                    )
                }.getOrNull()
            }
            val time = obj.optInt("time", 9 * 60).coerceIn(0, 24 * 60 - 1)
            val end = if (obj.has("end") && !obj.isNull("end")) {
                obj.optInt("end", -1).takeIf { it > time && it < 24 * 60 }
            } else {
                null
            }
            CalEvent(
                id = obj.optString("id").ifBlank { UUID.randomUUID().toString() },
                title = obj.optString("title"),
                type = EventType.valueOf(obj.optString("type", EventType.ONCE.name)),
                year = obj.optInt("year"),
                month = obj.optInt("month"),
                day = obj.optInt("day"),
                timeMinutes = time,
                note = obj.optString("note"),
                enabled = obj.optBoolean("enabled", true),
                color = if (obj.has("color") && !obj.isNull("color")) obj.optInt("color") else null,
                advanceReminders = advance,
                repeat = repeat,
                endTimeMinutes = end,
                ignoreYear = obj.optBoolean("iy", false)
            )
        }.getOrNull()
    }
}

/** 事件对应的阳历锚点日期（农历生日会转换成当年对应的阳历日期）；忽略年份的生日没有锚点。 */
fun CalEvent.anchorDate(): LocalDate? {
    if (ignoreYear || year < 1900) return null
    return when (type) {
        EventType.YEARLY_LUNAR -> LunarUtils.solarFromLunar(year, month, day)
        else -> runCatching { LocalDate.of(year, month, day) }.getOrNull()
    }
}

/** 到 [nextDate] 这次生日时满多少岁；忽略年份或农历生日先换算出公历出生日期。 */
fun CalEvent.birthdayAge(nextDate: LocalDate): Int? {
    if (ignoreYear || year < 1900) return null
    val birthDate = anchorDate() ?: return null
    val age = nextDate.year - birthDate.year
    return if (age in 0..150) age else null
}

fun CalEvent.typeLabel(): String {
    val suffix = if (ignoreYear) "（忽略年份）" else ""
    return when (type) {
        EventType.ONCE -> "一次性日程"
        EventType.YEARLY_SOLAR -> "每年 · 阳历$suffix"
        EventType.YEARLY_LUNAR -> "每年 · 农历$suffix"
        EventType.ANNIVERSARY -> "纪念日（每年重复）"
    }
}
