package com.azu.bookkeeper.ui.quick

import com.azu.bookkeeper.ui.common.AuroraSelectPill
import com.azu.bookkeeper.ui.common.AuroraDialog
import com.azu.bookkeeper.ui.common.CuteTextField
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.azu.bookkeeper.automation.learning.AnnotationPositionTracker
import com.azu.bookkeeper.automation.learning.PageTextAnnotationUseCase
import com.azu.bookkeeper.automation.learning.TextAnnotationPolicy
import com.azu.bookkeeper.core.getOrNull
import com.azu.bookkeeper.domain.model.Category
import com.azu.bookkeeper.domain.model.CategoryKind
import com.azu.bookkeeper.domain.repository.BookRepository
import com.azu.bookkeeper.domain.repository.CategoryRepository
import com.azu.bookkeeper.domain.repository.SettingsRepository
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.CutePrimaryButton
import com.azu.bookkeeper.ui.theme.BookkeeperTheme
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import timber.log.Timber
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 识屏文字标注界面。
 *
 * 触发时机：
 * 1) 自动记账成功卡点「改一下」→ 先让用户按字段教它识别，保存后继续进入 BillEdit 编辑这笔；
 * 2) 主动识屏「有文字但抽不到金额」→ 同样进入本界面，用户标完即可存为下次识别依据。
 *
 * v1.5.6：从「每一行贴一个角色标签」改成「按数据库关键字段去识别结果里选」——
 * 界面按字段分组（金额 / 用途文字 / 商品 / 备注 / 用途分类 / 收支方向），每组列出识别到的行，
 * 用户从行里挑。金额、用途文字、用途分类、收支方向单选；商品、备注多选（选中顺序即拼接顺序）。
 * 每行显示时带行号，用户选的「第几行是什么」同时喂给进程内位置先验，下次同页面优先按该位置抽。
 *
 * 用途分类仍是软件里现有的支出分类（可现场「添加用途」建一个），选中的分类落库；
 * 用途行 / 商品行的词喂给用途反向词库，下次账单只写商品名也能反查到用途。
 */
class TextAnnotationActivity : ComponentActivity() {

