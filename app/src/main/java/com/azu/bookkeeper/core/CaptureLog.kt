package com.azu.bookkeeper.core

import android.content.Context
import android.os.Build
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 识屏日志（只在用户开启识屏/截屏授权后记录）。
 *
 * 目的：识屏链路的失败往往发生在 native 层或系统回调里，用户只能看到「失败」，
 * 开发者拿不到任何上下文。这里把每个环节的输入/输出/异常按时间顺序落盘，
 * 用户可在自检页「一键复制」整段日志发给开发者，直接定位问题。
 *
 * 约束：
 * - 只在开启识屏时记录（[setEnabled]），不做全局埋点，不采集账单内容；
 * - 文件上限 256KB，超出自动裁剪最旧内容，永不无界增长；
 * - 写入失败静默（日志系统本身绝不影响主流程）。
 */
object CaptureLog {

    private const val TAG = "CaptureLog"
    private const val PREFS = "capture_log_prefs"
    private const val KEY_ENABLED = "enabled"
    // F2：加密后文件名混淆，降低被识别为日志文件的概率
    private const val FILE_NAME = "cl.dat"
    private const val LEGACY_FILE_NAME = "capture_log.txt"
    private const val MAX_BYTES = 256 * 1024L
    private const val KEEP_LINES_ON_TRIM = 600

