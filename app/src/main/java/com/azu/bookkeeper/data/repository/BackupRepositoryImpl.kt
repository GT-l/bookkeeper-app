package com.azu.bookkeeper.data.repository

import androidx.room.withTransaction
import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.core.DateTimeUtils
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.core.di.IoDispatcher
import com.azu.bookkeeper.data.local.db.BookkeeperDatabase
import com.azu.bookkeeper.data.local.db.dao.AccountDao
import com.azu.bookkeeper.data.local.db.dao.BillDao
import com.azu.bookkeeper.data.local.db.dao.BookDao
import com.azu.bookkeeper.data.local.db.dao.BudgetDao
import com.azu.bookkeeper.data.local.db.dao.CaptureDao
import com.azu.bookkeeper.data.local.db.dao.CategoryDao
import com.azu.bookkeeper.data.local.db.dao.ImportDao
import com.azu.bookkeeper.data.local.db.dao.RuleDao
import com.azu.bookkeeper.data.local.db.dao.TagDao
import com.azu.bookkeeper.data.local.db.entity.AccountEntity
import com.azu.bookkeeper.data.local.db.entity.AnnualBudgetEntity
import com.azu.bookkeeper.data.local.db.entity.BillEntity
import com.azu.bookkeeper.data.local.db.entity.BillImageEntity
import com.azu.bookkeeper.data.local.db.entity.BillTagCrossRef
import com.azu.bookkeeper.data.local.db.entity.BookEntity
import com.azu.bookkeeper.data.local.db.entity.BudgetEntity
import com.azu.bookkeeper.data.local.db.entity.CaptureEventEntity
import com.azu.bookkeeper.data.local.db.entity.CategoryEntity
import com.azu.bookkeeper.data.local.db.entity.CategoryRuleEntity
import com.azu.bookkeeper.data.local.db.entity.DebtEntity
import com.azu.bookkeeper.data.local.db.entity.DebtRepaymentEntity
import com.azu.bookkeeper.data.local.db.entity.ImportTaskEntity
import com.azu.bookkeeper.data.local.db.entity.ImportTemplateEntity
import com.azu.bookkeeper.data.local.db.entity.InstallmentEntity
import com.azu.bookkeeper.data.local.db.entity.InstallmentPaymentEntity
import com.azu.bookkeeper.data.local.db.entity.ManualCapturePageEntity
import com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity
import com.azu.bookkeeper.data.local.db.entity.PageTextAnnotationEntity
import com.azu.bookkeeper.data.local.db.entity.PlatformEntity
import com.azu.bookkeeper.data.local.db.entity.RecognitionFeedbackEntity
import com.azu.bookkeeper.data.local.db.entity.RecurringOccurrenceEntity
import com.azu.bookkeeper.data.local.db.entity.RecurringTemplateEntity
import com.azu.bookkeeper.data.local.db.entity.RefundEntity
import com.azu.bookkeeper.data.local.db.entity.ReimbursementEntity
import com.azu.bookkeeper.data.local.db.entity.TagEntity
import com.azu.bookkeeper.data.local.db.entity.UnknownPageEntity
import com.azu.bookkeeper.data.local.file.BackupDataSource
import com.azu.bookkeeper.data.local.file.EncryptedFileDataSource
import com.azu.bookkeeper.domain.repository.BackupFileInfo
import com.azu.bookkeeper.domain.repository.BackupInspection
import com.azu.bookkeeper.domain.repository.BackupRepository
import com.azu.bookkeeper.domain.repository.RestoreOutcome
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 备份附件清单条目（R02）：记录备份时登记过的附件路径及其当时的存在性/大小。
 * 附件文件本体（加密截图）不进入 JSON 快照，恢复时只能检查当前设备文件是否还在。
 */
@Serializable
internal data class BackupAttachment(
    val kind: String = "",
    val ownerId: Long = 0L,
    val path: String = "",
    val exists: Boolean = false,
    val sizeBytes: Long = 0L
)

/**
 * 备份包快照（R02，版本 2）：
 * - 财务必备表：账本 / 账单 / 分类 / 标签 / 标签关联 / 账户 / 预算 / 年度预算 /
 *   退款 / 报销 / 债务与还款 / 分期与还款记录 / 周期模板与发生记录 / 导入模板与任务 /
 *   分类规则 / 捕获事件 / 账单图片索引；
 * - 可选学习数据：平台注册表 / 页面签名 / 未知页面 / 识别反馈 / 手动识屏页面 / 页面文字标注；
 * - version=1 的旧包仍可恢复（只含基础 12 张表，未覆盖的表保持现状并在结果中列出）。
 * 所有实体字段都有默认值，旧包缺字段时由 kotlinx.serialization 用默认值补齐。
 */
