package com.jedi.ytaudio

import androidx.compose.ui.graphics.Color
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 가사 파싱·선택, 스킨 명암 검증(일반 JVM) */
class LyricsTest {
    /** 유튜브 자동 자막: 앞 줄을 반복하며 굴러가는 형식 */
    private val autoVtt = """
WEBVTT
Kind: captions
Language: ko

00:00:01.000 --> 00:00:03.000 align:start position:0%
<c>이런</c><00:00:01.500><c> 밤이면</c>

00:00:03.000 --> 00:00:03.010
이런 밤이면

00:00:03.010 --> 00:00:06.000
이런 밤이면
편지를<00:00:04.000><c> 써요</c>

00:00:06.000 --> 00:00:06.010
편지를 써요

00:00:06.010 --> 00:00:09.000
편지를 써요
[음악]
""".trimIndent()

    @Test fun vtt_rollingAutoCaptions_dedup() {
        val l = LyricsRepo.parseVtt(autoVtt)
        assertEquals(listOf("이런 밤이면", "편지를 써요"), l.map { it.text })
        assertEquals(listOf(1000L, 3010L), l.map { it.timeMs })
    }

    @Test fun vtt_manualCaptions_withEntities() {
        val v = "WEBVTT\n\n1\n00:00:10.500 --> 00:00:12.000\nRock &amp; roll\n\n2\n01:02:03.040 --> 01:02:05.000\n<i>끝</i>\n"
        val l = LyricsRepo.parseVtt(v)
        assertEquals(listOf(LyricLine(10_500, "Rock & roll"), LyricLine(3_723_040, "끝")), l)
    }

    @Test fun lrc_multipleTags_andTwoDigitFraction() {
        val l = LyricsRepo.parseLrc("[ar:IU]\n[00:27.93] 이 밤 그날의\n[01:02.5][02:10.00]후렴\n")
        assertEquals(listOf(27_930L, 62_500L, 130_000L), l.map { it.timeMs })
        assertEquals("후렴", l[2].text)
    }

    @Test fun indexAt_findsCurrentLine() {
        val ly = Lyrics(listOf(LyricLine(1000, "a"), LyricLine(5000, "b"), LyricLine(9000, "c")), true, "t")
        assertEquals(-1, ly.indexAt(500)); assertEquals(0, ly.indexAt(1000)); assertEquals(1, ly.indexAt(8999)); assertEquals(2, ly.indexAt(60_000))
        assertEquals(-1, ly.copy(synced = false).indexAt(5000))
    }

    @Test fun lrclib_durationMatch_isSynced_otherwisePlain() {
        val c = listOf(
            LyricsRepo.LrcCandidate("밤편지", "아이유", 253.0, "[00:10.00]이 밤 그날의\n[00:15.00]반딧불을", "이 밤 그날의\n반딧불을"),
            LyricsRepo.LrcCandidate("밤편지 (Live)", "아이유", 300.0, "[00:12.00]live", "live"),
        )
        val synced = LyricsRepo.pickLrclib(c, 255)!!
        assertTrue(synced.synced); assertEquals(10_000L, synced.lines[0].timeMs)
        val cover = LyricsRepo.pickLrclib(c, 297 + 20)!! // 커버라 길이가 다름 → 시간 없는 가사
        assertFalse(cover.synced); assertNull(cover.lines[0].timeMs); assertTrue(cover.note!!.contains("직접 스크롤"))
        assertNull(LyricsRepo.pickLrclib(emptyList(), 200))
    }

    /** 길이가 다른 영상: 시간 없는 가사가 먼저, '원곡 시간' 가사도 함께(직접 싱크 맞춤용). ±2초만 그대로 시간 가사 */
    @Test fun lrclibOptions_mismatchGivesPlainAndOriginalTiming() {
        val c = listOf(LyricsRepo.LrcCandidate("LOVE ATTACK", "RESCENE", 190.0, "[00:10.00]a\n[00:15.00]b", "a\nb"))
        val o = LyricsRepo.lrclibOptions(c, 213)
        assertEquals(2, o.size)
        assertFalse(o[0].synced)
        assertTrue(o[1].synced); assertTrue(o[1].label.contains("원곡 시간"))
        assertTrue(LyricsRepo.lrclibOptions(c, 191).single().synced)
        assertEquals(2, LyricsRepo.lrclibOptions(c, 194).size) // 4초 차이는 이제 맞지 않는 것으로 본다
    }

    @Test fun looksLive_detectsStageAndCovers() {
        assertTrue(LyricsRepo.looksLive("RESCENE (리센느) - 'LOVE ATTACK' Stage @ AAA 2026"))
        assertTrue(LyricsRepo.looksLive("[직캠] 리센느 LOVE ATTACK"))
        assertTrue(LyricsRepo.looksLive("밤편지 커버"))
        assertFalse(LyricsRepo.looksLive("아이유 - 밤편지 (Official Audio)"))
    }

