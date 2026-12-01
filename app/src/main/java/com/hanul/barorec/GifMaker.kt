package com.hanul.barorec

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.OutputStream

/** 영상의 한 구간을 GIF로 만든다 (초당 10장, 짧은 변 최대 360px). */
object GifMaker {
    const val MAX_LENGTH_MS = 10_000L
    private const val FPS = 10
    private const val MAX_SHORT_EDGE = 360

    /** 짧은 변을 [MAX_SHORT_EDGE] 이하로 줄이고 짝수로 맞춘 크기. */
    fun outputSize(width: Int, height: Int): Pair<Int, Int> {
        val shortEdge = minOf(width, height)
        val scale = if (shortEdge > MAX_SHORT_EDGE) MAX_SHORT_EDGE.toFloat() / shortEdge else 1f
        return maxOf(2, (width * scale).toInt() / 2 * 2) to maxOf(2, (height * scale).toInt() / 2 * 2)
    }

    fun frameCount(startMs: Long, endMs: Long): Int = maxOf(1, ((endMs - startMs) * FPS / 1000).toInt())

    /** 성공하면 true. [onProgress] 0~100 */
    fun make(
        context: Context,
        source: Uri,
        startMs: Long,
        endMs: Long,
        out: OutputStream,
        onProgress: (Int) -> Unit,
        isCancelled: () -> Boolean,
    ): Boolean {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(context, source)
            val count = frameCount(startMs, endMs)
            var encoder: GifEncoder? = null
            var outW = 0
            var outH = 0
            var pixels = IntArray(0)
            for (i in 0 until count) {
                if (isCancelled()) return false
                val timeUs = (startMs + i * 1000L / FPS) * 1000
                val frame = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST) ?: continue
                if (encoder == null) {
                    val (w, h) = outputSize(frame.width, frame.height)
                    outW = w
                    outH = h
                    pixels = IntArray(w * h)
                    encoder = GifEncoder(out, w, h)
                }
                val scaled = if (frame.width == outW && frame.height == outH) frame
                    else Bitmap.createScaledBitmap(frame, outW, outH, true)
                scaled.getPixels(pixels, 0, outW, 0, 0, outW, outH)
                if (scaled !== frame) scaled.recycle()
                frame.recycle()
                encoder.addFrame(pixels, 100 / FPS)
                onProgress(((i + 1) * 100 / count).coerceIn(0, 100))
            }
            val enc = encoder ?: return false
            enc.finish()
            return true
        } catch (e: Exception) {
            return false
        } finally {
            runCatching { retriever.release() }
        }
    }
}
