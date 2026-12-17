package com.jedi.ytaudio

import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage

/**
 * 구간 편집 미리듣기.
 * 위치를 주기적으로 확인하는 대신, 플레이어에 '이 위치에 도달하면 실행' 메시지를 예약해서
 * 정확한 지점에서 멈추거나(남기기) 잘라낼 구간을 건너뛴다(잘라내기).
 */
class SectionPreview(private val player: ExoPlayer) {
    private val messages = mutableListOf<PlayerMessage>()

    /** 미리듣기 진행 중 여부 */
    var active = false
        private set

    /** 미리듣기가 끝났을 때(구간 끝 도달 또는 곡 끝) 호출 */
    var onFinished: (() -> Unit)? = null

    private val endListener = object : Player.Listener {
        override fun onPlaybackStateChanged(state: Int) {
            if (state == Player.STATE_ENDED && active) finish()
        }
    }

    init { player.addListener(endListener) }

    /**
     * @param cut false: [startMs, endMs] 구간만 재생하고 멈춤
     *            true : 시작 [leadInMs] 전부터 재생하다 startMs에서 endMs로 건너뛰고 끝까지 재생
     */
    fun start(startMs: Long, endMs: Long, cut: Boolean, leadInMs: Long = 3000) {
        cancel()
        active = true
        if (!cut) {
            player.seekTo(startMs)
            schedule(endMs) { player.pause(); finish() }
        } else {
            val from = (startMs - leadInMs).coerceAtLeast(0)
            if (startMs <= 0) player.seekTo(endMs) else {
                player.seekTo(from)
                schedule(startMs) { player.seekTo(endMs) }
            }
        }
        player.play()
    }

    private fun schedule(positionMs: Long, action: () -> Unit) {
        messages += player.createMessage { _, _ -> if (active) action() }
            .setLooper(player.applicationLooper) // 콜백을 UI 스레드에서 실행
            .setPosition(positionMs)
            .setDeleteAfterDelivery(true)
            .send()
    }

    private fun finish() {
        cancel()
        onFinished?.invoke()
    }

    /** 예약 취소(사용자가 직접 재생·이동하거나 구간을 바꿨을 때) */
    fun cancel() {
        messages.forEach { it.cancel() }
        messages.clear()
        active = false
    }

    fun release() {
        cancel()
        player.removeListener(endListener)
    }
}
