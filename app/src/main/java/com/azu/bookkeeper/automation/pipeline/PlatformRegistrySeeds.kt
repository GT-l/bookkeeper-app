package com.azu.bookkeeper.automation.pipeline

import com.azu.bookkeeper.data.local.db.entity.PageSignatureEntity
import com.azu.bookkeeper.data.local.db.entity.PlatformEntity

/**
 * PlatformRegistry + PageSignature 种子数据初始化器（v1.4.0）。
 *
 * 设计原则（宁可漏识别，也不错记账）：
 * 1. 所有平台 enabled=true（允许进入 Gate 1 白名单）；
 * 2. 所有 PageSignature **默认 verified=false、autoCommit=false**——观察模式，不自动入账；
 * 3. PageSignature 只有 status_regex / amount_regex / structure_regex 同时命中才放行；
 * 4. 种子数据是候选目录，不代表已验证或允许自动入账；
 * 5. 未登记的平台一律不处理（默认全拒绝）。
 *
 * 种子平台：
 * - 微信：com.tencent.mm（v1.3.36 以来稳定识别）
 * - 支付宝：com.eg.android.AlipayGphone（v1.3.36 以来稳定识别）
 * - 云闪付：com.unionpay / com.chinapay.pay（v1.3.8 加入白名单）
 * - 银行：com.icbc / com.ccb / com.android.bankccc（候选，无真样本）
 * - 抖音：com.ss.android.ugc.aweme（v1.3.6 加入免密支付）
 * - 消费 App：美团/饿了么/滴滴/高德/携程/肯德基（v1.3.40 加入，无真样本验证）
 */
object PlatformRegistrySeeds {

    fun platforms(): List<PlatformEntity> = listOf(
        PlatformEntity(
            platformId = "wechat",
            platformName = "微信",
            packageNamesJson = """["com.tencent.mm"]""",
            enabled = true,
            supportedScenesJson = """["payment_success","merchant_pay","transfer_out","transfer_in","red_packet_out","red_packet_in","withdraw"]""",
            platformVersion = "8.x",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "alipay",
            platformName = "支付宝",
            packageNamesJson = """["com.eg.android.AlipayGphone"]""",
            enabled = true,
            supportedScenesJson = """["payment_success","merchant_pay","transfer_out","transfer_in","red_packet_out","red_packet_in","withdraw","refund"]""",
            platformVersion = "10.x",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "unionpay",
            platformName = "云闪付",
            packageNamesJson = """["com.unionpay","com.chinapay.pay"]""",
            enabled = true,
            supportedScenesJson = """["payment_success","transfer_out","transfer_in","refund"]""",
            platformVersion = "9.x",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "douyin",
            platformName = "抖音",
            packageNamesJson = """["com.ss.android.ugc.aweme"]""",
            enabled = true,
            supportedScenesJson = """["order_payment_success","merchant_pay"]""",
            platformVersion = "v28.x",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "bank",
            platformName = "银行类",
            packageNamesJson = """["com.icbc","com.ccb","com.android.bankccc"]""",
            enabled = true,
            supportedScenesJson = """["debit_detail","credit_detail","transfer_success","deposit_success","consume_detail","refund"]""",
            platformVersion = "various",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "meituan",
            platformName = "美团",
            packageNamesJson = """["com.sankuai.meituan","com.sankuai.meituan.takeoutnew"]""",
            enabled = true,
            supportedScenesJson = """["order_payment_success","refund"]""",
            platformVersion = "v12.x",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "eleme",
            platformName = "饿了么",
            packageNamesJson = """["me.ele"]""",
            enabled = true,
            supportedScenesJson = """["order_payment_success","refund"]""",
            platformVersion = "v10.x",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "didi",
            platformName = "滴滴出行",
            packageNamesJson = """["com.sdu.didi.psnger"]""",
            enabled = true,
            supportedScenesJson = """["ride_payment_success","refund"]""",
            platformVersion = "v6.x",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "gaode",
            platformName = "高德地图",
            packageNamesJson = """["com.autonavi.minimap"]""",
            enabled = true,
            supportedScenesJson = """["ride_payment_success","refund"]""",
            platformVersion = "v15.x",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "ctrip",
            platformName = "携程",
            packageNamesJson = """["ctrip.android.view"]""",
            enabled = true,
            supportedScenesJson = """["order_payment_success","refund"]""",
            platformVersion = "v7.x",
            lastVerifiedAt = 0L
        ),
        PlatformEntity(
            platformId = "kfc",
            platformName = "肯德基",
            packageNamesJson = """["com.yek.android.kfc.activitys"]""",
            enabled = true,
            supportedScenesJson = """["order_payment_success","refund"]""",
            platformVersion = "v6.x",
            lastVerifiedAt = 0L
        )
    )

