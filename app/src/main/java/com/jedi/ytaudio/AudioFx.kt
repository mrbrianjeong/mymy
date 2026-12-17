package com.jedi.ytaudio

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/*
 * 음향 효과(이퀄라이저·저음 강화·공간감·크로스피드).
 * 필터 계수: Robert Bristow-Johnson "Audio EQ Cookbook"(W3C Note로 공개된 공식) — 피킹/로우셸프 바이쿼드.
 * 기기마다 다른 시스템 이퀄라이저 대신 앱 안에서 직접 처리하므로 어느 폰에서나 같은 소리가 난다.
 */

/** 음향 설정 */
data class EqSettings(
    val enabled: Boolean = false,
    val preset: String = "플랫",
    val gains: List<Float> = List(AudioFx.BANDS.size) { 0f },   // 밴드별 dB (-12..+12)
    val preamp: Float = 0f,       // dB (-12..+6)
    val bass: Float = 0f,         // 저음 강화 dB (0..+12), 100Hz 로우셸프
    val width: Float = 1f,        // 스테레오 폭(공간감) 0..2, 1=원음
    val crossfeed: Boolean = false, // 이어폰 크로스피드(좌우 분리감 완화)
)

data class Preset(val gains: List<Float>, val width: Float = 1f, val bass: Float = 0f)

object AudioFx {
    val BANDS = floatArrayOf(31f, 62f, 125f, 250f, 500f, 1000f, 2000f, 4000f, 8000f, 16000f)
    const val CUSTOM = "사용자 설정"

