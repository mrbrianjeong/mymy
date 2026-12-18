package com.jedi.ytaudio

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URLEncoder
import kotlin.math.abs

/** 가사 한 줄. timeMs가 null이면 시간 정보 없는 가사 */
data class LyricLine(val timeMs: Long?, val text: String)

data class Lyrics(val lines: List<LyricLine>, val synced: Boolean, val source: String, val note: String? = null, val lang: String? = null) {
    /** 출처 이름(목록·싱크 저장용) */
    val label get() = source + (lang?.let { " ($it)" } ?: "") + (if (synced) "" else " (시간 없음)") + (if (note?.startsWith("원곡 시간") == true) " · 원곡 시간" else "")
    /** 화면의 짧은 버튼 이름 */
    val chip get() = when {
        source == "유튜브 자막" -> "CC " + langName(lang)
        source == "유튜브 자동 자막" -> "자동 자막"
        note?.startsWith("원곡 시간") == true -> "가사 · 원곡 시간"
        !synced -> "가사 (시간 없음)"
        source == "LRCLIB" -> "가사"
        else -> source
    }
    companion object {
        fun langName(l: String?) = when {
            l == null -> ""
            l.startsWith("ko") -> "한국어"; l.startsWith("en") -> "영어"; l.startsWith("ja") -> "일본어"
            l.startsWith("zh") -> "중국어"; l.startsWith("es") -> "스페인어"; l.startsWith("de") -> "독일어"
            l.startsWith("fr") -> "프랑스어"; l.startsWith("pt") -> "포르투갈어"; l.startsWith("vi") -> "베트남어"
            l.startsWith("th") -> "태국어"; l.startsWith("id") -> "인도네시아어"
            else -> l
        }
    }
    /** 재생 위치에 해당하는 줄(시간 가사만). 첫 줄 전이면 -1 */
    fun indexAt(positionMs: Long): Int {
        if (!synced) return -1
        var lo = 0; var hi = lines.size - 1; var ans = -1
        while (lo <= hi) {
            val mid = (lo + hi) / 2
            if ((lines[mid].timeMs ?: 0) <= positionMs) { ans = mid; lo = mid + 1 } else hi = mid - 1
        }
        return ans
    }
}

/** 자막/가사 원본 한 개(유튜브 자막 목록 등) */
data class SubtitleOption(val lang: String, val auto: Boolean, val url: String)

/**
 * 가사 가져오기.
 * 1) 유튜브 영상의 자막(사람이 단 자막 → 한국어 우선) — 그 영상의 재생 시간과 정확히 맞는다
 * 2) LRCLIB(공개 가사 DB, lrclib.net)의 시간 가사 — 곡 길이가 거의 같을 때만 시간 동기
 * 3) 유튜브 자동 생성 자막
 * 4) LRCLIB 일반 가사(시간 없음, 손으로 스크롤)
 */
object LyricsRepo {
    sealed class State {
        data object Loading : State()
        /** lyrics: 지금 보여줄 가사, all: 고를 수 있는 다른 출처들(같은 것 포함) */
        data class Ready(val lyrics: Lyrics, val all: List<Lyrics> = listOf(lyrics)) : State()
        data object NotFound : State()
        data class Failed(val message: String) : State()
    }

    val states = mutableStateMapOf<String, State>()

    // ───── 싱크 보정(곡·출처마다 밀리초, 양수면 가사를 늦게) ─────
    val offsets = mutableStateMapOf<String, Long>()
    private var prefs: SharedPreferences? = null
    fun init(c: Context) {
        prefs = c.getSharedPreferences("lyrics_sync", Context.MODE_PRIVATE)
        prefs!!.all.forEach { (k, v) -> (v as? Long)?.let { offsets[k] = it } }
    }
    fun offsetKey(t: Track, ly: Lyrics) = t.id + "|" + ly.label
    fun offsetOf(t: Track, ly: Lyrics): Long = offsets[offsetKey(t, ly)] ?: 0L
    fun setOffset(t: Track, ly: Lyrics, ms: Long) {
        val k = offsetKey(t, ly); val v = ms.coerceIn(-600_000L, 600_000L)
        if (v == 0L) offsets.remove(k) else offsets[k] = v
        prefs?.edit()?.apply { if (v == 0L) remove(k) else putLong(k, v) }?.apply()
    }

