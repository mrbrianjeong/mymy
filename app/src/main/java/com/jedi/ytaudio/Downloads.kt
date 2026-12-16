package com.jedi.ytaudio

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.compose.runtime.mutableStateMapOf
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream

/**
 * 곡 저장(오프라인 재생).
 * - 원본 오디오 스트림(m4a/webm)을 그대로 받아 저장하므로 음질 손실이 없다.
 * - Android 10+ : 공용 '음악/YTAudio' 폴더(MediaStore) → 다른 음악 앱에서도 보이고 앱을 지워도 남는다.
 * - Android 8~9 : 앱 전용 음악 폴더.
 * - 저장된 곡은 재생할 때 자동으로 로컬 파일을 쓴다.
 */
object Downloads {
    data class Saved(val track: Track, val uri: String, val size: Long, val savedAt: Long)

    private const val CHUNK = 4L * 1024 * 1024
    private lateinit var ctx: Context
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = Channel<Track>(Channel.UNLIMITED)
    private val prefs get() = ctx.getSharedPreferences("ytaudio_downloads", Context.MODE_PRIVATE)

    /** 저장 완료된 곡 (id → Saved) */
    val saved = mutableStateMapOf<String, Saved>()
    /** 진행 중/대기 중 (id → 0..1, 대기 중이면 -1) */
    val progress = mutableStateMapOf<String, Float>()
    /** 화면에 띄울 알림 메시지 */
    val events = MutableSharedFlow<String>(extraBufferCapacity = 16)

    fun init(c: Context) {
        ctx = c.applicationContext
        runCatching {
            val o = JSONObject(prefs.getString("saved", "{}")!!)
            o.keys().forEach { id ->
                val e = o.getJSONObject(id)
                saved[id] = Saved(Track.fromJson(e.getJSONObject("track")), e.getString("uri"), e.optLong("size"), e.optLong("savedAt"))
            }
        }
        scope.launch { for (t in jobs) runOne(t) }
    }

    private fun persist() {
        val o = JSONObject()
        saved.values.forEach { s ->
            o.put(s.track.id, JSONObject().put("track", s.track.toJson()).put("uri", s.uri).put("size", s.size).put("savedAt", s.savedAt))
        }
        prefs.edit().putString("saved", o.toString()).apply()
    }

    fun isSaved(id: String) = saved.containsKey(id)

    /** 저장 대기열에 넣는다. 이미 저장됐거나 진행 중인 곡은 건너뛰고, 새로 넣은 개수를 돌려준다 */
    fun enqueue(tracks: List<Track>): Int {
        var n = 0
        tracks.forEach { t ->
            if (!saved.containsKey(t.id) && !progress.containsKey(t.id)) {
                progress[t.id] = -1f
                jobs.trySend(t)
                n++
            }
        }
        return n
    }

