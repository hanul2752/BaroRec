package com.hanul.barorec.ui

import android.content.Context
import android.util.AttributeSet
import android.widget.FrameLayout

/** 너비에 맞춰 높이를 [ratio](높이/너비)로 정하는 FrameLayout. 모서리는 배경 모양대로 자른다. */
class RatioFrameLayout @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : FrameLayout(context, attrs) {

    var ratio: Float = 4f / 3f
        set(value) {
            field = value
            requestLayout()
        }

    init {
        clipToOutline = true
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        val height = (width * ratio).toInt()
        super.onMeasure(
            MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
            MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY),
        )
    }

}
