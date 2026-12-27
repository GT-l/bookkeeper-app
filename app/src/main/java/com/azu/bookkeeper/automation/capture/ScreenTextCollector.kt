package com.azu.bookkeeper.automation.capture

import android.graphics.Rect
import android.view.accessibility.AccessibilityNodeInfo

/**
 * 屏幕节点文本采集与规范化（v1.3.1 起为**两条识屏链路的唯一入口**）。
 *
 * 为什么必须收敛到一个类：
 * 1. v1.3.0 的自动识屏在遍历后 `child.recycle()`，而它会对 event.source /
 *    rootInActiveWindow / getWindows() 拿到的多个根节点依次遍历 —— 这些 root 常常
 *    **共享同一棵子树**。第一次遍历把子节点回收后，后续遍历只剩根节点自身那一两行
 *    文本（实测只剩「支付」）。摇一摇用的 readScreenSnapshot() 不 recycle，
 *    于是同一页面两条链路读到的内容完全不同。
 * 2. 多根节点直接字符串相加会让同一行重复 3~4 次，6000 字上限被噪声吃满，
 *    真正的金额/商户行反而在后面被截断。
 *
 * 现在统一：整页优先 + 按行去重合并 + 不回收共享节点 + 按包名补齐结构化标签行。
 */
object ScreenTextCollector {

    const val MAX_DEPTH = 32
    /** v1.4.8（S-02）：非活动窗口（输入法 / 悬浮窗）浅挖 8 层，active 窗口仍走全深度 32。 */
    const val NON_ACTIVE_WINDOW_MAX_DEPTH = 8
    const val MAX_TEXT_LENGTH = 6000
    private const val MAX_LINES = 400

    /** 采集单棵节点树，返回按行去重后的纯文本快照。绝不 recycle 任何节点。 */
    fun collect(root: AccessibilityNodeInfo?, maxDepth: Int = MAX_DEPTH): String = runCatching {
        if (root == null) return ""
        val lines = LinkedHashSet<String>()
        walk(root, lines, 0, maxDepth)
        merge(lines)
    }.getOrDefault("")

    /** 微信虚拟节点可能有文字却没有坐标。仅在能验证单笔凭据时补入可见、无坐标的节点。 */
    fun collectVisible(root: AccessibilityNodeInfo?, windowBounds: Rect?, wechat: Boolean = false): String = runCatching {
        if (root == null) return ""
        val lines = LinkedHashSet<String>()
        val extended = if (wechat) LinkedHashSet<String>() else null
        walkVisible(root, lines, 0, windowBounds, NodeBudget(), extended)
        if (extended == null) return merge(lines)
        val visible = WechatReceipt.prepare(PaymentScreenRecognizer.WECHAT, merge(lines))
        if (extended.size == lines.size) return visible
        ForegroundTarget.recoverWechat(visible, WechatReceipt.prepare(PaymentScreenRecognizer.WECHAT, merge(extended)))
    }.getOrDefault("")

    // 不可见容器也可能有可见子节点，用节点数和时间双限额约束 Binder 遍历。
    // 微信重型页面常见 600~1200 节点，且每次 getChild/text/bounds 都是一次 Binder IPC；
    // 600 节点 / 1.2s 会在读到金额、单号前就把树截断，只剩导航与字段名。
    private class NodeBudget {
        private val start = System.nanoTime()
        private var remaining = 1600
        fun exhausted() = remaining <= 0 || System.nanoTime() - start >= 2_500_000_000L
        fun visit() { remaining-- }
    }

