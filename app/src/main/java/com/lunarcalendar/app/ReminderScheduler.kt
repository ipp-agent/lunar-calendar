package com.lunarcalendar.app

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import java.time.LocalDate
import java.time.ZonedDateTime

const val EXTRA_EVENT_ID = "event_id"

/** 提前提醒的天数；主提醒不带此参数（默认 0 = 当天）。 */
const val EXTRA_ADVANCE_DAYS = "advance_days"

/**
 * 提醒对应的目标日期（ISO-8601）。
 * 「稍后提醒」跨天时仍按原日程日期展示，避免日期跟着推迟。
 */
const val EXTRA_TARGET_DATE = "target_date"

/** 主提醒的槽位编号，提前提醒用 1~7 表示提前天数。 */
private const val SLOT_MAIN = 0
private const val MAX_ADVANCE_DAYS = 7

/**
 * 用 AlarmManager 设置系统本地闹钟。
 *
 * 不依赖任何推送通道：即使 App 进程被杀死，只要系统闹钟还在，到点仍会拉起
 * [ReminderReceiver] 发出通知；开机 / 改时间 / 更新安装后会重新排期。
 */
object ReminderScheduler {

    fun rescheduleAll(context: Context, events: List<CalEvent>) {
        events.forEach { schedule(context, it) }
    }

    fun schedule(context: Context, event: CalEvent, from: ZonedDateTime = ZonedDateTime.now()) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        // 先清空该事件的所有槽位（主提醒 + 1~7 天前），避免删除提前提醒后残留旧闹钟。
        for (slot in SLOT_MAIN..MAX_ADVANCE_DAYS) {
            alarmManager.cancel(pendingIntent(context, event.id, slot))
        }
        if (!event.enabled) {
            // 关闭提醒时一并撤销尚未触发的「稍后提醒」，避免已停用的日程再次弹通知
            alarmManager.cancel(snoozePendingIntent(context, event.id, 0))
            return
        }

        val now = ZonedDateTime.now()
        val trigger = Occurrences.nextTrigger(event, from)
        if (trigger != null && trigger.isAfter(now)) {
            setAlarm(
                alarmManager,
                trigger.toInstant().toEpochMilli(),
                pendingIntent(context, event.id, SLOT_MAIN, trigger.toLocalDate())
            )
        }
        // 即使下一次提醒已经排好，也要检查今天这一场是否漏发：
        // 例如关机 / 被系统清理 / 刚好在触发瞬间重建闹钟，nextTrigger 会直接跳到下一年。
        catchUp(context, alarmManager, event, SLOT_MAIN, Occurrences.previousTrigger(event, now), now)