    /** 다른 출처로 바꾸기 */
    fun choose(t: Track, ly: Lyrics) {
        val st = states[t.id] as? State.Ready ?: return
        states[t.id] = st.copy(lyrics = ly)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** 테스트·외부에서 바꿔 끼울 수 있는 데이터 원천 */
    var subtitleSource: (String) -> List<SubtitleOption> = { YouTube.subtitles(it) }
    /** 유튜브 앱 방식(InnerTube)으로 받은 자막 목록 — 위 목록의 주소가 비어 있을 때 대신 */
    var captionSource: (String) -> List<SubtitleOption> = { id -> YtCaptions.tracks(id).map { SubtitleOption(it.lang, it.auto, it.url) } }
    var captionDownload: (String) -> String? = { YtCaptions.download(it) }
    /** 곡별 '어떻게 찾았나' 설명(가사 없을 때 이유 보여주기) */
    val diag = mutableStateMapOf<String, String>()
    var httpGet: (String) -> String? = { url ->
        HttpDownloader.client.newCall(okhttp3.Request.Builder().url(url).header("User-Agent", "MyMy/1.0 (https://github.com/mrbrianjeong/mymy)").build())
            .execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }

    fun load(t: Track, force: Boolean = false) {
        val cur = states[t.id]
        if (!force && (cur is State.Loading || cur is State.Ready || cur is State.NotFound)) return
        states[t.id] = State.Loading
        scope.launch {
            val st = runCatching { findAll(t) }.fold({ if (it.isEmpty()) State.NotFound else State.Ready(it.first(), it) }, { State.Failed(it.message ?: "오류") })
            withContext(Dispatchers.Main) { states[t.id] = st }
        }
    }

    /** 가장 알맞은 가사 하나 */
    fun find(t: Track): Lyrics? = findAll(t).firstOrNull()

    /** 무대·라이브·커버·직캠처럼 원곡과 박자/전주가 다른 영상인지 */
    fun looksLive(title: String): Boolean =
        Regex("""(?i)(\blive\b|stage|무대|라이브|직캠|fancam|fan cam|cover|커버|교차편집|concert|콘서트|performance|퍼포먼스|버스킹|busking|\s@\s)""").containsMatchIn(title)

    /**
     * 고를 수 있는 가사 전부를 좋은 순서로.
     * 사람이 단 자막(영상과 시간이 정확) → LRCLIB 시간 가사(길이 ±2초, 원곡 영상일 때만) → 자동 자막(영상과 시간 정확)
     * → LRCLIB 시간 없는 가사 → LRCLIB 원곡 시간 가사(싱크 직접 맞춤용)
     */
    fun findAll(t: Track): List<Lyrics> {
        val notes = ArrayList<String>()
        val subsR = if (t.isLocalOnly) Result.success(emptyList()) else runCatching { subtitleSource(t.videoId) }
        val subs = subsR.getOrDefault(emptyList())
        notes += "기본 자막 목록 " + (subsR.exceptionOrNull()?.let { "실패(${it.javaClass.simpleName})" } ?: "${subs.size}개" + langs(subs))
        // 앱 방식 자막 목록은 필요할 때 한 번만
        val app by lazy {
            if (t.isLocalOnly) emptyList() else runCatching { captionSource(t.videoId) }.getOrDefault(emptyList())
                .also { notes += "앱 방식 자막 목록 ${it.size}개" + langs(it) + (YtCaptions.lastNote.takeIf { n -> n.isNotBlank() }?.let { n -> " [$n]" } ?: "") }
        }
        fun get(auto: Boolean, lang: String?): Lyrics? {
            fun pick(l: List<SubtitleOption>) = l.filter { it.auto == auto }.let { c -> if (lang == null) pickSubtitle(c) else c.firstOrNull { it.lang == lang } }
            val kind = if (auto) "자동" else "CC"
            pick(subs)?.let { o ->
                runCatching { fromSubtitle(o, auto, httpGet) }.getOrNull()?.let { return it }
                notes += "$kind 자막(${o.lang}) 내용 비어 있음 → 앱 방식으로 다시"
            }
            pick(app)?.let { o ->
                runCatching { fromSubtitle(o, auto, captionDownload) }.getOrNull()?.let { return it }
                notes += "$kind 자막(${o.lang}) 앱 방식도 실패"
            }
            return null
        }
        // 사람이 단 자막(CC): 한국어 먼저, 다른 언어도 최대 3개까지 모두
        val manualLangs = (subs + (if (subs.none { !it.auto }) app else emptyList())).filter { !it.auto }.map { it.lang }.distinct()
            .sortedBy { if (it.startsWith("ko")) 0 else if (it.startsWith("en")) 1 else 2 }.take(3)
        val manuals = manualLangs.mapNotNull { get(false, it) }
        val auto = get(true, null)
        val lrc = runCatching { lrclibAll(t) }.getOrDefault(emptyList())
        val strict = lrc.firstOrNull { it.synced && it.note?.startsWith("원곡 시간") != true }
        val rest = lrc.filter { it !== strict }
        val live = looksLive(t.title)
        val out = ArrayList<Lyrics>()
        manuals.firstOrNull()?.let(out::add)
        if (strict != null && !live) out += strict
        auto?.let(out::add)
        if (strict != null && live) out += strict
        out += manuals.drop(1)
        out += rest
        notes += "LRCLIB 가사 ${lrc.size}개"
        diag[t.id] = notes.joinToString(" · ")
        return out.distinctBy { it.label + it.lines.size }
    }

    fun pickSubtitle(opts: List<SubtitleOption>): SubtitleOption? =
        opts.firstOrNull { it.lang.startsWith("ko") } ?: opts.firstOrNull()

    private fun langs(l: List<SubtitleOption>) = if (l.isEmpty()) "" else l.joinToString(",", "(", ")") { it.lang + if (it.auto) "-자동" else "" }

    /** 자막 본문(VTT 또는 유튜브 XML) → 가사 줄 */
    fun parseCaptions(body: String): List<LyricLine> =
        if ("-->" in body) parseVtt(body)
        else YtCaptions.parseTimedText(body).map { LyricLine(it.first, it.second) }
            .fold(ArrayList<LyricLine>()) { acc, l -> if (acc.lastOrNull()?.text != l.text) acc += l; acc }
            .filter { !it.text.matches(Regex("""^\[(음악|Music|박수|Applause)]$""")) }

    private fun fromSubtitle(o: SubtitleOption, auto: Boolean, fetch: (String) -> String?): Lyrics? {
        val body = fetch(o.url) ?: return null
        val lines = parseCaptions(body)
        if (lines.size < 3) return null
        return Lyrics(lines, synced = true, source = if (auto) "유튜브 자동 자막" else "유튜브 자막", lang = o.lang.ifBlank { null },
            note = if (auto) "자동 생성 자막이라 가사와 다를 수 있습니다" else null)
    }

    // ───── LRCLIB ─────
    data class LrcCandidate(val track: String, val artist: String, val durationSec: Double?, val synced: String?, val plain: String?)

    /** LRCLIB 검색 주소들(앞에서부터 시도, 결과가 나오면 멈춤) */
    fun lrclibUrls(t: Track): List<String> {
        fun enc(x: String) = URLEncoder.encode(x, "UTF-8")
        val q = cleanQuery(t.title, t.channel)
        val title = cleanQuery(t.title, "")
        val out = ArrayList<String>()
        if (q.isNotBlank()) out += "https://lrclib.net/api/search?q=" + enc(q)
        // "가수 - 곡" 형태면 곡명/가수로 따로
        title.split(" - ", limit = 2).takeIf { it.size == 2 && it.all { p -> p.isNotBlank() } }?.let { (a, b) ->
            out += "https://lrclib.net/api/search?track_name=" + enc(b.trim()) + "&artist_name=" + enc(a.trim())
            out += "https://lrclib.net/api/search?q=" + enc(b.trim())
        }
        if (title.isNotBlank() && title != q) out += "https://lrclib.net/api/search?q=" + enc(title)
        return out.distinct()
    }

    private fun lrclibAll(t: Track): List<Lyrics> {
        for (u in lrclibUrls(t)) {
            val c = runCatching { httpGet(u)?.let(::parseLrclib) }.getOrNull().orEmpty()
            if (c.isNotEmpty()) return lrclibOptions(c, t.duration)
        }
        return emptyList()
    }

    private fun parseLrclib(body: String): List<LrcCandidate> {
        val arr = org.json.JSONArray(body)
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            LrcCandidate(o.optString("trackName"), o.optString("artistName"),
                if (o.isNull("duration")) null else o.optDouble("duration"),
                o.optString("syncedLyrics").takeIf { it.isNotBlank() && it != "null" },
                o.optString("plainLyrics").takeIf { it.isNotBlank() && it != "null" })
        }.filter { it.synced != null || it.plain != null }
    }

