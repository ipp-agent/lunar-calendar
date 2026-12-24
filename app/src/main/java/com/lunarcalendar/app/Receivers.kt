package com.lunarcalendar.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 闹钟到点：发本地通知，并让重复日程续排下一次。 */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val eventId = intent.getStringExtra(EXTRA_EVENT_ID) ?: return
        val event = EventRepository.load(context).firstOrNull { it.id == eventId } ?: return
        if (!event.enabled) return

        val advanceDays = intent.getIntExtra(EXTRA_ADVANCE_DAYS, 0)
        val targetDate = intent.getStringExtra(EXTRA_TARGET_DATE)
            ?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
            ?: java.time.LocalDate.now().plusDays(advanceDays.toLong())
        val shown = Notifications.showReminder(context, event, targetDate)
        if (shown) {
            DeliveryLog.markEvent(context, eventId, targetDate, advanceDays)
        } else {
            // 通知权限/渠道被关闭：不记为已送达（当天重开权限后还能补发），并记录以便告警
            ReliabilityMonitor.noteBlockedReminder(context)
        }

        // 无条件尝试续排：重复日程从 1 分钟后找到下一次；
        // 一次性事件时间已过去，schedule() 自然不会再设新闹钟。
        ReminderScheduler.schedule(context, event, java.time.ZonedDateTime.now().plusMinutes(1))
    }
}

/** 待办闹钟到点：发本地通知。 */
class TodoReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val todoId = intent.getStringExtra(EXTRA_TODO_ID) ?: return
        val todo = TodoRepository.load(context).firstOrNull { it.id == todoId } ?: return
        if (todo.done) return
        val shown = Notifications.showTodo(context, todo)
        if (shown) {
            todo.dueAt?.let { DeliveryLog.markTodo(context, todoId, it) }
        } else {
            ReliabilityMonitor.noteBlockedReminder(context)
        }
        com.lunarcalendar.app.ui.widget.TodoWidgetProvider.forceRefreshAll(context)
    }
}

/**
 * 稍后提醒：通知栏点击「稍后」后，按分钟数设一个临时闹钟重新提醒。
 * 不改动原日程/待办时间，只补发一次通知。
 */
class SnoozeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val minutes = intent.getIntExtra(EXTRA_SNOOZE_MINUTES, 10)
        val advanceDays = intent.getIntExtra(EXTRA_ADVANCE_DAYS, 0)
        val targetDate = intent.getStringExtra(EXTRA_TARGET_DATE)
            ?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
        val eventId = intent.getStringExtra(EXTRA_EVENT_ID)
        val todoId = intent.getStringExtra(EXTRA_TODO_ID)
        when {
            eventId != null -> {
                EventRepository.load(context).firstOrNull { it.id == eventId }?.let { event ->
                    if (event.enabled) {
                        ReminderScheduler.snooze(context, event, minutes, advanceDays, targetDate)
                    }
                }
                Notifications.cancelEvent(context, eventId)
            }

            todoId != null -> {
                TodoRepository.load(context).firstOrNull { it.id == todoId }?.let { todo ->
                    if (!todo.done) TodoScheduler.snooze(context, todo, minutes)
                }
                Notifications.cancelTodo(context, todoId)
            }
        }
    }

    companion object {
        const val ACTION_SNOOZE = "com.lunarcalendar.app.action.SNOOZE"
        const val EXTRA_SNOOZE_MINUTES = "snooze_minutes"
    }
}

/**
 * 开机、改系统时间、时区变化、精确闹钟权限变化、重装更新后：
 * 在后台重新排期所有提醒、刷新小组件、复查权限并按需告警，同时恢复看门狗与守护服务。
 */
class RescheduleReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        // exported=true 是为了接收系统广播；显式过滤动作，避免被外部 Intent 反复触发
        val action = intent.action ?: return
        val fromBoot = action == Intent.ACTION_BOOT_COMPLETED ||
            action == ACTION_QUICKBOOT_POWERON ||
            action == ACTION_QUICKBOOT_POWERON_HTC
        val accepted = fromBoot || when (action) {
            Intent.ACTION_MY_PACKAGE_REPLACED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            ACTION_EXACT_ALARM_PERMISSION_CHANGED -> true
            else -> false
        }
        if (!accepted) return
        ReliabilityMonitor.onSystemEventAsync(context, action, fromBoot = fromBoot, pending = goAsync())
    }

    companion object {
        /** 部分厂商（HTC 及沿用其约定的 ROM）的开机广播。 */
        const val ACTION_QUICKBOOT_POWERON = "android.intent.action.QUICKBOOT_POWERON"
        const val ACTION_QUICKBOOT_POWERON_HTC = "com.htc.intent.action.QUICKBOOT_POWERON"

        /** Android 12+：精确闹钟权限被授予或撤销时由系统发出的前台广播。 */
        const val ACTION_EXACT_ALARM_PERMISSION_CHANGED =
            "android.app.action.SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED"
    }
}

/** 看门狗到点：全量自愈 + 权限复查 + 续排下一次看门狗。 */
class HealthCheckReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Watchdog.ACTION_HEALTH_CHECK) return
        ReliabilityMonitor.onSystemEventAsync(context, "watchdog", pending = goAsync())
    }
}
