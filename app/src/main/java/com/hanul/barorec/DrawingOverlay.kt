package com.hanul.barorec

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.hardware.display.DisplayManager
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout

/**
 * 녹화 중 화면 위에 펜으로 그리는 오버레이. 그린 내용은 화면 녹화에 그대로 찍힌다.
 * 위쪽 도구 막대: 색 4가지, 되돌리기, 모두 지우기, 완료(그리기 종료 + 지움).
 */
class DrawingOverlay(private val service: Context, private val onClose: () -> Unit) {

    companion object {
        val COLORS = intArrayOf(0xFFFF3B5C.toInt(), 0xFFFFD60A.toInt(), 0xFF3B82F6.toInt(), 0xFFFFFFFF.toInt())
    }

    private val context: Context = run {
        val base: Context = if (Build.VERSION.SDK_INT >= 30) {
            val display = service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            service.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            service
        }
        ContextThemeWrapper(base, R.style.Theme_BaroRec)
    }
    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun dp(v: Float) = (v * density + 0.5f).toInt()

    val drawView = DrawView(context, dp(5f).toFloat())
    private val toolbar = LinearLayout(context)
    private val swatches = ArrayList<View>()
    private var shown = false

    init {
        buildToolbar()
        selectColor(0)
    }

    fun show() {
        if (shown) return
        val canvasParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            title = "BaroRec drawing"
            if (Build.VERSION.SDK_INT >= 30) {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
        val toolbarParams = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            y = dp(44f)
            title = "BaroRec drawing tools"
        }
        wm.addView(drawView, canvasParams)
        wm.addView(toolbar, toolbarParams)
        shown = true
    }

    fun dismiss() {
        if (!shown) return
        shown = false
        runCatching { wm.removeViewImmediate(toolbar) }
        runCatching { wm.removeViewImmediate(drawView) }
    }

    val isShown: Boolean get() = shown

    private fun buildToolbar() {
        toolbar.orientation = LinearLayout.HORIZONTAL
        toolbar.gravity = Gravity.CENTER_VERTICAL
        toolbar.background = GradientDrawable().apply {
            setColor(context.getColor(R.color.overlay_panel))
            cornerRadius = dp(28f).toFloat()
            setStroke(dp(1f), 0x26FFFFFF)
        }
        toolbar.elevation = dp(8f).toFloat()
        toolbar.setPadding(dp(8f), dp(6f), dp(6f), dp(6f))

        COLORS.forEachIndexed { i, color ->
            val swatch = View(context).apply {
                contentDescription = context.getString(R.string.draw_color, i + 1)
                setOnClickListener { selectColor(i) }
            }
            swatches += swatch
            toolbar.addView(swatch, LinearLayout.LayoutParams(dp(30f), dp(30f)).apply {
                marginStart = if (i == 0) 0 else dp(6f)
            })
        }
        toolbar.addView(View(context).apply { setBackgroundColor(0x33FFFFFF) },
            LinearLayout.LayoutParams(dp(1f), dp(24f)).apply { marginStart = dp(10f); marginEnd = dp(4f) })
        toolbar.addView(tool(R.drawable.ic_undo, R.string.draw_undo, 0) { drawView.undo() })
        toolbar.addView(tool(R.drawable.ic_delete, R.string.draw_clear, 0) { drawView.clear() })
        toolbar.addView(tool(R.drawable.ic_check, R.string.draw_done, context.getColor(R.color.accent)) {
            drawView.clear()
            onClose()
        })
    }

    private fun tool(icon: Int, description: Int, bg: Int, onClick: () -> Unit) = ImageView(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(context.getColor(R.color.text))
        background = RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(bg)
        }, null)
        val pad = dp(9f)
        setPadding(pad, pad, pad, pad)
        contentDescription = context.getString(description)
        setOnClickListener { onClick() }
        layoutParams = LinearLayout.LayoutParams(dp(40f), dp(40f)).apply { marginStart = dp(4f) }
    }

    private fun selectColor(index: Int) {
        drawView.color = COLORS[index]
        swatches.forEachIndexed { i, v ->
            v.background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLORS[i])
                if (i == index) setStroke(dp(3f), context.getColor(R.color.text)) else setStroke(dp(1f), 0x55000000)
            }
            v.scaleX = if (i == index) 1.1f else 0.9f
            v.scaleY = v.scaleX
        }
    }

    /** 손가락으로 선을 그리는 투명한 뷰. */
    class DrawView(context: Context, private val strokeWidth: Float) : View(context) {

        private class Stroke(val path: Path, val paint: Paint)

        var color: Int = 0xFFFF3B5C.toInt()
        private val strokes = ArrayList<Stroke>()
        private var current: Stroke? = null
        private var lastX = 0f
        private var lastY = 0f

        val strokeCount: Int get() = strokes.size + (if (current != null) 1 else 0)

        private fun newPaint() = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = this@DrawView.color
            style = Paint.Style.STROKE
            strokeWidth = this@DrawView.strokeWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            // 밝은 배경에서도 잘 보이도록 옅은 그림자
            setShadowLayer(strokeWidth * 0.5f, 0f, 0f, 0x55000000)
        }

        fun undo() {
            if (strokes.isNotEmpty()) strokes.removeAt(strokes.size - 1)
            invalidate()
        }

        fun clear() {
            strokes.clear()
            current = null
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            for (s in strokes) canvas.drawPath(s.path, s.paint)
            current?.let { canvas.drawPath(it.path, it.paint) }
        }

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    val path = Path().apply { moveTo(e.x, e.y); lineTo(e.x + 0.1f, e.y + 0.1f) }
                    current = Stroke(path, newPaint())
                    lastX = e.x
                    lastY = e.y
                }
                MotionEvent.ACTION_MOVE -> {
                    val path = current?.path ?: return true
                    for (i in 0 until e.historySize) {
                        val hx = e.getHistoricalX(i)
                        val hy = e.getHistoricalY(i)
                        path.quadTo(lastX, lastY, (lastX + hx) / 2f, (lastY + hy) / 2f)
                        lastX = hx
                        lastY = hy
                    }
                    path.quadTo(lastX, lastY, (lastX + e.x) / 2f, (lastY + e.y) / 2f)
                    lastX = e.x
                    lastY = e.y
                }
                MotionEvent.ACTION_UP -> {
                    current?.let {
                        it.path.lineTo(e.x, e.y)
                        strokes += it
                    }
                    current = null
                }
                MotionEvent.ACTION_CANCEL -> current = null
            }
            invalidate()
            return true
        }
    }
}
