package com.azu.bookkeeper.automation.capture

import com.azu.bookkeeper.core.Constants
import com.azu.bookkeeper.core.SafeRegex

/**
 * 消费 App（美团 / 饿了么 / 滴滴 / 高德 / 携程 / 肯德基）订单详情页识别器。
 *
 * 设计原则：**消费 App 自己不做支付**——下单后调起微信/支付宝/云闪付扣款，
 * 再回到消费 App 的「订单详情页」展示一整套完整信息（金额 + 商户 + 订单号 + 状态）。
 * 识别链路与支付 App 不同：
 *
 * - **入口不是「支付确认页」而是「订单详情页」**。识别锚点是「订单号 + 金额 + 已完成类状态词」
 *   的**三条件联合**，单一条件永远不触发。
 * - **付款确认页天然排除**：「提交订单 / 立即下单」按钮页此时还没有订单号，
 *   ConsAppOrderRecognizer 的订单号硬闸会自动把它挡掉，不需要额外 ENTRY 逻辑。
 * - **与支付 App 成功页的去重**：交给 AmountTimeDedup（金额 + 秒级时间窗）和
 *   订单号指纹（consapp:{orderId}）双层保证。见 PaymentScreenRecognizer.sceneFor 注释。
 *
 * 为什么不动 PaymentScreenRecognizer 的冻结词表（COMMON_SUCCESS / ENTRY_TEXT / DETAIL_STRONG）：
 * 注释明确说「不要改冻结对象」。这里把消费 App 识别作为独立 fallback 插在 classify() 的
 * ENTRY 之后、UNKNOWN 之前，不触碰前面所有支付 App 的冻结词表分支。
 */
object ConsAppOrderRecognizer {

    /** 支持识别的消费 App 包名（与 Constants.PAYMENT_PACKAGES 扩展部分保持一致）。 */
    val shopping = setOf(
        "com.taobao.taobao", "com.tmall.wireless", "com.jingdong.app.mall",
        "com.xunmeng.pinduoduo", "com.alibaba.wireless", "com.taobao.idlefish",
        "com.achievo.vipshop", "com.xingin.xhs", "com.smile.gifmaker"
    )
    val CONS_APP_PACKAGES = shopping + setOf(
        "com.sankuai.meituan",
        "com.sankuai.meituan.takeoutnew",
        "me.ele",
        "com.sdu.didi.psnger",
        "com.autonavi.minimap",
        "ctrip.android.view",
        "com.yek.android.kfc.activitys"
    )

    /**
     * 消费 App 订单详情页独有的状态词。
     *
     * 这些词不会出现在支付 App 成功页上（微信/支付宝只写「已支付/支付成功/转账成功」）：
     * - 「已完成」：最通用，美团/饿了么/滴滴/高德/携程/肯德基全部使用
     * - 「已服务」：滴滴/高德行程结束后
     * - 「已送达」：美团/饿了么外卖
     * - 「待评价」：消费 App 特有（已完成支付但用户还没评价）
     * - 「已核销」/「已消费」：到店核销类
     * - 「已出行」/「已乘车」：出行类
     * - 「已入住」/「已退房」：酒店类（携程）
     * - 「已出票」/「已改签」/「已完成支付」：票务类
     * - 「已取餐」/「已制作完成」：肯德基等餐饮自提
     *
     * 注意「已支付」在 COMMON_SUCCESS 里已经存在——如果消费 App 页面同时有「已支付」，
     * 那 classify() 第 5 步（通用成功词）会先命中，不会走到这里。这里处理的是那些
     * **只有消费 App 自己状态词、没有通用成功词**的页面。
     */
    val CONS_APP_STATUS_WORDS = listOf(
        "已完成", "已服务", "已送达", "分钟送达", "准时送达", "待评价",
        "已核销", "已消费", "已出行", "已乘车",
        "已入住", "已退房", "已出票", "已改签", "已完成支付",
        "已取餐", "已制作完成"
    )

    /**
     * 消费 App 订单详情页强特征词（辅助判定，用于兜底）：
     * 订单列表滑到单笔详情时，有时只有「订单号 + 金额 + 品牌词」，
     * 状态词被折叠在子节点里。此时品牌词作为弱信号补足三条件。
     */
    private val CONS_APP_BRAND_WORDS = listOf(
        "美团外卖", "美团优选", "饿了么",
        "滴滴出行", "滴滴打车", "高德打车",
        "携程", "肯德基"
    )

    /**
     * 订单号 token：标签后 16 字符内必须有数字。
     * v1.7.9：允许标签与数字之间跨一个换行（饿了么等 OCR 常输出「订单号\n8041...」），
     * 但只允许空白/冒号/# 字符，绝不跨其他中文标签，避免错配到下一行字段。
     */
    private val ORDER_ID_TOKEN = SafeRegex.of(
        """(?:交易单号|商户单号|订单编号|订单号|交易编号|转账单号|单号)(?:[ \t\u3000:：#]|\n){0,16}[0-9]"""
    )

