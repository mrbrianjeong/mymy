package com.jedi.ytaudio

import android.app.Application
import android.content.Context
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = Application::class, qualifiers = "w384dp-h832dp-xxhdpi")
class SkinSettingsTest {
    @get:Rule val compose = createComposeRule()
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()

    @Test fun pickSkin_persists_andToggleAlbumTint() {
        Store.init(ctx); Storage.init(ctx); AudioLang.init(ctx); Skins.init(ctx); Skins.select(Skins.ALL.first())
        compose.setContent { MyMyTheme { SettingsDialog {} } }
        compose.waitForIdle()
        captureScreenRoboImage("build/screenshots/76_settings_skins.png")
        compose.onNodeWithTag("skin_라이트").performScrollTo().performClick(); compose.waitForIdle()
        assertTrue(Skins.current.light)
        captureScreenRoboImage("build/screenshots/77_settings_light.png")
        compose.onNodeWithTag("albumTint").performScrollTo().performClick(); compose.waitForIdle()
        assertFalse(Skins.albumTint)
        Skins.init(ctx) // 앱을 다시 켠 것처럼
        assertEquals("라이트", Skins.current.name)
        assertFalse(Skins.albumTint)
        Skins.select(Skins.ALL.first()); Skins.changeAlbumTint(true)
    }
}
