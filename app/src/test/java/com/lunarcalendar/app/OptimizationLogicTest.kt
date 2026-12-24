package com.lunarcalendar.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** 视图性能与时间轴体验相关改动的单元测试。 */
class OptimizationLogicTest {

    // ---------- EventIndex ----------

    private fun sampleEvents() = listOf(
        CalEvent(id = "lunar", title = "农历生日", type = EventType.YEARLY_LUNAR, year = 2026, month = 10, day = 15),
        CalEvent(id = "anniv", title = "纪念日", type = EventType.ANNIVERSARY, year = 2020, month = 5, day = 1),
        CalEvent(id = "weekly", title = "周会", type = EventType.ONCE, year = 2026, month = 3, day = 2,
            repeat = RepeatRule(RepeatUnit.WEEK, 1), timeMinutes = 14 * 60),
        CalEvent(id = "once", title = "面试", type = EventType.ONCE, year = 2026, month = 11, day = 23, timeMinutes = 9 * 60),
        CalEvent(id = "birth", title = "闰日生日", type = EventType.YEARLY_SOLAR, year = 2024, month = 2, day = 29)
    )

    @Test
    fun eventIndexMatchesOccursOnDayByDay() {
        val events = sampleEvents()
        val index = EventIndex(events)
        var start = LocalDate.of(2026, 1, 1)
        val end = LocalDate.of(2027, 12, 31)
        while (!start.isAfter(end)) {
            val date = start
            val expected = events.filter { Occurrences.occursOn(it, date) }.map { it.id }
            assertEquals("mismatch on $date", expected.sorted(), index.on(date).map { it.id }.sorted())
            if (expected.isNotEmpty()) assertTrue(index.datesIn(date, date).contains(date))
            start = start.plusDays(1)
        }
    }

    @Test
    fun eventIndexSortsByTimeAndFiltersRange() {
        val events = listOf(
            CalEvent(id = "late", title = "晚", type = EventType.ONCE, year = 2026, month = 5, day = 1, timeMinutes = 16 * 60),
            CalEvent(id = "early", title = "早", type = EventType.ONCE, year = 2026, month = 5, day = 1, timeMinutes = 8 * 60)
        )
        val index = EventIndex(events)
        assertEquals(listOf("early", "late"), index.on(LocalDate.of(2026, 5, 1)).map { it.id })
        assertEquals(emptyList<String>(), index.on(LocalDate.of(2026, 5, 2)).map { it.id })

        val range = index.inRange(LocalDate.of(2026, 4, 30), LocalDate.of(2026, 5, 2))
        assertEquals(setOf(LocalDate.of(2026, 5, 1)), range.keys)
        assertTrue(index.datesIn(LocalDate.of(2026, 5, 2), LocalDate.of(2026, 4, 1)).isEmpty())
        assertTrue(EventIndex(emptyList()).datesIn(2026..2026).isEmpty())
        assertEquals(setOf(LocalDate.of(2026, 5, 1)), index.datesIn(2026..2026))
        assertTrue(index.datesIn(IntRange.EMPTY).isEmpty())
    }

    // ---------- 时间轴排布 ----------

    private fun timedEvent(id: String, hour: Int, minute: Int = 0, end: Int? = null) = CalEvent(
        id = id,
        title = id,
        type = EventType.ONCE,
        year = 2026,
        month = 5,
        day = 1,
        timeMinutes = hour * 60 + minute,
        endTimeMinutes = end
    )

    @Test
    fun nonOverlappingEventsUseSingleColumn() {
        val blocks = layoutGridBlocks(listOf(timedEvent("a", 9), timedEvent("b", 11)))
        assertEquals(2, blocks.size)
        assertTrue(blocks.all { it.column == 0 && it.columnCount == 1 })
        // 未设结束时间时默认占 1 小时
        assertEquals(listOf(540 to 600, 660 to 720), blocks.map { it.startMinutes to it.endMinutes })
    }

    @Test
    fun touchingEventsAreNotTreatedAsOverlapping() {
        val blocks = layoutGridBlocks(listOf(timedEvent("a", 9, end = 10 * 60), timedEvent("b", 10)))
        assertTrue(blocks.all { it.column == 0 && it.columnCount == 1 })
    }

    @Test
    fun overlappingEventsShareColumns() {
        val blocks = layoutGridBlocks(listOf(
            timedEvent("a", 9, end = 11 * 60),
            timedEvent("b", 10, end = 12 * 60),
            timedEvent("c", 11, end = 13 * 60)
        ))
        assertEquals(3, blocks.size)
        // a 与 b 重叠，b 与 c 重叠，链式成一簇 → 全部按 2 列对齐
        assertTrue(blocks.all { it.columnCount == 2 })
        assertEquals(mapOf("a" to 0, "b" to 1, "c" to 0), blocks.associate { it.event.id to it.column })
    }

