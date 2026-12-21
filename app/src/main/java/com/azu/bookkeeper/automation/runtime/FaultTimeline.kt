package com.azu.bookkeeper.automation.runtime

import android.content.Context
import android.os.SystemClock
import com.azu.bookkeeper.core.Redactor
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** 统一故障时间线事件类型（阶段 A）。 */
enum class TimelineEvent(val tag: String) {
    PROCESS_START("进程启动"),
    A11Y_PERMISSION_CHANGE("无障碍授权变化"),
    SERVICE_BOUND("系统绑定"),
    INIT_START("初始化开始"),
    INIT_DONE("初始化完成"),
    INIT_FAILED("初始化失败"),
    SERVICE_UNBOUND("服务解绑"),
    SERVICE_DESTROY("服务销毁"),
    SCAN_START("主动扫描启动"),
    SCAN_STOP("主动扫描停止"),
    CAPTURE_FAILED("识屏任务失败"),
    FGS_START("前台服务启动"),
    FGS_STOP("前台服务停止"),
    RECOVERY_REQUEST("恢复请求"),
    RECOVERY_RESULT("恢复结果"),
    PROCESS_EXIT("上次进程退出")
}

data class TimelineEntry(
    val wallMs: Long,
    val uptimeMs: Long,
    val event: TimelineEvent,
    val detail: String
)

/**
 * 统一故障时间线：进程启动 / 授权变化 / 绑定 / 初始化 / 解绑 / 销毁 / 扫描 / 识屏失败 /
 * 前台服务 / 恢复请求与结果 / 上次退出原因，按时间顺序落到单文件，诊断页可一键复制。
 *
 * 约束：只写事件名与脱敏后的短摘要（最多 160 字），不写账单金额、商户、屏幕原文；
 * 单文件 48KB 上限，超限裁剪最旧一半；任何写失败都静默，绝不影响主链路。
 */
object FaultTimeline {

    private const val FILE_NAME = "fault_timeline.log"
    private const val MAX_BYTES = 48 * 1024L
    private const val MAX_LINES = 400
    private const val MAX_DETAIL = 160
    private const val MAX_LINES_EXPORT = 120

    @Volatile
    private var appContext: Context? = null
    private val lock = Any()

    fun init(context: Context) {
        appContext = runCatching { context.applicationContext }.getOrNull()
    }

    fun record(context: Context?, event: TimelineEvent, detail: String = "") {
        val app = context?.applicationContext ?: appContext ?: return
        if (appContext == null) appContext = app
        runCatching {
            val now = System.currentTimeMillis()
            val uptime = SystemClock.uptimeMillis()
            val safeDetail = sanitize(detail)
            val line = formatEntry(now, uptime, event, safeDetail)
            synchronized(lock) {
                val file = File(app.filesDir, FILE_NAME)
                file.appendText(line + "\n")
                if (file.length() > MAX_BYTES) {
                    val kept = file.readLines().takeLast(MAX_LINES / 2)
                    file.writeText(kept.joinToString("\n", postfix = "\n"))
                }
            }
        }
    }

    /** 纯函数：一行时间线文本。便于 JVM 单测。 */
    fun formatEntry(wallMs: Long, uptimeMs: Long, event: TimelineEvent, detail: String): String {
        val fmt = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.getDefault())
        val safe = detail.replace('\n', ' ').replace('\r', ' ').trim().take(MAX_DETAIL)
        return "${fmt.format(Date(wallMs))} up=${uptimeMs / 1000}s [${event.tag}]" +
            if (safe.isBlank()) "" else " $safe"
    }

    /** 脱敏：过 Redactor（密码行整行丢弃、卡号/手机号打码），再压缩空白。 */
    fun sanitize(detail: String): String {
        val raw = detail.replace('\n', ' ').replace('\r', ' ').trim()
        if (raw.isEmpty()) return ""
        val redacted = runCatching { Redactor.redact(raw) }.getOrDefault(raw)
        return redacted.trim().take(MAX_DETAIL)
    }

    fun snapshot(context: Context, maxLines: Int = MAX_LINES_EXPORT): List<String> = runCatching {
        val file = File(context.applicationContext.filesDir, FILE_NAME)
        if (!file.exists()) return@runCatching emptyList()
        file.readLines().filter { it.isNotBlank() }.takeLast(maxLines.coerceAtLeast(1))
    }.getOrDefault(emptyList())

    fun dump(context: Context, maxLines: Int = MAX_LINES_EXPORT): String = runCatching {
        val lines = snapshot(context, maxLines)
        if (lines.isEmpty()) "（暂无故障时间线记录）" else lines.joinToString("\n")
    }.getOrElse { "（读取故障时间线失败：${it.javaClass.simpleName}）" }

    fun clear(context: Context) = runCatching {
        File(context.applicationContext.filesDir, FILE_NAME).delete()
    }
}
