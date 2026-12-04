package com.lunarcalendar.app

import android.content.Context
import java.time.LocalDate
import java.time.LocalDateTime

/**
 * 记录每个事件 / 待办最近一次真正发过通知的场次。
 *
 * 调度器在取消并重建闹钟时，靠它判断「今天这一场是不是已经提醒过」，
 * 避免补发逻辑在每次 App 回到前台时重复弹通知。
 */
object DeliveryLog {
    private const val PREFS = "reminder_delivery"

    private fun eventKey(eventId: String, advanceDays: Int) = "event_${eventId}_$advanceDays"

    fun markEvent(context: Context, eventId: String, targetDate: LocalDate, advanceDays: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(eventKey(eventId, advanceDays), targetDate.toString())
            .commit()
    }

    fun isEventDelivered(
        context: Context,
        eventId: String,
        targetDate: LocalDate,
        advanceDays: Int
    ): Boolean = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(eventKey(eventId, advanceDays), null) == targetDate.toString()

    private fun todoKey(todoId: String) = "todo_$todoId"

    fun markTodo(context: Context, todoId: String, dueAt: LocalDateTime) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(todoKey(todoId), dueAt.toString())
            .commit()
    }

    fun isTodoDelivered(context: Context, todoId: String, dueAt: LocalDateTime): Boolean =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(todoKey(todoId), null) == dueAt.toString()
}