    /** 무대 영상은 길이가 우연히 맞아도 영상 자체 자막(시간 정확)을 LRCLIB보다 먼저 */
    @Test fun findAll_liveVideo_prefersAutoSubtitleOverLrclib() {
        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n하나\n\n00:00:02.000 --> 00:00:03.000\n둘\n\n00:00:03.000 --> 00:00:04.000\n셋\n"
        val lrcJson = """[{"trackName":"LOVE ATTACK","artistName":"RESCENE","duration":213,"syncedLyrics":"[00:01.00]a\n[00:02.00]b","plainLyrics":"a\nb"}]"""
        LyricsRepo.httpGet = { url -> if ("lrclib" in url) lrcJson else vtt }
        LyricsRepo.captionSource = { emptyList() }
        LyricsRepo.subtitleSource = { listOf(SubtitleOption("ko", true, "u-auto")) }
        LyricsRepo.captionSource = { emptyList() }
        val live = LyricsRepo.findAll(Track("abcdefghijk", "RESCENE 'LOVE ATTACK' Stage", "STARNEWS", 213))
        assertEquals(listOf("유튜브 자동 자막", "LRCLIB"), live.map { it.source })
        val mv = LyricsRepo.findAll(Track("abcdefghijk", "RESCENE 'LOVE ATTACK' MV", "RESCENE", 213))
        assertEquals(listOf("LRCLIB", "유튜브 자동 자막"), mv.map { it.source })
    }

    /** 기본 자막 주소가 빈 내용을 주면(PO 토큰 요구) 유튜브 앱 방식 자막으로 다시 받는다 */
    @Test fun find_ccSubtitle_fallsBackToAppClient_whenBodyEmpty() {
        val xml = """<?xml version="1.0" encoding="utf-8" ?><transcript><text start="1.5" dur="2">이런 밤이면</text><text start="4.25" dur="2">편지를 써요 &amp;amp; 노래</text><text start="7" dur="1">[음악]</text><text start="8" dur="2">끝</text></transcript>"""
        LyricsRepo.subtitleSource = { listOf(SubtitleOption("ko", false, "np-ko")) }
        LyricsRepo.httpGet = { url -> if ("lrclib" in url) "[]" else "" }   // 빈 200 응답
        LyricsRepo.captionSource = { listOf(SubtitleOption("ko", false, "app-ko"), SubtitleOption("ko", true, "app-auto")) }
        LyricsRepo.captionDownload = { url -> if (url == "app-ko") xml else null }
        val t = Track("abcdefghijk", "RESCENE 'LOVE ATTACK' Stage", "STARNEWS", 213)
        val ly = LyricsRepo.find(t)!!
        assertEquals("유튜브 자막", ly.source)
        assertEquals(listOf(LyricLine(1500, "이런 밤이면"), LyricLine(4250, "편지를 써요 & 노래"), LyricLine(8000, "끝")), ly.lines)
        assertTrue(LyricsRepo.diag[t.id]!!.contains("앱 방식"))
    }

    @Test fun ytCaptions_parsePlayerResponse_and_srv3() {
        val json = """{"playabilityStatus":{"status":"OK"},"captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[
            {"baseUrl":"https://www.youtube.com/api/timedtext?v=x&lang=ko","name":{"runs":[{"text":"한국어"}]},"languageCode":"ko"},
            {"baseUrl":"https://www.youtube.com/api/timedtext?v=x&lang=en&kind=asr","name":{"simpleText":"영어 (자동 생성됨)"},"languageCode":"en","kind":"asr"}]}}}"""
        val (tr, st) = YtCaptions.parseTracks(json)
        assertEquals("OK", st)
        assertEquals(listOf("ko" to false, "en" to true), tr.map { it.lang to it.auto })
        assertEquals("한국어", tr[0].name)
        assertEquals("LOGIN_REQUIRED", YtCaptions.parseTracks("""{"playabilityStatus":{"status":"LOGIN_REQUIRED"}}""").second)
        val srv3 = """<timedtext format="3"><body><p t="1200" d="900"><s>Hello</s><s t="300"> world</s></p><p t="2500" d="10">
</p><p t="3000" d="900">it&#39;s me</p></body></timedtext>"""
        assertEquals(listOf(1200L to "Hello world", 3000L to "it's me"), YtCaptions.parseTimedText(srv3))
    }

    @Test fun ytCaptions_download_triesVttThenXml() {
        val asked = ArrayList<String>()
        YtCaptions.get = { u, _ -> asked += u; if (u.endsWith("fmt=vtt")) "" else "<transcript><text start=\"1\">a</text></transcript>" }
        val b = YtCaptions.download("https://www.youtube.com/api/timedtext?v=x&lang=ko&fmt=srv3")!!
        assertTrue(b.contains("<text"))
        assertEquals("https://www.youtube.com/api/timedtext?v=x&lang=ko&fmt=vtt", asked[0])
        assertEquals("https://www.youtube.com/api/timedtext?v=x&lang=ko", asked[1])
    }