    val BUILT_IN: LinkedHashMap<String, Preset> = linkedMapOf(
        "플랫" to Preset(listOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f)),
        "저음 강화" to Preset(listOf(6f, 5f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f)),
        "보컬" to Preset(listOf(-2f, -2f, -1f, 1f, 3f, 4f, 3f, 1f, 0f, -1f)),
        "팝" to Preset(listOf(-1f, 1f, 3f, 4f, 3f, 0f, -1f, -1f, 1f, 2f)),
        "록" to Preset(listOf(5f, 4f, 2f, -1f, -2f, -1f, 2f, 3f, 4f, 4f)),
        "재즈" to Preset(listOf(3f, 2f, 1f, 2f, -1f, -1f, 0f, 1f, 2f, 3f)),
        "클래식" to Preset(listOf(4f, 3f, 2f, 1f, -1f, -1f, 0f, 2f, 3f, 4f)),
        "어쿠스틱" to Preset(listOf(3f, 3f, 2f, 1f, 1f, 1f, 2f, 2f, 2f, 1f)),
        "댄스·EDM" to Preset(listOf(6f, 5f, 2f, 0f, -1f, 1f, 2f, 3f, 4f, 4f)),
        "힙합" to Preset(listOf(5f, 4f, 1f, 2f, -1f, -1f, 1f, 0f, 2f, 3f)),
        "고음 강화" to Preset(listOf(0f, 0f, 0f, 0f, 0f, 1f, 2f, 4f, 5f, 6f)),
        "작은 소리 크게" to Preset(listOf(4f, 3f, 1f, 0f, -1f, 0f, 1f, 2f, 3f, 3f)),
        "서라운드" to Preset(listOf(2f, 1f, 0f, 0f, -1f, 0f, 1f, 2f, 3f, 3f), width = 1.6f),
        "콘서트홀" to Preset(listOf(3f, 2f, 1f, 0f, 0f, 0f, 1f, 2f, 2f, 2f), width = 1.4f, bass = 2f),
    )

    /** 재생 스레드가 읽는 현재 설정(원자적으로 교체) */
    @Volatile var current: EqSettings = EqSettings()
        private set
    /** 화면 표시용 */
    var state by mutableStateOf(EqSettings())
        private set
    var userPresets by mutableStateOf<Map<String, Preset>>(emptyMap())
        private set
    /** 시스템 음향 효과 화면(돌비 애트모스 등)에 넘길 오디오 세션 */
    @Volatile var audioSessionId: Int = C.AUDIO_SESSION_ID_UNSET

    private var ctx: Context? = null
    private val prefs get() = ctx?.getSharedPreferences("ytaudio_fx", Context.MODE_PRIVATE)

    fun init(c: Context) {
        ctx = c.applicationContext
        val p = prefs ?: return
        runCatching { p.getString("settings", null)?.let { set(fromJson(JSONObject(it)), save = false) } }
        runCatching {
            val o = JSONObject(p.getString("userPresets", "{}")!!)
            userPresets = o.keys().asSequence().associateWith { k -> presetFromJson(o.getJSONObject(k)) }
        }
    }

    fun set(s: EqSettings, save: Boolean = true) {
        val fixed = s.copy(
            gains = List(BANDS.size) { i -> (s.gains.getOrNull(i) ?: 0f).coerceIn(-12f, 12f) },
            preamp = s.preamp.coerceIn(-12f, 6f), bass = s.bass.coerceIn(0f, 12f), width = s.width.coerceIn(0f, 2f),
        )
        current = fixed
        state = fixed
        if (save) prefs?.edit()?.putString("settings", toJson(fixed).toString())?.apply()
    }

    fun allPresets(): Map<String, Preset> = LinkedHashMap(BUILT_IN).apply { putAll(userPresets) }

    fun applyPreset(name: String) {
        val p = allPresets()[name] ?: return
        set(state.copy(preset = name, gains = p.gains, width = p.width, bass = p.bass, enabled = true))
    }

    /** 슬라이더를 직접 움직이면 '사용자 설정'이 된다 */
    fun edit(change: (EqSettings) -> EqSettings) = set(change(state).copy(preset = CUSTOM, enabled = true))

    fun saveUserPreset(name: String) {
        val n = name.trim()
        if (n.isEmpty() || n in BUILT_IN || n == CUSTOM) return
        userPresets = userPresets + (n to Preset(state.gains, state.width, state.bass))
        persistUserPresets()
        set(state.copy(preset = n))
    }

    fun deleteUserPreset(name: String) {
        userPresets = userPresets - name
        persistUserPresets()
        if (state.preset == name) set(state.copy(preset = CUSTOM))
    }

    private fun persistUserPresets() {
        val o = JSONObject()
        userPresets.forEach { (k, v) -> o.put(k, presetToJson(v)) }
        prefs?.edit()?.putString("userPresets", o.toString())?.apply()
    }

    private fun toJson(s: EqSettings) = JSONObject().put("enabled", s.enabled).put("preset", s.preset)
        .put("gains", JSONArray(s.gains.map { it.toDouble() })).put("preamp", s.preamp.toDouble())
        .put("bass", s.bass.toDouble()).put("width", s.width.toDouble()).put("crossfeed", s.crossfeed)

    private fun fromJson(o: JSONObject): EqSettings {
        val g = o.getJSONArray("gains")
        return EqSettings(o.optBoolean("enabled"), o.optString("preset", "플랫"),
            List(g.length()) { g.getDouble(it).toFloat() }, o.optDouble("preamp", 0.0).toFloat(),
            o.optDouble("bass", 0.0).toFloat(), o.optDouble("width", 1.0).toFloat(), o.optBoolean("crossfeed"))
    }

    private fun presetToJson(p: Preset) = JSONObject().put("gains", JSONArray(p.gains.map { it.toDouble() }))
        .put("width", p.width.toDouble()).put("bass", p.bass.toDouble())

    private fun presetFromJson(o: JSONObject): Preset {
        val g = o.getJSONArray("gains")
        return Preset(List(g.length()) { g.getDouble(it).toFloat() }, o.optDouble("width", 1.0).toFloat(), o.optDouble("bass", 0.0).toFloat())
    }

    /** 테스트용: 저장 없이 설정 */
    internal fun setForTest(s: EqSettings) { current = s; state = s }
}

/** RBJ 쿡북 바이쿼드 필터(채널별 상태) */
class Biquad(channels: Int) {
    private var b0 = 1.0; private var b1 = 0.0; private var b2 = 0.0; private var a1 = 0.0; private var a2 = 0.0
    private val x1 = DoubleArray(channels); private val x2 = DoubleArray(channels)
    private val y1 = DoubleArray(channels); private val y2 = DoubleArray(channels)
    var bypass = true; private set

