package com.hanul.barorec

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.PixelFormat
import android.graphics.Point
import android.graphics.Rect
import android.graphics.SurfaceTexture
import android.graphics.drawable.GradientDrawable
import android.hardware.camera2.CameraCaptureSession
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraDevice
import android.hardware.camera2.CameraManager
import android.hardware.camera2.CaptureRequest
import android.hardware.camera2.params.OutputConfiguration
import android.hardware.camera2.params.SessionConfiguration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.Size
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.GestureDetector
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewOutlineProvider
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.hypot

/**
 * 전면 카메라 화면을 다른 앱 위에 원형으로 띄운다. 화면 녹화에 그대로 찍힌다.
 * 끌어서 이동, 두 번 탭하면 크기 변경, 길게 누르면 이번 녹화에서 숨김.
 */
class FaceCam(private val service: Context) {

    companion object {
        /** 원 지름(dp): 작게, 보통, 크게 */
        val SIZES_DP = intArrayOf(96, 128, 168)

        /** 기기에 전면 카메라가 있는지. */
        fun hasFrontCamera(context: Context): Boolean = frontCameraId(context.getSystemService(CameraManager::class.java)) != null

        private fun frontCameraId(manager: CameraManager?): String? = runCatching {
            manager?.cameraIdList?.firstOrNull {
                manager.getCameraCharacteristics(it).get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_FRONT
            }
        }.getOrNull()

        /**
         * 정사각형 뷰([viewSize])에 카메라 화면을 비율을 지키며 꽉 채우고(가운데 자르기),
         * 화면 회전([rotation] 0/90/180/270)을 되돌리고, 거울처럼 좌우를 뒤집는 행렬.
         * 카메라 버퍼는 기기 기본 방향(세로) 기준으로 돌아서 들어온다.
         */
        fun previewTransform(viewSize: Float, preview: Size, rotation: Int, matrix: Matrix = Matrix()): Matrix {
            val c = viewSize / 2f
            // 기본 방향(세로)에서 보이는 내용의 가로/세로 비 (버퍼는 가로로 길게 들어온다)
            val aspect = minOf(preview.width, preview.height).toFloat() / maxOf(preview.width, preview.height)
            matrix.reset()
            // 정사각형에 늘어나 그려진 내용을 원래 비율로 되돌리되 빈틈없이 채운다.
            if (aspect < 1f) matrix.postScale(1f, 1f / aspect, c, c) else matrix.postScale(aspect, 1f, c, c)
            if (rotation != 0) matrix.postRotate(-rotation.toFloat(), c, c)
            matrix.postScale(-1f, 1f, c, c)
            return matrix
        }
    }

    private val context: Context = run {
        val base: Context = if (Build.VERSION.SDK_INT >= 30) {
            val display = service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
            service.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
        } else {
            service
        }
        ContextThemeWrapper(base, R.style.Theme_BaroRec)
    }
    private val wm = context.getSystemService(WindowManager::class.java)
    private val settings = AppSettings.of(service)
    private val density = context.resources.displayMetrics.density
    private val main = Handler(Looper.getMainLooper())
    private val cameraManager = service.getSystemService(CameraManager::class.java)

    private val frame = FrameLayout(context)
    private val texture = TextureView(context)
    private val params = WindowManager.LayoutParams(
        0, 0,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "BaroRec facecam"
    }

    private var thread: HandlerThread? = null
    private var cameraHandler: Handler? = null
    private var camera: CameraDevice? = null
    private var session: CameraCaptureSession? = null
    private var previewSize = Size(640, 480)
    private var shown = false
    private var closed = false

    private fun dp(v: Int) = (v * density + 0.5f).toInt()

    private val sizePx: Int get() = dp(SIZES_DP[settings.faceCamSize.coerceIn(0, SIZES_DP.size - 1)])