    private var rawText: String = ""
    private var packageName: String = ""
    private var billId: Long = 0L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        rawText = intent.getStringExtra(EXTRA_RAW_TEXT).orEmpty()
        packageName = intent.getStringExtra(EXTRA_PACKAGE_NAME).orEmpty()
        billId = intent.getLongExtra(EXTRA_BILL_ID, 0L)
        if (rawText.isBlank()) {
            Toast.makeText(this, "没有识别到可标注的文字", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val entry = runCatching {
            EntryPointAccessors.fromApplication(application, TextAnnotationEntryPoint::class.java)
        }.getOrNull()
        if (entry == null) {
            Toast.makeText(this, "标注组件加载失败", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val lines = TextAnnotationPolicy.splitLines(rawText)
        setContent {
            BookkeeperTheme {
                AnnotationScreen(
                    lines = lines,
                    categoryRepository = entry.categoryRepository(),
                    settings = entry.settingsRepository(),
                    books = entry.bookRepository(),
                    onSave = { amount, purpose, remark, direction, purposeTagId, purposeTagName, goodsLines, lineRoles ->
                        save(
                            amount, purpose, remark, direction, purposeTagId, purposeTagName,
                            goodsLines, lineRoles
                        )
                    },
                    onSkip = { finish() }
                )
            }
        }
    }

    private fun save(
        amount: String,
        purpose: String,
        remark: String,
        direction: String,
        purposeTagId: Long,
        purposeTagName: String,
        goodsLines: List<String>,
        lineRoles: Map<Int, String>
    ) {
        // 用户是显式点进来标注的，不受全局识屏暂停影响（暂停只拦自动识别）。
        val useCase = runCatching {
            EntryPointAccessors.fromApplication(application, TextAnnotationEntryPoint::class.java)
                .annotationUseCase()
        }.getOrNull()
        if (useCase == null) {
            Toast.makeText(this, "标注组件加载失败", Toast.LENGTH_SHORT).show()
            return
        }
        // v1.5.8：区分「没标任何字段」与「真保存失败」——旧版一律「保存失败，请重试」，
        // 用户以为功能坏了。方向默认 EXPENSE，不计入「是否标了内容」。
        val hasAnyField = amount.isNotBlank() || purpose.isNotBlank() || remark.isNotBlank() ||
            goodsLines.any { it.isNotBlank() } || purposeTagId > 0L || purposeTagName.isNotBlank()
        if (!hasAnyField) {
            Toast.makeText(this, "请先至少选一行（金额/用途/商品/备注或用途分类）", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val ok = try {
                useCase.save(
                    packageName, rawText, amount, purpose, remark, direction,
                    purposeTagId, purposeTagName,
                    goodsLines = goodsLines,
                    lineRoles = lineRoles
                )
            } catch (t: Throwable) {
                Timber.w(t, "标注保存异常")
                false
            }
            Toast.makeText(
                this@TextAnnotationActivity,
                if (ok) "已记住这个页面的识别方式" else "保存失败，请稍后重试",
                Toast.LENGTH_SHORT
            ).show()
            if (ok) {
                if (billId > 0L) {
                    runCatching {
                        startActivity(
                            com.azu.bookkeeper.ui.navigation.AppEntryRouter.intentToBillEdit(
                                this@TextAnnotationActivity, billId
                            )
                        )
                    }
                }
                finish()
            }
        }
    }

    companion object {
        const val EXTRA_RAW_TEXT = "extra_annotation_raw_text"
        const val EXTRA_PACKAGE_NAME = "extra_annotation_package_name"
        const val EXTRA_BILL_ID = "extra_annotation_bill_id"

        fun intent(context: Context, rawText: String, packageName: String): Intent =
            intentForEdit(context, rawText, packageName, 0L)

        /** 从成功卡「改一下」进入：标注保存后继续编辑 [billId] 这笔账单。 */
        fun intentForEdit(
            context: Context, rawText: String, packageName: String, billId: Long
        ): Intent = Intent(context, TextAnnotationActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            .putExtra(EXTRA_RAW_TEXT, rawText)
            .putExtra(EXTRA_PACKAGE_NAME, packageName)
            .putExtra(EXTRA_BILL_ID, billId)
    }
}

@EntryPoint
@InstallIn(SingletonComponent::class)
interface TextAnnotationEntryPoint {
    fun annotationUseCase(): PageTextAnnotationUseCase
    fun categoryRepository(): CategoryRepository
    fun settingsRepository(): SettingsRepository
    fun bookRepository(): BookRepository
}

/** 标注页保存回调的完整字段集，避免 8 个位置参数在 lambda 里对错顺序。 */
private data class AnnotationDraft(
    val amount: String,
    val purpose: String,
    val remark: String,
    val direction: String,
    val purposeTagId: Long,
    val purposeTagName: String,
    val goodsLines: List<String>,
    val lineRoles: Map<Int, String>
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AnnotationScreen(
    lines: List<String>,
    categoryRepository: CategoryRepository,
    settings: SettingsRepository,
    books: BookRepository,
    onSave: (String, String, String, String, Long, String, List<String>, Map<Int, String>) -> Unit,
    onSkip: () -> Unit
) {
    var amountIndex by remember(lines) { mutableIntStateOf(-1) }
    var purposeIndex by remember(lines) { mutableIntStateOf(-1) }
    val goodsPicked = remember(lines) { mutableStateMapOf<Int, Boolean>() }
    val remarkPicked = remember(lines) { mutableStateMapOf<Int, Boolean>() }
    var direction by remember { mutableStateOf(TextAnnotationPolicy.DIRECTION_EXPENSE) }
    var bookId by remember { mutableLongStateOf(0L) }
    var categories by remember { mutableStateOf(emptyList<Category>()) }
    var selectedPurposeId by remember { mutableLongStateOf(0L) }
    var showAddPurpose by remember { mutableStateOf(false) }
    var newPurposeName by remember { mutableStateOf("") }
    val scope = rememberCoroutineScope()

    // 用途取默认账本里已有的分类；加载失败不阻断逐字段标注。
    LaunchedEffect(Unit) {
        val resolvedBookId = withContext(Dispatchers.IO) {
            settings.defaultBookId.first().takeIf { it > 0L }
                ?: books.findDefault().getOrNull()?.bookId
                ?: 0L
        }
        bookId = resolvedBookId
        if (resolvedBookId > 0L) {
            categories = withContext(Dispatchers.IO) {
                categoryRepository.observeByBook(resolvedBookId, CategoryKind.EXPENSE).first()
            }
        }
    }

    Scaffold(
        topBar = { TopAppBar(title = { Text("教它认这一页") }) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "每一行前面是它在屏幕上的位置。按下面的字段，从识别到的行里挑出对应的内容，下次同页面就能照着认。",
                style = MaterialTheme.typography.bodyMedium
            )

            FieldSection("1. 金额（选一行）") {
                LineChips(
                    lines = lines,
                    selectedIndex = amountIndex,
                    digitOnly = true,
                    onToggle = { i -> amountIndex = if (amountIndex == i) -1 else i }
                )
            }

            FieldSection("2. 用途文字（选一行，比如商户 / 商品名）") {
                LineChips(
                    lines = lines,
                    selectedIndex = purposeIndex,
                    onToggle = { i -> purposeIndex = if (purposeIndex == i) -1 else i }
                )
            }

            FieldSection("3. 商品 / 购买内容（可多选）") {
                MultiLineChips(lines, goodsPicked)
            }

            FieldSection("4. 备注（可多选，按顺序拼起来）") {
                MultiLineChips(lines, remarkPicked)
            }

            FieldSection("5. 这笔是支付还是收款？") {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    AuroraSelectPill(
                        text = "支付（花出去了）",
                        selected = direction == TextAnnotationPolicy.DIRECTION_EXPENSE,
                        onClick = { direction = TextAnnotationPolicy.DIRECTION_EXPENSE }
                    )
                    AuroraSelectPill(
                        text = "收款（收到钱）",
                        selected = direction == TextAnnotationPolicy.DIRECTION_INCOME,
                        onClick = { direction = TextAnnotationPolicy.DIRECTION_INCOME }
                    )
                }
            }

            FieldSection("6. 这笔算什么用途？") {
                Text(
                    "下面是软件里现有的用途（分类）。页面认不出用途时，就按你选的这个归类。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (categories.isEmpty()) {
                    Text(
                        text = "还没有用途分类。点「添加用途」建一个，比如「咖啡」「打车」。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        itemsIndexed(categories) { _, category ->
                            AuroraSelectPill(
                                text = category.name,
                                selected = selectedPurposeId == category.categoryId,
                                onClick = {
                                    selectedPurposeId = if (selectedPurposeId == category.categoryId) 0L else category.categoryId
                                }
                            )
                        }
                    }
                }
                CuteOutlinedButton(onClick = { showAddPurpose = true }) { Text("＋ 添加用途") }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CutePrimaryButton(
                    onClick = {
                        val draft = buildDraft(
                            lines, amountIndex, purposeIndex, goodsPicked, remarkPicked,
                            direction, selectedPurposeId, categories
                        )
                        onSave(
                            draft.amount, draft.purpose, draft.remark, draft.direction,
                            draft.purposeTagId, draft.purposeTagName, draft.goodsLines, draft.lineRoles
                        )
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("记住这个页面") }
                CuteOutlinedButton(onClick = onSkip, modifier = Modifier.weight(1f)) {
                    Text("不标注了")
                }
            }
        }
    }

    if (showAddPurpose) {
        AuroraDialog(
            onDismissRequest = { showAddPurpose = false },
            title = { Text("添加用途") },
            text = {
                CuteTextField(
                    value = newPurposeName,
                    onValueChange = { newPurposeName = it },
                    label = "用途名称",
                    placeholder = "例如：咖啡、打车、宠物",
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                CutePrimaryButton(
                    enabled = newPurposeName.isNotBlank() && bookId > 0L,
                    onClick = {
                        val name = newPurposeName.trim()
                        scope.launch {
                            val id = withContext(Dispatchers.IO) {
                                categoryRepository.insert(
                                    Category(bookId = bookId, kind = CategoryKind.EXPENSE, name = name)
                                ).getOrNull()
                            }
                            if (id != null) {
                                selectedPurposeId = id
                                categories = categories + Category(
                                    categoryId = id, bookId = bookId, kind = CategoryKind.EXPENSE, name = name
                                )
                                newPurposeName = ""
                                showAddPurpose = false
                            }
                        }
                    }
                ) { Text("添加并选中", maxLines = 1, softWrap = false) }
            },
            dismissButton = { CuteOutlinedButton(onClick = { showAddPurpose = false }) { Text("取消", maxLines = 1, softWrap = false) } }
        )
    }
}

/** 把各字段的勾选结果拼成保存草稿；同一行被多选字段同时选中时按 金额 > 用途 > 商品 > 备注 记位置。 */
private fun buildDraft(
    lines: List<String>,
    amountIndex: Int,
    purposeIndex: Int,
    goodsPicked: Map<Int, Boolean>,
    remarkPicked: Map<Int, Boolean>,
    direction: String,
    purposeTagId: Long,
    categories: List<Category>
): AnnotationDraft {
    val amount = lines.getOrNull(amountIndex).orEmpty()
    val purpose = lines.getOrNull(purposeIndex).orEmpty()
    val goodsIndexes = goodsPicked.filter { it.value }.keys.sorted()
    val remarkIndexes = remarkPicked.filter { it.value }.keys.sorted()
    val goodsLines = goodsIndexes.mapNotNull { lines.getOrNull(it) }
    val remark = remarkIndexes.joinToString(" · ") { lines.getOrNull(it).orEmpty() }
    val purposeTagName = categories.firstOrNull { it.categoryId == purposeTagId }?.name.orEmpty()

    val lineRoles = mutableMapOf<Int, String>()
    remarkIndexes.forEach { lineRoles[it] = AnnotationPositionTracker.ROLE_REMARK }
    goodsIndexes.forEach { lineRoles[it] = AnnotationPositionTracker.ROLE_GOODS }
    if (purposeIndex in lines.indices) lineRoles[purposeIndex] = AnnotationPositionTracker.ROLE_PURPOSE
    if (amountIndex in lines.indices) lineRoles[amountIndex] = AnnotationPositionTracker.ROLE_AMOUNT

    return AnnotationDraft(
        amount = amount, purpose = purpose, remark = remark, direction = direction,
        purposeTagId = purposeTagId, purposeTagName = purposeTagName,
        goodsLines = goodsLines, lineRoles = lineRoles
    )
}

@Composable
private fun FieldSection(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        content()
    }
}

@Composable
private fun LineChips(
    lines: List<String>,
    selectedIndex: Int,
    digitOnly: Boolean = false,
    onToggle: (Int) -> Unit
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(lines) { index, line ->
            val label = if (digitOnly) {
                TextAnnotationPolicy.amountDigits(line)?.let { "$it  (行${index + 1})" } ?: return@itemsIndexed
            } else {
                "行${index + 1} · ${line.take(16)}"
            }
            AuroraSelectPill(
                text = label,
                selected = selectedIndex == index,
                onClick = { onToggle(index) }
            )
        }
    }
}

@Composable
private fun MultiLineChips(lines: List<String>, picked: MutableMap<Int, Boolean>) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        itemsIndexed(lines) { index, line ->
            AuroraSelectPill(
                text = "行${index + 1} · ${line.take(16)}",
                selected = picked[index] == true,
                onClick = { picked[index] = picked[index] != true }
            )
        }
    }
}
