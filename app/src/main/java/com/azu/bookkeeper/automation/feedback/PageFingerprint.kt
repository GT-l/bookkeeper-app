package com.azu.bookkeeper.automation.feedback

import com.azu.bookkeeper.core.SafeRegex
import com.azu.bookkeeper.core.md5

/**
 * v1.4.2：页面结构指纹——用户纠错反馈闭环的「键」。
 *
 * 【这个闭环为什么这样设计（完整设计说明）】
 *
 * 1. 为什么用滑动窗口而不是累计总数：
 *    识别质量不是常量——换手机、换 ROM、换支付场景、OCR 升级都会让同一个页面的表现漂移。
 *    如果用「历史累计误报率」做判断，早期犯过的错会被永久记住，后期已经变好的页面再也翻不了身；
 *    反过来，一个刚开始误报的新页面也会被大量历史正确样本稀释，迟迟不被处置。
 *    所以用最近 20 条（FeedbackAdaptionPolicy.WINDOW_SIZE）的滑动窗口，只看「最近的识别质量」，
 *    同时窗口有界、不会随使用时长无限增长。累计总数 total/wrong 只用于统计，不参与处置判定。
 *
 * 2. 为什么分层处置（NONE / REQUIRE_CONFIRM / SUPPRESS）：
 *    一刀切必然两难：全部自动入账会错记，稍有可疑就拒绝会漏记。
 *    分层后，轻度可疑（误报率 ≥ 0.3）只要求人工确认，不阻断记账；
 *    高度可疑（误报率 ≥ 0.6 或末尾连续 3 次误报）才硬抑制、不自动入账。
 *    用户只需要为少数可疑页面多按一次确认，而不是为所有页面买单。
 *
 * 3. 为什么可恢复：
 *    一次错就永久拉黑会漏记——页面会改版、商户会换模板、用户场景会变。
 *    所以抑制有明确期限（7 天），到期进入观察期：连续 3 次正确就归零重新学习，
 *    仍有误报才重新抑制；30 天没有任何事件则统计清零（隐私 + 有界）。
 *    时钟回拨按「刚发生过」处理，不产生负的时间差。
 *
 * 4. 依据是什么：
 *    - 用户纠错（点「记错了」/删除误记）是最干净的负反馈标注：它来自真实用户、与具体页面一一对应，
 *      无需人工打标，也不存在「模型自己判自己」的循环依赖。
 *    - 单一全局阈值会漂移：不同页面、不同 ROM、不同 OCR 版本的质量分布不同，全局阈值必然误伤。
 *    - 一次错就永久拉黑会漏记：必须给页面改版后的自愈机会。
 *    → 因此形成「按页面指纹 + 滑动窗口 + 分层处置 + 到期可恢复」的闭环。
 *
 * 【本类的职责】
 * 把页面文本归一化成稳定的「页面结构签名」：剥离金额、≥6 位连续数字（订单号/交易单号/时间戳）、
 * 完整日期时间，保留中文结构词（支付成功/转账/收款/账单详情/收款方/实付等）与英文标签。
 * 这样同一页面在不同金额、不同单号、不同时间下得到完全相同的 fingerprint，
 * 反馈才能准确落到「同一类页面」上，而不是散落到每一笔交易。
 *
 * 稳定性细节：所有正则一律走 [SafeRegex.of]（Android 17 ICU 对字符类里的反斜杠空白写法解析不一致，
 * 编译失败会变成 ExceptionInInitializerError 并拖垮整个类）；这里统一用 [ \t\n\r] 显式空白集合。
 * 文本先取前 200 字再归一化，避免超长文本拖慢主线程；空文本也有确定结果，不抛异常。
 */
object PageFingerprint {

    /** 归一化前最多取多少个字符：反馈键只需要结构，不需要全文。 */
    private const val MAX_TEXT_CHARS = 200

    /** 字符类统一用显式空白集合，不在字符类里使用反斜杠空白写法。 */
    private const val BLANK = "[ \\t\\n\\r]"

    private val DATE_TIME = SafeRegex.of(
        "\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}$BLANK+(?:上午|下午)?\\d{1,2}:\\d{2}(?::\\d{2})?"
    )
    private val CN_FULL_DATE = SafeRegex.of(
        "\\d{4}年\\d{1,2}月\\d{1,2}日(?:\\d{1,2}:\\d{2}(?::\\d{2})?)?"
    )
    private val ISO_DATE = SafeRegex.of("\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}")
    private val CN_MONTH_DAY = SafeRegex.of("\\d{1,2}月\\d{1,2}日")
    private val CN_YEAR = SafeRegex.of("\\d{4}年")
    private val CLOCK = SafeRegex.of("\\d{1,2}:\\d{2}(?::\\d{2})?")
    private val AMOUNT_SYMBOL = SafeRegex.of(
        "[¥￥]$BLANK*\\d+(?:[,，]\\d{3})*(?:\\.\\d+)?(?:元)?"
    )
    private val AMOUNT_YUAN = SafeRegex.of(
        "\\d+(?:[,，]\\d{3})*(?:\\.\\d+)?$BLANK*元"
    )
    private val LONG_DIGITS = SafeRegex.of("\\d{6,}")
    private val WHITESPACE = SafeRegex.of("$BLANK+")

    /**
     * 把页面文本归一化成稳定的页面结构签名。
     *
     * 顺序很关键：先处理「日期时间 / 金额」这类带有分隔符的复合结构，
     * 再处理 ≥6 位裸数字（此时复合结构已被占位符替换，不会被误伤），最后折叠空白。
     */
    fun normalize(text: String): String {
        var s = text.take(MAX_TEXT_CHARS)
        s = DATE_TIME.replace(s, "<DT>")
        s = CN_FULL_DATE.replace(s, "<DATE>")
        s = ISO_DATE.replace(s, "<DATE>")
        s = CN_MONTH_DAY.replace(s, "<DATE>")
        s = CN_YEAR.replace(s, "<YEAR>")
        s = CLOCK.replace(s, "<TIME>")
        s = AMOUNT_SYMBOL.replace(s, "<AMT>")
        s = AMOUNT_YUAN.replace(s, "<AMT>")
        s = LONG_DIGITS.replace(s, "<NUM>")
        return WHITESPACE.replace(s, "")
    }

    /**
     * 页面指纹：`包名|归一化结构签名` 的 MD5。
     *
     * 包名参与哈希，避免不同 App 的相似页面互相污染；MD5 走 [md5] 扩展，
     * 固定 UTF-8 字节与 Locale.ROOT 格式化，跨设备/跨版本稳定。
     */
    fun of(packageName: String, text: String): String = "$packageName|${normalize(text)}".md5()
}
