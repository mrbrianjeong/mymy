package com.jedi.ytaudio

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.sqrt

/**
 * 실제 안드로이드(에뮬레이터)에서 구간 편집 저장을 끝까지 검증:
 * 실제 코덱으로 자르고·붙이고·인코딩한 결과 파일의 길이와 소리(페이드)를 확인하고,
 * 휴대폰 음악 폴더(MediaStore)에 저장돼 '저장됨' 목록에 들어가는지까지 본다.
 */
@RunWith(AndroidJUnit4::class)
class TrimmerDeviceTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun asset(name: String): Uri {
        val f = File(ctx.cacheDir, name)
        inst.context.assets.open(name).use { i -> f.outputStream().use { i.copyTo(it) } }
        return Uri.fromFile(f)
    }

    private fun export(uri: Uri, plan: TrimPlan): File {
        val out = File(ctx.cacheDir, "out_${System.nanoTime()}.m4a")
        val done = CountDownLatch(1)
        var error: String? = null
        inst.runOnMainSync {
            Trimmer.export(ctx, uri, plan, out, object : Trimmer.Callback {
                override fun onDone(out: File) = done.countDown()
                override fun onError(message: String) { error = message; done.countDown() }
            })
        }
        assertTrue("60초 안에 끝나야 함", done.await(60, TimeUnit.SECONDS))
        assertNull("저장 실패: $error", error)
        assertTrue(out.length() > 1000)
        return out
    }

    private fun durationMs(f: File): Long = MediaMetadataRetriever().run {
        setDataSource(f.absolutePath)
        val d = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
        release(); d
    }

    /** 결과 파일을 PCM으로 풀어 구간별 음량(RMS) */
    private fun rms(f: File, fromMs: Long, toMs: Long): Double {
        val ex = MediaExtractor(); ex.setDataSource(f.absolutePath)
        val ti = (0 until ex.trackCount).first { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)!!.startsWith("audio/") }
        ex.selectTrack(ti)
        val fmt = ex.getTrackFormat(ti)
        val codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME)!!)
        codec.configure(fmt, null, null, 0); codec.start()
        val info = MediaCodec.BufferInfo()
        var sum = 0.0; var n = 0L; var inDone = false
        while (true) {
            if (!inDone) {
                val ii = codec.dequeueInputBuffer(10_000)
                if (ii >= 0) {
                    val sz = ex.readSampleData(codec.getInputBuffer(ii)!!, 0)
                    if (sz < 0) { codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inDone = true }
                    else { codec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0); ex.advance() }
                }
            }
            val oi = codec.dequeueOutputBuffer(info, 10_000)
            if (oi >= 0) {
                val ms = info.presentationTimeUs / 1000
                if (info.size > 0 && ms in fromMs until toMs) {
                    val sb = codec.getOutputBuffer(oi)!!.asShortBuffer()
                    for (i in 0 until sb.limit()) { val v = sb.get(i) / 32768.0; sum += v * v; n++ }
                }
                codec.releaseOutputBuffer(oi, false)
                if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) break
            }
        }
        codec.stop(); codec.release(); ex.release()
        return if (n == 0L) 0.0 else sqrt(sum / n)
    }

    @Test fun keepSection_m4a_lengthIsSection() {
        val out = export(asset("tone_aac_frag.m4a"), TrimPlan.of(false, 2000, 5000, 10_000, 0, 0))
        assertEquals("2~5초만 남기면 3초", 3000.0, durationMs(out).toDouble(), 150.0)
    }

    @Test fun keepSection_webmOpus_lengthIsSection() {
        val out = export(asset("tone_opus.webm"), TrimPlan.of(false, 1000, 4000, 10_000, 0, 0))
        assertEquals("webm(Opus) 원본도 m4a로 3초", 3000.0, durationMs(out).toDouble(), 150.0)
    }

    @Test fun cutSection_joinsRest() {
        val out = export(asset("tone_aac_frag.m4a"), TrimPlan.of(true, 3000, 6000, 10_000, 0, 0))
        assertEquals("3~6초를 지우면 7초", 7000.0, durationMs(out).toDouble(), 200.0)
    }

    @Test fun fadeOut_makesEndQuiet() {
        val out = export(asset("tone_aac_frag.m4a"), TrimPlan.of(false, 0, 6000, 10_000, 0, 2000))
        val mid = rms(out, 1000, 2000)
        val end = rms(out, 5800, 5950)
        assertTrue("가운데는 소리가 있어야 함: $mid", mid > 0.01) // 테스트 음은 ffmpeg 기본 크기(1/8)×0.5
        assertTrue("끝은 거의 안 들려야 함: 끝 $end / 가운데 $mid", end < mid * 0.2)
    }

    @Test fun fadeIn_makesStartQuiet() {
        val out = export(asset("tone_aac_frag.m4a"), TrimPlan.of(false, 0, 5000, 10_000, 1000, 0))
        assertTrue(rms(out, 0, 100) < rms(out, 2000, 3000) * 0.3)
    }

    /** 저장 → 음악 폴더(MediaStore) 기록 → '저장됨' 목록 → 재생용 파일 확인 → 정리 */
    @Test fun fullFlow_savedToMusicFolder_andListed() {
        val out = export(asset("tone_aac_frag.m4a"), TrimPlan.of(false, 2000, 5000, 10_000, 0, 1000))
        val orig = Track("tst00000001", "테스트 곡", "테스트 채널", 10)
        val before = Downloads.saved.keys.toSet()
        Downloads.addEdited(orig, "테스트 곡 [0:02~0:05]", out, 3000)
        var key: String? = null
        repeat(100) { if (key == null) { Thread.sleep(100); inst.waitForIdleSync(); key = (Downloads.saved.keys - before).firstOrNull() } }
        assertNotNull("'저장됨' 목록에 들어가야 함", key)
        val saved = Downloads.saved.getValue(key!!)
        assertEquals("테스트 곡 [0:02~0:05]", saved.track.title)
        assertTrue("편집본 id 형식", saved.track.id.startsWith("tst00000001~"))
        val local = Downloads.localUri(key!!)
        assertNotNull("재생할 파일이 있어야 함", local)
        // 휴대폰 음악 폴더에 실제로 기록됐는지
        ctx.contentResolver.query(local!!, arrayOf(MediaStore.MediaColumns.RELATIVE_PATH, MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)!!.use {
            assertTrue(it.moveToFirst())
            assertEquals("Music/MyMy/", it.getString(0))
            assertTrue("파일 이름에 id 꼬리표", it.getString(1).contains("[tst00000001~"))
        }
        Downloads.delete(key!!)
        assertNull("삭제 후 목록에서 빠짐", Downloads.saved[key!!])
    }
}
