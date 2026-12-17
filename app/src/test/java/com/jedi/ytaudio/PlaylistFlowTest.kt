package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * 기능 검증: 화면에서 실제로 눌러서 곡을 내 재생목록에 넣을 수 있는지 확인.
 * (재생 중인 곡 / 저장된 곡 / 대기열 / 검색 결과 / 새 재생목록 만들기)
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w412dp-h915dp-xxhdpi")
class PlaylistFlowTest {
    @get:Rule val compose = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val out = "build/screenshots"
    private lateinit var st: AppState

    private val sample = listOf(
        Track("bbbbbbbbbb1", "권진아 – 밤편지 (원곡: 아이유)", "방언니", 157),
        Track("bbbbbbbbbb2", "[COVER] 존박 '밤편지'", "존박 John Park", 297),
        Track("bbbbbbbbbb3", "웬디 - 밤편지", "스튜디오 피넛버터", 274),
    )

    @Before
    fun setUp() {
        Store.init(ctx); Storage.init(ctx)
        Downloads.saved.clear(); Downloads.progress.clear()
        compose.mainClock.autoAdvance = false
        File(out).mkdirs()
    }

    private fun show(setup: AppState.() -> Unit) {
        compose.setContent {
            val scope = rememberCoroutineScope()
            val snack = remember { SnackbarHostState() }
            st = remember { AppState(scope, snack).apply { lists = linkedMapOf(Store.FAVORITES to emptyList(), "드라이브" to emptyList()) }.apply(setup) }
            MyMyTheme { AppScreen(st, snack) }
        }
        settle()
    }

    private fun settle() = repeat(6) { compose.mainClock.advanceTimeBy(100); shadowOf(Looper.getMainLooper()).idle() }
    /** 팝업(DropdownMenu) 항목은 Robolectric에서 터치 주입이 안 되므로 클릭 동작을 직접 실행 */
    private fun SemanticsNodeInteraction.tapMenuItem() = performSemanticsAction(SemanticsActions.OnClick)
    private fun ids(list: String) = st.lists[list].orEmpty().map { it.id }

    /** 재생 중인 곡 → 플레이어 막대의 '재생목록에 추가' 버튼 */
    @Test
    fun nowPlaying_addToExistingList() {
        show { queue = sample; index = 1 }
        compose.onNodeWithContentDescription("재생목록에 추가").performClick(); settle()
        compose.onNodeWithTag("addToListDialog").assertExists()
        captureScreenRoboImage("$out/16_add_dialog_now_playing.png")
        compose.onNodeWithTag("addToList_드라이브").performClick(); settle()
        assertEquals(listOf(sample[1].id), ids("드라이브"))
        assertNull("추가 후 대화상자가 닫혀야 함", st.addTarget)
    }

    /** 저장된(다운로드한) 곡 → ⋮ 메뉴 → 재생목록에 추가 */
    @Test
    fun savedTrack_menu_addToList() {
        sample.forEachIndexed { i, t -> Downloads.saved[t.id] = Downloads.Saved(t, "file:///x/$i.m4a", 1000, 100L - i) }
        show { tab = 3 }
        compose.onAllNodesWithContentDescription("더보기")[0].performClick(); settle()
        captureScreenRoboImage("$out/17_saved_menu.png")
        compose.onNodeWithTag("menu_재생목록에 추가").tapMenuItem(); settle()
        compose.onNodeWithTag("addToList_드라이브").performClick(); settle()
        assertEquals(listOf(sample[0].id), ids("드라이브")) // 가장 최근 저장한 곡이 맨 위
    }

    /** 저장된 곡 전체 → '재생목록에 추가' 칩 */
    @Test
    fun savedAll_chip_addToList_noDuplicates() {
        sample.forEachIndexed { i, t -> Downloads.saved[t.id] = Downloads.Saved(t, "file:///x/$i.m4a", 1000, 100L - i) }
        show { tab = 3; lists = linkedMapOf(Store.FAVORITES to emptyList(), "드라이브" to listOf(sample[0])) }
        compose.onNodeWithText("재생목록에 추가").performClick(); settle()
        compose.onNodeWithText("2곡 추가").assertExists()          // 1곡은 이미 들어 있음을 표시
        compose.onNodeWithTag("addToList_드라이브").performClick(); settle()
        assertEquals(3, ids("드라이브").size)
        assertEquals(3, ids("드라이브").toSet().size)              // 중복 없음
        // 다시 열면 '추가됨'으로 표시되고 누를 수 없음
        compose.onNodeWithText("재생목록에 추가").performClick(); settle()
        compose.onNodeWithTag("addToList_드라이브").assertIsNotEnabled()
    }

    /** 대기열의 곡 → ⋮ 메뉴 → 재생목록에 추가 */
    @Test
    fun queueTrack_menu_addToList() {
        show { queue = sample; index = 0; tab = 1 }
        compose.onAllNodesWithContentDescription("더보기")[2].performClick(); settle()
        captureScreenRoboImage("$out/18_queue_menu.png")
        compose.onNodeWithTag("menu_재생목록에 추가").tapMenuItem(); settle()
        compose.onNodeWithTag("addToList_드라이브").performClick(); settle()
        assertEquals(listOf(sample[2].id), ids("드라이브"))
    }

    /** 검색 결과 → ⋮ 메뉴 → 새 재생목록 만들어 추가 */
    @Test
    fun result_menu_createNewList() {
        show { results = sample; message = null }
        compose.onAllNodesWithContentDescription("더보기")[1].performClick(); settle()
        compose.onNodeWithTag("menu_재생목록에 추가").tapMenuItem(); settle()
        compose.onNodeWithTag("newListButton").performClick(); settle()
        compose.onNodeWithTag("newListCreate").assertIsNotEnabled()  // 이름 없으면 비활성
        compose.onNodeWithTag("newListField").performTextInput("운동할 때"); settle()
        captureScreenRoboImage("$out/19_add_dialog_new_list.png")
        compose.onNodeWithTag("newListCreate").performClick(); settle()
        assertEquals(listOf(sample[1].id), ids("운동할 때"))
        assertEquals(listOf(Store.FAVORITES, "드라이브", "운동할 때"), st.lists.keys.toList())
    }

    /** 목록 탭 → '새 재생목록' → 이름 입력 → 빈 목록 생성, 그 뒤 곡 추가 대상에 나타남 */
    @Test
    fun listsTab_createEmptyList_thenAddTrack() {
        show { tab = 2; queue = sample; index = 2 }
        compose.onNodeWithText("새 재생목록").performClick(); settle()
        compose.onNodeWithTag("nameField").performTextInput("잠잘 때"); settle()
        compose.onNodeWithTag("nameOk").performClick(); settle()
        assertEquals(emptyList<String>(), ids("잠잘 때"))
        compose.onNodeWithContentDescription("재생목록에 추가").performClick(); settle()
        compose.onNodeWithTag("addToList_잠잘 때").performClick(); settle()
        assertEquals(listOf(sample[2].id), ids("잠잘 때"))
    }

    /** 즐겨찾기도 같은 대화상자에서 선택 가능 */
    @Test
    fun addToFavorites_viaDialog() {
        show { queue = sample; index = 0 }
        compose.onNodeWithContentDescription("재생목록에 추가").performClick(); settle()
        compose.onNodeWithTag("addToList_${Store.FAVORITES}").performClick(); settle()
        assertEquals(listOf(sample[0].id), ids(Store.FAVORITES))
    }
}
