package com.azu.bookkeeper.data.local.db

import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import com.azu.bookkeeper.data.local.db.dao.AccountDao
import com.azu.bookkeeper.data.local.db.dao.AnnualBudgetDao
import com.azu.bookkeeper.data.local.db.dao.BillDao
import com.azu.bookkeeper.data.local.db.dao.BillTagCrossRefDao
import com.azu.bookkeeper.data.local.db.dao.DebtDao
import com.azu.bookkeeper.data.local.db.dao.InstallmentDao
import com.azu.bookkeeper.data.local.db.dao.BookDao
import com.azu.bookkeeper.data.local.db.dao.BudgetDao
import com.azu.bookkeeper.data.local.db.dao.CaptureDao
import com.azu.bookkeeper.data.local.db.dao.CategoryDao
import com.azu.bookkeeper.data.local.db.dao.ImportDao
import com.azu.bookkeeper.data.local.db.dao.ManualCapturePageDao
import com.azu.bookkeeper.data.local.db.dao.PageTextAnnotationDao
import com.azu.bookkeeper.data.local.db.dao.PageSignatureDao
import com.azu.bookkeeper.data.local.db.dao.PlatformRegistryDao
import com.azu.bookkeeper.data.local.db.dao.RecognitionFeedbackDao
import com.azu.bookkeeper.data.local.db.dao.RecurringDao
import com.azu.bookkeeper.data.local.db.dao.RefundDao
import com.azu.bookkeeper.data.local.db.dao.ReimbursementDao
import com.azu.bookkeeper.data.local.db.dao.RuleDao
import com.azu.bookkeeper.data.local.db.dao.TagDao
import com.azu.bookkeeper.data.local.db.dao.UnknownPageDao
import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.data.local.db.entity.AccountEntity
import com.azu.bookkeeper.data.local.db.entity.AnnualBudgetEntity
import com.azu.bookkeeper.data.local.db.entity.DebtEntity
import com.azu.bookkeeper.data.local.db.entity.DebtRepaymentEntity
import com.azu.bookkeeper.data.local.db.entity.BillEntity
import com.azu.bookkeeper.data.local.db.entity.BillImageEntity
import com.azu.bookkeeper.data.local.db.entity.BillTagCrossRef
import com.azu.bookkeeper.data.local.db.entity.BookEntity
import com.azu.bookkeeper.data.local.db.entity.BudgetEntity
import com.azu.bookkeeper.data.local.db.entity.CaptureEventEntity
import com.azu.bookkeeper.data.local.db.entity.CategoryEntity
import com.azu.bookkeeper.data.local.db.entity.CategoryRuleEntity
import com.azu.bookkeeper.data.local.db.entity.ImportTaskEntity
import com.azu.bookkeeper.data.local.db.entity.InstallmentEntity
import com.azu.bookkeeper.data.local.db.entity.InstallmentPaymentEntity
import com.azu.bookkeeper.data.local.db.entity.ImportTemplateEntity
import com.azu.bookkeeper.data.local.db.entity.ManualCapturePageEntity
import com.azu.bookkeeper.data.local.db.entity.PageTextAnnotationEntity
import com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity
import com.azu.bookkeeper.data.local.db.entity.PlatformEntity
import com.azu.bookkeeper.data.local.db.entity.RecognitionFeedbackEntity
import com.azu.bookkeeper.data.local.db.entity.RecurringOccurrenceEntity
import com.azu.bookkeeper.data.local.db.entity.RecurringTemplateEntity
import com.azu.bookkeeper.data.local.db.entity.RefundEntity
import com.azu.bookkeeper.data.local.db.entity.ReimbursementEntity
import com.azu.bookkeeper.data.local.db.entity.TagEntity
import com.azu.bookkeeper.data.local.db.entity.UnknownPageEntity

/** Room 唯一数据库入口；SQLCipher 的 openHelperFactory 由 DatabaseModule 注入。 */
@Database(
    entities = [
        BookEntity::class,
        BillEntity::class,
        CategoryEntity::class,
        TagEntity::class,
        BillTagCrossRef::class,
        AccountEntity::class,
        BudgetEntity::class,
        ImportTemplateEntity::class,
        ImportTaskEntity::class,
        CategoryRuleEntity::class,
        CaptureEventEntity::class,
        BillImageEntity::class,
        RefundEntity::class,
        ReimbursementEntity::class,
        DebtEntity::class,
        DebtRepaymentEntity::class,
        InstallmentEntity::class,
        InstallmentPaymentEntity::class,
        AnnualBudgetEntity::class,
        // v1.4.0：PlatformRegistry 新架构三张表
        PlatformEntity::class,
        PageSignatureEntity::class,
        UnknownPageEntity::class,
        // v1.4.2：误报反馈持久化
        RecognitionFeedbackEntity::class,
        // v1.5.0：手动识屏页面学习
        ManualCapturePageEntity::class,
        // v1.5.1：页面文字逐行标注（失败兜底 / 记错了回灌）
        PageTextAnnotationEntity::class,
        // v1.6.3：周期账单模板与发生记录分离（R04）
        RecurringTemplateEntity::class,
        RecurringOccurrenceEntity::class
    ],
    version = Constants.DATABASE_VERSION,
    exportSchema = false
)
@TypeConverters(Converters::class)
abstract class BookkeeperDatabase : RoomDatabase() {

    abstract fun billDao(): BillDao

    abstract fun bookDao(): BookDao

    abstract fun categoryDao(): CategoryDao

    abstract fun tagDao(): TagDao

    abstract fun accountDao(): AccountDao

    abstract fun budgetDao(): BudgetDao

    abstract fun importDao(): ImportDao

    abstract fun ruleDao(): RuleDao

    abstract fun captureDao(): CaptureDao

    abstract fun refundDao(): RefundDao

    abstract fun reimbursementDao(): ReimbursementDao

    abstract fun debtDao(): DebtDao

    abstract fun installmentDao(): InstallmentDao

    abstract fun annualBudgetDao(): AnnualBudgetDao

    // ---------- v1.4.0 PlatformRegistry 新架构 ----------
    abstract fun platformRegistryDao(): PlatformRegistryDao

    abstract fun pageSignatureDao(): PageSignatureDao

    abstract fun unknownPageDao(): UnknownPageDao

    // ---------- v1.4.2 误报反馈 ----------
    abstract fun recognitionFeedbackDao(): RecognitionFeedbackDao

    // ---------- v1.5.0 页面学习 ----------
    abstract fun manualCapturePageDao(): ManualCapturePageDao

    // ---------- v1.5.1 页面文字逐行标注 ----------
    abstract fun pageTextAnnotationDao(): PageTextAnnotationDao

    // ---------- v1.6.3 周期账单模板 / 发生记录 ----------
    abstract fun recurringDao(): RecurringDao

    abstract fun billTagCrossRefDao(): BillTagCrossRefDao
}