@Serializable
internal data class BackupPayload(
    val version: Int = 2,
    val exportedAt: Long = 0L,
    // ---------- 财务必备 ----------
    val books: List<BookEntity> = emptyList(),
    val bills: List<BillEntity> = emptyList(),
    val categories: List<CategoryEntity> = emptyList(),
    val tags: List<TagEntity> = emptyList(),
    val accounts: List<AccountEntity> = emptyList(),
    val budgets: List<BudgetEntity> = emptyList(),
    val templates: List<ImportTemplateEntity> = emptyList(),
    val tasks: List<ImportTaskEntity> = emptyList(),
    val rules: List<CategoryRuleEntity> = emptyList(),
    val captureEvents: List<CaptureEventEntity> = emptyList(),
    val billImages: List<BillImageEntity> = emptyList(),
    val billTagCrossRefs: List<BillTagCrossRef> = emptyList(),
    val refunds: List<RefundEntity> = emptyList(),
    val reimbursements: List<ReimbursementEntity> = emptyList(),
    val debts: List<DebtEntity> = emptyList(),
    val debtRepayments: List<DebtRepaymentEntity> = emptyList(),
    val installments: List<InstallmentEntity> = emptyList(),
    val installmentPayments: List<InstallmentPaymentEntity> = emptyList(),
    val annualBudgets: List<AnnualBudgetEntity> = emptyList(),
    val recurringTemplates: List<RecurringTemplateEntity> = emptyList(),
    val recurringOccurrences: List<RecurringOccurrenceEntity> = emptyList(),
    // ---------- 可选学习数据 ----------
    val platforms: List<PlatformEntity> = emptyList(),
    val pageSignatures: List<PageSignatureEntity> = emptyList(),
    val unknownPages: List<UnknownPageEntity> = emptyList(),
    val recognitionFeedback: List<RecognitionFeedbackEntity> = emptyList(),
    val manualCapturePages: List<ManualCapturePageEntity> = emptyList(),
    val pageTextAnnotations: List<PageTextAnnotationEntity> = emptyList(),
    // ---------- 附件清单 ----------
    val attachmentManifest: List<BackupAttachment> = emptyList()
)

