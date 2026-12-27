package com.lunarcalendar.app

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZonedDateTime

/** 周首日、月视图事件与忽略年份生日的回归测试。 */
class BugfixLogicTest {

    private val mondayFirstLabels = listOf("一", "二", "三", "四", "五", "六", "日")
    private val sundayFirstLabels = listOf("日", "一", "二", "三", "四", "五", "六")

    @Test
    fun leadingBlanksAlignWeekdayHeaderForBothWeekStarts() {
        // 覆盖 21 世纪所有星期几跨月场景
        for (day in 1..28) {
            val date = LocalDate.of(2026, 6, day)
            val mondayLeading = leadingBlanks(date, 0)
            val sundayLeading = leadingBlanks(date, 1)
            assertEquals("周一首日 $date", date.dayOfWeek.value - 1, mondayLeading)
            assertEquals("周日首日 $date", date.dayOfWeek.value % 7, sundayLeading)

            // 网格首格 = 当月 1 号减去 leading，列号对应的表头必须等于 1 号的星期
            val expected = "周" + mondayFirstLabels[date.dayOfWeek.value - 1]
            assertEquals("周一首日表头 $date", expected, "周" + mondayFirstLabels[mondayLeading])
            assertEquals("周日首日表头 $date", expected, "周" + sundayFirstLabels[sundayLeading])
        }
        assertEquals(0, leadingBlanks(LocalDate.of(2026, 6, 1), 0)) // 周一
        assertEquals(1, leadingBlanks(LocalDate.of(2026, 6, 1), 1)) // 周一在周日首日网格中排第 2 列
        assertEquals(0, leadingBlanks(LocalDate.of(2026, 6, 7), 1)) // 周日
        assertEquals(6, leadingBlanks(LocalDate.of(2026, 6, 7), 0)) // 周日在周一首日网格中排第 7 列
        assertEquals(5, leadingBlanks(LocalDate.of(2026, 6, 6), 0)) // 周六周一为首排第 6 列
        assertEquals(6, leadingBlanks(LocalDate.of(2026, 6, 6), 1)) // 周六周日为首排第 7 列
    }

    @Test
    fun ignoreYearBirthdaySkipsAgeAndKeepsOccurrences() {
        val solar = CalEvent(
            id = "solar", title = "妈妈生日", type = EventType.YEARLY_SOLAR,
            year = 0, month = 5, day = 12, ignoreYear = true
        )
        val lunar = CalEvent(
            id = "lunar", title = "爷爷生日", type = EventType.YEARLY_LUNAR,
            year = 0, month = 8, day = 15, ignoreYear = true
        )
        assertNull(solar.birthdayAge(LocalDate.of(2026, 5, 12)))
        assertNull(lunar.birthdayAge(LocalDate.of(2026, 9, 25)))
        assertEquals("每年 5月12日", Occurrences.ruleText(solar))
        assertEquals("每年 农历八月十五", Occurrences.ruleText(lunar))
        assertTrue(Occurrences.occursOn(solar, LocalDate.of(2026, 5, 12)))
        assertTrue(Occurrences.occursOn(solar, LocalDate.of(2030, 5, 12)))
        assertFalse(Occurrences.occursOn(solar, LocalDate.of(2026, 5, 13)))

        val next = Occurrences.nextTrigger(solar, ZonedDateTime.parse("2026-05-12T10:00:00+08:00[Asia/Shanghai]"))
        assertEquals(LocalDate.of(2027, 5, 12), next?.toLocalDate())
        assertTrue(EventIndex(listOf(solar)).on(LocalDate.of(2027, 5, 12)).contains(solar))

        val lunarDate = LunarUtils.solarFromLunar(2026, 8, 15)
        assertEquals(lunarDate, LunarUtils.solarFromLunar(2026, 8, 15))
        if (lunarDate != null) {
            assertTrue(Occurrences.occursOn(lunar, lunarDate))
        }
    }

    @Test
    fun ignoreYearSurvivesJsonAndBackupRoundTrip() {
        val event = CalEvent(
            id = "birth1", title = "爸爸生日", type = EventType.YEARLY_LUNAR,
            year = 0, month = -8, day = 15, ignoreYear = true
        )
        val parsed = CalEvent.fromJson(JSONObject(event.toJson().toString()))
        assertEquals(event, parsed)
        assertEquals("每年 · 农历（忽略年份）", parsed?.typeLabel())

        val backup = DataBackup.exportJson(listOf(event), emptyList())
        val restored = DataBackup.parseJson(backup)
        assertEquals(listOf(event), restored?.events)
    }

