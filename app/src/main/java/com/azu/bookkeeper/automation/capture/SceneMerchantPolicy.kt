package com.azu.bookkeeper.automation.capture

/**
 * v1.4.8（S-04）：置信度商户因子取值（纯函数，可 JVM 单测）。
 *
 * 转账 / 红包页面天然没有商户名，商户因子恒 0，只能靠屏幕加成勉强过阈值。
 * 展示备注已经带「微信转账 · 张三」这类场景前缀，但只有前缀后确实有对方昵称时
 * 才允许参与打分，避免只有「微信转账」四个字的低质量页面靠前缀凑分。
 */
object SceneMerchantPolicy {

    fun merchantForConfidence(rawMerchant: String, displayRemark: String): String =
        if (
            rawMerchant.isBlank() &&
            displayRemark.contains(" · ") &&
            displayRemark.substringAfter(" · ").isNotBlank()
        ) {
            displayRemark
        } else {
            rawMerchant
        }
}
