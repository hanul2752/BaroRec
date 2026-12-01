package com.hanul.barorec

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object Formats {

    /** 00:00 또는 0:00:00 */
    fun clock(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    /** 00:00.0 */
    fun precise(ms: Long): String {
        val safe = ms.coerceAtLeast(0)
        val m = safe / 60_000
        val s = (safe % 60_000) / 1000
        val d = (safe % 1000) / 100
        return String.format(Locale.US, "%02d:%02d.%d", m, s, d)
    }

    /** 9.6초, 1분 4초 */
    fun length(ms: Long): String {
        val safe = ms.coerceAtLeast(0)
        return if (safe < 60_000) String.format(Locale.KOREA, "%.1f초", safe / 1000f)
        else "${safe / 60_000}분 ${(safe % 60_000) / 1000}초"
    }

    fun size(bytes: Long): String = when {
        bytes >= 1L shl 30 -> String.format(Locale.US, "%.2fGB", bytes / (1L shl 30).toDouble())
        bytes >= 1L shl 20 -> String.format(Locale.US, "%.1fMB", bytes / (1L shl 20).toDouble())
        else -> String.format(Locale.US, "%dKB", (bytes / 1024).coerceAtLeast(1))
    }

    fun date(ms: Long): String = SimpleDateFormat("M월 d일 a h:mm", Locale.KOREA).format(Date(ms))

    fun fileStamp(): String = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
}
