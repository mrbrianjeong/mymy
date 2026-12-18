package com.jedi.ytaudio

import android.app.Application
import android.net.Uri
import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollTo
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

/**
 * 실제 기기 화면 맞춤 검증.
 * 안드로이드 15+는 앱이 화면 끝까지(시스템 바 아래까지) 그리므로, 상태 바(위)와 내비게이션/제스처 바(아래)
 * 영역을 가짜로 넣고 버튼·제목이 그 영역에 가려지지 않는지 확인한다.
 * 기본 크기: 갤럭시 S24 울트라 기본 해상도(FHD+ 1080×2340 → 약 384×832dp)
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w384dp-h832dp-xxhdpi")
class DeviceFitTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val out = "build/screenshots"
    private val statusDp = 40   // 상태 바(펀치홀 포함)
    private val navDp = 48      // 3버튼 내비게이션 바(제스처 바보다 큼 → 더 엄격)

    @Before
    fun setUp() {
        val ctx = compose.activity.applicationContext
        Store.init(ctx); Storage.init(ctx); AudioFx.init(ctx)
        Downloads.saved.clear(); Downloads.progress.clear()
        File(out).mkdirs()
        compose.mainClock.autoAdvance = true
        // 앱 화면도 실제 기기처럼 시스템 바 아래까지 그리게
        compose.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false) }
    }

    /**
     * 안드로이드 15+(targetSdk 35) 강제 edge-to-edge 흉내: 창이 시스템 바 아래까지 그려지고
     * 시스템이 내용을 대신 밀어 올려 주지 않는다. 그 상태에서 상태 바·내비게이션 바 크기를 알려 준다.
     */
    private fun applyBars(view: View) {
        compose.runOnUiThread {
            (view.context as? android.app.Activity)?.window?.let { WindowCompat.setDecorFitsSystemWindows(it, false) }
            ShadowDialog.getLatestDialog()?.window?.takeIf { it.decorView === view }?.let { WindowCompat.setDecorFitsSystemWindows(it, false) }
            view.fitsSystemWindows = false
        }
        val d = view.resources.displayMetrics.density
        val insets = WindowInsetsCompat.Builder()
            .setInsets(WindowInsetsCompat.Type.statusBars(), Insets.of(0, (statusDp * d).toInt(), 0, 0))
            .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 0, (navDp * d).toInt()))
            .build()
        compose.runOnUiThread { ViewCompat.dispatchApplyWindowInsets(view, insets) }
        compose.waitForIdle()
    }

    private fun dialogView(): View = ShadowDialog.getLatestDialog().window!!.decorView

    private fun assertInSafeArea(name: String, node: SemanticsNode, window: View) {
        val d = window.resources.displayMetrics.density
        val b = node.boundsInWindow
        val bottomLimit = window.height - navDp * d
        val topLimit = statusDp * d
        assertTrue("'$name'이(가) 아래 내비게이션 바에 가려짐: 아래끝 ${b.bottom} > ${bottomLimit} (창 높이 ${window.height})",
            b.bottom <= bottomLimit + 1)
        assertTrue("'$name'이(가) 위 상태 바에 가려짐: 위끝 ${b.top} < $topLimit", b.top >= topLimit - 1)
    }

    private fun showDialog(content: @Composable () -> Unit): View {
        compose.setContent { MyMyTheme { content() } }
        compose.waitForIdle()
        val v = dialogView()
        applyBars(v)
        return v
    }

    @Test
    fun locationDialog_buttonsAboveNavBar() {
        val w = showDialog { LocationDialog(Storage.Kind.DOWNLOAD) {} }
        captureScreenRoboImage("$out/30_s24u_location.png")
        val save = compose.onNodeWithTag("locationSave").fetchSemanticsNode()
        assertInSafeArea("저장 버튼", save, w)
        assertInSafeArea("제목", compose.onNodeWithText("다운로드 저장 위치").fetchSemanticsNode(), w)
        // 구조 검사: 저장 버튼은 화면 위쪽(제목 줄)에 있어야 아래 바와 겹칠 일이 없다
        assertTrue("저장 버튼이 위쪽 20% 안에 있어야 함", save.boundsInWindow.bottom < w.height * 0.2f)
    }

    @Test
    fun settings_titleBelowStatusBar() {
        val w = showDialog { SettingsDialog {} }
        captureScreenRoboImage("$out/31_s24u_settings.png")
        assertInSafeArea("설정 제목", compose.onNodeWithText("설정").fetchSemanticsNode(), w)
    }

    @Test
    fun editor_saveButtonAboveNavBar() {
        val f = File(compose.activity.cacheDir, "tone.m4a")
        javaClass.classLoader!!.getResourceAsStream("tone_aac_frag.m4a")!!.use { i -> f.outputStream().use { i.copyTo(it) } }
        val item = Downloads.Saved(Track("ccccccccccc", "편집 테스트 곡", "채널", 10), Uri.fromFile(f).toString(), f.length(), 0)
        compose.setContent {
            val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
            val s = remember { AppState(scope, snack) }
            MyMyTheme { EditorDialog(s, item) {} }
        }
        compose.waitForIdle()
        val w = dialogView(); applyBars(w)
        assertInSafeArea("구간 편집 제목", compose.onNodeWithText("구간 편집").fetchSemanticsNode(), w) // 스크롤 전
        compose.onNodeWithText("새 파일로 저장").performScrollTo(); compose.waitForIdle()
        captureScreenRoboImage("$out/32_s24u_editor.png")
        assertInSafeArea("새 파일로 저장", compose.onNodeWithText("새 파일로 저장").fetchSemanticsNode(), w)
    }

    @Test
    fun addToListDialog_insideSafeArea() {
        val t = Track("ddddddddddd", "곡", "채널", 100)
        val w = showDialog {
            val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
            val s = remember { AppState(scope, snack).apply { addTarget = listOf(t) } }
            AddToListDialog(s)
        }
        assertInSafeArea("닫기", compose.onNodeWithText("닫기").fetchSemanticsNode(), w)
    }

    @Test
    fun eqDialog_insideSafeArea() {
        val w = showDialog { EqDialog({}, {}) }
        compose.onNodeWithTag("systemFx").performScrollTo(); compose.waitForIdle()
        captureScreenRoboImage("$out/36_s24u_eq_bottom.png")
        assertInSafeArea("휴대폰 음향 효과", compose.onNodeWithTag("systemFx").fetchSemanticsNode(), w)
        assertInSafeArea("켜기 스위치", compose.onNodeWithTag("eqSwitch").fetchSemanticsNode(), w)
    }

    /** 메인 화면: 검색창은 상태 바 아래, 재생 버튼은 내비게이션 바 위 */
    @Test
    fun mainScreen_insideSafeArea() {
        compose.setContent {
            val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
            val s = remember { AppState(scope, snack) }
            MyMyTheme { AppScreen(s, snack) }
        }
        compose.waitForIdle()
        val w = compose.activity.window.decorView
        applyBars(w)
        captureScreenRoboImage("$out/33_s24u_main.png")
        assertInSafeArea("검색창", compose.onNodeWithTag("searchField").fetchSemanticsNode(), w)
        assertInSafeArea("재생 버튼", compose.onNodeWithContentDescription("재생").fetchSemanticsNode(), w)
    }

    // 다른 화면 크기: 폴드 커버(좁음), 폴드 펼침/태블릿(넓음)
    @Test
    @Config(qualifiers = "w344dp-h882dp-xxhdpi")
    fun foldCover_location() {
        val w = showDialog { LocationDialog(Storage.Kind.EDIT) {} }
        captureScreenRoboImage("$out/34_fold_cover_location.png")
        assertInSafeArea("저장 버튼", compose.onNodeWithTag("locationSave").fetchSemanticsNode(), w)
    }

    @Test
    @Config(qualifiers = "w673dp-h841dp-xxhdpi")
    fun foldOpen_settings_and_location() {
        val w = showDialog { LocationDialog(Storage.Kind.DOWNLOAD) {} }
        captureScreenRoboImage("$out/35_fold_open_location.png")
        assertInSafeArea("저장 버튼", compose.onNodeWithTag("locationSave").fetchSemanticsNode(), w)
    }
}
