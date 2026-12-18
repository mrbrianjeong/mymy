package com.jedi.ytaudio

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.transformer.Composition
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.Transformer
import java.io.File
import java.nio.ByteBuffer

/** 잘라 붙일 구간 계획(순수 계산 → 단위 테스트 가능) */
data class TrimPlan(val parts: List<Part>, val resultMs: Long) {
    /** fadeInMs/fadeOutMs: 이 조각의 앞/뒤에 줄 페이드 */
    data class Part(val startMs: Long, val endMs: Long, val fadeInMs: Long, val fadeOutMs: Long)

    companion object {
        /** 잘라낸 경계(이어붙이는 곳)는 50ms 짧게 페이드해 '툭' 소리 방지 */
        const val JOIN_FADE_MS = 50L

        /**
         * keep: [start,end]만 남김 / cut: [start,end]를 지우고 앞뒤를 이어붙임.
         * 남는 조각이 300ms 미만이면 버린다.
         */
        fun of(cut: Boolean, startMs: Long, endMs: Long, durationMs: Long, fadeInMs: Long, fadeOutMs: Long): TrimPlan {
            val s = startMs.coerceIn(0, durationMs); val e = endMs.coerceIn(s, durationMs)
            val raw = if (!cut) listOf(s to e)
            else listOfNotNull((0L to s).takeIf { s >= 300 }, (e to durationMs).takeIf { durationMs - e >= 300 })
            val parts = raw.mapIndexed { i, (a, b) ->
                val first = i == 0; val last = i == raw.lastIndex
                val len = b - a
                Part(a, b,
                    fadeInMs = (if (first) fadeInMs else JOIN_FADE_MS).coerceAtMost(len / 2),
                    fadeOutMs = (if (last) fadeOutMs else JOIN_FADE_MS).coerceAtMost(len / 2))
            }
            return TrimPlan(parts, parts.sumOf { it.endMs - it.startMs })
        }
    }
}

/** 조각 앞뒤로 소리를 서서히 키우고/줄이는 처리기(선형 램프) */
@UnstableApi
class FadeAudioProcessor(private val fadeInMs: Long, private val fadeOutMs: Long, private val lengthMs: Long) : BaseAudioProcessor() {
    private var sampleRate = 44100
    private var channels = 2
    private var encoding = C.ENCODING_PCM_16BIT
    private var frame = 0L

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT && inputAudioFormat.encoding != C.ENCODING_PCM_FLOAT) {
            throw AudioProcessor.UnhandledAudioFormatException(inputAudioFormat)
        }
        sampleRate = inputAudioFormat.sampleRate; channels = inputAudioFormat.channelCount; encoding = inputAudioFormat.encoding
        return inputAudioFormat
    }

    override fun isActive(): Boolean = super.isActive() && (fadeInMs > 0 || fadeOutMs > 0)

    /** 프레임 위치의 음량 배율(0..1) */
    fun gainAt(f: Long): Float {
        val ms = f * 1000.0 / sampleRate
        var g = 1.0
        if (fadeInMs > 0 && ms < fadeInMs) g = minOf(g, ms / fadeInMs)
        if (fadeOutMs > 0 && ms > lengthMs - fadeOutMs) g = minOf(g, ((lengthMs - ms) / fadeOutMs).coerceAtLeast(0.0))
        return g.toFloat()
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val bytes = inputBuffer.remaining()
        if (bytes == 0) return
        val out = replaceOutputBuffer(bytes)
        val bps = if (encoding == C.ENCODING_PCM_16BIT) 2 else 4
        val frames = bytes / (bps * channels)
        for (i in 0 until frames) {
            val g = gainAt(frame++)
            for (c in 0 until channels) {
                if (encoding == C.ENCODING_PCM_16BIT) out.putShort((inputBuffer.getShort() * g).toInt().toShort())
                else out.putFloat(inputBuffer.getFloat() * g)
            }
        }
        out.flip()
    }

    override fun onFlush() { frame = 0 }
}

/** 구간 편집 결과를 m4a(AAC)로 저장 */
@OptIn(UnstableApi::class)
object Trimmer {
    interface Callback {
        fun onDone(out: File)
        fun onError(message: String)
    }

    /** 반드시 메인(Looper) 스레드에서 호출. 진행률은 반환된 Transformer.getProgress로 확인 */
    fun export(ctx: Context, uri: Uri, plan: TrimPlan, out: File, cb: Callback): Transformer {
        require(plan.parts.isNotEmpty()) { "남는 구간이 없습니다" }
        val items = plan.parts.map { p ->
            val clipped = MediaItem.Builder().setUri(uri).setClippingConfiguration(
                MediaItem.ClippingConfiguration.Builder().setStartPositionMs(p.startMs).setEndPositionMs(p.endMs).build()
            ).build()
            val fade = FadeAudioProcessor(p.fadeInMs, p.fadeOutMs, p.endMs - p.startMs)
            EditedMediaItem.Builder(clipped).setRemoveVideo(true)
                .setEffects(Effects(listOf<AudioProcessor>(fade), emptyList()))
                .build()
        }
        val t = Transformer.Builder(ctx)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) = cb.onDone(out)
                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    out.delete(); cb.onError(exportException.message ?: "알 수 없는 오류")
                }
            })
            .build()
        t.start(Composition.Builder(EditedMediaItemSequence(items)).build(), out.absolutePath)
        return t
    }
}
