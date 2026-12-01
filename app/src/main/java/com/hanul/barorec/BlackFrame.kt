package com.hanul.barorec

import android.graphics.Rect
import java.nio.ByteBuffer

/**
 * RGBA 프레임에서 거의 완전한 검정 픽셀(RGB 모두 10 미만)의 비율을 격자 표본으로 구한다.
 * [exclude] 영역(플로팅 메뉴, 페이스캠 등)은 세지 않는다.
 */
object BlackFrame {

    fun ratio(buffer: ByteBuffer, width: Int, height: Int, rowStride: Int, pixelStride: Int, exclude: List<Rect> = emptyList()): Double {
        if (width <= 0 || height <= 0) return 0.0
        val step = maxOf(8, minOf(width, height) / 48)
        var total = 0
        var black = 0
        var y = 0
        while (y < height) {
            var x = 0
            while (x < width) {
                val i = y * rowStride + x * pixelStride
                val skip = exclude.any { it.contains(x, y) }
                if (!skip && i + 2 < buffer.limit()) {
                    val r = buffer.get(i).toInt() and 0xFF
                    val g = buffer.get(i + 1).toInt() and 0xFF
                    val b = buffer.get(i + 2).toInt() and 0xFF
                    total++
                    if (r < 10 && g < 10 && b < 10) black++
                }
                x += step
            }
            y += step
        }
        return if (total == 0) 0.0 else black.toDouble() / total
    }
}
