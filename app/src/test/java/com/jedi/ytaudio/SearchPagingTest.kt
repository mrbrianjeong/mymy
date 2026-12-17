package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasTestTag
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import androidx.compose.ui.test.onRoot
import kotlinx.coroutines.Dispatchers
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
 * 검색 결과 무한 스크롤 검증.
 * 가짜 유튜브 검색(페이지당 20곡, 3페이지)을 넣고 실제로 목록을 끝까지 스크롤한다.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class SearchPagingTest {
    @get:Rule val compose = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var st: AppState
    private var calls = 0
    private var failNext = false

    private fun track(i: Int) = Track("v%09d".format(i).take(11).padEnd(11, 'x'), "검색 결과 곡 $i", "채널 $i", 200L + i)

    /** page: 0,1,2 → 20곡씩. 2페이지 앞부분 2곡은 1페이지와 중복(유튜브에서 실제로 생기는 경우) */
    private fun page(n: Int, query: String = "밤편지"): ResultPage {
        val start = n * 20
        val ids = (start until start + 20).toMutableList()
        if (n == 1) { ids[0] = 18; ids[1] = 19 }
        return ResultPage(ids.map { track(it).copy(title = "$query 곡 $it") }, if (n < 2) { {
            calls++
            if (failNext) { failNext = false; error("네트워크 오류") }
            page(n + 1, query)
        } } else null)
    }

    @Before
    fun setUp() {
        Store.init(ctx); Storage.init(ctx)
        Downloads.saved.clear(); Downloads.progress.clear()
        compose.mainClock.autoAdvance = true   // 스크롤 동작이 실행되도록(재생 위치 루프는 플레이어 없으면 안 돎)
        File("build/screenshots").mkdirs()
        compose.setContent {
            val scope = rememberCoroutineScope()
            val snack = remember { SnackbarHostState() }
            st = remember {
                AppState(scope, snack).apply {
                    io = Dispatchers.Unconfined
                    searcher = { q -> page(0, q) }
                }
            }
            MyMyTheme { AppScreen(st, snack) }
        }
        settle()
    }

    private fun settle() { shadowOf(Looper.getMainLooper()).idle(); compose.waitForIdle() }
    private fun search(q: String) { st.query = q; compose.runOnIdle { st.submit() }; settle() }
    /** 목록 맨 끝(바닥 표시줄)까지 스크롤. 인덱스: 머리 1 + 곡 n + 바닥 1 */
    private fun scrollToEnd() {
        compose.onNodeWithTag("resultsList").performScrollToIndex(st.results.size + 1); settle()
    }

    @Test
    fun scrollingDown_loadsMorePages_untilEnd() {
        search("밤편지")
        assertEquals("첫 페이지", 20, st.results.size)
        assertTrue(st.hasMore)

        scrollToEnd()
        assertEquals("2페이지 추가(중복 2곡 제외)", 38, st.results.size)
        scrollToEnd()
        assertEquals("3페이지 추가", 58, st.results.size)
        assertFalse("더 없음", st.hasMore)
        assertEquals(2, calls)
        assertEquals("중복 없음", st.results.size, st.results.map { it.id }.toSet().size)

        scrollToEnd()
        compose.onNodeWithText("마지막 결과입니다").assertExists()
        assertEquals("마지막 뒤에는 더 요청하지 않음", 2, calls)
        compose.onRoot().captureRoboImage("build/screenshots/20_results_end.png")
    }

    @Test
    fun notNearEnd_doesNotLoad() {
        search("밤편지")
        compose.onNodeWithTag("resultsList").performScrollToIndex(3); settle()
        assertEquals("목록 위쪽에서는 추가로 불러오지 않음", 0, calls)
        assertEquals(20, st.results.size)
    }

    @Test
    fun loadError_showsRetry_thenLoads() {
        search("밤편지")
        failNext = true
        scrollToEnd()
        assertEquals(20, st.results.size)
        compose.onNodeWithText("다시 시도").assertExists()
        compose.onRoot().captureRoboImage("build/screenshots/21_results_more_error.png")
        compose.onNodeWithText("다시 시도").performClick(); settle()
        assertEquals("다시 시도하면 불러옴", 38, st.results.size)
    }

    @Test
    fun newSearch_resetsList_andPaging() {
        search("밤편지")
        scrollToEnd()
        assertEquals(38, st.results.size)
        search("hype boy")
        assertEquals("새 검색은 첫 페이지부터", 20, st.results.size)
        assertTrue(st.results.all { it.title.startsWith("hype boy") })
        assertTrue(st.hasMore)
        scrollToEnd()
        assertEquals(38, st.results.size)
    }
}
