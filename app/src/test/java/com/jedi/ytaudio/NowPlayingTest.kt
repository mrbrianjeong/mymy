package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.test.utils.CapturingRenderersFactory
import androidx.media3.test.utils.TestExoPlayerBuilder
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.media3.test.utils.robolectric.TestPlayerRunHelper
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 전체 재생 화면 검증 — 실제 ExoPlayer(60초 테스트 음원 2곡)를 붙여 버튼을 눌러 본다.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w384dp-h832dp-xxhdpi")
class NowPlayingTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.forAllSupportedMimeTypes()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val out = "build/screenshots"
    private lateinit var player: ExoPlayer
    private lateinit var st: AppState
    private val songs = listOf(
        Track("np000000001", "밤편지 (Cover)", "노래하는 J", 60),
        Track("np000000002", "Hype Boy piano cover", "Piano Lab", 60),
    )

    @Before fun setUp() {
        Store.init(ctx); Storage.init(ctx); AudioFx.init(ctx); AudioLang.init(ctx); Skins.init(ctx)
        Skins.select(Skins.ALL.first())
        Downloads.saved.clear(); LyricsRepo.states.clear(); SleepTimer.cancel()
        File(out).mkdirs()
        val f = File(ctx.cacheDir, "tone60.m4a")
        javaClass.classLoader!!.getResourceAsStream("tone60.m4a")!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        player = TestExoPlayerBuilder(ctx).setRenderersFactory(CapturingRenderersFactory(ctx)).build()
        player.setMediaItems(songs.map { it.toMediaItem().buildUpon().setUri(Uri.fromFile(f)).build() })
        player.prepare()
        TestPlayerRunHelper.run(player).untilState(androidx.media3.common.Player.STATE_READY)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
            st = remember { AppState(scope, snack) }
            MyMyTheme { AppScreen(st, snack) }
        }
        settle()
        compose.runOnIdle { st.attach(player) }
        settle()
    }

    @After fun tearDown() {
        player.release(); SleepTimer.cancel(); SleepTimer.pauseHook = null
        SleepTimer.clock = { android.os.SystemClock.elapsedRealtime() }
    }

    private fun settle(ms: Long = 600) {
        var t = 0L
        while (t < ms) { compose.mainClock.advanceTimeBy(100); shadowOf(Looper.getMainLooper()).idle(); t += 100 }
    }
    private fun SemanticsNodeInteraction.tapMenuItem() = performSemanticsAction(SemanticsActions.OnClick)
    private fun open() { compose.onNodeWithTag("miniPlayer").performClick(); settle() }

    @Test fun miniPlayer_tap_opensFullScreen_withAlbumArt() {
        open()
        compose.onNodeWithTag("nowPlaying").assertExists()
        compose.onNodeWithTag("albumArt").assertExists()
        compose.onNodeWithTag("npTitle").assertTextEquals("밤편지 (Cover)")
        captureScreenRoboImage("$out/70_now_playing_album.png")
        compose.onNodeWithContentDescription("닫기").performClick(); settle()
        assertFalse(st.showNowPlaying)
    }

    @Test fun skip10_forward_and_back() {
        open()
        compose.runOnIdle { player.seekTo(5000); st.sync() }
        compose.onNodeWithContentDescription("10초 앞으로").performClick(); settle()
        assertEquals(15_000.0, player.currentPosition.toDouble(), 300.0)
        compose.onNodeWithContentDescription("10초 뒤로").performClick(); settle()
        compose.onNodeWithContentDescription("10초 뒤로").performClick(); settle()
        assertEquals("0초 아래로는 안 감", 0.0, player.currentPosition.toDouble(), 300.0)
    }

    @Test fun holdNext_fastForwards_tapNext_skipsSong() {
        open()
        compose.runOnIdle { player.seekTo(2000) }
        val btn = compose.onNodeWithTag("hold_다음 곡")
        btn.performTouchInput { down(center) }
        settle(1500)                                   // 1.5초 동안 누르고 있기
        btn.performTouchInput { up() }
        settle()
        assertEquals("같은 곡에 머무름", 0, player.currentMediaItemIndex)
        assertTrue("빨리 감기로 10초 이상 앞으로: ${player.currentPosition}", player.currentPosition >= 12_000)

        compose.onNodeWithTag("hold_다음 곡").performClick(); settle()
        assertEquals("짧게 누르면 다음 곡", 1, player.currentMediaItemIndex)
    }

    @Test fun holdPrev_rewinds() {
        open()
        compose.runOnIdle { player.seekTo(30_000) }
        val btn = compose.onNodeWithTag("hold_이전 곡")
        btn.performTouchInput { down(center) }; settle(1500); btn.performTouchInput { up() }; settle()
        assertEquals(0, player.currentMediaItemIndex)
        assertTrue("되감기: ${player.currentPosition}", player.currentPosition <= 20_000)
    }

    @Test fun speed_changesPlayback() {
        open()
        compose.onNodeWithTag("speedChip").performClick(); settle()
        captureScreenRoboImage("$out/71_now_playing_speed.png")
        compose.onNodeWithTag("speed_1.5").tapMenuItem(); settle()
        assertEquals(1.5f, player.playbackParameters.speed, 0.001f)
        assertEquals(1.5f, st.speed, 0.001f)
    }

    @Test fun sleepTimer_minutes_and_endOfTrack() {
        var scheduled = -1L
        SleepTimer.schedule = { scheduled = it }   // 실제 15분을 기다리지 않고 예약 내용만 확인
        SleepTimer.unschedule = {}
        SleepTimer.clock = { 1_000_000L }   // 테스트 중 시계가 흘러가도 남은 시간 표시는 고정
        open()
        compose.onNodeWithTag("sleepChip").performClick(); settle()
        compose.onNodeWithTag("sleep_15").assertExists()
        compose.onNodeWithTag("sleep_15").tapMenuItem(); settle()
        assertTrue("타이머 설정됨: endAt=${SleepTimer.endAt} active=${SleepTimer.active} clock=${SleepTimer.clock()}", SleepTimer.endAt > 0)
        assertEquals("15분 뒤로 예약", 15 * 60_000L, scheduled)
        assertTrue("남은 시간 표시: ${SleepTimer.label()}", SleepTimer.label().startsWith("14:") || SleepTimer.label() == "15:00")
        var timedPause = false
        SleepTimer.pauseHook = { timedPause = true }
        SleepTimer.trigger()
        assertTrue("시간이 되면 멈춤", timedPause)
        assertFalse(SleepTimer.active)
        compose.onNodeWithTag("sleepChip").performClick(); settle()
        compose.onNodeWithTag("sleep_eot").tapMenuItem(); settle()
        assertTrue(SleepTimer.endOfTrack)
        var paused = false
        SleepTimer.pauseHook = { paused = true }
        SleepTimer.onTrackEnded()
        assertTrue("곡이 끝나면 멈춤", paused)
        assertFalse(SleepTimer.active)
    }

    @Test fun swipeAlbum_goesToNextSong() {
        open()
        compose.onNodeWithTag("albumArt").performTouchInput { swipeLeft() }; settle()
        assertEquals(1, player.currentMediaItemIndex)
    }

    @Test fun lyrics_followPlayback_and_tapToSeek() {
        val lines = (0 until 12).map { LyricLine(it * 5000L, "가사 ${it + 1}번째 줄") }
        LyricsRepo.states[songs[0].id] = LyricsRepo.State.Ready(Lyrics(lines, synced = true, source = "테스트 가사"))
        open()
        compose.onNodeWithTag("np_tab_1").performClick(); settle()
        compose.runOnIdle { player.seekTo(12_000); st.position = 12_000 }
        settle(1200)
        compose.onNodeWithTag("lyric_current", useUnmergedTree = true).assertTextEquals("가사 3번째 줄")
        captureScreenRoboImage("$out/72_now_playing_lyrics.png")

        compose.runOnIdle { player.seekTo(41_000); st.position = 41_000 }
        settle(1500)
        // 자동으로 내려가 9번째 줄이 보이고 강조됨
        compose.onNodeWithTag("lyric_current", useUnmergedTree = true).assertTextEquals("가사 9번째 줄")

        compose.onNodeWithTag("lyric_9", useUnmergedTree = true).performClick(); settle()
        assertEquals("가사 줄을 누르면 그 위치로", 45_000.0, player.currentPosition.toDouble(), 300.0)
    }

    /** 싱크 조절: 느리게/빠르게 버튼, 줄 길게 눌러 맞추기, 숫자 눌러 원래대로, 출처 바꾸기 */
    @Test fun lyrics_syncAdjust_and_sourceSwitch() {
        val lines = (0 until 12).map { LyricLine(it * 5000L, "가사 ${it + 1}번째 줄") }
        val a = Lyrics(lines, synced = true, source = "유튜브 자동 자막")
        val b = Lyrics(lines.map { it.copy(text = "원곡 " + it.text) }, synced = true, source = "LRCLIB", note = "원곡 시간 — 테스트 · 싱크 조절로 맞춰 쓰세요")
        LyricsRepo.states[songs[0].id] = LyricsRepo.State.Ready(a, listOf(a, b))
        open()
        compose.onNodeWithTag("np_tab_1").performClick(); settle()
        compose.runOnIdle { player.seekTo(12_000); st.position = 12_000 }
        settle(1200)
        compose.onNodeWithTag("lyric_current", useUnmergedTree = true).assertTextEquals("가사 3번째 줄")

        // 가사가 노래보다 먼저 나옴 → '느리게' 6번 = +3초 → 2번째 줄
        repeat(6) { compose.onNodeWithTag("syncLater").performClick(); settle(200) }
        compose.onNodeWithTag("syncLabel").assertTextEquals("+3.0초")
        settle(800)
        compose.onNodeWithTag("lyric_current", useUnmergedTree = true).assertTextEquals("가사 2번째 줄")
        assertEquals(3000L, LyricsRepo.offsetOf(songs[0], a))

        // 지금 들리는 곳이 10번째 줄(45초)이라고 길게 누르기 → 그 줄이 강조
        compose.onNodeWithTag("lyricsList").performScrollToIndex(9); settle()
        compose.onNodeWithTag("lyric_9", useUnmergedTree = true).performTouchInput { longClick() }; settle(1200)
        compose.onNodeWithTag("lyric_current", useUnmergedTree = true).assertTextEquals("가사 10번째 줄")
        assertEquals(12_000L - 45_000L, LyricsRepo.offsetOf(songs[0], a))
        captureScreenRoboImage("$out/78_lyrics_sync.png")

        // 숫자 누르면 원래대로
        compose.onNodeWithTag("syncLabel").performClick(); settle(1200)
        compose.onNodeWithTag("syncLabel").assertTextEquals("0.0초")
        assertEquals(0L, LyricsRepo.offsetOf(songs[0], a))
        compose.onNodeWithTag("lyric_current", useUnmergedTree = true).assertTextEquals("가사 3번째 줄")

        // 출처 바꾸기: 버튼(자막 / 가사)이 바로 보인다
        compose.onNodeWithTag("lysrc_0", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("lysrc_1").performClick(); settle(1200)
        compose.onNodeWithTag("lyric_current", useUnmergedTree = true).assertTextEquals("원곡 가사 3번째 줄")
        assertEquals("LRCLIB", (LyricsRepo.states[songs[0].id] as LyricsRepo.State.Ready).lyrics.source)
    }

    /** 가사 저장 버튼: 형식 메뉴 → 파일 이름·내용(싱크 보정 반영)이 저장소로 */
    @Test fun lyrics_saveAsTxt_and_srt() {
        val lines = (0 until 6).map { LyricLine(it * 5000L, "가사 ${it + 1}번째 줄") }
        val a = Lyrics(lines, synced = true, source = "유튜브 자막", lang = "ko")
        LyricsRepo.states[songs[0].id] = LyricsRepo.State.Ready(a, listOf(a))
        val saved = ArrayList<Triple<String, String, String>>()
        LyricsExport.writer = { n, m, t -> saved += Triple(n, m, t); "Download/MyMy/가사/$n" }
        open()
        compose.onNodeWithTag("np_tab_1").performClick(); settle()
        repeat(2) { compose.onNodeWithTag("syncLater").performClick(); settle(200) }
        compose.onNodeWithTag("lyricsSave").performClick(); settle()
        captureScreenRoboImage("$out/79_lyrics_save_menu.png")
        compose.onNodeWithTag("lysave_TXT").tapMenuItem(); settle(1000)
        compose.onNodeWithTag("lyricsSave").performClick(); settle()
        compose.onNodeWithTag("lysave_SRT").tapMenuItem(); settle(1000)
        assertEquals(2, saved.size)
        assertTrue(saved[0].first.endsWith(" - 자막(CC 한국어).txt"))
        assertTrue(saved[0].third.contains("가사 1번째 줄\n가사 2번째 줄"))
        assertEquals("application/x-subrip", saved[1].second)
        assertTrue("싱크 +1초 반영", saved[1].third.startsWith("1\n00:00:01,000 --> 00:00:06,000\n가사 1번째 줄"))
        assertEquals("Download/MyMy/가사/" + saved[1].first, st.lastLyricsSave)
        LyricsExport.writer = { n, m, t -> Storage.writeText(n, m, t).second }
    }

    @Test fun lyrics_notFound_showsRetry() {
        LyricsRepo.states[songs[0].id] = LyricsRepo.State.NotFound
        open()
        compose.onNodeWithTag("np_tab_1").performClick(); settle()
        compose.onNode(androidx.compose.ui.test.hasText("다시 찾기")).assertExists()
    }

    @Test fun queueTab_listsSongs_tapPlays() {
        open()
        compose.onNodeWithTag("np_tab_2").performClick(); settle()
        compose.onNode(androidx.compose.ui.test.hasText("Hype Boy piano cover")).performClick(); settle()
        assertEquals(1, player.currentMediaItemIndex)
    }

    @Test fun skins_lightAndBlue_capture() {
        compose.runOnIdle { Skins.select(Skins.ALL.first { it.name == "라이트" }) }
        open(); settle()
        captureScreenRoboImage("$out/73_now_playing_light.png")
        compose.onNodeWithContentDescription("닫기").performClick(); settle()
        captureScreenRoboImage("$out/74_main_light.png")
        compose.runOnIdle { Skins.select(Skins.ALL.first { it.name == "미드나잇" }) }
        settle()
        captureScreenRoboImage("$out/75_main_blue.png")
    }
}
