package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** v1.3.33：聊天列表出现支付 / 银行字眼就自动记账的回归单测。 */
class WechatNonPaymentPageGuardTest {

    private fun skip(text: String, pkg: String = PaymentScreenRecognizer.WECHAT): Boolean =
        WechatNonPaymentPageGuard.shouldSkip(pkg, text)

    @Test
    fun `聊天列表里的微信支付和银行会话被跳过`() {
        val text = listOf(
            "微信", "搜索", "微信支付", "对方已收款", "14:20",
            "招商银行", "银行卡还款提醒", "昨天", "通讯录", "发现", "我"
        ).joinToString("\n")
        assertTrue(skip(text))
        // 冻结词表确实会把这条转账预览判成 SUCCESS——门禁必须在它之前拦住
        assertEquals(PaymentScreen.SUCCESS, PaymentScreenRecognizer.classify(
            PaymentScreenRecognizer.WECHAT, "", text
        ).screen)
    }

    @Test
    fun `我页面只有用户信息时被跳过`() {
        val text = listOf(
            "我", "昵称 阿祖", "微信号 azu_2026", "服务", "支付", "钱包", "卡包",
            "收藏", "朋友圈", "设置", "通讯录", "发现"
        ).joinToString("\n")
        assertTrue(skip(text))
    }

    @Test
    fun `联系人资料页带支付字眼也被跳过`() {
        val text = listOf(
            "设置备注和标签", "微信号 bank_friend", "地区 北京", "朋友圈", "发消息", "支付"
        ).joinToString("\n")
        assertTrue(skip(text))
    }

    @Test
    fun `通讯录页面被跳过`() {
        val text = listOf("通讯录", "新的朋友", "群聊", "标签", "公众号", "微信", "发现", "我")
            .joinToString("\n")
        assertTrue(skip(text))
    }

    @Test
    fun `会话列表即使没有底部tab也被跳过`() {
        val text = listOf(
            "搜索", "微信支付", "对方已收款", "12:30",
            "招商银行", "银行账单", "昨天"
        ).joinToString("\n")
        assertTrue(skip(text))
    }

    @Test
    fun `聊天详情页输入框提示被跳过`() {
        assertTrue(skip("转账成功\n按住说话\n发消息"))
    }

    @Test
    fun `真实微信支付结果页不误伤`() {
        val text = listOf(
            "支付成功", "¥21.60", "商户全称 喜茶", "支付时间 2026年11月30日 15:20"
        ).joinToString("\n")
        assertFalse(skip(text))
    }

    @Test
    fun `真实账单详情页不误伤`() {
        val text = listOf(
            "账单详情", "当前状态 支付成功", "交易单号 4200001234",
            "商户全称 聚客互动", "实付 ¥21.60", "支付时间 2026年11月30日 15:20"
        ).joinToString("\n")
        assertFalse(skip(text))
    }

    @Test
    fun `支付页里的银行卡选项不算银行会话`() {
        val text = listOf(
            "支付成功", "付款方式 招商银行(1234)", "银行卡", "¥88.00", "商户全称 便利蜂"
        ).joinToString("\n")
        assertFalse(skip(text))
    }

    @Test
    fun `微信支付四字不能被当成微信底部tab`() {
        // 只有「微信支付」而没有真实 tab 时，不能凭 tab 规则跳过
        val guard = WechatNonPaymentPageGuard.evaluate(
            PaymentScreenRecognizer.WECHAT, "微信支付\n¥21.60\n支付成功"
        )
        assertFalse(guard.skip)
        assertFalse(guard.reason.startsWith("homeTabs"))
    }

    @Test
    fun `非微信应用与空文本不处理`() {
        assertFalse(skip("微信支付", PaymentScreenRecognizer.ALIPAY))
        assertFalse(skip(""))
        assertFalse(skip("支付成功\n¥21.60", "com.ss.android.ugc.aweme"))
    }

    @Test
    fun `转账结果页带零钱结构词仍必须放行`() {
        // v1.4.1：旧词表只有「支付成功」系，转账页写的是「转账成功」+「零钱」，
        // evidence=false 后被判成 profile 页整轮跳过 —— 真机「转账页不识别」。
        val text = listOf(
            "转账成功", "转账金额", "¥200.00", "转账详情", "收款方 张三",
            "零钱", "我", "服务", "支付"
        ).joinToString("\n")
        assertTrue(WechatNonPaymentPageGuard.hasPaymentEvidence(text))
        assertFalse(skip(text))
    }

    @Test
    fun `收款结果页带钱包结构词仍必须放行`() {
        val text = listOf(
            "收款成功", "已存入零钱", "¥88.00", "收款方 李四",
            "零钱", "钱包", "服务", "我"
        ).joinToString("\n")
        assertTrue(WechatNonPaymentPageGuard.hasPaymentEvidence(text))
        assertFalse(skip(text))
    }

    @Test
    fun `聊天预览高频词不进入凭据词表避免老bug回归`() {
        // 「对方已收款」是聊天消息预览常用语，不能升级成页面凭据，
        // 否则会话列表又会被误判成支付现场。
        val preview = "对方已收款\n14:20\n微信支付\n搜索\n昨天"
        assertFalse(WechatNonPaymentPageGuard.hasPaymentEvidence(preview))
    }
}
