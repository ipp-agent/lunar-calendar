# 日历提醒可靠性调研：同类产品与系统自带日历

> 调研目的：为「拾光」的 4 项优化（后台留存与权限丢失感知、开机自启动、系统日历式体验、流畅度）提供参考。
> 调研方式：公开资料 + 安装包/源码层面的机制分析。结论按「平台约束 → 第三方 App → 系统日历 → 本项目的取舍」组织。

## 1. 平台前提：Android 到底允许什么

纯本地提醒类 App 的可靠性边界由系统决定，先明确几条硬约束：

| 机制 | 行为 | 对提醒类 App 的含义 |
| --- | --- | --- |
| `AlarmManager.setExactAndAllowWhileIdle` | Doze 下仍可触发，但每个 App 每 9 分钟约 1 次 | 单次提醒够用；`setRepeating` 不准且不省电，必须**每次触发后重排下一次** |
| `USE_EXACT_ALARM` | Android 13+ 安装即授予，仅限闹钟/日历类 | 本 App 声明后在设置里「精确闹钟」默认开启 |
| WorkManager / JobScheduler | Doze 下延迟、最早 15 分钟窗口 | **不能**用于准点提醒，只适合看门狗/清理类任务 |
| 强行停止（force-stop） | 清除所有 Alarm、PendingIntent，并让 BOOT 广播不再送达，直到用户手动打开 App | 任何纯本地方案都无法绕过，只能告知用户 |
| Android 12+ 后台启动前台服务 | 默认禁止，但 `BOOT_COMPLETED`、`MY_PACKAGE_REPLACED`、`TIMEZONE_CHANGED` 等广播属于豁免场景 | 可在开机广播里拉起前台守护服务 |
| Android 15（targetSdk 35） | 对从 `BOOT_COMPLETED` 启动前台服务增加类型限制，`dataSync` 等被禁止 | 使用 `specialUse` 类型相对稳妥，但仍需 `runCatching` 静默降级 |
| 权限丢失（通知被关 / 精确闹钟被收回） | 系统只发一次 `ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED` 给已声明权限的 App | 必须监听该广播 + 每次回前台自检，否则用户以为「设了提醒」其实不会响 |

## 2. 第三方日历 / 提醒 App 的做法

### 2.1 Fossify Calendar / Etar（开源，AOSP 日历血统）

- 完全复用 AOSP 的 CalendarProvider 体系：提醒存在 `CalendarAlerts` 表，由 `CalendarAlarmManager` 逐条调度，触发后再排下一条。
- 自身只负责「把数据写进 Provider」，闹钟调度交给系统日历 Provider 进程。好处是即使 App 进程被杀，Provider 仍会发广播。
- **借鉴点**：不需要数据库，但「每次触发后重排下一次 + 独立重排入口 + 接收 BOOT」这一套调度模型可以直接照搬；本项目 `ReminderScheduler` + `RescheduleReceiver` 就是它的简化离线版。

### 2.2 aCalendar

- 设置里内置 **Alarm System** 页面，明确区分「闹钟型提醒 / 通知型提醒」；闹钟型使用 `setAlarmClock`，系统会把下一个闹钟时间显示在状态栏/锁屏，并给予最强的后台豁免。
- 提供 **Test / Debug** 入口：一键测试通知、查看提醒是否被系统拦截、重新安排全部提醒。
- 引导页针对小米、华为、三星、OPPO、vivo 给出逐项的自启动/电池设置截图。
- **借鉴点**：自检 + 测试通知 + 一键重排 + OEM 引导四件套，是本地提醒类 App 的事实标准。本项目在「设置 → 可靠性」中落地了这四项。

### 2.3 Business Calendar 2

- 可选**常驻状态栏通知**（ongoing notification）显示下一条提醒，既是提醒也是「我还活着」的信号；通知被清理说明进程/权限出了问题。
- 与 Google Calendar / Exchange 双向同步，提醒的最终触发仍走本地 AlarmManager。
- **借鉴点**：常驻通知 + 显示「下一条提醒时间」能显著降低被系统杀后台的概率，也让用户一眼确认状态。本项目做成**可选**（默认关闭）的 `GuardService` 前台守护，避免强制常驻耗电争议。

### 2.4 滴答清单（TickTick）

- 提供「闹钟模式」（`setAlarmClock` 语义，响铃 + 全屏/横幅），并在设置中集中管理：自启动、省电白名单、锁屏显示、通知权限。
- 有独立的「提醒未响 / 权限失效」提示页，用红色横幅引导修复。
- **借鉴点**：把「权限掉了」做成 App 内可见的待办事项（banner + 去修复按钮），而不是等用户错过提醒后才发现；本项目 `ReliabilityBanner` + `ReliabilityMonitor.repairIntent` 按此设计。

### 2.5 中华万年历等国产日历

- 早期依赖「多进程互相拉起 + 常驻服务 + 各种厂商白名单」。
- Android 8+ 后多进程保活基本失效，现在仍以「前台服务 + 引导用户加白 + 通知常驻」为主，部分退出后台后只保留闹钟型提醒。
- **借鉴点**：不要尝试用空进程互拉等灰色保活手段（耗电、会被厂商重点清理），把力气花在**权限自检 + OEM 引导 + 看门狗自愈**上。

