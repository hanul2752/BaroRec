package com.hanul.barorec

import android.annotation.SuppressLint
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * 내부 소리(다른 앱의 재생 소리)까지 녹음하는 녹화기.
 * 영상: Surface 입력 H.264 인코더 / 소리: 내부 소리 + 마이크를 섞어 AAC 인코딩 / MediaMuxer로 MP4 저장.
 *
 * 소리는 실제 시간에 맞춰(20ms 단위) 읽고, 데이터가 모자라면 무음으로 채워 영상과 싱크를 유지한다.
 * 일시정지 동안에는 영상 프레임이 들어오지 않게 하고(VirtualDisplay 표면을 뗀다),
 * 그 시간만큼 영상 시각을 앞으로 당긴다.
 */
class CodecRecorder(
    private val projection: MediaProjection,
    private val output: FileDescriptor,
    private val width: Int,
    private val height: Int,
    private val fps: Int,
    private val bitrate: Int,
    private val captureInternal: Boolean,
    private val captureMic: Boolean,
    private val maxBytes: Long,
    private val listener: Listener,
) {
    interface Listener {
        fun onError(error: Throwable)
        fun onMaxSizeReached()
    }

    companion object {
        private const val SAMPLE_RATE = 44_100
        private const val CHANNELS = 2
        private const val AUDIO_BITRATE = 192_000
        /** AAC 한 프레임의 샘플 수 */
        private const val CHUNK_FRAMES = 1024
        private const val TIMEOUT_US = 10_000L

        /**
         * 스테레오 내부 소리와 모노 마이크를 더해 스테레오로 만든다. 범위를 넘으면 잘라낸다.
         * [frames]개 프레임을 처리하고, 없는 입력은 무음으로 본다.
         */
        fun mix(stereo: ShortArray?, mono: ShortArray?, out: ShortArray, frames: Int) {
            for (i in 0 until frames) {
                val m = mono?.get(i)?.toInt() ?: 0
                val l = (stereo?.get(i * 2)?.toInt() ?: 0) + m
                val r = (stereo?.get(i * 2 + 1)?.toInt() ?: 0) + m
                out[i * 2] = l.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
                out[i * 2 + 1] = r.coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        }
    }

    lateinit var inputSurface: Surface
        private set

    private lateinit var videoCodec: MediaCodec
    private var audioCodec: MediaCodec? = null
    private var playbackRecord: AudioRecord? = null
    private var micRecord: AudioRecord? = null
    private val muxer = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)

    private val lock = Object()
    private var videoTrack = -1
    private var audioTrack = -1
    private var muxerStarted = false
    private val pending = ArrayList<Pair<Int, Pair<ByteArray, MediaCodec.BufferInfo>>>()
    private var bytesWritten = 0L
    private var maxNotified = false
    private var lastVideoPts = -1L
    private var lastAudioPts = -1L
    var videoSamples = 0
        private set

    @Volatile private var running = false
    @Volatile private var paused = false
    private var baseUs = 0L
    /** 일시정지 기록: [시작 시각(us), 길이(us)] */
    private val pauses = ArrayList<LongArray>()
    private var pauseStartUs = -1L

    private var videoThread: Thread? = null
    private var audioThread: Thread? = null

    val hasAudio: Boolean get() = audioCodec != null

    /** 인코더와 녹음기를 준비한다. 실패하면 예외를 던진다. */
    @SuppressLint("MissingPermission")
    fun prepare() {
        val videoFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
            setInteger(MediaFormat.KEY_BIT_RATE, bitrate)
            setInteger(MediaFormat.KEY_FRAME_RATE, fps)
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
            // 화면이 멈춰 있어도 프레임이 끊기지 않도록 이전 프레임을 반복한다.
            setLong(MediaFormat.KEY_REPEAT_PREVIOUS_FRAME_AFTER, 100_000L)
        }
        videoCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        videoCodec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        inputSurface = videoCodec.createInputSurface()

        if (!captureInternal && !captureMic) return

        val audioFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, SAMPLE_RATE, CHANNELS).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BITRATE)
            setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, CHUNK_FRAMES * CHANNELS * 2 * 2)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        codec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        audioCodec = codec

        if (captureInternal) {
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                .build()
            val config = AudioPlaybackCaptureConfiguration.Builder(projection)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
            val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT)
            val record = AudioRecord.Builder()
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(min * 4, SAMPLE_RATE * CHANNELS * 2 / 2))
                .setAudioPlaybackCaptureConfig(config)
                .build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IllegalStateException("playback capture init failed")
            }
            playbackRecord = record
        }
        if (captureMic) {
            val format = AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(SAMPLE_RATE)
                .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                .build()
            val min = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val record = AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(format)
                .setBufferSizeInBytes(maxOf(min * 4, SAMPLE_RATE * 2 / 2))
                .build()
            if (record.state != AudioRecord.STATE_INITIALIZED) {
                record.release()
                throw IllegalStateException("mic init failed")
            }
            micRecord = record
        }
    }

    fun start() {
        running = true
        baseUs = System.nanoTime() / 1000
        videoCodec.start()
        audioCodec?.start()
        playbackRecord?.startRecording()
        micRecord?.startRecording()
        videoThread = Thread({ guarded { drainVideo() } }, "BaroRec-video").also { it.start() }
        if (audioCodec != null) {
            audioThread = Thread({ guarded { audioLoop() } }, "BaroRec-audio").also { it.start() }
        }
    }

    fun pause() {
        synchronized(lock) {
            if (paused) return
            paused = true
            pauseStartUs = System.nanoTime() / 1000
        }
    }

    fun resume() {
        synchronized(lock) {
            if (!paused) return
            val now = System.nanoTime() / 1000
            pauses += longArrayOf(pauseStartUs, now - pauseStartUs)
            paused = false
        }
    }

    /** 녹화를 마치고 파일을 닫는다. 영상이 한 프레임이라도 저장되었으면 true. */
    fun stop(): Boolean {
        running = false
        runCatching { videoCodec.signalEndOfInputStream() }
        runCatching { audioThread?.join(3000) }
        runCatching { videoThread?.join(3000) }
        var ok: Boolean
        synchronized(lock) {
            ok = muxerStarted && videoSamples > 0
            if (muxerStarted) ok = ok && runCatching { muxer.stop() }.isSuccess
            muxerStarted = false
        }
        release()
        return ok
    }

    /** 시작하지 못했을 때 자원을 정리한다. */
    fun release() {
        runCatching { playbackRecord?.stop() }
        runCatching { playbackRecord?.release() }
        runCatching { micRecord?.stop() }
        runCatching { micRecord?.release() }
        runCatching { videoCodec.stop() }
        runCatching { videoCodec.release() }
        runCatching { audioCodec?.stop() }
        runCatching { audioCodec?.release() }
        runCatching { muxer.release() }
        runCatching { inputSurface.release() }
    }

    private inline fun guarded(block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            if (running) listener.onError(t)
        }
    }

    // region video

    private fun drainVideo() {
        val info = MediaCodec.BufferInfo()
        var eosWaitStart = 0L
        while (true) {
            val index = videoCodec.dequeueOutputBuffer(info, TIMEOUT_US)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(isVideo = true, format = videoCodec.outputFormat)
                index >= 0 -> {
                    val buffer = videoCodec.getOutputBuffer(index)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!config && info.size > 0 && buffer != null) {
                        val pts = videoPts(info.presentationTimeUs)
                        if (pts >= 0) {
                            info.presentationTimeUs = pts
                            write(isVideo = true, buffer = buffer, info = info)
                        }
                    }
                    videoCodec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> if (!running) {
                    if (eosWaitStart == 0L) eosWaitStart = System.nanoTime()
                    if (System.nanoTime() - eosWaitStart > 2_000_000_000L) return
                }
            }
        }
    }

    /**
     * 일시정지한 시간을 빼고, 시작 시각 기준의 단조 증가 시각으로 바꾼다.
     * 일시정지 구간에 만들어진 프레임(반복 프레임 포함)은 -1을 돌려 버린다.
     */
    private fun videoPts(rawUs: Long): Long {
        var paused = 0L
        synchronized(lock) {
            if (this.paused && rawUs >= pauseStartUs) return -1
            for (p in pauses) {
                if (rawUs >= p[0] && rawUs < p[0] + p[1]) return -1
                if (p[0] <= rawUs) paused += p[1]
            }
        }
        var pts = (rawUs - baseUs - paused).coerceAtLeast(0)
        if (pts <= lastVideoPts) pts = lastVideoPts + 1
        lastVideoPts = pts
        return pts
    }

    // endregion

    // region audio

    private fun audioLoop() {
        val codec = audioCodec ?: return
        val playback = ShortArray(CHUNK_FRAMES * CHANNELS)
        val mic = ShortArray(CHUNK_FRAMES)
        val mixed = ShortArray(CHUNK_FRAMES * CHANNELS)
        val bytes = ByteBuffer.allocate(mixed.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        val info = MediaCodec.BufferInfo()
        var framesWritten = 0L
        var clockStartNs = System.nanoTime()
        var pausedNs = 0L
        var pauseBeganNs = 0L

        while (running) {
            if (paused) {
                if (pauseBeganNs == 0L) pauseBeganNs = System.nanoTime()
                // 일시정지 중 들어온 소리는 버린다.
                playbackRecord?.read(playback, 0, playback.size, AudioRecord.READ_NON_BLOCKING)
                micRecord?.read(mic, 0, mic.size, AudioRecord.READ_NON_BLOCKING)
                drainAudio(codec, info, endOfStream = false)
                Thread.sleep(10)
                continue
            }
            if (pauseBeganNs != 0L) {
                pausedNs += System.nanoTime() - pauseBeganNs
                pauseBeganNs = 0L
            }
            val elapsedNs = System.nanoTime() - clockStartNs - pausedNs
            val dueFrames = elapsedNs * SAMPLE_RATE / 1_000_000_000L - framesWritten
            if (dueFrames < CHUNK_FRAMES) {
                drainAudio(codec, info, endOfStream = false)
                Thread.sleep(5)
                continue
            }
            if (dueFrames > SAMPLE_RATE) {
                // 1초 이상 밀렸으면(기기 멈춤 등) 시계를 다시 맞춘다.
                clockStartNs = System.nanoTime() - (framesWritten * 1_000_000_000L / SAMPLE_RATE) - pausedNs
            }

            readFully(playbackRecord, playback)
            readFully(micRecord, mic)
            mix(if (playbackRecord != null) playback else null, if (micRecord != null) mic else null, mixed, CHUNK_FRAMES)
            bytes.clear()
            bytes.asShortBuffer().put(mixed)
            val pts = framesWritten * 1_000_000L / SAMPLE_RATE
            queueAudio(codec, bytes.array(), mixed.size * 2, pts, endOfStream = false)
            framesWritten += CHUNK_FRAMES
            drainAudio(codec, info, endOfStream = false)
        }
        queueAudio(codec, ByteArray(0), 0, framesWritten * 1_000_000L / SAMPLE_RATE, endOfStream = true)
        drainAudio(codec, info, endOfStream = true)
    }

    /** 지금 읽을 수 있는 만큼 읽고, 모자란 부분은 무음(0)으로 채운다. */
    private fun readFully(record: AudioRecord?, target: ShortArray) {
        if (record == null) return
        var read = 0
        while (read < target.size) {
            val n = record.read(target, read, target.size - read, AudioRecord.READ_NON_BLOCKING)
            if (n <= 0) break
            read += n
        }
        if (read < target.size) java.util.Arrays.fill(target, read, target.size, 0.toShort())
    }

    private fun queueAudio(codec: MediaCodec, data: ByteArray, size: Int, ptsUs: Long, endOfStream: Boolean) {
        var waited = 0
        while (waited < 50) {
            val index = codec.dequeueInputBuffer(TIMEOUT_US)
            if (index >= 0) {
                val input = codec.getInputBuffer(index) ?: return
                input.clear()
                if (size > 0) input.put(data, 0, minOf(size, input.remaining()))
                val flags = if (endOfStream) MediaCodec.BUFFER_FLAG_END_OF_STREAM else 0
                codec.queueInputBuffer(index, 0, if (size > 0) minOf(size, input.capacity()) else 0, ptsUs, flags)
                return
            }
            waited++
        }
    }

    private fun drainAudio(codec: MediaCodec, info: MediaCodec.BufferInfo, endOfStream: Boolean) {
        var tries = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, if (endOfStream) TIMEOUT_US else 0L)
            when {
                index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> addTrack(isVideo = false, format = codec.outputFormat)
                index >= 0 -> {
                    val buffer = codec.getOutputBuffer(index)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!config && info.size > 0 && buffer != null) {
                        if (info.presentationTimeUs <= lastAudioPts) info.presentationTimeUs = lastAudioPts + 1
                        lastAudioPts = info.presentationTimeUs
                        write(isVideo = false, buffer = buffer, info = info)
                    }
                    codec.releaseOutputBuffer(index, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
                }
                else -> {
                    if (!endOfStream) return
                    if (++tries > 200) return // 2초
                }
            }
        }
    }

    // endregion

    // region muxer

    private fun addTrack(isVideo: Boolean, format: MediaFormat) {
        synchronized(lock) {
            if (muxerStarted) return
            if (isVideo && videoTrack < 0) videoTrack = muxer.addTrack(format)
            if (!isVideo && audioTrack < 0) audioTrack = muxer.addTrack(format)
            val ready = videoTrack >= 0 && (audioCodec == null || audioTrack >= 0)
            if (ready) {
                muxer.start()
                muxerStarted = true
                for ((track, sample) in pending) {
                    muxer.writeSampleData(track, ByteBuffer.wrap(sample.first), sample.second)
                }
                pending.clear()
            }
        }
    }

    private fun write(isVideo: Boolean, buffer: ByteBuffer, info: MediaCodec.BufferInfo) {
        var reachedMax = false
        synchronized(lock) {
            buffer.position(info.offset)
            buffer.limit(info.offset + info.size)
            if (!muxerStarted) {
                // 다른 트랙 형식이 정해질 때까지 잠시 보관한다.
                val track = if (isVideo) videoTrack else audioTrack
                if (track < 0 && isVideo) return
                val copy = ByteArray(info.size)
                buffer.get(copy)
                val copiedInfo = MediaCodec.BufferInfo().apply { set(0, info.size, info.presentationTimeUs, info.flags) }
                if (pending.size < 300) pending += (if (isVideo) videoTrack else audioTrack) to (copy to copiedInfo)
                if (isVideo) videoSamples++
                return
            }
            val track = if (isVideo) videoTrack else audioTrack
            if (track < 0) return
            muxer.writeSampleData(track, buffer, info)
            if (isVideo) videoSamples++
            bytesWritten += info.size
            if (bytesWritten >= maxBytes && !maxNotified) {
                maxNotified = true
                reachedMax = true
            }
        }
        if (reachedMax) listener.onMaxSizeReached()
    }

    // endregion
}
