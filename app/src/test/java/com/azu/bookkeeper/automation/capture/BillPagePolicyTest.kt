package com.azu.bookkeeper.automation.capture

import org.junit.Assert.*
import org.junit.Test

class BillPagePolicyTest {
    private val wechat = PaymentScreenRecognizer.WECHAT

    @Test fun rejectMisleadingResultClassAndOrderFields() {
        listOf(
            "订单详情\n待付款\n实付 ¥30.00\n订单编号 1234567890123456",
            "支付失败\n交易单号 1234567890123456\n¥18.00",
            "交易关闭\n商品说明 手机\n支付时间 12:00\n¥39.00",
            "支付成功后可领取优惠券\n确认 支付\n¥5.00",
            "全部账单\n收款方 张三\n¥9.00\n¥25.00",
            "按住说话\n支付成功\n交易单号 1111111111111111\n¥10.00",
            "商品说明\n限时抢购 ¥18.00",
            "状态栏项目\n通知：微信支付\n支付成功 ¥20.00",
            "订单详情\n已取消\n实付 ¥20.00",
            "交易成功\n原价 ¥39.00\n实付 ¥0.00",
            "实付 ¥29.90\n实付 ¥9.90\n已支付",
            "已退款\n已存入零钱 ¥39.00",
            "支付成功即可获赠 ¥29.90",
            "微信支付\n优惠券 ¥4.00"
        ).forEach { text ->
            for (cls in listOf("", "WalletPayResultUI")) {
                assertFalse(text, BillPagePolicy.canSubmit(PaymentScreenRecognizer.classify(wechat, cls, text), text))
            }
        }
    }

    @Test fun realReceiptsAndPartialFrames() {
        listOf(
            "支付完成\n¥18.00\n完成",
            "转账成功\n已存入对方零钱\n¥50.00",
            "已收钱\n¥50.00",
            "账单详情\n-9.00\n支付时间 2026-12-23 12:00:00\n商户全称 小店",
            "订单详情\n已送达\n实付 ¥18.00\n原价 ¥25.00"
        ).forEach { text ->
            assertTrue(text, BillPagePolicy.hasEvidence(text))
            assertFalse(text, BillPagePolicy.needsAmount(text))
            assertTrue(text, BillPagePolicy.canSubmit(PaymentScreenRecognizer.classify(wechat, "", text), text))
        }
        assertTrue(BillPagePolicy.needsAmount("账单详情\n交易单号 1234567890123456"))
        assertTrue(BillPagePolicy.needsAmount("支付成功\n完成"))
        assertFalse(BillPagePolicy.needsAmount("支付成功\n￥\n10"))
    }

    @Test fun alipayReceiptAndCheckout() {
        val pkg = PaymentScreenRecognizer.ALIPAY
        val paid = "支付成功\n¥35.00\n付款方式 花呗\n完成"
        val waiting = "订单详情\n¥35.00\n确认付款\n付款方式 花呗"
        assertTrue(BillPagePolicy.canSubmit(PaymentScreenRecognizer.classify(pkg, "PayResultActivity", paid), paid))
        assertFalse(BillPagePolicy.canSubmit(PaymentScreenRecognizer.classify(pkg, "PayResultActivity", waiting), waiting))
    }

    @Test fun requireActiveWindow() {
        assertTrue(BillPagePolicy.matchesWindow(wechat, 42, "$wechat:tools", 42))
        assertFalse(BillPagePolicy.matchesWindow(wechat, 42, wechat, 43))
        assertFalse(BillPagePolicy.matchesWindow(wechat, 42, "com.android.systemui", 42))
        assertFalse(BillPagePolicy.matchesWindow(wechat, -1, "", -1))
    }
}
