package com.azu.bookkeeper.data.local.db.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import com.azu.bookkeeper.domain.model.ReportRow
import com.azu.bookkeeper.data.local.db.entity.BillEntity
import com.azu.bookkeeper.data.local.db.entity.BillImageEntity
import kotlinx.coroutines.flow.Flow

/** 分类汇总投影（Data 层）。 */
data class CategorySum(
    @ColumnInfo(name = "categoryId") val categoryId: Long,
    @ColumnInfo(name = "totalFen") val totalFen: Long,
    @ColumnInfo(name = "count") val count: Int
)

/** 类型汇总投影（Data 层）。 */
data class TypeSum(
    @ColumnInfo(name = "billType") val billType: Int,
    @ColumnInfo(name = "totalFen") val totalFen: Long
)

/** 自然月收支合计投影（Data 层，v1.3.39 首页概览用）。 */
data class MonthSumRow(
    @ColumnInfo(name = "incomeFen") val incomeFen: Long,
    @ColumnInfo(name = "expenseFen") val expenseFen: Long
)

data class ExpenseSummary(val monthFen: Long, val todayFen: Long, val todayCount: Int)
data class LastExpense(val amountFen: Long, val remark: String)
data class TaggedBill(val billId: Long, val tagIdsJson: String)

// 数字数组精确匹配，含单元素、首尾元素以及带空格的导入值。避免标签 1 误命中 11。
private const val HAS_TAG =
    "instr(',' || trim(replace(tag_ids_json, ' ', ''), '[]') || ',', ',' || :tagId || ',') > 0"

@Dao
interface BillDao {

    @Query(
        "SELECT bill_time AS billTime, amount_fen AS amountFen, bill_type AS typeCode, " +
            "category_id AS categoryId, source AS sourceCode FROM bills WHERE book_id = :bookId " +
            "AND bill_time BETWEEN :startMillis AND :endMillis AND amount_fen > 0 " +
            "AND bill_type IN (0, 1) AND source != :excludedSource"
    )
    fun observeReportRows(
        bookId: Long, startMillis: Long, endMillis: Long, excludedSource: Int
    ): Flow<List<ReportRow>>


    @Query("SELECT * FROM bills WHERE book_id = :bookId ORDER BY bill_time DESC, bill_id DESC")
    fun observeByBook(bookId: Long): Flow<List<BillEntity>>

    /**
     * 首页分页（v1.3.39）。
     *
     * 旧实现 `observeByBook` 把整本账（可能几千条历史）全部读进内存再在 UI 层 take(30)，
     * 每次写库都要把全部 Entity 映射成 Domain（每行两次 JSON 解析），主线程收到的新列表
     * 也一直在变大——这是「记账后首页一顿」和滑动掉帧的主要来源。
     * 现在由 SQLite 直接按索引取最新 N 条，UI 层只持有可见窗口。
     *
     * `amount_fen > 0` 与展示层原来的过滤口径一致（0 元占位账单不展示）。
     */
    @Query(
        "SELECT * FROM bills WHERE book_id = :bookId AND amount_fen > 0 " +
            "ORDER BY bill_time DESC, bill_id DESC LIMIT :limit"
    )
    fun observeRecent(bookId: Long, limit: Int): Flow<List<BillEntity>>

    /**
     * 首页概览的自然月合计（v1.3.39）。
     *
     * 口径与旧 `sumInMonth` 完全一致：只统计真实收支，排除 0 值占位、余额校准
     * （`source = ADJUSTMENT`）与转账（按 bill_type 区分，天然不计入收/支）。
     * 由 SQLite 在 `index_bills_book_time` 上聚合，不再把整本账单读进内存求和。
     */
    @Query(
        "SELECT " +
            "COALESCE(SUM(CASE WHEN bill_type = 1 THEN amount_fen ELSE 0 END), 0) AS incomeFen, " +
            "COALESCE(SUM(CASE WHEN bill_type = 0 THEN amount_fen ELSE 0 END), 0) AS expenseFen " +
            "FROM bills WHERE book_id = :bookId AND amount_fen > 0 " +
            "AND `source` != :excludedSource " +
            "AND bill_time BETWEEN :startMillis AND :endMillis"
    )
    fun observeMonthTotals(
        bookId: Long,
        startMillis: Long,
        endMillis: Long,
        excludedSource: Int
    ): Flow<MonthSumRow>

    /**
     * 账单变更戳（v1.3.39）：任何增删改都会让 Room 失效本表并重跑这条查询。
     * 常驻通知只需要知道「变了」，不必为此订阅整本账单。
     */
    @Query("SELECT COUNT(*) FROM bills WHERE book_id = :bookId")
    fun observeCountByBook(bookId: Long): Flow<Int>

