package com.hanul.barorec

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore

/** MediaStore(갤러리) 저장과 조회. */
object Storage {

    val VIDEO_DIR: String = Environment.DIRECTORY_MOVIES + "/BaroRec"
    val PICTURE_DIR: String = Environment.DIRECTORY_PICTURES + "/BaroRec"
    const val MIN_FREE_BYTES = 250L * 1024 * 1024

    data class Video(
        val uri: Uri,
        val id: Long,
        val name: String,
        val dateMs: Long,
        val durationMs: Long,
        val size: Long,
        val width: Int,
        val height: Int,
    ) {
        val title: String get() = name.substringBeforeLast('.')
    }

    private val videoCollection: Uri
        get() = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    private val imageCollection: Uri
        get() = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)

    fun newVideoName(suffix: String = ""): String = "BaroRec_${Formats.fileStamp()}$suffix.mp4"

    /** 저장 대기(pending) 상태의 영상 항목을 만든다. */
    fun createVideo(context: Context, displayName: String): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, "video/mp4")
            put(MediaStore.MediaColumns.RELATIVE_PATH, VIDEO_DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        return runCatching { context.contentResolver.insert(videoCollection, values) }.getOrNull()
    }

    fun publish(context: Context, uri: Uri) {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
        runCatching { context.contentResolver.update(uri, values, null, null) }
    }

    fun discard(context: Context, uri: Uri) {
        runCatching { context.contentResolver.delete(uri, null, null) }
    }

    fun saveImage(context: Context, bitmap: Bitmap): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "BaroRec_${Formats.fileStamp()}.png")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/png")
            put(MediaStore.MediaColumns.RELATIVE_PATH, PICTURE_DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = runCatching { resolver.insert(imageCollection, values) }.getOrNull() ?: return null
        val ok = runCatching {
            resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) } == true
        }.getOrDefault(false)
        if (!ok) {
            discard(context, uri)
            return null
        }
        publish(context, uri)
        return uri
    }

    /** GIF를 Pictures/BaroRec에 저장한다. [write]가 false를 돌려주면 지운다. */
    fun saveGif(context: Context, write: (java.io.OutputStream) -> Boolean): Uri? {
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "BaroRec_${Formats.fileStamp()}.gif")
            put(MediaStore.MediaColumns.MIME_TYPE, "image/gif")
            put(MediaStore.MediaColumns.RELATIVE_PATH, PICTURE_DIR)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = runCatching { resolver.insert(imageCollection, values) }.getOrNull() ?: return null
        val ok = runCatching {
            resolver.openOutputStream(uri)?.use { raw ->
                val buffered = java.io.BufferedOutputStream(raw, 256 * 1024)
                val result = write(buffered)
                buffered.flush()
                result
            } == true
        }.getOrDefault(false)
        if (!ok) {
            discard(context, uri)
            return null
        }
        publish(context, uri)
        return uri
    }

    fun videos(context: Context): List<Video> {
        val projection = arrayOf(
            MediaStore.MediaColumns._ID,
            MediaStore.MediaColumns.DISPLAY_NAME,
            MediaStore.MediaColumns.DATE_ADDED,
            MediaStore.Video.VideoColumns.DURATION,
            MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.WIDTH,
            MediaStore.MediaColumns.HEIGHT,
        )
        val result = ArrayList<Video>()
        runCatching {
            context.contentResolver.query(
                videoCollection,
                projection,
                "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?",
                arrayOf("$VIDEO_DIR%"),
                "${MediaStore.MediaColumns.DATE_ADDED} DESC",
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    result += Video(
                        uri = ContentUris.withAppendedId(videoCollection, id),
                        id = id,
                        name = c.getString(1) ?: "",
                        dateMs = c.getLong(2) * 1000,
                        durationMs = c.getLong(3),
                        size = c.getLong(4),
                        width = c.getInt(5),
                        height = c.getInt(6),
                    )
                }
            }
        }
        return result
    }

    fun freeBytes(): Long = runCatching {
        StatFs(Environment.getExternalStorageDirectory().path).availableBytes
    }.getOrDefault(Long.MAX_VALUE)
}
