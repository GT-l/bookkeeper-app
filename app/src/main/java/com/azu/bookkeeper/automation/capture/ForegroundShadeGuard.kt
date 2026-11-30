package com.azu.bookkeeper.automation.capture

/**
 * v1.3.32：下拉通知栏 / 状态栏隔离（真机问题：看视频时消息弹窗导致误识别）。
 *
 * 真机日志（realme，10:10:26 / 10:11:49）：
 * ```
 * 提交识别 pkg=com.tencent.mm cls=...RemittanceDetailUI
 * reason=className:...RemittanceDetailUI
 * preview=10:10|少花点儿通知：|多闪通知：|网速 状态栏项目 35 KB/s|35.0|KB/S
 * ```
 * 快照里全是 SystemUI 的通知栏 / 状态栏节点，却被归到微信名下；
 * 类名取自旧窗口的转账详情页，于是「类名强信号」直接判 SUCCESS 并提交。
 * 用户看到的就是「看视频来了一条消息，莫名记了一笔 / 提示已记过」。
 *
 * 修法（纯函数、只做否定，不产生新候选）：
 * 1. [shouldSkip] 命中通知栏语义且没有单笔交易凭据 → 整轮不提交、不截图 OCR；
 * 2. 即使有凭据，也把类名传给识别器前先清掉，避免「类名强信号」单独做决定；
 * 3. SystemUI 包名直接视为非支付前台。
 *
 * 注意：状态栏文字常和真实账单页同时出现，所以**只有「无单笔凭据」时才整轮跳过**；
 * 有「支付成功 / 交易单号 / 商户全称 / 当前状态」等字段的真实页面不会被挡。
 */
object ForegroundShadeGuard {

    private val SHADE_MARKERS = listOf(
        "状态栏项目", "通知：", "使用中：位置信息。", "信号满格", "剩余电量百分之",
        "振铃器静音。", "蓝牙已连接。", "中国移动丨中国广电", "正在加载"
    )

    /** 单笔交易凭据：出现任意一个就说明快照里确实有支付页内容。 */
    private val PAY_EVIDENCE = listOf(
        "支付成功", "付款成功", "交易成功", "交易完成", "当前状态", "支付时间",
        "交易单号", "订单号", "商户全称", "商品说明", "实付", "付款方式", "支付方式"
    )

    /** SystemUI / 锁屏 / 下拉面板的包名不算支付前台。 */
    fun isSystemUiPackage(packageName: String): Boolean {
        val value = packageName.trim()
        return value == "com.android.systemui" ||
            value == "com.android.keyguard" ||
            value.endsWith(".systemui")
    }

    fun hasShadeMarkers(text: String): Boolean {
        if (text.isBlank()) return false
        val hits = SHADE_MARKERS.count { text.contains(it) }
        return hits >= 2 || (hits == 1 && text.contains("状态栏项目"))
    }

    fun hasPaymentEvidence(text: String): Boolean =
        text.isNotBlank() && PAY_EVIDENCE.any { text.contains(it) }

    /** 通知栏占主导且没有任何单笔凭据 → 整轮跳过。 */
    fun shouldSkip(text: String): Boolean = hasShadeMarkers(text) && !hasPaymentEvidence(text)

    /** 通知栏快照里类名不可信，识别前清掉，避免 className-only SUCCESS。 */
    fun classNameForRecognition(className: String, text: String): String =
        if (hasShadeMarkers(text)) "" else className
}
