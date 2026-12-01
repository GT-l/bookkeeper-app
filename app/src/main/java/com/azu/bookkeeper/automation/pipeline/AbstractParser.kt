package com.azu.bookkeeper.automation.pipeline

import com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity
import java.text.ParseException
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.regex.Pattern

/**
 * PipelineParser 基类（v1.4.0）。
 *
 * 封装常见文本提取：金额、时间戳、商户名、商品名、订单号。
 * 具体 Parser 只需要提供平台特定的正则锚点 + 方向判断词。
 */
abstract class AbstractParser : PipelineParser {

    companion object {
        private val AMOUNT_FEN_PATTERN = Pattern.compile(
            """([0-9]{1,9}(?:\.[0-9]{1,2})?)"""
        )
        /** 金额前缀锚点（前面的词，比如"实付款¥88.00"） */
        private val AMOUNT_LABEL_RE = listOf(
            "实付款[¥￥]?", "实付金额[¥￥]?", "支付金额[¥￥]?", "付款金额[¥￥]?",
            "订单金额[¥￥]?", "交易金额[¥￥]?", "消费[¥￥]?", "支出[¥￥]?",
            "实付[¥￥]?", "应付金额[¥￥]?", "车费[¥￥]?", "总金额[¥￥]?"
        )
        /** 交易时间锚点 */
        private val TIME_LABEL_RE = listOf(
            "支付时间[:：]", "交易时间[:：]", "付款时间[:：]",
            "下单时间[:：]", "完成时间[:：]", "时间[:：]"
        )
        /** 订单号锚点 */
        private val ORDER_LABEL_RE = listOf(
            "订单号[:：]", "订单编号[:：]", "商户订单号[:：]",
            "交易号[:：]", "交易单号[:：]", "商户单号[:：]",
            "流水号[:：]", "交易流水号[:：]", "行程单号[:：]"
        )
    }

    /**
     * 提取金额（分）。找到金额标签后面的第一个数字字符串，转成分。
     * 返回 null = 解析失败（进 needsReviewReason）。
     */
    protected fun extractAmountFen(text: String): Long? {
        for (labelRe in AMOUNT_LABEL_RE) {
            val idx = text.indexOfFirst {
                text.regionMatches(text.indexOf(it), it.endsWith(":"), text, 0, 0) ||
                true
            }
            val labelPattern = Pattern.compile("$labelRe\\s*([0-9]{1,9}(?:\\.[0-9]{1,2})?)")
            val m = labelPattern.matcher(text)
            if (m.find()) {
                val fen = runCatching {
                    val yuan = m.group(1)!!.toDouble()
                    (yuan * 100).toLong()
                }.getOrNull()
                if (fen != null && fen >= 100) return fen
            }
        }
        // fallback：直接找最大金额（兜底）——但 Parser 输出后由 TransactionValidator 校验
        val m = Pattern.compile("""([0-9]{1,6}\.[0-9]{2})""").matcher(text)
        var maxYuan = 0.0
        while (m.find()) {
            val v = m.group(1)!!.toDoubleOrNull() ?: continue
            if (v > maxYuan) maxYuan = v
        }
        return if (maxYuan >= 1.0) (maxYuan * 100).toLong() else null
    }

