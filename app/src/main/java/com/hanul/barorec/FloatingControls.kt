package com.hanul.barorec

import android.animation.ValueAnimator
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.hanul.barorec.RecorderState.Phase
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 다른 앱 위에 떠 있는 녹화 제어 메뉴.
 * 펼친 상태: [이동 · ●시간 | 일시정지 · 캡처 · 종료 · 접기], 접은 상태: 작은 원형 버튼.
 */
class FloatingControls(private val service: RecorderService) {

    private val context: Context = run {
        val base: Context = if (Build.VERSION.SDK_INT >= 30) {
            val display = service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            service.createDisplayContext(display)
                .createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            service
        }
        ContextThemeWrapper(base, R.style.Theme_BaroRec)
    }
    private val wm = context.getSystemService(WindowManager::class.java)
    private val settings = AppSettings.of(service)
    private val main = Handler(Looper.getMainLooper())
    private val density = context.resources.displayMetrics.density
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop

    private val colorText = context.getColor(R.color.text)
    private val colorText3 = context.getColor(R.color.text3)
    private val colorAccent = context.getColor(R.color.accent)
    private val colorAmber = context.getColor(R.color.amber)

    private val params = WindowManager.LayoutParams(
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "BaroRec controls"
    }

    private val root = FrameLayout(context)
    private val panel = LinearLayout(context)
    private val bubble = FrameLayout(context)
    private lateinit var dot: View
    private lateinit var time: TextView
    private lateinit var pauseButton: ImageView
    private lateinit var bubbleTime: TextView
    private lateinit var bubbleRing: GradientDrawable

