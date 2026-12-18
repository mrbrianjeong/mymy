package com.jedi.ytaudio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** 홈 목록 링크 해석·새 곡 세기·모아보기 (일반 JVM) */
class FeedsTest {
    @Test fun classify_channelsAndPlaylists() {
        assertEquals(FeedSource.Kind.CHANNEL to "https://www.youtube.com/@melonofficial", FeedSource.classify("https://youtube.com/@melonofficial"))
        assertEquals(FeedSource.Kind.CHANNEL to "https://www.youtube.com/@playmnet", FeedSource.classify("https://m.youtube.com/@playmnet/videos?si=abc"))
        assertEquals(FeedSource.Kind.CHANNEL to "https://www.youtube.com/channel/UCweOkPb1wVVH0Q0Tlj4a5Pw", FeedSource.classify("youtube.com/channel/UCweOkPb1wVVH0Q0Tlj4a5Pw/featured"))
        assertEquals(FeedSource.Kind.PLAYLIST to "https://www.youtube.com/playlist?list=PLabc_DEF-1", FeedSource.classify("https://youtube.com/playlist?list=PLabc_DEF-1&si=x"))
        assertNull("영상 하나(재생목록 안)", FeedSource.classify("https://www.youtube.com/watch?v=abcdefghijk&list=PLabc"))
        assertNull(FeedSource.classify("https://youtu.be/abcdefghijk"))
    }

    @Test fun parse_linksKeywordsAndDuplicates() {
        assertEquals(FeedSource.Kind.CHANNEL, Feeds.parse("https://youtube.com/@playmnet")!!.kind)
        assertEquals("@playmnet", Feeds.parse("https://youtube.com/@playmnet")!!.title)
        assertEquals(Feeds.parse("https://youtube.com/@playmnet")!!.key, Feeds.parse("https://www.youtube.com/@PlayMnet")!!.key) // 같은 채널
        assertEquals(FeedSource.Kind.SEARCH, Feeds.parse("아이유 커버")!!.kind)
        assertNull(Feeds.parse("https://youtu.be/abcdefghijk"))
        assertNull(Feeds.parse("  "))
        // 사용자가 준 목록(엠넷 두 번) → 중복 없이 2개
        val links = listOf("https://youtube.com/@melonofficial", "https://youtube.com/@playmnet", "https://youtube.com/@playmnet")
        assertEquals(2, links.mapNotNull { Feeds.parse(it) }.distinctBy { it.key }.size)
    }

    @Test fun newCount_and_interleave() {
        val t = (1..5).map { Track("id$it", "곡$it", "c", 200) }
        assertEquals(0, Feeds.newCount(null, t))          // 처음 보는 목록
        assertEquals(2, Feeds.newCount("id3", t))          // 위에 2곡 새로
        assertEquals(5, Feeds.newCount("old", t))          // 본 곡이 밀려나 안 보임
        val a = listOf(Track("a1", "", "", 0), Track("a2", "", "", 0), Track("a3", "", "", 0))
        val b = listOf(Track("b1", "", "", 0), Track("a2", "", "", 0))
        assertEquals(listOf("a1", "b1", "a2", "a3"), Feeds.interleave(listOf(a, b)).map { it.id })
    }
}
