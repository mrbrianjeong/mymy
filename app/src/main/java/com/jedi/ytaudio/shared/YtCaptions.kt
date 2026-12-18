package com.jedi.ytaudio

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 유튜브 자막(CC) 직접 가져오기.
 *
 * 웹 플레이어가 주는 자막 주소(…&exp=xpe)는 요즘 'PO 토큰'이 없으면 빈 내용을 돌려준다.
 * 그래서 안드로이드/아이폰 유튜브 앱이 쓰는 방식(InnerTube player)으로 자막 목록을 다시 받아
 * 그 주소로 내려받는다(youtube-transcript-api 등 공개 도구들이 쓰는 방법).
 * 안드로이드 의존성이 없어 CI 확인 프로그램(probe)에서도 그대로 쓴다.
 */
object YtCaptions {
    data class Track(val lang: String, val auto: Boolean, val url: String, val name: String)

    private val client = OkHttpClient.Builder().connectTimeout(15, TimeUnit.SECONDS).readTimeout(20, TimeUnit.SECONDS).build()

    /** (url, json, headers) → 응답 본문. 테스트에서 바꿔 끼움 */
    var post: (String, String, Map<String, String>) -> String? = { url, json, headers ->
        val b = okhttp3.Request.Builder().url(url).post(json.toRequestBody("application/json".toMediaType()))
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }
    var get: (String, Map<String, String>) -> String? = { url, headers ->
        val b = okhttp3.Request.Builder().url(url)
        headers.forEach { (k, v) -> b.header(k, v) }
        client.newCall(b.build()).execute().use { r -> if (r.isSuccessful) r.body?.string() else null }
    }

    private class Client(val name: String, val id: String, val version: String, val ua: String, val extra: Map<String, Any>)
    private val CLIENTS = listOf(
        Client("ANDROID", "3", "20.10.38", "com.google.android.youtube/20.10.38 (Linux; U; Android 14) gzip",
            mapOf("androidSdkVersion" to 34, "osName" to "Android", "osVersion" to "14")),
        Client("IOS", "5", "20.10.4", "com.google.ios.youtube/20.10.4 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)",
            mapOf("deviceMake" to "Apple", "deviceModel" to "iPhone16,2", "osName" to "iPhone", "osVersion" to "18.3.2.22D82")),
    )

    /** 마지막 시도 결과(화면에 이유를 보여주기 위함) */
    @Volatile var lastNote: String = ""

    /** 영상의 자막 목록. 여러 앱 방식으로 차례로 시도 */
    fun tracks(videoId: String): List<Track> {
        val notes = ArrayList<String>()
        for (c in CLIENTS) {
            val r = runCatching { tracksWith(c, videoId) }
            r.getOrNull()?.let { (list, status) ->
                if (list.isNotEmpty()) { lastNote = "${c.name}: 자막 ${list.size}개"; return list }
                notes += "${c.name}: $status"
            } ?: run { notes += "${c.name}: ${r.exceptionOrNull()?.javaClass?.simpleName}" }
        }
        lastNote = notes.joinToString(", ")
        return emptyList()
    }

    private fun tracksWith(c: Client, videoId: String): Pair<List<Track>, String> {
        val client = JSONObject().put("clientName", c.name).put("clientVersion", c.version).put("hl", "ko").put("gl", "KR")
        c.extra.forEach { (k, v) -> client.put(k, v) }
        val body = JSONObject().put("context", JSONObject().put("client", client)).put("videoId", videoId)
            .put("contentCheckOk", true).put("racyCheckOk", true).toString()
        val res = post("https://www.youtube.com/youtubei/v1/player?prettyPrint=false", body, mapOf(
            "User-Agent" to c.ua, "X-YouTube-Client-Name" to c.id, "X-YouTube-Client-Version" to c.version,
            "Origin" to "https://www.youtube.com")) ?: return emptyList<Track>() to "응답 없음"
        return parseTracks(res)
    }

    /** player 응답(JSON) → 자막 목록 + 상태 */
    fun parseTracks(json: String): Pair<List<Track>, String> {
        val o = JSONObject(json)
        val status = o.optJSONObject("playabilityStatus")?.optString("status") ?: "?"
        val arr = o.optJSONObject("captions")?.optJSONObject("playerCaptionsTracklistRenderer")?.optJSONArray("captionTracks")
            ?: return emptyList<Track>() to (if (status == "OK") "자막 없음" else status)
        val out = (0 until arr.length()).mapNotNull { i ->
            val t = arr.getJSONObject(i)
            val url = t.optString("baseUrl").takeIf { it.isNotBlank() } ?: return@mapNotNull null
            val name = t.optJSONObject("name")?.let { n -> n.optString("simpleText").ifBlank { n.optJSONArray("runs")?.optJSONObject(0)?.optString("text") ?: "" } } ?: ""
            Track(t.optString("languageCode"), t.optString("kind") == "asr", url, name)
        }
        return out to status
    }

    /** 자막 주소 → (시작ms, 글) 목록. VTT로 먼저, 비어 있으면 기본(XML) 형식으로 */
    fun download(url: String): String? {
        val base = url.replace(Regex("""&fmt=[^&]*"""), "")
        val h = mapOf("User-Agent" to CLIENTS[0].ua)
        for (u in listOf("$base&fmt=vtt", base, "$base&fmt=srv3")) {
            val b = runCatching { get(u, h) }.getOrNull()
            if (!b.isNullOrBlank() && (b.contains("-->") || b.contains("<text") || b.contains("<p "))) return b
        }
        return null
    }

    private fun unescape(s: String): String {
        var x = s
        repeat(2) {
            x = x.replace("&amp;", "&").replace("&#39;", "'").replace("&quot;", "\"").replace("&lt;", "<").replace("&gt;", ">")
                .replace(Regex("""&#(\d+);""")) { m -> m.groupValues[1].toInt().toChar().toString() }
        }
        return x
    }

    /** 유튜브 timedtext XML 두 형식: <text start="1.2" dur="..">글</text>, srv3 <p t="1200" d="..">글</p> */
    fun parseTimedText(xml: String): List<Pair<Long, String>> {
        val out = ArrayList<Pair<Long, String>>()
        Regex("""<text\b[^>]*\bstart="([\d.]+)"[^>]*>(.*?)</text>""", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { m ->
            out += (m.groupValues[1].toDouble() * 1000).toLong() to m.groupValues[2]
        }
        if (out.isEmpty()) Regex("""<p\b[^>]*\bt="(\d+)"[^>]*>(.*?)</p>""", RegexOption.DOT_MATCHES_ALL).findAll(xml).forEach { m ->
            out += m.groupValues[1].toLong() to m.groupValues[2]
        }
        return out.map { (t, raw) -> t to unescape(raw.replace(Regex("""<[^>]+>"""), "")).replace(Regex("""\s+"""), " ").trim() }
            .filter { it.second.isNotEmpty() }
    }
}
