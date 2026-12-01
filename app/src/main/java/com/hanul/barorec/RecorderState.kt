package com.hanul.barorec

import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock

/** 녹화 서비스와 화면이 공유하는 프로세스 내 상태. 리스너는 메인 스레드에서 호출된다. */
object RecorderState {

    enum class Phase { IDLE, STARTING, COUNTDOWN, RECORDING, PAUSED, SAVING }

    @Volatile var phase: Phase = Phase.IDLE
        private set
    @Volatile var countdown: Int = 0
    @Volatile var micActive: Boolean = false
    @Volatile var internalAudioActive: Boolean = false
    @Volatile var width: Int = 0
    @Volatile var height: Int = 0
    @Volatile var fps: Int = 0
    @Volatile var lastSaved: Uri? = null

    private var startedAt = 0L
    private var pausedAt = 0L
    private var pausedTotal = 0L
    private var frozenElapsed = -1L

    private val main = Handler(Looper.getMainLooper())
    private val listeners = LinkedHashSet<() -> Unit>()

    val isActive: Boolean get() = phase != Phase.IDLE
    val isCapturing: Boolean get() = phase == Phase.RECORDING || phase == Phase.PAUSED

    fun addListener(listener: () -> Unit) { listeners += listener }
    fun removeListener(listener: () -> Unit) { listeners -= listener }

    fun update(newPhase: Phase) {
        phase = newPhase
        if (newPhase == Phase.IDLE) {
            countdown = 0
            frozenElapsed = -1L
        }
        dispatch()
    }

    fun markStarted() {
        startedAt = SystemClock.elapsedRealtime()
        pausedAt = 0L
        pausedTotal = 0L
        frozenElapsed = -1L
    }

    fun markPaused() { pausedAt = SystemClock.elapsedRealtime() }

    fun markResumed() {
        if (pausedAt > 0L) pausedTotal += SystemClock.elapsedRealtime() - pausedAt
        pausedAt = 0L
    }

    fun markStopped() { frozenElapsed = elapsedMs() }

    fun elapsedMs(): Long {
        if (frozenElapsed >= 0L) return frozenElapsed
        val now = SystemClock.elapsedRealtime()
        return when (phase) {
            Phase.RECORDING -> now - startedAt - pausedTotal
            Phase.PAUSED -> (if (pausedAt > 0L) pausedAt else now) - startedAt - pausedTotal
            else -> 0L
        }.coerceAtLeast(0L)
    }

    fun dispatch() {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            listeners.toList().forEach { it() }
        } else {
            main.post { listeners.toList().forEach { it() } }
        }
    }
}
