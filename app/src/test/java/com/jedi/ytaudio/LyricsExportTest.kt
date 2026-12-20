package com.jedi.ytaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 가사·자막 파일 내용(TXT/LRC/SRT) — 일반 JVM */
class LyricsExportTest {
    private val t = Track("abcdefghijk", "RESCENE (리센느) - 'LOVE ATTACK' Stage @ AAA", "스타뉴스", 213)
    private val synced = Lyrics(listOf(LyricLine(1500, "첫 줄"), LyricLine(4250, "둘째 줄"), LyricLine(20000, "마지막")), true, "유튜브 자막", lang = "ko")
    private val plain = Lyrics(listOf(LyricLine(null, "가사 하나"), LyricLine(null, ""), LyricLine(null, "가사 둘")), false, "LRCLIB", "x · 원곡 가사")

    @Test fun txt_plain_and_timed_withOffset() {
        val txt = LyricsExport.render(t, synced, 0, LyricsExport.Format.TXT)
        assertTrue(txt.startsWith(t.title + "\n스타뉴스\n출처: 유튜브 자막 (ko)"))
        assertTrue(txt.contains("https://youtu.be/abcdefghijk"))
        assertTrue(txt.endsWith("\n첫 줄\n둘째 줄\n마지막\n"))
        val timed = LyricsExport.render(t, synced, 1000, LyricsExport.Format.TXT_TIMED)
        assertTrue(timed.contains("싱크 보정 +1.0초 반영"))
        assertTrue(timed.contains("00:02  첫 줄\n00:05  둘째 줄\n00:21  마지막"))
        // 시간 없는 가사: 빈 줄(절 구분) 유지, 시간 형식은 안 나옴
        assertTrue(LyricsExport.render(t, plain, 0, LyricsExport.Format.TXT).endsWith("가사 하나\n\n가사 둘\n"))
        assertEquals(listOf(LyricsExport.Format.TXT), LyricsExport.formatsFor(plain))
        assertEquals(4, LyricsExport.formatsFor(synced).size)
    }

    @Test fun lrc_and_srt() {
        val lrc = LyricsExport.render(t, synced, -500, LyricsExport.Format.LRC)
        assertTrue(lrc.startsWith("[ti:${t.title}]\n[ar:스타뉴스]\n[re:MyMy]\n"))
        assertTrue(lrc.contains("[00:01.00]첫 줄\n[00:03.75]둘째 줄\n[00:19.50]마지막\n"))
        val srt = LyricsExport.render(t, synced, 0, LyricsExport.Format.SRT)
        assertEquals("1\n00:00:01,500 --> 00:00:04,250\n첫 줄\n\n" +
            "2\n00:00:04,250 --> 00:00:11,250\n둘째 줄\n\n" +        // 다음 줄까지 15초 → 최대 7초
            "3\n00:00:20,000 --> 00:00:24,000\n마지막\n\n", srt)
        // 음수로 당겨도 0초 밑으로 안 감
        assertTrue(LyricsExport.render(t, synced, -10_000, LyricsExport.Format.LRC).contains("[00:00.00]첫 줄"))
    }

    @Test fun fileName_isSafe() {
        val n = LyricsExport.fileName(t.copy(title = "A/B: C? \"D\" <E> |F|*"), synced, LyricsExport.Format.SRT)
        assertEquals("A_B_ C_ _D_ _E_ _F__ - 자막(CC 한국어).srt", n)
        assertEquals("RESCENE (리센느) - 'LOVE ATTACK' Stage @ AAA - 가사(가사 (시간 없음)).txt", LyricsExport.fileName(t, plain, LyricsExport.Format.TXT))
        assertTrue(LyricsExport.fileName(t, synced, LyricsExport.Format.TXT_TIMED).endsWith(" 시간.txt"))
        assertFalse(LyricsExport.fileName(t.copy(title = "x".repeat(300)), synced, LyricsExport.Format.TXT).length > 120)
    }
}