    /** 첫 번째 LRCLIB 가사(테스트·호환용) */
    fun pickLrclib(cands: List<LrcCandidate>, durationSec: Long): Lyrics? = lrclibOptions(cands, durationSec).firstOrNull()

    /**
     * LRCLIB 후보 → 가사 목록.
     * 곡 길이가 ±2초 안이면 시간 가사(그대로 맞음). 아니면 시간 없는 가사를 먼저 주고,
     * '원곡 시간' 가사도 함께 준다(사용자가 싱크를 직접 맞춰 쓸 수 있게).
     */
    fun lrclibOptions(cands: List<LrcCandidate>, durationSec: Long): List<Lyrics> {
        if (cands.isEmpty()) return emptyList()
        val out = ArrayList<Lyrics>()
        val byDur = cands.filter { it.synced != null }.sortedBy { c -> if (durationSec > 0 && c.durationSec != null) abs(c.durationSec - durationSec) else 9e9 }
        val exact = byDur.firstOrNull { durationSec > 0 && it.durationSec != null && abs(it.durationSec - durationSec) <= 2.0 }
        exact?.let { c -> parseLrc(c.synced!!).takeIf { it.isNotEmpty() }?.let { out += Lyrics(it, true, "LRCLIB", "${c.artist} - ${c.track}") } }
        if (exact == null) {
            val c = cands.firstOrNull { it.plain != null || it.synced != null }
            if (c != null) {
                val lines = c.plain?.lines()?.map { LyricLine(null, it.trim()) }
                    ?: parseLrc(c.synced!!).map { LyricLine(null, it.text) }
                out += Lyrics(lines, synced = false, source = "LRCLIB",
                    note = "${c.artist} - ${c.track} · 원곡 가사(재생 시간과 맞지 않아 직접 스크롤)")
            }
            byDur.firstOrNull()?.let { c -> parseLrc(c.synced!!).takeIf { it.isNotEmpty() }?.let {
                out += Lyrics(it, true, "LRCLIB", "원곡 시간 — ${c.artist} - ${c.track} · 싱크 조절로 맞춰 쓰세요") } }
        }
        return out
    }