    fun peaking(fs: Int, f0: Double, q: Double, dB: Double) {
        if (abs(dB) < 0.01 || f0 >= fs / 2.0) { bypass = true; return }
        val a = 10.0.pow(dB / 40)
        val w0 = 2 * PI * f0 / fs
        val alpha = sin(w0) / (2 * q)
        val c = cos(w0)
        norm(1 + alpha * a, -2 * c, 1 - alpha * a, 1 + alpha / a, -2 * c, 1 - alpha / a)
    }

    fun lowShelf(fs: Int, f0: Double, dB: Double, s: Double = 1.0) {
        if (abs(dB) < 0.01) { bypass = true; return }
        val a = 10.0.pow(dB / 40)
        val w0 = 2 * PI * f0 / fs
        val c = cos(w0)
        val alpha = sin(w0) / 2 * sqrt((a + 1 / a) * (1 / s - 1) + 2)
        val sa = 2 * sqrt(a) * alpha
        norm(a * ((a + 1) - (a - 1) * c + sa), 2 * a * ((a - 1) - (a + 1) * c), a * ((a + 1) - (a - 1) * c - sa),
            (a + 1) + (a - 1) * c + sa, -2 * ((a - 1) + (a + 1) * c), (a + 1) + (a - 1) * c - sa)
    }

    private fun norm(nb0: Double, nb1: Double, nb2: Double, na0: Double, na1: Double, na2: Double) {
        b0 = nb0 / na0; b1 = nb1 / na0; b2 = nb2 / na0; a1 = na1 / na0; a2 = na2 / na0; bypass = false
    }

    fun process(x: Double, ch: Int): Double {
        if (bypass) return x
        val y = b0 * x + b1 * x1[ch] + b2 * x2[ch] - a1 * y1[ch] - a2 * y2[ch]
        x2[ch] = x1[ch]; x1[ch] = x; y2[ch] = y1[ch]; y1[ch] = y
        return y
    }

    /** 주파수 f에서의 크기 응답(dB) — 화면의 곡선 표시와 테스트에 사용 */
    fun responseDb(fs: Int, f: Double): Double {
        if (bypass) return 0.0
        val w = 2 * PI * f / fs
        val cr = cos(w); val ci = -sin(w); val c2r = cos(2 * w); val c2i = -sin(2 * w)
        val nr = b0 + b1 * cr + b2 * c2r; val ni = b1 * ci + b2 * c2i
        val dr = 1 + a1 * cr + a2 * c2r; val di = a1 * ci + a2 * c2i
        return 10 * log10((nr * nr + ni * ni) / (dr * dr + di * di))
    }

    fun reset() { x1.fill(0.0); x2.fill(0.0); y1.fill(0.0); y2.fill(0.0) }
}

/** 실제 신호 처리(안드로이드 API 없이 동작 → 단위 테스트 가능) */
class EqDsp(val sampleRate: Int, val channels: Int) {
    private val bands = Array(AudioFx.BANDS.size) { Biquad(channels) }
    private val shelf = Biquad(channels)
    private var gain = 1.0
    private var width = 1.0
    private var crossfeed = false
    private var cfL = 0.0; private var cfR = 0.0
    private val cfAlpha = 1 - kotlin.math.exp(-2 * PI * 700.0 / sampleRate) // 700Hz 저역통과
    private var applied: EqSettings? = null

    fun configure(s: EqSettings) {
        if (s == applied) return
        applied = s
        AudioFx.BANDS.forEachIndexed { i, f -> bands[i].peaking(sampleRate, f.toDouble(), 1.41, s.gains[i].toDouble()) }
        shelf.lowShelf(sampleRate, 100.0, s.bass.toDouble())
        // 자동 여유(headroom): 가장 크게 올린 만큼의 절반을 미리 낮추고, 나머지는 소프트 리미터가 받는다
        val maxBoost = max(0f, (s.gains.maxOrNull() ?: 0f) + s.bass)
        gain = 10.0.pow((s.preamp - maxBoost * 0.5) / 20)
        width = s.width.toDouble()
        crossfeed = s.crossfeed && channels == 2
    }