    /** 标签行：从"订单号: 2026..."这类行里抽出纯数字。 */
    private val ORDER_ID_LABEL_NUMERIC = SafeRegex.of(
        """(?:订单号|订单编号|交易单号|商户单号|单号)[^\d]{0,8}(\d{10,32})"""
    )

    /**
     * 判定：这是不是一张消费 App 的订单详情页，且已完成支付？
     *
     * 三条件联合硬闸，任一不满足直接返回 false：
     * 1. 包名必须是消费 App
     * 2. 文本必须含订单号（标签 + 数字）——「提交订单」按钮页此时还没生成订单号，天然排除
     * 3. 文本必须含金额（¥ / ￥ / 实付 / 实付款 / 订单金额 / 支付金额 任一）
     * 4. 文本必须含完成态信号（状态词或消费 App 品牌词）——避免把列表页滑停的瞬间误判成单笔详情
     */
    fun isConsAppOrder(pkg: String, text: String): Boolean {
        if (pkg !in CONS_APP_PACKAGES) return false
        if (text.isBlank()) return false
        val text = com.azu.bookkeeper.automation.ocr.OcrTextNormalizer.normalize(text)
        if (pkg in shopping) return BillPagePolicy.shoppingReceipt(text)
        val joined = OrderIdLineJoiner.join(text)
        val compactText = text.filterNot { it.isWhitespace() }
        val longSerialToken = com.azu.bookkeeper.core.SafeRegex.of("""(?:^|[^0-9])[0-9]{12,24}(?:[^0-9]|$)""")
        // 饿了么等 OCR 块排序会把「8041... 复制」排在「订单号」上一行，只要标签存在且有独立长单号即认。
        val hasOrderId = ORDER_ID_TOKEN.containsMatchIn(joined) ||
            (longSerialToken.containsMatchIn(text) && ("订单号" in compactText || "订单编号" in compactText))
        val hasAmount = text.contains('¥') || text.contains('￥') ||
            text.contains("实付") || text.contains("实付款") ||
            text.contains("订单金额") || text.contains("支付金额") ||
            text.contains("付款金额")
        if (!hasAmount) return false
        // v1.7.9：肯德基等自提餐饮详情页用「取餐号」或仅标题「订单详情」而没有纯数字订单号；
        // 在「可解析实付金额 + 订单详情/取餐号锚点 + 完成态（下方再判）」同时满足时豁免纯数字单号。
        val nonIdAnchor = ("订单详情" in compactText || "取餐号" in compactText) &&
            com.azu.bookkeeper.automation.ocr.PaidAmount.resolved(text) != null
        if (!hasOrderId && !nonIdAnchor) return false
        val compact = text.replace("\n", "").replace(" ", "")
        val hasStatus = CONS_APP_STATUS_WORDS.any { compact.contains(it) }
        val hasBrand = CONS_APP_BRAND_WORDS.any { text.contains(it) }
        return hasStatus || hasBrand
    }

    /**
     * 从消费 App 订单详情页里抽出订单号（用于跨源去重的指纹）。
     * 与 classify() / PaymentEvidence 同口径：标签后 10-32 位数字。
     */
    fun extractOrderId(text: String): String = runCatching {
        val joined = OrderIdLineJoiner.join(text)
        ORDER_ID_LABEL_NUMERIC.find(joined)?.groupValues?.getOrNull(1).orEmpty()
            .ifBlank { ORDER_ID_LABEL_NUMERIC.find(text)?.groupValues?.getOrNull(1).orEmpty() }
    }.getOrDefault("")

    /**
     * 与 PaymentScreenRecognizer.recognize 同口径的封装，供 PaymentScreenRecognizer.classify()
     * 在 ENTRY 之后、UNKNOWN 之前调用，作为消费 App 的独立 fallback。
     */
    fun recognize(
        pkg: String,
        text: String
    ): PaymentScreenRecognizer.Recognition? {
        if (!isConsAppOrder(pkg, text)) return null
        val scene = when (pkg) {
            "com.sankuai.meituan", "com.sankuai.meituan.takeoutnew" -> PaymentScene.MEITUAN_ORDER
            "me.ele" -> PaymentScene.ELEME_ORDER
            "com.sdu.didi.psnger" -> PaymentScene.DIDI_RIDE
            "com.autonavi.minimap" -> PaymentScene.GAODE_RIDE
            "ctrip.android.view" -> PaymentScene.CTRIP_ORDER
            "com.yek.android.kfc.activitys" -> PaymentScene.KFC_ORDER
            else -> PaymentScene.UNKNOWN
        }
        val orderId = extractOrderId(text)
        // 置信度：三条件联合硬闸，已经排除了大多数误判源，给 0.85 与微信/支付宝商户支付同档
        return PaymentScreenRecognizer.Recognition(
            screen = PaymentScreen.SUCCESS,
            reason = "consAppOrder:$pkg" + if (orderId.isNotBlank()) "+orderId=$orderId" else "",
            confidence = 0.85f,
            scene = scene,
            direction = BillDirection.EXPENSE
        )
    }
}
