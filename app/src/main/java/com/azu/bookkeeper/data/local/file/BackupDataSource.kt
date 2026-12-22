package com.azu.bookkeeper.data.local.file

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.core.safeResult
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/**
 * R01：外部（SAF）选中备份包的临时落盘。
 *
 * AndroidX EncryptedFile 读取时把 `File.getName()` 作为 AAD，旧实现把文件改名成
 * `restored_时间戳_随机_原名`，同一台设备上也解不开。现在每次导入建独立临时目录
 * `backup_import/<uuid>/`，**原样保留系统给出的原始文件名**，由
 * BackupRepository.inspectBackup 验证可解密、格式和版本后才进入覆盖确认；
 * 取消或失败由 discardIncomingBackup 删除临时副本，绝不污染本地备份列表。
 */
@Singleton
class BackupDataSource @Inject constructor(
    @ApplicationContext private val context: Context,
    private val encryptedFiles: EncryptedFileDataSource,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) {

    /** 把外部选中的备份文件复制到独立临时目录（保留原文件名），返回临时路径供校验。 */
    suspend fun copyIncomingBackup(uriString: String): Result<String> = safeResult {
        withContext(ioDispatcher) {
            val uri = Uri.parse(uriString)
            val rawName = queryName(uri)?.trim().orEmpty().ifEmpty { "backup.bak" }
            // 只剥离路径分隔符，不替换其它字符：文件名是 EncryptedFile 的 AAD，改一个字符都会解密失败。
            val fileName = rawName.substringAfterLast('/').substringAfterLast('\\')
            if (fileName.isEmpty() || fileName == "." || fileName == "..") {
                throw IOException("备份文件名无效：$rawName")
            }
            val dir = File(encryptedFiles.importDirectory(), UUID.randomUUID().toString())
            if (!dir.exists() && !dir.mkdirs()) {
                throw IOException("无法创建临时导入目录")
            }
            val target = File(dir, fileName)
            try {
                val input = context.contentResolver.openInputStream(uri)
                    ?: throw IOException("无法打开所选文件：$uriString")
                input.use { source ->
                    FileOutputStream(target).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val count = source.read(buffer)
                            if (count <= 0) break
                            output.write(buffer, 0, count)
                        }
                        output.flush()
                    }
                }
            } catch (e: Exception) {
                // 复制中途失败也要清掉半截文件与临时目录。
                runCatching { target.delete() }
                runCatching { dir.delete() }
                throw e
            }
            target.absolutePath
        }
    }

    /** 删除外部导入的临时副本（仅限 backup_import 目录下）；私有 backups 里的文件不受影响。 */
    suspend fun discardIncomingBackup(path: String): Result<Unit> = safeResult {
        withContext(ioDispatcher) {
            if (!encryptedFiles.discardImportCandidate(path)) {
                throw IllegalStateException("无法清理临时备份副本：$path")
            }
        }
    }

    private fun queryName(uri: Uri): String? = try {
        context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (index >= 0) cursor.getString(index) else null
                } else {
                    null
                }
            }
    } catch (_: SecurityException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    }
}