    /**
     * PageSignature 候选种子——所有 verified=false、autoCommit=false（观察模式）。
     *
     * required_all 三类：status / amount / structure 必须**同时**命中才放行。
     * structure_regex 里的词是交易页面独有的结构词——订单号、交易时间、商户名……
     * 付款确认页、密码输入页、订单列表页永远不会同时出现三类词。
     */
    fun signatures(): List<PageSignatureEntity> = listOf(
        // ---------- 微信 ----------
        PageSignatureEntity(
            signatureId = "wx_payment_success_v1",
            platformId = "wechat",
            packageName = "com.tencent.mm",
            scene = "merchant_pay",
            forbiddenAnyJson = """["确认付款","请输入支付密码","请验证指纹","请验证人脸","付款码","收款码","零钱","余额明细","转账卡片","红包卡片","账单列表","交易记录","银行卡","选择支付方式"]""",
            requiredStatusJson = """["支付成功","付款成功","交易成功","扣款成功","已支付","支付完成"]""",
            requiredAmountJson = """["实付款","实付金额","支付金额","付款金额","交易金额","支出¥","消费¥"]""",
            requiredStructureJson = """["交易单号","商户单号","商品","商户","支付时间","交易时间"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.WechatPaymentParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),

        // ---------- 支付宝 ----------
        PageSignatureEntity(
            signatureId = "alipay_payment_success_v1",
            platformId = "alipay",
            packageName = "com.eg.android.AlipayGphone",
            scene = "merchant_pay",
            forbiddenAnyJson = """["确认付款","请输入支付密码","请验证指纹","请验证人脸","付款码","收款码","余额","账单","交易记录","银行卡","选择支付方式"]""",
            requiredStatusJson = """["支付成功","付款成功","交易成功","扣款成功","已支付"]""",
            requiredAmountJson = """["实付款","实付金额","支付金额","订单金额","支出¥","消费¥"]""",
            requiredStructureJson = """["交易号","商户订单号","商品","商户","付款时间","交易时间"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.AlipayPaymentParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),

        // ---------- 云闪付 ----------
        PageSignatureEntity(
            signatureId = "unionpay_payment_v1",
            platformId = "unionpay",
            packageName = "com.unionpay",
            scene = "payment_success",
            forbiddenAnyJson = """["确认付款","请输入支付密码","付款码","收款码"]""",
            requiredStatusJson = """["支付成功","交易成功","扣款成功"]""",
            requiredAmountJson = """["实付","支付金额","交易金额","支出¥","消费¥"]""",
            requiredStructureJson = """["交易流水号","商户号","商品","商户","支付时间"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.UnionPayParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),

        // ---------- 消费 App：美团订单详情 ----------
        PageSignatureEntity(
            signatureId = "meituan_order_detail_v1",
            platformId = "meituan",
            packageName = "com.sankuai.meituan",
            scene = "order_payment_success",
            forbiddenAnyJson = """["提交订单","立即下单","确认订单","选择支付方式","待支付","确认付款","请输入密码","指纹","人脸","订单列表"]""",
            requiredStatusJson = """["已完成","已支付","已送达","待评价","已核销","已消费","已服务"]""",
            requiredAmountJson = """["实付款","实付金额","订单金额","支付金额","支出¥","消费¥"]""",
            requiredStructureJson = """["订单号","订单编号","交易时间","下单时间","支付时间"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.MeituanOrderParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),
        PageSignatureEntity(
            signatureId = "meituan_takeout_order_v1",
            platformId = "meituan",
            packageName = "com.sankuai.meituan.takeoutnew",
            scene = "order_payment_success",
            forbiddenAnyJson = """["提交订单","立即下单","确认订单","选择支付方式","待支付"]""",
            requiredStatusJson = """["已完成","已支付","已送达","待评价","已核销"]""",
            requiredAmountJson = """["实付款","实付金额","支付金额","订单金额","支出¥","消费¥"]""",
            requiredStructureJson = """["订单号","订单编号","交易时间","下单时间","支付时间"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.MeituanOrderParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),

        // ---------- 消费 App：饿了么 ----------
        PageSignatureEntity(
            signatureId = "eleme_order_detail_v1",
            platformId = "eleme",
            packageName = "me.ele",
            scene = "order_payment_success",
            forbiddenAnyJson = """["提交订单","立即下单","确认订单","选择支付方式","待支付","去支付"]""",
            requiredStatusJson = """["已完成","已支付","已送达","待评价","已核销","已消费"]""",
            requiredAmountJson = """["实付款","实付金额","订单金额","支付金额","支出¥","消费¥"]""",
            requiredStructureJson = """["订单号","订单编号","交易时间","下单时间","支付时间"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.ElemeOrderParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),

        // ---------- 消费 App：滴滴 ----------
        PageSignatureEntity(
            signatureId = "didi_ride_detail_v1",
            platformId = "didi",
            packageName = "com.sdu.didi.psnger",
            scene = "ride_payment_success",
            forbiddenAnyJson = """["叫车","立即叫车","确认订单","选择支付方式","待支付","去支付"]""",
            requiredStatusJson = """["已完成","已支付","已服务","已出行","已乘车"]""",
            requiredAmountJson = """["实付款","实付金额","支付金额","订单金额","支出¥","消费¥","车费"]""",
            requiredStructureJson = """["订单号","订单编号","交易时间","下单时间","支付时间","行程单号"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.DidiRideParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),

        // ---------- 消费 App：高德打车 ----------
        PageSignatureEntity(
            signatureId = "gaode_ride_detail_v1",
            platformId = "gaode",
            packageName = "com.autonavi.minimap",
            scene = "ride_payment_success",
            forbiddenAnyJson = """["立即叫车","确认订单","选择支付方式","待支付","去支付"]""",
            requiredStatusJson = """["已完成","已支付","已服务","已出行","已乘车"]""",
            requiredAmountJson = """["实付款","实付金额","支付金额","订单金额","支出¥","消费¥"]""",
            requiredStructureJson = """["订单号","订单编号","交易时间","下单时间","支付时间"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.GaodeRideParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),

        // ---------- 消费 App：携程 ----------
        PageSignatureEntity(
            signatureId = "ctrip_order_detail_v1",
            platformId = "ctrip",
            packageName = "ctrip.android.view",
            scene = "order_payment_success",
            forbiddenAnyJson = """["提交订单","立即预订","确认订单","选择支付方式","待支付","去支付"]""",
            requiredStatusJson = """["已完成","已支付","已出票","已入住","已核销","已改签","已完成支付"]""",
            requiredAmountJson = """["实付款","实付金额","支付金额","订单金额","支出¥","消费¥"]""",
            requiredStructureJson = """["订单号","订单编号","交易时间","下单时间","支付时间","订单编号"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.CtripOrderParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),

        // ---------- 消费 App：肯德基 ----------
        PageSignatureEntity(
            signatureId = "kfc_order_detail_v1",
            platformId = "kfc",
            packageName = "com.yek.android.kfc.activitys",
            scene = "order_payment_success",
            forbiddenAnyJson = """["提交订单","立即下单","确认订单","选择支付方式","待支付","去支付"]""",
            requiredStatusJson = """["已完成","已支付","已核销","已消费","已取餐","已制作完成"]""",
            requiredAmountJson = """["实付款","实付金额","支付金额","订单金额","支出¥","消费¥"]""",
            requiredStructureJson = """["订单号","订单编号","交易时间","下单时间","支付时间"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.KfcOrderParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        ),

        // ---------- 银行：候选（无真样本，不启用） ----------
        PageSignatureEntity(
            signatureId = "icbc_consume_v1",
            platformId = "bank",
            packageName = "com.icbc",
            scene = "consume_detail",
            forbiddenAnyJson = """["确认付款","请输入密码","付款码","收款码","余额","账单","交易记录","选择支付方式"]""",
            requiredStatusJson = """["交易成功","扣款成功","支付成功","消费成功"]""",
            requiredAmountJson = """["交易金额","支出¥","消费¥","实付"]""",
            requiredStructureJson = """["流水号","交易时间","交易金额","付款方","收款方","摘要"]""",
            parser = "com.azu.bookkeeper.automation.pipeline.BankExpenseParser",
            autoCommit = false,
            direction = "expense",
            version = 1,
            enabled = false, verified = false
        )
    )
}
