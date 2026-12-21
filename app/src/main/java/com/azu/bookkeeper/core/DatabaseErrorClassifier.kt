package com.azu.bookkeeper.core

import java.util.Locale

/**
 * 数据库异常分类（阶段 G，P0 数据安全）。
 *
 * 旧版 CrashGuard 用一组关键词（SQLite / sqlcipher / Room / disk I/O / corrupt）
 * 在崩溃栈里做子串匹配，命中就「备份并重建库」——查询失败、锁竞争、磁盘满、迁移失败、
 * SQLCipher 密钥异常、甚至只是栈里出现 "Room" 的无关崩溃，都会被当成库损坏 →
 * 用户账单被静默搬走、App 用空库启动。这是最危险的一处。
 *
 * 现在按异常类型 + SQLite 错误码/标准错误文本分类，**只有明确确认损坏**才允许进入
 * 用户确认后的备份重建流程；其余一律不碰用户数据库。
 */
enum class DbFailureKind(val label: String) {
    /** 明确损坏：SQLiteDatabaseCorruptException / SQLITE_CORRUPT / "database disk image is malformed"。 */
    CORRUPTION("数据库文件损坏"),
    /** SQLCipher 密钥错误或文件不是数据库（与损坏无法仅凭 NOTADB 区分，禁止自动重建）。 */
    KEY_OR_FORMAT("数据库密钥异常或文件格式不符"),
    /** 迁移失败 / 缺表。 */
    MIGRATION("数据库迁移异常"),
    /** 磁盘空间不足。 */
    DISK_FULL("存储空间不足"),
    /** 锁竞争 / 忙。 */
    LOCKED("数据库锁竞争"),
    /** 普通磁盘 IO 错误。 */
    IO("磁盘 IO 异常"),
    /** 约束冲突等普通 SQL 错误：不是损坏。 */
    SQL_ERROR("普通 SQL 执行失败"),
    UNKNOWN("未知异常")
}

object DatabaseErrorClassifier {

    private const val SQLITE_CORRUPT = 11
    private const val SQLITE_NOTADB = 26
    private const val SQLITE_FULL = 13
    private const val SQLITE_IOERR = 10
    private const val SQLITE_BUSY = 5
    private const val SQLITE_LOCKED = 6

    /** 遍历 cause 链分类：取链上「最具体」的那个数据库异常。 */
    fun classify(throwable: Throwable?): DbFailureKind {
        var current = throwable
        var depth = 0
        var fallback: DbFailureKind? = null
        while (current != null && depth < 8) {
            val kind = classifySingle(current)
            if (kind == DbFailureKind.CORRUPTION) return kind
            if (kind != DbFailureKind.UNKNOWN && fallback == null) fallback = kind
            current = current.cause
            depth++
        }
        return fallback ?: DbFailureKind.UNKNOWN
    }

    private fun classifySingle(t: Throwable): DbFailureKind {
        val cls = t.javaClass.name
        val simple = t.javaClass.simpleName
        val msg = t.message.orEmpty().lowercase(Locale.ROOT)

        // 1) 明确的损坏类型（Android SQLite / SQLCipher 的 CorruptException 子类）
        if (simple.contains("SQLiteDatabaseCorruptException") || simple.contains("SQLiteCorruptException")) {
            return DbFailureKind.CORRUPTION
        }
        // 2) 明确的损坏文本
        if (msg.contains("database disk image is malformed") ||
            msg.contains("sqlite_corrupt") ||
            msg.contains("malformed") && msg.contains("database")
        ) {
            return DbFailureKind.CORRUPTION
        }
        // 3) SQLite 错误码（部分驱动把 code 放在 message 里，如 "SQLITE_CORRUPT (11)"）
        if (msg.contains("(code $SQLITE_CORRUPT)") || msg.contains("sqlite_corrupt")) {
            return DbFailureKind.CORRUPTION
        }
        // 4) 密钥 / 文件格式：SQLCipher 错密钥与「文件不是数据库」同为 NOTADB，不能当损坏自动重建
        if (msg.contains("file is not a database") ||
            msg.contains("file is encrypted or is not a database") ||
            msg.contains("not a database") && msg.contains("encrypted") ||
            msg.contains("hmac") && msg.contains("check") ||
            msg.contains("wrong key") ||
            msg.contains("sqlite_notadb") ||
            msg.contains("(code $SQLITE_NOTADB)")
        ) {
            return DbFailureKind.KEY_OR_FORMAT
        }
        // 5) 磁盘满
        if (simple.contains("SQLiteFullException") ||
            msg.contains("database or disk is full") ||
            msg.contains("sqlite_full") ||
            msg.contains("no space left on device") ||
            msg.contains("(code $SQLITE_FULL)")
        ) {
            return DbFailureKind.DISK_FULL
        }
        // 6) 锁竞争
        if (simple.contains("SQLiteDatabaseLockedException") ||
            msg.contains("database is locked") ||
            msg.contains("database table is locked") ||
            msg.contains("sqlite_busy") ||
            msg.contains("sqlite_locked") ||
            msg.contains("(code $SQLITE_BUSY)") ||
            msg.contains("(code $SQLITE_LOCKED)")
        ) {
            return DbFailureKind.LOCKED
        }
        // 7) 迁移失败
        if (cls.contains("Migration", ignoreCase = true) ||
            msg.contains("migration didn't properly handle") ||
            msg.contains("room cannot verify the data integrity") ||
            msg.contains("no such table") ||
            msg.contains("failed to open database") && msg.contains("version")
        ) {
            return DbFailureKind.MIGRATION
        }
        // 8) IO
        if (simple.contains("SQLiteDiskIOException") ||
            simple.contains("SQLiteIOException") ||
            msg.contains("disk i/o error") ||
            msg.contains("sqlite_ioerr") ||
            msg.contains("(code $SQLITE_IOERR)") ||
            msg.contains("readonly database") ||
            msg.contains("unable to open database")
        ) {
            return DbFailureKind.IO
        }
        // 9) 普通 SQL 错误（约束 / 语法 / 类型）——绝不当损坏
        if (simple.contains("SQLiteException") ||
            simple.contains("SQLiteConstraintException") ||
            cls.startsWith("android.database.") ||
            cls.startsWith("net.sqlcipher.") ||
            cls.contains("SQLiteException")
        ) {
            return DbFailureKind.SQL_ERROR
        }
        if (t is java.io.IOException) return DbFailureKind.IO
        return DbFailureKind.UNKNOWN
    }

