package com.hanul.barorec.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import com.hanul.barorec.R
import kotlin.math.min

/**
 * 큰 원형 녹화 버튼.
 * 대기: 빨간 원 / 녹화 중: 둥근 사각형(정지) + 퍼지는 링 / 일시정지: 주황 링 / 카운트다운: 숫자.
 */
class RecordButton @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    enum class Mode { IDLE, BUSY, COUNTDOWN, RECORDING, PAUSED }

    var mode: Mode = Mode.IDLE
        set(value) {
            if (field == value) return
            field = value
            animateMorph(if (value == Mode.RECORDING || value == Mode.PAUSED) 1f else 0f)
            updatePulse()
            contentDescription = context.getString(
                when (value) {
                    Mode.RECORDING, Mode.PAUSED -> R.string.action_stop
                    Mode.COUNTDOWN -> R.string.cancel
                    else -> R.string.tab_record
                }
            )
            invalidate()
        }

    var countdown: Int = 0
        set(value) {
            field = value
            invalidate()
        }

    private val accent = context.getColor(R.color.accent)
    private val amber = context.getColor(R.color.amber)
    private val text = context.getColor(R.color.text)
    private val surface = context.getColor(R.color.surface2)
    private val stroke = context.getColor(R.color.stroke)
    private val density = resources.displayMetrics.density

    private val fill = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val glow = Paint(Paint.ANTI_ALIAS_FLAG)
    private val label = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textAlign = Paint.Align.CENTER
        typeface = Typeface.DEFAULT_BOLD
        color = text
    }
    private val rect = RectF()

    private var morph = 0f // 0 = 원, 1 = 정지 사각형
    private var pulse = 0f
    private var glowKey = 0
    private var morphAnimator: ValueAnimator? = null
    private var pulseAnimator: ValueAnimator? = null

    init {
        isClickable = true
        isFocusable = true
        contentDescription = context.getString(R.string.tab_record)
    }

    private fun animateMorph(target: Float) {
        morphAnimator?.cancel()
        morphAnimator = ValueAnimator.ofFloat(morph, target).apply {
            duration = 320
            interpolator = PathInterpolator(0.2f, 0f, 0f, 1f)
            addUpdateListener {
                morph = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    private fun updatePulse() {
        val shouldPulse = mode == Mode.RECORDING || mode == Mode.IDLE
        if (shouldPulse && isAttachedToWindow) {
            if (pulseAnimator == null) {
                pulseAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
                    duration = 1800
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        pulse = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        } else {
            pulseAnimator?.cancel()
            pulseAnimator = null
            pulse = 0f
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updatePulse()
    }

    override fun onDetachedFromWindow() {
        pulseAnimator?.cancel()
        pulseAnimator = null
        morphAnimator?.cancel()
        super.onDetachedFromWindow()
    }

    override fun setPressed(pressed: Boolean) {
        super.setPressed(pressed)
        animate().cancel()
        animate().scaleX(if (pressed) 0.95f else 1f).scaleY(if (pressed) 0.95f else 1f).setDuration(120).start()
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val maxR = min(width, height) / 2f
        val ringR = maxR * 0.70f
        val active = when (mode) {
            Mode.PAUSED -> amber
            else -> accent
        }

        // 은은한 빛
        val glowAlpha = when (mode) {
            Mode.RECORDING -> 0.34f
            Mode.PAUSED -> 0.18f
            Mode.IDLE -> 0.22f
            else -> 0.16f
        }
        val key = maxR.toInt() * 31 + active * 17 + (glowAlpha * 100).toInt()
        if (key != glowKey) {
            glowKey = key
            glow.shader = RadialGradient(
                cx, cy, maxR,
                intArrayOf(withAlpha(active, glowAlpha), withAlpha(active, 0f)),
                floatArrayOf(0.45f, 1f), Shader.TileMode.CLAMP,
            )
        }
        canvas.drawCircle(cx, cy, maxR, glow)

        // 퍼지는 링
        if (pulseAnimator != null) {
            val r = ringR + (maxR - ringR) * pulse
            ring.strokeWidth = 2f * density
            ring.color = withAlpha(active, (1f - pulse) * if (mode == Mode.RECORDING) 0.6f else 0.3f)
            canvas.drawCircle(cx, cy, r, ring)
        }

        // 바탕 원 + 테두리
        fill.color = surface
        canvas.drawCircle(cx, cy, ringR, fill)
        ring.strokeWidth = 3f * density
        ring.color = when (mode) {
            Mode.RECORDING, Mode.PAUSED -> active
            else -> stroke
        }
        canvas.drawCircle(cx, cy, ringR, ring)

        if (mode == Mode.COUNTDOWN) {
            label.textSize = ringR * 0.9f
            val y = cy - (label.descent() + label.ascent()) / 2f
            canvas.drawText(countdown.toString(), cx, y, label)
            return
        }

        // 가운데 모양: 원 → 둥근 사각형
        val circleR = ringR * 0.72f
        val squareHalf = ringR * 0.38f
        val half = circleR + (squareHalf - circleR) * morph
        val corner = half + (ringR * 0.12f - half) * morph
        rect.set(cx - half, cy - half, cx + half, cy + half)
        fill.color = if (mode == Mode.BUSY) withAlpha(active, 0.5f) else active
        canvas.drawRoundRect(rect, corner, corner, fill)
    }

    private fun withAlpha(color: Int, alpha: Float): Int {
        val a = (alpha.coerceIn(0f, 1f) * 255).toInt()
        return (color and 0x00FFFFFF) or (a shl 24)
    }
}
