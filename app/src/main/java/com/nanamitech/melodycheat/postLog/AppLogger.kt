// 统一日志出口，维护内存环形日志缓冲、Logcat 输出及蓝牙 MAC 脱敏导出。
package com.nanamitech.melodycheat.postLog

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** 日志分级，涵盖普通诊断日志与 RFCOMM 原始 TX/RX 报文方向。 */
enum class LogLevel {
    DEBUG,
    INFO,
    WARN,
    ERROR,
    TX,
    RX,
}

/** 单条日志实体，用于诊断页实时展示与脱敏导出。 */
data class LogEntry(
    val id: Long,
    val timestampMs: Long,
    val level: LogLevel,
    val tag: String,
    val message: String,
    val hexPayload: String? = null,
    val decodedLabel: String? = null,
)

/**
 * 全应用唯一日志处理中心。
 * 业务层禁止散落 Log.d/println，所有日志经由此处汇总并支持导出前 MAC 脱敏。
 */
object AppLogger {
    private const val LOGCAT_PREFIX = "MelodyCheat/"
    private const val MAX_ENTRIES = 600
    private val macRegex = Regex("(?i)\\b([0-9A-F]{2}:[0-9A-F]{2}):[0-9A-F]{2}:[0-9A-F]{2}:([0-9A-F]{2}:[0-9A-F]{2})\\b")

    private val idGenerator = AtomicLong(0L)
    private val lock = Any()
    private val buffer = ArrayDeque<LogEntry>(MAX_ENTRIES)
    private val _entries = MutableStateFlow<List<LogEntry>>(emptyList())

    /** 供 UI 订阅的实时日志快照流（按时间先后排列）。 */
    val entries: StateFlow<List<LogEntry>> = _entries.asStateFlow()

    /** 输出调试级日志。 */
    fun d(tag: String, message: String) {
        record(LogLevel.DEBUG, tag, message)
    }

    /** 输出信息级日志。 */
    fun i(tag: String, message: String) {
        record(LogLevel.INFO, tag, message)
    }

    /** 输出警告级日志，可选附带异常信息。 */
    fun w(tag: String, message: String, throwable: Throwable? = null) {
        val fullMessage = if (throwable != null) "$message (${throwable.javaClass.simpleName}: ${throwable.message})" else message
        record(LogLevel.WARN, tag, fullMessage, throwable)
    }

    /** 输出错误级日志，可选附带异常信息。 */
    fun e(tag: String, message: String, throwable: Throwable? = null) {
        val fullMessage = if (throwable != null) "$message (${throwable.javaClass.simpleName}: ${throwable.message})" else message
        record(LogLevel.ERROR, tag, fullMessage, throwable)
    }

    /**
     * 记录 RFCOMM 发送报文（TX）。
     * @param hexPayload 空格分隔的大写十六进制原始报文
     * @param decodedLabel 指令解码摘要标签
     */
    fun tx(tag: String, hexPayload: String, decodedLabel: String) {
        record(
            level = LogLevel.TX,
            tag = tag,
            message = decodedLabel,
            hexPayload = hexPayload,
            decodedLabel = decodedLabel,
        )
    }

    /**
     * 记录 RFCOMM 接收报文（RX）。
     * @param hexPayload 空格分隔的大写十六进制原始报文
     * @param decodedLabel 指令解码摘要标签
     */
    fun rx(tag: String, hexPayload: String, decodedLabel: String) {
        record(
            level = LogLevel.RX,
            tag = tag,
            message = decodedLabel,
            hexPayload = hexPayload,
            decodedLabel = decodedLabel,
        )
    }

    /** 清空内存环形缓冲中的所有日志条目。 */
    fun clear() {
        synchronized(lock) {
            buffer.clear()
            _entries.value = emptyList()
        }
    }

    /**
     * 对文本中的所有蓝牙 MAC 地址做中间两字节脱敏（AA:BB:**:**:EE:FF）。
     */
    fun maskMacAddresses(text: String): String =
        macRegex.replace(text) { match ->
            "${match.groupValues[1]}:**:**:${match.groupValues[2]}"
        }

    /**
     * 导出当前日志为纯文本，默认对蓝牙 MAC 地址脱敏。
     * @param maskMac 是否脱敏蓝牙 MAC 地址，默认 true
     */
    fun exportLogs(maskMac: Boolean = true): String {
        val snapshot = synchronized(lock) { buffer.toList() }
        val formatter = SimpleDateFormat("HH:mm:ss.SSS", Locale.ROOT)
        val raw = buildString {
            for (entry in snapshot) {
                append(formatter.format(Date(entry.timestampMs)))
                append(" [").append(entry.level.name).append("] ")
                append(entry.tag).append(": ")
                if (entry.hexPayload != null) {
                    append(entry.decodedLabel ?: entry.message)
                    append(" | ").append(entry.hexPayload)
                } else {
                    append(entry.message)
                }
                append('\n')
            }
        }
        return if (maskMac) maskMacAddresses(raw) else raw
    }

    /** 写入环形缓冲并安全转发至 Android Logcat（JVM 单测环境自动忽略 Logcat 未打桩异常）。 */
    private fun record(
        level: LogLevel,
        tag: String,
        message: String,
        throwable: Throwable? = null,
        hexPayload: String? = null,
        decodedLabel: String? = null,
    ) {
        val entry = LogEntry(
            id = idGenerator.incrementAndGet(),
            timestampMs = System.currentTimeMillis(),
            level = level,
            tag = tag,
            message = message,
            hexPayload = hexPayload,
            decodedLabel = decodedLabel,
        )
        synchronized(lock) {
            if (buffer.size >= MAX_ENTRIES) {
                buffer.removeFirst()
            }
            buffer.addLast(entry)
            _entries.value = buffer.toList()
        }
        val logcatTag = "$LOGCAT_PREFIX$tag".take(23)
        val logcatMsg = if (hexPayload != null) "${decodedLabel ?: message} | $hexPayload" else message
        runCatching {
            when (level) {
                LogLevel.DEBUG, LogLevel.TX, LogLevel.RX -> Log.d(logcatTag, logcatMsg)
                LogLevel.INFO -> Log.i(logcatTag, logcatMsg)
                LogLevel.WARN -> Log.w(logcatTag, logcatMsg, throwable)
                LogLevel.ERROR -> Log.e(logcatTag, logcatMsg, throwable)
            }
        }
    }
}
