package com.jedi.ytaudio

import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/** 실제 인터넷으로 공개 가사 DB(LRCLIB)에서 가사를 받아 오는지 확인(에뮬레이터) */
@RunWith(AndroidJUnit4::class)
class LyricsNetworkTest {
    @Test fun lrclib_realSearch_returnsLyrics() {
        val reachable = runCatching { LyricsRepo.httpGet("https://lrclib.net/api/search?q=test") != null }.getOrDefault(false)
        assumeTrue("LRCLIB에 연결할 수 없어 건너뜀", reachable)
        LyricsRepo.subtitleSource = { emptyList() }
        val ly = LyricsRepo.find(Track("file~1", "밤편지", "아이유", 253))
        assertNotNull("가사를 찾아야 함", ly)
        assertTrue("가사 줄 수 ${ly!!.lines.size}", ly.lines.size >= 8)
        android.util.Log.i("LyricsNetworkTest", "source=${ly.source} synced=${ly.synced} first=${ly.lines.firstOrNull()}")
    }
}
