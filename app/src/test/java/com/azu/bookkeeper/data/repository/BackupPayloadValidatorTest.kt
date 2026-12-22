package com.azu.bookkeeper.data.repository

import com.azu.bookkeeper.data.local.db.entity.AccountEntity
import com.azu.bookkeeper.data.local.db.entity.BillEntity
import com.azu.bookkeeper.data.local.db.entity.BillTagCrossRef
import com.azu.bookkeeper.data.local.db.entity.BookEntity
import com.azu.bookkeeper.data.local.db.entity.DebtEntity
import com.azu.bookkeeper.data.local.db.entity.DebtRepaymentEntity
import com.azu.bookkeeper.data.local.db.entity.RefundEntity
import com.azu.bookkeeper.data.local.db.entity.ReimbursementEntity
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** R02：备份快照版本化、外键与余额一致性校验的纯 JVM 测试。 */
class BackupPayloadValidatorTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        prettyPrint = false
        isLenient = true
    }

    private fun basePayload() = BackupPayload(
        version = 2,
        exportedAt = 1_700_000_000_000L,
        books = listOf(BookEntity(bookId = 1L, name = "默认账本", isDefault = true)),
        accounts = listOf(
            AccountEntity(accountId = 10L, bookId = 1L, name = "现金", initialBalanceFen = 10_000L, balanceFen = 8_000L)
        ),
        bills = listOf(
            BillEntity(billId = 100L, bookId = 1L, billType = 0, amountFen = 2_000L, accountFrom = 10L, billTime = 1_700_000_000_000L)
        )
    )

    @Test fun consistentSnapshotPassesValidation() {
        assertEquals(emptyList<String>(), BackupPayloadValidator.validate(basePayload()))
    }

    @Test fun balanceMismatchIsRejected() {
        val payload = basePayload().copy(
            accounts = listOf(
                AccountEntity(accountId = 10L, bookId = 1L, name = "现金", initialBalanceFen = 10_000L, balanceFen = 9_000L)
            )
        )
        val issues = BackupPayloadValidator.validate(payload)
        assertTrue(issues.any { it.contains("余额") })
    }

    @Test fun danglingAccountReferenceIsRejected() {
        val payload = basePayload().copy(
            bills = listOf(
                BillEntity(billId = 100L, bookId = 1L, billType = 0, amountFen = 2_000L, accountFrom = 999L, billTime = 1_000L)
            ),
            accounts = emptyList()
        )
        val issues = BackupPayloadValidator.validate(payload)
        assertTrue(issues.any { it.contains("不存在的账户") })
    }

    @Test fun v2SectionsRelationsAreValidated() {
        val payload = basePayload().copy(
            refunds = listOf(RefundEntity(refundId = 1L, bookId = 1L, sourceBillId = 404L, amountFen = 500L, refundTime = 1_000L)),
            reimbursements = listOf(
                ReimbursementEntity(reimbursementId = 1L, bookId = 1L, title = "差旅", amountFen = 300L, sourceBillId = 100L)
            ),
            debts = listOf(DebtEntity(debtId = 1L, bookId = 1L, direction = 0, counterparty = "A", totalFen = 1000L)),
            debtRepayments = listOf(DebtRepaymentEntity(repaymentId = 1L, debtId = 77L, amountFen = 100L, repayTime = 1_000L)),
            billTagCrossRefs = listOf(BillTagCrossRef(billId = 100L, tagId = 55L))
        )
        val issues = BackupPayloadValidator.validate(payload)
        assertTrue(issues.any { it.contains("退款") && it.contains("不存在的账单") })
        assertTrue(issues.any { it.contains("还款") && it.contains("不存在的债务") })
        assertTrue(issues.any { it.contains("标签关联") })
    }

    @Test fun duplicatePrimaryKeysAreRejected() {
        val payload = basePayload().copy(
            bills = basePayload().bills + basePayload().bills.first()
        )
        val issues = BackupPayloadValidator.validate(payload)
        assertTrue(issues.any { it.contains("账单主键异常") })
    }

    @Test fun v2PayloadRoundTripsThroughJsonWithAllSections() {
        val payload = basePayload().copy(
            refunds = listOf(RefundEntity(refundId = 1L, bookId = 1L, sourceBillId = 100L, amountFen = 500L, refundTime = 1_000L)),
            attachmentManifest = listOf(
                BackupAttachment(kind = "bill_image", ownerId = 100L, path = "/data/cap_1.jpg", exists = false, sizeBytes = 0L)
            )
        )
        val restored = json.decodeFromString<BackupPayload>(json.encodeToString(payload))
        assertEquals(2, restored.version)
        assertEquals(payload.refunds, restored.refunds)
        assertEquals(payload.attachmentManifest, restored.attachmentManifest)
        assertEquals(emptyList<String>(), BackupPayloadValidator.validate(restored))
    }

    @Test fun legacyVersion1PayloadDecodesWithEmptyV2Sections() {
        // v1 备份只有基础字段；解码后 version=1、新增表全为空，恢复逻辑据此不清空新表。
        val v1 = """
            {"version":1,"exportedAt":123,"books":[{"bookId":1,"name":"默认账本","icon":"","description":"",
            "createdAt":1,"isDefault":true,"status":1}],
            "bills":[{"billId":100,"bookId":1,"billType":0,"amountFen":2000,"categoryId":0,"tagIdsJson":"[]",
            "accountFrom":10,"accountTo":0,"billTime":1700000000000,"remark":"","imagePathsJson":"[]",
            "cycleType":0,"cycleEndTime":0,"source":0,"captureType":-1,"captureImagePath":"",
            "ocrConfidence":0.0,"ocrRawText":"","sourcePackage":"","verifyStatus":0,"createAt":1,"updateAt":1}],
            "accounts":[{"accountId":10,"bookId":1,"name":"现金","type":7,"initialBalanceFen":10000,
            "balanceFen":8000,"icon":"","remark":"","enabled":true,"billDay":0,"dueDay":0,"reminderEnabled":false}]}
        """.trimIndent()
        val payload = json.decodeFromString<BackupPayload>(v1)
        assertEquals(1, payload.version)
        assertTrue(payload.refunds.isEmpty())
        assertTrue(payload.reimbursements.isEmpty())
        assertTrue(payload.recurringTemplates.isEmpty())
        assertTrue(payload.pageTextAnnotations.isEmpty())
        assertEquals(emptyList<String>(), BackupPayloadValidator.validate(payload))
        assertTrue(BackupRepositoryImpl.V2_ONLY_SECTIONS.isNotEmpty())
    }
}