    private fun walkVisible(
        node: AccessibilityNodeInfo,
        out: LinkedHashSet<String>,
        depth: Int,
        windowBounds: Rect?,
        budget: NodeBudget, extended: LinkedHashSet<String>?
    ) {
        if (depth > MAX_DEPTH || out.size >= MAX_LINES || budget.exhausted()) return
        budget.visit()
        val visible = runCatching { node.isVisibleToUser }.getOrDefault(true)
        // WebView 的虚拟容器可能标为不可见，但其可见子节点仍有有效坐标。
        val bounds = Rect()
        val hasBounds = runCatching {
            node.getBoundsInScreen(bounds)
            !bounds.isEmpty
        }.getOrDefault(false)
        if (hasBounds && windowBounds != null && !Rect.intersects(bounds, windowBounds)) return
        if (visible && (hasBounds || extended != null) && !node.isPassword) {
            val primary = runCatching { node.text?.toString()?.trim().orEmpty() }.getOrDefault("")
            val secondary = runCatching { node.contentDescription?.toString()?.trim().orEmpty() }.getOrDefault("")
            for (value in listOf(primary, secondary)) {
                if (value.isEmpty()) continue
                if (hasBounds) out.add(value)
                extended?.add(value)
            }
        }
        val children = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until children) {
            if (budget.exhausted() || out.size >= MAX_LINES) break
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            walkVisible(child, out, depth + 1, windowBounds, budget, extended)
        }
    }

    private fun walk(
        node: AccessibilityNodeInfo,
        out: LinkedHashSet<String>,
        depth: Int,
        maxDepth: Int = MAX_DEPTH
    ) {
        if (depth > maxDepth || out.size >= MAX_LINES) return
        val primary = runCatching { node.text?.toString()?.trim().orEmpty() }.getOrDefault("")
        val secondary = runCatching { node.contentDescription?.toString()?.trim().orEmpty() }.getOrDefault("")
        if (primary.isNotEmpty()) out.add(primary)
        if (secondary.isNotEmpty() && secondary != primary) out.add(secondary)
        val children = runCatching { node.childCount }.getOrDefault(0)
        for (i in 0 until children) {
            val child = runCatching { node.getChild(i) }.getOrNull() ?: continue
            walk(child, out, depth + 1, maxDepth)
            // 不 recycle：这些节点可能来自共享子树，还要被其它 root 再读一次。
            // 系统会在窗口销毁时统一回收，Java 层重复 recycle 是 v1.3.0 的回归源头。
        }
    }

    /** 多根节点 / 多段文本合并：按行 trim、去空、去重、保序、限长。 */
    fun merge(parts: Collection<String>): String {
        val seen = HashSet<String>()
        val result = StringBuilder()
        for (part in parts) {
            for (line in part.lineSequence()) {
                val value = line.trim()
                if (value.isEmpty() || !seen.add(value)) continue
                val room = MAX_TEXT_LENGTH - result.length
                result.append(value, 0, minOf(room, value.length))
                if (result.length == MAX_TEXT_LENGTH) return result.toString()
                result.append('\n')
                if (result.length == MAX_TEXT_LENGTH || seen.size == MAX_LINES) return result.toString()
            }
        }
        return result.toString()
    }

    /** 单个根节点也要过一遍规范化（去掉空行与重复行），保证与多根路径输出一致。 */
    fun normalize(text: String): String = merge(listOf(text))

    /** 文本稀疏到不足以解析：有效行 < 3 或总长 < 8，触发有界重读。 */
    fun isSparse(text: String): Boolean {
        val lines = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
        return lines.size < 3 || text.length < 8
    }

    /** 按包名补齐结构化标签行；自动识屏与摇一摇必须调用同一入口。 */
    fun refine(packageName: String, text: String): String {
        val pkg = PaymentScreenRecognizer.normalizePackage(packageName)
        return when (pkg) {
            PaymentScreenRecognizer.WECHAT -> PaymentScreenRecognizer.refineWeChatText(WechatReceipt.prepare(pkg, text))
            // v1.3.28：抖音走严格订单解析（冻结文件 PaymentScreenRecognizer 不动）
            PaymentScreenRecognizer.DOUYIN -> refineDouyinOrder(text)
            else -> text
        }
    }

    /**
     * v1.3.28：抖音订单页结构化文本。
     *
     * 冻结文件里的 `refineDouyinText` 会在「实付」行里取**第一个数字**，
     * 「实付 共2件 ¥19.90」会把 2 当金额；而且从来不补商品说明，备注只剩店铺名。
     * 转账 / 红包判定文件按用户要求冻结，不能改，因此在这里接管抖音分支，
     * 用 [DouyinOrderParser] 的明确标签规则重做。
     *
     * 只处理「订单现场」：收银台也会写「实付 ¥xx」，不能因为一个标签就补结构化行。
     */
    private fun refineDouyinOrder(text: String): String {
        if (text.isBlank()) return text
        // v1.3.37：先把「订单号 / 交易单号」这类标签行与下一行的长数字串拼到同一行。
        // 冻结的 PaymentScreenRecognizer.hasOrderId 用「全文 48 字窗口」判定，跨行也能命中，
        // 于是抖音订单页被判成 DOUYIN_ORDER；可紧随其后的严格闸门 StrictOrderId.hasOrderId
        // 按**行**判定 —— OCR 把标签和值拆成两行时它判 false，整页被拦下不提交
        //（用户反馈「抖音订单界面现在也不识别了」）。归一化后再交给严格闸门。
        val normalized = OrderIdLineJoiner.join(text)
        val lines = normalized.lines().map { it.trim() }.filter { it.isNotEmpty() }
        val isOrderPage = lines.any { PaymentScreenRecognizer.isDetailText(it) } ||
            (lines.any { it.contains("实付") } &&
                DOUYIN_ORDER_CONTEXT.any { ctx -> lines.any { it.contains(ctx) } })
        if (!isOrderPage) return normalized

        val fields = DouyinOrderParser.resolve(lines)
        val hasAmountLabel = lines.any { it.startsWith("金额：") }
        val hasMerchantLabel = lines.any { it.startsWith("商户：") }
        val hasGoodsLabel = lines.any {
            it.startsWith("商品说明：") || it.startsWith("商品名称：") ||
                it.startsWith("订单标题：") || it.startsWith("购买内容：")
        }
        val appendAmount = fields.hasAmount && !hasAmountLabel
        val appendMerchant = fields.merchant.isNotEmpty() && !hasMerchantLabel
        val appendGoods = fields.goods.isNotEmpty() && !hasGoodsLabel
        // 即便没有可补的结构化行，也要返回归一化后的文本，让严格单号闸门看到拼接后的单号
        if (!appendAmount && !appendMerchant && !appendGoods) return normalized

        return buildString {
            append(normalized)
            if (!normalized.endsWith('\n')) append('\n')
            if (appendAmount) append("金额：").append(fields.amountRaw).append('\n')
            if (appendMerchant) append("商户：").append(fields.merchant).append('\n')
            // 补进结构化文本后，购买内容标签就能命中，备注由「商户 · 商品」正确组装
            if (appendGoods) append("商品说明：").append(fields.goods).append('\n')
        }
    }

    private val DOUYIN_ORDER_CONTEXT = listOf("订单", "交易", "已支付", "完成", "账单", "收货", "待评价")

    /** 诊断信息只说明节点规模，不保留聊天、交易对象或金额原文。 */
    fun preview(text: String): String =
        "lines=" + text.lineSequence().count { it.isNotBlank() } + ",chars=" + text.length
}
