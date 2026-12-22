package com.azu.bookkeeper.ui.bill

import androidx.lifecycle.SavedStateHandle
import com.azu.bookkeeper.automation.learning.PageTextAnnotationUseCase
import com.azu.bookkeeper.automation.verify.VerificationController
import com.azu.bookkeeper.core.Result
import com.azu.bookkeeper.domain.model.Account
import com.azu.bookkeeper.domain.model.Bill
import com.azu.bookkeeper.domain.model.BillSource
import com.azu.bookkeeper.domain.model.BillType
import com.azu.bookkeeper.domain.model.Book
import com.azu.bookkeeper.domain.model.CaptureType
import com.azu.bookkeeper.domain.model.Category
import com.azu.bookkeeper.domain.model.CategoryKind
import com.azu.bookkeeper.domain.model.CycleType
import com.azu.bookkeeper.domain.model.VerifyStatus
import com.azu.bookkeeper.domain.repository.AccountRepository
import com.azu.bookkeeper.domain.repository.BillRepository
import com.azu.bookkeeper.domain.repository.BookRepository
import com.azu.bookkeeper.domain.repository.CategoryRepository
import com.azu.bookkeeper.domain.repository.RecurringRepository
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.domain.usecase.bill.AddBillUseCase
import com.azu.bookkeeper.domain.usecase.bill.UpdateBillUseCase
import com.azu.bookkeeper.domain.usecase.quick.QuickCaptureUseCase
import com.azu.bookkeeper.ui.navigation.Screen
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * R08：编辑自动入账账单只改金额，仍保留来源包名/原文/截图路径/校对状态，并能继续查标注；
 * R04：保存账单后同步周期模板（新建账单以返回的 id 登记锚点）。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class BillEditViewModelTest {

    private val bookRepository = mockk<BookRepository>()
    private val categoryRepository = mockk<CategoryRepository>()
    private val accountRepository = mockk<AccountRepository>()
    private val settings = mockk<SettingsRepository>()
    private val billRepository = mockk<BillRepository>()
    private val addBillUseCase = mockk<AddBillUseCase>()
    private val updateBillUseCase = mockk<UpdateBillUseCase>()
    private val quickCaptureUseCase = mockk<QuickCaptureUseCase>()
    private val verificationController = mockk<VerificationController>(relaxed = true)
    private val annotationUseCase = mockk<PageTextAnnotationUseCase>()
    private val recurringRepository = mockk<RecurringRepository>()

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        coEvery { bookRepository.observeAll() } returns flowOf(listOf(Book(bookId = 1L, name = "默认", isDefault = true)))
        coEvery { settings.defaultBookId } returns flowOf(1L)
        coEvery { accountRepository.observeAll(any()) } returns flowOf(
            listOf(Account(accountId = 7L, bookId = 1L, name = "微信"))
        )
        coEvery { categoryRepository.observeByBook(any(), any()) } returns flowOf(
            listOf(Category(categoryId = 3L, bookId = 1L, kind = CategoryKind.EXPENSE, name = "餐饮"))
        )
        coEvery { annotationUseCase.findForPage(any(), any()) } returns null
        coEvery { addBillUseCase.validate(any()) } returns null
        coEvery { recurringRepository.syncFromBill(any(), any()) } returns Result.Success(Unit)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(billId: Long? = null): BillEditViewModel {
        val args = if (billId != null) mapOf<String, Any>(Screen.ARG_BILL_ID to billId) else emptyMap()
        return BillEditViewModel(
            savedStateHandle = SavedStateHandle(args),
            billRepository = billRepository,
            addBillUseCase = addBillUseCase,
            updateBillUseCase = updateBillUseCase,
            quickCaptureUseCase = quickCaptureUseCase,
            verificationController = verificationController,
            bookRepository = bookRepository,
            categoryRepository = categoryRepository,
            accountRepository = accountRepository,
            settings = settings,
            annotationUseCase = annotationUseCase,
            recurringRepository = recurringRepository
        )
    }

    @Test
    fun editingAmountKeepsRecognitionContextAndFindsAnnotation() = runTest {
        val rawText = "微信支付\n瑞幸咖啡\n-9.90"
        val existing = Bill(
            billId = 7L,
            bookId = 1L,
            billType = BillType.EXPENSE,
            amountFen = 990L,
            categoryId = 3L,
            accountFrom = 7L,
            billTime = 1_700_000_000_000L,
            remark = "瑞幸咖啡",
            cycleType = CycleType.NONE,
            cycleEndTime = 0L,
            source = BillSource.AUTO_CAPTURE,
            captureType = CaptureType.ACCESSIBILITY_TEXT,
            captureImagePath = "/data/captures/cap_1.jpg",
            ocrConfidence = 0.93f,
            ocrRawText = rawText,
            sourcePackage = "com.tencent.mm",
            verifyStatus = VerifyStatus.AUTO_PASSED,
            createAt = 111L,
            updateAt = 222L
        )
        coEvery { billRepository.getBill(7L) } returns Result.Success(existing)
        val saved = slot<Bill>()
        coEvery { updateBillUseCase.invoke(capture(saved)) } returns Result.Success(Unit)

        val vm = viewModel(billId = 7L)
        // 初始化后应已用原包名 + 原文查到标注入口
        coVerify { annotationUseCase.findForPage("com.tencent.mm", rawText) }
        assertTrue(vm.uiState.value.annotationLines.contains("瑞幸咖啡"))

        vm.setAmount("12.80")
        vm.save { }
        coVerify(exactly = 1) { updateBillUseCase.invoke(any()) }

        val updated = saved.captured
        assertEquals(1280L, updated.amountFen)
        assertEquals("com.tencent.mm", updated.sourcePackage)
        assertEquals(rawText, updated.ocrRawText)
        assertEquals(CaptureType.ACCESSIBILITY_TEXT, updated.captureType)
        assertEquals("/data/captures/cap_1.jpg", updated.captureImagePath)
        assertEquals(0.93f, updated.ocrConfidence)
        assertEquals(111L, updated.createAt)
        assertEquals(BillSource.AUTO_CAPTURE, updated.source)
        assertEquals(VerifyStatus.USER_CORRECTED, updated.verifyStatus)
        // 编辑保存后也同步周期模板（未改周期时保持不重复，不生成模板）
        coVerify { recurringRepository.syncFromBill(7L, any()) }
    }

    @Test
    fun creatingRecurringBillSyncsTemplateWithNewId() = runTest {
        val added = slot<Bill>()
        coEvery { addBillUseCase.invoke(capture(added)) } returns Result.Success(55L)
        val synced = slot<Bill>()
        coEvery { recurringRepository.syncFromBill(55L, capture(synced)) } returns Result.Success(Unit)

        val vm = viewModel()
        vm.setAmount("15")
        vm.setCycle(CycleType.DAILY)
        var savedId = -1L
        vm.save { savedId = it }

        assertEquals(55L, savedId)
        assertEquals(CycleType.DAILY, added.captured.cycleType)
        assertEquals(0L, added.captured.cycleEndTime)
        assertEquals(55L, synced.captured.billId)
        assertEquals(CycleType.DAILY, synced.captured.cycleType)
    }
}
