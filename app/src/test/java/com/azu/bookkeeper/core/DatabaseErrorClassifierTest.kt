package com.azu.bookkeeper.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 阶段 G（P0 数据安全）：数据库异常分类单测 —— 只有明确损坏才允许进入用户确认的恢复流程。 */
class DatabaseErrorClassifierTest {

    private class SQLiteDatabaseCorruptException(message: String) : Exception(message)
    private class SQLiteFullException(message: String) : Exception(message)
    private class SQLiteDatabaseLockedException(message: String) : Exception(message)
    private class SQLiteException(message: String) : Exception(message)
    private class MigrationFailedException(message: String) : Exception(message)

    @Test
    fun `损坏异常类型归类为 CORRUPTION`() {
        assertEquals(
            DbFailureKind.CORRUPTION,
            DatabaseErrorClassifier.classify(SQLiteDatabaseCorruptException("boom"))
        )
        assertTrue(DatabaseErrorClassifier.isConfirmedCorruption(SQLiteDatabaseCorruptException("x")))
    }

    @Test
    fun `损坏文本与错误码归类为 CORRUPTION`() {
        assertEquals(
            DbFailureKind.CORRUPTION,
            DatabaseErrorClassifier.classify(RuntimeException("database disk image is malformed"))
        )
        assertEquals(
            DbFailureKind.CORRUPTION,
            DatabaseErrorClassifier.classify(RuntimeException("SQLITE_CORRUPT"))
        )
    }

    @Test
    fun `文件不是数据库或密钥错误归为 KEY_OR_FORMAT 不能当损坏自动重建`() {
        val notDb = RuntimeException("file is not a database")
        val key = RuntimeException("hmac check failed: wrong key")
        assertEquals(DbFailureKind.KEY_OR_FORMAT, DatabaseErrorClassifier.classify(notDb))
        assertEquals(DbFailureKind.KEY_OR_FORMAT, DatabaseErrorClassifier.classify(key))
        assertFalse(DatabaseErrorClassifier.isConfirmedCorruption(notDb))
        assertFalse(DatabaseErrorClassifier.isConfirmedCorruption(key))
    }

    @Test
    fun `磁盘满 锁竞争 迁移失败 IO 普通 SQL 错误各自归类且都不是损坏`() {
        assertEquals(
            DbFailureKind.DISK_FULL,
            DatabaseErrorClassifier.classify(SQLiteFullException("database or disk is full"))
        )
        assertEquals(
            DbFailureKind.LOCKED,
            DatabaseErrorClassifier.classify(SQLiteDatabaseLockedException("database is locked"))
        )
        assertEquals(
            DbFailureKind.MIGRATION,
            DatabaseErrorClassifier.classify(MigrationFailedException("no such table: bills"))
        )
        assertEquals(
            DbFailureKind.IO,
            DatabaseErrorClassifier.classify(SQLiteException("disk I/O error"))
        )
        assertEquals(
            DbFailureKind.SQL_ERROR,
            DatabaseErrorClassifier.classify(SQLiteException("UNIQUE constraint failed"))
        )
        listOf(
            SQLiteFullException("x"), SQLiteDatabaseLockedException("x"),
            MigrationFailedException("x"), SQLiteException("x"), java.io.IOException("x")
        ).forEach { assertFalse(DatabaseErrorClassifier.isConfirmedCorruption(it)) }
    }

    @Test
    fun `cause 链上的明确损坏优先返回`() {
        val wrapped = RuntimeException("outer", RuntimeException("inner", SQLiteDatabaseCorruptException("bad")))
        assertEquals(DbFailureKind.CORRUPTION, DatabaseErrorClassifier.classify(wrapped))
    }

    @Test
    fun `无关异常即使栈文本含 Room 或 SQLite 也不判损坏`() {
        val e = IllegalStateException("Room database query failed while rendering UI")
        assertEquals(DbFailureKind.UNKNOWN, DatabaseErrorClassifier.classify(e))
        assertFalse(DatabaseErrorClassifier.isConfirmedCorruption(e))
        assertFalse(DatabaseErrorClassifier.isConfirmedCorruption(null))
    }

    @Test
    fun `崩溃日志只认异常首行的类型与消息`() {
        val corruptLog = """
            time=1700000000000
            process=com.azu.bookkeeper
            android.database.sqlite.SQLiteDatabaseCorruptException: database disk image is malformed
                at com.azu.bookkeeper.Foo.bar(Foo.kt:1)
        """.trimIndent()
        assertEquals(DbFailureKind.CORRUPTION, DatabaseErrorClassifier.classifyCrashLog(corruptLog))

        val keyLog = "net.sqlcipher.database.SQLiteException: file is not a database"
        assertEquals(DbFailureKind.KEY_OR_FORMAT, DatabaseErrorClassifier.classifyCrashLog(keyLog))

        // 栈里出现 "SQLite" 字样的普通崩溃（首行是 NPE）不能判成数据库问题
        val npeLog = """
            java.lang.NullPointerException: Attempt to invoke interface method 'SQLiteDatabase Room'
                at com.azu.bookkeeper.Foo.bar(Foo.kt:1)
        """.trimIndent()
        assertEquals(DbFailureKind.UNKNOWN, DatabaseErrorClassifier.classifyCrashLog(npeLog))
        assertEquals(DbFailureKind.UNKNOWN, DatabaseErrorClassifier.classifyCrashLog(""))
    }

    @Test
    fun `每类异常都有面向用户的说明`() {
        DbFailureKind.entries.forEach { kind ->
            assertTrue(DatabaseErrorClassifier.userMessage(kind).isNotBlank())
        }
    }
}