    /** 提取交易时间（毫秒）——标签后找日期时间字符串 */
    protected fun extractTransactionTime(text: String): Long? {
        val timeFormats = listOf(
            "yyyy-MM-dd HH:mm:ss",
            "yyyy-MM-dd HH:mm",
            "yyyy/M/d HH:mm:ss",
            "yyyy/M/d HH:mm",
            "M月d日 HH:mm",
            "M月d日 HH:mm:ss",
            "yyyy年M月d日 HH:mm:ss",
            "yyyy年M月d日 HH:mm"
        )
        val dateRegex = Pattern.compile(
            """(\d{4}[-/年]\d{1,2}[-/月]\d{1,2}日?\s+\d{1,2}:\d{2}(?::\d{2})?)"""
        )
        val m = dateRegex.matcher(text)
        if (!m.find()) {
            // 短格式：月/日 时分
            val m2 = Pattern.compile("""(\d{1,2}月\d{1,2}日?\s+\d{1,2}:\d{2}(?::\d{2})?)""").matcher(text)
            if (m2.find()) {
                val raw = m2.group(1)!!
                for (fmt in timeFormats) {
                    val t = runCatching { SimpleDateFormat(fmt, Locale.CHINA).parse(raw) }.getOrNull()
                    if (t != null) {
                        val cal = Calendar.getInstance()
                        cal.time = t
                        if (cal.get(Calendar.YEAR) == 1970) {
                            cal.set(Calendar.YEAR, Calendar.getInstance().get(Calendar.YEAR))
                        }
                        return cal.timeInMillis
                    }
                }
            }
            return null
        }
        val raw = m.group(1)!!
        for (fmt in timeFormats) {
            val t = runCatching { SimpleDateFormat(fmt, Locale.CHINA).parse(raw) }.getOrNull()
            if (t != null) return t.time
        }
        return null
    }

    /** 提取订单号 */
    protected fun extractOrderId(text: String): String? {
        for (labelRe in ORDER_LABEL_RE) {
            val pattern = Pattern.compile("$labelRe\\s*([A-Za-z0-9\\-]{6,40})")
            val m = pattern.matcher(text)
            if (m.find()) return m.group(1)
        }
        return null
    }

    /** 提取商户名 */
    protected fun extractMerchantName(text: String): String? {
        val labelPatterns = listOf(
            """商户名称[:：]\s*([^\n\r]{2,40})""",
            """收款方[:：]\s*([^\n\r]{2,40})""",
            """收款方[:：]\s*([^\n\r]{2,40})""",
            """商家[:：]\s*([^\n\r]{2,40})"""
        )
        for (re in labelPatterns) {
            val m = Pattern.compile(re).matcher(text)
            if (m.find()) return m.group(1)?.trim()
        }
        return null
    }

    /** 提取商品名 */
    protected fun extractProductName(text: String): String? {
        val labelPatterns = listOf(
            """商品名称[:：]\s*([^\n\r]{2,40})""",
            """商品[:：]\s*([^\n\r]{2,40})""",
            """商品信息[:：]\s*([^\n\r]{2,40})"""
        )
        for (re in labelPatterns) {
            val m = Pattern.compile(re).matcher(text)
            if (m.find()) return m.group(1)?.trim()
        }
        return null
    }

    /** 识别方向——优先方向短语，禁止仅凭"转账""红包"二字判断 */
    protected fun detectDirection(text: String, defaultFromSignature: String): String {
        val expenseWords = listOf(
            "转账给", "向对方转账", "发出红包", "付款成功",
            "支付成功", "消费成功", "扣款成功", "资金转出",
            "支出", "实付款"
        )
        val incomeWords = listOf(
            "向我转账", "收到转账", "收到红包", "已领取",
            "已存入零钱", "收款成功", "已到账", "退款到账",
            "入账成功", "资金转入", "收入"
        )
        val expenseHit = expenseWords.firstOrNull { text.contains(it) }
        val incomeHit = incomeWords.firstOrNull { text.contains(it) }
        return when {
            expenseHit != null && incomeHit != null -> "neutral"   // 冲突，进 needsReview
            incomeHit != null -> "income"
            expenseHit != null -> "expense"
            else -> defaultFromSignature
        }
    }

    /** 提取支付状态词 */
    protected fun extractStatus(text: String): String? {
        val successWords = listOf(
            "支付成功", "付款成功", "交易成功", "扣款成功", "已支付",
            "支付完成", "已完成", "已送达", "已核销", "已消费",
            "已服务", "已乘车", "已取票", "已入住", "已制作完成"
        )
        return successWords.firstOrNull { text.contains(it) }
    }
}
