package com.azu.bookkeeper.domain.usecase.feedback

import com.azu.bookkeeper.automation.feedback.PageFingerprint
import com.azu.bookkeeper.core.AppError
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.data.local.db.dao.RecognitionFeedbackDao
import com.azu.bookkeeper.data.local.db.entity.RecognitionFeedbackEntity
import com.azu.bookkeeper.domain.usecase.bill.DeleteBillUseCase
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** 「记错了」上报用例：删除前置、失败不污染反馈、错误码与字段透传。 */
class ReportMisrecordUseCaseTest {

    private val deleteBill = mockk<DeleteBillUseCase>()
    private val feedbackDao = mockk<RecognitionFeedbackDao>(relaxed = true)
    private val useCase = ReportMisrecordUseCase(deleteBill, feedbackDao)

    private fun request(
        billId: Long = 100L,
        packageName: String = "com.tencent.mm",
        rawText: String = "微信支付 12.00 元",
        sourcePage: String = "overlay_success",
        signatureId: String = "sig-1",
        platformId: String = "wechat",
        eventTime: Long = 1_760_000_000_000L,
        appVersion: String = "1.4.2"
    ) = MisrecordRequest(
        billId = billId,
        packageName = packageName,
        rawText = rawText,
        sourcePage = sourcePage,
        signatureId = signatureId,
        platformId = platformId,
        eventTime = eventTime,
        appVersion = appVersion
    )

    @Before
    fun setUp() {
        coEvery { deleteBill(any()) } returns Result.Success(Unit)
        coEvery { feedbackDao.insert(any()) } returns 1L
    }

    private fun capturedFeedback(): RecognitionFeedbackEntity {
        val slot = slot<RecognitionFeedbackEntity>()
        coVerify(exactly = 1) { feedbackDao.insert(capture(slot)) }
        return slot.captured
    }

    @Test
    fun `正常路径删除账单并写入一条反馈`() = runBlocking {
        val result = useCase(request())

        assertTrue(result is Result.Success)
        coVerify(exactly = 1) { deleteBill(100L) }
        coVerify(exactly = 1) { feedbackDao.insert(any()) }
    }

    @Test
    fun `删除失败时不写反馈并透传删除错误`() = runBlocking {
        coEvery { deleteBill(100L) } returns Result.Error(
            AppError.Database(code = "E_DELETE_TEST", userMessage = "删除失败")
        )

        val result = useCase(request())

        assertTrue(result is Result.Error)
        assertEquals("E_DELETE_TEST", (result as Result.Error).error.code)
        coVerify(exactly = 1) { deleteBill(100L) }
        coVerify(exactly = 0) { feedbackDao.insert(any()) }
    }

    @Test
    fun `非法账单ID返回E_FB_001且不调删除不写反馈`() = runBlocking {
        for (id in listOf(0L, -1L)) {
            val result = useCase(request(billId = id))

            assertTrue(result is Result.Error)
            val error = (result as Result.Error).error
            assertEquals("E_FB_001", error.code)
            assertEquals("账单不存在", error.userMessage)
        }
        coVerify(exactly = 0) { deleteBill(any()) }
        coVerify(exactly = 0) { feedbackDao.insert(any()) }
    }

    @Test
    fun `确认弹窗未入账时只写反馈不删账单`() = runBlocking {
        val result = useCase(
            request(billId = 0L, sourcePage = "verify_confirm").copy(deleteRecordedBill = false)
        )

        assertTrue(result is Result.Success)
        coVerify(exactly = 0) { deleteBill(any()) }
        val feedback = capturedFeedback()
        assertEquals(0L, feedback.billId)
        assertEquals("verify_confirm", feedback.sourcePage)
        assertEquals(PageFingerprint.of("com.tencent.mm", "微信支付 12.00 元"), feedback.pageHash)
        assertEquals("wrong", feedback.feedbackType)
    }

    @Test
    fun `指纹取PageFingerprint归一化值而非原文`() = runBlocking {
        val raw = "  微信支付  12.00元  "

        useCase(request(rawText = raw))

        val feedback = capturedFeedback()
        assertEquals(PageFingerprint.of("com.tencent.mm", raw), feedback.pageHash)
        assertNotEquals(raw, feedback.pageHash)
    }

    @Test
    fun `sourcePage按调用方传入原样透传`() = runBlocking {
        useCase(request(sourcePage = "verify_dialog"))

        assertEquals("verify_dialog", capturedFeedback().sourcePage)
    }

    @Test
    fun `写入反馈异常时返回E_FB_002且说明账单已删除`() = runBlocking {
        coEvery { feedbackDao.insert(any()) } throws RuntimeException("disk full")

        val result = useCase(request())

        assertTrue(result is Result.Error)
        val error = (result as Result.Error).error
        assertEquals("E_FB_002", error.code)
        assertTrue(error.userMessage.contains("删除"))
        assertTrue(error.userMessage.contains("反馈写入失败"))
        coVerify(exactly = 1) { deleteBill(100L) }
        coVerify(exactly = 1) { feedbackDao.insert(any()) }
    }

    @Test
    fun `反馈类型固定为wrong`() = runBlocking {
        useCase(request())

        assertEquals("wrong", capturedFeedback().feedbackType)
    }

    @Test
    fun `反馈实体写入全部结构化字段`() = runBlocking {
        useCase(
            request(
                signatureId = "sig-xyz",
                platformId = "wechat-pay",
                eventTime = 1_760_000_000_123L,
                appVersion = "1.4.2"
            )
        )

        val feedback = capturedFeedback()
        assertEquals(100L, feedback.billId)
        assertEquals("com.tencent.mm", feedback.packageName)
        assertEquals("sig-xyz", feedback.signatureId)
        assertEquals("wechat-pay", feedback.platformId)
        assertEquals(1_760_000_000_123L, feedback.eventTime)
        assertEquals("1.4.2", feedback.appVersion)
        assertEquals(0L, feedback.rowId)
    }
}
