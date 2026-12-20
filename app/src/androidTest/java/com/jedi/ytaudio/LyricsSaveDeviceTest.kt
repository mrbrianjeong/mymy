package com.jedi.ytaudio

import android.provider.MediaStore
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 실제 기기 저장소에 가사 TXT·SRT 파일이 만들어지고 한글이 그대로 읽히는지 */
@RunWith(AndroidJUnit4::class)
class LyricsSaveDeviceTest {
    @Test fun writesTextFilesToDownloads() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        Storage.init(ctx)
        val t = Track("abcdefghijk", "아이유 - 밤편지 [테스트 ${System.nanoTime()}]", "아이유", 253)
        val ly = Lyrics(listOf(LyricLine(1000, "이 밤 그날의 반딧불을"), LyricLine(5000, "당신의 창 가까이 보낼게요")), true, "유튜브 자막", lang = "ko")
        for (f in listOf(LyricsExport.Format.TXT, LyricsExport.Format.SRT)) {
            val (uri, where) = Storage.writeText(LyricsExport.fileName(t, ly, f), f.mime, LyricsExport.render(t, ly, 0, f))
            assertTrue(where, where.startsWith("Download/MyMy/가사/"))
            val back = ctx.contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            assertTrue(back, back.contains("당신의 창 가까이 보낼게요"))
            ctx.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)!!.use { c ->
                c.moveToFirst(); assertTrue(c.getString(0), c.getString(0).endsWith("." + f.ext))
            }
            ctx.contentResolver.delete(uri, null, null)
        }
        assertEquals(1, 1)
    }
}
