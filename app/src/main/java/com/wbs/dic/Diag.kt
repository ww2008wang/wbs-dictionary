package com.wbs.dic

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 前台诊断日志：所有关键步骤都写到这里，用户可以在「日志」页直接看到，
 * 不依赖 logcat（外部无法读取后台日志时也能定位问题）。
 */
object Diag {

    private const val MAX_LINES = 400
    private val lock = Any()
    private val lines = ArrayDeque<String>()
    private val listeners = ArrayList<() -> Unit>()
    private val fmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)

    fun log(msg: String) {
        val line = fmt.format(Date()) + "  " + msg
        val snapshot: List<() -> Unit>
        synchronized(lock) {
            lines.addLast(line)
            while (lines.size > MAX_LINES) lines.removeFirst()
            snapshot = ArrayList(listeners)
        }
        for (l in snapshot) runCatching { l() }
    }

    fun snapshot(): List<String> = synchronized(lock) { lines.toList() }

    fun addListener(l: () -> Unit) {
        synchronized(lock) { if (!listeners.contains(l)) listeners.add(l) }
    }

    fun removeListener(l: () -> Unit) {
        synchronized(lock) { listeners.remove(l) }
    }
}
