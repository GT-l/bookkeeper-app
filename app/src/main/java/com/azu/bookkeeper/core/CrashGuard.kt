package com.azu.bookkeeper.core

import android.app.Application
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import timber.log.Timber
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 崩溃自愈（阶段 G 整改后的安全版本）。
 *
 * 旧实现的问题：只要崩溃栈里出现 SQLite / Room / disk I/O / corrupt 任意关键词，
 * 就自动把数据库（含 -wal/-shm）搬走，让 Room 用空库重建 —— 查询失败、锁竞争、
 * 磁盘满、迁移失败、SQLCipher 密钥异常都会被当成「损坏」，用户账单被静默清空。
 *
 * 现在：
 * 1. 启动哨兵 / 安全模式 / 崩溃留档保留（防止「一开就崩」死循环）；
 * 2. **不再根据关键词自动重建数据库**。崩溃日志只做分类（[DatabaseErrorClassifier]），
 *    确认损坏也只是记录「待用户确认的恢复请求」，不碰任何数据库文件；
 * 3. 用户明确确认后才执行 [performConfirmedRecovery]：先做一致性备份（db + wal + shm + journal
 *    一起复制并校验长度），备份成功后才移动原文件；任何一步失败都中止，原文件不动；
 * 4. 安全模式优先关闭异常功能（不拉起悬浮层），不删除业务数据。
 */
object CrashGuard {

    private const val PREFS = "crash_guard"
    private const val KEY_STARTUP_CRASHES = "startup_crashes"
    private const val STABLE_WINDOW_MS = 30_000L
    private const val CRASH_LOG = "crash_last.txt"

    /** 附属进程（:overlay）崩溃标记；单独一个 prefs 文件，避免与主进程的哨兵互相覆盖。 */
    private const val OVERLAY_PREFS = "overlay_guard"
    private const val KEY_OVERLAY_CRASHED = "crashed"
    private const val OVERLAY_CRASH_LOG = "crash_overlay.txt"

    private const val KEY_DB_RECOVERY_PENDING = "db_recovery_pending_kind"
    private const val KEY_DB_RECOVERY_PENDING_AT = "db_recovery_pending_at"
    private const val KEY_LAST_BACKUP_DIR = "last_backup_dir"
    private const val KEY_LAST_BACKUP_AT = "last_backup_at"

    /** 与数据库关联的文件（SQLCipher WAL 模式）：备份与移动必须整组处理，否则不一致。 */
    private val DB_SIDECARS = listOf("-wal", "-shm", "-journal")

    data class BackupResult(
        val success: Boolean,
        val backupDir: String = "",
        val copiedFiles: List<String> = emptyList(),
        val error: String = ""
    )

    data class RecoveryResult(
        val success: Boolean,
        val backupDir: String = "",
        val movedFiles: List<String> = emptyList(),
        val error: String = ""
    )

