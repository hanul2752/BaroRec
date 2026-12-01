package com.hanul.barorec

import android.app.Activity
import android.app.AlertDialog
import android.os.Build
import android.view.View
import android.view.WindowInsets

object Insets {

    /** 시스템 바 뒤까지 그리고, 지정한 뷰에 시스템 바 높이만큼 여백을 준다. */
    fun applyEdgeToEdge(activity: Activity, root: View, top: Boolean, bottom: Boolean, bottomView: View? = null) {
        val window = activity.window
        if (Build.VERSION.SDK_INT >= 30) {
            window.setDecorFitsSystemWindows(false)
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
        }
        val base = intArrayOf(root.paddingLeft, root.paddingTop, root.paddingRight, root.paddingBottom)
        val bottomTarget = bottomView ?: root
        val bottomBase = bottomTarget.paddingBottom
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars: IntArray = if (Build.VERSION.SDK_INT >= 30) {
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                intArrayOf(i.left, i.top, i.right, i.bottom)
            } else {
                @Suppress("DEPRECATION")
                intArrayOf(insets.systemWindowInsetLeft, insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight, insets.systemWindowInsetBottom)
            }
            val l = bars[0]
            val t = bars[1]
            val r = bars[2]
            val b = bars[3]
            root.setPadding(base[0] + l, base[1] + if (top) t else 0, base[2] + r,
                if (bottomTarget === root) base[3] + if (bottom) b else 0 else base[3])
            if (bottomTarget !== root) {
                bottomTarget.setPadding(bottomTarget.paddingLeft, bottomTarget.paddingTop, bottomTarget.paddingRight,
                    bottomBase + if (bottom) b else 0)
            }
            insets
        }
        root.requestApplyInsets()
    }
}

/** 대화상자 버튼을 앱 색으로 맞춘다. */
fun AlertDialog.tintButtons(): AlertDialog {
    val accent = context.getColor(R.color.accent)
    val text2 = context.getColor(R.color.text2)
    getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
    getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(text2)
    return this
}
