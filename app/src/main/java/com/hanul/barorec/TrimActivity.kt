package com.hanul.barorec

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import android.widget.VideoView
import com.hanul.barorec.ui.TrimRangeView
import java.io.File
import java.io.FileInputStream
import java.io.RandomAccessFile
import java.util.concurrent.Executors

/** 영상 앞뒤 자르기. 사본 저장 또는 원본 덮어쓰기. */
class TrimActivity : Activity() {

    companion object {
        private const val EXTRA_OWNED = "owned"

        fun intent(context: Context, uri: Uri, owned: Boolean): Intent =
            Intent(context, TrimActivity::class.java)
                .setData(uri)
                .putExtra(EXTRA_OWNED, owned)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }

    private val main = Handler(Looper.getMainLooper())
    private val executor = Executors.newSingleThreadExecutor()

    private lateinit var uri: Uri
    private var owned = false

    private lateinit var video: VideoView
    private lateinit var play: ImageView
    private lateinit var loading: View
    private lateinit var range: TrimRangeView
    private lateinit var startLabel: TextView
    private lateinit var endLabel: TextView
    private lateinit var lengthLabel: TextView
    private lateinit var saving: View

    private var player: MediaPlayer? = null
    private var durationMs = 0L
    private var frames: List<Bitmap> = emptyList()
    private var destroyed = false

    private val playbackTick = object : Runnable {
        override fun run() {
            if (!video.isPlaying) {
                updatePlayIcon()
                return
            }
            val pos = video.currentPosition.toLong()
            range.playheadMs = pos
            if (pos >= range.endMs) {
                video.pause()
                seekPreview(range.endMs)
                updatePlayIcon()
                return
            }
            main.postDelayed(this, 30)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_trim)
        Insets.applyEdgeToEdge(this, findViewById(R.id.root), top = true, bottom = true)

        uri = intent.data ?: run {
            finish()
            return
        }
        owned = intent.getBooleanExtra(EXTRA_OWNED, false)

        video = findViewById(R.id.video)
        play = findViewById(R.id.play)
        loading = findViewById(R.id.loading)
        range = findViewById(R.id.range)
        startLabel = findViewById(R.id.start_label)
        endLabel = findViewById(R.id.end_label)
        lengthLabel = findViewById(R.id.length_label)
        saving = findViewById(R.id.saving)

        findViewById<View>(R.id.back).setOnClickListener { finish() }
        play.setOnClickListener { togglePlay() }
        findViewById<View>(R.id.preview_frame).setOnClickListener { togglePlay() }
        findViewById<View>(R.id.save_copy).setOnClickListener { save(overwrite = false) }
        findViewById<View>(R.id.save_gif).setOnClickListener { saveGif() }
        findViewById<View>(R.id.save_scene).setOnClickListener { saveScene() }
        findViewById<View>(R.id.overwrite).apply {
            alpha = if (owned) 1f else 0.5f
            setOnClickListener { confirmOverwrite() }
        }
        setControlsEnabled(false)

        range.listener = object : TrimRangeView.Listener {
            override fun onRangeChanged(startMs: Long, endMs: Long, which: Int) {
                if (video.isPlaying) video.pause()
                updateLabels()
                seekPreview(if (which == 0) startMs else endMs)
                range.playheadMs = -1
                updatePlayIcon()
            }

            override fun onScrub(positionMs: Long) {
                if (video.isPlaying) video.pause()
                seekPreview(positionMs)
                updatePlayIcon()
            }

            override fun onTouchFinished() = Unit
        }

        video.setOnPreparedListener { mp ->
            player = mp
            mp.isLooping = false
            val d = mp.duration.toLong()
            if (d > 0 && durationMs == 0L) {
                durationMs = d
                range.durationMs = d
                range.minRangeMs = minOf(1000L, d)
                updateLabels()
                loadFrames()
            }
            loading.visibility = View.GONE
            setControlsEnabled(true)
            seekPreview(range.startMs)
        }
        video.setOnCompletionListener { updatePlayIcon() }
        video.setOnErrorListener { _, _, _ ->
            toast(getString(R.string.trim_preview_error))
            finish()
            true
        }
        video.setVideoURI(uri)
    }

