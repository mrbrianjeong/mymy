package com.jedi.ytaudio

import androidx.activity.ComponentActivity
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * 실제 에뮬레이터(내비게이션 바 있음, 화면 끝까지 그리기)에서 전체 재생 화면 아래 버튼이
 * 내비게이션 바에 가려지지 않는지 픽셀로 확인한다.
 */
@RunWith(AndroidJUnit4::class)
class NowPlayingFitDeviceTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun bottomControls_areAboveNavigationBar() {
        val a = compose.activity
        val ctx = a.applicationContext
        compose.runOnUiThread {
            a.enableEdgeToEdge()
            Store.init(ctx); Storage.init(ctx); AudioFx.init(ctx); AudioLang.init(ctx); Skins.init(ctx); LyricsRepo.init(ctx)
        }
        compose.setContent {
            run {
                val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
                val st = remember {
                    AppState(scope, snack).apply {
                        queue = listOf(Track("file~fit1", "RESCENE (리센느) - 'LOVE ATTACK' Stage 아주 긴 제목 테스트", "스타뉴스 STARNEWS", 213))
                        index = 0; showNowPlaying = true
                    }
                }
                MyMyTheme { AppScreen(st, snack) }
            }
        }
        compose.waitForIdle()
        val root = a.window.decorView
        val nav = ViewCompat.getRootWindowInsets(root)!!.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout())
        val limit = root.height - nav.bottom
        for (tag in listOf("speedChip", "sleepChip", "npPlay")) {
            val b = compose.onNodeWithTag(tag).fetchSemanticsNode().boundsInWindow
            assertTrue("$tag 아래끝 ${b.bottom} ≤ 내비게이션 바 위 $limit (바 높이 ${nav.bottom})", b.bottom <= limit)
        }
        val top = compose.onNodeWithTag("np_tab_0").fetchSemanticsNode().boundsInWindow
        assertTrue("탭이 상태 바 아래 ${top.top} ≥ ${nav.top}", top.top >= nav.top)
    }
}
