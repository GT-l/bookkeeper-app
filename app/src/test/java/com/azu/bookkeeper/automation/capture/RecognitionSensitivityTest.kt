package com.azu.bookkeeper.automation.capture

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** D5：识别灵敏度档位与轮询间隔，档位只影响时机，不改变记账铁律。 */
class RecognitionSensitivityTest {

    @Test
    fun `三档标签文案`() {
        assertEquals("严格", RecognitionSensitivity.label(Sensitivity.STRICT))
        assertEquals("均衡", RecognitionSensitivity.label(Sensitivity.BALANCED))
        assertEquals("宽松", RecognitionSensitivity.label(Sensitivity.LOOSE))
    }

    @Test
    fun `三档说明文案`() {
        assertTrue(RecognitionSensitivity.description(Sensitivity.STRICT).contains("误触发更少但可能漏识别"))
        assertTrue(RecognitionSensitivity.description(Sensitivity.BALANCED).contains("平衡"))
        assertTrue(RecognitionSensitivity.description(Sensitivity.LOOSE).contains("更积极但增加无效识别与电量"))
    }

    @Test
    fun `严格档不允许页面武装`() {
        assertFalse(RecognitionSensitivity.allowsPageArming(Sensitivity.STRICT))
        assertTrue(RecognitionSensitivity.allowsPageArming(Sensitivity.BALANCED))
        assertTrue(RecognitionSensitivity.allowsPageArming(Sensitivity.LOOSE))
    }

    @Test
    fun `宽松档不需要两帧证据`() {
        assertFalse(RecognitionSensitivity.requiresTwoFrames(Sensitivity.LOOSE))
        assertTrue(RecognitionSensitivity.requiresTwoFrames(Sensitivity.STRICT))
        assertTrue(RecognitionSensitivity.requiresTwoFrames(Sensitivity.BALANCED))
    }

    @Test
    fun `空闲轮询间隔按档位递减`() {
        assertEquals(10_000L, RecognitionSensitivity.idleInterval(Sensitivity.STRICT))
        assertEquals(PollIntervalPolicy.IDLE_SLOW_MS, RecognitionSensitivity.idleInterval(Sensitivity.BALANCED))
        assertEquals(PollIntervalPolicy.FAST_MS, RecognitionSensitivity.idleInterval(Sensitivity.LOOSE))
        assertTrue(RecognitionSensitivity.idleInterval(Sensitivity.LOOSE) < RecognitionSensitivity.idleInterval(Sensitivity.BALANCED))
    }

    @Test
    fun `均衡档允许武装且要求两帧`() {
        assertTrue(RecognitionSensitivity.allowsPageArming(RecognitionSensitivity.Sensitivity.BALANCED))
        assertTrue(RecognitionSensitivity.requiresTwoFrames(RecognitionSensitivity.Sensitivity.BALANCED))
    }

    @Test
    fun `枚举序号即落盘值均衡为一`() {
        assertEquals(0, Sensitivity.STRICT.ordinal)
        assertEquals(1, Sensitivity.BALANCED.ordinal)
        assertEquals(2, Sensitivity.LOOSE.ordinal)
    }
}
