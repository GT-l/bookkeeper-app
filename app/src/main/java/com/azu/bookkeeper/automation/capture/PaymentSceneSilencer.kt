package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.automation.ocr.OcrTextNormalizer

/**
 * v1.3.34：支付现场静默（安全加固）。
 *
 * 背景：用户给 App 开了无障碍读屏权限后担心被木马利用套取支付密码。
 * 本 App 的能力边界是「只读屏 + 只截图，不模拟点击、不监听键盘」（见 Manifest 与
 * accessibility_service_config.xml），但仍应在**最敏感的输入现场主动闭眼**——
 * 收银台、密码输入、付款码这几类页面既不产生可记账的账单，又是密码 / 付款码
 * 最可能出现的地方。命中后整轮跳过：不读屏提交、不有界重读、不截图 OCR。
 *
 * 纯函数、只做否定、不产生新候选。冻结的 [PaymentScreenRecognizer] 一个字未改。
 *
 * 安全边界（必须同时满足才静默）：
 * 1. 有明确的「输入中」现场词（支付密码 / 付款码 / 收银台确认…）；
 * 2. 没有最终完成态（支付成功 / 转账成功 / 账单详情…）——成功页必须照常记账；
 * 3. 没有单笔凭据（交易单号 / 商户全称 / 实付）——避免把账单详情页误静默。
 */
object PaymentSceneSilencer {

    /** 密码 / 付款码输入现场：这一屏上密码或动态码正在被展示，绝不能截图或提交。 */
    private val INPUT_HINTS = listOf(
        "请输入支付密码", "输入支付密码", "请输入密码", "输入密码", "支付密码",
        "6位支付密码", "六位支付密码", "验证密码", "输入交易密码",
        "付款码", "向商家付款", "收付款", "付款二维码", "收款码", "展示付款码"
    )

    /** 收银台确认态：钱还没付出去，不是账单；同时是密码即将输入的前一站。 */
    private val CASHIER_HINTS = listOf(
        "收银台", "确认支付", "确认付款", "选择付款方式", "选择支付方式",
        "请选择支付方式", "请使用密码"
    )

    /** 完成态 / 凭据：命中这些说明钱已经付完，或这一屏就是账单详情，不能静默。 */
    private val FINAL_HINTS = listOf(
        "支付成功", "付款成功", "交易成功", "交易完成", "支付完成", "支付已完成",
        "已支付", "已付款", "扣款成功", "转账成功", "已收钱", "已收款", "收款成功",
        "红包已领取", "已存入零钱", "已存入对方零钱", "对方已收款",
        "账单详情", "交易详情", "订单详情", "转账详情", "支付凭证", "微信支付凭证"
    )

    private val RECEIPT_HINTS = listOf(
        "交易单号", "商户单号", "订单号", "商户全称", "商品说明", "实付", "当前状态"
    )

    /**
     * 归一化后判定：是否处于应当「闭眼」的支付输入现场。
     * 用 [OcrTextNormalizer] 与识屏链路保持同一口径，繁体 OCR 不另建词表。
     */
    fun shouldSilence(text: String): Boolean {
        if (text.isBlank()) return false
        val compact = OcrTextNormalizer.normalize(text)
            .replace("\n", "").replace("\r", "")
            .replace(" ", "").replace("\u00A0", "").replace("\u3000", "")

        // 完成态 / 单笔凭据优先：这些页面是记账现场，不能被静默
        if (FINAL_HINTS.any { compact.contains(it) }) return false
        if (RECEIPT_HINTS.any { compact.contains(it) }) return false

        return INPUT_HINTS.any { compact.contains(it) } || CASHIER_HINTS.any { compact.contains(it) }
    }

    /** 供日志使用的简短原因，避免把整屏文字写进诊断日志。 */
    fun reason(text: String): String {
        if (!shouldSilence(text)) return ""
        val compact = OcrTextNormalizer.normalize(text).replace("\n", "").replace(" ", "")
        return (INPUT_HINTS + CASHIER_HINTS).firstOrNull { compact.contains(it) } ?: "inputScene"
    }
}
