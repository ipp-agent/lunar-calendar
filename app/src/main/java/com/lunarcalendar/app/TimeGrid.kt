package com.lunarcalendar.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.LocalDate
import java.time.LocalTime
import androidx.compose.ui.graphics.Color as ComposeColor

/**
 * 系统日历风格的时间轴：左侧小时刻度 + 若干天列（周视图 7 列 / 日视图 1 列）。
 *
 * - 事件按开始时间与时长定位，重叠时并排显示；
 * - 今天所在列绘制当前时间红线（每 30 秒刷新）；
 * - 点击空白处按 30 分钟刻度新建日程，点击事件块查看详情。
 */
@Composable
fun TimeGrid(
    dates: List<LocalDate>,
    selected: LocalDate,
    today: LocalDate,
    eventIndex: EventIndex,
    onSelect: (LocalDate) -> Unit,
    onOpenEvent: (CalEvent) -> Unit,
    onCreateAt: (LocalDate, Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 480.dp,
    hourHeight: Dp = 56.dp
) {
    if (dates.isEmpty()) return
    val scheme = MaterialTheme.colorScheme
    val primary = scheme.primary
    val onSurfaceVariant = scheme.onSurfaceVariant
    val lineColor = scheme.outlineVariant.copy(alpha = 0.55f)
    val halfLineColor = scheme.outlineVariant.copy(alpha = 0.28f)
    val density = LocalDensity.current
    val hourHeightPx = with(density) { hourHeight.toPx() }
    val scrollState = rememberScrollState(
        initial = with(density) { (hourHeight * 7f).roundToPx() }
    )
    val now by produceState(initialValue = LocalTime.now()) {
        while (true) {
            delay(30_000)
            value = LocalTime.now()
        }
    }
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentOnCreateAt by rememberUpdatedState(onCreateAt)
    val gutter = 42.dp

    BoxWithConstraints(
        modifier
            .fillMaxWidth()
            .height(height)
    ) {
        val gridWidth = maxWidth - gutter
        val columnWidth = gridWidth / dates.size
        val columnWidthPx = with(density) { columnWidth.toPx() }
        val nowLineColor = Color(0xFFE53935)

        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(scrollState)
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(hourHeight * 24f)
            ) {
                // 左侧小时刻度
                for (hour in 1..23) {
                    Text(
                        text = formatMinutes(hour * 60),
                        fontSize = 9.sp,
                        lineHeight = 10.sp,
                        color = onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        modifier = Modifier
                            .offset(y = hourHeight * hour.toFloat() - 11.dp)
                            .padding(start = 2.dp)
                    )
                }

                // 网格：线条 + 选中列底色 + 点击空白新建
                Box(
                    Modifier
                        .padding(start = gutter)
                        .fillMaxSize()
                        .pointerInput(dates, columnWidthPx, hourHeightPx) {
                            detectTapGestures { offset ->
                                val column = (offset.x / columnWidthPx).toInt().coerceIn(0, dates.lastIndex)
                                val rawMinutes = (offset.y / hourHeightPx * 60f).toInt()
                                currentOnSelect(dates[column])
                                currentOnCreateAt(dates[column], slotMinutesAtTap(rawMinutes))
                            }
                        }
                ) {
                    Canvas(Modifier.fillMaxSize()) {
                        val columnCount = dates.size
                        val colWidth = size.width / columnCount
                        val selectedIndex = dates.indexOf(selected)
                        if (selectedIndex >= 0) {
                            drawRect(
                                color = primary.copy(alpha = 0.05f),
                                topLeft = Offset(colWidth * selectedIndex, 0f),
                                size = Size(colWidth, size.height)
                            )
                        }
                        for (hour in 0..23) {
                            val y = hour * hourHeightPx
                            drawLine(
                                color = lineColor,
                                start = Offset(0f, y),
                                end = Offset(size.width, y),
                                strokeWidth = 1.dp.toPx()
                            )
                            drawLine(
                                color = halfLineColor,
                                start = Offset(0f, y + hourHeightPx / 2f),
                                end = Offset(size.width, y + hourHeightPx / 2f),
                                strokeWidth = 1.dp.toPx()
                            )
                        }
                        for (c in 1 until columnCount) {
                            val x = colWidth * c
                            drawLine(
                                color = lineColor,
                                start = Offset(x, 0f),
                                end = Offset(x, size.height),
                                strokeWidth = 1.dp.toPx()
                            )
                        }
                    }

                    // 事件块
                    dates.forEachIndexed { columnIndex, date ->
                        val blocks = remember(eventIndex, date) { layoutGridBlocks(eventIndex.on(date)) }
                        blocks.forEach { block ->
                            val eventColor = ComposeColor(
                                EventColors.resolve(block.event.color, primary.toArgb().toLong())
                            )
                            val blockWidth = columnWidth / block.columnCount
                            val startOffset = columnWidth * columnIndex + blockWidth * block.column
                            val top = hourHeight * (block.startMinutes / 60f)
                            val rawHeight = hourHeight * ((block.endMinutes - block.startMinutes) / 60f)
                            val blockHeight = maxOf(rawHeight, 20.dp)
                            Row(
                                Modifier
                                    .offset(x = startOffset + 1.dp, y = top)
                                    .width((blockWidth - 2.dp).coerceAtLeast(8.dp))
                                    .height(blockHeight)
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(eventColor.copy(alpha = 0.16f))
                                    .clickable {
                                        currentOnSelect(date)
                                        onOpenEvent(block.event)
                                    }
                            ) {
                                Box(
                                    Modifier
                                        .width(3.dp)
                                        .fillMaxHeight()
                                        .background(eventColor)
                                )
                                Column(
                                    Modifier.padding(horizontal = 3.dp, vertical = 1.dp)
                                ) {
                                    Text(
                                        text = block.event.title.ifBlank { "（无标题）" },
                                        fontSize = 9.sp,
                                        lineHeight = 11.sp,
                                        fontWeight = FontWeight.Medium,
                                        color = eventColor,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (blockHeight > 32.dp) {
                                        Text(
                                            text = block.event.timeRangeText,
                                            fontSize = 8.sp,
                                            lineHeight = 10.sp,
                                            color = onSurfaceVariant,
                                            maxLines = 1
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 当前时间红线
                    val todayColumn = dates.indexOf(today)
                    if (todayColumn >= 0) {
                        val lineY = hourHeight * ((now.hour * 60 + now.minute) / 60f)
                        Row(
                            Modifier
                                .offset(x = columnWidth * todayColumn, y = lineY)
                                .width(columnWidth)
                                .height(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                Modifier
                                    .size(7.dp)
                                    .clip(CircleShape)
                                    .background(nowLineColor)
                            )
                            Box(
                                Modifier
                                    .weight(1f)
                                    .height(1.5.dp)
                                    .background(nowLineColor)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 周视图顶部的 7 天日期条：星期 + 日期号 + 选中胶囊 + 是否有日程的小圆点。 */
@Composable
fun WeekStrip(
    dates: List<LocalDate>,
    selected: LocalDate,
    today: LocalDate,
    eventIndex: EventIndex,
    onSelect: (LocalDate) -> Unit,
    modifier: Modifier = Modifier
) {
    val scheme = MaterialTheme.colorScheme
    Row(modifier.fillMaxWidth()) {
        dates.forEach { date ->
            val isSelected = date == selected
            val isToday = date == today
            val hasEvents = remember(eventIndex, date) { eventIndex.on(date).isNotEmpty() }
            val isWeekend = date.dayOfWeek.value >= 6
            Column(
                Modifier
                    .weight(1f)
                    .clip(RoundedCornerShape(10.dp))
                    .clickable { onSelect(date) }
                    .padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = Occurrences.weekdayName(date).removePrefix("周"),
                    fontSize = 10.sp,
                    lineHeight = 12.sp,
                    color = if (isSelected) scheme.primary else scheme.onSurfaceVariant
                )
                Box(
                    Modifier
                        .padding(top = 2.dp)
                        .size(28.dp)
                        .clip(CircleShape)
                        .then(
                            when {
                                isSelected -> Modifier.background(scheme.primary)
                                isToday -> Modifier.border(1.dp, scheme.primary, CircleShape)
                                else -> Modifier
                            }
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = date.dayOfMonth.toString(),
                        fontSize = 13.sp,
                        fontWeight = if (isSelected || isToday) FontWeight.Bold else FontWeight.Normal,
                        color = when {
                            isSelected -> scheme.onPrimary
                            isToday || isWeekend -> scheme.primary
                            else -> scheme.onSurface
                        }
                    )
                }
                Box(
                    Modifier
                        .padding(top = 2.dp)
                        .size(3.dp)
                        .clip(CircleShape)
                        .background(
                            if (hasEvents) {
                                if (isSelected) scheme.primary else scheme.primary.copy(alpha = 0.7f)
                            } else {
                                Color.Transparent
                            }
                        )
                )
            }
        }
    }
}