    /** 여유(headroom) 감쇠를 뺀 곡선 모양(dB) — 화면 표시용 */
    fun shapeDb(f: Double): Double = bands.sumOf { it.responseDb(sampleRate, f) } + shelf.responseDb(sampleRate, f)

    /** 현재 설정의 전체 주파수 응답(dB) */
    fun responseDb(f: Double): Double =
        bands.sumOf { it.responseDb(sampleRate, f) } + shelf.responseDb(sampleRate, f) + 20 * log10(gain)

    /** interleaved float 샘플(-1..1)을 제자리에서 처리 */
    fun process(buf: FloatArray, frames: Int) {
        var i = 0
        for (n in 0 until frames) {
            for (ch in 0 until channels) {
                var x = buf[i + ch].toDouble()
                for (b in bands) x = b.process(x, ch)
                x = shelf.process(x, ch) * gain
                buf[i + ch] = x.toFloat()
            }
            if (channels == 2) {
                var l = buf[i].toDouble(); var r = buf[i + 1].toDouble()
                if (width != 1.0) { // 미드/사이드로 공간감 조절
                    val m = (l + r) / 2; val s = (l - r) / 2 * width
                    l = m + s; r = m - s
                }
                if (crossfeed) { // 반대쪽 저음을 약간 섞어 이어폰 피로감 완화
                    cfL += cfAlpha * (l - cfL); cfR += cfAlpha * (r - cfR)
                    val k = 0.3
                    val nl = (l + k * cfR) / (1 + k); val nr = (r + k * cfL) / (1 + k)
                    l = nl; r = nr
                }
                buf[i] = l.toFloat(); buf[i + 1] = r.toFloat()
            }
            for (ch in 0 until channels) buf[i + ch] = softClip(buf[i + ch])
            i += channels
        }
    }

    fun reset() { bands.forEach { it.reset() }; shelf.reset(); cfL = 0.0; cfR = 0.0 }

    companion object {
        /** 0.9를 넘는 부분만 부드럽게 눌러 찢어지는 소리(클리핑) 방지 */
        fun softClip(v: Float): Float {
            val a = abs(v)
            if (a <= 0.9f) return v
            val y = 0.9f + 0.1f * tanh((a - 0.9f) / 0.1f)
            return if (v < 0) -y else y
        }
    }
}

/** ExoPlayer 오디오 출력 직전에 들어가는 처리기 */
@UnstableApi
class EqAudioProcessor : BaseAudioProcessor() {
    private var dsp: EqDsp? = null
    private var encoding = C.ENCODING_PCM_16BIT
    private var scratch = FloatArray(0)

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        encoding = inputAudioFormat.encoding
        dsp = EqDsp(inputAudioFormat.sampleRate, inputAudioFormat.channelCount)
        return inputAudioFormat
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        val out = replaceOutputBuffer(bytes)
        val s = AudioFx.current
        val d = dsp
        if (!s.enabled || d == null) { out.put(inputBuffer); out.flip(); return }
        d.configure(s)
        val n = if (encoding == C.ENCODING_PCM_16BIT) bytes / 2 else bytes / 4
        if (scratch.size < n) scratch = FloatArray(n)
        if (encoding == C.ENCODING_PCM_16BIT) {
            for (k in 0 until n) scratch[k] = inputBuffer.getShort() / 32768f
        } else {
            for (k in 0 until n) scratch[k] = inputBuffer.getFloat()
        }
        d.process(scratch, n / d.channels)
        if (encoding == C.ENCODING_PCM_16BIT) {
            for (k in 0 until n) out.putShort((scratch[k] * 32767f).coerceIn(-32768f, 32767f).toInt().toShort())
        } else {
            for (k in 0 until n) out.putFloat(scratch[k])
        }
        out.flip()
    }

    override fun onFlush() { dsp?.reset() }
    override fun onReset() { dsp = null }
}
