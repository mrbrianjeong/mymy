package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 저장 목록 되살리기 + 음향 효과 화면 검증 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w384dp-h832dp-xxhdpi")
class LibraryAndEqUiTest {
    @get:Rule val compose = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var st: AppState
    private val out = "build/screenshots"

    @Before
    fun setUp() {
        Store.init(ctx); Storage.init(ctx); AudioFx.init(ctx)
        AudioFx.setForTest(EqSettings())
        AudioFx.userPresets.keys.toList().forEach { AudioFx.deleteUserPreset(it) }
        Downloads.saved.clear(); Downloads.progress.clear()
        File(out).mkdirs()
        compose.mainClock.autoAdvance = true
    }

    private fun show(setup: AppState.() -> Unit = {}) {
        compose.setContent {
            val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
            st = remember { AppState(scope, snack).apply(setup) }
            MyMyTheme { AppScreen(st, snack) }
        }
        compose.waitForIdle()
    }

    // ───── 저장 목록 되살리기 ─────
    @Test fun fileName_idParsing() {
        assertEquals("dQw4w9WgXcQ", Library.parseId("밤편지 커버 [dQw4w9WgXcQ].m4a"))
        assertEquals("dQw4w9WgXcQ~1734400000000", Library.parseId("밤편지 [1:02~2:30] [dQw4w9WgXcQ~1734400000000].m4a"))
        assertNull("예전 이름 형식(꼬리표 없음)", Library.parseId("밤편지 커버.m4a"))
        assertEquals("밤편지 커버", Library.cleanTitle("밤편지 커버 [dQw4w9WgXcQ].m4a"))
        assertEquals("밤편지 [1:02~2:30]", Library.cleanTitle("밤편지 [1:02~2:30] [dQw4w9WgXcQ~1734400000000].m4a"))
    }

    @Test fun merge_restoresMissing_withoutDuplicates() {
        val have = Track("aaaaaaaaaaa", "이미 있는 곡", "채널", 100)
        val existing = mapOf(have.id to Downloads.Saved(have, "content://media/external_primary/audio/media/5", 10, 1))
        val found = listOf(
            // 같은 파일(경로 표기만 다름) → 추가 안 됨
            Library.Found("content://media/external/audio/media/5", "이미 있는 곡 [aaaaaaaaaaa].m4a", null, null, 100_000, 10, 1),
            // 재설치 전에 저장한 곡 → 영상 id로 되살림
            Library.Found("content://media/external/audio/media/7", "밤편지 커버 [bbbbbbbbbbb].m4a", "밤편지 커버", "존박", 297_000, 20, 2),
            // 예전 이름 형식 → 파일로만 되살림(썸네일 없음)
            Library.Found("content://media/external/audio/media/9", "옛날 곡.m4a", "옛날 곡.m4a", "<unknown>", 0, 30, 3),
        )
        val m = Library.merge(existing, found)
        assertEquals(3, m.size)
        val b = m.getValue("bbbbbbbbbbb").track
        assertEquals("밤편지 커버", b.title); assertEquals("존박", b.channel); assertEquals(297L, b.duration)
        assertFalse(b.isLocalOnly)
        val old = m.values.first { it.uri.endsWith("/9") }.track
        assertTrue(old.isLocalOnly); assertEquals("옛날 곡", old.title); assertEquals("", old.channel); assertEquals("", old.thumb)
        // 다시 합쳐도 그대로
        assertEquals(3, Library.merge(m, found).size)
    }

    @Test fun savedTab_showsRestoredFiles_andPermissionBanner() {
        val f = Library.Found("content://media/external/audio/media/9", "옛날 곡.m4a", null, null, 0, 30, 3)
        Library.merge(emptyMap(), listOf(f)).forEach { (k, v) -> Downloads.saved[k] = v }
        show { tab = 3; audioPermission = false }
        compose.onNodeWithText("옛날 곡").assertExists()
        compose.onNodeWithText("폴더에서 다시 찾기").assertExists()
        compose.onNodeWithText("권한 허용").assertExists()
        var asked = false
        st.requestAudioPermission = { asked = true }
        compose.onNodeWithText("권한 허용").performClick(); compose.waitForIdle()
        assertTrue("권한 요청이 실행돼야 함", asked)
        captureScreenRoboImage("$out/40_saved_restored.png")
    }

    @Test fun savedTab_empty_offersFolderSearch() {
        show { tab = 3; audioPermission = true }
        compose.onNodeWithText("휴대폰 폴더에서 찾기").assertExists()
        captureScreenRoboImage("$out/41_saved_empty.png")
    }

    // ───── 음향 효과 화면 ─────
    @Test fun eq_openPreset_editBand_saveUserPreset_persist() {
        show()
        compose.onNodeWithContentDescription("음향 효과").performClick(); compose.waitForIdle()
        compose.onNodeWithTag("eqDialog").assertExists()
        captureScreenRoboImage("$out/42_eq_default.png")

        compose.onNodeWithTag("preset_록").performClick(); compose.waitForIdle()
        assertTrue(AudioFx.state.enabled)
        assertEquals("록", AudioFx.state.preset)
        assertEquals(AudioFx.BUILT_IN.getValue("록").gains, AudioFx.state.gains)
        assertEquals("재생 스레드에도 같은 설정", AudioFx.state, AudioFx.current)

        compose.onNodeWithTag("band_0").performScrollTo()
            .performSemanticsAction(SemanticsActions.SetProgress) { it(-6f) }
        compose.waitForIdle()
        assertEquals(AudioFx.CUSTOM, AudioFx.state.preset)
        assertEquals(-6f, AudioFx.state.gains[0], 0.6f)
        captureScreenRoboImage("$out/43_eq_custom.png")

        compose.onNodeWithTag("savePreset").performScrollTo().performClick(); compose.waitForIdle()
        compose.onNodeWithTag("nameField").performTextInput("내 이어폰")
        compose.onNodeWithTag("nameOk").performClick(); compose.waitForIdle()
        assertTrue("내 이어폰" in AudioFx.userPresets)
        assertEquals("내 이어폰", AudioFx.state.preset)
        compose.onNodeWithTag("preset_내 이어폰").assertExists()

        // 앱을 다시 켠 것처럼 저장된 설정 다시 읽기
        AudioFx.setForTest(EqSettings())
        AudioFx.init(ctx)
        assertEquals("내 이어폰", AudioFx.state.preset)
        assertEquals(-6f, AudioFx.userPresets.getValue("내 이어폰").gains[0], 0.6f)
    }

    @Test fun eq_switchOff_disablesProcessing() {
        AudioFx.applyPreset("저음 강화")
        show { showEq = true }
        compose.onNodeWithTag("eqSwitch").performClick(); compose.waitForIdle()
        assertFalse(AudioFx.current.enabled)
    }

    @Test fun eq_builtInNameCannotBeOverwritten() {
        AudioFx.applyPreset("록")
        AudioFx.saveUserPreset("록")
        assertFalse("기본 프리셋 이름은 사용자 프리셋으로 저장 안 됨", "록" in AudioFx.userPresets)
    }

    @Test
    @Config(qualifiers = "w344dp-h882dp-xxhdpi", fontScale = 1.3f)
    fun eq_smallScreenLargeFont_capture() {
        AudioFx.applyPreset("서라운드")
        show { showEq = true }
        compose.onNodeWithTag("eqDialog").assertExists()
        captureScreenRoboImage("$out/44_eq_fold_cover_font130.png")
    }
}
