package com.lunarcalendar.app

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * 国产 ROM 的「自启动 / 后台运行 / 电池」设置入口。
 *
 * 这些页面不是 Android 公开 API，只能按厂商尝试常见 Component，解析失败就退回应用详情页，
 * 全部包在 runCatching 里，调用方不需要再处理异常。
 */
object OemCompat {

    data class Oem(
        /** 展示给用户的厂商名，例如「小米 / Redmi」。 */
        val label: String,
        /** 自启动管理页候选 Component（按优先级尝试）。 */
        val autostartTargets: List<ComponentName>,
        /** 针对该厂商的设置建议。 */
        val tips: String
    ) {
        val isKnown get() = label != "Android"
    }

    private fun target(pkg: String, cls: String) = ComponentName(pkg, cls)

    private val XIAOMI = Oem(
        label = "小米 / Redmi",
        autostartTargets = listOf(
            target("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity"),
            target("com.miui.securitycenter", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity")
        ),
        tips = "设置 → 应用设置 → 应用管理 → 拾光：开启「自启动」，省电策略选「无限制」，并在多任务里长按卡片加锁。"
    )

    private val HUAWEI = Oem(
        label = "华为 / 荣耀（EMUI / HarmonyOS）",
        autostartTargets = listOf(
            target("com.huawei.systemmanager", "com.huawei.systemmanager.startupmgr.ui.StartupNormalAppListActivity"),
            target("com.huawei.systemmanager", "com.huawei.systemmanager.optimize.process.ProtectActivity"),
            target("com.honor.systemmanager", "com.honor.systemmanager.startupmgr.ui.StartupNormalAppListActivity")
        ),
        tips = "设置 → 应用 → 应用启动管理 → 拾光：关闭「自动管理」，打开「允许自启动」「允许后台活动」。"
    )

    private val OPPO = Oem(
        label = "OPPO / 一加 / realme（ColorOS）",
        autostartTargets = listOf(
            target("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            target("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            target("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            target("com.oppo.safe", "com.oppo.safe.permission.startup.StartupAppListActivity")
        ),
        tips = "设置 → 应用 → 应用管理 → 拾光：打开「允许自动启动」与「允许后台活动」，并在多任务卡片里锁定。"
    )

    private val VIVO = Oem(
        label = "vivo / iQOO（OriginOS）",
        autostartTargets = listOf(
            target("com.iqoo.secure", "com.iqoo.secure.safeguard.PurviewTabActivity"),
            target("com.vivo.permissionmanager", "com.vivo.permissionmanager.activity.BgupActivity"),
            target("com.iqoo.secure", "com.iqoo.secure.ui.phoneoptimize.AddWhiteListActivity")
        ),
        tips = "设置 → 应用与权限 → 权限管理 → 拾光：开启「自启动」；电池 → 后台耗电管理 → 允许后台高耗电。"
    )

    private val MEIZU = Oem(
        label = "魅族（Flyme）",
        autostartTargets = listOf(
            target("com.meizu.safe", "com.meizu.safe.security.SmartManagerActivity"),
            target("com.meizu.safe", "com.meizu.safe.permission.SmartPMainActivity")
        ),
        tips = "手机管家 → 权限管理 → 自启动管理：允许拾光自启动；电池管理里关闭「待机耗电管理」。"
    )

    private val SAMSUNG = Oem(
        label = "三星（One UI）",
        autostartTargets = listOf(
            target("com.samsung.android.lool", "com.samsung.android.lool.activity.BatteryActivity"),
            target("com.samsung.android.sm_cn", "com.samsung.android.sm.ui.battery.BatteryActivity")
        ),
        tips = "设置 → 电池 → 后台使用限制：把拾光移出「休眠应用」，并关闭「自动停用未使用的应用」。"
    )

    private val OTHER = Oem(
        label = "Android",
        autostartTargets = emptyList(),
        tips = "在系统设置中允许拾光自启动、后台运行，并把电池策略设为「不限制」。"
    )

    /** 按 Build 字段识别厂商；不依赖任何权限。 */
    fun current(): Oem {
        val brand = (Build.BRAND + " " + Build.MANUFACTURER).lowercase()
        return when {
            "xiaomi" in brand || "redmi" in brand || "poco" in brand || "miui" in brand -> XIAOMI
            "huawei" in brand || "honor" in brand || "harmony" in brand -> HUAWEI
            "oppo" in brand || "oneplus" in brand || "realme" in brand || "oplus" in brand -> OPPO
            "vivo" in brand || "iqoo" in brand -> VIVO
            "meizu" in brand -> MEIZU
            "samsung" in brand -> SAMSUNG
            else -> OTHER
        }
    }

    /** 应用详情页，始终可用，作为所有入口的兜底。 */
    fun appDetailsIntent(context: Context): Intent =
        Intent(
            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
            Uri.parse("package:${context.packageName}")
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

    /** 解析厂商自启动页；当前机型没有对应页面时返回 null。 */
    fun autostartIntent(context: Context): Intent? {
        val pm = context.packageManager
        for (component in current().autostartTargets) {
            val intent = Intent().setComponent(component).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            val resolvable = runCatching { pm.resolveActivity(intent, 0) != null }.getOrDefault(false)
            if (resolvable) return intent
        }
        return null
    }

    /** 自启动页或应用详情页，保证一定有页面可跳。 */
    fun autostartOrDetailsIntent(context: Context): Intent =
        autostartIntent(context) ?: appDetailsIntent(context)

    /**
     * 打开厂商的自启动管理页；找不到对应页面时退回应用详情页。
     * @return 实际跳转到的页面是否为厂商自启动页。
     */
    fun openAutostart(context: Context): Boolean {
        val autostart = autostartIntent(context)
        if (autostart != null && runCatching { context.startActivity(autostart) }.isSuccess) return true
        runCatching { context.startActivity(appDetailsIntent(context)) }
        return false
    }
}
