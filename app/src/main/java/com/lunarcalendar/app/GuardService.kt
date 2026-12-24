package com.lunarcalendar.app

import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.time.ZonedDateTime
import java.time.temporal.ChronoUnit

/**
 * 可选的后台守护服务（默认关闭，由设置页开关控制）。
 *
 * 提醒本身靠 AlarmManager 就能在进程被杀后送达；这个前台服务的作用是
 * 1) 用低优先级常驻通知展示「下一条提醒」，让用户随时确认守护生效；
 * 2) 提升进程优先级，降低国产 ROM 在后台清理进程、连带清掉闹钟的概率；
 * 3) 重启后随开机广播自动恢复（用户开启过才恢复）。
 */
class GuardService : Service() {

    override fun onCreate() {
        super.onCreate()
        Notifications.ensureChannel(this)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!AppSettings.guardEnabled(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val notification = buildNotification()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        val started = runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, type)
        }.isSuccess
        if (!started) {
            stopSelf()
            return START_NOT_STICKY
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun buildNotification(): android.app.Notification {
        val summary = nextReminderSummary(this)
        return NotificationCompat.Builder(this, Notifications.GUARD_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("拾光 · 提醒守护中")
            .setContentText(summary)
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("$summary\n后台守护已开启，到点会通过本地闹钟提醒你。")
            )
        .setPriority(NotificationCompat.PRIORITY_LOW)
        .setCategory(NotificationCompat.CATEGORY_SERVICE)
        .setOngoing(true)
        .setOnlyAlertOnce(true)
        .setShowWhen(false)
        .setSilent(true)
        .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        .setContentIntent(
            PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        )
            .build()
    }

    companion object {
        private const val NOTIFICATION_ID = 0x4755

        /** 开启守护服务；后台启动受限等异常静默处理，不影响提醒主链路。 */
        fun start(context: Context) {
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, GuardService::class.java))
            }
        }

        fun stop(context: Context) {
            runCatching { context.stopService(Intent(context, GuardService::class.java)) }
        }

        /** 按用户开关启动或停止。 */
        fun sync(context: Context) {
            if (AppSettings.guardEnabled(context)) start(context) else stop(context)
        }

        /** 数据或排期变化后刷新常驻通知里的「下一条提醒」。 */
        fun refresh(context: Context) {
            if (AppSettings.guardEnabled(context)) start(context)
        }

        /** 下一条即将到来的提醒摘要，供常驻通知展示。 */
        internal fun nextReminderSummary(context: Context, now: ZonedDateTime = ZonedDateTime.now()): String {
            var bestAt: ZonedDateTime? = null
            var bestTitle = ""
            EventRepository.load(context).filter { it.enabled }.forEach { event ->
                val trigger = Occurrences.nextTrigger(event, now) ?: return@forEach
                if (trigger.isAfter(now) && (bestAt == null || trigger.isBefore(bestAt))) {
                    bestAt = trigger
                    bestTitle = event.title.ifBlank { "未命名提醒" }
                }
            }
            TodoRepository.load(context).filter { !it.done }.forEach { todo ->
                val due = todo.dueAt ?: return@forEach
                val trigger = due.atZone(now.zone)
                if (trigger.isAfter(now) && (bestAt == null || trigger.isBefore(bestAt))) {
                    bestAt = trigger
                    bestTitle = todo.title.ifBlank { "未命名待办" }
                }
            }
            val at = bestAt ?: return "暂无待提醒的日程"
            val days = ChronoUnit.DAYS.between(now.toLocalDate(), at.toLocalDate())
            val day = when (days) {
                0L -> "今天"
                1L -> "明天"
                2L -> "后天"
                else -> "${at.monthValue}月${at.dayOfMonth}日"
            }
            return "下一条：$day ${formatMinutes(at.hour * 60 + at.minute)} · $bestTitle"
        }
    }
}
