package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertIsNotSelected
import androidx.media3.test.utils.robolectric.ShadowMediaCodecConfig
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** 구간 편집을 여러 곳에서 열 수 있는지 + 편집 화면 옵션 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w384dp-h832dp-xxhdpi")
class EditEntryTest {
    @get:Rule val compose = createComposeRule()
    @get:Rule val codecs: ShadowMediaCodecConfig = ShadowMediaCodecConfig.forAllSupportedMimeTypes()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var st: AppState
    private val t = Track("eeeeeeeeeee", "저장한 노래", "채널", 10)
    private lateinit var saved: Downloads.Saved

    @Before fun setUp() {
        Store.init(ctx); Storage.init(ctx); AudioFx.init(ctx); AudioLang.init(ctx)
        Downloads.saved.clear(); Downloads.progress.clear()
        val f = File(ctx.cacheDir, "tone.m4a")
        javaClass.classLoader!!.getResourceAsStream("tone_aac_frag.m4a")!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        saved = Downloads.Saved(t, android.net.Uri.fromFile(f).toString(), f.length(), 1)
        Downloads.saved[t.id] = saved
        compose.mainClock.autoAdvance = true
    }

    private fun show(setup: AppState.() -> Unit) {
        compose.setContent {
            val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
            st = remember { AppState(scope, snack).apply(setup) }
            MyMyTheme { AppScreen(st, snack) }
        }
        compose.waitForIdle()
    }

    @Test fun playerBar_scissors_opensEditor() {
        show { queue = listOf(t); index = 0 }
        compose.onNodeWithContentDescription("구간 편집").performClick(); compose.waitForIdle()
        assertEquals(saved, st.editing)
        compose.onNodeWithTag("editorDialog").assertExists()
        compose.onNodeWithTag("fadeOut").performScrollTo().assertIsSelected()   // 끝 페이드 아웃은 기본으로 켬
        compose.onNodeWithTag("fadeIn").assertIsNotSelected()
        compose.onNodeWithTag("editName").performScrollTo().assertExists()
        captureScreenRoboImage("build/screenshots/60_editor_options.png")
    }

    @Test fun queueMenu_hasEditForSavedSong() {
        show { queue = listOf(t); index = 0; tab = 1 }
        compose.onAllNodesWithContentDescription("더보기")[0].performClick(); compose.waitForIdle()
        captureScreenRoboImage("build/screenshots/61_queue_menu_edit.png")
        compose.onNodeWithTag("menu_구간 편집(잘라서 저장)").performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle()
        assertEquals(saved, st.editing)
    }
}
