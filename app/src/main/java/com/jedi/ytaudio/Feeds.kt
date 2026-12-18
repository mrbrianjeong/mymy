package com.jedi.ytaudio

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.setValue
import org.json.JSONArray
import org.json.JSONObject

/** 홈 화면에 등록한 목록 하나(채널·재생목록·검색어) */
data class Feed(val kind: FeedSource.Kind, val target: String, val title: String, val avatar: String? = null) {
    /** 같은 목록인지 가리는 열쇠(주소 대소문자·중복 방지) */
    val key get() = kind.name + ":" + target.lowercase()
    val kindLabel get() = when (kind) { FeedSource.Kind.CHANNEL -> "채널"; FeedSource.Kind.PLAYLIST -> "재생목록"; FeedSource.Kind.SEARCH -> "검색어" }

    fun toJson(): JSONObject = JSONObject().put("kind", kind.name).put("target", target).put("title", title).put("avatar", avatar ?: "")
    companion object {
        fun fromJson(o: JSONObject) = Feed(FeedSource.Kind.valueOf(o.getString("kind")), o.getString("target"),
            o.optString("title"), o.optString("avatar").ifBlank { null })
    }
}

/** 홈 목록 한 페이지 */
class FeedPage(val title: String, val avatar: String?, val tracks: List<Track>, val more: (() -> ResultPage)?)

/**
 * 홈 화면 목록 저장소.
 * - 처음 실행하면 기본 목록(멜론, 엠넷)을 넣어 둔다.
 * - 각 목록의 첫 페이지를 저장해 두어 앱을 켜자마자 바로 보이고, 뒤에서 새로 고친다.
 * - 마지막으로 본 맨 위 영상을 기억해 새로 올라온 곡 수(NEW)를 센다.
 */
object Feeds {
    val DEFAULT_LINKS = listOf("https://youtube.com/@melonofficial", "https://youtube.com/@playmnet")
    const val CACHE_TTL_MS = 30 * 60 * 1000L

    val list = mutableStateListOf<Feed>()
    private var prefs: SharedPreferences? = null
    /** 테스트에서 바꿔 끼우는 시계/불러오기 */
    var clock: () -> Long = { System.currentTimeMillis() }
    var loader: (Feed) -> FeedPage = { f -> defaultLoad(f) }

    /** 노래만 보기: 1분 이하(쇼츠)·10분 넘는 영상(시상식 풀영상, 예능 클립 모음 등)을 숨김 */
    var songsOnly by androidx.compose.runtime.mutableStateOf(true)
        private set
    fun changeSongsOnly(v: Boolean) { songsOnly = v; prefs?.edit()?.putBoolean("songsOnly", v)?.apply() }
    fun visible(l: List<Track>) = if (!songsOnly) l else l.filter { it.duration == 0L || it.duration in 61..600 }

    fun init(c: Context) {
        val p = c.getSharedPreferences("feeds", Context.MODE_PRIVATE); prefs = p
        songsOnly = p.getBoolean("songsOnly", true)
        list.clear()
        val raw = p.getString("list", null)
        if (raw == null) {
            DEFAULT_LINKS.mapNotNull { parse(it) }.distinctBy { it.key }.forEach { list += it }
            save()
        } else runCatching { JSONArray(raw).let { a -> (0 until a.length()).forEach { list += Feed.fromJson(a.getJSONObject(it)) } } }
    }

    private fun save() { prefs?.edit()?.putString("list", JSONArray().apply { list.forEach { put(it.toJson()) } }.toString())?.apply() }

    /** 링크 또는 검색어 → 목록. 영상 하나짜리 링크 등은 null */
    fun parse(text: String): Feed? {
        val t = text.trim()
        if (t.isEmpty()) return null
        FeedSource.classify(t)?.let { (k, u) ->
            val name = if (k == FeedSource.Kind.CHANNEL) u.substringAfterLast('/') else "재생목록"
            return Feed(k, u, name)
        }
        if (YouTube.isUrl(t) || t.startsWith("http")) return null   // 영상 링크 등
        return Feed(FeedSource.Kind.SEARCH, t, t)
    }