    @Query(
        "SELECT * FROM bills WHERE book_id = :bookId AND bill_time BETWEEN :startMillis AND :endMillis " +
            "ORDER BY bill_time DESC, bill_id DESC LIMIT :limit OFFSET :offset"
    )
    suspend fun queryPaged(
        bookId: Long,
        startMillis: Long,
        endMillis: Long,
        limit: Int,
        offset: Int
    ): List<BillEntity>

    @Query(
        "SELECT * FROM bills WHERE book_id = :bookId AND bill_time BETWEEN :startMillis AND :endMillis " +
            "ORDER BY bill_time DESC, bill_id DESC"
    )
    suspend fun findByTimeRange(bookId: Long, startMillis: Long, endMillis: Long): List<BillEntity>

    @Query(
        "SELECT * FROM bills WHERE book_id = :bookId AND amount_fen = :amount AND bill_type = :type " +
            "AND bill_time BETWEEN :start AND :end"
    )
    suspend fun receiptCandidates(
        bookId: Long, amount: Long, type: Int, start: Long, end: Long
    ): List<BillEntity>

    @Query("SELECT COUNT(*) FROM bills WHERE book_id = :bookId AND bill_time BETWEEN :startMillis AND :endMillis")
    suspend fun countByTimeRange(bookId: Long, startMillis: Long, endMillis: Long): Int

    // 动态详情的首帧可能没有交易时间。只比较最近写入的少量行，避免按 create_at 全表扫描。
    @Query("SELECT * FROM (SELECT * FROM bills ORDER BY bill_id DESC LIMIT 64) " +
        "WHERE book_id = :bookId AND amount_fen = :amount AND bill_type = :type " +
        "AND source_package = :pkg AND create_at BETWEEN :start AND :end")
    suspend fun recentScreenReceipts(bookId: Long, amount: Long, type: Int, pkg: String, start: Long, end: Long): List<BillEntity>

    @Query("SELECT * FROM bills WHERE book_id = :bookId AND amount_fen = :amount " +
        "AND bill_type = :type AND instr(ocr_raw_text, :reference) > 0 ORDER BY bill_time DESC, bill_id DESC LIMIT 5")
    suspend fun byReceiptReference(bookId: Long, amount: Long, type: Int, reference: String): List<BillEntity>

    @Query("SELECT * FROM bills WHERE bill_id = :billId")
    suspend fun findById(billId: Long): BillEntity?

    @Query(
        "SELECT category_id FROM bills WHERE book_id = :bookId AND category_id > 0 AND " + HAS_TAG +
            " ORDER BY bill_time DESC, bill_id DESC LIMIT 1"
    )
    suspend fun findRecentCategoryIdByTag(bookId: Long, tagId: Long): Long?

    @Query("SELECT bill_id AS billId, tag_ids_json AS tagIdsJson FROM bills WHERE book_id = :bookId AND " + HAS_TAG)
    suspend fun taggedBills(bookId: Long, tagId: Long): List<TaggedBill>

    @Query("UPDATE bills SET tag_ids_json = :tags WHERE bill_id = :billId")
    suspend fun updateTags(billId: Long, tags: String)

    /** 常驻通知只扫一次本月支出，日合计与笔数共用同一快照。 */
    @Query(
        "SELECT COALESCE(SUM(amount_fen), 0) AS monthFen, " +
            "COALESCE(SUM(CASE WHEN bill_time BETWEEN :dayStart AND :dayEnd THEN amount_fen END), 0) AS todayFen, " +
            "COUNT(CASE WHEN bill_time BETWEEN :dayStart AND :dayEnd THEN 1 END) AS todayCount " +
            "FROM bills WHERE book_id = :bookId AND bill_type = 0 AND amount_fen > 0 " +
            "AND source != :excludedSource AND bill_time BETWEEN :monthStart AND :monthEnd"
    )
    suspend fun expenseSummary(
        bookId: Long, monthStart: Long, monthEnd: Long, dayStart: Long, dayEnd: Long, excludedSource: Int
    ): ExpenseSummary

    @Query(
        "SELECT amount_fen AS amountFen, remark FROM bills WHERE book_id = :bookId AND bill_type = 0 " +
            "AND amount_fen > 0 AND source != :excludedSource AND bill_time BETWEEN :startMillis AND :endMillis " +
            "ORDER BY bill_time DESC, bill_id DESC LIMIT 1"
    )
    suspend fun lastExpenseBetween(
        bookId: Long, startMillis: Long, endMillis: Long, excludedSource: Int
    ): LastExpense?

