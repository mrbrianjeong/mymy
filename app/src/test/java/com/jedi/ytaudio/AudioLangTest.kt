package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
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

/** 자동 더빙(다국어 오디오) 언어 선택 검증 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w384dp-h832dp-xxhdpi")
class AudioLangTest {
    @get:Rule val compose = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    private fun opt(track: String?, lang: String?, type: String?, ext: String = "m4a", br: Int = 128, name: String? = null) =
        AudioOption("https://x/$track-$ext-$br", ext, if (ext == "m4a") "audio/mp4" else "audio/webm", br, track, lang, type, name)

    /** 한국어 원본 + 영어 자동 더빙 (첨부 영상 같은 경우) */
    private val koOriginal = listOf(
        opt("ko.4", "ko", "ORIGINAL"), opt("ko.4", "ko", "ORIGINAL", "webm", 160),
        opt("en-US.3", "en-US", "DUBBED", name = "English (United States) dubbed-auto"),
        opt("en-US.3", "en-US", "DUBBED", "webm", 160, "English (United States) dubbed-auto"),
    )
    /** 영어 원본 + 한국어 자동 더빙 */
    private val enOriginal = listOf(
        opt("en.4", "en", "ORIGINAL"), opt("ko.3", "ko", "DUBBED", name = "Korean dubbed-auto"),
    )

    @Before fun setUp() { Store.init(ctx); Storage.init(ctx); AudioLang.init(ctx); AudioLang.changePref(AudioLang.Pref.KOREAN)
        AudioLang.choices.clear(); AudioLang.chosen.clear(); File("build/screenshots").mkdirs() }

    @Test fun defaultKorean_picksKoreanNotEnglishDub() {
        val o = AudioLang.pick(koOriginal, AudioLang.Pref.KOREAN)
        assertEquals("ko", o.lang); assertEquals("m4a", o.ext)
    }

    @Test fun english_picksEnglishDub() {
        assertEquals("en-US", AudioLang.pick(koOriginal, AudioLang.Pref.ENGLISH).lang)
    }

    @Test fun original_picksOriginalTrack() {
        assertEquals("ko", AudioLang.pick(koOriginal, AudioLang.Pref.ORIGINAL).lang)
        assertEquals("en", AudioLang.pick(enOriginal, AudioLang.Pref.ORIGINAL).lang)
    }

    @Test fun korean_onEnglishOriginal_usesKoreanDub_englishFallsBackToOriginal() {
        assertEquals("ko", AudioLang.pick(enOriginal, AudioLang.Pref.KOREAN).lang)
        assertEquals("en", AudioLang.pick(enOriginal, AudioLang.Pref.ENGLISH).lang)
    }

    @Test fun noKorean_fallsBackToOriginal_notDub() {
        val jp = listOf(opt("ja.4", "ja", "ORIGINAL"), opt("en.3", "en", "DUBBED", name = "dubbed-auto"))
        assertEquals("ja", AudioLang.pick(jp, AudioLang.Pref.KOREAN).lang)
    }

    @Test fun perSongOverride_wins() {
        assertEquals("en-US", AudioLang.pick(koOriginal, AudioLang.Pref.KOREAN, override = "en-US.3").lang)
    }

    @Test fun singleTrackVideo_picksBestM4a() {
        val single = listOf(opt(null, null, null, "webm", 160), opt(null, null, null, "m4a", 128), opt(null, null, null, "m4a", 48))
        val o = AudioLang.pick(single, AudioLang.Pref.ENGLISH)
        assertEquals("m4a", o.ext); assertEquals(128, o.bitrate)
    }

    @Test fun labels() {
        assertEquals("한국어 (원본)", AudioLang.label("ko", "ORIGINAL", null))
        assertEquals("영어 (자동 더빙)", AudioLang.label("en-US", "DUBBED", "English (United States) dubbed-auto"))
        assertEquals(listOf("한국어 (원본)", "영어 (자동 더빙)"), AudioLang.choicesOf(koOriginal).map { it.label })
    }

    @Test fun settings_changeDefaultLanguage_persists() {
        compose.setContent { MyMyTheme { SettingsDialog {} } }
        compose.waitForIdle()
        compose.onNodeWithTag("langPref_ko").assertExists()
        captureScreenRoboImage("build/screenshots/50_settings_language.png")
        compose.onNodeWithTag("langPref_en").performClick(); compose.waitForIdle()
        assertEquals(AudioLang.Pref.ENGLISH, AudioLang.pref)
        AudioLang.init(ctx)
        assertEquals("앱을 다시 켜도 유지", AudioLang.Pref.ENGLISH, AudioLang.pref)
    }

    @Test fun playerBar_showsLanguage_andSwitchesToEnglishDub() {
        val t = Track("vvvvvvvvvvv", "[EN/JP] [SMTM12/9회] 무대", "Mnet TV", 236)
        AudioLang.choices[t.id] = AudioLang.choicesOf(koOriginal)
        AudioLang.chosen[t.id] = "ko.4"
        var reloaded: String? = null
        AudioLang.reloadHook = { reloaded = it }
        compose.setContent {
            val scope = rememberCoroutineScope(); val snack = remember { SnackbarHostState() }
            val s = remember { AppState(scope, snack).apply { queue = listOf(t); index = 0 } }
            MyMyTheme { AppScreen(s, snack) }
        }
        compose.waitForIdle()
        compose.onNodeWithText("한국어 (원본)").assertExists()
        compose.onNodeWithTag("langChip").performClick(); compose.waitForIdle()
        captureScreenRoboImage("build/screenshots/51_player_language_menu.png")
        compose.onNodeWithTag("lang_en-US.3").performSemanticsAction(SemanticsActions.OnClick); compose.waitForIdle()
        assertEquals("en-US.3", AudioLang.overrides[t.id])
        assertEquals("재생 중인 곡을 다시 불러와야 함", t.id, reloaded)
        compose.onNodeWithText("영어 (자동 더빙)").assertExists()
        AudioLang.reloadHook = null
    }
}
