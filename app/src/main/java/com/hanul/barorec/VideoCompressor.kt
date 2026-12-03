package com.hanul.barorec

import android.content.Context
import android.graphics.SurfaceTexture
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.media.MediaMuxer
import android.net.Uri
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLExt
import android.opengl.EGLSurface
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.os.Handler
import android.os.HandlerThread
import android.view.Surface
import java.io.FileDescriptor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer

/**
 * 영상을 작은 해상도·비트레이트로 다시 인코딩해 용량을 줄인다.
 * 영상: 디코더 → SurfaceTexture(OpenGL 텍스처) → 크기를 줄여 그리기 → 인코더 입력 표면.
 * 소리: 다시 인코딩하지 않고 그대로 복사한다.
 */
class VideoCompressor(
    private val context: Context,
    private val source: Uri,
    /** 짧은 변 기준 목표 해상도 (예: 1080). 0이면 해상도를 그대로 둔다(화질 유지). */
    private val targetShortEdge: Int,
    private val output: FileDescriptor,
    private val onProgress: (Int) -> Unit,
    private val isCancelled: () -> Boolean,
) {
    companion object {
        private const val TIMEOUT_US = 10_000L

        /** 원본 크기에서 짧은 변을 [target] 이하로 줄이고 16의 배수로 맞춘 크기. target 0은 그대로. */
        fun outputSize(width: Int, height: Int, target: Int): Pair<Int, Int> {
            val shortEdge = minOf(width, height)
            val scale = if (target > 0 && shortEdge > target) target.toFloat() / shortEdge else 1f
            fun align(v: Float) = maxOf(16, (v.toInt() / 16) * 16)
            return align(width * scale) to align(height * scale)
        }

        /**
         * 화질 우선 비트레이트. 다만 원본 비트레이트([sourceBps])의 70%를 넘지 않게 해서
         * 용량이 실제로 줄어들게 한다.
         */
        fun bitrateFor(width: Int, height: Int, fps: Int, sourceBps: Long = 0L): Int {
            var bps = (width.toLong() * height * fps * 0.10).toLong().coerceIn(2_000_000L, 16_000_000L)
            if (sourceBps > 0) bps = minOf(bps, (sourceBps * 0.7).toLong()).coerceAtLeast(1_000_000L)
            return bps.toInt()
        }
    }

    /** 성공하면 true. 취소되거나 실패하면 false. */
    fun run(): Boolean {
        val pfd = context.contentResolver.openFileDescriptor(source, "r") ?: return false
        val videoEx = MediaExtractor()
        val audioEx = MediaExtractor()
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var gl: GlPipeline? = null
        var muxer: MediaMuxer? = null
        var muxerStarted = false
        try {
            videoEx.setDataSource(pfd.fileDescriptor)
            audioEx.setDataSource(pfd.fileDescriptor)
            var videoTrack = -1
            var audioTrack = -1
            for (i in 0 until videoEx.trackCount) {
                val mime = videoEx.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
                if (videoTrack < 0 && mime.startsWith("video/")) videoTrack = i
                if (audioTrack < 0 && mime.startsWith("audio/")) audioTrack = i
            }
            if (videoTrack < 0) return false
            videoEx.selectTrack(videoTrack)
            val inFormat = videoEx.getTrackFormat(videoTrack)
            val inMime = inFormat.getString(MediaFormat.KEY_MIME) ?: return false
            val srcW = inFormat.getInteger(MediaFormat.KEY_WIDTH)
            val srcH = inFormat.getInteger(MediaFormat.KEY_HEIGHT)
            val durationUs = if (inFormat.containsKey(MediaFormat.KEY_DURATION)) inFormat.getLong(MediaFormat.KEY_DURATION) else 0L
            val fps = if (inFormat.containsKey(MediaFormat.KEY_FRAME_RATE)) inFormat.getInteger(MediaFormat.KEY_FRAME_RATE).coerceIn(10, 60) else 30
            val rotation = rotationOf()
            // 회전은 픽셀을 돌리지 않고 파일 정보로만 옮긴다.
            if (inFormat.containsKey(MediaFormat.KEY_ROTATION)) inFormat.removeKey(MediaFormat.KEY_ROTATION)

            val (outW, outH) = outputSize(srcW, srcH, targetShortEdge)
            val sourceBps = if (durationUs > 0) pfd.statSize * 8L * 1_000_000L / durationUs else 0L
            val outFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, outW, outH).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface)
                setInteger(MediaFormat.KEY_BIT_RATE, bitrateFor(outW, outH, fps, sourceBps))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 2)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
            encoder = enc
            enc.configure(outFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            val pipeline = GlPipeline(enc.createInputSurface(), outW, outH)
            gl = pipeline
            enc.start()

            val dec = MediaCodec.createDecoderByType(inMime)
            decoder = dec
            dec.configure(inFormat, pipeline.decoderSurface, null, 0)
            dec.start()

            val mux = MediaMuxer(output, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = mux
            if (rotation != 0) mux.setOrientationHint(rotation)
            var audioOut = -1
            if (audioTrack >= 0) {
                audioEx.selectTrack(audioTrack)
                audioOut = mux.addTrack(audioEx.getTrackFormat(audioTrack))
            }
            var videoOut = -1

            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var decoderDone = false
            var encoderDone = false
            var lastProgress = -1

            while (!encoderDone) {
                if (isCancelled()) return false

                // 1) 추출기 → 디코더
                if (!inputDone) {
                    val inIndex = dec.dequeueInputBuffer(TIMEOUT_US)
                    if (inIndex >= 0) {
                        val buffer = dec.getInputBuffer(inIndex)!!
                        val size = videoEx.readSampleData(buffer, 0)
                        if (size < 0) {
                            dec.queueInputBuffer(inIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputDone = true
                        } else {
                            dec.queueInputBuffer(inIndex, 0, size, videoEx.sampleTime, 0)
                            videoEx.advance()
                        }
                    }
                }

                // 2) 디코더 → GL → 인코더
                if (!decoderDone) {
                    val outIndex = dec.dequeueOutputBuffer(info, TIMEOUT_US)
                    if (outIndex >= 0) {
                        val render = info.size > 0
                        val pts = info.presentationTimeUs
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        dec.releaseOutputBuffer(outIndex, render)
                        if (render && pipeline.awaitNewImage()) {
                            pipeline.drawFrame(pts * 1000)
                            if (durationUs > 0) {
                                val p = (pts * 100 / durationUs).toInt().coerceIn(0, 99)
                                if (p != lastProgress) {
                                    lastProgress = p
                                    onProgress(p)
                                }
                            }
                        }
                        if (eos) {
                            enc.signalEndOfInputStream()
                            decoderDone = true
                        }
                    }
                }

                // 3) 인코더 → 먹서
                while (true) {
                    val encIndex = enc.dequeueOutputBuffer(info, if (decoderDone) TIMEOUT_US else 0L)
                    if (encIndex == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (encIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        videoOut = mux.addTrack(enc.outputFormat)
                        mux.start()
                        muxerStarted = true
                        continue
                    }
                    if (encIndex < 0) continue
                    val data = enc.getOutputBuffer(encIndex)
                    val config = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                    if (!config && info.size > 0 && data != null && muxerStarted) {
                        data.position(info.offset)
                        data.limit(info.offset + info.size)
                        mux.writeSampleData(videoOut, data, info)
                    }
                    enc.releaseOutputBuffer(encIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) {
                        encoderDone = true
                        break
                    }
                }
            }

            // 4) 소리 복사
            if (audioOut >= 0 && muxerStarted) {
                val buffer = ByteBuffer.allocateDirect(1024 * 1024)
                while (true) {
                    if (isCancelled()) return false
                    val size = audioEx.readSampleData(buffer, 0)
                    if (size < 0) break
                    info.set(0, size, audioEx.sampleTime,
                        if (audioEx.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
                    mux.writeSampleData(audioOut, buffer, info)
                    audioEx.advance()
                }
            }
            if (!muxerStarted) return false
            mux.stop()
            muxerStarted = false
            onProgress(100)
            return true
        } catch (e: Exception) {
            return false
        } finally {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            runCatching { decoder?.stop() }
            runCatching { decoder?.release() }
            runCatching { encoder?.stop() }
            runCatching { encoder?.release() }
            gl?.release()
            runCatching { videoEx.release() }
            runCatching { audioEx.release() }
            runCatching { pfd.close() }
        }
    }

    private fun rotationOf(): Int {
        val r = MediaMetadataRetriever()
        return try {
            r.setDataSource(context, source)
            r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION)?.toIntOrNull()
                ?.takeIf { it in setOf(0, 90, 180, 270) } ?: 0
        } catch (e: Exception) {
            0
        } finally {
            runCatching { r.release() }
        }
    }

    /**
     * EGL 컨텍스트(인코더 입력 표면에 그림) + 디코더 출력을 받는 SurfaceTexture.
     */
    private class GlPipeline(encoderSurface: Surface, private val width: Int, private val height: Int) {
        private var display: EGLDisplay = EGL14.EGL_NO_DISPLAY
        private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
        private var eglSurface: EGLSurface = EGL14.EGL_NO_SURFACE
        private val inputSurface = encoderSurface
        private val thread = HandlerThread("BaroRec-compress-gl").also { it.start() }
        private val lock = Object()
        private var frameAvailable = false
        private val texture: Int
        private val surfaceTexture: SurfaceTexture
        val decoderSurface: Surface
        private val program: Int
        private val aPosition: Int
        private val aTexCoord: Int
        private val uTexMatrix: Int
        private val stMatrix = FloatArray(16)
        private val vertices: FloatBuffer

        init {
            display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
            val version = IntArray(2)
            check(EGL14.eglInitialize(display, version, 0, version, 1)) { "eglInitialize" }
            val attribs = intArrayOf(
                EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
                EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
                EGLExt.EGL_RECORDABLE_ANDROID, 1,
                EGL14.EGL_NONE,
            )
            val configs = arrayOfNulls<EGLConfig>(1)
            val count = IntArray(1)
            check(EGL14.eglChooseConfig(display, attribs, 0, configs, 0, 1, count, 0) && count[0] > 0) { "eglChooseConfig" }
            eglContext = EGL14.eglCreateContext(display, configs[0], EGL14.EGL_NO_CONTEXT,
                intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
            check(eglContext != EGL14.EGL_NO_CONTEXT) { "eglCreateContext" }
            eglSurface = EGL14.eglCreateWindowSurface(display, configs[0], inputSurface, intArrayOf(EGL14.EGL_NONE), 0)
            check(eglSurface != EGL14.EGL_NO_SURFACE) { "eglCreateWindowSurface" }
            check(EGL14.eglMakeCurrent(display, eglSurface, eglSurface, eglContext)) { "eglMakeCurrent" }

            program = buildProgram()
            aPosition = GLES20.glGetAttribLocation(program, "aPosition")
            aTexCoord = GLES20.glGetAttribLocation(program, "aTexCoord")
            uTexMatrix = GLES20.glGetUniformLocation(program, "uTexMatrix")

            val tex = IntArray(1)
            GLES20.glGenTextures(1, tex, 0)
            texture = tex[0]
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
            GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

            surfaceTexture = SurfaceTexture(texture)
            surfaceTexture.setOnFrameAvailableListener({
                synchronized(lock) {
                    frameAvailable = true
                    lock.notifyAll()
                }
            }, Handler(thread.looper))
            decoderSurface = Surface(surfaceTexture)

            // x, y, s, t (화면 전체를 덮는 사각형)
            val data = floatArrayOf(
                -1f, -1f, 0f, 0f,
                1f, -1f, 1f, 0f,
                -1f, 1f, 0f, 1f,
                1f, 1f, 1f, 1f,
            )
            vertices = ByteBuffer.allocateDirect(data.size * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
                put(data)
                position(0)
            }
        }

        /** 디코더가 새 프레임을 그릴 때까지 기다린다 (최대 2.5초). */
        fun awaitNewImage(): Boolean {
            synchronized(lock) {
                val deadline = System.currentTimeMillis() + 2500
                while (!frameAvailable) {
                    val left = deadline - System.currentTimeMillis()
                    if (left <= 0) return false
                    lock.wait(left)
                }
                frameAvailable = false
            }
            surfaceTexture.updateTexImage()
            return true
        }

        fun drawFrame(presentationNs: Long) {
            surfaceTexture.getTransformMatrix(stMatrix)
            GLES20.glViewport(0, 0, width, height)
            GLES20.glClearColor(0f, 0f, 0f, 1f)
            GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT)
            GLES20.glUseProgram(program)
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
            GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, texture)
            vertices.position(0)
            GLES20.glVertexAttribPointer(aPosition, 2, GLES20.GL_FLOAT, false, 16, vertices)
            GLES20.glEnableVertexAttribArray(aPosition)
            vertices.position(2)
            GLES20.glVertexAttribPointer(aTexCoord, 2, GLES20.GL_FLOAT, false, 16, vertices)
            GLES20.glEnableVertexAttribArray(aTexCoord)
            GLES20.glUniformMatrix4fv(uTexMatrix, 1, false, stMatrix, 0)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
            EGLExt.eglPresentationTimeANDROID(display, eglSurface, presentationNs)
            EGL14.eglSwapBuffers(display, eglSurface)
        }

        private fun buildProgram(): Int {
            val vs = """
                attribute vec4 aPosition;
                attribute vec4 aTexCoord;
                uniform mat4 uTexMatrix;
                varying vec2 vTexCoord;
                void main() {
                    gl_Position = aPosition;
                    vTexCoord = (uTexMatrix * aTexCoord).xy;
                }
            """.trimIndent()
            val fs = """
                #extension GL_OES_EGL_image_external : require
                precision mediump float;
                varying vec2 vTexCoord;
                uniform samplerExternalOES sTexture;
                void main() {
                    gl_FragColor = texture2D(sTexture, vTexCoord);
                }
            """.trimIndent()
            fun compile(type: Int, src: String): Int {
                val shader = GLES20.glCreateShader(type)
                GLES20.glShaderSource(shader, src)
                GLES20.glCompileShader(shader)
                val ok = IntArray(1)
                GLES20.glGetShaderiv(shader, GLES20.GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { "shader: " + GLES20.glGetShaderInfoLog(shader) }
                return shader
            }
            val p = GLES20.glCreateProgram()
            GLES20.glAttachShader(p, compile(GLES20.GL_VERTEX_SHADER, vs))
            GLES20.glAttachShader(p, compile(GLES20.GL_FRAGMENT_SHADER, fs))
            GLES20.glLinkProgram(p)
            val ok = IntArray(1)
            GLES20.glGetProgramiv(p, GLES20.GL_LINK_STATUS, ok, 0)
            check(ok[0] != 0) { "link: " + GLES20.glGetProgramInfoLog(p) }
            return p
        }

        fun release() {
            runCatching { decoderSurface.release() }
            runCatching { surfaceTexture.release() }
            if (display != EGL14.EGL_NO_DISPLAY) {
                EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
                if (eglSurface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, eglSurface)
                if (eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, eglContext)
                EGL14.eglReleaseThread()
                EGL14.eglTerminate(display)
            }
            display = EGL14.EGL_NO_DISPLAY
            runCatching { inputSurface.release() }
            thread.quitSafely()
        }
    }
}
