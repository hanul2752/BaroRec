package com.hanul.barorec

import android.content.Context
import android.content.SharedPreferences

/** 앱 설정. 값은 다음 녹화부터 적용된다. */
class AppSettings private constructor(private val prefs: SharedPreferences) {

    /** 짧은 변 기준 해상도 (720 또는 1080). */
    var resolution: Int
        get() = prefs.getInt(KEY_RESOLUTION, 1080).let { if (it == 720) 720 else 1080 }
        set(value) = prefs.edit().putInt(KEY_RESOLUTION, value).apply()

    var fps: Int
        get() = prefs.getInt(KEY_FPS, 30).let { if (it == 60) 60 else 30 }
        set(value) = prefs.edit().putInt(KEY_FPS, value).apply()

    var mic: Boolean
        get() = prefs.getBoolean(KEY_MIC, true)
        set(value) = prefs.edit().putBoolean(KEY_MIC, value).apply()

    /** 내부 소리(다른 앱의 재생 소리) 녹음. Android 10 이상. */
    var internalAudio: Boolean
        get() = prefs.getBoolean(KEY_INTERNAL_AUDIO, false)
        set(value) = prefs.edit().putBoolean(KEY_INTERNAL_AUDIO, value).apply()

    /** 녹화 중 전면 카메라(페이스캠)를 원형으로 띄운다. */
    var faceCam: Boolean
        get() = prefs.getBoolean(KEY_FACECAM, false)
        set(value) = prefs.edit().putBoolean(KEY_FACECAM, value).apply()

    /** 페이스캠 크기 단계 (0 작게, 1 보통, 2 크게). */
    var faceCamSize: Int
        get() = prefs.getInt(KEY_FACECAM_SIZE, 1)
        set(value) = prefs.edit().putInt(KEY_FACECAM_SIZE, value).apply()

    var faceCamX: Int
        get() = prefs.getInt(KEY_FACECAM_X, Int.MIN_VALUE)
        set(value) = prefs.edit().putInt(KEY_FACECAM_X, value).apply()

    var faceCamY: Int
        get() = prefs.getInt(KEY_FACECAM_Y, Int.MIN_VALUE)
        set(value) = prefs.edit().putInt(KEY_FACECAM_Y, value).apply()

    /** 화면이 회전해도 녹화를 계속한다(여백을 넣어 맞춤). 끄면 저장 후 종료. */
    var keepOnRotate: Boolean
        get() = prefs.getBoolean(KEY_KEEP_ON_ROTATE, true)
        set(value) = prefs.edit().putBoolean(KEY_KEEP_ON_ROTATE, value).apply()

    var countdown: Boolean
        get() = prefs.getBoolean(KEY_COUNTDOWN, true)
        set(value) = prefs.edit().putBoolean(KEY_COUNTDOWN, value).apply()

    /** 녹화 시간 제한(분). 0이면 제한 없음. */
    var timeLimitMinutes: Int
        get() = prefs.getInt(KEY_TIME_LIMIT, 0).let { if (it in TIME_LIMIT_CHOICES) it else 0 }
        set(value) = prefs.edit().putInt(KEY_TIME_LIMIT, value).apply()

    /** 화면이 꺼지면 녹화를 일시정지하고, 잠금 해제 후 이어서 녹화한다. */
    var pauseOnScreenOff: Boolean
        get() = prefs.getBoolean(KEY_PAUSE_SCREEN_OFF, true)
        set(value) = prefs.edit().putBoolean(KEY_PAUSE_SCREEN_OFF, value).apply()

    /** 녹화 중 플로팅 메뉴를 띄우지 않는다(영상에 찍히지 않음). 조작은 알림창에서. */
    var hideMenuWhileRecording: Boolean
        get() = prefs.getBoolean(KEY_HIDE_MENU, true)
        set(value) = prefs.edit().putBoolean(KEY_HIDE_MENU, value).apply()

    /** 녹화 중 화면을 두 번 빠르게 누르면 캡처한다. */
    var doubleTapCapture: Boolean
        get() = prefs.getBoolean(KEY_DOUBLE_TAP, true)
        set(value) = prefs.edit().putBoolean(KEY_DOUBLE_TAP, value).apply()

    var askedNotification: Boolean
        get() = prefs.getBoolean(KEY_ASKED_NOTIFICATION, false)
        set(value) = prefs.edit().putBoolean(KEY_ASKED_NOTIFICATION, value).apply()

    var overlayX: Int
        get() = prefs.getInt(KEY_OVERLAY_X, Int.MIN_VALUE)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_X, value).apply()

    var overlayY: Int
        get() = prefs.getInt(KEY_OVERLAY_Y, Int.MIN_VALUE)
        set(value) = prefs.edit().putInt(KEY_OVERLAY_Y, value).apply()

    var overlayCollapsed: Boolean
        get() = prefs.getBoolean(KEY_OVERLAY_COLLAPSED, false)
        set(value) = prefs.edit().putBoolean(KEY_OVERLAY_COLLAPSED, value).apply()

    companion object {
        val TIME_LIMIT_CHOICES = intArrayOf(0, 5, 10, 30, 60)

        private const val KEY_RESOLUTION = "resolution"
        private const val KEY_TIME_LIMIT = "time_limit_minutes"
        private const val KEY_PAUSE_SCREEN_OFF = "pause_on_screen_off"
        private const val KEY_FPS = "fps"
        private const val KEY_MIC = "mic"
        private const val KEY_INTERNAL_AUDIO = "internal_audio"
        private const val KEY_FACECAM = "facecam"
        private const val KEY_KEEP_ON_ROTATE = "keep_on_rotate"
        private const val KEY_FACECAM_SIZE = "facecam_size"
        private const val KEY_FACECAM_X = "facecam_x"
        private const val KEY_FACECAM_Y = "facecam_y"
        private const val KEY_COUNTDOWN = "countdown"
        private const val KEY_ASKED_NOTIFICATION = "asked_notification"
        private const val KEY_HIDE_MENU = "hide_menu_while_recording"
        private const val KEY_DOUBLE_TAP = "double_tap_capture"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
        private const val KEY_OVERLAY_COLLAPSED = "overlay_collapsed"

        fun of(context: Context) = AppSettings(
            context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        )
    }
}
