package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import org.junit.Assert.assertFalse
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.os.Looper
import java.io.File

/**
 * 화면 검증: 주요 화면을 실제로 렌더링해 PNG로 저장하고(배포 전 육안 확인용),
 * 레이아웃 규칙(검색창 높이 등)을 자동으로 확인한다.
 * 결과 이미지: app/build/screenshots/
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class ScreenshotTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.forAllSupportedMimeTypes()

    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val out = "build/screenshots"

    private val sample = listOf(
        Track("aaaaaaaaaa1", "권진아 – 밤편지 (원곡: 아이유) 고막라이브", "방언니 - 방송국에 사는 언니들", 157),
        Track("aaaaaaaaaa2", "[COVER] 존박이 부르는 아이유 '밤편지' 커버🌙", "존박 John Park", 297),
        Track("aaaaaaaaaa3", "웬디 - 밤편지(♬원곡 아이유 / IU) | 오늘은 웬디 클립", "스튜디오 피넛버터 - Studio Peanut Butter", 274),
        Track("aaaaaaaaaa4", "Ditto 어쿠스틱 커버", "Acoustic Room", 201),
        Track("aaaaaaaaaa5", "Hype Boy piano cover", "Piano Lab", 185),
        Track("aaaaaaaaaa6", "사건의 지평선 (Cover)", "노래하는 J", 302),
    )

    @Before
    fun setUp() {
        Store.init(ctx); Storage.init(ctx)
        Downloads.saved.clear(); Downloads.progress.clear()
        compose.mainClock.autoAdvance = false
        File(out).mkdirs()
    }

    private fun show(setup: AppState.() -> Unit = {}) {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val snack = remember { SnackbarHostState() }
            val s = remember { AppState(scope, snack).apply(setup) }
            MyMyTheme { AppScreen(s, snack) }
        }
        settle()
    }

    private fun settle() {
        repeat(10) {
            compose.mainClock.advanceTimeBy(100)
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun shot(name: String) = compose.onRoot().captureRoboImage("$out/$name.png")
    private fun screen(name: String) = captureScreenRoboImage("$out/$name.png")

    // ───── 레이아웃 규칙 ─────
    @Test
    fun searchField_isSingleLine_andAlignedWithButton() {
        show()
        val field = compose.onNodeWithTag("searchField").getBoundsInRoot()
        val button = compose.onNodeWithTag("searchButton").getBoundsInRoot()
        val h = field.bottom - field.top
        assertTrue("검색창 높이는 한 줄(≤ 60dp)이어야 함: $h", h <= 60.dp)
        assertTrue("검색창과 버튼 높이가 같아야 함: $h vs ${button.bottom - button.top}",
            (h - (button.bottom - button.top)).value in -2f..2f)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi")
    fun searchField_singleLine_onSmallPhone() {
        show()
        val f = compose.onNodeWithTag("searchField").getBoundsInRoot()
        assertTrue("작은 폰에서도 한 줄: ${f.bottom - f.top}", f.bottom - f.top <= 60.dp)
        shot("02_main_empty_360dp")
    }

    // ───── 화면 캡처 ─────
    @Test fun main_empty() { show(); shot("01_main_empty") }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xxhdpi", fontScale = 1.3f)
    fun main_empty_largeFont() {
        show()
        val f = compose.onNodeWithTag("searchField").getBoundsInRoot()
        assertTrue("큰 글씨에서도 한 줄: ${f.bottom - f.top}", f.bottom - f.top <= 60.dp)
        shot("03_main_empty_font130")
    }

    @Test fun results() {
        show { results = sample; resultsTitle = "밤편지 커버"; query = "밤편지 커버"; message = null }
        shot("04_results")
    }

    @Test fun queue_playing() {
        show { queue = sample; index = 1; tab = 1; isPlaying = true; duration = 297_000; position = 83_000 }
        shot("05_queue_playing")
    }

    @Test fun playlists() {
        show { tab = 2; lists = linkedMapOf(Store.FAVORITES to sample.take(2), "드라이브" to sample) }
        shot("06_playlists")
    }

    @Test fun saved() {
        sample.take(3).forEachIndexed { i, t -> Downloads.saved[t.id] = Downloads.Saved(t, "file:///x/$i.m4a", 4_200_000L, 1000L + i) }
        Downloads.progress[sample[4].id] = 0.4f
        show { tab = 3; queue = sample.take(3); index = 0 }
        shot("07_saved")
    }

    @Test fun settings() {
        show { showSettings = true }
        screen("08_settings")
    }

    @Test fun locationDialog() {
        compose.mainClock.autoAdvance = true   // 라디오 버튼 애니메이션이 끝나도록(무한 루프 없는 화면)
        compose.setContent { MyMyTheme { LocationDialog(Storage.Kind.EDIT) {} } }
        compose.waitForIdle()
        screen("09_location_dialog")
    }

    // ── 위치 대화상자가 idle 되지 않는 원인 좁히기 ──
    private fun dialogProbe(name: String, body: @androidx.compose.runtime.Composable () -> Unit) {
        compose.mainClock.autoAdvance = true
        compose.setContent { MyMyTheme { body() } }
        compose.waitForIdle()
        screen(name)
    }
    @Test fun probe1_alertOnly() = dialogProbe("p1") {
        androidx.compose.material3.AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { androidx.compose.material3.Text("x") })
    }
    @Test fun probe2_radio() = dialogProbe("p2") {
        androidx.compose.material3.AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { androidx.compose.material3.RadioButton(true, {}) })
    }
    @Test fun probe3_textField() = dialogProbe("p3") {
        androidx.compose.material3.AlertDialog(onDismissRequest = {}, confirmButton = {}, text = {
            androidx.compose.material3.OutlinedTextField("MyMy", {}, label = { androidx.compose.material3.Text("하위 폴더") }) })
    }
    @Test fun probe4_launcher() = dialogProbe("p4") {
        androidx.activity.compose.rememberLauncherForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocumentTree()) {}
        androidx.compose.material3.AlertDialog(onDismissRequest = {}, confirmButton = {}, text = { androidx.compose.material3.Text("x") })
    }
    @Test fun probe5_chipsScroll() = dialogProbe("p5") {
        androidx.compose.material3.AlertDialog(onDismissRequest = {}, confirmButton = {}, text = {
            androidx.compose.foundation.layout.Row(androidx.compose.ui.Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState())) {
                Storage.BASES.forEach { b -> androidx.compose.material3.FilterChip(b == "Music", {}, label = { androidx.compose.material3.Text(b) }) }
            } })
    }

    @Test fun playlistDetail() {
        show { tab = 2; lists = linkedMapOf(Store.FAVORITES to sample.take(2), "드라이브" to sample); openList = "드라이브" }
        shot("11_playlist_detail")
    }

    // ───── 넘침 검사: 가장 나쁜 조건(작은 폰 360dp + 글씨 130%) ─────
    private fun assertTextNotCut(text: String) {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(results)
        val r = results.first()
        assertFalse("'$text' 글자가 잘림 (가로 ${r.didOverflowWidth}, 세로 ${r.didOverflowHeight}, " +
            "글자 ${r.size}, 제한 ${r.layoutInput.constraints})", r.hasVisualOverflow)
        val root = compose.onRoot().getBoundsInRoot()
        val b = node.boundsInRoot
        assertTrue("'$text'가 화면 밖으로 나감", b.right <= root.right.value * node.layoutInfo.density.density + 1)
    }

    private fun assertNothingCut(chips: List<String>) {
        TAB_TITLES.forEach { assertTextNotCut(it) }
        chips.forEach { assertTextNotCut(it) }
        val root = compose.onRoot().getBoundsInRoot()
        compose.onAllNodesWithTag("headerChips").fetchSemanticsNodes().forEach {
            val w = it.layoutInfo.density.density
            assertTrue("버튼 줄이 화면 밖으로 나감", it.boundsInRoot.right <= root.right.value * w + 1)
        }
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi", fontScale = 1.3f)
    fun smallPhoneLargeFont_results_nothingCut() {
        show { results = sample; resultsTitle = "밤편지 커버"; query = "밤편지 커버"; message = null }
        shot("12_results_360dp_font130")
        assertNothingCut(listOf("전체 재생", "대기열에 추가", "재생목록으로", "모두 저장"))
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi", fontScale = 1.3f)
    fun smallPhoneLargeFont_queue_nothingCut() {
        show { queue = sample; index = 1; tab = 1; isPlaying = true; duration = 297_000; position = 83_000 }
        shot("13_queue_360dp_font130")
        assertNothingCut(listOf("재생목록으로", "모두 저장", "비우기"))
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-xhdpi", fontScale = 1.3f)
    fun smallPhoneLargeFont_saved_nothingCut() {
        sample.take(3).forEachIndexed { i, t -> Downloads.saved[t.id] = Downloads.Saved(t, "file:///x/$i.m4a", 4_200_000L, 1000L + i) }
        show { tab = 3 }
        shot("14_saved_360dp_font130")
        assertNothingCut(listOf("전체 재생", "셔플 재생"))
    }

    @Test fun editor() {
        val f = File(ctx.cacheDir, "tone.m4a")
        javaClass.classLoader!!.getResourceAsStream("tone_aac_frag.m4a")!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        val item = Downloads.Saved(sample[1], Uri.fromFile(f).toString(), f.length(), 0)
        show { editing = item }
        repeat(30) { settle() }
        screen("10_editor")
    }
}