    /** 当前进程是否就是主进程（:overlay 等附属进程返回 false）。 */
    fun isMainProcess(context: Context): Boolean = runCatching {
        val name = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            Application.getProcessName()
        } else {
            File("/proc/self/cmdline").readBytes().toString(Charsets.UTF_8)
                .trimEnd('\u0000').trim()
        }
        name == context.packageName
    }.getOrDefault(true)

    fun install(app: Application) {
        val mainProcess = isMainProcess(app)
        // 所有进程都要留档；只有主进程做启动哨兵，否则附属进程会动主进程正在用的库
        installHandler(app, mainProcess)
        if (mainProcess) startupSentinel(app)
    }

    /**
     * 启动哨兵：判定「上次启动是否在稳定窗口内崩溃」，据此进入安全模式。
     * 注意：这里绝不移动/删除数据库文件。
     */
    private fun startupSentinel(app: Application) {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

        // 悬浮层进程崩溃：主进程毫发无伤，但悬浮球一定不可用，必须停掉自动拉起
        val overlayCrashed = runCatching {
            val p = app.getSharedPreferences(OVERLAY_PREFS, Context.MODE_PRIVATE)
            val crashed = p.getBoolean(KEY_OVERLAY_CRASHED, false)
            if (crashed) p.edit().putBoolean(KEY_OVERLAY_CRASHED, false).commit()
            crashed
        }.getOrDefault(false)
        if (overlayCrashed) {
            runCatching { SafeMode.activate(app, "悬浮球启动崩溃") }
            Timber.w("crash guard: overlay process crashed before, safeMode=on")
        }

        val previousCrashes = prefs.getInt(KEY_STARTUP_CRASHES, 0)
        if (previousCrashes >= 1) {
            // 上一次启动在稳定窗口内崩溃了 → 进入安全模式（关闭可选的重型功能，不删数据）
            runCatching { SafeMode.activate(app, "上次启动异常退出") }
            val log = runCatching {
                File(app.filesDir, CRASH_LOG).takeIf { it.exists() }?.readText().orEmpty()
            }.getOrDefault("")
            val kind = runCatching { DatabaseErrorClassifier.classifyCrashLog(log) }
                .getOrDefault(DbFailureKind.UNKNOWN)
            if (kind != DbFailureKind.UNKNOWN) {
                // 只记录待确认的恢复请求；不自动移动/重建数据库
                prefs.edit()
                    .putString(KEY_DB_RECOVERY_PENDING, kind.name)
                    .putLong(KEY_DB_RECOVERY_PENDING_AT, System.currentTimeMillis())
                    .apply()
                Timber.w("crash guard: crash loop dbKind=%s, pending user confirmation (no auto rebuild)", kind)
            }
            prefs.edit().putInt(KEY_STARTUP_CRASHES, 0).apply()
            Timber.w("crash guard: startup crash loop detected, safeMode=on, dbKind=%s", kind)
        }

        // 标记本次启动（若 30 秒内崩溃，标记留存到下一次启动触发安全模式）
        prefs.edit().putInt(KEY_STARTUP_CRASHES, previousCrashes + 1).apply()
        Handler(Looper.getMainLooper()).postDelayed({
            prefs.edit().putInt(KEY_STARTUP_CRASHES, 0).apply()
        }, STABLE_WINDOW_MS)
    }

    /**
     * 崩溃留档：不拦截崩溃本身，只留证据。
     * 附属进程额外写一个 crash 标记（commit 同步落盘，进程即将结束，apply 可能来不及）。
     */
    private fun installHandler(app: Application, mainProcess: Boolean) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
            runCatching {
                val time = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.CHINA).format(Date())
                val process = if (mainProcess) "main" else "overlay"
                val kind = runCatching { DatabaseErrorClassifier.classify(throwable) }
                    .getOrDefault(DbFailureKind.UNKNOWN)
                File(app.filesDir, if (mainProcess) CRASH_LOG else OVERLAY_CRASH_LOG).writeText(
                    "time=$time process=$process thread=${thread.name} dbKind=${kind.name}\n" +
                        android.util.Log.getStackTraceString(throwable)
                )
                if (!mainProcess) {
                    app.getSharedPreferences(OVERLAY_PREFS, Context.MODE_PRIVATE).edit()
                        .putBoolean(KEY_OVERLAY_CRASHED, true)
                        .commit()
                }
            }
            previous?.uncaughtException(thread, throwable)
        }
    }

    // ---------- 数据库恢复（必须用户明确确认） ----------

    /** 待用户确认的数据库恢复请求（仅当崩溃日志分类为数据库相关时非空）。 */
    fun pendingDbRecovery(context: Context): DbFailureKind? = runCatching {
        val name = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_DB_RECOVERY_PENDING, null) ?: return@runCatching null
        DbFailureKind.valueOf(name)
    }.getOrNull()

    fun clearPendingDbRecovery(context: Context) = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().remove(KEY_DB_RECOVERY_PENDING).remove(KEY_DB_RECOVERY_PENDING_AT).apply()
    }

    fun lastBackupDir(context: Context): String = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_LAST_BACKUP_DIR, "").orEmpty()
    }.getOrDefault("")

    fun lastBackupAt(context: Context): Long = runCatching {
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getLong(KEY_LAST_BACKUP_AT, 0L)
    }.getOrDefault(0L)

    /**
     * 一致性备份：把数据库主文件与 -wal / -shm / -journal 整组复制到 crash_backup/db-<时间>，
     * 逐个校验复制后长度与源文件一致。不修改、不删除原文件。
     */
    fun backupDatabase(context: Context, reason: String): BackupResult = runCatching {
        val app = context.applicationContext
        val dbFile = app.getDatabasePath(Constants.DATABASE_NAME).absoluteFile
        if (!dbFile.exists()) {
            return@runCatching BackupResult(false, error = "数据库文件不存在")
        }
        val parent = dbFile.parentFile ?: return@runCatching BackupResult(false, error = "数据库目录不可用")
        val stamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.CHINA).format(Date())
        val backupDir = File(parent, "crash_backup/db-$stamp").apply { mkdirs() }
        val copied = mutableListOf<String>()
        val sources = listOf(dbFile) + DB_SIDECARS.map { File(parent, Constants.DATABASE_NAME + it) }
        for (src in sources) {
            if (!src.exists()) continue
            val dst = File(backupDir, src.name)
            // 先清空目标，再复制并校验长度
            if (dst.exists()) dst.delete()
            src.inputStream().use { input ->
                dst.outputStream().use { output -> input.copyTo(output) }
            }
            if (dst.length() != src.length()) {
                // 复制不完整：中止并保留已复制内容供排查，原文件不动
                return@runCatching BackupResult(
                    false, backupDir.absolutePath, copied,
                    "备份校验失败：${src.name} 源 ${src.length()} 字节 / 目标 ${dst.length()} 字节"
                )
            }
            copied += src.name
        }
        // 记录备份元信息（原因 / 时间 / 文件清单），便于恢复时核对
        runCatching {
            File(backupDir, "backup_info.txt").writeText(
                "time=${System.currentTimeMillis()}\nreason=${reason.take(120)}\n" +
                    "files=${copied.joinToString(",")}\n"
            )
        }
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putString(KEY_LAST_BACKUP_DIR, backupDir.absolutePath)
            .putLong(KEY_LAST_BACKUP_AT, System.currentTimeMillis())
            .apply()
        CaptureLog.forceInfo(app, "CRASH", "数据库已备份 reason=$reason files=${copied.joinToString(",")}")
        BackupResult(true, backupDir.absolutePath, copied)
    }.getOrElse { t ->
        BackupResult(false, error = "${t.javaClass.simpleName}: ${t.message}")
    }

    /**
     * 用户确认后的安全恢复：备份成功 → 把原库整组移入备份目录 → Room 下次打开重建空库。
     * 任一步失败都立即返回，原文件保持不动。调用方必须已经向用户明确展示风险并取得确认。
     */
    fun performConfirmedRecovery(context: Context, reason: String): RecoveryResult {
        val backup = backupDatabase(context, reason)
        if (!backup.success) {
            return RecoveryResult(false, backup.backupDir, emptyList(), "备份失败，已中止：${backup.error}")
        }
        return runCatching {
            val app = context.applicationContext
            val dbFile = app.getDatabasePath(Constants.DATABASE_NAME).absoluteFile
            val parent = dbFile.parentFile ?: return@runCatching RecoveryResult(
                false, backup.backupDir, emptyList(), "数据库目录不可用"
            )
            val backupDir = File(backup.backupDir)
            val moved = mutableListOf<String>()
            val sources = listOf(dbFile) + DB_SIDECARS.map { File(parent, Constants.DATABASE_NAME + it) }
            for (src in sources) {
                if (!src.exists()) continue
                val dst = File(backupDir, "moved_${src.name}")
                val ok = src.renameTo(dst) || runCatching {
                    src.copyTo(dst, overwrite = true)
                    if (dst.length() == src.length()) src.delete() else false
                }.getOrDefault(false)
                if (!ok) {
                    // 移动失败：停止继续，已移动的文件保持备份状态，剩余原文件不动
                    return@runCatching RecoveryResult(
                        false, backup.backupDir, moved, "移动 ${src.name} 失败，已停止"
                    )
                }
                moved += src.name
            }
            clearPendingDbRecovery(app)
            CaptureLog.forceInfo(app, "CRASH", "用户确认后已备份并移走数据库 reason=$reason moved=${moved.joinToString(",")}")
            RecoveryResult(true, backup.backupDir, moved)
        }.getOrElse { t ->
            RecoveryResult(false, backup.backupDir, emptyList(), "${t.javaClass.simpleName}: ${t.message}")
        }
    }
}