    @Test
    fun separateClustersKeepIndependentColumnCounts() {
        val blocks = layoutGridBlocks(listOf(
            timedEvent("a", 9, end = 10 * 60),
            timedEvent("b", 9, end = 10 * 60),
            timedEvent("c", 14),
            timedEvent("d", 16)
        ))
        val byId = blocks.associateBy { it.event.id }
        assertEquals(2, byId.getValue("a").columnCount)
        assertEquals(2, byId.getValue("b").columnCount)
        assertEquals(1, byId.getValue("c").columnCount)
        assertEquals(1, byId.getValue("d").columnCount)
        assertEquals(1, byId.getValue("b").column)
    }

    @Test
    fun layoutHandlesEmptyAndOutOfRangeTimes() {
        assertTrue(layoutGridBlocks(emptyList()).isEmpty())
        val blocks = layoutGridBlocks(listOf(
            timedEvent("late", 23, 30, end = 26 * 60),
            timedEvent("neg", 0, 0, end = 0)
        ))
        val late = blocks.first { it.event.id == "late" }
        assertEquals(23 * 60 + 30, late.startMinutes)
        assertEquals(24 * 60, late.endMinutes)
        val neg = blocks.first { it.event.id == "neg" }
        assertEquals(60, neg.endMinutes)
    }

    @Test
    fun tapSlotRoundsDownToHalfHour() {
        assertEquals(0, slotMinutesAtTap(-10))
        assertEquals(0, slotMinutesAtTap(0))
        assertEquals(0, slotMinutesAtTap(29))
        assertEquals(30, slotMinutesAtTap(30))
        assertEquals(30, slotMinutesAtTap(59))
        assertEquals(9 * 60 + 30, slotMinutesAtTap(9 * 60 + 45))
        assertEquals(23 * 60 + 30, slotMinutesAtTap(23 * 60 + 59))
        assertEquals(23 * 60 + 30, slotMinutesAtTap(99 * 60))
    }

    // ---------- 结束时间与格式化 ----------

    @Test
    fun formatMinutesIsZeroPadded() {
        assertEquals("00:00", formatMinutes(0))
        assertEquals("09:05", formatMinutes(9 * 60 + 5))
        assertEquals("23:59", formatMinutes(24 * 60 - 1))
        assertEquals("00:00", formatMinutes(-1))
        assertEquals("23:59", formatMinutes(5000))
    }

    @Test
    fun timeRangeAndEffectiveEnd() {
        val noEnd = timedEvent("plain", 9)
        assertNull(noEnd.endTimeText)
        assertEquals("09:00", noEnd.timeRangeText)
        assertEquals(10 * 60, noEnd.effectiveEndMinutes)

        val withEnd = timedEvent("meeting", 9, 30, end = 12 * 60)
        assertEquals("09:30–12:00", withEnd.timeRangeText)
        assertEquals(12 * 60, withEnd.effectiveEndMinutes)

        // 结束早于开始视为未设置
        val badEnd = timedEvent("bad", 15, end = 14 * 60)
        assertNull(badEnd.endTimeText)
        assertEquals(16 * 60, badEnd.effectiveEndMinutes)

        // 23:30 未设时长，默认结束封顶到 24:00
        val midnight = timedEvent("midnight", 23, 30)
        assertEquals(24 * 60, midnight.effectiveEndMinutes)
    }

    @Test
    fun endTimeSurvivesJsonRoundTripOnlyWhenValid() {
        val event = timedEvent("meeting", 9, end = 10 * 60 + 30)
        val json = event.toJson()
        assertEquals(630, json.getInt("end"))
        assertEquals(630, CalEvent.fromJson(json)?.endTimeMinutes)

        // 无结束时间时不写入字段
        assertFalse(timedEvent("plain", 9).toJson().has("end"))

        // 非法结束时间在反序列化时丢弃
        val base = JSONObject().apply {
            put("id", "x")
            put("title", "x")
            put("type", "ONCE")
            put("year", 2026)
            put("month", 5)
            put("day", 1)
            put("time", 600)
        }
        assertNull(CalEvent.fromJson(JSONObject(base.toString()).put("end", 600))?.endTimeMinutes)
        assertNull(CalEvent.fromJson(JSONObject(base.toString()).put("end", 1440))?.endTimeMinutes)
        assertEquals(720, CalEvent.fromJson(JSONObject(base.toString()).put("end", 720))?.endTimeMinutes)
    }

    @Test
    fun backupKeepsValidEndTimeAndDropsInvalid() {
        val exported = DataBackup.exportJson(
            listOf(
                timedEvent("ok", 9, end = 10 * 60),
                timedEvent("bad", 9, end = 8 * 60)
            ),
            emptyList()
        )
        val parsed = DataBackup.parseJson(exported)
        assertNotNull(parsed)
        val byId = parsed!!.events.associateBy { it.id }
        assertEquals(10 * 60, byId.getValue("ok").endTimeMinutes)
        assertNull(byId.getValue("bad").endTimeMinutes)
        assertTrue(parsed.todos.isEmpty())
    }
}
