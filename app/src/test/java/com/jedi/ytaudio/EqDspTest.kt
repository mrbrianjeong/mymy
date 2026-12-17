package com.jedi.ytaudio

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

/** 음향 효과 신호 처리 검증: 실제 사인파를 넣어 소리 크기 변화를 dB로 잰다 */
class EqDspTest {
    private val fs = 48000

    private fun sine(f: Double, amp: Double = 0.25, sec: Double = 1.0, stereo: Boolean = true): FloatArray {
        val n = (fs * sec).toInt(); val ch = if (stereo) 2 else 1
        return FloatArray(n * ch) { i -> (amp * sin(2 * PI * f * (i / ch) / fs)).toFloat() }
    }

    private fun rms(b: FloatArray, ch: Int = 0, channels: Int = 2, skipSec: Double = 0.3): Double {
        var s = 0.0; var c = 0
        var i = (fs * skipSec).toInt() * channels + ch
        while (i < b.size) { s += b[i] * b[i]; c++; i += channels }
        return sqrt(s / c)
    }

    /** 설정을 적용했을 때 주파수 f의 소리 크기 변화(dB) */
    private fun gainDb(s: EqSettings, f: Double): Double {
        val x = sine(f); val y = x.copyOf()
        EqDsp(fs, 2).apply { configure(s) }.process(y, y.size / 2)
        return 20 * log10(rms(y) / rms(x))
    }

    private fun on(gains: List<Float> = List(10) { 0f }, bass: Float = 0f, width: Float = 1f) =
        EqSettings(enabled = true, gains = gains, bass = bass, width = width)

    @Test fun flat_leavesSoundUnchanged() {
        val x = sine(1000.0); val y = x.copyOf()
        EqDsp(fs, 2).apply { configure(on()) }.process(y, y.size / 2)
        for (i in x.indices) assertEquals(x[i], y[i], 1e-5f)
    }

    @Test fun oneBand_boostsItsFrequency_only() {
        val s = on(List(10) { if (it == 5) 6f else 0f }) // 1kHz +6dB
        val at1k = gainDb(s, 1000.0); val at100 = gainDb(s, 100.0); val at10k = gainDb(s, 10000.0)
        assertEquals("1kHz는 다른 대역보다 약 6dB 커야 함", 6.0, at1k - at100, 0.7)
        assertEquals("멀리 떨어진 대역은 거의 그대로", 0.0, at10k - at100, 0.7)
    }

    @Test fun bassPreset_raisesLows_notHighs() {
        val p = AudioFx.BUILT_IN.getValue("저음 강화")
        val s = on(p.gains)
        assertTrue("50Hz가 4kHz보다 4dB 이상 커야 함", gainDb(s, 50.0) - gainDb(s, 4000.0) >= 4.0)
    }

    @Test fun trebleBoost_raisesHighs() {
        val s = on(AudioFx.BUILT_IN.getValue("고음 강화").gains)
        assertTrue(gainDb(s, 10000.0) - gainDb(s, 200.0) >= 4.0)
    }

    @Test fun bassShelf_boostsBelow100Hz() {
        val s = on(bass = 8f)
        assertTrue("40Hz +6dB 이상(상대)", gainDb(s, 40.0) - gainDb(s, 3000.0) >= 6.0)
    }

    @Test fun displayedCurve_matchesMeasuredSound() {
        val s = on(AudioFx.BUILT_IN.getValue("록").gains)
        val dsp = EqDsp(fs, 2).apply { configure(s) }
        for (f in listOf(62.0, 500.0, 4000.0)) {
            assertEquals("${f}Hz 화면 곡선과 실제 소리", dsp.responseDb(f), gainDb(s, f), 0.5)
        }
    }

    @Test fun maxBoost_neverClips() {
        val s = on(List(10) { 12f }, bass = 12f)
        val y = sine(80.0, amp = 0.99)
        EqDsp(fs, 2).apply { configure(s) }.process(y, y.size / 2)
        assertTrue("어떤 샘플도 1.0을 넘지 않음", y.all { abs(it) <= 1.0f })
    }

    @Test fun width0_isMono_width2_isWider() {
        val n = fs / 2
        fun stereo() = FloatArray(n * 2) { i -> if (i % 2 == 0) (0.3 * sin(2 * PI * 440 * (i / 2) / fs)).toFloat() else 0f }
        val mono = stereo(); EqDsp(fs, 2).apply { configure(on(width = 0f)) }.process(mono, n)
        for (i in 0 until n) assertEquals(mono[2 * i], mono[2 * i + 1], 1e-6f)
        val wide = stereo(); EqDsp(fs, 2).apply { configure(on(width = 2f)) }.process(wide, n)
        fun side(b: FloatArray) = (0 until n).sumOf { i -> ((b[2 * i] - b[2 * i + 1]) / 2.0).let { it * it } }
        val orig = stereo()
        assertTrue("공간감 200%는 좌우 차이가 커짐", side(wide) > side(orig) * 3.0)
    }

    @Test fun crossfeed_leaksLowsToOtherSide() {
        val n = fs / 2
        val b = FloatArray(n * 2) { i -> if (i % 2 == 0) (0.3 * sin(2 * PI * 100 * (i / 2) / fs)).toFloat() else 0f }
        EqDsp(fs, 2).apply { configure(EqSettings(enabled = true, crossfeed = true)) }.process(b, n)
        assertTrue("왼쪽 소리가 오른쪽에 약간 섞임", rms(b, ch = 1, skipSec = 0.1) > 0.02)
    }

    // ── ExoPlayer에 끼우는 처리기 ──
    private fun pcm16(x: FloatArray): ByteBuffer {
        val b = ByteBuffer.allocateDirect(x.size * 2).order(ByteOrder.nativeOrder())
        x.forEach { b.putShort((it * 32767).toInt().toShort()) }
        b.flip(); return b
    }

    private fun runProcessor(s: EqSettings, input: FloatArray): ByteBuffer {
        AudioFx.setForTest(s)
        val p = EqAudioProcessor()
        p.configure(AudioProcessor.AudioFormat(fs, 2, C.ENCODING_PCM_16BIT))
        p.flush()
        p.queueInput(pcm16(input))
        return p.output
    }

    @Test fun processor_off_passesThroughExactly() {
        val x = sine(440.0, sec = 0.1)
        val out = runProcessor(EqSettings(enabled = false), x)
        val expect = pcm16(x)
        assertEquals(expect.remaining(), out.remaining())
        while (expect.hasRemaining()) assertEquals(expect.get(), out.get())
    }

    @Test fun processor_on_changesSound() {
        val x = sine(60.0, sec = 0.5)
        val out = runProcessor(on(AudioFx.BUILT_IN.getValue("저음 강화").gains), x)
        val inp = pcm16(x)
        var differs = false
        while (inp.hasRemaining()) if (inp.get() != out.get()) differs = true
        assertTrue(differs)
    }

    @Test fun processor_rejectsUnsupportedFormat() {
        val p = EqAudioProcessor()
        var threw = false
        try { p.configure(AudioProcessor.AudioFormat(fs, 2, C.ENCODING_PCM_24BIT)) } catch (e: AudioProcessor.UnhandledAudioFormatException) { threw = true }
        assertTrue(threw)
        assertFalse(p.isActive)
    }
}
