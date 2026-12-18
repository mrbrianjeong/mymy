package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertDoesNotExist
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.coroutines.Dispatchers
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

/** 홈: 처음 실행하면 등록한 유튜브 목록(멜론·엠넷)이 나오고, 고르면 그 곡들, 링크/검색어로 추가 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class HomeTest {
    @get:Rule val compose = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val out = "build/screenshots"
    private lateinit var st: AppState
    private val loads = ArrayList<String>()

    private fun songs(prefix: String, n: Int, from: Int = 1) = (from until from + n).map { Track(prefix.take(4) + "%07d".format(it), "$prefix 노래 $it", prefix.uppercase(), 200L + it) }

    @Before fun setUp() {
        Store.init(ctx); Storage.init(ctx); Skins.init(ctx); Skins.select(Skins.ALL.first())
        Downloads.saved.clear()
        Feeds.init(ctx)          // 처음 실행: 기본 목록
        Feeds.loader = { f ->
            loads += f.target
            when {
                "melon" in f.target -> FeedPage("멜론", null, songs("melon", 20), { ResultPage(songs("melon", 20, 21), null) })
                "mnet" in f.target -> FeedPage("Mnet K-POP", null, songs("mnetx", 10), null)
                else -> FeedPage(f.title, null, songs("other", 5), null)
            }
        }
        compose.mainClock.autoAdvance = false
        File(out).mkdirs()
    }

    @After fun tearDown() { Feeds.list.clear(); Feeds.loader = { error("no") } }

    private fun show() {
        compose.setContent {
            val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
            st = remember { AppState(scope, snack).apply { io = Dispatchers.Unconfined } }
            MyMyTheme { AppScreen(st, snack) }
        }
        settle()
        compose.runOnIdle { st.home.start() }
        settle()
    }
    private fun settle() = repeat(8) { compose.mainClock.advanceTimeBy(100); shadowOf(Looper.getMainLooper()).idle() }
    private fun SemanticsNodeInteraction.tapMenuItem() = performSemanticsAction(SemanticsActions.OnClick)

    @Test fun firstLaunch_showsDefaultFeeds_and_selectSwitchesSongs() {
        assertEquals(listOf("https://www.youtube.com/@melonofficial", "https://www.youtube.com/@playmnet"), Feeds.list.map { it.target })
        show()
        assertEquals(Tabs.HOME, st.tab)
        compose.onNodeWithTag("tab${Tabs.HOME}").assertIsSelected()
        compose.onNodeWithText("melon 노래 1").assertExists()
        assertEquals("불러온 채널 이름으로 바뀜", "멜론", Feeds.list[0].title)
        captureScreenRoboImage("$out/80_home.png")

        compose.onNodeWithTag("feed_1").performClick(); settle()
        compose.onNodeWithText("mnetx 노래 1").assertExists()
        assertEquals("Mnet K-POP", Feeds.list[1].title)

        // 모아보기: 두 목록을 번갈아
        compose.onNodeWithTag("feed_all").performClick(); settle()
        assertEquals(listOf("melon 노래 1", "mnetx 노래 1", "melon 노래 2"), st.home.tracks.take(3).map { it.title })

        // 무한 스크롤: 다음 페이지
        compose.onNodeWithTag("feed_0").performClick(); settle()
        compose.runOnIdle { st.home.loadMore() }; settle()
        assertEquals(40, st.home.tracks.size)
    }

    @Test fun newSongsBadge_whenChannelUploadedSinceLastSeen() {
        // 지난번에 본 맨 위 곡이 mnetx 노래 3 → 지금 위에 2곡 새로
        show()
        compose.runOnIdle {
            Feeds.markSeen(Feeds.list[1].key, songs("mnetx", 10, 3))
            Feeds.saveCache(Feeds.list[1].key, emptyList())
        }
        compose.runOnIdle { Feeds.clock = { System.currentTimeMillis() + Feeds.CACHE_TTL_MS * 2 }; st.home.start() }; settle()
        compose.onNodeWithTag("feed_1_new", useUnmergedTree = true).assertExists()
        assertEquals(2, st.home.newCounts[Feeds.list[1].key])
        captureScreenRoboImage("$out/81_home_new_badge.png")
        compose.onNodeWithTag("feed_1").performClick(); settle()
        assertFalse("열어 보면 NEW가 사라짐", st.home.newCounts.containsKey(Feeds.list[1].key))
        Feeds.clock = { System.currentTimeMillis() }
    }

    @Test fun addFeed_byLink_keyword_rejectsVideoLink_and_duplicate() {
        show()
        compose.onNodeWithTag("feedAdd").performClick(); settle()
        compose.onNodeWithTag("addFeedDialog").assertExists()
        compose.onNodeWithTag("feedField").performTextInput("https://youtu.be/abcdefghijk"); settle()
        compose.onNodeWithTag("feedOk").assertIsNotEnabled()
        captureScreenRoboImage("$out/82_home_add_reject.png")
        compose.onNodeWithTag("feedField").performTextReplacement("https://youtube.com/@1theK?si=zz"); settle()
        compose.onNodeWithTag("feedOk").assertIsEnabled()
        captureScreenRoboImage("$out/83_home_add.png")
        compose.onNodeWithTag("feedOk").performClick(); settle()
        assertEquals(3, Feeds.list.size)
        assertEquals("새 목록이 바로 열림", Feeds.list[2].key, st.home.selected)
        compose.onNodeWithText("other 노래 1").assertExists()

        // 검색어도 목록으로
        compose.onNodeWithTag("feedAdd").performClick(); settle()
        compose.onNodeWithTag("feedField").performTextInput("아이유 커버"); settle()
        compose.onNodeWithTag("feedOk").performClick(); settle()
        assertEquals(FeedSource.Kind.SEARCH, Feeds.list[3].kind)

        // 이미 있는 채널은 다시 안 들어감
        compose.runOnIdle { assertFalse(st.home.add("https://www.youtube.com/@PlayMnet")) }
        assertEquals(4, Feeds.list.size)

        // 앱을 다시 켜도 그대로
        Feeds.init(ctx)
        assertEquals(4, Feeds.list.size)
    }

    @Test fun longPressMenu_moveRenameDelete() {
        show()
        compose.onNodeWithTag("feed_1").performTouchInput { longClick() }; settle()
        captureScreenRoboImage("$out/84_home_menu.png")
        compose.onNodeWithTag("menu_맨 앞으로").tapMenuItem(); settle()
        assertTrue(Feeds.list[0].target.contains("playmnet"))
        compose.onNodeWithTag("feed_1").performTouchInput { longClick() }; settle()
        compose.onNodeWithTag("menu_홈에서 삭제").tapMenuItem(); settle()
        assertEquals(1, Feeds.list.size)
    }

    @Test fun searchResults_canBeAddedToHome() {
        show()
        compose.runOnIdle {
            st.searcher = { ResultPage(songs("srch", 5), null) }
            st.query = "아이유 밤편지 커버"; st.submit()
        }
        settle()
        assertEquals(Tabs.SEARCH, st.tab)
        compose.onNodeWithText("홈에 추가").performClick(); settle()
        assertEquals("아이유 밤편지 커버", Feeds.list.last().target)
        assertEquals(Tabs.HOME, st.tab)
    }

    /** 노래만 보기: 쇼츠(1분 이하)·긴 영상(10분 넘음)은 숨기고, 끄면 다 보임 */
    @Test fun songsOnly_hidesShortsAndLongVideos() {
        Feeds.loader = { FeedPage("멜론", null, listOf(Track("aaaaaaaaaa1", "노래", "M", 200), Track("aaaaaaaaaa2", "시상식 풀영상", "M", 7376),
            Track("aaaaaaaaaa3", "쇼츠", "M", 45), Track("aaaaaaaaaa4", "라이브 스트림", "M", 0)), null) }
        show()
        compose.onNodeWithText("노래").assertExists()
        compose.onNodeWithText("시상식 풀영상").assertDoesNotExist()
        compose.onNodeWithText("쇼츠").assertDoesNotExist()
        compose.onNodeWithTag("songsOnly").performClick(); settle()
        compose.onNodeWithText("시상식 풀영상").assertExists()
        compose.onNodeWithTag("songsOnly").performClick(); settle()
        assertTrue(Feeds.songsOnly)
    }

    @Test fun sharingChannelLink_addsToHome() {
        show()
        compose.runOnIdle { st.onShared("이 채널 봐 https://youtube.com/@KBSKpop") }; settle()
        assertTrue(Feeds.list.any { it.target.endsWith("@KBSKpop") })
        assertEquals(Tabs.HOME, st.tab)
    }
}