    override fun onPause() {
        super.onPause()
        if (video.isPlaying) video.pause()
        updatePlayIcon()
    }

    override fun onDestroy() {
        destroyed = true
        main.removeCallbacksAndMessages(null)
        executor.shutdownNow()
        runCatching { video.stopPlayback() }
        frames.forEach { it.recycle() }
        super.onDestroy()
    }

    private fun setControlsEnabled(enabled: Boolean) {
        range.isEnabled = enabled
        play.isEnabled = enabled
        findViewById<View>(R.id.save_copy).isEnabled = enabled
        findViewById<View>(R.id.overwrite).isEnabled = enabled
    }

    private fun updateLabels() {
        startLabel.text = Formats.precise(range.startMs)
        endLabel.text = Formats.precise(range.endMs)
        lengthLabel.text = getString(R.string.trim_selected, Formats.length(range.endMs - range.startMs))
    }

    private fun updatePlayIcon() {
        val playing = video.isPlaying
        play.setImageResource(if (playing) R.drawable.ic_pause else R.drawable.ic_play)
        play.animate().alpha(if (playing) 0f else 1f).setDuration(180).start()
    }

    private fun seekPreview(ms: Long) {
        val mp = player
        if (mp != null) {
            runCatching { mp.seekTo(ms, MediaPlayer.SEEK_CLOSEST) }
                .onFailure { video.seekTo(ms.toInt()) }
        } else {
            video.seekTo(ms.toInt())
        }
    }

    private fun togglePlay() {
        if (durationMs <= 0) return
        if (video.isPlaying) {
            video.pause()
            updatePlayIcon()
            return
        }
        val pos = video.currentPosition.toLong()
        if (pos < range.startMs || pos >= range.endMs - 100) seekPreview(range.startMs)
        video.start()
        updatePlayIcon()
        main.removeCallbacks(playbackTick)
        main.postDelayed(playbackTick, 30)
    }

    private fun loadFrames() {
        val count = 8
        val duration = durationMs
        executor.execute {
            val retriever = MediaMetadataRetriever()
            val result = ArrayList<Bitmap>()
            try {
                retriever.setDataSource(this, uri)
                for (i in 0 until count) {
                    if (destroyed) break
                    val us = duration * 1000 * (2 * i + 1) / (2 * count)
                    retriever.getScaledFrameAtTime(us, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 160, 284)
                        ?.let { result += it }
                }
            } catch (e: Exception) {
                // 썸네일이 없어도 자르기는 할 수 있다.
            } finally {
                runCatching { retriever.release() }
            }
            main.post {
                if (destroyed) {
                    result.forEach { it.recycle() }
                } else {
                    frames = result
                    range.frames = result
                }
            }
        }
    }

    private fun confirmOverwrite() {
        if (!owned) {
            toast(getString(R.string.trim_read_only))
            return
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.trim_overwrite_title)
            .setMessage(R.string.trim_overwrite_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.trim_overwrite_confirm) { _, _ -> save(overwrite = true) }
            .show()
            .tintButtons()
    }

    private fun save(overwrite: Boolean) {
        if (durationMs <= 0) return
        val startMs = range.startMs
        val endMs = range.endMs
        if (endMs - startMs < minOf(1000L, durationMs)) {
            toast(getString(R.string.trim_too_short))
            return
        }
        if (video.isPlaying) video.pause()
        saving.visibility = View.VISIBLE
        val startUs = startMs * 1000
        // 끝까지 선택했으면 마지막 샘플까지 포함되도록 여유를 둔다.
        val endUs = if (endMs >= durationMs) Long.MAX_VALUE / 4 else endMs * 1000

        executor.execute {
            val ok = if (overwrite) overwriteOriginal(startUs, endUs) else saveCopy(startUs, endUs)
            main.post {
                if (destroyed) return@post
                saving.visibility = View.GONE
                if (ok) {
                    toast(getString(if (overwrite) R.string.trim_saved_overwrite else R.string.trim_saved_copy))
                    setResult(RESULT_OK)
                    finish()
                } else {
                    toast(getString(R.string.trim_failed))
                }
            }
        }
    }