    @Test
    fun normalBirthdayStillComputesAge() {
        val event = CalEvent(
            id = "normal", title = "妈妈生日", type = EventType.YEARLY_SOLAR,
            year = 1990, month = 5, day = 12
        )
        assertEquals(36, event.birthdayAge(LocalDate.of(2026, 5, 12)))
        assertEquals("每年 · 阳历", event.typeLabel())
    }

    @Test
    fun parseLunarCompactDateHandlesExampleAndInvalidInputs() {
        val parsed = parseLunarCompactDate("19971121")
        assertEquals(Triple(1997, 11, 21), parsed)
        assertEquals("冬月", LunarUtils.monthLabelOf(parsed!!.second))
        assertEquals("廿一", LunarUtils.dayNameOf(parsed.third))
        assertEquals(LocalDate.of(1997, 12, 20), LunarUtils.solarFromLunar(1997, 11, 21))

        // 1997 年农历二月只有 29 天，三十日应判无效
        assertNull(parseLunarCompactDate("19970230"))
        assertNull(parseLunarCompactDate("19971301"))
        assertNull(parseLunarCompactDate("18991121"))
        assertNull(parseLunarCompactDate("1997112"))
        assertNull(parseLunarCompactDate("1997-11-21"))
    }

    @Test
    fun parseLunarMonthDayForIgnoreYearBirthday() {
        // 忽略年份时只需 4 位月日：1123 -> 冬月廿三
        val parsed = parseLunarCompactDate("1123", withYear = false)
        assertEquals(Triple(0, 11, 23), parsed)
        assertEquals("冬月", LunarUtils.monthLabelOf(parsed!!.second))
        assertEquals("廿三", LunarUtils.dayNameOf(parsed.third))
        assertEquals(Triple(0, 1, 5), parseLunarCompactDate("0105", withYear = false))
        assertEquals(Triple(0, 12, 30), parseLunarCompactDate("1230", withYear = false))

        // 非法月日、位数不对、以及带年份模式下传 4 位都应拒绝
        assertNull(parseLunarCompactDate("1301", withYear = false))
        assertNull(parseLunarCompactDate("1131", withYear = false))
        assertNull(parseLunarCompactDate("0001", withYear = false))
        assertNull(parseLunarCompactDate("123", withYear = false))
        assertNull(parseLunarCompactDate("11234", withYear = false))
        assertNull(parseLunarCompactDate("1123"))
    }

    @Test
    fun autoBackupRestoreMergesById() {
        val originalEvent = CalEvent(
            id = "e1", title = "原日程", type = EventType.ONCE,
            year = 2026, month = 5, day = 12
        )
        val originalTodo = TodoItem(id = "t1", title = "原待办")
        val snapshot = DataBackup.parseJson(
            DataBackup.exportJson(listOf(originalEvent), listOf(originalTodo))
        )!!

        // 备份之后：修改原日程、新增日程与待办、删除原待办
        val currentEvents = listOf(
            originalEvent.copy(title = "改过的日程"),
            CalEvent(id = "e2", title = "新增日程", type = EventType.ONCE, year = 2026, month = 6, day = 1)
        )
        val currentTodos = listOf(TodoItem(id = "t2", title = "新增待办"))

        val restoredEvents = DataBackup.merge(currentEvents, snapshot.events)
        val restoredTodos = DataBackup.mergeTodos(currentTodos, snapshot.todos)

        // 同一条以备份为准覆盖；备份之外的新条目保留追加
        assertEquals(2, restoredEvents.size)
        assertEquals("原日程", restoredEvents.first { it.id == "e1" }.title)
        assertEquals("新增日程", restoredEvents.first { it.id == "e2" }.title)
        assertEquals(2, restoredTodos.size)
        assertTrue(restoredTodos.any { it.id == "t1" && it.title == "原待办" })
        assertTrue(restoredTodos.any { it.id == "t2" && it.title == "新增待办" })
    }