    init {
        frame.outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) = outline.setOval(0, 0, view.width, view.height)
        }
        frame.clipToOutline = true
        frame.elevation = dp(6).toFloat()
        frame.setBackgroundColor(context.getColor(R.color.surface2))
        frame.addView(texture, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        frame.foreground = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(0x00000000)
            setStroke(dp(3), 0xE6FFFFFF.toInt())
        }
        frame.contentDescription = context.getString(R.string.facecam_description)
        frame.setOnTouchListener(TouchHandler())
        texture.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) = openCamera()
            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) = applyTransform()
            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    // region window

    fun show() {
        if (shown || closed) return
        val screen = screenSize()
        params.width = sizePx
        params.height = sizePx
        params.x = settings.faceCamX.takeIf { it != Int.MIN_VALUE } ?: (screen.x - sizePx - dp(16))
        params.y = settings.faceCamY.takeIf { it != Int.MIN_VALUE } ?: (screen.y * 0.62f).toInt()
        clamp()
        try {
            wm.addView(frame, params)
            shown = true
        } catch (e: Exception) {
            closed = true
        }
    }

    fun dismiss() {
        closed = true
        closeCamera()
        if (shown) runCatching { wm.removeViewImmediate(frame) }
        shown = false
    }

    /** 화면에 보이는 영역(화면 좌표). 보이지 않으면 null. */
    fun screenBounds(): Rect? {
        if (!shown) return null
        return Rect(params.x, params.y, params.x + params.width, params.y + params.height)
    }

    private fun screenSize(): Point {
        val display = service.getSystemService(DisplayManager::class.java).getDisplay(Display.DEFAULT_DISPLAY)
        val p = Point()
        @Suppress("DEPRECATION") display.getRealSize(p)
        return p
    }

    private fun clamp() {
        val screen = screenSize()
        params.x = params.x.coerceIn(0, (screen.x - params.width).coerceAtLeast(0))
        params.y = params.y.coerceIn(dp(24), (screen.y - params.height - dp(24)).coerceAtLeast(dp(24)))
    }

    private fun update() {
        if (shown) runCatching { wm.updateViewLayout(frame, params) }
    }

    private fun cycleSize() {
        settings.faceCamSize = (settings.faceCamSize + 1) % SIZES_DP.size
        val cx = params.x + params.width / 2
        val cy = params.y + params.height / 2
        params.width = sizePx
        params.height = sizePx
        params.x = cx - params.width / 2
        params.y = cy - params.height / 2
        clamp()
        update()
        savePosition()
    }

    private fun savePosition() {
        settings.faceCamX = params.x
        settings.faceCamY = params.y
    }

    private inner class TouchHandler : View.OnTouchListener {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var moved = false
        private val gestures = GestureDetector(context, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDoubleTap(e: MotionEvent): Boolean {
                cycleSize()
                return true
            }

            override fun onLongPress(e: MotionEvent) {
                if (moved) return
                Toast.makeText(service.applicationContext, R.string.facecam_hidden, Toast.LENGTH_SHORT).show()
                dismiss()
            }
        })

        @SuppressLint("ClickableViewAccessibility")
        override fun onTouch(v: View, e: MotionEvent): Boolean {
            gestures.onTouchEvent(e)
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = params.x
                    startY = params.y
                    moved = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!moved && hypot(dx, dy) > slop) moved = true
                    if (moved) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        clamp()
                        update()
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (moved) savePosition()
            }
            return true
        }
    }

    // endregion

    // region camera

    @SuppressLint("MissingPermission")
    private fun openCamera() {
        if (closed) return
        val id = frontCameraId(cameraManager) ?: return fail()
        val t = HandlerThread("BaroRec-facecam").also { it.start() }
        thread = t
        cameraHandler = Handler(t.looper)
        previewSize = choosePreviewSize(id)
        applyTransform()
        try {
            cameraManager.openCamera(id, object : CameraDevice.StateCallback() {
                override fun onOpened(device: CameraDevice) {
                    if (closed) {
                        device.close()
                        return
                    }
                    camera = device
                    startPreview(device)
                }

                override fun onDisconnected(device: CameraDevice) {
                    device.close()
                    main.post { fail() }
                }

                override fun onError(device: CameraDevice, error: Int) {
                    device.close()
                    main.post { fail() }
                }
            }, cameraHandler)
        } catch (e: Exception) {
            fail()
        }
    }

    private fun choosePreviewSize(id: String): Size {
        val map = runCatching {
            cameraManager.getCameraCharacteristics(id).get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP)
        }.getOrNull()
        val sizes = map?.getOutputSizes(SurfaceTexture::class.java)?.toList().orEmpty()
        // 원이 작으니 짧은 변 480 이상 중 가장 작은 4:3에 가까운 크기를 고른다.
        // (표준 라이브러리 compareBy는 기기에서 문제가 된 명령이 남아 있어 직접 비교한다.)
        var best: Size? = null
        for (size in sizes) {
            if (minOf(size.width, size.height) < 480) continue
            val b = best
            if (b == null) {
                best = size
                continue
            }
            val fourThree = abs(size.width.toFloat() / size.height - 4f / 3f) <= 0.01f
            val bestFourThree = abs(b.width.toFloat() / b.height - 4f / 3f) <= 0.01f
            if ((fourThree && !bestFourThree) ||
                (fourThree == bestFourThree && size.width * size.height < b.width * b.height)
            ) best = size
        }
        return best ?: sizes.maxByOrNull { it.width * it.height } ?: Size(640, 480)
    }

    private fun startPreview(device: CameraDevice) {
        val st = texture.surfaceTexture ?: return
        st.setDefaultBufferSize(previewSize.width, previewSize.height)
        val surface = Surface(st)
        try {
            val request = device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW).apply { addTarget(surface) }
            val executor = Executor { r -> cameraHandler?.post(r) }
            val config = SessionConfiguration(
                SessionConfiguration.SESSION_REGULAR,
                listOf(OutputConfiguration(surface)),
                executor,
                object : CameraCaptureSession.StateCallback() {
                    override fun onConfigured(s: CameraCaptureSession) {
                        if (closed) {
                            s.close()
                            return
                        }
                        session = s
                        runCatching { s.setRepeatingRequest(request.build(), null, cameraHandler) }
                    }

                    override fun onConfigureFailed(s: CameraCaptureSession) {
                        main.post { fail() }
                    }
                },
            )
            device.createCaptureSession(config)
        } catch (e: Exception) {
            main.post { fail() }
        }
    }

    private fun applyTransform() {
        val size = texture.width.takeIf { it > 0 } ?: sizePx
        val rotation = when (texture.display?.rotation ?: Surface.ROTATION_0) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        texture.setTransform(previewTransform(size.toFloat(), previewSize, rotation))
    }

    private fun closeCamera() {
        runCatching { session?.close() }
        session = null
        runCatching { camera?.close() }
        camera = null
        thread?.quitSafely()
        thread = null
        cameraHandler = null
    }

    private fun fail() {
        if (closed) return
        Toast.makeText(service.applicationContext, R.string.facecam_unavailable, Toast.LENGTH_SHORT).show()
        dismiss()
    }

    // endregion
}