    /** "[COVER] 존박이 부르는 아이유 '밤편지' 커버🌙" → "존박이 부르는 아이유 밤편지" 처럼 검색어 정리 */
    fun cleanQuery(title: String, channel: String): String {
        var s = title
            .replace(Regex("""\[[^]]*]|\([^)]*\)|【[^】]*】|<[^>]*>"""), " ")
            .replace(Regex("""\s@.*$"""), " ") // "… @ 2026 AAA" 같은 무대 정보
            .replace(Regex("""(?i)\b(official|mv|m/v|audio|lyrics?|video|live|cover|ver\.?|version|hd|4k|teaser|stage|special|performance|fancam|focus|full|clip)\b"""), " ")
            .replace(Regex("""(커버|가사|라이브|뮤직비디오|공식|풀버전|고음질|노래방|무대|직캠|교차편집|스페셜|최초공개|컴백)"""), " ")
            .replace(Regex("""[|/•·~'"’‘“”#🌙✨❤️]"""), " ")
            .replace(Regex("""\s+"""), " ").trim()
        if (s.length < 2) s = title
        val artistLike = channel.replace(Regex("""(?i)\s*(official|vevo|- topic|topic|tv|music|channel|채널)\s*"""), " ").trim()
        return if (channel.isNotBlank() && artistLike.isNotBlank() && !s.contains(artistLike, true) && artistLike.length <= 20 && " - " !in s) "$s $artistLike".trim() else s
    }

    // ───── 파서 ─────
    private val TS = Regex("""(?:(\d+):)?(\d{1,2}):(\d{2})[.,](\d{1,3})""")
    private fun ts(m: MatchResult): Long {
        val (h, mm, ss, ms) = m.destructured
        return ((h.toLongOrNull() ?: 0) * 3600 + mm.toLong() * 60 + ss.toLong()) * 1000 + ms.padEnd(3, '0').take(3).toLong()
    }

    /**
     * WebVTT → 가사 줄. 유튜브 자동 자막은 앞 줄을 반복하며 굴러가므로(롤링) 각 큐의 마지막 줄만 쓰고
     * 연속 중복은 버린다. <c>, <00:00:01.000> 같은 태그도 지운다.
     */
    fun parseVtt(vtt: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        val blocks = vtt.replace("\r", "").split(Regex("""\n\s*\n"""))
        for (b in blocks) {
            val lines = b.lines()
            val ti = lines.indexOfFirst { "-->" in it }
            if (ti < 0) continue
            val m = TS.find(lines[ti].substringBefore("-->")) ?: continue
            val text = lines.drop(ti + 1)
                .map { it.replace(Regex("""<[^>]+>"""), "").replace("&amp;", "&").replace("&nbsp;", " ").replace("&#39;", "'").trim() }
                .filter { it.isNotEmpty() }
            val last = text.lastOrNull() ?: continue
            if (out.lastOrNull()?.text == last) continue
            out += LyricLine(ts(m), last)
        }
        return out.filter { it.text.isNotBlank() && !it.text.matches(Regex("""^\[(음악|Music|박수|Applause)]$""")) }
    }

    /** LRC "[01:02.34]가사" → 줄(한 줄에 시간이 여러 개면 각각) */
    fun parseLrc(lrc: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        val tag = Regex("""\[(\d{1,3}):(\d{2})(?:[.:](\d{1,3}))?]""")
        for (raw in lrc.lines()) {
            val tags = tag.findAll(raw).toList()
            if (tags.isEmpty()) continue
            val text = raw.substring(tags.last().range.last + 1).trim()
            for (t in tags) {
                val (m, s, f) = t.destructured
                out += LyricLine((m.toLong() * 60 + s.toLong()) * 1000 + (f.ifEmpty { "0" }.padEnd(3, '0').take(3).toLong()), text)
            }
        }
        return out.sortedBy { it.timeMs }
    }
}
