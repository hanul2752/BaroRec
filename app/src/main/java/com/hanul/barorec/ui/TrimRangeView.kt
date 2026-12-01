package com.hanul.barorec.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.hanul.barorec.R
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * 필름스트립 위에서 시작/끝 손잡이로 구간을 고르는 뷰.
 * 손잡이 밖을 누르면 재생 위치를 옮긴다.
 */
class TrimRangeView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    interface Listener {
        /** 손잡이를 움직였을 때. [which] 0 = 시작, 1 = 끝 */
        fun onRangeChanged(startMs: Long, endMs: Long, which: Int)
        fun onScrub(positionMs: Long)
        fun onTouchFinished()
    }

    var listener: Listener? = null

    var durationMs: Long = 0L
        set(value) {
            field = max(0L, value)
            startMs = 0L
            endMs = field
            invalidate()
        }

    var startMs: Long = 0L
        private set
    var endMs: Long = 0L
        private set

    var playheadMs: Long = -1L
        set(value) {
            field = value
            invalidate()
        }

    var minRangeMs: Long = 1000L

    var frames: List<Bitmap> = emptyList()
        set(value) {
            field = value
            invalidate()
        }

    private val density = resources.displayMetrics.density
    private val handleWidth = 16f * density
    private val corner = 12f * density
    private val touchRadius = 28f * density

    private val accent = context.getColor(R.color.accent)
    private val surface = context.getColor(R.color.surface2)

    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val dimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xB30B0C10.toInt() }
    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = surface }
    private val framePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = accent
        style = Paint.Style.STROKE
        strokeWidth = 3f * density
    }
    private val handlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accent }
    private val gripPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        strokeWidth = 2f * density
        strokeCap = Paint.Cap.ROUND
    }
    private val playheadPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFFFFFF.toInt() }

    private val track = RectF()
    private val clip = Path()
    private val src = Rect()
    private val dst = RectF()
    private val tmp = RectF()

    private var dragging = -1 // 0 시작, 1 끝, 2 재생 위치

    fun setRange(start: Long, end: Long) {
        startMs = start.coerceIn(0L, durationMs)
        endMs = end.coerceIn(startMs, durationMs)
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        track.set(handleWidth, 0f, w - handleWidth, h.toFloat())
        clip.reset()
        clip.addRoundRect(RectF(0f, 0f, w.toFloat(), h.toFloat()), corner, corner, Path.Direction.CW)
    }

    private fun xOf(ms: Long): Float =
        if (durationMs <= 0) track.left else track.left + track.width() * (ms.toFloat() / durationMs)

    private fun msOf(x: Float): Long {
        if (durationMs <= 0 || track.width() <= 0f) return 0L
        val f = ((x - track.left) / track.width()).coerceIn(0f, 1f)
        return (f * durationMs).toLong()
    }

    override fun onDraw(canvas: Canvas) {
        val h = height.toFloat()
        canvas.save()
        canvas.clipPath(clip)
        canvas.drawRect(0f, 0f, width.toFloat(), h, bgPaint)

        // 필름스트립
        if (frames.isNotEmpty()) {
            val cell = track.width() / frames.size
            frames.forEachIndexed { i, bmp ->
                if (bmp.isRecycled) return@forEachIndexed
                dst.set(track.left + i * cell, 0f, track.left + (i + 1) * cell, h)
                // centerCrop
                val bw = bmp.width.toFloat()
                val bh = bmp.height.toFloat()
                val scale = max(dst.width() / bw, dst.height() / bh)
                val sw = dst.width() / scale
                val sh = dst.height() / scale
                val sx = (bw - sw) / 2f
                val sy = (bh - sh) / 2f
                src.set(sx.toInt(), sy.toInt(), (sx + sw).toInt(), (sy + sh).toInt())
                canvas.drawBitmap(bmp, src, dst, bitmapPaint)
            }
        }

        val sx = xOf(startMs)
        val ex = xOf(endMs)
        // 선택 밖 어둡게
        canvas.drawRect(0f, 0f, sx, h, dimPaint)
        canvas.drawRect(ex, 0f, width.toFloat(), h, dimPaint)
        canvas.restore()

        // 선택 테두리
        val half = framePaint.strokeWidth / 2f
        canvas.drawLine(sx, half, ex, half, framePaint)
        canvas.drawLine(sx, h - half, ex, h - half, framePaint)

        // 손잡이
        drawHandle(canvas, sx - handleWidth, sx, left = true)
        drawHandle(canvas, ex, ex + handleWidth, left = false)

        // 재생 위치
        if (playheadMs in startMs..endMs) {
            val px = xOf(playheadMs)
            tmp.set(px - 1.5f * density, -2f * density, px + 1.5f * density, h + 2f * density)
            canvas.drawRoundRect(tmp, 2f * density, 2f * density, playheadPaint)
        }
    }

    private fun drawHandle(canvas: Canvas, l: Float, r: Float, left: Boolean) {
        val h = height.toFloat()
        tmp.set(l, 0f, r, h)
        val rad = corner
        val path = Path()
        val radii = if (left) floatArrayOf(rad, rad, 0f, 0f, 0f, 0f, rad, rad)
        else floatArrayOf(0f, 0f, rad, rad, rad, rad, 0f, 0f)
        path.addRoundRect(tmp, radii, Path.Direction.CW)
        canvas.drawPath(path, handlePaint)
        val cx = (l + r) / 2f
        canvas.drawLine(cx, h * 0.35f, cx, h * 0.65f, gripPaint)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (durationMs <= 0 || !isEnabled) return false
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                val ds = abs(e.x - (xOf(startMs) - handleWidth / 2))
                val de = abs(e.x - (xOf(endMs) + handleWidth / 2))
                dragging = when {
                    min(ds, de) > touchRadius -> 2
                    ds <= de -> 0
                    else -> 1
                }
                handleMove(e.x)
                isPressed = true
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                handleMove(e.x)
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                if (e.actionMasked == MotionEvent.ACTION_UP) performClick()
                dragging = -1
                isPressed = false
                listener?.onTouchFinished()
                return true
            }
        }
        return super.onTouchEvent(e)
    }

    override fun performClick(): Boolean = super.performClick()

    private fun handleMove(x: Float) {
        when (dragging) {
            0 -> {
                val ms = msOf(x + handleWidth / 2).coerceIn(0L, max(0L, endMs - minRangeMs))
                if (ms != startMs) {
                    startMs = ms
                    listener?.onRangeChanged(startMs, endMs, 0)
                    invalidate()
                }
            }
            1 -> {
                val ms = msOf(x - handleWidth / 2).coerceIn(min(durationMs, startMs + minRangeMs), durationMs)
                if (ms != endMs) {
                    endMs = ms
                    listener?.onRangeChanged(startMs, endMs, 1)
                    invalidate()
                }
            }
            2 -> {
                val ms = msOf(x).coerceIn(startMs, endMs)
                playheadMs = ms
                listener?.onScrub(ms)
            }
        }
    }
}
