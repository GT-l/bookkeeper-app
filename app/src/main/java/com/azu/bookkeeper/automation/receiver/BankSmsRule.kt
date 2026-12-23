package com.azu.bookkeeper.automation.receiver

import com.azu.bookkeeper.automation.classify.DouyinBusinessTagger
import com.azu.bookkeeper.domain.model.Account
import com.azu.bookkeeper.domain.model.AccountType
import com.azu.bookkeeper.core.SafeRegex
import javax.inject.Inject
import javax.inject.Singleton

/** 银行信息（白名单命中结果）。 */
data class BankInfo(
    val code: String,
    val shortName: String,
    val senderNumbers: Set<String>
)

/**
 * 银行号白名单（增量 §2.3）：数字短号 + 字母发件人 + 1069 服务号兜底。
 *
 * v1.7.2：补全常见股份制/城商行短号，发件人先做 +86 / 0086 / 86 前缀归一，
 * 1069 类通道号（银行通知常用）仅在正文点出银行名时接受，避免放行普通营销号。
 * 非白名单仍直接丢弃，不落入 CaptureEvent。
 */
@Singleton
class BankSmsWhitelist @Inject constructor() {

    private val banks: List<BankInfo> = listOf(
        BankInfo("ICBC", "工商银行", setOf("95588", "95516")),
        BankInfo("CCB", "建设银行", setOf("95533")),
        BankInfo("BOC", "中国银行", setOf("95566", "95519")),
        BankInfo("ABC", "农业银行", setOf("95599")),
        BankInfo("BOCOM", "交通银行", setOf("95559")),
        BankInfo("CMB", "招商银行", setOf("95555")),
        BankInfo("CITIC", "中信银行", setOf("95558")),
        BankInfo("SPDB", "浦发银行", setOf("95528")),
        BankInfo("CMBC", "民生银行", setOf("95568")),
        BankInfo("PAB", "平安银行", setOf("95511")),
        BankInfo("PSBC", "邮储银行", setOf("95580")),
        BankInfo("CGB", "广发银行", setOf("95508")),
        BankInfo("CIB", "兴业银行", setOf("95561")),
        BankInfo("CEB", "光大银行", setOf("95595")),
        BankInfo("HXB", "华夏银行", setOf("95577")),
        BankInfo("BOB", "北京银行", setOf("95526")),
        BankInfo("BOS", "上海银行", setOf("95594")),
        BankInfo("NBCB", "宁波银行", setOf("95574")),
        BankInfo("CZB", "浙商银行", setOf("95527")),
        BankInfo("CBB", "渤海银行", setOf("95541")),
        BankInfo("HFB", "恒丰银行", setOf("95395"))
    )

    private val alphaSenderRegex = SafeRegex.of("(?i).*(银行|bank|credit|card).*")
    private val alphaBankCodes = listOf(
        "ICBC", "CCB", "BOC", "ABC", "BOCOM", "CMB", "CITIC", "SPDB",
        "CMBC", "PAB", "PSBC", "CGB", "CIB", "CEB", "HXB", "BOB", "BOS",
        "NBCB", "CZB", "CBB", "HFB"
    )

    private fun senderVariants(sender: String): List<String> {
        val raw = sender.trim().replace(" ", "")
        if (raw.isEmpty()) return emptyList()
        val out = linkedSetOf(raw)
        val digits = raw.filter { it.isDigit() }
        if (digits.isNotEmpty()) {
            if (raw.startsWith("+86")) out += raw.removePrefix("+86")
            if (raw.startsWith("0086")) out += raw.removePrefix("0086")
            if (raw.startsWith("+")) out += raw.removePrefix("+")
            if (digits.startsWith("0086") && digits.length > 6) out += digits.removePrefix("0086")
            if (digits.startsWith("86") && digits.length in 7..14) out += digits.removePrefix("86")
            out += digits
        }
        return out.toList()
    }

    fun matches(sender: String, body: String = ""): BankInfo? {
        val variants = senderVariants(sender)
        if (variants.isEmpty()) return null
        val raw = variants.first()
        val digitsOnly = raw.all { it.isDigit() }

        // 1) 短号 / 中文银行名精确命中
        banks.firstOrNull { bank -> variants.any { it in bank.senderNumbers || bank.shortName in it } }
            ?.let { return it }

        // 2) 字母发件人：银行英文代码（ICBC / CMBCHK）或含 bank/credit/card/银行
        if (!digitsOnly) {
            val upper = raw.uppercase()
            alphaBankCodes.firstOrNull { code ->
                upper == code || upper.startsWith("$code-") || upper.startsWith(code + "CHK") ||
                    upper.startsWith("${code}_") || upper.startsWith("${code}.")
            }?.let { code ->
                banks.firstOrNull { it.code == code }?.let { return it }
            }
            if (alphaSenderRegex.matches(raw)) {
                return BankInfo(code = raw.take(8).uppercase(), shortName = "银行", senderNumbers = emptySet())
            }
            return null
        }

        // 3) 106 开头服务号通道：正文必须点出银行名，否则当普通营销号丢弃
        if (variants.any { it.length >= 10 && it.startsWith("106") } && body.isNotBlank()) {
            banks.firstOrNull { it.shortName in body }?.let { return it }
            if (body.contains("银行")) {
                return BankInfo(code = "BANK", shortName = "银行", senderNumbers = emptySet())
            }
        }
        return null
    }
}

