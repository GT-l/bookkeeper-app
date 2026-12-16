package com.azu.bookkeeper.ui.settings

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.azu.bookkeeper.BuildConfig
import com.azu.bookkeeper.ui.common.AppTopBar
import com.azu.bookkeeper.ui.common.CuteOutlinedButton
import com.azu.bookkeeper.ui.common.SoftCard

/**
 * 关于与更新介绍。
 *
 * 之前「关于」只是一个跳转项，用户看不到版本和更新内容；反馈问题时还得自己找版本号。
 * 这里把版本、最近几版改了什么、数据存哪、权限用来干嘛一次讲清，并给一个「复制版本信息」按钮，
 * 反馈时直接粘贴即可。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AboutScreen() {
    val context = LocalContext.current
    val updateViewModel: AboutViewModel = hiltViewModel()
    val updateState by updateViewModel.ui.collectAsState()
    val pickApkLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.GetContent()
    ) { uri: Uri? -> if (uri != null) updateViewModel.installLocalApk(uri) }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = { AppTopBar(title = "关于", subtitle = "少花点儿 · 本地记账") }
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { Header() }

            item {
                UpdateCard(
                    state = updateState,
                    onCheck = updateViewModel::checkForUpdate,
                    onOpenBrowser = updateViewModel::openInBrowser,
                    onPickLocal = { pickApkLauncher.launch("application/vnd.android.package-archive") }
                )
            }

            item {
                SoftCard(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "更新介绍",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        ChangelogRow(
                            version = "v1.5.7 · 最新",
                            items = listOf(
                                "修好「越用越准」：上次标注学的位置和用途词以前重启就丢，现在从你保存过的标注自动重建，重启照样认得",
                                "备注和商品多选以前没真正存下来，标了等于白标；现在逐段校验后正确保存",
                                "位置不用额外的数据库字段，是从标注行在原文的位置算出来的；你的标注文字和分类仍只存本机"
                            )
                        )
                        ChangelogRow(
                            version = "v1.5.6",
                            items = listOf(
                                "标注页改成按字段教它：从识别结果里挑出金额、用途文字、商品、备注、用途分类和收支方向",
                                "商品和备注可以多选，按你挑的顺序拼起来；金额、用途、方向单选",
                                "标注时记住每行的位置，页面文案微调、文字对不上时也能按位置认出来",
                                "用途识别加文字双向优化：既看分类名，也用你标注过的商品 / 用途词反查，认不出用途更少了"
                            )
                        )
                        ChangelogRow(
                            version = "v1.5.5",
                            items = listOf(
                                "其他支出明细新增「自动分类」：按页面标注、历史同类、规则和分类名重新识别用途",
                                "识别结果逐条列出，可单条取消，确认后应用并记住你的标注",
                                "剩余未识别的账单支持多选后快速添加到同一用途",
                                "没有的用途可现场「＋ 新建用途」，自动建支出分类并归类",
                                "报销管理新增快速操作：按整时间段 / 整用途圈选后批量提交、到账、驳回或删除"
                            )
                        )
                        ChangelogRow(
                            version = "v1.5.4",
                            items = listOf(
                                "标注页的用途改成软件里现有的分类，可现场新增用途",
                                "识别金额候选只留数值，-5.95 这类负数去符号后可直接填入",
                                "主动识屏改看「上级页 + 当前页」联合判定，避免新订单这类通用页认错",
                                "刷抖音视频时不再把别人晒的订单截图记成自己的账",
                                "后台被系统静默杀死后，再打开会明确提示并当场复查无障碍"
                            )
                        )
                        ChangelogRow(
                            version = "v1.5.3",
                            items = listOf(
                                "编辑备注时可多选识屏文字：点几条拼几条，再点一次取消",
                                "订单用途识别：优先用你标注过的用途标签，再匹配账本里自建的标签",
                                "标注页新增「用途标签」：显示你建的标签，可现场添加并选中",
                                "关于页跟上当前版本，不再停留在 v1.4.2"
                            )
                        )
                        ChangelogRow(
                            version = "v1.5.2",
                            items = listOf(
                                "「记错了」一步到位：直接删账并记负反馈，不再弹逐行标注",
                                "逐行标注改挂在「改一下」，保存后直接进编辑页",
                                "弹窗停留时间缩短；「忽略」改成「这次不记」/「知道了」",
                                "已登记退款 / 报销的订单不再出现在最近三十条",
                                "识图结果两列全展示，备注区也有一份；保存后刷新通知与小组件金额",
                                "主动识屏先查无障碍；夜间被杀后 15 分钟低频自检拉起服务"
                            )
                        )
                        ChangelogRow(
                            version = "v1.5.1",
                            items = listOf(
                                "识屏失败先截图 OCR；仍无文字时明确提示「该页面无法自动记账」",
                                "识别到文字但抽不到金额时，逐行标注金额 / 用途 / 备注 / 方向",
                                "标注记住页面指纹，下次同页面照你标的识别，并可导出配置文件"
                            )
                        )
                        ChangelogRow(
                            version = "v1.5.0",
                            items = listOf(
                                "通知栏识屏主动收起面板，读不到时直接识别面板后面的窗口",
                                "手动识屏页面学习：同页累计 3 次后自动记账，90 天无活动自动清理"
                            )
                        )
                        ChangelogRow(
                            version = "v1.4.2",
                            items = listOf(
                                "识别错了当场删：成功提示卡新增「记错了」，删账单并回灌负反馈",
                                "自适应判定：滑动窗口 + 分层处置 + 7天恢复，误报多的页面转人工确认",
                                "页面指纹归一化：同页不同金额/单号也能累计统计",
                                "新增反馈表与 44 个单测，不存页面原文"
                            )
                        )
                        ChangelogRow(
                            version = "v1.4.1",
                            items = listOf(
                                "修复首页「本月支出」跨月不刷新：回到前台自动切到当前自然月",
                                "修复微信转账 / 收款结果页被旧门禁词表整轮跳过",
                                "修复识屏灵敏度设置选了不生效：服务侧改为实时读取同一数据源",
                                "新增「最近订单登记」：多选已入账订单一键登记退款 / 报销",
                                "识屏自检精简：三个重复复制按钮合为一个，高风险操作收进高级区"
                            )
                        )
                        ChangelogRow(
                            version = "v1.4.0",
                            items = listOf(
                                "识屏安全架构重构：平台注册表 + 页面签名白名单 + 独立 Parser（观察模式，默认全关）"
                            )
                        )
                        ChangelogRow(
                            version = "v1.3.39",
                            items = listOf(
                                "流畅度专项：发布包改为 release 构建，滑动与转场不再背着 debug 开销",
                                "首页改为数据库分页，账单再多也只读当前可见的几十条",
                                "本月收支改由数据库聚合；常驻通知刷新只订阅变更戳并去抖",
                                "回到前台不再重复拉起前台服务；表单 / 统计 / 我的 的查询全部并行"
                            )
                        )
                        ChangelogRow(
                            version = "v1.3.38",
                            items = listOf(
                                "自绘页兜底：微信转账 / 收款、抖音订单页节点读不到字时仍走截图 OCR 识别",
                                "底栏跳转彻底修复：从任意页点「首页」都能回，不再需要按系统返回键"
                            )
                        )
                        ChangelogRow(
                            version = "v1.3 系列 · 识屏自动化",
                            items = listOf(
                                "微信转账 / 收款、红包收发、云闪付全场景识别，方向与备注自动区分",
                                "抖音订单页识别：严格单号只看「标签 + 长数字」，日期 / 手机号不误拼",
                                "识屏状态机 + 双证据门禁：两帧同会话才采集，双证据才自动入账、单证据转人工校对",
                                "首页「本月支出」严格按自然月；识屏不可用时通知栏提醒，一键补记或去开启",
                                "检查更新、安装包自动清理、弹窗与轻提示统一样式"
                            )
                        )
                        ChangelogRow(
                            version = "v1.2 系列 · 统计与稳定",
                            items = listOf(
                                "日历 / 热力图 / 同比环比、年度预算、退款与批量记账",
                                "无障碍诊断与保活引导、固定签名（覆盖安装不用先卸载）"
                            )
                        )
                        ChangelogRow(
                            version = "v1.0 - v1.1 · 基础记账",
                            items = listOf(
                                "手动记账、预算、账单详情、摇一摇识屏；账本与账户管理"
                            ),
                            last = true
                        )
                    }
                }
            }

            item {
                InfoCard(
                    title = "数据存在哪",
                    lines = listOf(
                        "账本、账单、账户全部存在本机的加密数据库里（SQLCipher，密钥由系统 Keystore 保管）。",
                        "没有服务器、没有账号体系，也不会上传任何账单内容。",
                        "卸载 App 会连数据一起删除，重要数据请先在「备份与恢复」里导出。"
                    )
                )
            }

            item {
                InfoCard(
                    title = "识别标注与用途",
                    lines = listOf(
                        "你在「教它认这一页」里标的文字，只存在本机加密数据库里；设置页可导出配置文件，不联网上传。",
                        "标注时选的用途是软件里现有的分类，也可以在标注页现场新建一个；下次同类订单认不出用途时会按它归类。",
                        "每行文字的位置和你标注过的用途词只用来帮你认得更准，不上传；下次开 App 会从你保存过的标注里自动重新学会，不用从头教。",
                        "主动识屏会看「上级页 + 当前页」两屏一起判断；刷到别人晒的订单截图不会记成你的账。",
                        "不想用了可以在自动化设置里一键清空标注，账单和分类不受影响。"
                    )
                )
            }

            item {
                InfoCard(
                    title = "权限都用来干什么",
                    lines = listOf(
                        "无障碍：读取支付页面的文字来识别金额与商户；只有你主动摇一摇或开启自动记账时才工作。",
                        "通知使用权 / 短信：识别支付通知与银行短信作为辅助来源，可随时在系统设置里关闭。",
                        "悬浮窗：只在开启悬浮球时使用。",
                        "存储排查只读取 App 自己的私有目录，不碰相册、下载和其它应用。"
                    )
                )
            }

            item {
                CuteOutlinedButton(
                    onClick = {
                        val info = buildString {
                            append("少花点儿 v${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})\n")
                            append("包名 ${BuildConfig.APPLICATION_ID}\n")
                            append("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
                            append("机型 ${Build.MANUFACTURER} ${Build.MODEL}")
                        }
                        runCatching {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("bookkeeper-version", info))
                            Toast.makeText(context, "版本信息已复制", Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier.fillMaxWidth()
                ) { Text("复制版本信息（反馈用）") }
            }

            item {
                Text(
                    text = "少花点儿 · 一个只给自己用的记账 App",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center
                )
            }
        }
    }
}

/** 检查 → 下载 → 打开系统安装器；网络不通时给浏览器下载 / 本地安装两条兜底路。 */
@Composable
private fun UpdateCard(
    state: AboutViewModel.UiState,
    onCheck: () -> Unit,
    onOpenBrowser: () -> Unit,
    onPickLocal: () -> Unit
) {
    SoftCard(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text(
                text = "检查更新",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "检查是否有新版本；发现更新会自动下载 APK 并打开系统安装器。" +
                    "下载失败时可改用浏览器下载，或选本地 APK 安装。" +
                    "Android 不允许无声安装，最后一步需要你点系统页面的「安装」（同签名可直接覆盖，账单不丢）。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(top = 6.dp)
            )
            if (state.downloading) {
                LinearProgressIndicator(
                    progress = { state.progress / 100f },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp)
                )
                Text(
                    // v1.3.15：除了百分比，还给出已下/总量、实时速率和剩余时间——
                    // 88MB 的包在 1% = 0.9MB 时只看百分比会误以为「卡住」。
                    text = buildString {
                        append("下载进度 ${state.progress}%")
                        if (state.progressDetail.isNotBlank()) {
                            append(" · ")
                            append(state.progressDetail)
                        }
                    },
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
            state.message?.let { message ->
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (state.messageIsError) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    },
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            if (state.messageIsError) {
                Row(modifier = Modifier.fillMaxWidth().padding(top = 8.dp)) {
                    CuteOutlinedButton(
                        onClick = onOpenBrowser,
                        modifier = Modifier.weight(1f).padding(end = 4.dp)
                    ) { Text("用浏览器下载") }
                    CuteOutlinedButton(
                        onClick = onPickLocal,
                        modifier = Modifier.weight(1f).padding(start = 4.dp)
                    ) { Text("选本地 APK") }
                }
            }
            CuteOutlinedButton(
                onClick = onCheck,
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                enabled = !state.checking && !state.downloading
            ) {
                Text(
                    when {
                        state.checking -> "正在检查…"
                        state.downloading -> "正在下载…"
                        else -> "检查更新"
                    }
                )
            }
        }
    }
}

