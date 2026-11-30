package com.azu.bookkeeper.automation.ocr

/**
 * v1.3.30：OCR 坐标级忽略区域（借鉴 Umi-OCR 的 ignore_area）。
 *
 * v1.3.27 的 [PageChromeFilter] 只在**文本层**排除页脚署名、条款链接等字串；
 * 但如果 OCR 把「财付通提供技术支持」读成错字，文本层就漏了。这里用 ML Kit
 * 给出的真实页面尺寸，在 OCR 结果进入解析链之前先把两个固定区域整段丢掉：
 *
 * - 顶部 [STATUS_BAR_RATIO]：状态栏（时间 / 电量 / 信号），从来不是交易字段；
 * - 底部 [FOOTER_RATIO]：导航条与页脚署名 / 条款 / 客服入口。
 *
 * 设计取舍：
 * - **只有在页面尺寸足够大时才生效**（[MIN_PAGE_HEIGHT]）。ocr 行框常常只覆盖
 *   内容区域，若页面高度未知或很小，按行框推断「底部」会把真实商户切掉，
 *   所以宁可不过滤。
 * - 只做排除、不新增任何候选行；最坏情况是少记一笔，不会多记。
 * - 纯函数，不依赖 Android，可直接喂坐标样本做单测。
 */
object OcrPageMask {

    /** 顶部状态栏占比。1080p 以上约 60~120px，覆盖状态栏但不碰到页面标题。 */
    const val STATUS_BAR_RATIO = 0.04f

    /** 底部导航 + 页脚占比。账单页的「财付通提供技术支持」固定在这一带。 */
    const val FOOTER_RATIO = 0.10f

    /** 小于这个高度（例如裁剪过的小图）不启用忽略区域，避免误伤真实行。 */
    const val MIN_PAGE_HEIGHT = 320

    /** 小于这个宽度时不做横向越界过滤（窄屏 / 横屏裁图）。 */
    const val MIN_PAGE_WIDTH = 320

    /**
     * 这一行是否落在忽略区域里。
     *
     * 注意这里**不检查 bottom > pageHeight**：部分 ROM 的截图旋转 / 缩放会让
     * bbox 略微越界，按越界丢弃会把真实行误伤；纵向只判「完全落在顶部或底部区域」。
     */
    fun isIgnored(line: OcrLine, pageWidth: Int, pageHeight: Int): Boolean {
        if (pageHeight < MIN_PAGE_HEIGHT) return false
        if (line.bottom <= pageHeight * STATUS_BAR_RATIO) return true
        if (line.top >= pageHeight * (1f - FOOTER_RATIO)) return true
        if (pageWidth >= MIN_PAGE_WIDTH && (line.right <= 0 || line.left >= pageWidth)) return true
        return false
    }

    /** 过滤掉忽略区域中的行；页面尺寸不可用时原样返回。 */
    fun filter(lines: List<OcrLine>, pageWidth: Int, pageHeight: Int): List<OcrLine> =
        if (pageHeight < MIN_PAGE_HEIGHT) lines else lines.filterNot { isIgnored(it, pageWidth, pageHeight) }

    /** 用剩余行按阅读顺序重建整页文本，保证 rawText 与 lines 一致。 */
    fun compose(lines: List<OcrLine>): String =
        lines.sortedWith(compareBy<OcrLine>({ it.top }, { it.left }))
            .joinToString("\n") { it.text }
}
