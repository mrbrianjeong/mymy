package com.jedi.ytaudio

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.StreamingService
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"

/** 곡 하나 */
data class Track(val id: String, val title: String, val channel: String, val duration: Long) {
    /** 편집본은 id가 "영상id~타임스탬프" 형태 */
    val videoId get() = id.substringBefore('~')
    val isEdit get() = id.contains('~')
    /** 휴대폰 폴더에서 찾았지만 어느 영상인지 모르는 파일(썸네일·스트리밍 없음) */
    val isLocalOnly get() = id.startsWith("file~")
    val thumb get() = if (isLocalOnly) "" else "https://i.ytimg.com/vi/$videoId/mqdefault.jpg"
    val thumbHq get() = if (isLocalOnly) "" else "https://i.ytimg.com/vi/$videoId/hqdefault.jpg"

    fun toMediaItem(): MediaItem = MediaItem.Builder()
        .setMediaId(id)
        .setUri(streamUri(id))
        .setMediaMetadata(
            MediaMetadata.Builder()
                .setTitle(title)
                .setArtist(channel)
                .setArtworkUri(if (isLocalOnly) null else Uri.parse(thumbHq))
                .setExtras(Bundle().apply { putLong("duration", duration) })
                .build()
        ).build()

    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title).put("channel", channel).put("duration", duration)

    companion object {
        const val HOST = "ytaudio.local"
        fun streamUri(id: String): Uri = Uri.parse("https://$HOST/$id")

        fun fromMediaItem(m: MediaItem) = Track(
            id = m.mediaId,
            title = m.mediaMetadata.title?.toString() ?: m.mediaId,
            channel = m.mediaMetadata.artist?.toString() ?: "",
            duration = m.mediaMetadata.extras?.getLong("duration") ?: 0L,
        )

        fun fromJson(o: JSONObject) = Track(o.getString("id"), o.optString("title"), o.optString("channel"), o.optLong("duration"))
        fun listToJson(l: List<Track>) = JSONArray().apply { l.forEach { put(it.toJson()) } }
        fun listFromJson(a: JSONArray) = (0 until a.length()).map { fromJson(a.getJSONObject(it)) }
    }
}

/** 검색 결과 한 페이지. more가 null이면 마지막 페이지 */
class ResultPage(val tracks: List<Track>, val more: (() -> ResultPage)?)

/** NewPipeExtractor가 쓰는 HTTP 구현 */
object HttpDownloader : Downloader() {
    val client: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    override fun execute(request: Request): Response {
        val data = request.dataToSend()
        val method = request.httpMethod()
        val body = when {
            data != null -> data.toRequestBody()
            method == "POST" || method == "PUT" -> ByteArray(0).toRequestBody()
            else -> null
        }
        val b = okhttp3.Request.Builder().url(request.url()).method(method, body).header("User-Agent", USER_AGENT)
        request.headers().forEach { (k, vs) ->
            b.removeHeader(k)
            vs.forEach { v -> b.addHeader(k, v) }
        }
        client.newCall(b.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("reCaptcha Challenge requested", request.url())
            return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
        }
    }
}

/** 유튜브 검색·URL 해석·오디오 스트림 추출 */
object YouTube {
    private val yt: StreamingService get() = ServiceList.YouTube
    private const val URL_TTL_MS = 3 * 60 * 60 * 1000L
    /** 영상별 오디오 스트림 목록(언어 트랙 전부) — 언어를 바꿔도 다시 추출하지 않게 */
    private val optionsCache = ConcurrentHashMap<String, Pair<Long, List<AudioOption>>>()
    /** 영상별 자막 목록(가사용) */
    private val subsCache = ConcurrentHashMap<String, List<SubtitleOption>>()

    private fun subs(info: StreamInfo): List<SubtitleOption> =
        info.subtitles.filter { it.isUrl && it.format == MediaFormat.VTT }
            .map { SubtitleOption(it.languageTag ?: "", it.isAutoGenerated, it.content) }

    /** 영상 자막 목록(가사 화면용). 오디오를 이미 불러왔다면 다시 요청하지 않는다 */
    fun subtitles(id: String): List<SubtitleOption> = subsCache[id] ?: run {
        val info = StreamInfo.getInfo(yt, "https://www.youtube.com/watch?v=$id")
        optionsCache[id] = System.currentTimeMillis() to options(info)
        subs(info).also { subsCache[id] = it }
    }

    /** 실제 오디오 스트림 (URL, 확장자, MIME) */
    data class AudioSrc(val url: String, val ext: String, val mime: String)