    /** 지금 미리보기에 보이는 장면을 원래 화질의 사진(PNG)으로 저장한다. */
    private fun saveScene() {
        if (durationMs <= 0) return
        if (video.isPlaying) video.pause()
        updatePlayIcon()
        val positionMs = video.currentPosition.toLong().coerceIn(0L, durationMs)
        val app = applicationContext
        val source = uri
        executor.execute {
            val retriever = MediaMetadataRetriever()
            val saved = try {
                retriever.setDataSource(app, source)
                val frame = retriever.getFrameAtTime(positionMs * 1000, MediaMetadataRetriever.OPTION_CLOSEST)
                frame?.let { bmp -> Storage.saveImage(app, bmp).also { bmp.recycle() } }
            } catch (e: Exception) {
                null
            } finally {
                runCatching { retriever.release() }
            }
            main.post {
                if (destroyed) return@post
                toast(if (saved != null) getString(R.string.scene_saved, Formats.precise(positionMs)) else getString(R.string.scene_failed))
            }
        }
    }

    private fun saveGif() {
        if (durationMs <= 0) return
        val startMs = range.startMs
        val endMs = range.endMs
        val length = endMs - startMs
        if (length > GifMaker.MAX_LENGTH_MS) {
            toast(getString(R.string.gif_too_long, Formats.length(length)))
            return
        }
        if (video.isPlaying) video.pause()
        val text = findViewById<TextView>(R.id.saving_text)
        text.text = getString(R.string.gif_progress, 0)
        saving.visibility = View.VISIBLE
        val app = applicationContext
        executor.execute {
            var size = 0L
            val saved = Storage.saveGif(app) { out ->
                val counting = object : java.io.FilterOutputStream(out) {
                    override fun write(b: Int) { out.write(b); size++ }
                    override fun write(b: ByteArray, off: Int, len: Int) { out.write(b, off, len); size += len }
                }
                GifMaker.make(app, this.uri, startMs, endMs, counting,
                    onProgress = { p -> main.post { if (!destroyed) text.text = getString(R.string.gif_progress, p) } },
                    isCancelled = { destroyed },
                )
            }
            main.post {
                if (destroyed) return@post
                saving.visibility = View.GONE
                text.setText(R.string.trim_saving)
                toast(if (saved != null) getString(R.string.gif_saved, Formats.size(size)) else getString(R.string.gif_failed))
            }
        }
    }

    private fun saveCopy(startUs: Long, endUs: Long): Boolean {
        val target = Storage.createVideo(this, Storage.newVideoName("_edit")) ?: return false
        val ok = runCatching {
            contentResolver.openFileDescriptor(target, "rw")?.use { pfd ->
                VideoTrimmer.trim(this, uri, startUs, endUs, pfd.fileDescriptor)
            } ?: false
        }.getOrDefault(false)
        if (ok) Storage.publish(this, target) else Storage.discard(this, target)
        return ok
    }

    private fun overwriteOriginal(startUs: Long, endUs: Long): Boolean {
        val temp = File(cacheDir, "trim_${System.currentTimeMillis()}.mp4")
        try {
            val trimmed = RandomAccessFile(temp, "rw").use { raf ->
                VideoTrimmer.trim(this, uri, startUs, endUs, raf.fd)
            }
            if (!trimmed || temp.length() == 0L) return false
            val out = contentResolver.openOutputStream(uri, "wt") ?: return false
            out.use { o -> FileInputStream(temp).use { it.copyTo(o, 256 * 1024) } }
            return true
        } catch (e: Exception) {
            return false
        } finally {
            temp.delete()
        }
    }

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
