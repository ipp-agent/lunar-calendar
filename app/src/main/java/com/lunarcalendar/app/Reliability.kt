package com.lunarcalendar.app

import android.app.ActivityManager
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat

/** 会影响提醒送达的能力项。 */
enum class ReliabilityIssueKind {
    NOTIFICATION_OFF,
    CHANNEL_OFF,
    EXACT_ALARM_OFF,
    REMINDER_BLOCKED,
    BACKGROUND_RESTRICTED,
    AUTOSTART_MISSED
}

data class ReliabilityIssue(
    val kind: ReliabilityIssueKind,
    val title: String,
    val detail: String,
    /** true = 直接影响提醒能否弹出；false = 可能失效的风险提示。 */
    val blocking: Boolean
)

/** 一次可靠性自检的快照，供横幅、设置页与小组件文案使用。 */
data class ReliabilitySnapshot(
    val notificationsEnabled: Boolean = true,
    val reminderChannelEnabled: Boolean = true,
    val exactAlarmAllowed: Boolean = true,
    val batteryUnrestricted: Boolean = true,
    val backgroundRestricted: Boolean = false,
    val autostartMissed: Boolean = false,
    val blockedReminders: Int = 0,
    val lastWatchdogAt: Long = 0L,
    val guardEnabled: Boolean = false,
    val issues: List<ReliabilityIssue> = emptyList()
) {
    val blockingIssues: List<ReliabilityIssue> get() = issues.filter { it.blocking }
    val healthy: Boolean get() = issues.isEmpty()
}

/** 定期自愈的看门狗：即使系统清理了闹钟或进程，也会在数小时内重排并复查权限。 */
object Watchdog {
    const val ACTION_HEALTH_CHECK = "com.lunarcalendar.app.action.HEALTH_CHECK"
    const val INTERVAL_MS = 3 * 60 * 60 * 1000L

    private const val REQUEST_CODE = 0x4857

    fun arm(context: Context) {
        val app = context.applicationContext
        val alarmManager = app.getSystemService(AlarmManager::class.java) ?: return
        val intent = Intent(app, HealthCheckReceiver::class.java).apply {
            action = ACTION_HEALTH_CHECK
            data = Uri.parse("lunarcalendar://watchdog")
        }
        val pending = PendingIntent.getBroadcast(
            app,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                System.currentTimeMillis() + INTERVAL_MS,
                pending
            )
        }
    }
}

/**
 * 提醒可靠性监控：统一计算通知权限、通知渠道、精确闹钟、电池优化、后台限制、自启动状态，
 * 在能力从「可用」变为「不可用」时立刻发出告警（独立渠道，避免被关闭的提醒渠道吞掉），
 * 并负责开机/看门狗触发的自愈重排。
 */
object ReliabilityMonitor {
    private const val PREFS = "reliability"
    private const val KEY_PREV_NOTIFICATIONS = "prev_notifications"
    private const val KEY_PREV_CHANNEL = "prev_channel"
    private const val KEY_PREV_EXACT = "prev_exact"
    private const val KEY_PREV_BG_RESTRICTED = "prev_bg_restricted"
    private const val KEY_BLOCKED_COUNT = "blocked_reminders"
    private const val KEY_BLOCKED_AT = "blocked_at"
    private const val KEY_WATCHDOG_AT = "watchdog_at"
    private const val KEY_BOOT_HANDLED = "boot_handled"
    private const val KEY_MISSED_BOOT = "missed_boot"
    private const val KEY_FOREGROUND_HEAL = "foreground_heal_at"
    private const val KEY_LAST_ALERT_AT = "last_alert_at"

    /** 前台恢复时最多每 5 分钟做一次全量重排，避免每次切回都做无谓的闹钟 IPC。 */
    private const val FOREGROUND_HEAL_INTERVAL_MS = 5 * 60 * 1000L
    /** 未修复的问题最多每 12 小时重新提醒一次。 */
    private const val ALERT_REPEAT_INTERVAL_MS = 12 * 60 * 60 * 1000L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    private fun currentBootCount(context: Context): Int = runCatching {
        Settings.Global.getInt(context.contentResolver, Settings.Global.BOOT_COUNT, -1)
    }.getOrDefault(-1)

    /** 开机广播送达后调用：记录本次开机已由系统拉起自启动流程，并清除上一轮的拦截标记。 */
    fun markBootHandled(context: Context) {
        val app = context.applicationContext
        val boot = currentBootCount(app)
        prefs(app).edit().apply {
            if (boot > 0) putInt(KEY_BOOT_HANDLED, boot)
            putInt(KEY_MISSED_BOOT, -1)
        }.apply()
    }