    private val timeFormat = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.getDefault())
    private val lock = Any()
    /** F2：明文行缓冲（仅开启期间内存持有，导出后不长期保留），最多 KEEP_LINES_ON_TRIM 行。 */
    private val lines = ArrayDeque<String>()

    @Volatile
    private var enabled = false

    fun init(context: Context) {
        // v1.3.13：默认开启。用户反馈「识屏完全没反应、log 里也什么都没有」时，
        // 关闭状态的日志让排查只能靠猜；日志只存本机、上限 256KB 自滚动，
        // 代价远小于「出了问题却没有现场」。
        enabled = runCatching {
            prefs(context).getBoolean(KEY_ENABLED, true)
        }.getOrDefault(true)
    }

    /** E1：全局日志总开关（masterEnabled），与 enabled 同一语义。 */
    fun isEnabled(): Boolean = enabled
    fun masterEnabled(): Boolean = enabled

    /**
     * 开启 / 关闭识屏日志。开启时写一条会话头（机型、系统、可用通道）。
     * E1/E2：关闭时立即删除已有日志文件（含 CrashLog），且 force 系列也服从总开关。
     */
    fun setEnabled(context: Context, value: Boolean) {
        enabled = value
        runCatching {
            prefs(context).edit().putBoolean(KEY_ENABLED, value).apply()
        }
        if (value) {
            write(context, "INFO", "SESSION", "识屏日志已开启 device=${Build.MANUFACTURER} ${Build.MODEL} " +
                "Android=${Build.VERSION.RELEASE}(${Build.VERSION.SDK_INT})")
        } else {
            // 关闭后不再写「已关闭」这行（总开关关闭即零生成），清内存缓冲并删文件
            synchronized(lock) { lines.clear() }
            runCatching { file(context).delete() }
            runCatching { File(context.applicationContext.filesDir, LEGACY_FILE_NAME).delete() }
            runCatching { File(context.applicationContext.filesDir, "last_crash.txt").delete() }
        }
    }

    fun i(context: Context, tag: String, message: String) = write(context, "INFO", tag, message)

    fun w(context: Context, tag: String, message: String, t: Throwable? = null) =
        write(context, "WARN", tag, message, t)

    fun e(context: Context, tag: String, message: String, t: Throwable? = null) =
        write(context, "ERROR", tag, message, t)

    /**
     * 关键诊断：即使用户没开启「识屏日志」也强制落盘。
     * 只给无障碍被系统关闭这类「用户必须把 log 发回来才能定位」的事件使用，
     * 不记录账单内容，也不会把普通日志全量打开。
     */
    fun force(context: Context, tag: String, message: String, t: Throwable? = null) =
        write(context, "ERROR", tag, message, t, force = true)

    /**
     * 与 [force] 相同（不受识屏日志开关影响），但以 INFO 级别落盘。
     * 专用于「服务连上」这类正常却关键的现场：v1.2.1 只记录断开不记录连接，
     * 用户复制回来的 log 全是 ERROR，无法还原「连上 → 1 秒后被撤销」的完整时间线。
     */
    fun forceInfo(context: Context, tag: String, message: String) =
        write(context, "INFO", tag, message, force = true)

    /**
     * 导出最近日志（默认 600 行），供用户复制。
     * F1/F2：只在用户主动导出时解密，并再过一遍 Redactor，确保即使历史明文里含敏感信息也不外泄。
     */
    fun export(context: Context, maxLines: Int = 600): String = runCatching {
        val cached = synchronized(lock) { lines.toList() }
        val decrypted = if (cached.isEmpty()) {
            val f = file(context)
            if (!f.exists()) return@runCatching "（暂无日志：请先在自动化设置里开启识屏，然后复现一次问题）"
            val plain = LogCrypto.decrypt(context, f.readBytes())
                ?: return@runCatching "（日志解密失败：密钥不可用或文件损坏）"
            plain.lines()
        } else cached
        val result = decrypted.takeLast(maxLines)
            .map { Redactor.redact(it) }
            .filter { it.isNotBlank() }
            .joinToString("\n")
        result.ifBlank { "（暂无日志内容）" }
    }.getOrElse { "（读取日志失败：${it.javaClass.simpleName}）" }

    fun sizeBytes(context: Context): Long = runCatching { file(context).length() }.getOrDefault(0L)

    /** F5：删除加密文件 + 历史明文文件（MODE_PRIVATE 写入，见 persist）。 */
    fun clear(context: Context) {
        synchronized(lock) { lines.clear() }
        runCatching { file(context).delete() }
        runCatching { File(context.applicationContext.filesDir, LEGACY_FILE_NAME).delete() }
    }

    private fun write(
        context: Context,
        level: String,
        tag: String,
        message: String,
        t: Throwable? = null,
        force: Boolean = false
    ) {
        // E1：总开关关闭即零生成——不落盘、不写任何 logcat 内容（含 force 系列）。
        // 旧实现让 force 绕过开关，关闭后仍会出现关键诊断日志；现在 force 只表示
        // "开启状态下的强制落盘"，不能再绕过总开关。
        if (!enabled) return
        synchronized(lock) {
            runCatching {
                val raw = buildString {
                    append(timeFormat.format(Date()))
                    append(' ').append(level)
                    append('[').append(tag).append("] ")
                    append(message)
                    t?.let {
                        append(" | ").append(it.javaClass.simpleName).append(": ").append(it.message)
                        val firstFrame = it.stackTrace.firstOrNull()
                        if (firstFrame != null) append(" @").append(firstFrame)
                    }
                }
                // F1：写入前统一脱敏；密码行 redact 返回空串，整行不写入
                val line = Redactor.redact(raw)
                if (line.isBlank()) return@runCatching
                lines.addLast(line)
                while (lines.size > KEEP_LINES_ON_TRIM) lines.removeFirst()
                persist(context)
            }.onFailure { Log.w(TAG, "write failed", it) }
        }
    }

    /**
     * F2/F5：全量加密覆盖写。明文来自内存缓冲（最多 600 行，天然满足 256KB 上限），
     * 每次生成新 IV；Keystore 不可用时降级为仅脱敏明文写入混淆文件名，并在注释说明取舍。
     * MODE_PRIVATE 保证其他应用无法直接读取。
     */
    private fun persist(context: Context) {
        while (lines.isNotEmpty() &&
            lines.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8).size > MAX_BYTES
        ) lines.removeFirst()
        val plain = lines.joinToString("\n", postfix = "\n").toByteArray(Charsets.UTF_8)
        // Keystore 不可用降级：写仅脱敏明文 + 混淆文件名，不绕过总开关 / Redactor
        val output = LogCrypto.encrypt(context, plain) ?: plain
        context.applicationContext.openFileOutput(FILE_NAME, Context.MODE_PRIVATE).use { it.write(output) }
    }

    private fun file(context: Context) = File(context.applicationContext.filesDir, FILE_NAME)

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