    /** 只有明确确认损坏才返回 true；调用方仍必须走「备份 → 用户确认 → 重建」。 */
    fun isConfirmedCorruption(throwable: Throwable?): Boolean =
        classify(throwable) == DbFailureKind.CORRUPTION

    /**
     * 从崩溃日志文本里提取异常首行并分类（不扫整段文本的关键词，只认异常类名 + 首行消息）。
     * 仅用于诊断展示与「是否需要提示用户处理数据库」的判断，绝不直接触发重建。
     */
    fun classifyCrashLog(log: String?): DbFailureKind {
        val line = log.orEmpty().lineSequence()
            .map { it.trim() }
            .firstOrNull { it.contains("Exception") || it.contains("Error") }
            ?: return DbFailureKind.UNKNOWN
        val cls = line.substringBefore(':').substringAfterLast('.').trim()
        val msg = line.substringAfter(':', "").trim().lowercase(Locale.ROOT)
        if (cls.contains("SQLiteDatabaseCorruptException")) return DbFailureKind.CORRUPTION
        if (msg.contains("database disk image is malformed")) return DbFailureKind.CORRUPTION
        if (msg.contains("file is not a database") || msg.contains("file is encrypted")) {
            return DbFailureKind.KEY_OR_FORMAT
        }
        if (msg.contains("database or disk is full")) return DbFailureKind.DISK_FULL
        if (msg.contains("database is locked")) return DbFailureKind.LOCKED
        if (msg.contains("migration didn't properly handle") || msg.contains("no such table")) {
            return DbFailureKind.MIGRATION
        }
        if (msg.contains("disk i/o error")) return DbFailureKind.IO
        if (cls.contains("SQLite") || cls.startsWith("android.database")) {
            return DbFailureKind.SQL_ERROR
        }
        return DbFailureKind.UNKNOWN
    }

    fun userMessage(kind: DbFailureKind): String = when (kind) {
        DbFailureKind.CORRUPTION ->
            "检测到数据库文件可能损坏。账单数据不会被自动删除；请在自检页确认后先备份再重建。"
        DbFailureKind.KEY_OR_FORMAT ->
            "数据库无法用当前密钥打开（密钥异常或文件格式不符）。不会自动重建，请复制诊断信息反馈。"
        DbFailureKind.MIGRATION ->
            "数据库版本迁移失败。不会删除已有数据；请升级到匹配版本或反馈诊断信息。"
        DbFailureKind.DISK_FULL ->
            "存储空间不足导致数据库写入失败。请清理空间后重试，数据未被修改。"
        DbFailureKind.LOCKED ->
            "数据库正被其他操作占用（锁竞争），稍后自动重试即可，不是数据损坏。"
        DbFailureKind.IO ->
            "数据库读写遇到磁盘 IO 异常，稍后重试；不会自动重建数据库。"
        DbFailureKind.SQL_ERROR ->
            "普通 SQL 执行失败（如约束冲突），不是数据库损坏。"
        DbFailureKind.UNKNOWN ->
            "未识别的异常，不会自动改动数据库。"
    }
}