        event.advanceReminders.forEach { reminder ->
            val advanceTrigger = Occurrences.nextAdvanceTrigger(event, reminder, from)
            if (advanceTrigger != null && advanceTrigger.isAfter(now)) {
                setAlarm(
                    alarmManager,
                    advanceTrigger.toInstant().toEpochMilli(),
                    pendingIntent(
                        context,
                        event.id,
                        reminder.daysBefore,
                        advanceTrigger.toLocalDate().plusDays(reminder.daysBefore.toLong())
                    )
                )
            }
            catchUp(
                context,
                alarmManager,
                event,
                reminder.daysBefore,
                Occurrences.previousAdvanceTrigger(event, reminder, now),
                now
            )
        }
    }

    /**
     * 补发今天已经到点、但没有真正显示过通知的提醒。
     * 只补当天，避免第二天再弹昨天的旧提醒；是否发过由 [DeliveryLog] 判断。
     */
    private fun catchUp(
        context: Context,
        alarmManager: AlarmManager,
        event: CalEvent,
        slot: Int,
        trigger: ZonedDateTime?,
        now: ZonedDateTime
    ) {
        if (trigger == null || trigger.toLocalDate() != now.toLocalDate()) return
        val targetDate = trigger.toLocalDate().plusDays(slot.toLong())
        if (DeliveryLog.isEventDelivered(context, event.id, targetDate, slot)) return
        setAlarm(
            alarmManager,
            now.plusSeconds(1).toInstant().toEpochMilli(),
            pendingIntent(context, event.id, slot, targetDate)
        )
    }

    fun cancel(context: Context, eventId: String) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        for (slot in SLOT_MAIN..MAX_ADVANCE_DAYS) {
            alarmManager.cancel(pendingIntent(context, eventId, slot))
        }
        // 「稍后提醒」用的是独立 PendingIntent，删除事件时也要一并撤销
        alarmManager.cancel(snoozePendingIntent(context, eventId, 0))
    }

    /**
     * 稍后提醒：另设一个一次性临时闹钟到点重发通知，不改动原日程时间，
     * 也不影响正常排期的下一次提醒。走主提醒通道（[ReminderReceiver]），
     * 到点后同样会自动续排下一次。
     */
    fun snooze(
        context: Context,
        event: CalEvent,
        minutes: Int,
        advanceDays: Int = 0,
        targetDate: LocalDate? = null
    ) {
        val alarmManager = context.getSystemService(AlarmManager::class.java) ?: return
        val at = java.time.ZonedDateTime.now().plusMinutes(minutes.toLong().coerceAtLeast(1))
        setAlarm(
            alarmManager,
            at.toInstant().toEpochMilli(),
            snoozePendingIntent(context, event.id, advanceDays, targetDate)
        )
    }

    private fun snoozePendingIntent(
        context: Context,
        eventId: String,
        advanceDays: Int,
        targetDate: LocalDate? = null
    ): PendingIntent {
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            // data 与正常槽位不同，取消/重建时互不影响
            data = Uri.parse("lunarcalendar://event/$eventId/snooze")
            putExtra(EXTRA_EVENT_ID, eventId)
            // 保留「提前 N 天」语义，稍后重发时文案仍是「N 天后 · 某月某日」
            if (advanceDays > 0) putExtra(EXTRA_ADVANCE_DAYS, advanceDays)
            // 目标日期固定为首次提醒时算出的那一天，跨天「稍后」也不会漂移
            targetDate?.let { putExtra(EXTRA_TARGET_DATE, it.toString()) }
        }
        return PendingIntent.getBroadcast(
            context,
            "$eventId#snooze".hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun setAlarm(alarmManager: AlarmManager, triggerAtMillis: Long, pendingIntent: PendingIntent) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !alarmManager.canScheduleExactAlarms()) {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            } else {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
            }
        } catch (e: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
        }
    }

    /**
     * @param slot 0 = 当天主提醒，1~7 = 提前 N 天提醒。
     */
    private fun pendingIntent(
        context: Context,
        eventId: String,
        slot: Int,
        targetDate: LocalDate? = null
    ): PendingIntent {
        // 用 data 字段带上事件 id，使不同事件即使 requestCode（hashCode）碰撞、
        // 也会被系统视为不同的 PendingIntent，避免一个闹钟覆盖另一个。
        val uri = if (slot == SLOT_MAIN) {
            "lunarcalendar://event/$eventId"
        } else {
            "lunarcalendar://event/$eventId/advance/$slot"
        }
        val intent = Intent(context, ReminderReceiver::class.java).apply {
            data = Uri.parse(uri)
            putExtra(EXTRA_EVENT_ID, eventId)
            if (slot != SLOT_MAIN) putExtra(EXTRA_ADVANCE_DAYS, slot)
            // 固定目标日期，避免闹钟跨过午夜才送达时提示里的日期漂移
            targetDate?.let { putExtra(EXTRA_TARGET_DATE, it.toString()) }
        }
        return PendingIntent.getBroadcast(
            context,
            if (slot == SLOT_MAIN) eventId.hashCode() else "$eventId#advance$slot".hashCode(),
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
