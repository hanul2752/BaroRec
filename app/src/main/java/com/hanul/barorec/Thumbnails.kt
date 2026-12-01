package com.hanul.barorec

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.util.Size
import android.widget.ImageView
import java.util.concurrent.Executors

/** 갤러리 썸네일을 백그라운드에서 읽어 캐시한다. */
class Thumbnails(context: Context) {

    private val resolver = context.applicationContext.contentResolver
    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newFixedThreadPool(2)
    private val cache = object : LruCache<Long, Bitmap>(24 * 1024 * 1024) {
        override fun sizeOf(key: Long, value: Bitmap) = value.byteCount
    }

    fun load(video: Storage.Video, into: ImageView) {
        into.tag = video.id
        val cached = cache.get(video.id)
        if (cached != null) {
            into.setImageBitmap(cached)
            return
        }
        into.setImageDrawable(null)
        executor.execute {
            val bitmap = runCatching { resolver.loadThumbnail(video.uri, Size(360, 480), null) }.getOrNull()
                ?: return@execute
            cache.put(video.id, bitmap)
            main.post {
                if (into.tag == video.id) {
                    into.alpha = 0f
                    into.setImageBitmap(bitmap)
                    into.animate().alpha(1f).setDuration(160).start()
                }
            }
        }
    }

    fun clear() = cache.evictAll()

    fun shutdown() = executor.shutdownNow()
}
