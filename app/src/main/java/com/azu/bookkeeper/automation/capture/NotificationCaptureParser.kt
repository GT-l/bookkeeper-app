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

        val parts = mutableListOf<String>()
        listOf(
            "android.title", "android.text", "android.bigText",
            "android.subText", "android.infoText", "android.summaryText"
        ).forEach { key ->
            val value = runCatching { extras.getCharSequence(key)?.toString().orEmpty() }.getOrDefault("")
            if (value.isNotBlank() && value !in parts) parts.add(value)
        }
        val ticker = runCatching { sbn.notification.tickerText?.toString().orEmpty() }.getOrDefault("")
        if (ticker.isNotBlank() && ticker !in parts) parts.add(ticker)
        val combined = parts.joinToString("\n")

        if (combined.isBlank()) return null
        // v1.4.8：通知链路与读屏链路共用同一套否定门禁。
        // 支付密码 / 付款码现场的银行通知不能进入记账链路；
        // 退款到账通知也不能被「已到账」判成新收入（冻结词表的 directionOf 不检查否定词，
        // 必须在入口先拦）。
        if (PaymentSceneSilencer.shouldSilence(combined)) return null
        if (RefundPageGuard.isRefundPage(combined)) return null
        if (!PaymentScreenRecognizer.isSuccessText(combined)) return null

        // v1.4.8：通知事件过去没传 direction，CaptureEvent 默认 EXPENSE，
        // 导致提现 / 充值 / 零钱通划转经通知链路会静默记成支出。
        // 这里复用冻结识别器做方向 / 场景判定，再交给 CaptureCoordinator 统一拦截 NEUTRAL。
        val recognition = runCatching {
            PaymentScreenRecognizer.classify(packageName, "", combined)
        }.getOrNull()
        val direction = directionOf(combined, recognition)
        return CaptureEvent(
            eventId = sbn.id.toLong() and 0x7fffffff or (sbn.postTime shl 32),
            captureType = CaptureType.NOTIFICATION,
            rawText = combined,
            billTime = sbn.postTime,
            packageName = packageName,
            businessTag = businessTag,
            screenType = PaymentScreen.SUCCESS.name,
            direction = direction.name,
            sceneType = (recognition?.scene ?: PaymentScene.UNKNOWN).name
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