    fun init() {
        NewPipe.init(HttpDownloader, Localization("ko", "KR"), ContentCountry("KR"))
    }

    private fun StreamInfoItem.toTrack(): Track? {
        val id = runCatching { yt.streamLHFactory.getId(url) }.getOrNull() ?: return null
        return Track(id, name ?: id, uploaderName ?: "", duration.coerceAtLeast(0))
    }

    /** 검색 첫 페이지. 결과의 more()를 부르면 다음 페이지를 가져온다(유튜브 검색은 한 번에 약 20개) */
    fun search(query: String): ResultPage {
        val handler = yt.searchQHFactory.fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "")
        val info = SearchInfo.getInfo(yt, handler)
        return ResultPage(
            info.relatedItems.filterIsInstance<StreamInfoItem>().mapNotNull { it.toTrack() },
            nextLoader(handler, info.nextPage),
        )
    }

    private fun nextLoader(handler: org.schabi.newpipe.extractor.linkhandler.SearchQueryHandler,
                           page: org.schabi.newpipe.extractor.Page?): (() -> ResultPage)? {
        if (page == null) return null
        return {
            val more = SearchInfo.getMoreItems(yt, handler, page)
            ResultPage(
                more.items.filterIsInstance<StreamInfoItem>().mapNotNull { it.toTrack() },
                if (more.hasNextPage()) nextLoader(handler, more.nextPage) else null,
            )
        }
    }

    /** 공유된 텍스트에서 유튜브 URL을 뽑는다 */
    fun findUrl(text: String): String? =
        Regex("""https?://(www\.|m\.|music\.)?(youtube\.com|youtu\.be)/\S+""").find(text)?.value

    fun isUrl(text: String) = findUrl(text.trim()) != null

    /** 영상/재생목록 URL → (제목, 곡 목록) */
    fun resolve(url: String): Pair<String, List<Track>> {
        return when (yt.getLinkTypeByUrl(url)) {
            StreamingService.LinkType.PLAYLIST -> {
                val info = PlaylistInfo.getInfo(yt, url)
                val items = info.relatedItems.toMutableList()
                var page = info.nextPage
                var guard = 0
                while (page != null && guard++ < 20) { // 최대 약 2,000곡
                    val more = PlaylistInfo.getMoreItems(yt, url, page)
                    items += more.items
                    page = if (more.hasNextPage()) more.nextPage else null
                }
                info.name to items.mapNotNull { it.toTrack() }
            }
            StreamingService.LinkType.STREAM -> {
                val info = StreamInfo.getInfo(yt, url)
                val t = Track(info.id, info.name, info.uploaderName ?: "", info.duration)
                optionsCache[info.id] = System.currentTimeMillis() to options(info)
                info.name to listOf(t)
            }
            else -> throw IllegalArgumentException("영상 또는 재생목록 URL이 아닙니다")
        }
    }

    /** 재생 가능한 오디오 스트림 전부(언어 트랙 정보 포함) */
    private fun options(info: StreamInfo): List<AudioOption> {
        val prog = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
        if (prog.isEmpty()) throw IllegalStateException("재생 가능한 오디오 스트림이 없습니다")
        return prog.map { s ->
            val f = s.format
            AudioOption(
                url = s.content,
                ext = if (f == MediaFormat.M4A) "m4a" else f?.suffix ?: "webm",
                mime = if (f == MediaFormat.M4A) "audio/mp4" else f?.mimeType ?: "audio/webm",
                bitrate = s.averageBitrate,
                trackId = s.audioTrackId,
                lang = s.audioLocale?.toLanguageTag(),
                type = s.audioTrackType?.name,
                name = s.audioTrackName,
            )
        }
    }

    /** 영상 id → 실제 오디오 스트림 (블로킹, 백그라운드 스레드에서 호출) */
    fun audioSource(id: String): AudioSrc {
        val opts = optionsCache[id]?.takeIf { System.currentTimeMillis() - it.first < URL_TTL_MS }?.second
            ?: StreamInfo.getInfo(yt, "https://www.youtube.com/watch?v=$id").let { info ->
                subsCache[id] = subs(info)
                options(info).also { optionsCache[id] = System.currentTimeMillis() to it }
            }
        // 언어 선택: 기본 한국어(없으면 원본), 곡별로 고른 언어가 있으면 그것
        val o = AudioLang.pick(opts, AudioLang.pref, AudioLang.overrides[id])
        AudioLang.publish(id, opts, o)
        return AudioSrc(o.url, o.ext, o.mime)
    }

    fun invalidate(id: String) {
        optionsCache.remove(id)
    }
}