@Singleton
class BackupRepositoryImpl @Inject constructor(
    private val database: BookkeeperDatabase,
    private val billDao: BillDao,
    private val bookDao: BookDao,
    private val categoryDao: CategoryDao,
    private val tagDao: TagDao,
    private val accountDao: AccountDao,
    private val budgetDao: BudgetDao,
    private val importDao: ImportDao,
    private val ruleDao: RuleDao,
    private val captureDao: CaptureDao,
    private val encryptedFiles: EncryptedFileDataSource,
    private val backupDataSource: BackupDataSource,
    private val json: Json,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher
) : BackupRepository {

    private class BackupFailure(val code: String, message: String, cause: Throwable? = null) :
        Exception(message, cause)

    private suspend fun <T> backupResult(block: suspend () -> T): Result<T> = try {
        Result.Success(block())
    } catch (e: BackupFailure) {
        Result.Error(com.azu.bookkeeper.core.AppError.Backup(code = e.code, userMessage = e.message ?: "备份或恢复失败", cause = e))
    } catch (e: Throwable) {
        Result.Error(
            com.azu.bookkeeper.core.AppError.Backup(
                userMessage = e.message?.takeIf { it.isNotBlank() } ?: "备份或恢复失败，请重试",
                cause = e
            )
        )
    }

    override suspend fun createBackup(): Result<String> = backupResult {
        withContext(ioDispatcher) {
            // R02：所有表在同一读事务里读出，拿到同一时间点的一致快照，不会出现
            // 「账单读到了新值、余额还是旧值」这种跨表错位。
            val payload = database.withTransaction {
                val bills = billDao.getAll()
                val events = captureDao.getAll()
                val images = billDao.getAllImages()
                BackupPayload(
                    version = BACKUP_VERSION,
                    exportedAt = DateTimeUtils.nowMillis(),
                    books = bookDao.getAll(),
                    bills = bills,
                    categories = categoryDao.getAll(),
                    tags = tagDao.getAll(),
                    accounts = accountDao.getAll(),
                    budgets = budgetDao.getAll(),
                    templates = importDao.getAllTemplates(),
                    tasks = importDao.getAllTasks(),
                    rules = ruleDao.getAll(),
                    captureEvents = events,
                    billImages = images,
                    billTagCrossRefs = database.billTagCrossRefDao().getAll(),
                    refunds = database.refundDao().getAll(),
                    reimbursements = database.reimbursementDao().getAll(),
                    debts = database.debtDao().getAll(),
                    debtRepayments = database.debtDao().getAllRepayments(),
                    installments = database.installmentDao().getAll(),
                    installmentPayments = database.installmentDao().getAllPayments(),
                    annualBudgets = database.annualBudgetDao().getAll(),
                    recurringTemplates = database.recurringDao().getAllTemplates(),
                    recurringOccurrences = database.recurringDao().getAllOccurrences(),
                    platforms = database.platformRegistryDao().all(),
                    pageSignatures = database.pageSignatureDao().all(),
                    unknownPages = database.unknownPageDao().getAll(),
                    recognitionFeedback = database.recognitionFeedbackDao().getAll(),
                    manualCapturePages = database.manualCapturePageDao().getAll(),
                    pageTextAnnotations = database.pageTextAnnotationDao().getAll(),
                    attachmentManifest = buildAttachmentManifest(bills, events, images)
                )
            }
            val now = DateTimeUtils.nowMillis()
            val fileName = "bk_${DateTimeUtils.format(now, "yyyyMMdd_HHmmss")}.bak"
            encryptedFiles.saveText(Constants.DIR_BACKUPS, fileName, json.encodeToString(payload))
        }
    }

    override suspend fun inspectBackup(path: String): Result<BackupInspection> = backupResult {
        withContext(ioDispatcher) {
            val payload = readAndValidate(path)
            BackupInspection(
                version = payload.version,
                exportedAt = payload.exportedAt,
                books = payload.books.size,
                bills = payload.bills.size,
                accounts = payload.accounts.size,
                categories = payload.categories.size,
                attachments = payload.attachmentManifest.size,
                missingSections = if (payload.version < 2) V2_ONLY_SECTIONS else emptyList(),
                missingAttachments = payload.attachmentManifest.count { !File(it.path).exists() }
            )
        }
    }

    override suspend fun restoreBackup(path: String): Result<RestoreOutcome> = backupResult {
        withContext(ioDispatcher) {
            // 解密 / 解析 / 版本 / 外键 / 余额全部在这一步校验；任何失败直接返回，
            // 数据库一个字节都不会动（保留原数据）。
            val payload = readAndValidate(path)
            val missingAttachments = payload.attachmentManifest.count { !File(it.path).exists() }
            val legacy = payload.version < 2
            try {
                database.withTransaction {
                    // 旧版 v1 包没有的新表一律不清空、不写入，避免「恢复旧备份反而清掉新数据」。
                    deleteLegacyTables()
                    if (!legacy) deleteV2Tables()
                    insertLegacyTables(payload)
                    if (!legacy) insertV2Tables(payload)
                }
            } catch (e: Throwable) {
                // Room withTransaction 内部异常整体回滚；这里补一层明确错误语义兜底。
                throw BackupFailure(
                    "E_BACKUP_RESTORE",
                    "恢复失败，已回滚到恢复前的数据：${e.message ?: "写入异常"}"
                )
            }
            RestoreOutcome(
                fromVersion = payload.version,
                restoredBooks = payload.books.size,
                restoredBills = payload.bills.size,
                restoredAccounts = payload.accounts.size,
                preservedSections = if (legacy) V2_ONLY_SECTIONS else emptyList(),
                missingAttachments = missingAttachments
            )
        }
    }

    override suspend fun listBackups(): Result<List<BackupFileInfo>> = backupResult {
        withContext(ioDispatcher) {
            encryptedFiles.backupsDirectory().listFiles()
                ?.filter { it.isFile && it.name.endsWith(".bak") }
                ?.sortedByDescending { it.lastModified() }
                ?.map {
                    BackupFileInfo(
                        path = it.absolutePath,
                        fileName = it.name,
                        sizeBytes = it.length(),
                        createdAt = it.lastModified()
                    )
                }
                ?: emptyList()
        }
    }

    override suspend fun deleteBackup(path: String): Result<Unit> = backupResult {
        withContext(ioDispatcher) {
            val file = File(path)
            val backupRoot = encryptedFiles.backupsDirectory().canonicalFile
            val canonical = runCatching { file.canonicalFile }.getOrNull()
                ?: throw BackupFailure("E_BACKUP_PATH", "只能删除应用私有目录内的本地备份")
            if (!canonical.path.startsWith(backupRoot.path + File.separator)) {
                throw BackupFailure("E_BACKUP_PATH", "只能删除应用私有目录内的本地备份")
            }
            if (!encryptedFiles.deleteFile(canonical.absolutePath)) {
                throw BackupFailure("E_BACKUP_NOT_FOUND", "备份文件不存在或无法删除：$path")
            }
        }
    }

    override suspend fun importBackupFile(uriString: String): Result<String> =
        backupDataSource.copyIncomingBackup(uriString)

    override suspend fun discardImportedBackup(path: String): Result<Unit> =
        backupDataSource.discardIncomingBackup(path)

    // ---------------- 读取与校验 ----------------

    private suspend fun readAndValidate(path: String): BackupPayload {
        val file = ensureAllowedPath(path)
        val text = try {
            encryptedFiles.readText(file.absolutePath)
        } catch (e: Throwable) {
            throw BackupFailure(
                "E_BACKUP_DECRYPT",
                "无法解密该备份文件：只能在本机同一安装环境下恢复，且文件名不能修改",
                e
            )
        } ?: throw BackupFailure("E_BACKUP_NOT_FOUND", "备份文件不存在：$path")
        val payload = try {
            json.decodeFromString<BackupPayload>(text)
        } catch (e: Throwable) {
            throw BackupFailure("E_BACKUP_FORMAT", "备份文件格式无法识别，文件可能已损坏", e)
        }
        if (payload.version < 1 || payload.version > BACKUP_VERSION) {
            throw BackupFailure(
                "E_BACKUP_VERSION",
                "不支持的备份版本 v${payload.version}（当前最高支持 v$BACKUP_VERSION）"
            )
        }
        val issues = BackupPayloadValidator.validate(payload)
        if (issues.isNotEmpty()) {
            throw BackupFailure(
                "E_BACKUP_INVALID",
                "备份内容校验失败，未修改任何数据：${issues.take(3).joinToString("；")}" +
                    if (issues.size > 3) " 等 ${issues.size} 项" else ""
            )
        }
        return payload
    }

    /** 只允许恢复应用私有 backups 目录（本地列表）或 backup_import 临时目录（外部文件）。 */
    private fun ensureAllowedPath(path: String): File {
        val raw = File(path)
        if (!raw.exists() || !raw.isFile) {
            throw BackupFailure("E_BACKUP_NOT_FOUND", "备份文件不存在：$path")
        }
        val canonical = runCatching { raw.canonicalFile }.getOrElse {
            throw BackupFailure("E_BACKUP_PATH", "备份文件路径无效：$path")
        }
        val roots = listOf(
            encryptedFiles.backupsDirectory().canonicalFile,
            encryptedFiles.importDirectory().canonicalFile
        )
        if (roots.none { canonical.path.startsWith(it.path + File.separator) }) {
            throw BackupFailure("E_BACKUP_PATH", "只能恢复应用私有目录内的备份文件")
        }
        return canonical
    }

    private fun buildAttachmentManifest(
        bills: List<BillEntity>,
        events: List<CaptureEventEntity>,
        images: List<BillImageEntity>
    ): List<BackupAttachment> {
        val entries = ArrayList<BackupAttachment>()
        fun add(kind: String, ownerId: Long, path: String) {
            if (path.isBlank()) return
            val file = File(path)
            val exists = file.isFile
            entries += BackupAttachment(
                kind = kind,
                ownerId = ownerId,
                path = path,
                exists = exists,
                sizeBytes = if (exists) file.length() else 0L
            )
        }
        images.forEach { add("bill_image", it.billId, it.encryptedPath) }
        bills.forEach { bill ->
            add("bill_capture_image", bill.billId, bill.captureImagePath)
            val paths = runCatching { json.decodeFromString<List<String>>(bill.imagePathsJson) }
                .getOrDefault(emptyList())
            paths.forEach { add("bill_image_path", bill.billId, it) }
        }
        events.forEach { add("capture_event_image", it.eventId, it.imagePath) }
        return entries.distinctBy { it.path }
    }

    // ---------------- 恢复写入 ----------------

    private suspend fun deleteLegacyTables() {
        billDao.deleteAllImages()
        billDao.deleteAll()
        accountDao.deleteAll()
        categoryDao.deleteAll()
        tagDao.deleteAll()
        budgetDao.deleteAll()
        importDao.deleteAllTasks()
        importDao.deleteAllTemplates()
        ruleDao.deleteAll()
        captureDao.deleteAll()
        bookDao.deleteAll()
    }

    private suspend fun deleteV2Tables() {
        database.billTagCrossRefDao().deleteAll()
        database.refundDao().deleteAll()
        database.reimbursementDao().deleteAll()
        database.installmentDao().deleteAllPayments()
        database.installmentDao().deleteAll()
        database.debtDao().deleteAllRepayments()
        database.debtDao().deleteAll()
        database.annualBudgetDao().deleteAll()
        database.recurringDao().deleteAllOccurrences()
        database.recurringDao().deleteAllTemplates()
        database.recognitionFeedbackDao().deleteAll()
        database.manualCapturePageDao().deleteAll()
        database.pageTextAnnotationDao().deleteAll()
        database.unknownPageDao().deleteAll()
        database.pageSignatureDao().deleteAll()
        database.platformRegistryDao().deleteAll()
    }

    private suspend fun insertLegacyTables(payload: BackupPayload) {
        if (payload.books.isNotEmpty()) bookDao.insertAll(payload.books)
        if (payload.bills.isNotEmpty()) billDao.insertAll(payload.bills)
        if (payload.categories.isNotEmpty()) categoryDao.insertAll(payload.categories)
        if (payload.tags.isNotEmpty()) tagDao.insertAll(payload.tags)
        if (payload.accounts.isNotEmpty()) accountDao.insertAll(payload.accounts)
        if (payload.budgets.isNotEmpty()) budgetDao.insertAll(payload.budgets)
        if (payload.templates.isNotEmpty()) importDao.insertTemplates(payload.templates)
        if (payload.tasks.isNotEmpty()) importDao.insertTasks(payload.tasks)
        if (payload.rules.isNotEmpty()) ruleDao.insertAll(payload.rules)
        if (payload.captureEvents.isNotEmpty()) captureDao.insertAll(payload.captureEvents)
        if (payload.billImages.isNotEmpty()) billDao.insertImages(payload.billImages)
    }

    private suspend fun insertV2Tables(payload: BackupPayload) {
        if (payload.billTagCrossRefs.isNotEmpty()) database.billTagCrossRefDao().insertAll(payload.billTagCrossRefs)
        if (payload.refunds.isNotEmpty()) database.refundDao().insertAll(payload.refunds)
        if (payload.reimbursements.isNotEmpty()) database.reimbursementDao().insertAll(payload.reimbursements)
        if (payload.debts.isNotEmpty()) database.debtDao().insertAll(payload.debts)
        if (payload.debtRepayments.isNotEmpty()) database.debtDao().insertAllRepayments(payload.debtRepayments)
        if (payload.installments.isNotEmpty()) database.installmentDao().insertAll(payload.installments)
        if (payload.installmentPayments.isNotEmpty()) {
            database.installmentDao().insertAllPayments(payload.installmentPayments)
        }
        if (payload.annualBudgets.isNotEmpty()) database.annualBudgetDao().insertAll(payload.annualBudgets)
        if (payload.recurringTemplates.isNotEmpty()) {
            database.recurringDao().insertTemplates(payload.recurringTemplates)
        }
        if (payload.recurringOccurrences.isNotEmpty()) {
            database.recurringDao().insertOccurrences(payload.recurringOccurrences)
        }
        if (payload.platforms.isNotEmpty()) database.platformRegistryDao().upsertAll(payload.platforms)
        if (payload.pageSignatures.isNotEmpty()) database.pageSignatureDao().upsertAll(payload.pageSignatures)
        if (payload.unknownPages.isNotEmpty()) database.unknownPageDao().insertAll(payload.unknownPages)
        if (payload.recognitionFeedback.isNotEmpty()) {
            database.recognitionFeedbackDao().insertAll(payload.recognitionFeedback)
        }
        if (payload.manualCapturePages.isNotEmpty()) {
            database.manualCapturePageDao().upsertAll(payload.manualCapturePages)
        }
        if (payload.pageTextAnnotations.isNotEmpty()) {
            database.pageTextAnnotationDao().upsertAll(payload.pageTextAnnotations)
        }
    }

    companion object {
        const val BACKUP_VERSION = 2

        /** 旧版 v1 包不包含、恢复时保持现状不动的表/数据类别。 */
        val V2_ONLY_SECTIONS = listOf(
            "账单标签关联",
            "退款",
            "报销",
            "债务与还款",
            "分期与还款记录",
            "年度预算",
            "周期模板与发生记录",
            "平台注册表",
            "页面签名",
            "未知页面",
            "识别反馈",
            "手动识屏页面",
            "页面文字标注"
        )
    }
}
