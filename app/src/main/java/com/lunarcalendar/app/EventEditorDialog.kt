package com.lunarcalendar.app

import android.app.DatePickerDialog
import android.app.TimePickerDialog
import android.view.ViewGroup
import android.widget.NumberPicker
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import java.time.LocalDate

data class EditorTarget(val event: CalEvent, val isNew: Boolean)

/** 类型按钮文案：阳历生日与农历生日统一显示为「生日」。 */
private fun typeName(isBirthday: Boolean, type: EventType): String = when {
    isBirthday -> "生日"
    type == EventType.ONCE -> "日程"
    else -> "纪念日"
}

/** 名称输入框的提示语：随类型变化，避免新建时三种类型提示一样。 */
private fun titleHint(isBirthday: Boolean, type: EventType): String = when {
    isBirthday -> "名称，例如 妈妈生日"
    type == EventType.ONCE -> "名称，例如 项目会议"
    else -> "名称，例如 结婚纪念日"
}

/** 一次性日程可选的自定义重复规则。 */
private val REPEAT_OPTIONS: List<RepeatRule?> = listOf(
    null,
    RepeatRule(RepeatUnit.DAY, 1),
    RepeatRule(RepeatUnit.DAY, 2),
    RepeatRule(RepeatUnit.DAY, 3),
    RepeatRule(RepeatUnit.WEEK, 1),
    RepeatRule(RepeatUnit.WEEK, 2),
    RepeatRule(RepeatUnit.MONTH, 1),
    RepeatRule(RepeatUnit.MONTH, 3),
)

