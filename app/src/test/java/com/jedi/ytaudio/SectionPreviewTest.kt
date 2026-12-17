package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.CapturingRenderersFactory
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 구간 편집 미리듣기 테스트: 실제 ExoPlayer로 10초짜리 테스트 음원을 재생한다.
 * 유튜브에서 받는 두 형식(m4a/AAC fragmented MP4, webm/Opus)으로 모두 확인한다.
 */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class SectionPreviewTest {
    @get:Rule
    val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.forAllSupportedMimeTypes()

    private val files = listOf("tone_aac_frag.m4a", "tone_opus.webm")
    private var player: ExoPlayer? = null

    private fun load(name: String): ExoPlayer {
        player?.release()
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val url = javaClass.classLoader!!.getResource(name) ?: error("missing $name")
        val p = TestExoPlayerBuilder(ctx).setRenderersFactory(CapturingRenderersFactory(ctx)).build()
        p.setMediaItem(MediaItem.fromUri(Uri.parse(url.toString())))
        p.prepare()
        TestPlayerRunHelper.run(p).untilState(Player.STATE_READY)
        assertTrue("$name: 곡 길이를 알아야 함(유튜브 m4a는 sidx 포함)", p.duration in 9900..10100)
        player = p
        return p
    }

    @After
    fun tearDown() { player?.release() }

    /** '선택 구간 듣기': 2초~5초만 재생하고 5초에서 멈춰야 한다 */
    @Test
    fun keepMode_playsOnlySection_thenStops() {
        for (f in files) {
            val p = load(f)
            val preview = SectionPreview(p)
            var finished = false
            preview.onFinished = { finished = true }

            preview.start(2000, 5000, cut = false)
            assertTrue("$f: 시작 위치", p.currentPosition in 1990..2100)
            TestPlayerRunHelper.run(p).untilPlayWhenReadyIs(false)

            assertTrue("$f: 구간 끝(5초)에서 멈춰야 함, 실제 ${p.currentPosition}ms", p.currentPosition in 4950..5300)
            assertFalse("$f: 일시정지 상태여야 함", p.playWhenReady)
            assertTrue("$f: 완료 콜백", finished)
            assertFalse("$f: 미리듣기 종료", preview.active)
            preview.release()
        }
    }

    /** '결과 듣기'(잘라내기): 4초 지점에서 7초로 건너뛰고 끝까지 재생 */
    @Test
    fun cutMode_skipsSection_andPlaysToEnd() {
        for (f in files) {
            val p = load(f)
            val preview = SectionPreview(p)
            val jumps = mutableListOf<Pair<Long, Long>>()
            p.addListener(object : Player.Listener {
                override fun onPositionDiscontinuity(old: Player.PositionInfo, new: Player.PositionInfo, reason: Int) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) jumps += old.positionMs to new.positionMs
                }
            })

            preview.start(4000, 7000, cut = true, leadInMs = 2000)
            TestPlayerRunHelper.run(p).untilState(Player.STATE_ENDED)

            val skip = jumps.firstOrNull { it.first >= 3000 } ?: error("$f: 건너뛰기가 일어나지 않음 $jumps")
            assertTrue("$f: 4초에서 건너뛰어야 함, 실제 ${skip.first}ms", skip.first in 3950..4300)
            assertEquals("$f: 7초로 건너뛰어야 함", 7000L, skip.second)
            assertFalse("$f: 끝나면 미리듣기 종료", preview.active)
            preview.release()
        }
    }

    /** 미리듣기를 취소하면 구간 끝에서 멈추지 않고 계속 재생 */
    @Test
    fun cancel_removesStop() {
        val p = load(files[0])
        val preview = SectionPreview(p)
        preview.start(1000, 3000, cut = false)
        preview.cancel()
        TestPlayerRunHelper.run(p).untilState(Player.STATE_ENDED)
        assertTrue("취소 후에는 끝까지 재생", p.playWhenReady)
        preview.release()
    }

    /** 구간 끝이 곡 끝과 같으면 곡 끝까지 재생하고 미리듣기가 종료된다 */
    @Test
    fun keepMode_untilSongEnd_finishes() {
        for (f in files) {
        val p = load(f)
        val preview = SectionPreview(p)
        var finished = false
        preview.onFinished = { finished = true }
        preview.start(8000, p.duration, cut = false)
        TestPlayerRunHelper.run(p).untilState(Player.STATE_ENDED)
        TestPlayerRunHelper.run(p).untilPendingCommandsAreFullyHandled()
        assertTrue("$f: 곡 끝에서 완료 콜백", finished)
        preview.release()
        }
    }

    /** 잘못된 구간(끝 ≤ 시작)이면 바로 멈추지 않고 재생한다 */
    @Test
    fun invalidRange_doesNotStopImmediately() {
        val p = load(files[0])
        val preview = SectionPreview(p)
        preview.start(3000, 3000, cut = false)
        TestPlayerRunHelper.play(p).untilPosition(0, 5000)
        assertTrue("계속 재생 중이어야 함", p.playWhenReady)
        preview.release()
    }
}