    /** 재생용 로컬 URI (파일이 지워졌으면 null → 스트리밍으로 대체). 재생 스레드에서 호출 */
    fun localUri(id: String): Uri? {
        val s = saved[id] ?: return null
        val uri = Uri.parse(s.uri)
        val exists = runCatching {
            if (uri.scheme == "file") File(uri.path!!).exists()
            else ctx.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
        if (!exists) {
            scope.launch(Dispatchers.Main) { saved.remove(id); persist() }
            return null
        }
        return uri
    }

    fun delete(id: String) {
        val s = saved[id] ?: return
        val uri = Uri.parse(s.uri)
        runCatching {
            if (uri.scheme == "file") File(uri.path!!).delete() else ctx.contentResolver.delete(uri, null, null)
        }
        saved.remove(id)
        persist()
    }

    private suspend fun runOne(t: Track) {
        withContext(Dispatchers.Main) { progress[t.id] = 0f }
        val tmp = File(ctx.cacheDir, "${t.id}.part")
        try {
            val src = download(t, tmp)
            val uri = publish(t, tmp, src.ext, src.mime)
            withContext(Dispatchers.Main) {
                saved[t.id] = Saved(t, uri.toString(), tmp.length(), System.currentTimeMillis())
                persist()
                progress.remove(t.id)
            }
            events.tryEmit("저장 완료: ${t.title}")
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { progress.remove(t.id) }
            events.tryEmit("저장 실패: ${t.title} (${e.message})")
        } finally {
            tmp.delete()
        }
    }

    /** 4MB씩 Range 요청으로 받는다(유튜브 속도제한 회피). URL이 만료되면 한 번 다시 추출 */
    private suspend fun download(t: Track, out: File): YouTube.AudioSrc {
        var src = YouTube.audioSource(t.id)
        var retried = false
        var offset = 0L
        var total = -1L
        FileOutputStream(out).use { fos ->
            while (total < 0 || offset < total) {
                val end = offset + CHUNK - 1
                val req = okhttp3.Request.Builder().url(src.url)
                    .header("User-Agent", USER_AGENT)
                    .header("Origin", "https://www.youtube.com")
                    .header("Referer", "https://www.youtube.com/")
                    .header("Range", "bytes=$offset-$end")
                    .build()
                HttpDownloader.client.newCall(req).execute().use { r ->
                    if (r.code == 403 || r.code == 410) {
                        if (retried) error("HTTP ${r.code}")
                        retried = true
                        YouTube.invalidate(t.id)
                        src = YouTube.audioSource(t.id)
                        return@use
                    }
                    if (r.code == 416 && total < 0) error("빈 응답")
                    if (!r.isSuccessful) error("HTTP ${r.code}")
                    if (total < 0) {
                        total = r.header("Content-Range")?.substringAfter('/')?.toLongOrNull()
                            ?: r.body!!.contentLength().takeIf { r.code == 200 && it > 0 } ?: -1L
                    }
                    val bytes = r.body!!.bytes()
                    if (bytes.isEmpty()) error("데이터가 끊겼습니다")
                    fos.write(bytes)
                    offset += bytes.size
                    if (r.code == 200) total = offset // 서버가 Range를 무시하고 전체를 준 경우
                }
                if (total > 0) {
                    val p = (offset.toFloat() / total).coerceIn(0f, 1f)
                    withContext(Dispatchers.Main) { progress[t.id] = p }
                }
            }
        }
        return src
    }

    private fun fileName(t: Track, ext: String): String {
        val base = t.title.replace(Regex("""[\\/:*?"<>|\n\r]"""), "_").trim().take(80).ifEmpty { t.id }
        return "$base.$ext"
    }

    /** 구간 편집 결과(m4a)를 저장 목록에 새 항목으로 추가한다. 원본은 그대로 둔다 */
    fun addEdited(orig: Track, label: String, file: File, durationMs: Long) {
        scope.launch {
            val t = Track("${orig.videoId}~${System.currentTimeMillis()}", "${orig.title} [$label]", orig.channel, durationMs / 1000)
            try {
                val uri = publish(t, file, "m4a", "audio/mp4")
                val size = file.length()
                withContext(Dispatchers.Main) {
                    saved[t.id] = Saved(t, uri.toString(), size, System.currentTimeMillis())
                    persist()
                }
                events.tryEmit("편집본 저장 완료: ${t.title}")
            } catch (e: Exception) {
                events.tryEmit("편집본 저장 실패: ${e.message}")
            } finally {
                file.delete()
            }
        }
    }

    private fun publish(t: Track, tmp: File, ext: String, mime: String): Uri {
        val src = YouTube.AudioSrc("", ext, mime)
        val name = fileName(t, src.ext)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = ctx.contentResolver
            val values = ContentValues().apply {
                put(MediaStore.Audio.Media.DISPLAY_NAME, name)
                put(MediaStore.Audio.Media.MIME_TYPE, src.mime)
                put(MediaStore.Audio.Media.TITLE, t.title)
                put(MediaStore.Audio.Media.ARTIST, t.channel)
                put(MediaStore.Audio.Media.ALBUM, "YT Audio")
                put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_MUSIC + "/YTAudio")
                put(MediaStore.Audio.Media.IS_PENDING, 1)
            }
            val col = MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            val uri = resolver.insert(col, values) ?: error("저장 위치를 만들 수 없습니다")
            try {
                resolver.openOutputStream(uri)!!.use { os -> tmp.inputStream().use { it.copyTo(os) } }
                values.clear()
                values.put(MediaStore.Audio.Media.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (e: Exception) {
                resolver.delete(uri, null, null)
                throw e
            }
            return uri
        }
        val dir = File(ctx.getExternalFilesDir(Environment.DIRECTORY_MUSIC), "YTAudio").apply { mkdirs() }
        var f = File(dir, name)
        var i = 1
        while (f.exists()) f = File(dir, name.substringBeforeLast('.') + " ($i)." + src.ext).also { i++ }
        tmp.copyTo(f)
        return Uri.fromFile(f)
    }
}