@Composable
fun EventEditorDialog(
    target: EditorTarget,
    onDismiss: () -> Unit,
    onSave: (CalEvent) -> Unit,
    onDelete: (CalEvent) -> Unit
) {
    val context = LocalContext.current
    val original = target.event

    // 忽略年份的生日以 year=0 存储，打开编辑器时用当前年换算一个可显示的参考日期
    val initialSolar = original.anchorDate() ?: runCatching {
        if (original.type == EventType.YEARLY_LUNAR) {
            val li = LunarUtils.info(LocalDate.now())
            LunarUtils.solarFromLunar(li.lunarYear, original.month, original.day)
        } else {
            // 忽略年份的阳历生日没有年份：2 月 29 日用闰年承载，其余用当前年
            val baseYear = if (original.month == 2 && original.day == 29) 2024 else LocalDate.now().year
            LocalDate.of(
                baseYear,
                original.month.coerceIn(1, 12),
                original.day.coerceIn(1, 31)
            )
        }
    }.getOrNull() ?: LocalDate.now()
    val initialLunar = LunarUtils.info(initialSolar)

    var title by remember(original.id) { mutableStateOf(original.title) }
    // 阳历生日与农历生日在编辑器里合并为「生日」，底层仍复用 YEARLY_SOLAR / YEARLY_LUNAR
    var isBirthday by remember(original.id) {
        mutableStateOf(
            original.type == EventType.YEARLY_SOLAR || original.type == EventType.YEARLY_LUNAR
        )
    }
    var useLunar by remember(original.id) {
        mutableStateOf(original.type == EventType.YEARLY_LUNAR)
    }
    var ignoreYear by remember(original.id) {
        mutableStateOf(original.ignoreYear)
    }
    var selectedType by remember(original.id) {
        mutableStateOf(if (isBirthday) EventType.ONCE else original.type)
    }
    val type: EventType = when {
        isBirthday && useLunar -> EventType.YEARLY_LUNAR
        isBirthday -> EventType.YEARLY_SOLAR
        else -> selectedType
    }
    var date by remember(original.id) { mutableStateOf(initialSolar) }
    var lunarMonth by remember(original.id) {
        mutableIntStateOf(if (original.type == EventType.YEARLY_LUNAR) original.month else initialLunar.lunarMonth)
    }
    var lunarDay by remember(original.id) {
        mutableIntStateOf(if (original.type == EventType.YEARLY_LUNAR) original.day else initialLunar.lunarDay)
    }
    var lunarYear by remember(original.id) {
        mutableIntStateOf(
            if (original.type == EventType.YEARLY_LUNAR && original.year > 0) {
                original.year
            } else {
                initialLunar.lunarYear
            }
        )
    }
    var showLunarPicker by remember(original.id) { mutableStateOf(false) }
    var advances by remember(original.id) { mutableStateOf(original.advanceReminders) }
    var showAdvanceAdder by remember(original.id) { mutableStateOf(false) }
    var timeMinutes by remember(original.id) { mutableIntStateOf(original.timeMinutes) }
    var endEnabled by remember(original.id) {
        mutableStateOf((original.endTimeMinutes ?: 0) > original.timeMinutes)
    }
    var endMinutes by remember(original.id) {
        mutableIntStateOf(
            original.endTimeMinutes?.takeIf { it > original.timeMinutes }
                ?: (original.timeMinutes + 60).coerceAtMost(23 * 60 + 59)
        )
    }
    var note by remember(original.id) { mutableStateOf(original.note) }
    var enabled by remember(original.id) { mutableStateOf(original.enabled) }
    var typeMenu by remember(original.id) { mutableStateOf(false) }
    // color: null = 跟随主题；否则是 EventColors.PRESETS 的 ARGB
    var color by remember(original.id) { mutableStateOf(original.color) }
    var repeatRule by remember(original.id) { mutableStateOf(original.repeat) }
    var repeatMenu by remember(original.id) { mutableStateOf(false) }

    val pendingEnd: Int? = if (type == EventType.ONCE && endEnabled && endMinutes > timeMinutes) {
        endMinutes
    } else {
        null
    }
    val pendingIgnoreYear = isBirthday && ignoreYear
    val pending = original.copy(
        title = title.trim(),
        type = type,
        year = if (pendingIgnoreYear) 0 else if (type == EventType.YEARLY_LUNAR) lunarYear else date.year,
        month = if (type == EventType.YEARLY_LUNAR) lunarMonth else date.monthValue,
        day = if (type == EventType.YEARLY_LUNAR) lunarDay else date.dayOfMonth,
        timeMinutes = timeMinutes,
        note = note.trim(),
        enabled = enabled,
        color = color,
        advanceReminders = advances,
        repeat = if (type == EventType.ONCE) repeatRule else null,
        endTimeMinutes = pendingEnd,
        ignoreYear = pendingIgnoreYear
    )

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (target.isNew) "新建提醒" else "编辑提醒") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it.take(MAX_TEXT_LENGTH) },
                    label = { Text(titleHint(isBirthday, type)) },
                    supportingText = { Text("${title.length}/$MAX_TEXT_LENGTH") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Box {
                    OutlinedButton(
                        onClick = { typeMenu = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = typeName(isBirthday, type),
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Start
                        )
                        Icon(Icons.Filled.ArrowDropDown, contentDescription = "选择类型")
                    }
                    DropdownMenu(
                        expanded = typeMenu,
                        onDismissRequest = { typeMenu = false }
                    ) {
                        listOf(
                            EventType.ONCE to "日程",
                            EventType.YEARLY_SOLAR to "生日",
                            EventType.ANNIVERSARY to "纪念日"
                        ).forEach { (candidate, label) ->
                            val checked = (candidate == EventType.YEARLY_SOLAR && isBirthday) ||
                                (!isBirthday && selectedType == candidate)
                            DropdownMenuItem(
                                text = { Text(label) },
                                trailingIcon = {
                                    if (checked) {
                                        Icon(Icons.Filled.Check, contentDescription = null)
                                    }
                                },
                                onClick = {
                                    when (candidate) {
                                        EventType.YEARLY_SOLAR -> {
                                            if (!isBirthday) {
                                                val li = LunarUtils.info(date)
                                                lunarYear = li.lunarYear
                                                lunarMonth = li.lunarMonth
                                                lunarDay = li.lunarDay
                                            }
                                            isBirthday = true
                                            repeatRule = null
                                        }
                                        else -> {
                                            isBirthday = false
                                            ignoreYear = false
                                            selectedType = candidate
                                            if (useLunar) {
                                                LunarUtils.solarFromLunar(
                                                    lunarYear, lunarMonth, lunarDay
                                                )?.let { date = it }
                                            }
                                            if (date.year < 1900) {
                                                date = date.withYear(LocalDate.now().year)
                                            }
                                            if (candidate != EventType.ONCE) repeatRule = null
                                        }
                                    }
                                    typeMenu = false
                                }
                            )
                        }
                    }
                }
                Text(
                    text = when {
                        isBirthday -> "每年这一天提醒；可忽略年份或切换农历（忽略年份不计算岁数）"
                        type == EventType.ONCE -> "只在这个日期提醒一次"
                        else -> "每年同一天提醒；桌面组件显示“已经 X 天”"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    // 固定两行高度，切换类型时下方内容不会上下跳动
                    minLines = 2,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )

                if (isBirthday) {
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "忽略年份",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(checked = ignoreYear, onCheckedChange = { ignoreYear = it })
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = "农历",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Switch(
                                checked = useLunar,
                                onCheckedChange = { checked ->
                                    if (checked != useLunar) {
                                        if (checked) {
                                            val li = LunarUtils.info(date)
                                            lunarYear = li.lunarYear
                                            lunarMonth = li.lunarMonth
                                            lunarDay = li.lunarDay
                                        } else {
                                            val baseYear = if (ignoreYear) {
                                                LunarUtils.info(date).lunarYear
                                            } else {
                                                lunarYear
                                            }
                                            LunarUtils.solarFromLunar(
                                                baseYear, lunarMonth, lunarDay
                                            )?.let { date = it }
                                        }
                                        useLunar = checked
                                    }
                                }
                            )
                        }
                        Text(
                            text = if (ignoreYear) {
                                "不记录出生年份，提醒时不计算岁数"
                            } else {
                                "记录出生年份，提醒时显示岁数"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (type == EventType.YEARLY_LUNAR) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "日期",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.width(52.dp)
                        )
                        OutlinedButton(onClick = { showLunarPicker = true }) {
                            Text(
                                (if (ignoreYear) "" else "农历 $lunarYear 年") +
                                    "${LunarUtils.monthLabelOf(lunarMonth)}${LunarUtils.dayNameOf(lunarDay)}"
                            )
                        }
                    }
                    if (showLunarPicker) {
                        LunarDatePickerDialog(
                            initialYear = lunarYear,
                            initialMonth = lunarMonth,
                            initialDay = lunarDay,
                            showYear = !ignoreYear,
                            onDismiss = { showLunarPicker = false },
                            onConfirm = { y, m, d ->
                                lunarYear = y
                                lunarMonth = m
                                lunarDay = d
                                showLunarPicker = false
                            }
                        )
                    }
                } else {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "日期",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.width(52.dp)
                        )
                        OutlinedButton(onClick = {
                            DatePickerDialog(
                                context,
                                { _, year, month, day ->
                                    date = LocalDate.of(year, month + 1, day)
                                    lunarYear = LunarUtils.info(date).lunarYear
                                },
                                date.year,
                                date.monthValue - 1,
                                date.dayOfMonth
                            ).show()
                        }) {
                            Text(
                                if (ignoreYear) {
                                    "${date.monthValue}月${date.dayOfMonth}日"
                                } else {
                                    "${date.year}年${date.monthValue}月${date.dayOfMonth}日"
                                }
                            )
                        }
                    }
                }

                if (type == EventType.ONCE) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "重复",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.width(52.dp)
                        )
                        Box(Modifier.weight(1f)) {
                            OutlinedButton(
                                onClick = { repeatMenu = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(
                                    text = repeatRule?.text ?: "不重复",
                                    modifier = Modifier.weight(1f),
                                    textAlign = TextAlign.Start
                                )
                                Icon(Icons.Filled.ArrowDropDown, contentDescription = "选择重复规则")
                            }
                            DropdownMenu(
                                expanded = repeatMenu,
                                onDismissRequest = { repeatMenu = false }
                            ) {
                                REPEAT_OPTIONS.forEach { candidate ->
                                    DropdownMenuItem(
                                        text = { Text(candidate?.text ?: "不重复") },
                                        trailingIcon = {
                                            if (repeatRule == candidate) {
                                                Icon(Icons.Filled.Check, contentDescription = null)
                                            }
                                        },
                                        onClick = {
                                            repeatRule = candidate
                                            repeatMenu = false
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "时间",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.width(52.dp)
                    )
                    OutlinedButton(onClick = {
                        TimePickerDialog(
                            context,
                            { _, hour, minute ->
                                val picked = hour * 60 + minute
                                timeMinutes = picked
                                // 开始时间晚于结束时间时自动把结束时间顺延 1 小时
                                if (endMinutes <= picked) {
                                    endMinutes = (picked + 60).coerceAtMost(23 * 60 + 59)
                                }
                            },
                            timeMinutes / 60,
                            timeMinutes % 60,
                            true
                        ).show()
                    }) {
                        Text(formatMinutes(timeMinutes))
                    }
                }

                if (type == EventType.ONCE) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "结束时间",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.width(52.dp)
                        )
                        Switch(
                            checked = endEnabled,
                            onCheckedChange = { checked ->
                                endEnabled = checked
                                if (checked && endMinutes <= timeMinutes) {
                                    endMinutes = (timeMinutes + 60).coerceAtMost(23 * 60 + 59)
                                }
                            }
                        )
                        if (endEnabled) {
                            Spacer(Modifier.width(8.dp))
                            OutlinedButton(onClick = {
                                TimePickerDialog(
                                    context,
                                    { _, hour, minute ->
                                        endMinutes = (hour * 60 + minute)
                                            .coerceAtLeast(timeMinutes + 15)
                                            .coerceAtMost(23 * 60 + 59)
                                    },
                                    endMinutes / 60,
                                    endMinutes % 60,
                                    true
                                ).show()
                            }) {
                                Text(formatMinutes(endMinutes))
                            }
                            Spacer(Modifier.width(8.dp))
                            val duration = (endMinutes - timeMinutes).coerceAtLeast(0)
                            Text(
                                text = if (duration >= 60) {
                                    val h = duration / 60
                                    val m = duration % 60
                                    if (m > 0) "${h}小时${m}分" else "${h}小时"
                                } else {
                                    "${duration}分钟"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }

                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "提前提醒",
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = { showAdvanceAdder = true },
                            enabled = advances.size < 7
                        ) {
                            Text("＋ 添加")
                        }
                    }
                    if (advances.isEmpty()) {
                        Text(
                            text = "可添加事件前 1~7 天（最多一周）的指定时间提醒",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    advances.sortedBy { it.daysBefore }.forEach { item ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "${item.daysBefore} 天前",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedButton(onClick = {
                                TimePickerDialog(
                                    context,
                                    { _, hour, minute ->
                                        advances = advances.map {
                                            if (it.daysBefore == item.daysBefore) {
                                                it.copy(timeMinutes = hour * 60 + minute)
                                            } else {
                                                it
                                            }
                                        }
                                    },
                                    item.timeMinutes / 60,
                                    item.timeMinutes % 60,
                                    true
                                ).show()
                            }) {
                                Text(item.timeText)
                            }
                            IconButton(onClick = {
                                advances = advances.filterNot { it.daysBefore == item.daysBefore }
                            }) {
                                Icon(
                                    Icons.Filled.Delete,
                                    contentDescription = "删除提前提醒",
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                if (showAdvanceAdder) {
                    AddAdvanceDialog(
                        existingDays = advances.map { it.daysBefore }.toSet(),
                        defaultTime = timeMinutes,
                        onDismiss = { showAdvanceAdder = false },
                        onConfirm = { days, minutes ->
                            advances = (advances.filterNot { it.daysBefore == days } +
                                AdvanceReminder(days, minutes)).sortedBy { it.daysBefore }
                            showAdvanceAdder = false
                        }
                    )
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "颜色",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.width(52.dp)
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        // 「跟随主题」选项
                        val isDefault = color == null
                        Box(
                            Modifier
                                .size(26.dp)
                                .clip(CircleShape)
                                .background(MaterialTheme.colorScheme.primary)
                                .then(
                                    if (isDefault) Modifier.border(
                                        2.dp,
                                        MaterialTheme.colorScheme.onSurface,
                                        CircleShape
                                    ) else Modifier
                                )
                                .clickable { color = null },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "原",
                                fontSize = 9.sp,
                                color = MaterialTheme.colorScheme.onPrimary
                            )
                        }
                        EventColors.PRESETS.forEachIndexed { index, preset ->
                            val selected = color == preset
                            Box(
                                Modifier
                                    .size(26.dp)
                                    .clip(CircleShape)
                                    .background(ComposeColor(preset))
                                    .then(
                                        if (selected) Modifier.border(
                                            2.dp,
                                            MaterialTheme.colorScheme.onSurface,
                                            CircleShape
                                        ) else Modifier
                                    )
                                    .clickable { color = preset },
                                contentAlignment = Alignment.Center
                            ) {
                                if (selected) {
                                    Icon(
                                        Icons.Filled.Check,
                                        contentDescription = EventColors.LABELS[index],
                                        tint = ComposeColor(0xFFFFFFFF.toInt()),
                                        modifier = Modifier.size(14.dp)
                                    )
                                }
                            }
                        }
                    }
                }

                OutlinedTextField(
                    value = note,
                    onValueChange = { note = it.take(MAX_TEXT_LENGTH) },
                    label = { Text("备注（可选）") },
                    supportingText = { Text("${note.length}/$MAX_TEXT_LENGTH") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "启用提醒",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }

                Spacer(Modifier.height(2.dp))
            }
        },
        confirmButton = {
            TextButton(
                onClick = { onSave(pending) },
                enabled = title.isNotBlank()
            ) {
                Text("保存")
            }
        },
        dismissButton = {
            Row {
                if (!target.isNew) {
                    TextButton(onClick = { onDelete(original) }) {
                        Text("删除", color = MaterialTheme.colorScheme.error)
                    }
                }
                TextButton(onClick = onDismiss) {
                    Text("取消")
                }
            }
        }
    )
}

/**
 * 添加提前提醒：选择提前 1~7 天，以及当天的提醒时刻。
 */
@Composable
private fun AddAdvanceDialog(
    existingDays: Set<Int>,
    defaultTime: Int,
    onDismiss: () -> Unit,
    onConfirm: (days: Int, minutes: Int) -> Unit
) {
    val context = LocalContext.current
    val firstFree = (1..7).firstOrNull { it !in existingDays } ?: 1
    val dayLabels = remember { (1..7).map { "$it 天前" }.toTypedArray() }
    var days by remember { mutableIntStateOf(firstFree) }
    var minutes by remember { mutableIntStateOf(defaultTime) }
    val duplicate = days in existingDays

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("添加提前提醒") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "提前天数",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                AndroidView(
                    factory = { ctx ->
                        NumberPicker(ctx).apply {
                            minValue = 0
                            maxValue = dayLabels.size - 1
                            displayedValues = dayLabels
                            value = firstFree - 1
                            wrapSelectorWheel = false
                            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                            setOnValueChangedListener { _, _, newVal -> days = newVal + 1 }
                        }
                    },
                    update = { it.value = days - 1 },
                    modifier = Modifier.fillMaxWidth()
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "提醒时间",
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedButton(onClick = {
                        TimePickerDialog(
                            context,
                            { _, hour, minute -> minutes = hour * 60 + minute },
                            minutes / 60,
                            minutes % 60,
                            true
                        ).show()
                    }) {
                        Text("%02d:%02d".format(minutes / 60, minutes % 60))
                    }
                }
                if (duplicate) {
                    Text(
                        text = "该天数已有提醒，添加后将替换",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(days, minutes) }) { Text("添加") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

private const val LUNAR_YEAR_MIN = 1900
private const val LUNAR_YEAR_MAX = 2100

/**
 * 解析紧凑农历日期：
 * - [withYear] 为 true：8 位 YYYYMMDD，例如 "19971121" -> 1997年冬月廿一；按该年实际月天数校验。
 * - [withYear] 为 false（忽略年份的生日）：仅 4 位 MMDD，例如 "1123" -> 冬月廿三（年份返回 0）。
 * 只接受平月（01..12）；不带年份时无法判断当年大小月，按 1..30 校验。
 */
internal fun parseLunarCompactDate(input: String, withYear: Boolean = true): Triple<Int, Int, Int>? {
    if (input.isEmpty() || !input.all { it.isDigit() }) return null
    if (!withYear) {
        if (input.length != 4) return null
        val month = input.substring(0, 2).toInt()
        val day = input.substring(2, 4).toInt()
        if (month !in 1..12 || day !in 1..30) return null
        return Triple(0, month, day)
    }
    if (input.length != 8) return null
    val year = input.substring(0, 4).toInt()
    val month = input.substring(4, 6).toInt()
    val day = input.substring(6, 8).toInt()
    if (year !in LUNAR_YEAR_MIN..LUNAR_YEAR_MAX || month !in 1..12 || day !in 1..30) return null
    val solar = LunarUtils.solarFromLunar(year, month, day) ?: return null
    val info = LunarUtils.info(solar)
    return if (info.lunarYear == year && info.lunarMonth == month && info.lunarDay == day) {
        Triple(year, month, day)
    } else {
        null
    }
}

/**
 * 农历日期选择对话框：依次选择年、月份（正月~腊月，含闰正月~闰腊月）、日期（初一~三十）。
 * 月份值为负数表示闰月，与 [CalEvent] 存储约定一致。
 * [showYear] 为 false（忽略年份的生日）时隐藏年份滚轮，只选月和日。
 */
@Composable
private fun LunarDatePickerDialog(
    initialYear: Int,
    initialMonth: Int,
    initialDay: Int,
    showYear: Boolean = true,
    onDismiss: () -> Unit,
    onConfirm: (year: Int, month: Int, day: Int) -> Unit
) {
    // 前 12 项为平月（1..12），后 12 项为闰月（-1..-12）
    val monthEntries = remember { (1..12).toList() + (1..12).map { -it } }
    val monthLabels = remember { monthEntries.map { LunarUtils.monthLabelOf(it) }.toTypedArray() }
    val dayLabels = remember { (1..30).map { LunarUtils.dayNameOf(it) }.toTypedArray() }

    val initialMonthIndex = monthEntries.indexOf(initialMonth).let { if (it < 0) 0 else it }
    var year by remember { mutableIntStateOf(initialYear.coerceIn(LUNAR_YEAR_MIN, LUNAR_YEAR_MAX)) }
    var monthIndex by remember { mutableIntStateOf(initialMonthIndex) }
    var dayIndex by remember { mutableIntStateOf((initialDay - 1).coerceIn(0, 29)) }
    var compactInput by remember { mutableStateOf("") }
    val compactDigits = if (showYear) 8 else 4
    val parsed = parseLunarCompactDate(compactInput, withYear = showYear)
    LaunchedEffect(parsed) {
        if (parsed != null) {
            if (showYear) year = parsed.first
            monthIndex = monthEntries.indexOf(parsed.second).coerceAtLeast(0)
            dayIndex = parsed.third - 1
        }
    }
    val sideWeight = if (showYear) 1f else 1.5f

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("选择农历日期") },
        text = {
            Column(Modifier.fillMaxWidth()) {
                OutlinedTextField(
                    value = compactInput,
                    onValueChange = { compactInput = it.filter { c -> c in '0'..'9' }.take(compactDigits) },
                    label = { Text(if (showYear) "手动输入农历日期" else "手动输入农历月日") },
                    placeholder = { Text(if (showYear) "如 19971121" else "如 1123") },
                    supportingText = {
                        Text(
                            when {
                                compactInput.isEmpty() ->
                                    if (showYear) {
                                        "8 位数字：年年年年月月日日，如 19971121 → 1997年冬月廿一"
                                    } else {
                                        "4 位数字：月月日日，如 1123 → 冬月廿三"
                                    }
                                parsed != null ->
                                    if (showYear) {
                                        "已识别：${parsed.first}年" +
                                            "${LunarUtils.monthLabelOf(parsed.second)}${LunarUtils.dayNameOf(parsed.third)}"
                                    } else {
                                        "已识别：${LunarUtils.monthLabelOf(parsed.second)}${LunarUtils.dayNameOf(parsed.third)}"
                                    }
                                compactInput.length < compactDigits ->
                                    "还需 ${compactDigits - compactInput.length} 位"
                                else ->
                                    if (showYear) "无效日期，请检查年份与农历月日"
                                    else "无效日期，请检查农历月日"
                            }
                        )
                    },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(Modifier.height(4.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (showYear) {
                        AndroidView(
                            factory = { ctx ->
                                NumberPicker(ctx).apply {
                                    minValue = LUNAR_YEAR_MIN
                                    maxValue = LUNAR_YEAR_MAX
                                    value = initialYear.coerceIn(LUNAR_YEAR_MIN, LUNAR_YEAR_MAX)
                                    wrapSelectorWheel = false
                                    descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                                    setOnValueChangedListener { _, _, newVal -> year = newVal }
                                }
                            },
                            update = { it.value = year },
                            modifier = Modifier.weight(1.3f)
                        )
                    }
                    AndroidView(
                        factory = { ctx ->
                            NumberPicker(ctx).apply {
                                minValue = 0
                                maxValue = monthLabels.size - 1
                                displayedValues = monthLabels
                                value = initialMonthIndex
                                wrapSelectorWheel = false
                                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                                setOnValueChangedListener { _, _, newVal -> monthIndex = newVal }
                            }
                        },
                        update = { it.value = monthIndex },
                        modifier = Modifier.weight(sideWeight)
                    )
                    AndroidView(
                        factory = { ctx ->
                            NumberPicker(ctx).apply {
                                minValue = 0
                                maxValue = dayLabels.size - 1
                                displayedValues = dayLabels
                                value = (initialDay - 1).coerceIn(0, 29)
                                wrapSelectorWheel = false
                                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                                setOnValueChangedListener { _, _, newVal -> dayIndex = newVal }
                            }
                        },
                        update = { it.value = dayIndex },
                        modifier = Modifier.weight(sideWeight)
                    )
                }
            }
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(year, monthEntries[monthIndex], dayIndex + 1) }) {
                Text("确定")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
