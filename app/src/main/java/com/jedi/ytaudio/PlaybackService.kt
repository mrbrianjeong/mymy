package com.jedi.ytaudio

import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.ResolvingDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/**
 * 백그라운드 재생 서비스. 잠금화면/알림/블루투스 버튼은 Media3가 처리한다.
 * 대기열의 각 곡 URI는 https://ytaudio.local/{id} 이고,
 * 실제 재생 직전에 ResolvingDataSource가 유튜브 오디오 URL로 바꿔 준다.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null
    private var retriedId: String? = null

    override fun onCreate() {
        super.onCreate()

        val http = OkHttpDataSource.Factory(HttpDownloader.client)
            .setUserAgent(USER_AGENT)
            .setDefaultRequestProperties(mapOf("Origin" to "https://www.youtube.com", "Referer" to "https://www.youtube.com/"))

        // http 외에 file:// · content:// (저장된 곡)도 읽을 수 있게 DefaultDataSource로 감싼다
        val upstream = DefaultDataSource.Factory(this, http)
        val resolving = ResolvingDataSource.Factory(upstream) { spec ->
            val uri = spec.uri
            if (uri.host == Track.HOST) {
                val id = uri.lastPathSegment ?: throw IllegalArgumentException("bad uri $uri")
                val local = Downloads.localUri(id)
                spec.withUri(local ?: Uri.parse(YouTube.audioSource(id.substringBefore('~')).url))
            } else spec
        }

        val player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(DefaultMediaSourceFactory(resolving))
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                true,
            )
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                val id = player.currentMediaItem?.mediaId
                if (id != null && retriedId != id) {
                    // 대개 URL 만료 → 다시 추출해서 같은 위치부터 재시도
                    retriedId = id
                    YouTube.invalidate(id)
                    player.prepare()
                    player.play()
                    return
                }
                retriedId = null
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.prepare()
                    player.play()
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = persist()
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                if (isPlaying) retriedId = null
                persist()
            }
        })

        Store.loadQueue()?.let { q ->
            player.setMediaItems(q.tracks.map { it.toMediaItem() }, q.index, q.position)
        }

        val activity = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        session = MediaSession.Builder(this, player)
            .setSessionActivity(activity)
            .setCallback(object : MediaSession.Callback {
                // 컨트롤러에서 넘어온 MediaItem은 URI가 빠져 있으므로 mediaId로 다시 채운다
                override fun onAddMediaItems(
                    mediaSession: MediaSession,
                    controller: MediaSession.ControllerInfo,
                    mediaItems: MutableList<MediaItem>,
                ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
                    mediaItems.map { it.buildUpon().setUri(Track.streamUri(it.mediaId)).build() }.toMutableList()
                )
            })
            .build()
    }

    private fun persist() {
        val p = session?.player ?: return
        val tracks = (0 until p.mediaItemCount).map { Track.fromMediaItem(p.getMediaItemAt(it)) }
        Store.saveQueue(tracks, p.currentMediaItemIndex, p.currentPosition)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        persist()
        session?.run {
            player.release()
            release()
        }
        session = null
        super.onDestroy()
    }
}