    /**
     * App 被用户打开时补做开机检查：如果本次开机的 bootCount 比上次处理过的大，
     * 说明开机广播没有送达（自启动被系统拦截），记录下来供横幅与设置页提示。
     * @return 是否发现「自启动被拦截」
     */
    private fun finalizeBootIfNeeded(context: Context): Boolean {
        val app = context.applicationContext
        val boot = currentBootCount(app)
        if (boot <= 0) return false
        val p = prefs(app)
        val handled = p.getInt(KEY_BOOT_HANDLED, -1)
        if (handled == boot) return false
        val missed = handled >= 0
        p.edit().apply {
            putInt(KEY_BOOT_HANDLED, boot)
            if (missed) putInt(KEY_MISSED_BOOT, boot)
        }.apply()
        return missed
    }

    fun dismissAutostartMissed(context: Context) {
        prefs(context).edit().putInt(KEY_MISSED_BOOT, -1).apply()
        Notifications.cancelReliabilityAlerts(context)
    }

    /** 读取当前系统能力，生成快照（不修改状态）。 */
    fun snapshot(context: Context): ReliabilitySnapshot = runCatching {
        val app = context.applicationContext
        runCatching { Notifications.ensureChannel(app) }
        val nm = app.getSystemService(NotificationManager::class.java)
        val notifications = runCatching {
            NotificationManagerCompat.from(app).areNotificationsEnabled()
        }.getOrDefault(true)
        val channel = runCatching { nm?.getNotificationChannel(Notifications.CHANNEL_ID) }.getOrNull()
        val channelEnabled = channel == null || channel.importance != NotificationManager.IMPORTANCE_NONE
        val exact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            runCatching {
                app.getSystemService(AlarmManager::class.java)?.canScheduleExactAlarms() ?: true
            }.getOrDefault(true)
        } else {
            true
        }
        val batteryFree = runCatching {
            app.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(app.packageName) ?: false
        }.getOrDefault(false)
        val backgroundRestricted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching {
                app.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted ?: false
            }.getOrDefault(false)
        } else {
            false
        }
        val p = prefs(app)
        val boot = currentBootCount(app)
        val missedBoot = p.getInt(KEY_MISSED_BOOT, -1)
        val autostartMissed = missedBoot > 0 && missedBoot == boot
        val blocked = p.getInt(KEY_BLOCKED_COUNT, 0)
        // 通知能力恢复后清空「未弹出」计数，避免修复后仍常驻提示
        val effectiveBlocked = if (notifications && channelEnabled) 0 else blocked
        if (effectiveBlocked != blocked) {
            p.edit().putInt(KEY_BLOCKED_COUNT, 0).apply()
        }
        val issues = buildList {
            if (!notifications) {
                add(
                    ReliabilityIssue(
                        ReliabilityIssueKind.NOTIFICATION_OFF,
                        "通知权限已关闭",
                        "到点不会弹出任何提醒，点此重新开启",
                        blocking = true
                    )
                )
            } else if (!channelEnabled) {
                add(
                    ReliabilityIssue(
                        ReliabilityIssueKind.CHANNEL_OFF,
                        "提醒通知渠道被静音",
                        "「日程与生日提醒」渠道被关闭，到点不会响",
                        blocking = true
                    )
                )
            }
            if (!exact) {
                add(
                    ReliabilityIssue(
                        ReliabilityIssueKind.EXACT_ALARM_OFF,
                        "精确闹钟权限已关闭",
                        "提醒可能延迟几分钟到几小时",
                        blocking = true
                    )
                )
            }
            if (notifications && channelEnabled && effectiveBlocked > 0) {
                add(
                    ReliabilityIssue(
                        ReliabilityIssueKind.REMINDER_BLOCKED,
                        "有 $effectiveBlocked 条提醒未能弹出",
                        "当时通知权限或渠道被关闭，点此检查",
                        blocking = true
                    )
                )
            }
            if (backgroundRestricted) {
                add(
                    ReliabilityIssue(
                        ReliabilityIssueKind.BACKGROUND_RESTRICTED,
                        "系统已限制后台活动",
                        "自启动与提醒可能被拦截，请允许后台运行",
                        blocking = false
                    )
                )
            }
            if (autostartMissed) {
                add(
                    ReliabilityIssue(
                        ReliabilityIssueKind.AUTOSTART_MISSED,
                        "本次开机未收到自启动广播",
                        "已自动补排提醒；建议允许自启动，避免重启后漏提醒",
                        blocking = false
                    )
                )
            }
        }
        ReliabilitySnapshot(
            notificationsEnabled = notifications,
            reminderChannelEnabled = channelEnabled,
            exactAlarmAllowed = exact,
            batteryUnrestricted = batteryFree,
            backgroundRestricted = backgroundRestricted,
            autostartMissed = autostartMissed,
            blockedReminders = effectiveBlocked,
            lastWatchdogAt = p.getLong(KEY_WATCHDOG_AT, 0L),
            guardEnabled = AppSettings.guardEnabled(app),
            issues = issues
        )
    }.getOrDefault(ReliabilitySnapshot())

    /**
     * 对比上一次能力状态与当前状态：能力丢失时立刻发可靠性告警；
     * 恢复健康时收起所有告警。返回本次评估的快照。
     */
    fun evaluate(context: Context): ReliabilitySnapshot {
        val app = context.applicationContext
        val snap = snapshot(app)
        val p = prefs(app)
        val prevNotifications = if (p.contains(KEY_PREV_NOTIFICATIONS)) {
            p.getBoolean(KEY_PREV_NOTIFICATIONS, true)
        } else {
            snap.notificationsEnabled
        }
        val prevChannel = if (p.contains(KEY_PREV_CHANNEL)) {
            p.getBoolean(KEY_PREV_CHANNEL, true)
        } else {
            snap.reminderChannelEnabled
        }
        val prevExact = if (p.contains(KEY_PREV_EXACT)) {
            p.getBoolean(KEY_PREV_EXACT, true)
        } else {
            snap.exactAlarmAllowed
        }
        val prevBgRestricted = if (p.contains(KEY_PREV_BG_RESTRICTED)) {
            p.getBoolean(KEY_PREV_BG_RESTRICTED, false)
        } else {
            snap.backgroundRestricted
        }
        val lostNotifications = prevNotifications && !snap.notificationsEnabled
        val lostChannel = prevChannel && !snap.reminderChannelEnabled && snap.notificationsEnabled
        val lostExact = prevExact && !snap.exactAlarmAllowed
        val newlyRestricted = !prevBgRestricted && snap.backgroundRestricted
        p.edit().apply {
            putBoolean(KEY_PREV_NOTIFICATIONS, snap.notificationsEnabled)
            putBoolean(KEY_PREV_CHANNEL, snap.reminderChannelEnabled)
            putBoolean(KEY_PREV_EXACT, snap.exactAlarmAllowed)
            putBoolean(KEY_PREV_BG_RESTRICTED, snap.backgroundRestricted)
        }.apply()

        val healNeeded = snap.issues.isEmpty()
        if (healNeeded) {
            Notifications.cancelReliabilityAlerts(app)
            p.edit().putLong(KEY_LAST_ALERT_AT, 0L).apply()
            return snap
        }
        val now = System.currentTimeMillis()
        val lastAlertAt = p.getLong(KEY_LAST_ALERT_AT, 0L)
        val shouldAlert = lostNotifications || lostChannel || lostExact || newlyRestricted ||
            now - lastAlertAt > ALERT_REPEAT_INTERVAL_MS
        if (!shouldAlert) return snap
        var posted = false
        for (issue in snap.issues) {
            // 通知权限整个关掉时无法通过通知告知，只能靠 App 内横幅与小组件
            if (issue.kind == ReliabilityIssueKind.NOTIFICATION_OFF) continue
            val ok = Notifications.showReliabilityAlert(
                app,
                id = issue.kind.name,
                title = "提醒可能不会按时响",
                text = "${issue.title}：${issue.detail}",
                repair = repairIntent(app, issue.kind)
            )
            posted = posted || ok
        }
        if (posted) p.edit().putLong(KEY_LAST_ALERT_AT, now).apply()
        return snap
    }

    /** 到点提醒因权限不足未能弹出时记一笔，并尝试通过可用渠道提醒用户。 */
    fun noteBlockedReminder(context: Context) {
        val app = context.applicationContext
        val p = prefs(app)
        val count = p.getInt(KEY_BLOCKED_COUNT, 0) + 1
        p.edit()
            .putInt(KEY_BLOCKED_COUNT, count)
            .putLong(KEY_BLOCKED_AT, System.currentTimeMillis())
            .apply()
        // 通知权限本身不可用时这里会静默失败，等用户下次打开 App 由横幅提示
        runCatching {
            Notifications.showReliabilityAlert(
                app,
                id = ReliabilityIssueKind.REMINDER_BLOCKED.name,
                title = "有提醒未能按时弹出",
                text = "通知权限或提醒渠道被关闭，最近已有 $count 条提醒没有弹出。",
                repair = repairIntent(app, ReliabilityIssueKind.REMINDER_BLOCKED)
            )
        }
    }

    /**
     * 全量自愈：重建所有闹钟、刷新小组件、同步守护服务，然后复查权限。
     * 会做闹钟 IPC 与磁盘读取，必须在后台线程调用。
     */
    private fun heal(context: Context, trigger: String): ReliabilitySnapshot {
        val app = context.applicationContext
        runCatching { Notifications.ensureChannel(app) }
        val events = EventRepository.load(app)
        val todos = TodoRepository.load(app)
        runCatching { ReminderScheduler.rescheduleAll(app, events) }
        runCatching { TodoScheduler.rescheduleAll(app, todos) }
        runCatching { com.lunarcalendar.app.ui.widget.LunarWidgetProvider.forceRefreshAll(app) }
        runCatching { com.lunarcalendar.app.ui.widget.TodoWidgetProvider.forceRefreshAll(app) }
        runCatching { GuardService.sync(app) }
        prefs(app).edit().putLong(KEY_WATCHDOG_AT, System.currentTimeMillis()).apply()
        return evaluate(app)
    }

    /** App 回到前台：补做开机检查、评估权限、按节流做一次自愈重排。主线程调用，很快返回。 */
    fun onForeground(context: Context): ReliabilitySnapshot {
        val app = context.applicationContext
        val missedBoot = runCatching { finalizeBootIfNeeded(app) }.getOrDefault(false)
        val snap = runCatching { evaluate(app) }.getOrDefault(ReliabilitySnapshot())
        Watchdog.arm(app)
        val p = prefs(app)
        val now = System.currentTimeMillis()
        val last = p.getLong(KEY_FOREGROUND_HEAL, 0L)
        if (missedBoot || now - last > FOREGROUND_HEAL_INTERVAL_MS) {
            p.edit().putLong(KEY_FOREGROUND_HEAL, now).apply()
            AppWork.run { heal(app, "foreground") }
        }
        return snap
    }

    /**
     * 系统事件（开机、更新时间/时区、精确闹钟权限变化、看门狗）：在后台线程做完整自愈与评估。
     * 持有短时 WakeLock，避免广播返回后设备立刻休眠导致闹钟没排完。
     */
    fun onSystemEvent(context: Context, trigger: String, fromBoot: Boolean = false): ReliabilitySnapshot {
        val app = context.applicationContext
        val wakeLock = runCatching {
            app.getSystemService(PowerManager::class.java)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lunarcalendar:reliability")
                ?.apply { acquire(30_000L) }
        }.getOrNull()
        return try {
            if (fromBoot) runCatching { markBootHandled(app) }
            heal(app, trigger).also { Watchdog.arm(app) }
        } finally {
            runCatching { wakeLock?.release() }
        }
    }

    /** 在后台队列执行 [onSystemEvent]，供 BroadcastReceiver 的 goAsync 流程使用。 */
    fun onSystemEventAsync(
        context: Context,
        trigger: String,
        fromBoot: Boolean = false,
        pending: BroadcastReceiver.PendingResult? = null
    ) {
        val app = context.applicationContext
        AppWork.io.execute {
            try {
                runCatching { onSystemEvent(app, trigger, fromBoot) }
            } finally {
                runCatching { pending?.finish() }
            }
        }
    }

    /** 各问题对应的修复入口。 */
    fun repairIntent(context: Context, kind: ReliabilityIssueKind): Intent {
        val app = context
        val pkg = app.packageName
        val intent = when (kind) {
            ReliabilityIssueKind.NOTIFICATION_OFF,
            ReliabilityIssueKind.REMINDER_BLOCKED ->
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)

            ReliabilityIssueKind.CHANNEL_OFF ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, pkg)
                        .putExtra(Settings.EXTRA_CHANNEL_ID, Notifications.CHANNEL_ID)
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                }

            ReliabilityIssueKind.EXACT_ALARM_OFF ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$pkg"))
                } else {
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))
                }

            ReliabilityIssueKind.BACKGROUND_RESTRICTED ->
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg"))

            ReliabilityIssueKind.AUTOSTART_MISSED -> OemCompat.autostartOrDetailsIntent(app)
        }
        return intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
