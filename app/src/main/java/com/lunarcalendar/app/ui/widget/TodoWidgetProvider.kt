package com.lunarcalendar.app.ui.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.net.Uri
import android.view.View
import android.widget.RemoteViews
import com.lunarcalendar.app.AppSettings
import com.lunarcalendar.app.EXTRA_OPEN_TODO_TAB
import com.lunarcalendar.app.EXTRA_TODO_ID
import com.lunarcalendar.app.MainActivity
import com.lunarcalendar.app.R
import com.lunarcalendar.app.TodoRepository
import com.lunarcalendar.app.TodoScheduler
import com.lunarcalendar.app.sortedForDisplay
import java.time.LocalDateTime

/**
 * 待办小组件：显示未完成的待办，点一行即可在桌面勾选完成；
 * 点标题 / 空状态 / 「还有 N 项」会打开 App 的「提醒 → 待办」页。
 * 默认 2×2，可长按拖拽缩为 2×1 横条；按高度自动决定显示条数（2×1 为 1 条，2×2 / 2×4 / 4×4 为 2 / 4 / 6）。
 * 2×1 使用独立的横条布局 [R.layout.widget_todo_compact]，留出圆角安全边距。
 */
class TodoWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        appWidgetIds.forEach { updateWidget(context, appWidgetManager, it) }
    }

    override fun onAppWidgetOptionsChanged(
        context: Context,
        appWidgetManager: AppWidgetManager,
        appWidgetId: Int,
        newOptions: android.os.Bundle
    ) {
        updateWidget(context, appWidgetManager, appWidgetId)
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            // 组件本身是 exported 的，只允许刷新类动作；
            // 勾选/完成必须走非导出的 TodoToggleReceiver，避免外部应用改数据。
            ACTION_REFRESH -> {
                forceRefreshAll(context)
                return
            }

            Intent.ACTION_DATE_CHANGED,
            Intent.ACTION_BOOT_COMPLETED -> {
                forceRefreshAll(context)
                return
            }
        }
        super.onReceive(context, intent)
    }

    companion object {
        const val ACTION_TOGGLE = "com.lunarcalendar.app.action.TODO_TOGGLE"

        /** 通知栏「完成」：置为已完成，不再走 toggle，避免误把已完成的任务重新打开。 */
        const val ACTION_COMPLETE = "com.lunarcalendar.app.action.TODO_COMPLETE"
        const val ACTION_REFRESH = "com.lunarcalendar.app.action.TODO_REFRESH"

        fun forceRefreshAll(context: Context) {
            val manager = AppWidgetManager.getInstance(context)
            val ids = manager.getAppWidgetIds(
                ComponentName(context, TodoWidgetProvider::class.java)
            )
            ids.forEach { updateWidget(context, manager, it) }
        }

        /** 供 [TodoToggleReceiver] 调用的公开入口：桌面组件行点击 = 切换完成状态。 */
        fun handleToggle(context: Context, todoId: String?) {
            updateDone(context, todoId, forcedDone = null)
        }

        /** 供 [TodoToggleReceiver] 调用的公开入口：通知栏「完成」= 只置为完成。 */
        fun handleComplete(context: Context, todoId: String?) {
            updateDone(context, todoId, forcedDone = true)
        }

        private fun updateDone(context: Context, todoId: String?, forcedDone: Boolean?) {
            if (todoId == null) return
            val todos = TodoRepository.load(context)
            val updated = todos.map {
                if (it.id == todoId) it.copy(done = forcedDone ?: !it.done) else it
            }
            TodoRepository.save(context, updated)
            TodoScheduler.rescheduleAll(context, updated)
            forceRefreshAll(context)
        }

        private fun updateWidget(
            context: Context,
            manager: AppWidgetManager,
            widgetId: Int
        ) {
            val options = manager.getAppWidgetOptions(widgetId)
            val minHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 110)
            val maxHeight = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 110)
            // 2×1 横条：min / max 高度都落在 1 行范围（<110dp）；
            // 无尺寸信息（初次添加 / 老 launcher）时默认按 2×2 处理，保证默认体验。
            val compact = minHeight in 1..109 && maxHeight in 1..109
            // 2×1 横条高度只够 1 条待办，头部计数补充剩余/完成状态；
            // 其余尺寸头部约 26dp、每行约 30dp，另留 14dp 给「还有 N 项」提示，按高度自适应行数
            val capacity = if (compact) {
                1
            } else {
                ((minHeight - 44) / 30).coerceIn(2, 6)
            }

            val todos = TodoRepository.load(context).sortedForDisplay()
            val showDone = AppSettings.todoWidgetShowDone(context)
            val display = if (showDone) todos else todos.filter { !it.done }
            val visible = display.take(capacity)
            val remaining = todos.count { !it.done }
            val done = todos.count { it.done }

            val rv = RemoteViews(
                context.packageName,
                if (compact) R.layout.widget_todo_compact else R.layout.widget_todo
            )
            rv.setTextViewText(
                R.id.todo_count,
                when {
                    remaining > 0 -> "还剩 $remaining 项"
                    done > 0 -> "已全部完成"
                    else -> "暂无待办"
                }
            )
            rv.removeAllViews(R.id.todo_rows)

            if (visible.isEmpty()) {
                rv.setViewVisibility(R.id.todo_rows, View.GONE)
                rv.setViewVisibility(R.id.todo_empty, View.VISIBLE)
                rv.setTextViewText(
                    R.id.todo_empty,
                    if (compact) {
                        if (done > 0) "点一下查看" else "点一下添加"
                    } else {
                        if (done > 0) "已全部完成\n点一下查看" else "还没有待办\n点一下添加"
                    }
                )
            } else {
                rv.setViewVisibility(R.id.todo_empty, View.GONE)
                rv.setViewVisibility(R.id.todo_rows, View.VISIBLE)
                visible.forEachIndexed { index, todo ->
                    val row = RemoteViews(context.packageName, R.layout.widget_todo_row)
                    if (compact) {
                        // 2×1 高度有限，行上下只留 2dp
                        row.setViewPadding(R.id.row_root, 0, 2, 0, 2)
                    }
                    row.setTextViewText(R.id.row_title, todo.title.ifBlank { "未命名待办" })
                    row.setImageViewResource(
                        R.id.row_check,
                        if (todo.done) R.drawable.ic_todo_checked else R.drawable.ic_todo_unchecked
                    )
                    if (todo.done) {
                        row.setTextColor(R.id.row_title, 0xFF8A8398.toInt())
                        row.setInt(
                            R.id.row_title,
                            "setPaintFlags",
                            Paint.STRIKE_THRU_TEXT_FLAG or Paint.ANTI_ALIAS_FLAG
                        )
                    }
                    val due = todo.dueAt
                    if (due != null) {
                        row.setViewVisibility(R.id.row_due, View.VISIBLE)
                        row.setTextViewText(R.id.row_due, dueLabel(due))
                        row.setTextColor(
                            R.id.row_due,
                            when {
                                todo.done -> 0xFF9A93A8.toInt()
                                due.isBefore(LocalDateTime.now()) -> 0xFFCF4A4A.toInt()
                                due.toLocalDate() == java.time.LocalDate.now() -> 0xFFB4650A.toInt()
                                else -> 0xFF8A8398.toInt()
                            }
                        )
                    } else {
                        row.setViewVisibility(R.id.row_due, View.GONE)
                    }
                    row.setOnClickPendingIntent(
                        R.id.row_root,
                        toggleIntent(context, widgetId, index, todo.id)
                    )
                    rv.addView(R.id.todo_rows, row)
                }
            }

            val open = openTodoPageIntent(context, widgetId)
            // 整张卡片空白处也可点开 App；待办行自身的点击会优先切换完成状态
            rv.setOnClickPendingIntent(R.id.todo_root, open)
            rv.setOnClickPendingIntent(R.id.todo_header, open)
            rv.setOnClickPendingIntent(R.id.todo_empty, open)

            val overflow = display.size - visible.size
            if (!compact) {
                if (visible.isNotEmpty() && overflow > 0) {
                    rv.setViewVisibility(R.id.todo_more, View.VISIBLE)
                    rv.setTextViewText(R.id.todo_more, "还有 $overflow 项 ›")
                } else {
                    rv.setViewVisibility(R.id.todo_more, View.GONE)
                }
                rv.setOnClickPendingIntent(R.id.todo_more, open)
            }
            manager.updateAppWidget(widgetId, rv)
        }

        private fun toggleIntent(
            context: Context,
            widgetId: Int,
            index: Int,
            todoId: String
        ): PendingIntent {
            val intent = Intent(context, TodoToggleReceiver::class.java).apply {
                action = ACTION_TOGGLE
                data = Uri.parse("lunarcalendar://todo-widget/$widgetId/$index")
                putExtra(EXTRA_TODO_ID, todoId)
            }
            return PendingIntent.getBroadcast(
                context,
                widgetId * 100 + index,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /** 点标题 / 空状态 / 「还有 N 项」：打开 App 的「提醒 → 待办」页。 */
        private fun openTodoPageIntent(context: Context, widgetId: Int): PendingIntent {
            val intent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                data = Uri.parse("lunarcalendar://todo-widget-open/$widgetId")
                putExtra(EXTRA_OPEN_TODO_TAB, true)
            }
            return PendingIntent.getActivity(
                context,
                widgetId,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        /** 右侧短标签：今天 / 明天 / 日期，过期的直接提示。 */
        private fun dueLabel(due: LocalDateTime): String {
            val now = LocalDateTime.now()
            if (due.isBefore(now)) return "已过期"
            val date = due.toLocalDate()
            val today = now.toLocalDate()
            val time = "%02d:%02d".format(due.hour, due.minute)
            return when {
                date == today -> "今天 $time"
                date == today.plusDays(1) -> "明天 $time"
                date.year == today.year -> "${due.monthValue}/${due.dayOfMonth} $time"
                else -> "${due.year}/${due.monthValue}/${due.dayOfMonth}"
            }
        }
    }
}

/**
 * 非导出的内部接收器：只有本应用能触发待办勾选。
 * 外部应用无法通过显式广播进入此路径。
 */
class TodoToggleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            TodoWidgetProvider.ACTION_TOGGLE -> {
                val todoId = intent.getStringExtra(EXTRA_TODO_ID)
                TodoWidgetProvider.handleToggle(context, todoId)
                cancelNotification(context, todoId)
            }

            TodoWidgetProvider.ACTION_COMPLETE -> {
                val todoId = intent.getStringExtra(EXTRA_TODO_ID)
                TodoWidgetProvider.handleComplete(context, todoId)
                cancelNotification(context, todoId)
            }
        }
    }

    private fun cancelNotification(context: Context, todoId: String?) {
        if (todoId == null) return
        runCatching {
            androidx.core.app.NotificationManagerCompat.from(context).cancel("todo:$todoId", 0)
        }
    }
}
