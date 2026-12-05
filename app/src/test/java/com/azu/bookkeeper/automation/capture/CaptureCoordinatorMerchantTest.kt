package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Test

/** v1.4.8（S-04）：置信度商户因子只接受带对方昵称的场景备注。 */
class CaptureCoordinatorMerchantTest {

    @Test
    fun `原始商户非空时原样使用`() {
        assertEquals(
            "喜茶",
            SceneMerchantPolicy.merchantForConfidence("喜茶", "微信转账 · 张三")
        )
    }

    @Test
    fun `转账页用带昵称的场景备注补商户因子`() {
        assertEquals(
            "微信转账 · 张三",
            SceneMerchantPolicy.merchantForConfidence("", "微信转账 · 张三")
        )
    }

    @Test
    fun `只有场景前缀不补商户因子`() {
        assertEquals(
            "",
            SceneMerchantPolicy.merchantForConfidence("", "微信转账")
        )
    }

    @Test
    fun `前缀后为空也不补商户因子`() {
        assertEquals(
            "",
            SceneMerchantPolicy.merchantForConfidence("", "微信转账 · ")
        )
    }
}
