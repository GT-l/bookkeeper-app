package com.azu.bookkeeper.automation.ocr

import android.graphics.Bitmap

/**
 * v1.7.9：深色模式截图反色 + 亮度对比拉伸（纯函数可单测，Android 像素循环只按灰度映射）。
 *
 * 背景：系统深色模式下拼多多/京东订单详情底色亮度仅 ~30（均值 45~87），订单号等次级文字为
 * 中灰 ~120~150。仅做 RGB 反色后对比度不变，ML Kit 中文模型仍漏读单号。这里把原图亮度
 * lum 按 [45..120] 斜坡映射为「深底 → 纯白 255、亮字/彩色字 → 纯黑 0」的柔和二值化灰度图，
 * 抗锯齿边缘连续不锯齿，坐标尺寸与原图一致。
 */
object DarkModeOcr {
    const val DARK_MEAN_THRESHOLD = 115
    const val BG_LUM = 45
    const val FG_LUM = 120

    fun shouldInvert(meanLum: Int): Boolean = meanLum in 0 until DARK_MEAN_THRESHOLD

    /** 输入原图某像素亮度（0..255），输出深色底专用黑字白底灰度值（0=黑字，255=白底）。 */
    fun mapDarkLuminanceToGray(lum: Int): Int {
        if (lum <= BG_LUM) return 255
        if (lum >= FG_LUM) return 0
        return ((FG_LUM - lum) * 255) / (FG_LUM - BG_LUM)
    }

    fun meanLuminance(src: Bitmap): Int {
        if (src.width <= 0 || src.height <= 0) return 255
        val w = 32
        val h = 64
        val thumb = if (src.width == w && src.height == h) src else Bitmap.createScaledBitmap(src, w, h, true)
        try {
            val pixels = IntArray(w * h)
            thumb.getPixels(pixels, 0, w, 0, 0, w, h)
            var sum = 0L
            for (p in pixels) {
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                sum += (299L * r + 587L * g + 114L * b) / 1000L
            }
            return (sum / pixels.size).toInt()
        } finally {
            if (thumb !== src && !thumb.isRecycled) thumb.recycle()
        }
    }

    /** 逐行把 RGB 亮度映射成黑字白底灰度 Bitmap（只写 R=G=B=v，alpha=255）。 */
    fun invert(src: Bitmap): Bitmap {
        val w = src.width
        val h = src.height
        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val row = IntArray(w)
        val mapped = IntArray(w)
        for (y in 0 until h) {
            src.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                val p = row[x]
                val lum = ((299 * ((p shr 16) and 0xFF) + 587 * ((p shr 8) and 0xFF) + 114 * (p and 0xFF)) / 1000)
                val g = mapDarkLuminanceToGray(lum)
                mapped[x] = (0xFF shl 24) or (g shl 16) or (g shl 8) or g
            }
            out.setPixels(mapped, 0, w, 0, y, w, 1)
        }
        return out
    }
}
