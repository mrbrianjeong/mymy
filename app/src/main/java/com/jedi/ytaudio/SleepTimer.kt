package com.jedi.ytaudio

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/** 취침 타이머: N분 뒤 또는 지금 곡이 끝나면 일시정지 */
object SleepTimer {
    /** 멈출 시각(elapsedRealtime). 0이면 꺼짐 */
    var endAt by mutableStateOf(0L)
        private set
    var endOfTrack by mutableStateOf(false)
        private set

    /** 재생 서비스가 넣어 주는 '일시정지' 동작 */
    var pauseHook: (() -> Unit)? = null
    var clock: () -> Long = { SystemClock.elapsedRealtime() }

    private val handler by lazy { Handler(Looper.getMainLooper()) }
    private val fire = Runnable { trigger() }
    /** 예약/취소 방법(테스트에서 바꿔 끼움) */
    var schedule: (Long) -> Unit = { handler.postDelayed(fire, it) }
    var unschedule: () -> Unit = { handler.removeCallbacks(fire) }

    val active get() = endAt > 0 || endOfTrack

    fun start(minutes: Int) {
        cancel()
        endAt = clock() + minutes * 60_000L
        schedule(minutes * 60_000L)
    }

    fun startEndOfTrack() { cancel(); endOfTrack = true }

    fun cancel() {
        unschedule()
        endAt = 0; endOfTrack = false
    }

    /** 곡이 바뀔 때 서비스가 호출 */
    fun onTrackEnded() { if (endOfTrack) trigger() }

    fun remainingMs(): Long = if (endAt > 0) (endAt - clock()).coerceAtLeast(0) else 0

    fun label(): String = when {
        endOfTrack -> "이 곡 끝나면"
        endAt > 0 -> remainingMs().let { "%d:%02d".format(it / 60000, it / 1000 % 60) }
        else -> "취침 타이머"
    }

    /** 예약된 시각이 됐을 때(테스트에서 직접 호출 가능) */
    fun trigger() {
        pauseHook?.invoke()
        endAt = 0; endOfTrack = false
    }
}
