package com.lunarcalendar.app

/** 时间轴上的一个事件块：列号、并列列数与起止分钟。 */
data class GridBlock(
    val event: CalEvent,
    val column: Int,
    val columnCount: Int,
    val startMinutes: Int,
    val endMinutes: Int
)

/**
 * 把某一天的事件排进时间轴：重叠的事件并排显示。
 *
 * 做法是先把按开始时间排序后互相重叠的事件划为一个「簇」，
 * 簇内贪心分配到最早空闲的列，簇内所有块使用同一个列数，视觉上整齐对齐。
 * 纯函数，便于单元测试。
 */
private data class TimedEvent(val event: CalEvent, val start: Int, val end: Int)

fun layoutGridBlocks(events: List<CalEvent>): List<GridBlock> {
    if (events.isEmpty()) return emptyList()

    val sorted = events
        .map {
            TimedEvent(
                event = it,
                start = it.timeMinutes.coerceIn(0, 24 * 60 - 1),
                end = it.effectiveEndMinutes.coerceIn(1, 24 * 60)
            )
        }
        .sortedWith(compareBy<TimedEvent>({ it.start }, { -it.end }, { it.event.title }))

    val result = ArrayList<GridBlock>(sorted.size)
    var i = 0
    while (i < sorted.size) {
        // 找出与当前簇相连的所有事件（链式重叠）
        var j = i + 1
        var clusterEnd = sorted[i].end
        while (j < sorted.size && sorted[j].start < clusterEnd) {
            clusterEnd = maxOf(clusterEnd, sorted[j].end)
            j++
        }
        // 簇内分配列
        val columnEnds = ArrayList<Int>(4)
        val assigned = IntArray(j - i)
        for (k in i until j) {
            val item = sorted[k]
            var col = -1
            for (c in columnEnds.indices) {
                if (columnEnds[c] <= item.start) {
                    col = c
                    break
                }
            }
            if (col < 0) {
                col = columnEnds.size
                columnEnds.add(item.end)
            } else {
                columnEnds[col] = item.end
            }
            assigned[k - i] = col
        }
        val columns = columnEnds.size
        for (k in i until j) {
            val item = sorted[k]
            result.add(
                GridBlock(
                    event = item.event,
                    column = assigned[k - i],
                    columnCount = columns,
                    startMinutes = item.start,
                    endMinutes = item.end
                )
            )
        }
        i = j
    }
    return result
}

/** 点击时间轴空白处：以 30 分钟为刻度向下取整，限制在 00:00–23:30。 */
fun slotMinutesAtTap(rawMinutes: Int): Int =
    (rawMinutes.coerceIn(0, 23 * 60 + 59) / 30) * 30
