package com.azu.bookkeeper.ui.quick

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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.lifecycleScope
import com.azu.bookkeeper.automation.learning.PageTextAnnotationUseCase
import com.azu.bookkeeper.automation.learning.TextAnnotationPolicy
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.CutePrimaryButton
import com.azu.bookkeeper.ui.theme.BookkeeperTheme
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.components.SingletonComponent
import kotlinx.coroutines.launch

/**
 * v1.5.1：识屏文字逐行标注界面。
 *
 * 触发时机（v1.5.2 改：从「记错了」挪到「编辑」）：
 * 1) 自动记账成功卡点「改一下」→ 先列出识别文字让用户标哪行是金额/用途/备注、是支付还是收款，
 *    保存后继续进入 BillEdit 编辑这笔；点「记错了」不再进本界面；
 * 2) 主动识屏「有文字但抽不到金额」→ 同样进入本界面，用户标完即可存为下次识别依据。
 *
 * 每行四个互斥单选：金额 / 用途 / 备注 / 不用。方向二选一：支付 / 收款。
 * 保存后写 page_text_annotations（含原文），供下次同页面识别与配置文件导出。
 */
class TextAnnotationActivity : ComponentActivity() {

    private var rawText: String = ""
    private var packageName: String = ""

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
        val lines = TextAnnotationPolicy.splitLines(rawText)
        setContent {
            BookkeeperTheme {
                AnnotationScreen(
                    lines = lines,
                    onSave = { amount, purpose, remark, direction ->
                        save(amount, purpose, remark, direction)
                    },
                    onSkip = { finish() }
                )
            }
        }
    }

    /** >0 表示标注完还要继续编辑这笔已入账账单（v1.5.2「点编辑复用标注流程」）。 */
    private var billId: Long = 0L

    private fun save(amount: String, purpose: String, remark: String, direction: String) {
        // 用户是显式点进来标注的，不受全局识屏暂停影响（暂停只拦自动识别）。
        val entry = runCatching {
            EntryPointAccessors.fromApplication(
                application, TextAnnotationEntryPoint::class.java
            )
        }.getOrNull()
        val useCase = runCatching { entry?.annotationUseCase() }.getOrNull()
        if (useCase == null) {
            Toast.makeText(this, "标注组件加载失败", Toast.LENGTH_SHORT).show()
            return
        }
        lifecycleScope.launch {
            val ok = useCase.save(packageName, rawText, amount, purpose, remark, direction)
            Toast.makeText(
                this@TextAnnotationActivity,
                if (ok) "已记住这个页面的识别方式" else "保存失败，请重试",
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
}

private enum class LineRole { NONE, AMOUNT, PURPOSE, REMARK }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AnnotationScreen(
    lines: List<String>,
    onSave: (String, String, String, String) -> Unit,
    onSkip: () -> Unit
) {
    val roles = remember(lines) { mutableStateMapOf<Int, LineRole>() }
    var direction by remember { mutableStateOf(TextAnnotationPolicy.DIRECTION_EXPENSE) }

    Scaffold(
        topBar = {
            TopAppBar(title = { Text("教它认这一页") })
        }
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
                "点每一行右边的标签，告诉它这行是什么。下次同样的页面就会照你说的认。",
                style = MaterialTheme.typography.bodyMedium
            )
            Text("1. 逐行标注", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            lines.forEachIndexed { index, line ->
                val role = roles[index] ?: LineRole.NONE
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f))
                        .border(1.dp, MaterialTheme.colorScheme.outline.copy(alpha = 0.3f), RoundedCornerShape(12.dp))
                        .padding(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = line,
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium
                    )
                    RoleChips(selected = role) { newRole ->
                        roles[index] = newRole
                    }
                }
            }
            Text("2. 这笔是支付还是收款？", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = direction == TextAnnotationPolicy.DIRECTION_EXPENSE,
                    onClick = { direction = TextAnnotationPolicy.DIRECTION_EXPENSE },
                    label = { Text("支付（花出去了）") }
                )
                FilterChip(
                    selected = direction == TextAnnotationPolicy.DIRECTION_INCOME,
                    onClick = { direction = TextAnnotationPolicy.DIRECTION_INCOME },
                    label = { Text("收款（收到钱）") }
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                CutePrimaryButton(
                    onClick = {
                        val amount = roles.entries.firstOrNull { it.value == LineRole.AMOUNT }
                            ?.key?.let { lines.getOrNull(it) }.orEmpty()
                        val purpose = roles.entries.firstOrNull { it.value == LineRole.PURPOSE }
                            ?.key?.let { lines.getOrNull(it) }.orEmpty()
                        val remark = roles.entries.firstOrNull { it.value == LineRole.REMARK }
                            ?.key?.let { lines.getOrNull(it) }.orEmpty()
                        onSave(amount, purpose, remark, direction)
                    },
                    modifier = Modifier.weight(1f)
                ) { Text("记住这个页面") }
                CuteOutlinedButton(onClick = onSkip, modifier = Modifier.weight(1f)) {
                    Text("不标注了")
                }
            }
        }
    }
}

@Composable
private fun RoleChips(selected: LineRole, onSelect: (LineRole) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        val options = listOf(
            LineRole.AMOUNT to "金额",
            LineRole.PURPOSE to "用途",
            LineRole.REMARK to "备注",
            LineRole.NONE to "不用"
        )
        options.forEach { (role, label) ->
            FilterChip(
                selected = selected == role,
                onClick = { onSelect(role) },
                label = { Text(label) },
                colors = FilterChipDefaults.filterChipColors()
            )
        }
    }
}
