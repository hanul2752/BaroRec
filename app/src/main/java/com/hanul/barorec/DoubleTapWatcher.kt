package com.hanul.barorec

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.os.SystemClock
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager

/**
 * 화면 아무 곳이나 두 번 빠르게 누르면 [onDoubleTap]을 부른다.
 *
 * 다른 앱의 터치는 위치를 알 수 없고 "화면 밖(내 창 밖)을 눌렀다"는 신호만 받을 수 있다.
 * 그래서 1px짜리 투명 창을 띄워 그 신호의 간격만으로 두 번 누름을 판단한다.
 * 누른 위치는 구분할 수 없으므로 앱 안에서 두 번 누르는 동작(확대·연타 등)에도 반응한다.
 */
class DoubleTapWatcher(context: Context, private val onDoubleTap: () -> Unit) {

    private val wm = context.getSystemService(WindowManager::class.java)
    private val view = View(context)
    private var shown = false
    private var lastDown = 0L

    private val params = WindowManager.LayoutParams(
        1, 1,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        x = 0
        y = 0
        title = "BaroRec tap watcher"
    }

    @SuppressLint("ClickableViewAccessibility")
    fun show() {
        if (shown) return
        view.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) onTouchDown()
            false
        }
        runCatching { wm.addView(view, params) }.onSuccess { shown = true }
    }

    fun dismiss() {
        if (shown) runCatching { wm.removeViewImmediate(view) }
        shown = false
    }

    private fun onTouchDown() {
        val now = SystemClock.uptimeMillis()
        if (now - lastDown in MIN_GAP_MS..MAX_GAP_MS) {
            lastDown = 0L
            onDoubleTap()
        } else {
            lastDown = now
        }
    }

    companion object {
        private const val MIN_GAP_MS = 40L
        private const val MAX_GAP_MS = 300L
    }
}
