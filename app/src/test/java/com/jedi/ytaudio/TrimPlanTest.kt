package com.jedi.ytaudio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** 자르기 계획과 페이드 처리 검증 */
class TrimPlanTest {
    @Test fun keep_singlePart_withFades() {
        val p = TrimPlan.of(cut = false, startMs = 2000, endMs = 5000, durationMs = 10_000, fadeInMs = 1000, fadeOutMs = 2000)
        assertEquals(listOf(TrimPlan.Part(2000, 5000, 1000, 1500)), p.parts) // 페이드는 조각 길이의 절반까지
        assertEquals(3000, p.resultMs)
    }

    @Test fun cut_twoParts_joinedWithShortFade() {
        val p = TrimPlan.of(cut = true, startMs = 3000, endMs = 6000, durationMs = 10_000, fadeInMs = 0, fadeOutMs = 2000)
        assertEquals(2, p.parts.size)
        assertEquals(TrimPlan.Part(0, 3000, 0, TrimPlan.JOIN_FADE_MS), p.parts[0])        // 이어붙이는 곳만 짧게
        assertEquals(TrimPlan.Part(6000, 10_000, TrimPlan.JOIN_FADE_MS, 2000), p.parts[1]) // 곡 끝은 2초 페이드
        assertEquals(7000, p.resultMs)
    }

    @Test fun cut_fromStart_or_toEnd_leavesOnePart() {
        assertEquals(listOf(TrimPlan.Part(4000, 10_000, 0, 0)), TrimPlan.of(true, 0, 4000, 10_000, 0, 0).parts)
        assertEquals(listOf(TrimPlan.Part(0, 7000, 0, 0)), TrimPlan.of(true, 7000, 10_000, 10_000, 0, 0).parts)
        assertTrue("전부 지우면 남는 게 없음", TrimPlan.of(true, 0, 10_000, 10_000, 0, 0).parts.isEmpty())
    }

    @Test fun fadeGain_rampsLinearly() {
        val f = FadeAudioProcessor(fadeInMs = 1000, fadeOutMs = 1000, lengthMs = 4000)
        f.configure(AudioProcessor.AudioFormat(1000, 1, C.ENCODING_PCM_16BIT)) // 1프레임 = 1ms로 계산 쉽게
        assertEquals(0f, f.gainAt(0), 1e-3f)
        assertEquals(0.5f, f.gainAt(500), 1e-3f)
        assertEquals(1f, f.gainAt(2000), 1e-3f)
        assertEquals(0.5f, f.gainAt(3500), 1e-3f)
        assertEquals(0f, f.gainAt(4000), 1e-3f)
    }

    @Test fun fadeProcessor_scalesSamples() {
        val f = FadeAudioProcessor(fadeInMs = 1000, fadeOutMs = 0, lengthMs = 2000)
        f.configure(AudioProcessor.AudioFormat(1000, 1, C.ENCODING_PCM_16BIT)); f.flush()
        val inp = ByteBuffer.allocateDirect(2000 * 2).order(ByteOrder.nativeOrder())
        repeat(2000) { inp.putShort(10000) }; inp.flip()
        f.queueInput(inp)
        val out = f.output
        val samples = ShortArray(out.remaining() / 2) { out.getShort() }
        assertEquals(0, samples[0].toInt())
        assertEquals(5000.0, samples[500].toDouble(), 20.0)
        assertEquals(10000, samples[1500].toInt())
    }
}