    @Test
    fun autoBackupFullRollbackReplacesSnapshot() {
        val originalEvent = CalEvent(
            id = "e1", title = "原日程", type = EventType.ONCE,
            year = 2026, month = 5, day = 12
        )
        val originalTodo = TodoItem(id = "t1", title = "原待办")
        val snapshot = DataBackup.parseJson(
            DataBackup.exportJson(listOf(originalEvent), listOf(originalTodo))
        )!!

        val currentEvents = listOf(
            originalEvent.copy(title = "改过的日程"),
            CalEvent(id = "e2", title = "新增日程", type = EventType.ONCE, year = 2026, month = 6, day = 1)
        )
        val currentTodos = listOf(TodoItem(id = "t2", title = "新增待办"))

        val rolledBackEvents = DataBackup.applyImport(
            currentEvents, snapshot.events, DataBackup.ImportStrategy.OVERWRITE
        )
        val rolledBackTodos = DataBackup.applyImportTodos(
            currentTodos, snapshot.todos, DataBackup.ImportStrategy.OVERWRITE
        )
        assertEquals(snapshot.events, rolledBackEvents)
        assertEquals(snapshot.todos, rolledBackTodos)
    }

    @Test
    fun eventChipColorFollowsEventColorInsteadOfFixedPrimary() {
        val surface = 0xFFFFFBF8.toInt()

        // 跟随主题默认色（红）时，78% 事件色与浅色单元格混合，效果与原样式一致
        val red = eventChipColor(0xFFB3261E.toInt(), surface)
        assertEquals(0xFFC4554E.toInt(), red)
        assertEquals(0xFFFFFFFF.toInt(), eventChipTextColor(red))

        // 编辑提醒改色后横条底色必须跟着事件色变化，而不是固定主题红
        val blue = eventChipColor(0xFF0284C7.toInt(), surface)
        val green = eventChipColor(0xFF059669.toInt(), surface)
        assertTrue("蓝事件横条应偏蓝而非红", (blue and 0xFF) > ((blue ushr 16) and 0xFF))
        assertTrue("绿事件横条应偏绿而非红", ((green ushr 8) and 0xFF) > ((green ushr 16) and 0xFF))
        assertTrue(blue != red && green != red)

        // 黄色等亮底自动改深色文字，避免白字看不清；深底仍保持白字
        val yellow = eventChipColor(0xFFCA8A04.toInt(), surface)
        assertEquals(0xFF1B1B1F.toInt(), eventChipTextColor(yellow))
    }

    @Test
    fun ignoreYearEventsSurviveExportAndImport() {
        val events = listOf(
            CalEvent(id = "s1", title = "阳历生日", type = EventType.YEARLY_SOLAR, year = 0, month = 5, day = 12, ignoreYear = true),
            // 2 月 29 日不能按非闰年的当前年校验，否则导入时会被丢弃
            CalEvent(id = "s2", title = "闰日生日", type = EventType.YEARLY_SOLAR, year = 0, month = 2, day = 29, ignoreYear = true),
            CalEvent(id = "l1", title = "农历生日", type = EventType.YEARLY_LUNAR, year = 0, month = 8, day = 15, ignoreYear = true),
            CalEvent(id = "l2", title = "农历三十", type = EventType.YEARLY_LUNAR, year = 0, month = 12, day = 30, ignoreYear = true),
            CalEvent(id = "l3", title = "闰月生日", type = EventType.YEARLY_LUNAR, year = 0, month = -2, day = 10, ignoreYear = true)
        )
        val restored = DataBackup.parseJson(DataBackup.exportJson(events, emptyList()))!!
        assertEquals(events, restored.events)

        // 兼容只有 year=0、缺少 iy 标记的旧导入文件：生日仍按忽略年份还原
        val legacyEvent = JSONObject(events[1].toJson().toString()).apply { remove("iy") }
        val legacyJson = JSONObject()
            .put("app", "lunar-calendar")
            .put("version", 2)
            .put("events", org.json.JSONArray().put(legacyEvent))
            .toString()
        val legacyRestored = DataBackup.parseJson(legacyJson)!!
        assertEquals(listOf(events[1]), legacyRestored.events)

        // 真正的非法日期仍应被拒绝
        val badEvent = CalEvent(
            id = "bad", title = "坏数据", type = EventType.YEARLY_SOLAR,
            year = 0, month = 2, day = 30, ignoreYear = true
        )
        val badJson = JSONObject()
            .put("app", "lunar-calendar")
            .put("version", 2)
            .put("events", org.json.JSONArray().put(badEvent.toJson()))
            .toString()
        assertTrue(DataBackup.parseJson(badJson)!!.events.isEmpty())
    }
}
