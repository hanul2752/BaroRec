package com.hanul.barorec

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.drawable.Icon
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.Image
import android.media.ImageReader
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.provider.Settings
import android.view.Display
import android.widget.Toast
import com.hanul.barorec.RecorderState.Phase
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.math.max
import kotlin.math.min

/**
 * 화면 녹화 포그라운드 서비스.
 * MediaProjection → VirtualDisplay → MediaRecorder(H.264/AAC) → MediaStore(Movies/BaroRec)
 */
class RecorderService : Service() {

    companion object {
        const val ACTION_START = "com.hanul.barorec.action.START"
        const val ACTION_TOGGLE_PAUSE = "com.hanul.barorec.action.TOGGLE_PAUSE"
        const val ACTION_STOP = "com.hanul.barorec.action.STOP"
        const val ACTION_CAPTURE = "com.hanul.barorec.action.CAPTURE"
        const val ACTION_CANCEL = "com.hanul.barorec.action.CANCEL"
        const val EXTRA_RESULT_CODE = "result_code"
        const val EXTRA_DATA = "data"

        private const val CHANNEL_ID = "recording"
        private const val NOTIFICATION_ID = 17
        private const val MAX_FILE_BYTES = 3_900L * 1024 * 1024
        private const val MONITOR_INTERVAL_MS = 3_000L
        private const val SECURE_CHECK_INTERVAL_MS = 2_500L
        private const val SECURE_STREAK = 3
        private const val SECURE_NOTICE_GAP_MS = 60_000L
        private const val BLACK_RATIO = 0.97

        fun command(context: Context, action: String) {
            context.startService(Intent(context, RecorderService::class.java).setAction(action))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private lateinit var settings: AppSettings
    private lateinit var notifications: NotificationManager

    private var projection: MediaProjection? = null
    private var virtualDisplay: VirtualDisplay? = null
    private var recorder: MediaRecorder? = null
    private var output: ParcelFileDescriptor? = null
    private var outputUri: Uri? = null
    private var overlay: FloatingControls? = null
    private var tapWatcher: DoubleTapWatcher? = null
    private var faceCam: FaceCam? = null
    private var drawing: DrawingOverlay? = null
    private var withFaceCam = false

    private var width = 0
    private var height = 0
    private var dpi = 0
    private var fps = 30
    private var withMic = false
    private var withInternal = false
    /** 내부 소리 녹음 시 쓰는 녹화기. null이면 MediaRecorder 경로. */
    private var codec: CodecRecorder? = null
    private var recorderStarted = false
    private var finishing = false
    private var capturing = false
    private var landscapeAtStart = false
    private var firstContentLandscape: Boolean? = null

    // 보호된 화면(검은 화면) 감지
    private var sampling = false
    private var blackStreak = 0
    private var secureDetected = false
    private var lastSecureNoticeAt = 0L

    // 녹화 시간 제한, 화면 꺼짐 일시정지
    private var timeLimitMs = 0L
    private var autoPaused = false
    private var screenReceiverRegistered = false
    private val tileRefresher: () -> Unit = { RecordTileService.refresh(this) }

    // region lifecycle

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        settings = AppSettings.of(this)
        RecorderState.addListener(tileRefresher)
        notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.channel_name), NotificationManager.IMPORTANCE_LOW).apply {
                setShowBadge(false)
            }
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START -> handleStart(intent)
            ACTION_TOGGLE_PAUSE -> togglePause()
            ACTION_STOP -> stopRecording(null)
            ACTION_CAPTURE -> capture()
            ACTION_CANCEL -> cancel()
            else -> if (!RecorderState.isActive) stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        when (RecorderState.phase) {
            Phase.RECORDING, Phase.PAUSED -> stopRecording(getString(R.string.msg_app_closed))
            Phase.STARTING, Phase.COUNTDOWN -> cancel()
            else -> Unit
        }
    }

    override fun onDestroy() {
        main.removeCallbacksAndMessages(null)
        unregisterDisplayListener()
        unregisterScreenReceiver()
        if (!finishing && RecorderState.isActive) {
            // 비정상 종료: 가능한 만큼 저장하고 정리한다.
            finishing = true
            val c = codec
            val ok = recorderStarted && if (c != null) runCatching { c.stop() }.getOrDefault(false)
                else runCatching { recorder?.stop() }.isSuccess
            codec = null
            releaseResources()
            outputUri?.let { if (ok) Storage.publish(this, it) else Storage.discard(this, it) }
            RecorderState.update(Phase.IDLE)
        }
        overlay?.dismiss()
        overlay = null
        faceCam?.dismiss()
        faceCam = null
        drawing?.dismiss()
        drawing = null
        worker.shutdown()
        RecorderState.removeListener(tileRefresher)
        RecordTileService.refresh(this)
        super.onDestroy()
    }

    // endregion

    // region start / countdown

    private fun handleStart(intent: Intent) {
        if (RecorderState.isActive) return
        val resultCode = intent.getIntExtra(EXTRA_RESULT_CODE, 0)
        val data: Intent? = if (Build.VERSION.SDK_INT >= 33) {
            intent.getParcelableExtra(EXTRA_DATA, Intent::class.java)
        } else {
            @Suppress("DEPRECATION") intent.getParcelableExtra(EXTRA_DATA)
        }

        finishing = false
        recorderStarted = false
        firstContentLandscape = null
        withFaceCam = settings.faceCam && Settings.canDrawOverlays(this) &&
            checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED &&
            FaceCam.hasFrontCamera(this)
        withInternal = settings.internalAudio &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        withMic = settings.mic &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        RecorderState.update(Phase.STARTING)

        if (!enterForeground()) {
            fail(getString(R.string.err_start, "foreground"))
            return
        }
        if (data == null) {
            fail(getString(R.string.err_no_consent))
            return
        }
        val mp = runCatching {
            getSystemService(MediaProjectionManager::class.java).getMediaProjection(resultCode, data)
        }.getOrNull()
        if (mp == null) {
            fail(getString(R.string.err_no_consent))
            return
        }
        projection = mp
        mp.registerCallback(projectionCallback, main)

        if (Storage.freeBytes() < Storage.MIN_FREE_BYTES) {
            fail(getString(R.string.err_need_space))
            return
        }

        if (Settings.canDrawOverlays(this)) {
            // 메뉴 숨기기: 카운트다운만 쓰고 메뉴 창은 띄우지 않는다. 알림이 꺼져 있으면 멈출 방법이 없으니 띄운다.
            val notificationsOn = getSystemService(NotificationManager::class.java).areNotificationsEnabled()
            val hideMenu = settings.hideMenuWhileRecording && notificationsOn
            overlay = runCatching { FloatingControls(this).also { if (!hideMenu) it.show() } }.getOrNull()
        }

        if (settings.countdown) startCountdown() else beginRecording()
    }

    private fun enterForeground(): Boolean {
        fun start(mic: Boolean) {
            var type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            if (mic) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            // 녹화 중(백그라운드) 카메라를 쓰려면 Android 11부터 카메라 유형이 필요하다.
            if (withFaceCam && Build.VERSION.SDK_INT >= 30) type = type or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
            startForeground(NOTIFICATION_ID, buildNotification(), type)
        }
        return try {
            start(withMic)
            true
        } catch (e: Exception) {
            if (!withMic) return false
            withMic = false
            runCatching { start(false) }.isSuccess
        }
    }

    private val countdownTick = object : Runnable {
        override fun run() {
            if (RecorderState.phase != Phase.COUNTDOWN) return
            val next = RecorderState.countdown - 1
            if (next <= 0) {
                RecorderState.countdown = 0
                overlay?.hideCountdown()
                // 카운트다운 숫자가 첫 프레임에 남지 않도록 잠깐 기다린다.
                main.postDelayed({ if (RecorderState.phase == Phase.COUNTDOWN) beginRecording() }, 120)
                return
            }
            RecorderState.countdown = next
            overlay?.showCountdown(next)
            RecorderState.dispatch()
            updateNotification()
            main.postDelayed(this, 1000)
        }
    }

    private fun startCountdown() {
        RecorderState.countdown = 3
        RecorderState.update(Phase.COUNTDOWN)
        overlay?.showCountdown(3)
        overlay?.refresh()
        updateNotification()
        main.postDelayed(countdownTick, 1000)
    }

    private fun cancel() {
        when (RecorderState.phase) {
            Phase.STARTING, Phase.COUNTDOWN -> {
                main.removeCallbacks(countdownTick)
                toast(getString(R.string.msg_cancelled))
                shutdown()
            }
            Phase.RECORDING, Phase.PAUSED -> stopRecording(null)
            else -> Unit
        }
    }

    private fun beginRecording() {
        val mp = projection ?: return fail(getString(R.string.err_no_consent))
        computeSize()
        if (withInternal) {
            if (startCodecRecording(mp)) {
                onRecordingStarted()
                return
            }
            withInternal = false
            toast(getString(R.string.msg_internal_failed))
        }
        try {
            prepareRecorder(withMic)
        } catch (e: Exception) {
            releaseRecorder()
            if (withMic) {
                withMic = false
                try {
                    prepareRecorder(false)
                } catch (e2: Exception) {
                    releaseRecorder()
                    return fail(getString(R.string.err_start, e2.message ?: e2.javaClass.simpleName))
                }
            } else {
                return fail(getString(R.string.err_start, e.message ?: e.javaClass.simpleName))
            }
        }
        val r = recorder ?: return fail(getString(R.string.err_start, "recorder"))
        try {
            virtualDisplay = mp.createVirtualDisplay(
                "BaroRec", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                r.surface, null, main,
            )
            r.start()
            recorderStarted = true
        } catch (e: Exception) {
            return fail(getString(R.string.err_start, e.message ?: e.javaClass.simpleName))
        }
        onRecordingStarted()
    }

    /** 내부 소리 녹음 경로로 시작한다. 실패하면 자원을 정리하고 false (VirtualDisplay는 만들지 않은 상태). */
    private fun startCodecRecording(mp: MediaProjection): Boolean {
        try {
            ensureOutput()
        } catch (e: Exception) {
            return false
        }
        val callbacks = object : CodecRecorder.Listener {
            override fun onError(error: Throwable) {
                main.post { stopRecording(getString(R.string.msg_record_error)) }
            }

            override fun onMaxSizeReached() {
                main.post { stopRecording(getString(R.string.msg_max_size)) }
            }
        }
        fun create(mic: Boolean): CodecRecorder? {
            val c = CodecRecorder(mp, output!!.fileDescriptor, width, height, fps, bitrate(),
                captureInternal = true, captureMic = mic, maxBytes = MAX_FILE_BYTES, listener = callbacks)
            return try {
                c.prepare()
                c
            } catch (e: Exception) {
                c.release()
                null
            }
        }
        // 마이크와 함께 준비하지 못하면 내부 소리만으로 다시 시도한다.
        val c = create(withMic) ?: (if (withMic) create(false)?.also { withMic = false } else null) ?: return false
        try {
            c.start()
            virtualDisplay = mp.createVirtualDisplay(
                "BaroRec", width, height, dpi,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                c.inputSurface, null, main,
            )
        } catch (e: Exception) {
            c.release()
            fail(getString(R.string.err_start, e.message ?: e.javaClass.simpleName))
            return true // 이미 정리됨: 다른 경로로 다시 시도하지 않는다.
        }
        codec = c
        recorderStarted = true
        return true
    }

    private fun onRecordingStarted() {
        if (!RecorderState.isActive || finishing) return
        RecorderState.micActive = withMic
        RecorderState.internalAudioActive = withInternal
        RecorderState.width = width
        RecorderState.height = height
        RecorderState.fps = fps
        RecorderState.markStarted()
        RecorderState.update(Phase.RECORDING)

        landscapeAtStart = isLandscape()
        getSystemService(DisplayManager::class.java).registerDisplayListener(displayListener, main)
        main.postDelayed(monitor, MONITOR_INTERVAL_MS)
        blackStreak = 0
        secureDetected = false
        lastSecureNoticeAt = 0L
        main.postDelayed(secureCheck, SECURE_CHECK_INTERVAL_MS)
        timeLimitMs = settings.timeLimitMinutes * 60_000L
        if (timeLimitMs > 0) main.postDelayed(limitCheck, 1_000L)
        autoPaused = false
        if (settings.pauseOnScreenOff) registerScreenReceiver()
        if (settings.doubleTapCapture && Settings.canDrawOverlays(this) && tapWatcher == null) {
            // 그리는 중에는 펜 입력이 두 번 누름으로 잡히지 않게 무시한다.
            tapWatcher = DoubleTapWatcher(this) { if (drawing == null) capture() }.also { it.show() }
        }
        if (withFaceCam) faceCam = runCatching { FaceCam(this).also { it.show() } }.getOrNull()
        overlay?.refresh()
        updateNotification()
    }

    @Throws(IOException::class)
    private fun ensureOutput() {
        if (outputUri == null) {
            val uri = Storage.createVideo(this, Storage.newVideoName())
                ?: throw IOException(getString(R.string.err_create_file))
            outputUri = uri
            output = contentResolver.openFileDescriptor(uri, "rw")
                ?: throw IOException(getString(R.string.err_create_file))
        }
    }

    @Throws(IOException::class)
    private fun prepareRecorder(mic: Boolean) {
        ensureOutput()
        val r = if (Build.VERSION.SDK_INT >= 31) MediaRecorder(this) else @Suppress("DEPRECATION") MediaRecorder()
        recorder = r
        if (mic) r.setAudioSource(MediaRecorder.AudioSource.MIC)
        r.setVideoSource(MediaRecorder.VideoSource.SURFACE)
        r.setOutputFormat(MediaRecorder.OutputFormat.MPEG_4)
        r.setOutputFile(output!!.fileDescriptor)
        r.setVideoEncoder(MediaRecorder.VideoEncoder.H264)
        r.setVideoSize(width, height)
        r.setVideoFrameRate(fps)
        r.setVideoEncodingBitRate(bitrate())
        if (mic) {
            r.setAudioEncoder(MediaRecorder.AudioEncoder.AAC)
            r.setAudioEncodingBitRate(128_000)
            r.setAudioSamplingRate(44_100)
            r.setAudioChannels(1)
        }
        r.setMaxFileSize(MAX_FILE_BYTES)
        r.setOnInfoListener { _, what, _ ->
            if (what == MediaRecorder.MEDIA_RECORDER_INFO_MAX_FILESIZE_REACHED) {
                main.post { stopRecording(getString(R.string.msg_max_size)) }
            }
        }
        r.setOnErrorListener { _, _, _ -> main.post { stopRecording(getString(R.string.msg_record_error)) } }
        r.prepare()
    }

    /** VirtualDisplay가 그려야 할 인코더 입력 표면. */
    private fun encoderSurface(): android.view.Surface? = codec?.inputSurface ?: recorder?.surface

    private fun bitrate(): Int {
        val bits = width.toLong() * height * fps * 0.12
        return bits.toLong().coerceIn(4_000_000L, 24_000_000L).toInt()
    }

    /** 화면 크기와 설정, 인코더 지원 범위를 바탕으로 녹화 크기를 정한다. */
    private fun computeSize() {
        val real = realSize()
        dpi = resources.displayMetrics.densityDpi
        fps = settings.fps
        val target = settings.resolution
        val shortEdge = min(real.x, real.y)
        val scale = if (shortEdge > target) target.toFloat() / shortEdge else 1f
        var w = even(real.x * scale)
        var h = even(real.y * scale)

        val caps = runCatching {
            MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos
                .filter { it.isEncoder && it.supportedTypes.any { t -> t.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
                .mapNotNull { it.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_AVC).videoCapabilities }
        }.getOrDefault(emptyList())
        fun supported(w: Int, h: Int, f: Int) =
            caps.isEmpty() || caps.any { it.areSizeAndRateSupported(w, h, f.toDouble()) }

        if (!supported(w, h, fps) && fps > 30 && supported(w, h, 30)) fps = 30
        if (!supported(w, h, fps)) {
            val aw = w / 16 * 16
            val ah = h / 16 * 16
            if (supported(aw, ah, fps)) { w = aw; h = ah }
        }
        var tries = 0
        while (!supported(w, h, fps) && tries < 8) {
            w = even(w * 0.85f) / 16 * 16
            h = even(h * 0.85f) / 16 * 16
            tries++
        }
        width = max(w, 2)
        height = max(h, 2)
    }

    private fun even(v: Float): Int = (v.toInt() / 2) * 2

    private fun realSize(): Point {
        val display = getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val p = Point()
        @Suppress("DEPRECATION") display.getRealSize(p)
        return p
    }

    private fun isLandscape(): Boolean = realSize().let { it.x > it.y }

    // endregion

    // region pause / stop

    fun togglePause() {
        autoPaused = false
        setPaused(RecorderState.phase == Phase.RECORDING)
    }

    /** [pause]가 true면 일시정지, false면 다시 시작. 상태가 이미 그렇다면 아무것도 하지 않는다. */
    private fun setPaused(pause: Boolean) {
        val from = if (pause) Phase.RECORDING else Phase.PAUSED
        if (RecorderState.phase != from) return
        val c = codec
        when (from) {
            Phase.RECORDING -> {
                if (c != null) c.pause() else {
                    val r = recorder ?: return
                    if (runCatching { r.pause() }.isFailure) return
                }
                RecorderState.markPaused()
                RecorderState.update(Phase.PAUSED)
            }
            Phase.PAUSED -> {
                if (c != null) c.resume() else {
                    val r = recorder ?: return
                    if (runCatching { r.resume() }.isFailure) return
                }
                RecorderState.markResumed()
                RecorderState.update(Phase.RECORDING)
                blackStreak = 0
                main.removeCallbacks(secureCheck)
                main.postDelayed(secureCheck, SECURE_CHECK_INTERVAL_MS)
            }
            else -> return
        }
        if (RecorderState.phase != (if (pause) Phase.PAUSED else Phase.RECORDING)) return
        overlay?.refresh()
        updateNotification()
    }

    /** 녹화를 마치고 갤러리에 저장한다. [message]가 없으면 기본 저장 안내를 띄운다. */
    fun stopRecording(message: String?) {
        if (finishing) return
        when (RecorderState.phase) {
            Phase.RECORDING, Phase.PAUSED -> Unit
            Phase.STARTING, Phase.COUNTDOWN -> return cancel()
            else -> return
        }
        finishing = true
        main.removeCallbacks(monitor)
        main.removeCallbacks(secureCheck)
        main.removeCallbacks(limitCheck)
        unregisterDisplayListener()
        unregisterScreenReceiver()
        RecorderState.markStopped()
        RecorderState.update(Phase.SAVING)
        drawing?.dismiss()
        drawing = null
        tapWatcher?.dismiss()
        tapWatcher = null
        overlay?.dismiss()
        overlay = null
        faceCam?.dismiss()
        faceCam = null
        updateNotification()

        val r = recorder
        val c = codec
        val vd = virtualDisplay
        val pfd = output
        val uri = outputUri
        recorder = null
        codec = null
        virtualDisplay = null
        output = null
        outputUri = null

        worker.execute {
            val ok = recorderStarted && if (c != null) runCatching { c.stop() }.getOrDefault(false)
                else runCatching { r?.stop() }.isSuccess
            runCatching { r?.release() }
            runCatching { vd?.release() }
            runCatching { pfd?.close() }
            if (uri != null) {
                if (ok) Storage.publish(this, uri) else Storage.discard(this, uri)
            }
            main.post {
                releaseProjection()
                if (ok) {
                    RecorderState.lastSaved = uri
                    toast(message ?: getString(R.string.msg_saved))
                } else {
                    toast(getString(R.string.msg_nothing_saved))
                }
                recorderStarted = false
                RecorderState.update(Phase.IDLE)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private fun fail(message: String?) {
        message?.let { toast(it) }
        shutdown()
    }

    /** 녹화 전 단계에서 모든 자원을 정리하고 서비스를 끝낸다. */
    private fun shutdown() {
        finishing = true
        main.removeCallbacks(countdownTick)
        main.removeCallbacks(monitor)
        main.removeCallbacks(secureCheck)
        main.removeCallbacks(limitCheck)
        unregisterDisplayListener()
        unregisterScreenReceiver()
        drawing?.dismiss()
        drawing = null
        tapWatcher?.dismiss()
        tapWatcher = null
        overlay?.dismiss()
        overlay = null
        faceCam?.dismiss()
        faceCam = null
        releaseResources()
        outputUri?.let { Storage.discard(this, it) }
        outputUri = null
        recorderStarted = false
        RecorderState.update(Phase.IDLE)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    private fun releaseResources() {
        releaseRecorder()
        codec?.release()
        codec = null
        runCatching { virtualDisplay?.release() }
        virtualDisplay = null
        runCatching { output?.close() }
        output = null
        releaseProjection()
    }

    private fun releaseRecorder() {
        runCatching { recorder?.reset() }
        runCatching { recorder?.release() }
        recorder = null
    }

    private fun releaseProjection() {
        val mp = projection ?: return
        projection = null
        runCatching { mp.unregisterCallback(projectionCallback) }
        runCatching { mp.stop() }
    }

    // endregion

    // region monitoring

    private val monitor = object : Runnable {
        override fun run() {
            if (!RecorderState.isCapturing) return
            if (Storage.freeBytes() < Storage.MIN_FREE_BYTES) {
                stopRecording(getString(R.string.msg_low_space))
                return
            }
            main.postDelayed(this, MONITOR_INTERVAL_MS)
        }
    }

    /** 일시정지 시간을 뺀 녹화 시간이 제한에 닿으면 저장하고 끝낸다. */
    private val limitCheck = object : Runnable {
        override fun run() {
            if (!RecorderState.isCapturing || timeLimitMs <= 0) return
            if (RecorderState.elapsedMs() >= timeLimitMs) {
                stopRecording(getString(R.string.msg_time_limit, (timeLimitMs / 60_000L).toInt()))
                return
            }
            main.postDelayed(this, 1_000L)
        }
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> if (RecorderState.phase == Phase.RECORDING) {
                    setPaused(true)
                    autoPaused = RecorderState.phase == Phase.PAUSED
                }
                Intent.ACTION_USER_PRESENT -> resumeAfterScreenOn()
                Intent.ACTION_SCREEN_ON -> {
                    // 잠금 화면이 없는 기기는 USER_PRESENT가 오지 않을 수 있다.
                    val keyguard = getSystemService(KeyguardManager::class.java)
                    if (keyguard?.isKeyguardLocked != true) resumeAfterScreenOn()
                }
            }
        }
    }

    private fun resumeAfterScreenOn() {
        if (!autoPaused || RecorderState.phase != Phase.PAUSED) return
        autoPaused = false
        setPaused(false)
        if (RecorderState.phase == Phase.RECORDING) toast(getString(R.string.msg_screen_on_resumed))
    }

    private fun registerScreenReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(screenReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(screenReceiver, filter)
        }
        screenReceiverRegistered = true
    }

    private fun unregisterScreenReceiver() {
        if (!screenReceiverRegistered) return
        screenReceiverRegistered = false
        runCatching { unregisterReceiver(screenReceiver) }
    }

    private val displayListener = object : DisplayManager.DisplayListener {
        override fun onDisplayAdded(displayId: Int) = Unit
        override fun onDisplayRemoved(displayId: Int) = Unit
        override fun onDisplayChanged(displayId: Int) {
            if (displayId != Display.DEFAULT_DISPLAY || !RecorderState.isCapturing) return
            // 계속 녹화 설정이면 시스템이 회전된 화면을 비율을 지켜 여백과 함께 넣어 준다.
            if (isLandscape() != landscapeAtStart && !settings.keepOnRotate) {
                stopRecording(getString(R.string.msg_orientation_saved))
            }
        }
    }

    private fun unregisterDisplayListener() {
        runCatching { getSystemService(DisplayManager::class.java).unregisterDisplayListener(displayListener) }
    }

    private val projectionCallback = object : MediaProjection.Callback() {
        override fun onStop() {
            main.post {
                if (finishing) return@post
                when (RecorderState.phase) {
                    Phase.RECORDING, Phase.PAUSED -> stopRecording(getString(R.string.msg_projection_ended))
                    Phase.STARTING, Phase.COUNTDOWN -> fail(null)
                    else -> Unit
                }
            }
        }

        override fun onCapturedContentResize(width: Int, height: Int) {
            if (width <= 0 || height <= 0) return
            val landscape = width > height
            val first = firstContentLandscape
            if (first == null) {
                firstContentLandscape = landscape
                return
            }
            if (landscape != first) {
                main.post {
                    if (RecorderState.isCapturing && !settings.keepOnRotate) stopRecording(getString(R.string.msg_size_saved))
                }
            }
        }
    }

    // endregion

    // region drawing

    /** 화면에 그리기 시작: 플로팅 메뉴를 숨기고 그리기 판과 도구 막대를 띄운다. */
    fun startDrawing() {
        if (!RecorderState.isCapturing || drawing?.isShown == true) return
        val d = DrawingOverlay(this) { stopDrawing() }
        try {
            d.show()
        } catch (e: Exception) {
            d.dismiss()
            return
        }
        drawing = d
        overlay?.setHidden(true)
    }

    fun stopDrawing() {
        drawing?.dismiss()
        drawing = null
        overlay?.setHidden(false)
    }

    // endregion

    // region capture

    /** 녹화 중인 화면을 PNG로 저장한다. 플로팅 메뉴는 잠시 숨긴다. */
    fun capture() {
        if (capturing || sampling || !RecorderState.isCapturing || virtualDisplay == null) return
        capturing = true
        overlay?.setHidden(true)
        main.postDelayed({ grabFrame() }, 180)
    }

    private fun grabFrame() {
        val vd = virtualDisplay
        if (vd == null) {
            endCapture(null)
            return
        }
        val reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
        var done = false

        fun restore() {
            encoderSurface()?.let { sf -> runCatching { vd.surface = sf } }
            runCatching { reader.close() }
        }

        val timeout = Runnable {
            if (done) return@Runnable
            done = true
            restore()
            endCapture(null)
        }

        reader.setOnImageAvailableListener({ r ->
            if (done) return@setOnImageAvailableListener
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            done = true
            main.removeCallbacks(timeout)
            val bitmap = runCatching { toBitmap(image) }.getOrNull()
            runCatching { image.close() }
            restore()
            endCapture(bitmap)
        }, main)

        try {
            vd.surface = reader.surface
        } catch (e: Exception) {
            done = true
            restore()
            endCapture(null)
            return
        }
        main.postDelayed(timeout, 1500)
    }

    private fun endCapture(bitmap: Bitmap?) {
        overlay?.setHidden(false)
        if (bitmap == null) {
            capturing = false
            toast(getString(R.string.err_capture))
            return
        }
        worker.execute {
            val uri = Storage.saveImage(this, bitmap)
            bitmap.recycle()
            main.post {
                capturing = false
                toast(getString(if (uri != null) R.string.msg_capture_saved else R.string.err_capture))
            }
        }
    }

    private fun toBitmap(image: Image): Bitmap {
        val plane = image.planes[0]
        val pixelStride = plane.pixelStride
        val rowPadding = plane.rowStride - pixelStride * image.width
        val padded = Bitmap.createBitmap(image.width + rowPadding / pixelStride, image.height, Bitmap.Config.ARGB_8888)
        padded.copyPixelsFromBuffer(plane.buffer)
        if (rowPadding == 0) return padded
        val cropped = Bitmap.createBitmap(padded, 0, 0, image.width, image.height)
        padded.recycle()
        return cropped
    }

    // endregion

    // region secure content notice

    /**
     * 화면이 계속 새까맣게 녹화되면(녹화 방지·보호된 화면) 안내한다.
     * 아주 잠깐 화면 출력을 ImageReader로 돌려 한 프레임을 살펴본 뒤 바로 녹화로 되돌린다.
     */
    private val secureCheck = object : Runnable {
        override fun run() {
            if (RecorderState.phase != Phase.RECORDING || finishing) return
            if (!capturing && !sampling) sampleFrame()
            main.postDelayed(this, SECURE_CHECK_INTERVAL_MS)
        }
    }

    private fun sampleFrame() {
        val vd = virtualDisplay ?: return
        val reader = runCatching { ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2) }.getOrNull() ?: return
        sampling = true
        var done = false

        fun finish(black: Boolean?) {
            if (done) return
            done = true
            encoderSurface()?.let { sf -> runCatching { vd.surface = sf } }
            runCatching { reader.close() }
            sampling = false
            if (black != null) onSample(black)
        }

        val timeout = Runnable { finish(null) } // 화면 변화가 없으면 판단하지 않는다.
        reader.setOnImageAvailableListener({ r ->
            val image = runCatching { r.acquireLatestImage() }.getOrNull() ?: return@setOnImageAvailableListener
            val black = runCatching { isMostlyBlack(image) }.getOrNull()
            runCatching { image.close() }
            main.removeCallbacks(timeout)
            finish(black)
        }, main)
        if (runCatching { vd.surface = reader.surface }.isFailure) {
            finish(null)
            return
        }
        main.postDelayed(timeout, 400)
    }

    private fun isMostlyBlack(image: Image): Boolean {
        val plane = image.planes[0]
        // 플로팅 메뉴 영역은 화면 좌표 → 녹화 좌표로 바꿔서 제외한다.
        val real = realSize()
        val sx = image.width.toFloat() / real.x
        val sy = image.height.toFloat() / real.y
        val exclude = listOfNotNull(overlay?.screenBounds(), faceCam?.screenBounds()).map { b ->
            android.graphics.Rect((b.left * sx).toInt(), (b.top * sy).toInt(), (b.right * sx).toInt() + 1, (b.bottom * sy).toInt() + 1)
        }
        return BlackFrame.ratio(plane.buffer, image.width, image.height, plane.rowStride, plane.pixelStride, exclude) >= BLACK_RATIO
    }

    private fun onSample(black: Boolean) {
        if (!black) {
            blackStreak = 0
            if (secureDetected) {
                secureDetected = false
                updateNotification()
            }
            return
        }
        blackStreak++
        if (blackStreak < SECURE_STREAK || secureDetected) return
        secureDetected = true
        updateNotification()
        val now = System.currentTimeMillis()
        if (now - lastSecureNoticeAt >= SECURE_NOTICE_GAP_MS) {
            lastSecureNoticeAt = now
            Toast.makeText(applicationContext, R.string.msg_secure_detected, Toast.LENGTH_LONG).show()
        }
    }

    // endregion

    // region notification

    private fun updateNotification() {
        if (finishing && RecorderState.phase == Phase.IDLE) return
        runCatching { notifications.notify(NOTIFICATION_ID, buildNotification()) }
    }

    private fun buildNotification(): Notification {
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = Notification.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_rec)
            .setColor(getColor(R.color.accent))
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setShowWhen(false)
            .setCategory(Notification.CATEGORY_SERVICE)
        if (Build.VERSION.SDK_INT >= 31) {
            builder.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
        }

        val detailBase = buildString {
            append(RecorderState.width).append('×').append(RecorderState.height)
            append(" · ").append(RecorderState.fps).append("fps · ")
            append(getString(audioLabel(RecorderState.micActive, RecorderState.internalAudioActive)))
        }
        val withLimit = if (timeLimitMs > 0) detailBase + " · " + getString(R.string.notif_time_limit, (timeLimitMs / 60_000L).toInt()) else detailBase
        val detail = if (secureDetected) getString(R.string.notif_secure) + " · " + withLimit else withLimit

        when (RecorderState.phase) {
            Phase.COUNTDOWN -> builder
                .setContentTitle(getString(R.string.notif_countdown, RecorderState.countdown))
                .addAction(action(ACTION_CANCEL, R.string.cancel, R.drawable.ic_close))
            Phase.RECORDING -> builder
                .setContentTitle(getString(R.string.notif_recording))
                .setContentText(detail)
                .setShowWhen(true)
                .setUsesChronometer(true)
                .setWhen(System.currentTimeMillis() - RecorderState.elapsedMs())
                .addAction(action(ACTION_TOGGLE_PAUSE, R.string.action_pause, R.drawable.ic_pause))
                .addAction(action(ACTION_CAPTURE, R.string.action_capture, R.drawable.ic_camera))
                .addAction(action(ACTION_STOP, R.string.action_stop, R.drawable.ic_stop))
            Phase.PAUSED -> builder
                .setContentTitle(getString(R.string.notif_paused) + " · " + Formats.clock(RecorderState.elapsedMs()))
                .setContentText(detail)
                .addAction(action(ACTION_TOGGLE_PAUSE, R.string.action_resume, R.drawable.ic_play))
                .addAction(action(ACTION_CAPTURE, R.string.action_capture, R.drawable.ic_camera))
                .addAction(action(ACTION_STOP, R.string.action_stop, R.drawable.ic_stop))
            Phase.SAVING -> builder.setContentTitle(getString(R.string.notif_saving))
            else -> builder.setContentTitle(getString(R.string.notif_preparing))
        }
        return builder.build()
    }

    private fun action(action: String, label: Int, icon: Int): Notification.Action {
        val pi = PendingIntent.getService(
            this, action.hashCode(),
            Intent(this, RecorderService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        return Notification.Action.Builder(Icon.createWithResource(this, icon), getString(label), pi).build()
    }

    // endregion

    private fun audioLabel(mic: Boolean, internal: Boolean): Int = when {
        mic && internal -> R.string.audio_both
        internal -> R.string.audio_internal
        mic -> R.string.notif_mic
        else -> R.string.notif_silent
    }

    private fun toast(message: String) {
        Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
    }
}
