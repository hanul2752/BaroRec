package com.hanul.barorec

import android.annotation.SuppressLint
import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import java.io.FileDescriptor
import java.nio.ByteBuffer

/**
 * 재인코딩 없이 MP4의 앞뒤를 자른다 (MediaExtractor → MediaMuxer).
 * 영상 시작점은 [startUs] 이후 첫 키프레임에 맞춰진다.
 */
object VideoTrimmer {

    private const val DEFAULT_BUFFER = 4 * 1024 * 1024
    /** B-프레임 때문에 끝점 뒤에서 조금 더 읽어 본다. */
    private const val END_SLACK_US = 1_000_000L

    private class Track(
        val extractor: MediaExtractor,
        val outIndex: Int,
        val isVideo: Boolean,
        val buffer: ByteBuffer,
    ) {
        var finished = false
    }

    /** 성공하면 true. [output]은 쓰기 가능하고 탐색 가능한 파일이어야 한다. */
    @SuppressLint("WrongConstant")
    fun trim(context: Context, source: Uri, startUs: Long, endUs: Long, output: FileDescriptor): Boolean {
        if (endUs <= startUs) return false
        val input = context.contentResolver.openFileDescriptor(source, "r") ?: return false
        val extractors = ArrayList<MediaExtractor>()
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            val probe = MediaExtractor().also { extractors += it }
            probe.setDataSource(input.fileDescriptor)
            var videoTrack = -1
            var audioTrack = -1
            for (i in 0 until probe.trackCount) {
                val mime = probe.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (videoTrack < 0 && mime.startsWith("video/")) videoTrack = i
                if (audioTrack < 0 && mime.startsWith("audio/")) audioTrack = i
            }
            if (videoTrack < 0) return false

            val mux = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            rotationOf(context, source)?.let { mux.setOrientationHint(it) }

            // 영상: 시작점 이후 첫 키프레임부터
            val video = MediaExtractor().also { extractors += it }
            video.setDataSource(input.fileDescriptor)
            video.selectTrack(videoTrack)
            video.seekTo(startUs, MediaExtractor.SEEK_TO_NEXT_SYNC)
            var t0 = video.sampleTime
            if (t0 < 0 || t0 >= endUs) {
                video.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                t0 = video.sampleTime
            }
            if (t0 < 0 || t0 >= endUs) return false

            val videoFormat = probe.getTrackFormat(videoTrack)
            val tracks = ArrayList<Track>()
            tracks += Track(video, mux.addTrack(videoFormat), true, ByteBuffer.allocateDirect(bufferSize(videoFormat)))

            if (audioTrack >= 0) {
                val audioFormat = probe.getTrackFormat(audioTrack)
                val audio = MediaExtractor().also { extractors += it }
                audio.setDataSource(input.fileDescriptor)
                audio.selectTrack(audioTrack)
                audio.seekTo(t0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
                tracks += Track(audio, mux.addTrack(audioFormat), false, ByteBuffer.allocateDirect(bufferSize(audioFormat)))
            }

            mux.start()
            muxerStarted = true
            val info = MediaCodec.BufferInfo()
            var wroteVideo = false

            // 두 트랙을 시간순으로 섞어 쓴다.
            while (true) {
                val next = tracks.filter { !it.finished }.minByOrNull { it.extractor.sampleTime } ?: break
                val ex = next.extractor
                val time = ex.sampleTime
                if (time < 0) {
                    next.finished = true
                    continue
                }
                val isSync = (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0
                if (time > endUs && (isSync || !next.isVideo || time > endUs + END_SLACK_US)) {
                    next.finished = true
                    continue
                }
                val size = ex.readSampleData(next.buffer, 0)
                if (size < 0) {
                    next.finished = true
                    continue
                }
                if (time in t0..endUs) {
                    info.set(0, size, time - t0, if (isSync) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(next.outIndex, next.buffer, info)
                    if (next.isVideo) wroteVideo = true
                }
                ex.advance()
            }
            mux.stop()
            muxerStarted = false
            return wroteVideo
        } catch (e: Exception) {
            return false
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            extractors.forEach { runCatching { it.release() } }
            runCatching { input.close() }
        }
    }

    private fun bufferSize(format: MediaFormat): Int =
        if (format.containsKey(MediaFormat.KEY_MAX_INPUT_SIZE)) {
            maxOf(format.getInteger(MediaFormat.KEY_MAX_INPUT_SIZE), DEFAULT_BUFFER)
        } else {
            DEFAULT_BUFFER
        }

    private fun rotationOf(context: Context, uri: Uri): Int? {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(context, uri)
            retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
                ?.takeIf { it in setOf(0, 90, 180, 270) }
        } catch (e: Exception) {
            null
        } finally {
            runCatching { retriever.release() }
        }
    }
}
