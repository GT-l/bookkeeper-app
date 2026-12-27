package com.azu.bookkeeper.ui.settings

import com.azu.bookkeeper.ui.common.AuroraLinearProgress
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
import com.azu.bookkeeper.ui.common.auroraEnter
import com.azu.bookkeeper.ui.common.auroraSheen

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
                SoftCard(modifier = Modifier.fillMaxWidth().auroraEnter()) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Text(
                            text = "更新介绍",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        ChangelogRow(
                            version = "v1.7.10 · 最新",
                            items = listOf(
                                "转账方向修正：转出详情页状态行是「对方已收钱」，含收入词「已收钱」被记成收入；现以带符号金额为方向权威，支出词表补齐「对方已收钱」",
                                "提现 / 充值 / 余额宝划转不记账：新增自有账户划转硬门禁，提现帧只读到「提现 + 到账银行卡 + 金额」也拦下，不再按支出落库",
                                "同页重复入账修正：红包 / 转账领取页没有交易时间，离开几分钟再回来会重复记一笔；现按「包名 + 金额 + 备注」做 10 分钟冷却",
                                "交易时间不再丢时刻：OCR 把「日」与时刻连写（2026年12月23日20:07:49）时，账单时间不再落成当天 00:00:00"
                            )
                        )
                        ChangelogRow(
                            version = "v1.7.9",
                            items = listOf(
                                "购物与消费订单详情大幅提准（真机逐 App 验证）：拼多多「申请退款」按钮不再误杀、京东跨「共减」行取实付、唯品会括号共减与 14 位单号、闲鱼成交价、饿了么跨行订单号、小红书长单号锚点、1688 总实付优先于商品实付、肯德基取餐号详情放行",
                                "金额与交易时间口径：新增「成交价 / 在线支付 / 总实付」与「合计 ¥」受控兜底，优惠标签（最高减 / 共减）不再抢金额；支付时间不再误用门票使用有效期 / 入住离店日期",
                                "备注清洗与补全：自动剔除 WebView 类名（WVUCWebView）、订单号 + 复制、状态栏网速时钟和商品快照等假商户 / 假商品，优先补齐真实店铺名与商品标题",
                                "识屏链路与防重：节点残留「待付款」不再堵死截图复核（密码 / 聊天页仍硬拦）；近白帧 / OCR 字数极少自动延迟重截；抖音等主凭据页不再并发弹确认卡，已自动入账订单 3 分钟内抑制重复确认卡"
                            )
                        )
                        ChangelogRow(
                            version = "v1.7 系列 · 极光玻璃",
                            items = listOf(
                                "v1.7.8：修复微信账单触发链路与通知栏误判（面板宽半屏高 1/3 才算大面板、只用专用收起动作）、高分候选去重事务内一次查重、报表按日汇总与搜索 SQL 分页、识屏日志去屏幕原文与商户",
                                "v1.7.7：拦截支付宝首页误记与同单重复、修微信账单金额 / 备注 / 方向、主动识屏 16 秒总期限；v1.7.6 统一订单与实付识别、跨应用去重并入记账事务并修复辅助学习与通道；v1.7.5 修复极光玻璃全变白根因",
                                "v1.7.4：弹窗重做极光玻璃且尺寸收紧、按钮文字全单行；设置页点进去的 7 个二级页面重做极光页头与玻璃分组；饼图换极光同源柔和粉彩 13 色",
                                "v1.7.3：首页顶部只留「近 7 日支出」柱状图；全站弹窗统一极光玻璃与入场动效；旧版 Material 组件清零",
                                "v1.7.2：全部页面补齐极光玻璃风格；修识屏成功浮层跑顶；短信识别补全 10 家银行短号 / 国家码前缀 / 动账关键词与无小数金额，单独开短信识别联动总开关",
                                "v1.7.1：识屏可靠性修复——扫描不再停摆、重绑不再误报、只读活动窗口不再拼页、实付金额优先于原价、否定信号不被翻盘",
                                "极光玻璃基调：奶油白到淡紫渐变底 + 4 团极光（粉 / 薰衣草 / 薄荷 / 蜜桃）+ 半透玻璃卡 + 悬浮胶囊底栏；主卡流光、金额滚动、环形进度与超支预警、统计环形图扫过、记一笔胶囊弹跳、成功浮层回弹粒子"
                            )
                        )
                        ChangelogRow(
                            version = "v1.6 系列 · 去重与稳定",
                            items = listOf(
                                "v1.6.3：备份恢复更可靠（v2 全表快照 + 只支持本机同一安装环境恢复）；账单编辑 / 删除与余额调整同事务；周期账单真正生效；导入 / 导出更准",
                                "v1.6.2：微信转账等自绘页读不到文字时截图 OCR 兜底更稳并说明失败原因；打车订单自动归「交通」，自动 / 手动识屏共用同一份关键词",
                                "v1.6.1：进程退出有据可查、自检页显示真实状态与「恢复识屏」入口；识屏任务统一调度不堆积；启动失败不再关闭自动化开关；数据库异常必须你确认才备份恢复",
                                "支付宝一笔订单不再记三次：收银台不记账、同一付款会话内成功页 / 账单页同金额自动合并",
                                "开关开着但无障碍服务已失效时会明确提示，并提醒重新打开一次",
                                "支出 / 收入环形图重做：圆心显示总额与笔数，排行用同款分类色，金额、占比、笔数一眼看清",
                                "饼图整块截图（环形图 + 排行 + 页面底色）与点击下钻保持不变"
                            )
                        )
                        ChangelogRow(
                            version = "v1.5 系列 · 识屏学习",
                            items = listOf(
                                "逐行标注教它认页面：金额 / 用途 / 商品 / 备注 / 收支方向都能挑，商品和备注可多选",
                                "学过的东西重启不丢：从你保存的标注自动重建位置与用途词，越用越准；标注文字只存本机",
                                "其他支出可一键自动分类，剩余账单多选归到同一用途，没有的用途现场新建",
                                "报销单按整时间段 / 整用途圈选后批量提交、到账、驳回或删除",
                                "「记错了」一步到位直接删账；识图结果两列全展示、备注区同步一份；底栏闪退 / 收款方向 / 被杀误报已修",
                                "v1.5.9：趋势图柱状 / 折线切换、统计页自定义时间范围、饼图整块截图与新配色、下线标签功能、支出误判收入修复、弹窗可关闭且更短"
                            )
                        )
                        ChangelogRow(
                            version = "v1.4 系列 · 纠错与保活",
                            items = listOf(
                                "识别错了当场删并回灌负反馈；误报多的页面自动转人工确认",
                                "后台被静默杀死后再打开会明确提示并当场复查无障碍；通知栏一键识屏",
                                "首页「本月支出」跨月自动刷新；已登记退款 / 报销的订单不再出现在最近三十条"
                            )
                        )
                        ChangelogRow(
                            version = "v1.3 系列 · 识屏自动化",
                            items = listOf(
                                "微信转账 / 收款、红包收发、云闪付全场景识别，方向与备注自动区分",
                                "抖音订单页识别：严格单号只看「标签 + 长数字」；发布包改 release 构建，滑动更流畅",
                                "识屏状态机 + 双证据门禁：两帧同会话才采集，双证据才自动入账、单证据转人工校对",
                                "自绘页节点读不到字时走截图 OCR；首页「本月支出」严格按自然月"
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
                        "卸载 App 会连数据一起删除，重要数据请先在「备份与恢复」里导出。备份使用本机密钥加密，只支持在当前安装环境恢复：卸载重装或更换设备后无法解密。"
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
    SoftCard(modifier = Modifier.fillMaxWidth().auroraEnter()) {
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
                AuroraLinearProgress(
                    progress = state.progress / 100f,
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    height = 8.dp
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
            .auroraSheen()
            .auroraEnter()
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
    SoftCard(modifier = Modifier.fillMaxWidth().auroraEnter()) {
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
