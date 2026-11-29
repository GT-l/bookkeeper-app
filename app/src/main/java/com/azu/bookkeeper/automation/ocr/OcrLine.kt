package com.azu.bookkeeper.automation.ocr

import kotlinx.serialization.Serializable

/**
 * v1.3.26 · 受微信账单适配模块约束：带坐标的 OCR 文本行。
 *
 * 为什么必须要有坐标：微信账单 / 凭证页的真实版式是
 * 「LOGO 图形 → 正下方一行**居中**文本（真实商户）→ 支付成功 → -¥xx.xx → 标签值行」。
 * 只靠纯文本行序无法区分「居中标题」和「左对齐的标签值」，
 * 而 ML Kit 的 `Text.Line.boundingBox` 本来就有这些信息，之前被丢掉了。
 *
 * 坐标一律用原图像素，未做缩放；[centerX] 用于居中带判定。
 */
@Serializable
data class OcrLine(
    val text: String,
    val left: Int,
    val top: Int,
    val right: Int,
    val bottom: Int
) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = (right - left).coerceAtLeast(0)
    val height: Int get() = (bottom - top).coerceAtLeast(0)
}
