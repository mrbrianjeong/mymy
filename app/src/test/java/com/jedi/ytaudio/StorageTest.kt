package com.jedi.ytaudio

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], application = Application::class)
class StorageTest {
    @Test
    fun sanitizeSub_cleansNames() {
        assertEquals("MyMy", Storage.sanitizeSub("MyMy"))
        assertEquals("차에서 들을 노래/2026", Storage.sanitizeSub(" 차에서 들을 노래 / 2026/ "))
        assertEquals("a_b/c", Storage.sanitizeSub("a:b\\c"))
        assertEquals("x", Storage.sanitizeSub("../x/./"))          // 상위 폴더 이동 차단
        assertEquals("", Storage.sanitizeSub("   "))
        assertEquals("1/2/3/4/5", Storage.sanitizeSub("1/2/3/4/5/6/7")) // 최대 5단계
    }

    @Test
    fun treeLabel_readable() {
        assertEquals("내장 저장공간/Music/Car", Storage.labelForTreeDocId("primary:Music/Car"))
        assertEquals("내장 저장공간", Storage.labelForTreeDocId("primary:"))
        assertEquals("SD카드/Songs", Storage.labelForTreeDocId("1A2B-3C4D:Songs"))
        assertNull(Storage.labelForTreeDocId("msf:123"))
    }

    @Test
    fun parse_roundTripAndFallback() {
        assertEquals(Storage.Target.Preset("Download", "MyMy/편집"),
            Storage.parse("""{"type":"preset","base":"Download","sub":"MyMy/편집"}"""))
        assertEquals(Storage.Target.Tree("content://x/tree/primary%3AMusic"),
            Storage.parse("""{"type":"tree","uri":"content://x/tree/primary%3AMusic"}"""))
        // 허용되지 않는 최상위 폴더는 Music으로
        assertEquals(Storage.Target.Preset("Music", "a"), Storage.parse("""{"type":"preset","base":"DCIM","sub":"a"}"""))
        assertNull(Storage.parse("not json"))
        assertNull(Storage.parse(null))
    }
}
