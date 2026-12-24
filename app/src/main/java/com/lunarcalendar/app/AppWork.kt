package com.lunarcalendar.app

import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors

/**
 * 轻量后台执行器：排期、自动备份、小组件刷新这些带 IPC / 磁盘 IO 的工作
 * 统一丢到单线程队列里串行执行，避免占用主线程造成掉帧，也避免并发写乱序。
 */
internal object AppWork {
    val io = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "lunar-calendar-io").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())

    /** 串行执行后台任务，异常静默（与其它后台维护逻辑一致，不影响主流程）。 */
    fun run(task: () -> Unit) {
        io.execute { runCatching(task) }
    }

    fun onMain(task: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) task() else main.post(task)
    }
}