@Composable
private fun Header() {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(26.dp))
            .background(
                Brush.linearGradient(
                    listOf(MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.secondary)
                )
            )
            .padding(20.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.2f)),
                contentAlignment = Alignment.Center
            ) {
                Text(text = "🐷", fontSize = 28.sp)
            }
            Column(modifier = Modifier.padding(start = 14.dp)) {
                Text(
                    text = "少花点儿",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onPrimary
                )
                Text(
                    text = "v${BuildConfig.VERSION_NAME} · 本地记账，不上传",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onPrimary.copy(alpha = 0.85f)
                )
            }
        }
    }
}

@Composable
private fun ChangelogRow(version: String, items: List<String>, last: Boolean = false) {
    Column(modifier = Modifier.padding(top = 14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                modifier = Modifier
                    .size(7.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.primary)
            )
            Text(
                text = version,
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.padding(start = 8.dp)
            )
        }
        Column(modifier = Modifier.padding(start = 15.dp, top = 4.dp)) {
            items.forEach { line ->
                Row(modifier = Modifier.padding(vertical = 2.dp)) {
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
        if (!last) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp)
                    .height(1.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f))
            )
        }
    }
}

@Composable
private fun InfoCard(title: String, lines: List<String>) {
    SoftCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            lines.forEach { line ->
                Row(modifier = Modifier.padding(top = 6.dp)) {
                    Text(
                        text = "·",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
            }
        }
    }
}