    /** 가사와 자막을 모두 가져와 고를 수 있게: CC 여러 언어 + 자동 자막 + LRCLIB */
    @Test fun findAll_returnsLyricsAndAllSubtitles() {
        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n하나\n\n00:00:02.000 --> 00:00:03.000\n둘\n\n00:00:03.000 --> 00:00:04.000\n셋\n"
        val lrcJson = """[{"trackName":"LOVE ATTACK","artistName":"RESCENE","duration":190,"syncedLyrics":"[00:01.00]a\n[00:02.00]b","plainLyrics":"a\nb"}]"""
        val asked = ArrayList<String>()
        LyricsRepo.httpGet = { url -> asked += url; if ("lrclib" in url) (if ("track_name" in url) lrcJson else "[]") else vtt }
        LyricsRepo.captionSource = { emptyList() }
        LyricsRepo.subtitleSource = { listOf(SubtitleOption("en", false, "u-en"), SubtitleOption("ko", false, "u-ko"), SubtitleOption("ja", false, "u-ja"), SubtitleOption("ko", true, "u-auto")) }
        val all = LyricsRepo.findAll(Track("abcdefghijk", "RESCENE (리센느) - 'LOVE ATTACK' Stage @ 2026 AAA", "스타뉴스 STARNEWS", 213))
        assertEquals(listOf("CC 한국어", "자동 자막", "CC 영어", "CC 일본어", "가사 (시간 없음)", "가사 · 원곡 시간"), all.map { it.chip })
        // 무대 정보를 지운 검색어, 가수/곡명으로 다시 찾기
        assertTrue(asked.any { "q=RESCENE+-+LOVE+ATTACK" in it })
        assertTrue(asked.any { "track_name=LOVE+ATTACK&artist_name=RESCENE" in it })
    }

    @Test fun cleanQuery_removesNoise() {
        assertEquals("존박이 부르는 아이유 밤편지", LyricsRepo.cleanQuery("[COVER] 존박이 부르는 아이유 '밤편지' 커버🌙", "존박 John Park")
            .replace(" 존박 John Park", ""))
        assertEquals("Hype Boy piano NewJeans", LyricsRepo.cleanQuery("Hype Boy piano cover (Official Audio)", "NewJeans"))
    }

    /** 찾는 순서: 사람이 단 한국어 자막 → LRCLIB 시간 가사 → 자동 자막 → LRCLIB 일반 가사 */
    @Test fun find_prefersManualSubtitle_thenLrclibSynced_thenAuto() {
        val t = Track("abcdefghijk", "밤편지", "아이유", 253)
        val vtt = "WEBVTT\n\n00:00:01.000 --> 00:00:02.000\n하나\n\n00:00:02.000 --> 00:00:03.000\n둘\n\n00:00:03.000 --> 00:00:04.000\n셋\n"
        val lrcJson = """[{"trackName":"밤편지","artistName":"아이유","duration":253,"syncedLyrics":"[00:01.00]a\n[00:02.00]b","plainLyrics":"a\nb"}]"""
        LyricsRepo.httpGet = { url -> when { "lrclib" in url -> lrcJson; else -> vtt } }
        LyricsRepo.captionSource = { emptyList() }

        LyricsRepo.subtitleSource = { listOf(SubtitleOption("en", false, "u-en"), SubtitleOption("ko", false, "u-ko"), SubtitleOption("ko", true, "u-auto")) }
        assertEquals("유튜브 자막", LyricsRepo.find(t)!!.source)

        LyricsRepo.subtitleSource = { listOf(SubtitleOption("ko", true, "u-auto")) }
        assertEquals("LRCLIB", LyricsRepo.find(t)!!.source)

        LyricsRepo.httpGet = { url -> if ("lrclib" in url) "[]" else vtt }
        assertEquals("유튜브 자동 자막", LyricsRepo.find(t)!!.source)

        LyricsRepo.subtitleSource = { emptyList() }
        assertNull(LyricsRepo.find(t))
    }

    @Test fun skins_areReadable() {
        for (k in Skins.ALL) {
            assertTrue("${k.name}: 본문 글씨 명암비 ${Skins.contrast(k.text, k.bg)}", Skins.contrast(k.text, k.bg) >= 7.0)
            assertTrue("${k.name}: 보조 글씨 명암비 ${Skins.contrast(k.sub, k.bg)}", Skins.contrast(k.sub, k.bg) >= 4.5)
            assertTrue("${k.name}: 카드 위 글씨", Skins.contrast(k.text, k.panel) >= 7.0)
            assertTrue("${k.name}: 강조색 구분", Skins.contrast(k.accent, k.bg) >= 2.5)
            assertNotNull(k.onAccent)
        }
        // 밝은 강조색(그린) 위에는 어두운 글씨
        assertEquals(Color(0xFF111111), Skins.ALL.first { it.name == "포레스트" }.onAccent)
    }
}