### 2.6 Google Calendar

- 自绘月/周/日/日程/待办多视图；周/日视图是 24 小时时间轴，多列并排显示重叠事件，当前时间红线，点空白按 30 分钟刻度新建。
- 月视图格子里直接显示彩色事件条（标题），超出折叠为「+N」。
- 提醒使用本地 Alarm + Firebase 推送双通道；本 App 不接网络，只取本地交互范式。
- **借鉴点**：第 3 项优化的主要参照。

## 3. 系统自带日历（AOSP 与国产 ROM）

### 3.1 AOSP Calendar（`packages/apps/Calendar`）

- **数据**：`CalendarProvider` 的 `Events` / `Instances` / `CalendarAlerts` 表；提醒（`Reminders`）挂在事件上，由 Provider 展开为具体时间点的 Alerts。
- **调度**：`CalendarAlarmManager` 维护 `nextAlarmTime`，`scheduleNextAlarmLocked()` 每次只注册**最近的一条**闹钟；`CalendarReceiver` 收到闹钟后发 `ACTION_EVENTS` 广播并**再次调度下一条**。收到 `BOOT_COMPLETED` 时重新计算全部提醒。
- **Provider 常驻**：CalendarProvider 是独立进程，不容易被回收；系统日历 App 本身不需要常驻服务。
- **参考代码路径**（AOSP）：
  - `frameworks/base/../providers/CalendarProvider/src/com/android/providers/calendar/CalendarAlarmManager.java`
  - `packages/apps/Calendar/.../CalendarReceiver.java`
- **借鉴点**：本项目无 Provider，把「逐次重排」放在 `ReminderScheduler` 中实现；`RescheduleReceiver` 对应其 BOOT 处理，另外接入了时区/时间变化、包更新、精确闹钟权限变化等系统广播。

### 3.2 国产 ROM 自带日历（MIUI/HyperOS、ColorOS、OriginOS、HarmonyOS、One UI）

- 多为系统预装 + 系统签名，提醒组件在系统层面运行，**天然不受厂商后台限制**，这是第三方 App 无法复制的优势。
- 厂商在系统日历里集成「重要日程强提醒」：响铃、全屏、锁屏显示、甚至关机/重启后仍保留（由系统服务而非 App 负责）。
- 对第三方 App 的管控集中在：自启动开关、后台高耗电、省电策略、通知渠道（部分 ROM 默认关通知）、关联启动。HyperOS/ColorOS 还会在长时间后台后清理非白名单应用。
- 厂商的「自启动」设置页 Activity 不公开且版本间变动大，只能按机型维护候选 Component 并兜底跳到应用详情页。本项目的 `OemCompat` 即按此思路实现。

## 4. 本项目的落地映射

| 优化项 | 落地实现 | 对应调研来源 |
| --- | --- | --- |
| 权限丢失及时发现 | `ReliabilityMonitor` 快照（通知权限、提醒渠道、精确闹钟、电池白名单、后台限制、自启动疑似失效）；状态由好变坏即时发独立渠道告警；回前台/每 3 小时看门狗自检；App 顶部横幅 + 「去修复」直达对应系统页 | aCalendar 自检、滴答清单红色提示 |
| 后台留存 | 所有排期/备份/组件刷新移出主线程到单线程 `AppWork.io`；系统事件用 `goAsync()` + 短时 `WakeLock` 完成重排；可选 `GuardService` 前台守护（`specialUse`，常驻低优先级通知显示下一条提醒）；看门狗 3 小时自愈、前台恢复 5 分钟节流 | Business Calendar 常驻通知、aCalendar 重排 |
| 开机自启动 | 接收 `BOOT_COMPLETED` / `QUICKBOOT_POWERON` 等，用 `Settings.Global.BOOT_COUNT` 对比上次处理值，探测到「本次开机广播没送到」就在设置页提示用户去开自启动；`OemCompat` 按厂商尝试直达自启动页 | 国产 ROM 自启动开关 |
| 系统日历式体验 | 月/周/日/年视图重构：月格显示事件色条标题 + 「+N」；周/日 24h 时间轴、重叠事件并排、当前时间红线、点空白按 30 分钟新建；事件支持结束时间与时长；日详情可切换 | Google Calendar、AOSP Calendar |
| 流畅度 | `EventIndex` 按年缓存日期→事件；`LunarUtils` 太阳历/农历年缓存、`specialNote` 惰性计算；Pager `beyondViewportPageCount = 1`；点击响应只切状态 | AOSP Provider 预计算 Instances 的思路 |

## 5. 已知取舍与限制

- **force-stop 无解**：用户手动强行停止后，所有闹钟和开机广播都会失效，重新打开 App 才会恢复（`ReliabilityMonitor.onForeground` 会自动全量重排）。
- **Android 15 前台服务限制**：`GuardService.start()` 用 `runCatching` 包裹，系统拒绝从 `BOOT_COMPLETED` 启动时静默降级为普通闹钟 + 看门狗模式，不影响提醒本身。
- **常驻守护默认关闭**：是否开启由用户在「设置 → 后台守护」自行决定，通知栏会常驻显示「下一条提醒」。
- **OEM 自启动页**：Component 匹配失败时退回应用详情页，仍无法直达时提示用户按厂商路径手动开启。
