package com.lunarcalendar.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/** 本地通知，不经过 FCM / 任何推送通道。 */
object Notifications {
    const val CHANNEL_ID = "calendar_reminders"
    /** 可靠性告警独立渠道：提醒渠道被静音时仍能通过这里告知用户。 */
    const val ALERT_CHANNEL_ID = "reliability_alerts"
    /** 后台守护服务的低优先级常驻通知。 */
    const val GUARD_CHANNEL_ID = "reminder_guard"
    private const val TAG_RELIABILITY = "reliability"

    fun ensureChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL_ID) == null) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "日程与生日提醒",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "本地闹钟提醒，不依赖网络推送"
                enableVibration(true)
            }
            manager.createNotificationChannel(channel)
        }
        if (manager.getNotificationChannel(ALERT_CHANNEL_ID) == null) {
            val alert = NotificationChannel(
                ALERT_CHANNEL_ID,
                "提醒可靠性告警",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "通知权限被关闭、精确闹钟被撤销等问题时提醒你及时修复"
                enableVibration(true)
            }
            manager.createNotificationChannel(alert)
        }
        if (manager.getNotificationChannel(GUARD_CHANNEL_ID) == null) {
            val guard = NotificationChannel(
                GUARD_CHANNEL_ID,
                "后台守护",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "开启「后台守护」后常驻显示下一条提醒，保持应用不被系统清理"
                setShowBadge(false)
                enableVibration(false)
                setSound(null, null)
            }
            manager.createNotificationChannel(guard)
        }
    }

    /** 应用级通知开关与指定渠道是否都可用。 */
    private fun canPost(context: Context, channelId: String): Boolean {
        ensureChannel(context)
        if (!hasPostPermission(context)) return false
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val channel = manager.getNotificationChannel(channelId) ?: return false
        return channel.importance != NotificationManager.IMPORTANCE_NONE
    }

    /** 提醒渠道当前是否可用；不可用时调用方应记录「提醒未弹出」。 */
    fun canPostReminder(context: Context): Boolean = canPost(context, CHANNEL_ID)

    private fun hasPostPermission(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED

    /** 统一发包入口：显式校验 Android 13+ 通知运行时权限，并兜底捕获系统拒绝。 */
    @SuppressLint("MissingPermission")
    private fun post(context: Context, tag: String?, id: Int, notification: android.app.Notification): Boolean {
        if (!hasPostPermission(context)) return false
        return runCatching {
            val manager = NotificationManagerCompat.from(context)
            if (tag == null) manager.notify(id, notification) else manager.notify(tag, id, notification)
            true
        }.getOrDefault(false)
    }

    fun showReminder(context: Context, event: CalEvent, targetDate: LocalDate = LocalDate.now()): Boolean {
        if (!canPost(context, CHANNEL_ID)) return false
        val daysAhead = ChronoUnit.DAYS.between(LocalDate.now(), targetDate).toInt()
        val lunar = LunarUtils.info(targetDate)
        val dayText = when {
            daysAhead > 0 -> "$daysAhead 天后"
            daysAhead == 0 -> "今天"
            else -> "已过期"
        }
        val detail = buildString {
            append("$dayText ${targetDate.monthValue}月${targetDate.dayOfMonth}日 ${event.timeRangeText}")
            append(" · 农历${lunar.monthLabel}${lunar.dayName}")
            if (event.note.isNotBlank()) {
                append("\n")
                append(event.note)
            }
        }
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = Uri.parse("lunarcalendar://notification/event/${Uri.encode(event.id)}")
            putExtra(EXTRA_EVENT_ID, event.id)
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            event.id.hashCode(),
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(event.title.ifBlank { "日程提醒" })
            .setContentText("$dayText ${targetDate.monthValue}月${targetDate.dayOfMonth}日 · ${event.typeLabel()}")
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .addAction(0, "稍后 10 分钟", snoozeIntent(context, eventId = event.id, todoId = null, minutes = 10, targetDate = targetDate))
            .addAction(0, "稍后 30 分钟", snoozeIntent(context, eventId = event.id, todoId = null, minutes = 30, targetDate = targetDate))
            .addAction(0, "明天 9:00", snoozeIntent(context, eventId = event.id, todoId = null, minutes = minutesUntilNextMorning(), targetDate = targetDate))
            .build()

        // 以事件 id 作为 tag：不同事件的通知互不覆盖，避免 hashCode 碰撞时互相替换。
        return post(context, event.id, 0, notification)
    }

    fun showTodo(context: Context, todo: TodoItem): Boolean {
        if (!canPost(context, CHANNEL_ID)) return false
        val due = todo.dueAt
        val detail = buildString {
            if (due != null) append("${due.monthValue}月${due.dayOfMonth}日 %02d:%02d".format(due.hour, due.minute))
            if (todo.note.isNotBlank()) {
                if (isNotEmpty()) append("\n")
                append(todo.note)
            }
        }
        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            data = Uri.parse("lunarcalendar://notification/todo/${Uri.encode(todo.id)}")
            putExtra(EXTRA_TODO_ID, todo.id)
        }
        val contentIntent = PendingIntent.getActivity(
            context,
            todo.id.hashCode(),
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(todo.title.ifBlank { "待办提醒" })
            .setContentText("待办到时间了")
            .setStyle(NotificationCompat.BigTextStyle().bigText(detail.ifBlank { "待办到时间了" }))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .addAction(0, "完成", completeTodoIntent(context, todo.id))
            .addAction(0, "稍后 10 分钟", snoozeIntent(context, eventId = null, todoId = todo.id, minutes = 10))
            .addAction(0, "明天 9:00", snoozeIntent(context, eventId = null, todoId = todo.id, minutes = minutesUntilNextMorning()))
            .build()

        return post(context, "todo:${todo.id}", 0, notification)
    }

    /**
     * 可靠性告警：优先走独立告警渠道；告警渠道被关时退回提醒渠道；两者都不可用则返回 false。
     * 同 id 的通知只保留一条，重复调用是幂等的。
     */
    fun showReliabilityAlert(
        context: Context,
        id: String,
        title: String,
        text: String,
        repair: Intent?
    ): Boolean {
        ensureChannel(context)
        if (!NotificationManagerCompat.from(context).areNotificationsEnabled()) return false
        val manager = context.getSystemService(NotificationManager::class.java) ?: return false
        val alertOk = manager.getNotificationChannel(ALERT_CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        val reminderOk = manager.getNotificationChannel(CHANNEL_ID)?.importance != NotificationManager.IMPORTANCE_NONE
        val channel = when {
            alertOk -> ALERT_CHANNEL_ID
            reminderOk -> CHANNEL_ID
            else -> return false
        }
        val openIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_WIDGET_TAB, 2)
        }
        val contentIntent = repair?.let { intent ->
            PendingIntent.getActivity(
                context,
                "repair:$id".hashCode(),
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        } ?: PendingIntent.getActivity(
            context,
            "open:$id".hashCode(),
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(contentIntent)
        if (repair != null) {
            val repairPending = PendingIntent.getActivity(
                context,
                "repair-action:$id".hashCode(),
                repair,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            builder.addAction(0, "去修复", repairPending)
        }
        return post(context, TAG_RELIABILITY, id.hashCode(), builder.build())
    }

    /** 收起所有可靠性告警（权限恢复或用户已处理时调用）。 */
    fun cancelReliabilityAlerts(context: Context) {
        runCatching {
            val manager = NotificationManagerCompat.from(context)
            ReliabilityIssueKind.entries.forEach { kind ->
                manager.cancel(TAG_RELIABILITY, kind.name.hashCode())
            }
        }
    }

    /** 设置页「发送测试通知」：走真实提醒渠道，验证权限、渠道与通知展示是否正常。 */
    fun showTestNotification(context: Context): Boolean {
        if (!canPost(context, CHANNEL_ID)) return false
        val contentIntent = PendingIntent.getActivity(
            context,
            "test".hashCode(),
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("测试提醒")
            .setContentText("通知正常：到点提醒会像这样弹出")
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()
        return post(context, "test", 0, notification)
    }

    /** 收起某条日程提醒（删除/编辑事件后避免留下僵尸通知）。 */
    fun cancelEvent(context: Context, eventId: String) {
        runCatching { NotificationManagerCompat.from(context).cancel(eventId, 0) }
    }

    /** 收起某条待办提醒（App 内完成或删除待办后）。 */
    fun cancelTodo(context: Context, todoId: String) {
        runCatching { NotificationManagerCompat.from(context).cancel("todo:$todoId", 0) }
    }

    /** 「稍后」操作：发到非导出的 [SnoozeReceiver]，设临时闹钟并收起当前通知。 */
    private fun snoozeIntent(
        context: Context,
        eventId: String?,
        todoId: String?,
        minutes: Int,
        advanceDays: Int = 0,
        targetDate: LocalDate? = null
    ): PendingIntent {
        val target = eventId ?: todoId.orEmpty()
        val intent = Intent(context, SnoozeReceiver::class.java).apply {
            action = SnoozeReceiver.ACTION_SNOOZE
            // data 让不同事件/待办、不同时长的 PendingIntent 互不覆盖
            data = Uri.parse("lunarcalendar://snooze/${Uri.encode(target)}/$minutes")
            putPayload(snoozePayload(eventId, todoId, minutes, advanceDays, targetDate))
        }
        return PendingIntent.getBroadcast(
            context,
            "snooze:$target:$minutes".hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** 「完成」操作：发到非导出的待办勾选接收器，语义是「置为完成」而不是 toggle。 */
    private fun completeTodoIntent(context: Context, todoId: String): PendingIntent {
        val intent = Intent(context, com.lunarcalendar.app.ui.widget.TodoToggleReceiver::class.java).apply {
            action = com.lunarcalendar.app.ui.widget.TodoWidgetProvider.ACTION_COMPLETE
            data = Uri.parse("lunarcalendar://complete/${Uri.encode(todoId)}")
            putPayload(completePayload(todoId))
        }
        return PendingIntent.getBroadcast(
            context,
            "complete:$todoId".hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun Intent.putPayload(payload: Map<String, Any>) {
        payload.forEach { (key, value) ->
            when (value) {
                is Int -> putExtra(key, value)
                else -> putExtra(key, value.toString())
            }
        }
    }
}

/**
 * 「稍后」广播的 extra 载荷。抽成纯函数（不依赖 Android 运行时），
 * 便于单测锁定 key 与 [SnoozeReceiver] 读取的一致——同权重名常量遮蔽曾导致按钮无响应。
 */
internal fun snoozePayload(
    eventId: String?,
    todoId: String?,
    minutes: Int,
    advanceDays: Int,
    targetDate: LocalDate? = null
): Map<String, Any> = buildMap {
    if (eventId != null) put(EXTRA_EVENT_ID, eventId)
    if (todoId != null) put(EXTRA_TODO_ID, todoId)
    put(SnoozeReceiver.EXTRA_SNOOZE_MINUTES, minutes)
    if (advanceDays > 0) put(EXTRA_ADVANCE_DAYS, advanceDays)
    if (targetDate != null) put(EXTRA_TARGET_DATE, targetDate.toString())
}

/**
 * 「明天 9:00」档位：从现在到次日 09:00 的分钟数。
 * 用绝对目标时刻换算，跨天时不会因为单纯加 24 小时而漂移。
 */
internal fun minutesUntilNextMorning(
    now: java.time.ZonedDateTime = java.time.ZonedDateTime.now()
): Int {
    val target = now.toLocalDate().plusDays(1).atTime(9, 0).atZone(now.zone)
    return java.time.Duration.between(now, target).toMinutes().toInt().coerceAtLeast(1)
}

/** 「完成」广播的 extra 载荷，key 必须与 [TodoToggleReceiver] 读取的一致。 */
internal fun completePayload(todoId: String): Map<String, Any> =
    mapOf(EXTRA_TODO_ID to todoId)