/**
 * 短信解析规则集（增量 §2.3）：收支关键词、排除类、金额/时间/商家正则。
 * 过滤阶段不提示用户（PRD 23.3.1）。
 */
@Singleton
class SmsRuleSet @Inject constructor() {

    // v1.7.2：补「动账 / 转支 / 代扣 / 扣费 / 划扣 / 取现」等银行动账短信常用词；
    // 旧表只有「支出/扣款/消费/交易/支付/转出」，动账类短信（只写「发生动账 xx 元」）会被整条过滤掉。
    val expenseKeywords: List<String> = listOf(
        "支出", "扣款", "消费", "交易", "支付", "转出",
        "动账", "转支", "代扣", "扣费", "划扣", "扣划", "取现", "取款", "付款", "透支", "预授权"
    )
    // v1.7.2：「积分」不再做硬排除——信用卡消费短信常附「本次消费……积分 +N」，旧规则会把真实消费误杀。
    val excludeKeywords: List<String> = listOf(
        "验证码", "营销", "退款", "返还", "收入", "存入", "还款入账", "活动"
    )
    val douyinKeywords: List<String> = DouyinBusinessTagger.KEYWORDS

    // 全部走 SafeRegex：本类在短信广播路径上按需构造，正则编译失败会直接抛到 onReceive，
    // 表现为「收到银行短信瞬间闪退」。字符类里也不用 \s（Android 17 ICU 踩坑）。
    val amountRegex = SafeRegex.of("""(?:¥|￥|RMB|人民币)?\s*([\d,]+\.\d{2})""")
    val yuanAmountRegex = SafeRegex.of("""人民币\s*([\d,]+(?:\.\d{1,2})?)元""")

    /**
     * 标签优先金额（QA F-11）：短信常写「当前余额8888.88元，本次支出1234.56元」，
     * 通用 amountRegex 会误取余额。优先取「支出/消费/扣款/交易金额」标签后的数字。
     */
    val labelledAmountRegex = SafeRegex.of(
        """(?:支出|消费|扣款|支付金额|交易金额|订单金额|付款金额|扣费|支付|动账金额|动账|发生额|金额)[^0-9]{0,8}(?:人民币|RMB|¥|￥)?\s*([\d,]+\.\d{1,2}|[\d,]+(?=\s*元))"""
    )

    /** 兜底：无标签但明确带「元」后缀的金额（如「消费100元」/「扣款50元」）。 */
    val yuanSuffixRegex = SafeRegex.of("""([\d,]+(?:\.\d{1,2})?)\s*元""")

    /** 余额 / 额度片段：无标签时先剥离，避免被当成消费金额。 */
    val balanceSegmentRegex = SafeRegex.of(
        """(?:账户余额|可用余额|可用额度|信用额度|活期余额|余额)[^0-9]{0,6}[\d,]+(?:\.\d{1,2})?\s*元?"""
    )
    val timeRegexes: List<Regex> = listOf(
        SafeRegex.of("""(20\d{2})[-/年](\d{1,2})[-/月](\d{1,2})日?[ \t\u00a0\u3000]+(\d{1,2}):(\d{2})"""),
        SafeRegex.of("""(\d{1,2})月(\d{1,2})日[ \t\u00a0\u3000]+(\d{1,2}):(\d{2})"""),
        SafeRegex.of("""(20\d{2})[-/年](\d{1,2})[-/月](\d{1,2})日?""")
    )
    val merchantRegex = SafeRegex.of("""(?:商户名称|商户|交易对手|收款方)\s*[:：]\s*([^ ,，。；;：:\n]+)""")
    private val cardTailRegex = SafeRegex.of("""(\d{4})\d{8,11}(\d{4})""")

    /** 命中支出类且不含排除类才进入解析。 */
    fun filterBusinessType(body: String): Boolean =
        expenseKeywords.any { body.contains(it) } &&
            excludeKeywords.none { body.contains(it) }

    fun maskCardTail(body: String): String =
        cardTailRegex.find(body)?.let { match ->
            "${match.groupValues[1]}****${match.groupValues[2]}"
        }.orEmpty()
}

/**
 * 银行短信 → 账户映射（增量 §2.3）：按账户备注含银行简称 / 卡尾匹配储蓄卡或信用卡。
 * 未命中返回 null（走默认账户 + 账户因子 0，不静默）。
 */
@Singleton
class BankAccountMapper @Inject constructor() {

    fun map(bankInfo: BankInfo, accounts: List<Account>, maskedTail: String = ""): Long? {
        val candidates = accounts.filter { it.enabled }
        // 1) 备注 / 名称命中银行简称
        candidates.firstOrNull { account ->
            account.name.contains(bankInfo.shortName) || account.remark.contains(bankInfo.shortName)
        }?.let { return it.accountId }

        // 2) 卡尾匹配（脱敏串 "6222****1234" 取前 4 或后 4）
        if (maskedTail.isNotBlank()) {
            val parts = maskedTail.split("****")
            candidates.firstOrNull { account ->
                parts.any { part -> part.length >= 4 && (account.remark.contains(part) || account.name.contains(part)) }
            }?.let { return it.accountId }
        }

        // 3) 银行类账户兜底（储蓄卡优先、信用卡次之）
        return candidates.firstOrNull { it.type == AccountType.DEBIT_CARD }?.accountId
            ?: candidates.firstOrNull { it.type == AccountType.CREDIT_CARD }?.accountId
    }
}
