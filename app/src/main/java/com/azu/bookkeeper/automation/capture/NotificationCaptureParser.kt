package com.azu.bookkeeper.automation.capture

import android.service.notification.StatusBarNotification
import com.azu.bookkeeper.automation.classify.BusinessTag
import com.azu.bookkeeper.domain.model.CaptureType
import javax.inject.Inject
import javax.inject.Singleton

/**
 * 通知路解析：包名 + 完成态关键词过滤，多字段拼接后交 FieldExtractor。
 *
 * v1.3.0：微信支付凭证常把金额放在 android.bigText / subText，旧实现只读 title + text，
 * 于是「通知到了但没有金额」；这里把 bigText / subText / infoText / ticker 一并纳入，
 * 并复用页面识别器的扩展词表（含「微信支付」「已完成」）。
 */
@Singleton
class NotificationCaptureParser @Inject constructor() {

    fun parse(sbn: StatusBarNotification, businessTag: BusinessTag): CaptureEvent? {
        val rawPackage = sbn.packageName.orEmpty()
        if (!PaymentScreenRecognizer.isPaymentPackage(rawPackage)) return null
        val packageName = PaymentScreenRecognizer.normalizePackage(rawPackage)
        val extras = sbn.notification.extras ?: return null

        val notification = sbn.notification
        if (notification.flags and android.app.Notification.FLAG_GROUP_SUMMARY != 0) return null
        val lines = extras.getCharSequenceArray(android.app.Notification.EXTRA_TEXT_LINES)
            ?.map { it.toString() }.orEmpty()
        val messages = extras.getParcelableArray(android.app.Notification.EXTRA_MESSAGES)
            ?.lastOrNull()?.let { (it as? android.os.Bundle)?.getCharSequence("text") }?.toString().orEmpty()
        val title = extras.getCharSequence(android.app.Notification.EXTRA_TITLE)?.toString().orEmpty()
        // 一个通知中混有多笔明细时不推测哪一行属于当前订单。
        if (lines.count { com.azu.bookkeeper.automation.dedup.MoneyKey.fenOf(it) != null } > 1) return null
        val body = listOf(
            extras.getCharSequence(android.app.Notification.EXTRA_BIG_TEXT)?.toString().orEmpty(),
            messages, lines.joinToString("\n"),
            extras.getCharSequence(android.app.Notification.EXTRA_TEXT)?.toString().orEmpty(),
            notification.tickerText?.toString().orEmpty()
        ).firstOrNull { it.isNotBlank() }.orEmpty()
        val combined = listOf(title, body, extras.getCharSequence("android.subText")?.toString().orEmpty(),
            extras.getCharSequence(android.app.Notification.EXTRA_INFO_TEXT)?.toString().orEmpty())
            .filter { it.isNotBlank() }.distinct().joinToString("\n")
        return fromText(packageName, combined, sbn.postTime, sbn.id, businessTag)
    }

    /** 保留包名与时间，防止不同来源的通知重复使用相同的通知编号。 */
    fun fromText(
        packageName: String, combined: String, postedAt: Long, id: Int, businessTag: BusinessTag
    ): CaptureEvent? {
        if (!PaymentScreenRecognizer.isPaymentPackage(packageName) || combined.isBlank()) return null
        if (BillPagePolicy.reject(combined) || RefundPageGuard.isRefundPage(combined)) return null
        val title = combined.lineSequence().first().trim()
        if (packageName == PaymentScreenRecognizer.WECHAT &&
            listOf("微信支付", "微信收款", "收款到账", "收款提醒", "微信转账", "微信红包", "微信收款助手", "支付成功")
                .none { title.startsWith(it) }) return null
        if (listOf("验证码", "动态码", "即将扣款", "扣款提醒：即将", "待确认", "待收款", "尚未支付", "支付请求")
                .any { it in combined }) return null
        val recognition = WechatReceipt.classify(packageName, "", combined)
        val isPaymentNotice = listOf("支付成功", "付款成功", "成功付款", "扣款成功", "已扣款", "已支付",
            "支付宝到账", "支付完成", "交易成功", "消费成功", "已消费", "已支出", "收款成功", "收款到账", "到账提醒",
            "已收款", "转账成功", "已收钱", "已存入零钱", "微信支付收款", "成功收款", "收到转账", "收到红包")
            .any { it in combined } || Regex("""(?:你|您)已向.{1,45}(?:支付|付款|转账)""").containsMatchIn(combined)
        // 购物社区有私信和内容推送，不能只凭“支付成功”四个字入账。
        if (packageName in ConsAppOrderRecognizer.shopping) {
            if (!BillPagePolicy.shoppingReceipt(combined)) return null
        } else if (!isPaymentNotice) return null
        if (recognition.direction == BillDirection.NEUTRAL || recognition.reason.startsWith("chat")) return null
        if (com.azu.bookkeeper.automation.ocr.PaymentTextAnalyzer().analyze(combined).amountFen == null) return null
        val income = listOf("支付宝到账", "微信支付收款", "收款成功", "成功收款", "收到转账", "收款到账", "到账提醒", "收到红包")
        val direction = if (income.any { it in combined }) BillDirection.INCOME else directionOf(combined, recognition)
        return CaptureEvent(
            eventId = (postedAt * 31L + id + (packageName.hashCode().toLong() shl 32) +
                combined.hashCode()) and Long.MAX_VALUE,
            captureType = CaptureType.NOTIFICATION,
            rawText = combined,
            billTime = postedAt,
            packageName = packageName,
            businessTag = businessTag,
            screenType = PaymentScreen.SUCCESS.name,
            direction = direction.name,
            // 收款语音播报通知有时只有平台、方向和金额，不提供交易对方。
            pendingMerchant = when {
                direction != BillDirection.INCOME -> ""
                packageName == PaymentScreenRecognizer.WECHAT && "微信支付收款" in combined -> "微信收款"
                packageName == PaymentScreenRecognizer.ALIPAY && "支付宝到账" in combined -> "支付宝收款"
                else -> ""
            },
            sceneType = recognition.scene.name
        )
    }

    companion object {
        /**
         * v1.4.8（B-02）：通知文本 → 记账方向。
         * 识别器已判 NEUTRAL（提现 / 充值 / 零钱通划转）时原样保留，
         * 否则按收入词兜底；都没有则支出。纯函数，供单测直接断言。
         */
        fun directionOf(
            text: String,
            recognition: PaymentScreenRecognizer.Recognition?
        ): BillDirection = when {
            recognition?.direction == BillDirection.NEUTRAL -> BillDirection.NEUTRAL
            // v1.5.8：转账收款页结构判据优先于冻结词表的转出优先
            // v1.5.9：支出强信号同样优先，否决 looksLikeIncome 把普通消费通知判成收入
            TransferIncomeGuard.direction(text) == BillDirection.INCOME -> BillDirection.INCOME
            TransferIncomeGuard.direction(text) == BillDirection.EXPENSE -> BillDirection.EXPENSE
            PaymentScreenRecognizer.looksLikeIncome(text) -> BillDirection.INCOME
            else -> BillDirection.EXPENSE
        }
    }
}

/** 只有已验证的支付通知能唤醒严格模式下的同包名读屏，且仅消费一次。 */
internal object NotificationEvidence {
    private val posted = java.util.concurrent.ConcurrentHashMap<String, Long>()
    fun received(pkg: String, time: Long) { posted[pkg] = time }
    fun consume(pkg: String, now: Long): Boolean {
        val at = posted.remove(pkg) ?: return false
        return now - at in 0..PaymentSceneArbiter.NOTIFICATION_FRESH_MS
    }
}