    private var countdownView: TextView? = null
    private var collapsed = settings.overlayCollapsed
    private var shown = false
    private var snapAnimator: ValueAnimator? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (!shown) return
            updateTime()
            main.postDelayed(this, 500)
        }
    }

    private fun dp(v: Float) = (v * density + 0.5f).toInt()

    init {
        buildPanel()
        buildBubble()
        root.addView(panel, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        root.addView(bubble, FrameLayout.LayoutParams(dp(56f), dp(56f)))
        applyCollapsed()
    }

    // region build

    private fun roundRect(color: Int, radius: Float, stroke: Int = 0) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = radius
        if (stroke != 0) setStroke(dp(1f), stroke)
    }

    private fun oval(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
    }

    private fun ripple(content: GradientDrawable) =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, null)

    private fun iconButton(icon: Int, description: Int, bgColor: Int, onClick: () -> Unit): ImageView =
        ImageView(context).apply {
            setImageResource(icon)
            imageTintList = ColorStateList.valueOf(colorText)
            background = ripple(oval(bgColor).also { it.setSize(dp(40f), dp(40f)) })
            val pad = dp(10f)
            setPadding(pad, pad, pad, pad)
            contentDescription = context.getString(description)
            setOnClickListener { onClick() }
            layoutParams = LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(6f) }
        }

    private fun buildPanel() {
        panel.orientation = LinearLayout.HORIZONTAL
        panel.gravity = Gravity.CENTER_VERTICAL
        panel.background = roundRect(context.getColor(R.color.overlay_panel), dp(28f).toFloat(), 0x26FFFFFF)
        panel.setPadding(dp(6f), dp(6f), dp(8f), dp(6f))
        panel.elevation = dp(8f).toFloat()

        // 이동 손잡이 + 상태
        val handle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2f), 0, dp(8f), 0)
            contentDescription = context.getString(R.string.overlay_drag)
        }
        handle.addView(ImageView(context).apply {
            setImageResource(R.drawable.ic_drag)
            imageTintList = ColorStateList.valueOf(colorText3)
        }, LinearLayout.LayoutParams(dp(18f), dp(28f)))
        dot = View(context).apply { background = oval(colorAccent) }
        handle.addView(dot, LinearLayout.LayoutParams(dp(8f), dp(8f)).apply { marginStart = dp(4f) })
        time = TextView(context).apply {
            setTextColor(colorText)
            textSize = 15f
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            text = Formats.clock(0)
        }
        handle.addView(time, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = dp(8f)
        })
        handle.setOnTouchListener(DragTouch(null))
        panel.addView(handle, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(40f)))

        val surface = context.getColor(R.color.surface3)
        pauseButton = iconButton(R.drawable.ic_pause, R.string.action_pause, surface) { service.togglePause() }
        panel.addView(pauseButton)
        panel.addView(iconButton(R.drawable.ic_camera, R.string.action_capture, surface) { service.capture() })
        panel.addView(iconButton(R.drawable.ic_pen, R.string.action_draw, surface) { service.startDrawing() })
        panel.addView(iconButton(R.drawable.ic_stop, R.string.action_stop, colorAccent) { service.stopRecording(null) })
        panel.addView(iconButton(R.drawable.ic_minimize, R.string.overlay_collapse, 0x00000000) { setCollapsed(true) }.apply {
            imageTintList = ColorStateList.valueOf(colorText3)
            (layoutParams as LinearLayout.LayoutParams).marginStart = dp(2f)
        })
    }

    private fun buildBubble() {
        bubble.background = oval(context.getColor(R.color.overlay_panel))
        bubble.elevation = dp(8f).toFloat()
        bubble.contentDescription = context.getString(R.string.overlay_expand)
        bubbleRing = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x00000000)
            setStroke(dp(2.5f), colorAccent)
        }
        bubble.addView(View(context).apply { background = bubbleRing }, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT,
        ).apply { setMargins(dp(4f), dp(4f), dp(4f), dp(4f)) })
        bubbleTime = TextView(context).apply {
            setTextColor(colorText)
            textSize = 11f
            typeface = Typeface.DEFAULT_BOLD
            fontFeatureSettings = "tnum"
            gravity = Gravity.CENTER
        }
        bubble.addView(bubbleTime, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER,
        ))
        bubble.setOnTouchListener(DragTouch { setCollapsed(false) })
    }

    // endregion

    // region public API

    fun show() {
        if (shown) return
        val screen = screenSize()
        params.x = settings.overlayX.takeIf { it != Int.MIN_VALUE } ?: dp(12f)
        params.y = settings.overlayY.takeIf { it != Int.MIN_VALUE } ?: (screen.y * 0.22f).toInt()
        wm.addView(root, params)
        shown = true
        root.post { clampAndSnap(animate = false) }
        refresh()
        main.post(ticker)
    }

    fun dismiss() {
        main.removeCallbacks(ticker)
        snapAnimator?.cancel()
        hideCountdown()
        if (shown) runCatching { wm.removeViewImmediate(root) }
        shown = false
    }

    /** 화면에 보이는 메뉴 영역 (화면 좌표). 보이지 않으면 null. */
    fun screenBounds(): android.graphics.Rect? {
        if (!shown || root.visibility != View.VISIBLE || root.width == 0) return null
        return android.graphics.Rect(params.x, params.y, params.x + root.width, params.y + root.height)
    }

    fun setHidden(hidden: Boolean) {
        root.visibility = if (hidden) View.INVISIBLE else View.VISIBLE
    }

    /** 녹화 상태에 맞게 아이콘과 색을 갱신한다. */
    fun refresh() {
        val paused = RecorderState.phase == Phase.PAUSED
        pauseButton.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        pauseButton.contentDescription = context.getString(if (paused) R.string.action_resume else R.string.action_pause)
        val stateColor = if (paused) colorAmber else colorAccent
        (dot.background as GradientDrawable).setColor(stateColor)
        bubbleRing.setStroke(dp(2.5f), stateColor)
        val enabled = RecorderState.isCapturing
        // 일시정지·캡처·그리기는 녹화 중에만, 종료(취소)는 항상 누를 수 있다.
        for (i in 1..3) {
            panel.getChildAt(i).isEnabled = enabled
            panel.getChildAt(i).alpha = if (enabled) 1f else 0.4f
        }
        updateTime()
    }

    fun showCountdown(seconds: Int) {
        val view = countdownView ?: createCountdownView().also { countdownView = it }
        view.text = seconds.toString()
        view.scaleX = 0.7f
        view.scaleY = 0.7f
        view.alpha = 0f
        view.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260)
            .setInterpolator(OvershootInterpolator(1.6f)).start()
    }

    fun hideCountdown() {
        val view = countdownView ?: return
        countdownView = null
        runCatching { wm.removeViewImmediate(view) }
    }

    // endregion

    private fun createCountdownView(): TextView {
        val size = dp(132f)
        val view = TextView(context).apply {
            gravity = Gravity.CENTER
            setTextColor(colorText)
            textSize = 60f
            typeface = Typeface.DEFAULT_BOLD
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xD90B0C10.toInt())
                setStroke(dp(3f), colorAccent)
            }
        }
        val lp = WindowManager.LayoutParams(
            size, size,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE,
            PixelFormat.TRANSLUCENT,
        ).apply { gravity = Gravity.CENTER }
        wm.addView(view, lp)
        return view
    }

    private fun updateTime() {
        val text = when (RecorderState.phase) {
            Phase.COUNTDOWN -> RecorderState.countdown.toString()
            Phase.STARTING -> "…"
            else -> Formats.clock(RecorderState.elapsedMs())
        }
        time.text = text
        bubbleTime.text = text
        if (RecorderState.phase == Phase.RECORDING) {
            // 녹화 중 표시등 깜빡임
            dot.alpha = if ((RecorderState.elapsedMs() / 500) % 2 == 0L) 1f else 0.25f
        } else {
            dot.alpha = 1f
        }
    }

    private fun setCollapsed(value: Boolean) {
        if (collapsed == value) return
        collapsed = value
        settings.overlayCollapsed = value
        applyCollapsed()
        root.post { clampAndSnap(animate = true) }
    }

    private fun applyCollapsed() {
        panel.visibility = if (collapsed) View.GONE else View.VISIBLE
        bubble.visibility = if (collapsed) View.VISIBLE else View.GONE
    }

    private fun screenSize(): Point {
        val display = service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val p = Point()
        @Suppress("DEPRECATION") display.getRealSize(p)
        return p
    }

    /** 화면 안으로 위치를 맞추고 가까운 좌우 가장자리에 붙인다. */
    private fun clampAndSnap(animate: Boolean) {
        if (!shown) return
        val screen = screenSize()
        val margin = dp(8f)
        val w = root.width.takeIf { it > 0 } ?: dp(56f)
        val h = root.height.takeIf { it > 0 } ?: dp(56f)
        val targetX = if (params.x + w / 2 < screen.x / 2) margin else screen.x - w - margin
        val minY = dp(24f)
        params.y = params.y.coerceIn(minY, (screen.y - h - dp(48f)).coerceAtLeast(minY))
        snapAnimator?.cancel()
        if (!animate || abs(targetX - params.x) < 2) {
            params.x = targetX
            update()
            savePosition()
            return
        }
        snapAnimator = ValueAnimator.ofInt(params.x, targetX).apply {
            duration = 220
            interpolator = DecelerateInterpolator()
            addUpdateListener {
                params.x = it.animatedValue as Int
                update()
            }
            start()
        }
        main.postDelayed({ savePosition() }, 240)
    }

    private fun update() {
        if (shown) runCatching { wm.updateViewLayout(root, params) }
    }

    private fun savePosition() {
        settings.overlayX = params.x
        settings.overlayY = params.y
    }

    private inner class DragTouch(private val onTap: (() -> Unit)?) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    snapAnimator?.cancel()
                    downX = e.rawX
                    downY = e.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && hypot(dx, dy) > touchSlop) moved = true
                    if (moved) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        update()
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (moved) {
                        clampAndSnap(animate = true)
                    } else {
                        v.performClick()
                        onTap?.invoke()
                    }
                }
                MotionEvent.ACTION_CANCEL -> if (moved) clampAndSnap(animate = true)
            }
            return true
        }
    }
}
