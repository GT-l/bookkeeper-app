package com.azu.bookkeeper.automation.capture

/**
 * D5：识别灵敏度档位（纯函数，无状态）。
 *
 * 三档只调节「愿意为多识别一帧付出多少代价」，不改变记账铁律：
 * 任何档位下都不猜金额、都不把单条证据当成交凭据。
 * - STRICT：不做页面武装，必须两帧才认，空闲 10s 轮询，误触发最少但可能漏；
 * - BALANCED：允许页面武装、两帧确认，空闲沿用降频后的 10s；
 * - LOOSE：允许页面武装、单帧即可，空闲回到快速 2.5s，更积极但更费电、无效识别更多。
 *
 * 本对象不读写 DataStore、不调用 OCR、不使用正则；配置存储见
 * AutomationSettingsDataStore.recognitionSensitivity，取值为本枚举的 ordinal。
 */

/** 灵敏度档位；ordinal 即落盘值（0 严格 / 1 均衡 / 2 宽松）。 */
enum class Sensitivity { STRICT, BALANCED, LOOSE }

object RecognitionSensitivity {

    /** 兼容 `RecognitionSensitivity.Sensitivity.STRICT` 的调用写法。 */
    typealias Sensitivity = com.azu.bookkeeper.automation.capture.Sensitivity

    /** 设置项展示文案。 */
    fun label(s: Sensitivity): String = when (s) {
        Sensitivity.STRICT -> "严格"
        Sensitivity.BALANCED -> "均衡"
        Sensitivity.LOOSE -> "宽松"
    }

    /** 设置项说明文案，按产品提示词给出档位取舍。 */
    fun description(s: Sensitivity): String = when (s) {
        Sensitivity.STRICT -> "误触发更少但可能漏识别"
        Sensitivity.BALANCED -> "平衡误触发与漏识别"
        Sensitivity.LOOSE -> "更积极但增加无效识别与电量"
    }

    /** 严格档不允许仅凭页面文案武装场景。 */
    fun allowsPageArming(s: Sensitivity): Boolean = s != Sensitivity.STRICT

    /** 宽松档之外都要求连续两帧证据，避免单帧残影误记。 */
    fun requiresTwoFrames(s: Sensitivity): Boolean = s != Sensitivity.LOOSE

    /** 空闲（非支付包）轮询间隔；档位越积极间隔越短。 */
    fun idleInterval(s: Sensitivity): Long = when (s) {
        Sensitivity.STRICT -> 10_000L
        Sensitivity.BALANCED -> PollIntervalPolicy.IDLE_SLOW_MS
        Sensitivity.LOOSE -> PollIntervalPolicy.FAST_MS
    }
}