    /** 추가. 이미 있으면 false */
    fun add(f: Feed): Boolean {
        if (list.any { it.key == f.key }) return false
        list += f; save(); return true
    }

    fun remove(key: String) {
        list.removeAll { it.key == key }; save()
        prefs?.edit()?.remove("cache_$key")?.remove("seen_$key")?.apply()
    }

    fun moveToFront(key: String) {
        val i = list.indexOfFirst { it.key == key }
        if (i > 0) { val f = list.removeAt(i); list.add(0, f); save() }
    }

    fun rename(key: String, title: String) {
        val i = list.indexOfFirst { it.key == key }
        if (i >= 0 && title.isNotBlank()) { list[i] = list[i].copy(title = title.trim()); save() }
    }

    /** 불러온 이름·사진으로 갱신(사용자가 이름을 바꾸지 않았을 때만 이름도) */
    fun updateMeta(key: String, title: String, avatar: String?) {
        val i = list.indexOfFirst { it.key == key }
        if (i < 0) return
        val f = list[i]
        val autoName = f.title.startsWith("@") || f.title == "재생목록" || f.title.isBlank()
        val n = f.copy(title = if (autoName && title.isNotBlank()) title else f.title, avatar = avatar ?: f.avatar)
        if (n != f) { list[i] = n; save() }
    }

    // ── 첫 페이지 저장 ──
    fun cached(key: String): Pair<Long, List<Track>>? = prefs?.getString("cache_$key", null)?.let { raw ->
        runCatching { JSONObject(raw).let { it.getLong("at") to Track.listFromJson(it.getJSONArray("tracks")) } }.getOrNull()
    }
    fun saveCache(key: String, tracks: List<Track>) {
        prefs?.edit()?.putString("cache_$key", JSONObject().put("at", clock()).put("tracks", Track.listToJson(tracks.take(60))).toString())?.apply()
    }
    fun isFresh(key: String) = cached(key)?.let { clock() - it.first < CACHE_TTL_MS } ?: false

    // ── 새 곡 세기 ──
    fun seenTop(key: String): String? = prefs?.getString("seen_$key", null)
    fun markSeen(key: String, tracks: List<Track>) { tracks.firstOrNull()?.let { prefs?.edit()?.putString("seen_$key", it.id)?.apply() } }

    /** 마지막으로 본 맨 위 곡 위에 새로 생긴 곡 수. 처음 보는 목록이면 0 */
    fun newCount(seen: String?, tracks: List<Track>): Int {
        if (seen == null || tracks.isEmpty()) return 0
        val i = tracks.indexOfFirst { it.id == seen }
        return if (i < 0) tracks.size else i
    }

    /** 여러 목록의 첫 페이지를 번갈아 섞기(모아보기) */
    fun interleave(pages: List<List<Track>>): List<Track> {
        val out = ArrayList<Track>(); val seen = HashSet<String>()
        val max = pages.maxOfOrNull { it.size } ?: 0
        for (i in 0 until max) for (p in pages) p.getOrNull(i)?.let { if (seen.add(it.id)) out += it }
        return out
    }

    private fun FeedSource.Item.track() = Track(id, title, channel, duration)
    private fun more(m: (() -> FeedSource.PageN)?): (() -> ResultPage)? = m?.let { f -> { f().let { ResultPage(it.items.map { i -> i.track() }, more(it.more)) } } }

    private fun defaultLoad(f: Feed): FeedPage = when (f.kind) {
        FeedSource.Kind.SEARCH -> YouTube.search(f.target).let { FeedPage(f.title, null, it.tracks.distinctBy { t -> t.id }, it.more) }
        else -> FeedSource.load(f.kind, f.target).let { p -> FeedPage(p.title, p.avatar, p.items.map { it.track() }, more(p.more)) }
    }
}
