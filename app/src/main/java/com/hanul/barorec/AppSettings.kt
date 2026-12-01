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

    var countdown: Boolean
        get() = prefs.getBoolean(KEY_COUNTDOWN, true)
        set(value) = prefs.edit().putBoolean(KEY_COUNTDOWN, value).apply()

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
        private const val KEY_RESOLUTION = "resolution"
        private const val KEY_FPS = "fps"
        private const val KEY_MIC = "mic"
        private const val KEY_COUNTDOWN = "countdown"
        private const val KEY_ASKED_NOTIFICATION = "asked_notification"
        private const val KEY_OVERLAY_X = "overlay_x"
        private const val KEY_OVERLAY_Y = "overlay_y"
        private const val KEY_OVERLAY_COLLAPSED = "overlay_collapsed"

        fun of(context: Context) = AppSettings(
            context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)
        )
    }
}
