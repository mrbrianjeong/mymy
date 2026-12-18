import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem

const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
val http = OkHttpClient()

object D : Downloader() {
    override fun execute(request: Request): Response {
        val data = request.dataToSend()
        val body = data?.toRequestBody() ?: if (request.httpMethod() == "POST") ByteArray(0).toRequestBody() else null
        val b = okhttp3.Request.Builder().url(request.url()).method(request.httpMethod(), body).header("User-Agent", UA)
        request.headers().forEach { (k, vs) -> b.removeHeader(k); vs.forEach { b.addHeader(k, it) } }
        http.newCall(b.build()).execute().use { r ->
            return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
        }
    }
}

fun fetch(url: String, range: String): String {
    val req = okhttp3.Request.Builder().url(url).header("User-Agent", UA).header("Range", range)
        .header("Origin", "https://www.youtube.com").header("Referer", "https://www.youtube.com/").build()
    http.newCall(req).execute().use { r ->
        val n = r.body?.bytes()?.size ?: 0
        return "HTTP ${r.code} bytes=$n content-range=${r.header("Content-Range")}"
    }
}

fun captionsProbe() {
    // 사람이 단 자막(CC)이 있는 공식 영상들
    for (id in listOf("BzYnNdJhZQw", "jNQXAC9IVRw", "dQw4w9WgXcQ")) {
        try {
            val tr = com.jedi.ytaudio.YtCaptions.tracks(id)
            println("PROBE captions $id: ${tr.size} (${com.jedi.ytaudio.YtCaptions.lastNote}) ${tr.joinToString { it.lang + (if (it.auto) "(auto)" else "") }}")
            tr.firstOrNull()?.let { t ->
                val body = com.jedi.ytaudio.YtCaptions.download(t.url)
                println("PROBE    download ${t.lang}: ${body?.length ?: 0} chars, vtt=${body?.contains("-->")}, xml cues=${body?.let { com.jedi.ytaudio.YtCaptions.parseTimedText(it).size }}")
            }
        } catch (e: Exception) { println("PROBE captions $id FAILED: ${e.javaClass.simpleName}: ${e.message}") }
    }
}

fun feedsProbe() {
    for (link in listOf("https://youtube.com/@melonofficial", "https://youtube.com/@playmnet",
            "https://www.youtube.com/playlist?list=PL4fGSI1pDJn6jXS_Tv_N9B8Z0HTRVJE0m")) {
        try {
            val (k, u) = com.jedi.ytaudio.FeedSource.classify(link)!!
            val p = com.jedi.ytaudio.FeedSource.load(k, u)
            println("PROBE feed $k $u: '${p.title}' items=${p.items.size} avatar=${p.avatar != null} more=${p.more != null}")
            p.items.take(3).forEach { println("PROBE    - ${it.title} | ${it.duration}s") }
            p.more?.invoke()?.let { println("PROBE    page2 items=${it.items.size}") }
        } catch (e: Exception) { println("PROBE feed $link FAILED: ${e.javaClass.simpleName}: ${e.message}") }
    }
}

fun main() {
    captionsProbe()
    NewPipe.init(D, Localization("ko", "KR"), ContentCountry("KR"))
    feedsProbe()
    val yt = ServiceList.YouTube
    val search = SearchInfo.getInfo(yt, yt.searchQHFactory.fromQuery("아이유 밤편지 커버", listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), ""))
    val items = search.relatedItems.filterIsInstance<StreamInfoItem>()
    println("PROBE search results: ${items.size}")
    // 검색 다음 페이지(무한 스크롤) 실제 동작 확인
    run {
        val handler = yt.searchQHFactory.fromQuery("아이유 밤편지 커버", listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), "")
        var page = search.nextPage
        val seen = items.map { it.url }.toMutableSet()
        var n = 1
        while (page != null && n < 4) {
            val more = SearchInfo.getMoreItems(yt, handler, page)
            val vids = more.items.filterIsInstance<StreamInfoItem>()
            val fresh = vids.count { seen.add(it.url) }
            n++
            println("PROBE search page $n: ${vids.size} videos, new ${fresh}, total ${seen.size}, hasNext=${more.hasNextPage()}")
            page = if (more.hasNextPage()) more.nextPage else null
        }
    }
    items.take(3).forEach { println("PROBE  - ${it.name} | ${it.uploaderName} | ${it.duration}s | ${it.url}") }
    var ok = 0
    for (item in items.take(3)) {
        try {
            val info = StreamInfo.getInfo(yt, item.url)
            println("PROBE stream ${info.id}: audio streams=${info.audioStreams.size} hls=${info.hlsUrl.isNotEmpty()}")
            info.subtitles.firstOrNull { it.format == MediaFormat.VTT }?.let { sub ->
                val n = runCatching { http.newCall(okhttp3.Request.Builder().url(sub.content).header("User-Agent", UA).build()).execute().use { it.body?.string()?.length ?: -1 } }.getOrElse { -2 }
                println("PROBE    newpipe subtitle ${sub.languageTag} auto=${sub.isAutoGenerated}: body $n chars")
            }
            info.audioStreams.forEach { println("PROBE    ${it.format} ${it.averageBitrate}kbps ${it.deliveryMethod} url=${it.isUrl}") }
            val prog = info.audioStreams.filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            val best = prog.filter { it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate } ?: prog.maxByOrNull { it.averageBitrate }
            if (best == null) { println("PROBE    no progressive audio"); continue }
            println("PROBE    first 1MB: " + fetch(best.content, "bytes=0-1048575"))
            println("PROBE    open range from 1MB: " + fetch(best.content, "bytes=1048576-"))
            ok++
        } catch (e: Exception) {
            println("PROBE    FAILED: ${e.javaClass.simpleName}: ${e.message}")
        }
    }
    println("PROBE done ok=$ok")
}
