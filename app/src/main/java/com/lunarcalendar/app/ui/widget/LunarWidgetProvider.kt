package com.lunarcalendar.app.ui.widget

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.widget.RemoteViews
import com.lunarcalendar.app.CalEvent
import com.lunarcalendar.app.EXTRA_WIDGET_SUBTAB
import com.lunarcalendar.app.EXTRA_WIDGET_TAB
import com.lunarcalendar.app.EventRepository
import com.lunarcalendar.app.EventType
import com.lunarcalendar.app.LunarUtils
import com.lunarcalendar.app.MainActivity
import com.lunarcalendar.app.Occurrences
import com.lunarcalendar.app.R
import com.lunarcalendar.app.birthdayAge
import java.time.LocalDate
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit
import androidx.core.content.edit

/**
 * 桌面事件小组件：默认 2×2，可由用户长按拖拽缩成 2×1 横条（[R.xml.widget_info] 开了 resizeMode）。
 * 两种尺寸各用一套布局，Provider 按 launcher 上报的实际高度自动切换：
 *  - 2×2 富卡 [R.layout.widget_main]：顶部类型标签 + 标题，居中大号数字与单位，下方补充行与页脚
 *  - 2×1 横条 [R.layout.widget_main_compact]：上排标签 + 标题，下排左侧补充信息、右侧大号数字
 *  - 未选择内容或该类目下暂无事件：显示「＋」引导，点击进入配置页或对应添加页
 *
 * 每个小组件独立保存自己的显示类型（key = view_<appWidgetId>）。
 */
class LunarWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { update(context, appWidgetManager, it) }
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        val awm = AppWidgetManager.getInstance(context)
        awm.getAppWidgetIds(ComponentName(context, LunarWidgetProvider::class.java))
            .forEach { update(context, awm, it) }
        scheduleMidnightRefresh(context)
    }

    /** 用户长按拖拽改尺寸时，launcher 会回调这里，按新高度重新渲染（2×2 富卡 / 2×1 横条）。 */
    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: Bundle
    ) {
        super.onAppWidgetOptionsChanged(context, appWidgetManager, appWidgetId, newOptions)
        update(context, appWidgetManager, appWidgetId)
    }

    override fun onDeleted(context: Context, appWidgetIds: IntArray) {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit {
            appWidgetIds.forEach {
                remove(viewKey(it))
                remove(modeKey(it))
                remove(eventKey(it))
                remove(annivKey(it))
                remove(customKey(it))
                remove(todayModeKey(it))
            }
        }
    }

    companion object {

        const val PREFS = "lunar_widget"
        const val ACTION_REFRESH = "com.lunarcalendar.app.WIDGET_REFRESH"

        const val VIEW_SCHEDULE = "schedule"
        const val VIEW_BIRTHDAY = "birthday"
        const val VIEW_ANNIVERSARY = "anniversary"
        const val VIEW_TODAY = "today"

        /** 今日日期卡显示方式：只公历 / 只农历 / 公历+农历双显。 */
        const val TODAY_SOLAR = "solar"
        const val TODAY_LUNAR = "lunar"
        const val TODAY_BOTH = "both"

        /** 自动：取距离现在最近的一条；手动：用户指定一条。 */
        const val MODE_AUTO = "auto"
        const val MODE_MANUAL = "manual"

        /** 纪念日卡片主显示：已经过的天数 / 距离下次还有的天数。 */
        const val ANNIV_PASSED = "passed"
        const val ANNIV_REMAINING = "remaining"

        fun viewKey(widgetId: Int) = "view_$widgetId"
        fun modeKey(widgetId: Int) = "mode_$widgetId"
        fun eventKey(widgetId: Int) = "event_$widgetId"
        fun annivKey(widgetId: Int) = "anniv_$widgetId"
        fun customKey(widgetId: Int) = "custom_$widgetId"
        fun todayModeKey(widgetId: Int) = "today_mode_$widgetId"

        fun setViewType(context: Context, widgetId: Int, viewType: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit { putString(viewKey(widgetId), viewType) }
        }

        fun getViewType(context: Context, widgetId: Int): String? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(viewKey(widgetId), null)

        fun setMode(context: Context, widgetId: Int, mode: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit { putString(modeKey(widgetId), mode) }
        }

        fun getMode(context: Context, widgetId: Int): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(modeKey(widgetId), MODE_AUTO) ?: MODE_AUTO

        fun setEventId(context: Context, widgetId: Int, eventId: String?) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit { if (eventId == null) remove(eventKey(widgetId)) else putString(eventKey(widgetId), eventId) }
        }

        fun getEventId(context: Context, widgetId: Int): String? =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(eventKey(widgetId), null)

        fun setAnnivPrimary(context: Context, widgetId: Int, primary: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit { putString(annivKey(widgetId), primary) }
        }

        fun getAnnivPrimary(context: Context, widgetId: Int): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(annivKey(widgetId), ANNIV_PASSED) ?: ANNIV_PASSED

        /** 设置页里填写的自定义说明文字；为空时使用默认文案。 */
        fun setCustomText(context: Context, widgetId: Int, text: String?) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit { if (text.isNullOrBlank()) remove(customKey(widgetId)) else putString(customKey(widgetId), text) }
        }

        fun getCustomText(context: Context, widgetId: Int): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(customKey(widgetId), "").orEmpty()

        fun setTodayMode(context: Context, widgetId: Int, mode: String) {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit { putString(todayModeKey(widgetId), mode) }
        }

        fun getTodayMode(context: Context, widgetId: Int): String =
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(todayModeKey(widgetId), TODAY_BOTH) ?: TODAY_BOTH

        fun update(context: Context, awm: AppWidgetManager, widgetId: Int) {
            val compact = isCompactSize(awm, widgetId)
            val viewType = getViewType(context, widgetId)
                ?: return renderPlaceholder(context, awm, widgetId, compact)

            // 今日日期卡不依赖事件数据，直接按显示方式渲染
            if (viewType == VIEW_TODAY) {
                return renderToday(context, awm, widgetId, compact)
            }

            val events = EventRepository.load(context).filter { it.enabled }
            val candidates = filterAndSort(events, viewType)
            if (candidates.isEmpty()) {
                return renderEmpty(context, awm, widgetId, viewType, compact)
            }
            val manualId = getEventId(context, widgetId)
            val manual = getMode(context, widgetId) == MODE_MANUAL && manualId != null
            val selected = if (manual) {
                candidates.firstOrNull { it.id == manualId } ?: candidates.firstOrNull()
            } else {
                candidates.firstOrNull()
            } ?: return renderEmpty(context, awm, widgetId, viewType, compact)

            // 生日卡在自动模式下，把「下一天过生日」的人合并成一组，最多展示 3 位
            val birthdayGroup = if (viewType == VIEW_BIRTHDAY && !manual) {
                val target = Occurrences.nextTrigger(selected)?.toLocalDate()
                if (target == null) {
                    listOf(selected)
                } else {
                    candidates.filter { Occurrences.nextTrigger(it)?.toLocalDate() == target }
                }
            } else {
                listOf(selected)
            }

            renderContent(context, awm, widgetId, selected, birthdayGroup, compact)
        }

        /**
         * 按 launcher 上报的高度判定当前是 2×1 横条还是 2×2 富卡。
         * 1 行约 40~100dp，2 行约 110dp 起；只有 min / max 高度都落在 1 行范围内才按横条渲染，
         * 任一维度达到 2 行即按 2×2 富卡渲染。没有尺寸信息（初次添加 / 老 launcher）时
         * 默认按 2×2 富卡渲染，保证「恢复 2×2」的默认体验。
         */
        private fun isCompactSize(awm: AppWidgetManager, widgetId: Int): Boolean {
            val opts = awm.getAppWidgetOptions(widgetId)
            val minH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0)
            val maxH = opts.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0)
            if (minH == 0 && maxH == 0) return false
            return minH in 1..109 && maxH in 1..109
        }

        /** 统一获取当前尺寸对应的布局：横条用 compact，其余用富卡。 */
        private fun layoutFor(compact: Boolean): Int =
            if (compact) R.layout.widget_main_compact else R.layout.widget_main

        private fun filterAndSort(events: List<CalEvent>, viewType: String): List<CalEvent> =
            when (viewType) {
                VIEW_ANNIVERSARY -> events.filter { it.type == EventType.ANNIVERSARY }
                    .sortedByDescending { Occurrences.anniversaryDaysPassed(it) }
                VIEW_SCHEDULE -> events.filter { it.type == EventType.ONCE }
                    .filter { event ->
                        // 自动模式下只取未过期的日程
                        val next = Occurrences.nextTrigger(event) ?: return@filter false
                        next.isAfter(ZonedDateTime.now())
                    }
                    .sortedBy { Occurrences.nextTrigger(it)?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE }
                else -> events.filter {
                    it.type == EventType.YEARLY_SOLAR || it.type == EventType.YEARLY_LUNAR
                }.sortedBy { Occurrences.nextTrigger(it)?.toInstant()?.toEpochMilli() ?: Long.MAX_VALUE }
            }

        /** 今日日期卡：只公历 / 只农历 / 公历+农历双显；2×2 富卡与 2×1 横条两套布局。 */
        private fun renderToday(context: Context, awm: AppWidgetManager, widgetId: Int, compact: Boolean) {
            val today = LocalDate.now()
            val info = LunarUtils.info(today)
            val mode = getTodayMode(context, widgetId)
            val weekday = Occurrences.weekdayName(today)
            val solarDate = "${today.monthValue}月${today.dayOfMonth}日"
            // 节日/节气优先展示，没有则按模式给干支或留空
            val highlight = info.festivals.firstOrNull() ?: info.jieQi

            val rv = RemoteViews(context.packageName, layoutFor(compact))
            rv.setOnClickPendingIntent(R.id.w_root, openAppIntent(context, widgetId))
            rv.setViewVisibility(R.id.w_icon, View.GONE)
            rv.setViewVisibility(R.id.w_kicker, View.GONE)
            rv.setViewVisibility(R.id.w_badge, View.VISIBLE)
            rv.setTextViewText(R.id.w_badge, "今天")
            rv.setTextColor(R.id.w_badge, 0xFF5A64B8.toInt())
            rv.setInt(R.id.w_badge, "setBackgroundResource", R.drawable.widget_chip_schedule)

            if (compact) {
                when (mode) {
                    TODAY_LUNAR -> {
                        rv.setTextViewText(R.id.w_header, "农历${info.monthLabel}")
                        setMainValue(rv, info.dayName, "")
                        setInfo(
                            rv,
                            highlight.ifBlank { "${info.ganZhiYear}年 · 属${info.zodiac}" }
                        )
                    }

                    TODAY_SOLAR -> {
                        rv.setTextViewText(R.id.w_header, "${today.year}年${today.monthValue}月")
                        setMainValue(rv, today.dayOfMonth.toString(), weekday)
                        setInfo(rv, highlight)
                    }

                    else -> {
                        // 双显：公历为主，补充一行农历（有节日/节气时一并带上）
                        rv.setTextViewText(R.id.w_header, "$solarDate $weekday")
                        setMainValue(rv, today.dayOfMonth.toString(), "日")
                        val lunarText = "农历${info.monthLabel}${info.dayName}"
                        setInfo(
                            rv,
                            if (highlight.isBlank()) lunarText else "$lunarText · $highlight"
                        )
                    }
                }
            } else {
                when (mode) {
                    TODAY_LUNAR -> {
                        // 农历为主：月名放上方，农历日做大号（三字如「二十四」缩小一档）
                        rv.setTextViewText(R.id.w_header, "农历${info.monthLabel}")
                        rv.setTextViewText(R.id.w_number, info.dayName)
                        rv.setTextViewTextSize(
                            R.id.w_number,
                            TypedValue.COMPLEX_UNIT_SP,
                            if (info.dayName.length >= 3) 26f else 34f
                        )
                        setUnit(rv, "")
                        rv.setViewVisibility(R.id.w_secondary, View.VISIBLE)
                        rv.setTextViewText(R.id.w_secondary, "${info.ganZhiYear}年 · 属${info.zodiac}")
                        rv.setTextViewText(R.id.w_footer, highlight)
                    }

                    TODAY_SOLAR -> {
                        rv.setTextViewText(R.id.w_header, "${today.year}年${today.monthValue}月")
                        rv.setTextViewText(R.id.w_number, today.dayOfMonth.toString())
                        setUnit(rv, weekday)
                        rv.setViewVisibility(R.id.w_secondary, View.GONE)
                        rv.setTextViewText(R.id.w_footer, highlight)
                    }

                    else -> {
                        // 双显：公历为主，农历附在下方一行
                        rv.setTextViewText(R.id.w_header, "$solarDate $weekday")
                        rv.setTextViewText(R.id.w_number, today.dayOfMonth.toString())
                        setUnit(rv, "日")
                        rv.setViewVisibility(R.id.w_secondary, View.VISIBLE)
                        rv.setTextViewText(R.id.w_secondary, "农历${info.monthLabel}${info.dayName}")
                        rv.setTextViewText(
                            R.id.w_footer,
                            highlight.ifBlank { "${info.ganZhiYear}年 · 属${info.zodiac}" }
                        )
                    }
                }
            }
            awm.updateAppWidget(widgetId, rv)
        }

        /**
         * 打开应用；空状态传入 [reminderSubTab] 时直达「提醒」页对应子页
         * （0 日程 / 1 生日 / 2 纪念日 / 3 待办）。
         */
        private fun openAppIntent(
            context: Context,
            widgetId: Int,
            reminderSubTab: Int? = null
        ): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                data = if (reminderSubTab != null) {
                    Uri.parse("lunarcalendar://widget-open/$widgetId/reminder/$reminderSubTab")
                } else {
                    Uri.parse("lunarcalendar://widget-open/$widgetId")
                }
                if (reminderSubTab != null) {
                    putExtra(EXTRA_WIDGET_TAB, 1)
                    putExtra(EXTRA_WIDGET_SUBTAB, reminderSubTab)
                }
            }
            return PendingIntent.getActivity(
                context,
                widgetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /** 新加的小组件：月牙图标 + 「＋」，点击打开配置页。 */
        private fun renderPlaceholder(context: Context, awm: AppWidgetManager, widgetId: Int, compact: Boolean) {
            val rv = RemoteViews(context.packageName, layoutFor(compact))
            rv.setOnClickPendingIntent(R.id.w_root, configIntent(context, widgetId))
            rv.setViewVisibility(R.id.w_icon, View.VISIBLE)
            rv.setViewVisibility(R.id.w_badge, View.GONE)
            rv.setViewVisibility(R.id.w_kicker, View.GONE)
            rv.setTextViewText(R.id.w_header, "拾光")
            if (compact) {
                setInfo(rv, "点一下选择显示内容")
                setMainValue(rv, "＋", "")
            } else {
                rv.setViewVisibility(R.id.w_secondary, View.GONE)
                rv.setTextViewText(R.id.w_number, "＋")
                setUnit(rv, "选择显示内容")
                rv.setTextViewText(R.id.w_footer, "日程 · 生日 · 纪念日 · 今日")
            }
            awm.updateAppWidget(widgetId, rv)
        }

        /** 顶部类型标签：文案、字色与浅色底各不同，一眼分清生日 / 纪念日 / 日程。 */
        private fun applyBadge(rv: RemoteViews, type: EventType) {
            val label: String
            val textColor: Int
            val background: Int
            when (type) {
                EventType.ANNIVERSARY -> {
                    label = "纪念日"
                    textColor = 0xFFBE4E6B.toInt()
                    background = R.drawable.widget_chip_anniversary
                }

                EventType.ONCE -> {
                    label = "日程"
                    textColor = 0xFF5A64B8.toInt()
                    background = R.drawable.widget_chip_schedule
                }

                else -> {
                    label = "生日"
                    textColor = 0xFFA1458B.toInt()
                    background = R.drawable.widget_chip_birthday
                }
            }
            rv.setViewVisibility(R.id.w_badge, View.VISIBLE)
            rv.setTextViewText(R.id.w_badge, label)
            rv.setTextColor(R.id.w_badge, textColor)
            rv.setInt(R.id.w_badge, "setBackgroundResource", background)
        }

        /** 2×1 横条：下排左侧补充信息行（[R.id.w_info]）。 */
        private fun setInfo(rv: RemoteViews, text: String) {
            rv.setTextViewText(R.id.w_info, text)
        }

        /** 2×1 横条：右侧大号数字 + 单位；位数较多时自动缩小一档，避免挤出横条。 */
        private fun setMainValue(rv: RemoteViews, number: String, unit: String) {
            rv.setTextViewText(R.id.w_number, number)
            val size = when {
                number.length >= 5 -> 16f
                number.length >= 4 -> 18f
                else -> 20f
            }
            rv.setTextViewTextSize(R.id.w_number, TypedValue.COMPLEX_UNIT_DIP, size)
            setUnit(rv, unit)
        }

        /** 富卡与横条共用：设置 [R.id.w_unit] 文案，空则隐藏。富卡的数字大小由各渲染处单独控制。 */
        private fun setUnit(rv: RemoteViews, text: String) {
            if (text.isEmpty()) {
                rv.setViewVisibility(R.id.w_unit, View.GONE)
            } else {
                rv.setViewVisibility(R.id.w_unit, View.VISIBLE)
                rv.setTextViewText(R.id.w_unit, text)
            }
        }

        private fun renderContent(
            context: Context,
            awm: AppWidgetManager,
            widgetId: Int,
            event: CalEvent,
            birthdayGroup: List<CalEvent>,
            compact: Boolean
        ) {
            val rv = RemoteViews(context.packageName, layoutFor(compact))
            rv.setOnClickPendingIntent(R.id.w_root, configIntent(context, widgetId))
            rv.setViewVisibility(R.id.w_icon, View.GONE)
            rv.setViewVisibility(R.id.w_kicker, View.GONE)
            applyBadge(rv, event.type)
            val now = ZonedDateTime.now()
            val today = now.toLocalDate()

            when (event.type) {
                EventType.ANNIVERSARY -> {
                    val passed = Occurrences.anniversaryDaysPassed(event, today).coerceAtLeast(0)
                    val remaining = daysUntilNextAnniversary(event, today)
                    val primaryPassed = getAnnivPrimary(context, widgetId) == ANNIV_PASSED
                    val todayIsAnniversary = remaining == 0L
                    val custom = getCustomText(context, widgetId)
                    val dateText = "${event.year}年${event.month}月${event.day}日"
                    rv.setTextViewText(R.id.w_header, event.title.ifBlank { "纪念日" })
                    if (compact) {
                        if (!primaryPassed && todayIsAnniversary) {
                            setMainValue(rv, "今天", "")
                        } else {
                            rv.setViewVisibility(R.id.w_kicker, View.VISIBLE)
                            rv.setTextViewText(R.id.w_kicker, if (primaryPassed) "已经" else "还有")
                            setMainValue(rv, (if (primaryPassed) passed else remaining).toString(), "天")
                        }
                        val info = if (custom.isNotBlank()) {
                            "$custom · $dateText"
                        } else {
                            val summary = when {
                                todayIsAnniversary -> "今天就是纪念日"
                                primaryPassed -> "还有 $remaining 天"
                                else -> "已经 $passed 天"
                            }
                            "$summary · $dateText"
                        }
                        setInfo(rv, info)
                    } else {
                        if (!primaryPassed && todayIsAnniversary) {
                            rv.setTextViewText(R.id.w_number, "今天")
                            setUnit(rv, "")
                        } else {
                            rv.setViewVisibility(R.id.w_kicker, View.VISIBLE)
                            rv.setTextViewText(R.id.w_kicker, if (primaryPassed) "已经" else "还有")
                            rv.setTextViewText(
                                R.id.w_number,
                                (if (primaryPassed) passed else remaining).toString()
                            )
                            setUnit(rv, "天")
                        }
                        rv.setViewVisibility(R.id.w_secondary, View.VISIBLE)
                        rv.setTextViewText(
                            R.id.w_secondary,
                            custom.ifBlank {
                                when {
                                    todayIsAnniversary -> "今天就是纪念日"
                                    primaryPassed -> "离纪念日还有 $remaining 天"
                                    else -> "已经走过 $passed 天"
                                }
                            }
                        )
                        rv.setTextViewText(R.id.w_footer, dateText)
                    }
                }

                EventType.ONCE -> {
                    val next = Occurrences.nextTrigger(event, now)
                    rv.setTextViewText(R.id.w_header, event.title.ifBlank { "日程" })
                    if (compact) {
                        if (next == null || !next.isAfter(now)) {
                            setMainValue(rv, "—", "已结束")
                            setInfo(rv, "${event.month}月${event.day}日")
                        } else {
                            val minutes = java.time.Duration.between(now, next).toMinutes()
                            val hours = ((minutes + 59) / 60).coerceAtLeast(1)
                            if (hours < 24) {
                                setMainValue(rv, hours.toString(), "小时后")
                            } else {
                                setMainValue(
                                    rv,
                                    ChronoUnit.DAYS.between(today, next.toLocalDate()).toString(),
                                    "天后"
                                )
                            }
                            setInfo(
                                rv,
                                "${next.monthValue}月${next.dayOfMonth}日 " +
                                    "${Occurrences.weekdayName(next.toLocalDate())} ${event.timeText}"
                            )
                        }
                    } else {
                        rv.setViewVisibility(R.id.w_secondary, View.GONE)
                        if (next == null || !next.isAfter(now)) {
                            rv.setTextViewText(R.id.w_number, "—")
                            setUnit(rv, "已结束")
                            rv.setTextViewText(R.id.w_footer, "${event.month}月${event.day}日")
                        } else {
                            val minutes = java.time.Duration.between(now, next).toMinutes()
                            val hours = ((minutes + 59) / 60).coerceAtLeast(1)
                            if (hours < 24) {
                                rv.setTextViewText(R.id.w_number, hours.toString())
                                setUnit(rv, "小时后")
                            } else {
                                rv.setTextViewText(
                                    R.id.w_number,
                                    ChronoUnit.DAYS.between(today, next.toLocalDate()).toString()
                                )
                                setUnit(rv, "天后")
                            }
                            rv.setTextViewText(
                                R.id.w_footer,
                                "${next.monthValue}月${next.dayOfMonth}日 " +
                                    "${Occurrences.weekdayName(next.toLocalDate())} ${event.timeText}"
                            )
                        }
                    }
                }

                else -> {
                    val group = birthdayGroup.ifEmpty { listOf(event) }
                    val next = Occurrences.nextTrigger(group.first(), now)
                    val nextDate = next?.toLocalDate()
                    val days = nextDate?.let { ChronoUnit.DAYS.between(today, it) }
                    val multi = group.size > 1
                    rv.setTextViewText(
                        R.id.w_header,
                        if (multi) "哟，在同一天" else event.title.ifBlank { "生日" }
                    )
                    val footer = when {
                        !multi && event.type == EventType.YEARLY_LUNAR ->
                            "农历${LunarUtils.monthLabelOf(event.month)}${LunarUtils.dayNameOf(event.day)}"

                        nextDate != null ->
                            "${nextDate.monthValue}月${nextDate.dayOfMonth}日 " +
                                Occurrences.weekdayName(nextDate)

                        else -> "${event.month}月${event.day}日"
                    }
                    if (compact) {
                        when {
                            days == null -> setMainValue(rv, "—", "")
                            days == 0L -> setMainValue(rv, "今天", "")
                            days == 1L -> setMainValue(rv, "明天", "")
                            else -> setMainValue(rv, days.toString(), "天后")
                        }
                        val summary = if (multi) {
                            group.take(3).joinToString("、") { item ->
                                val age = nextDate?.let { item.birthdayAge(it) }
                                val name = item.title.ifBlank { "生日" }
                                if (age != null) "$name $age 岁" else name
                            } + if (group.size > 3) " 等" else ""
                        } else {
                            nextDate?.let { event.birthdayAge(it) }?.let { "$it 岁生日" }.orEmpty()
                        }
                        setInfo(
                            rv,
                            listOf(summary, footer).filter { it.isNotBlank() }.joinToString(" · ")
                        )
                    } else {
                        when {
                            days == null -> {
                                rv.setTextViewText(R.id.w_number, "—")
                                setUnit(rv, "")
                            }
                            days == 0L -> {
                                rv.setTextViewText(R.id.w_number, "今天")
                                setUnit(rv, "")
                            }
                            days == 1L -> {
                                rv.setTextViewText(R.id.w_number, "明天")
                                setUnit(rv, "")
                            }
                            else -> {
                                rv.setTextViewText(R.id.w_number, days.toString())
                                setUnit(rv, "天后")
                            }
                        }
                        if (multi) {
                            // 同日 2~3 人时多占两行，数字与说明各缩小一档，避免 2×2 被裁切
                            rv.setTextViewTextSize(R.id.w_number, TypedValue.COMPLEX_UNIT_SP, 40f)
                            rv.setTextViewTextSize(R.id.w_secondary, TypedValue.COMPLEX_UNIT_SP, 11f)
                            val shown = group.take(3)
                            val text = shown.joinToString("\n") { item ->
                                val age = nextDate?.let { item.birthdayAge(it) }
                                val name = item.title.ifBlank { "生日" }
                                if (age != null) "$name $age 岁" else name
                            } + if (group.size > 3) " 等" else ""
                            rv.setViewVisibility(R.id.w_secondary, View.VISIBLE)
                            rv.setTextViewText(R.id.w_secondary, text)
                        } else {
                            val age = nextDate?.let { event.birthdayAge(it) }
                            if (age != null) {
                                rv.setViewVisibility(R.id.w_secondary, View.VISIBLE)
                                rv.setTextViewText(R.id.w_secondary, "$age 岁生日")
                            } else {
                                rv.setViewVisibility(R.id.w_secondary, View.GONE)
                            }
                        }
                        rv.setTextViewText(R.id.w_footer, footer)
                    }
                }
            }
            awm.updateAppWidget(widgetId, rv)
        }

        /** 距离下一次周年（同月同日）还有多少天；当天为 0。 */
        private fun daysUntilNextAnniversary(event: CalEvent, today: LocalDate): Long {
            val thisYear = safeDate(today.year, event.month, event.day)
            val next = if (thisYear.isBefore(today)) safeDate(today.year + 1, event.month, event.day) else thisYear
            return ChronoUnit.DAYS.between(today, next)
        }

        private fun safeDate(year: Int, month: Int, day: Int): LocalDate {
            val safeMonth = month.coerceIn(1, 12)
            val length = java.time.YearMonth.of(year, safeMonth).lengthOfMonth()
            return LocalDate.of(year, safeMonth, day.coerceIn(1, length))
        }

        private fun renderEmpty(
            context: Context,
            awm: AppWidgetManager,
            widgetId: Int,
            viewType: String,
            compact: Boolean
        ) {
            val rv = RemoteViews(context.packageName, layoutFor(compact))
            // 日程空状态直接落到「提醒 → 日程」去添加，其余类型先进入配置页
            val openIntent = if (viewType == VIEW_SCHEDULE) {
                openAppIntent(context, widgetId, reminderSubTab = 0)
            } else {
                configIntent(context, widgetId)
            }
            rv.setOnClickPendingIntent(R.id.w_root, openIntent)
            rv.setViewVisibility(R.id.w_icon, View.GONE)
            rv.setViewVisibility(R.id.w_badge, View.GONE)
            rv.setViewVisibility(R.id.w_kicker, View.GONE)
            rv.setTextViewText(
                R.id.w_header,
                when (viewType) {
                    VIEW_ANNIVERSARY -> "还没有纪念日"
                    VIEW_SCHEDULE -> "还没有日程"
                    else -> "还没有生日"
                }
            )
            if (compact) {
                setInfo(rv, "添加后显示在这里")
                setMainValue(rv, "＋", "点我添加")
            } else {
                rv.setViewVisibility(R.id.w_secondary, View.GONE)
                rv.setTextViewText(R.id.w_number, "＋")
                setUnit(rv, "点我添加")
                rv.setTextViewText(R.id.w_footer, "在「拾光」里添加后会显示在这里")
            }
            awm.updateAppWidget(widgetId, rv)
        }

        private fun configIntent(context: Context, widgetId: Int): PendingIntent {
            val intent = Intent(context, LunarWidgetConfigActivity::class.java).apply {
                data = Uri.parse("lunarcalendar://widget/$widgetId/config")
                putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            return PendingIntent.getActivity(
                context,
                widgetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        private fun scheduleMidnightRefresh(context: Context) {
            val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
            val now = ZonedDateTime.now()
            val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
            val pi = PendingIntent.getBroadcast(
                context,
                0,
                Intent(ACTION_REFRESH).setPackage(context.packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            am.set(AlarmManager.RTC, midnight.toInstant().toEpochMilli(), pi)
        }

        /** 事件变更、跨天等场景刷新全部小组件。 */
        fun forceRefreshAll(context: Context) {
            context.sendBroadcast(
                Intent(ACTION_REFRESH).setPackage(context.packageName)
            )
        }
    }
}