    /**
     * 全局去重键查询（架构 §4 关键契约，R05 起补齐方向与转入账户）：
     * 账本 + 秒级 bill_time + 金额分 + 收支类型 + 转出账户 + 转入账户 + 归一化备注。
     */
    @Query(
        "SELECT * FROM bills WHERE book_id = :bookId AND bill_time = :billTime " +
            "AND amount_fen = :amountFen AND bill_type = :billType " +
            "AND account_from = :accountFrom AND account_to = :accountTo " +
            "AND remark = :remark LIMIT 1"
    )
    suspend fun findDuplicate(
        bookId: Long,
        billTime: Long,
        amountFen: Long,
        accountFrom: Long,
        remark: String,
        billType: Int,
        accountTo: Long
    ): BillEntity?

    /**
     * 短信源 ±180s 容差去重：刻意不含 remark，避免短信文案中的商户简称差异导致漏判。
     * 表名使用本工程实际表名 bills（架构增量稿写作 bill_entity，仅命名差异）。
     */
    @Query(
        "SELECT * FROM bills WHERE book_id = :bookId AND amount_fen = :amountFen " +
            "AND account_from = :accountFrom AND bill_time BETWEEN :start AND :end " +
            "ORDER BY bill_time DESC, bill_id DESC LIMIT 1"
    )
    suspend fun findDuplicateInTimeRange(
        bookId: Long,
        amountFen: Long,
        accountFrom: Long,
        start: Long,
        end: Long
    ): BillEntity?

    /**
     * 疑似重复提醒：统计同账本 + 同商户（remark，调用方需先归一化）+ 同金额，
     * 且 bill_time 不早于 sinceMillis 的账单条数。
     *
     * 用途：去重命中时不直接丢弃，先看近期已存在几笔——达到 2 笔时本次将是第 3 笔，
     * 视为「疑似重复」转人工校验（用户可能确实连续消费了 3 笔相同金额）。
     */
    @Query(
        "SELECT COUNT(*) FROM bills WHERE book_id = :bookId AND remark = :merchant " +
            "AND amount_fen = :amountFen AND bill_time >= :sinceMillis"
    )
    suspend fun countRecentSameAmountMerchant(
        bookId: Long,
        merchant: String,
        amountFen: Long,
        sinceMillis: Long
    ): Int

    @Query(
        "SELECT category_id AS categoryId, SUM(amount_fen) AS totalFen, COUNT(*) AS count " +
            "FROM bills WHERE book_id = :bookId AND bill_type = :billType AND `source` != :excludedSource " +
            "AND bill_time BETWEEN :startMillis AND :endMillis GROUP BY category_id"
    )
    suspend fun sumByCategory(
        bookId: Long,
        billType: Int,
        startMillis: Long,
        endMillis: Long,
        excludedSource: Int
    ): List<CategorySum>

    @Query(
        "SELECT bill_type AS billType, SUM(amount_fen) AS totalFen FROM bills " +
            "WHERE book_id = :bookId AND `source` != :excludedSource " +
            "AND bill_time BETWEEN :startMillis AND :endMillis GROUP BY bill_type"
    )
    suspend fun sumByType(
        bookId: Long,
        startMillis: Long,
        endMillis: Long,
        excludedSource: Int
    ): List<TypeSum>

    @Query("SELECT * FROM bills WHERE book_id = :bookId AND `source` = :source ORDER BY bill_time DESC, bill_id DESC")
    suspend fun findBySource(bookId: Long, source: Int): List<BillEntity>

    @Query("SELECT * FROM bills WHERE book_id = :bookId ORDER BY bill_time DESC, bill_id DESC")
    suspend fun findAllByBook(bookId: Long): List<BillEntity>

    @Query("SELECT * FROM bills")
    suspend fun getAll(): List<BillEntity>

    @Query("SELECT COUNT(*) FROM bills WHERE account_from = :accountId OR account_to = :accountId")
    suspend fun countByAccount(accountId: Long): Int

    @Query("UPDATE bills SET category_id = :newCategoryId WHERE category_id = :oldCategoryId")
    suspend fun migrateCategory(oldCategoryId: Long, newCategoryId: Long)

    @Query("SELECT * FROM bill_images")
    suspend fun getAllImages(): List<BillImageEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertImages(images: List<BillImageEntity>)

    @Query("DELETE FROM bill_images")
    suspend fun deleteAllImages()

    @Query("SELECT COUNT(*) FROM bills WHERE book_id = :bookId")
    suspend fun countByBook(bookId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(bill: BillEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(bills: List<BillEntity>): List<Long>

    /** R03：返回实际影响行数，调用方必须在事务内校验恰好为 1，否则回滚且不调整余额。 */
    @Update
    suspend fun update(bill: BillEntity): Int

    /** R03：返回实际删除行数，0 表示并发下已被别的操作删掉，不得再次回滚余额。 */
    @Query("DELETE FROM bills WHERE bill_id = :billId")
    suspend fun deleteById(billId: Long): Int

    @Query("DELETE FROM bills WHERE book_id = :bookId")
    suspend fun deleteAllByBook(bookId: Long)

    @Query("DELETE FROM bills")
    suspend fun deleteAll()
}
