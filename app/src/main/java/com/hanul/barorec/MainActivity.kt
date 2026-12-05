package com.hanul.barorec

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.Settings
import android.app.RecoverableSecurityException
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.hanul.barorec.RecorderState.Phase
import com.hanul.barorec.ui.RatioFrameLayout
import com.hanul.barorec.ui.RecordButton
import java.util.concurrent.Executors

class MainActivity : Activity() {

    private companion object {
        const val REQ_PICK_VIDEO = 3
        const val REQ_DELETE = 4
        const val REQ_TRIM = 5
        const val REQ_NOTIFICATION = 6
        const val REQ_CAMERA = 7
        const val STATE_TAB = "tab"

        const val TAB_RECORD = 0
        const val TAB_LIBRARY = 1
        const val TAB_SETTINGS = 2
    }

    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor()
    private lateinit var settings: AppSettings
    private lateinit var thumbnails: Thumbnails
    private lateinit var inflater: LayoutInflater

    private lateinit var pages: List<View>
    private lateinit var navItems: List<View>
    private var tab = TAB_RECORD
    private var videos: List<Storage.Video> = emptyList()

    // 녹화 탭
    private lateinit var recordButton: RecordButton
    private lateinit var timer: TextView
    private lateinit var status: TextView
    private lateinit var statusHint: TextView
    private lateinit var liveBadge: View
    private lateinit var controls: View
    private lateinit var chips: View
    private lateinit var pauseIcon: ImageView
    private lateinit var pauseLabel: TextView
    private lateinit var chipQuality: TextView
    private lateinit var chipMic: TextView
    private lateinit var chipCountdown: TextView
    private lateinit var overlayHint: View
    private lateinit var recentCard: View

    // 내 영상 탭
    private lateinit var libraryGrid: LinearLayout
    private lateinit var libraryEmpty: View
    private lateinit var libraryScroll: View
    private lateinit var libraryCount: TextView

    private val stateListener: () -> Unit = {
        renderRecordState()
        if (RecorderState.phase == Phase.IDLE) loadVideos()
    }

    private val updateListener: () -> Unit = { renderUpdate() }
    private var promptedVersion: String? = null

    private val ticker = object : Runnable {
        override fun run() {
            if (RecorderState.isCapturing) {
                timer.text = Formats.clock(RecorderState.elapsedMs())
                main.postDelayed(this, 250)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        settings = AppSettings.of(this)
        thumbnails = Thumbnails(this)
        inflater = LayoutInflater.from(this)

        val root = findViewById<View>(R.id.root)
        Insets.applyEdgeToEdge(this, root, top = true, bottom = true, bottomView = findViewById(R.id.nav))

        pages = listOf(findViewById(R.id.page_record), findViewById(R.id.page_library), findViewById(R.id.page_settings))
        navItems = listOf(findViewById(R.id.nav_record), findViewById(R.id.nav_library), findViewById(R.id.nav_settings))
        setupNav()
        setupRecordPage()
        setupLibraryPage()
        setupSettingsPage()

        selectTab(savedInstanceState?.getInt(STATE_TAB, TAB_RECORD) ?: TAB_RECORD, animate = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(STATE_TAB, tab)
    }

    override fun onResume() {
        super.onResume()
        RecorderState.addListener(stateListener)
        Updater.addListener(updateListener)
        renderRecordState()
        renderSettings()
        loadVideos()
        renderUpdate()
        Updater.autoCheck(this)
    }

    override fun onPause() {
        super.onPause()
        RecorderState.removeListener(stateListener)
        Updater.removeListener(updateListener)
        main.removeCallbacks(ticker)
    }

    override fun onDestroy() {
        io.shutdownNow()
        thumbnails.shutdown()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (tab != TAB_RECORD) selectTab(TAB_RECORD) else @Suppress("DEPRECATION") super.onBackPressed()
    }

    // region tabs

    private fun setupNav() {
        val icons = intArrayOf(R.drawable.ic_tab_record, R.drawable.ic_tab_library, R.drawable.ic_tab_settings)
        val labels = intArrayOf(R.string.tab_record, R.string.tab_library, R.string.tab_settings)
        navItems.forEachIndexed { i, item ->
            item.findViewById<ImageView>(R.id.nav_icon).setImageResource(icons[i])
            item.findViewById<TextView>(R.id.nav_label).setText(labels[i])
            item.contentDescription = getString(labels[i])
            item.setOnClickListener { selectTab(i) }
        }
    }

    private fun selectTab(index: Int, animate: Boolean = true) {
        val previous = tab
        tab = index
        navItems.forEachIndexed { i, item -> item.isSelected = i == index }
        pages.forEachIndexed { i, page ->
            if (i == index) {
                page.visibility = View.VISIBLE
                if (animate && previous != index) {
                    page.alpha = 0f
                    page.translationY = 24f * resources.displayMetrics.density
                    page.animate().alpha(1f).translationY(0f).setDuration(220).start()
                }
            } else {
                page.visibility = View.GONE
            }
        }
        if (index == TAB_LIBRARY) loadVideos()
        if (index == TAB_SETTINGS) renderSettings()
    }

    // endregion

    // region record page

    private fun setupRecordPage() {
        recordButton = findViewById(R.id.record_button)
        timer = findViewById(R.id.timer)
        status = findViewById(R.id.status)
        statusHint = findViewById(R.id.status_hint)
        liveBadge = findViewById(R.id.live_badge)
        controls = findViewById(R.id.controls)
        chips = findViewById(R.id.chips)
        pauseIcon = findViewById(R.id.btn_pause_icon)
        pauseLabel = findViewById(R.id.btn_pause_label)
        chipQuality = findViewById(R.id.chip_quality)
        chipMic = findViewById(R.id.chip_mic)
        chipCountdown = findViewById(R.id.chip_countdown)
        overlayHint = findViewById(R.id.overlay_hint)
        recentCard = findViewById(R.id.recent_card)

        recordButton.setOnClickListener { onRecordButton() }
        findViewById<View>(R.id.btn_pause).setOnClickListener {
            RecorderService.command(this, RecorderService.ACTION_TOGGLE_PAUSE)
        }
        findViewById<View>(R.id.btn_capture).setOnClickListener {
            RecorderService.command(this, RecorderService.ACTION_CAPTURE)
        }
        chipQuality.setOnClickListener { selectTab(TAB_SETTINGS) }
        // 소리 칩: 마이크 → 내부 소리 → 마이크+내부 → 소리 없음 순서로 바꾼다.
        chipMic.setOnClickListener {
            val (mic, internal) = when {
                settings.mic && !settings.internalAudio -> false to true
                !settings.mic && settings.internalAudio -> true to true
                settings.mic && settings.internalAudio -> false to false
                else -> true to false
            }
            settings.mic = mic
            settings.internalAudio = internal
            renderChips()
        }
        chipCountdown.setOnClickListener {
            settings.countdown = !settings.countdown
            renderChips()
        }
        findViewById<View>(R.id.overlay_hint_button).setOnClickListener { openOverlaySettings() }
        recentCard.setOnClickListener { selectTab(TAB_LIBRARY) }
    }

    private fun renderRecordState() {
        val phase = RecorderState.phase
        recordButton.mode = when (phase) {
            Phase.IDLE -> RecordButton.Mode.IDLE
            Phase.STARTING, Phase.SAVING -> RecordButton.Mode.BUSY
            Phase.COUNTDOWN -> RecordButton.Mode.COUNTDOWN
            Phase.RECORDING -> RecordButton.Mode.RECORDING
            Phase.PAUSED -> RecordButton.Mode.PAUSED
        }
        recordButton.countdown = RecorderState.countdown
        recordButton.isEnabled = phase != Phase.STARTING && phase != Phase.SAVING

        status.text = when (phase) {
            Phase.IDLE -> getString(R.string.status_ready)
            Phase.STARTING -> getString(R.string.status_starting)
            Phase.COUNTDOWN -> getString(R.string.status_countdown, RecorderState.countdown)
            Phase.RECORDING -> getString(R.string.status_recording)
            Phase.PAUSED -> getString(R.string.status_paused)
            Phase.SAVING -> getString(R.string.status_saving)
        }
        status.setTextColor(getColor(when (phase) {
            Phase.RECORDING -> R.color.accent
            Phase.PAUSED -> R.color.amber
            else -> R.color.text2
        }))
        statusHint.text = getString(when (phase) {
            Phase.RECORDING, Phase.PAUSED -> R.string.hint_tap_to_stop
            Phase.COUNTDOWN -> R.string.hint_tap_to_cancel
            else -> R.string.hint_tap_to_start
        })
        statusHint.visibility = if (phase == Phase.STARTING || phase == Phase.SAVING) View.INVISIBLE else View.VISIBLE

        val capturing = RecorderState.isCapturing
        controls.visibility = if (capturing) View.VISIBLE else View.GONE
        chips.visibility = if (phase == Phase.IDLE) View.VISIBLE else View.GONE
        liveBadge.visibility = if (capturing) View.VISIBLE else View.INVISIBLE
        val paused = phase == Phase.PAUSED
        pauseIcon.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        pauseLabel.setText(if (paused) R.string.action_resume else R.string.action_pause)

        timer.text = Formats.clock(RecorderState.elapsedMs())
        timer.setTextColor(getColor(if (phase == Phase.IDLE) R.color.text3 else R.color.text))
        main.removeCallbacks(ticker)
        if (phase == Phase.RECORDING) main.post(ticker)

        renderChips()
        overlayHint.visibility = if (Settings.canDrawOverlays(this)) View.GONE else View.VISIBLE
    }

    private fun renderChips() {
        chipQuality.text = getString(R.string.quality_format, settings.resolution, settings.fps)
        val mic = settings.mic
        val internal = settings.internalAudio
        chipMic.setText(when {
            mic && internal -> R.string.chip_both
            internal -> R.string.chip_internal
            mic -> R.string.chip_mic_on
            else -> R.string.chip_mic_off
        })
        chipMic.setCompoundDrawablesRelativeWithIntrinsicBounds(when {
            internal -> R.drawable.ic_speaker_small
            mic -> R.drawable.ic_mic_small
            else -> R.drawable.ic_mic_off_small
        }, 0, 0, 0)
        chipMic.alpha = if (mic || internal) 1f else 0.7f
        val countdown = settings.countdown
        chipCountdown.setText(if (countdown) R.string.chip_countdown_on else R.string.chip_countdown_off)
        chipCountdown.alpha = if (countdown) 1f else 0.7f
    }

    private fun renderRecent() {
        val latest = videos.firstOrNull()
        if (latest == null) {
            recentCard.visibility = View.GONE
            return
        }
        recentCard.visibility = View.VISIBLE
        val thumb = findViewById<ImageView>(R.id.recent_thumb)
        thumb.clipToOutline = true
        thumbnails.load(latest, thumb)
        findViewById<TextView>(R.id.recent_name).text = Formats.date(latest.dateMs)
        findViewById<TextView>(R.id.recent_meta).text = metaOf(latest)
    }

    private fun onRecordButton() {
        when (RecorderState.phase) {
            Phase.IDLE -> startFlow()
            Phase.COUNTDOWN -> RecorderService.command(this, RecorderService.ACTION_CANCEL)
            Phase.RECORDING, Phase.PAUSED -> RecorderService.command(this, RecorderService.ACTION_STOP)
            else -> Unit
        }
    }

    /** 권한 확인과 화면 공유 승인은 빠른 설정 타일과 같은 시작 화면에서 처리한다. */
    private fun startFlow() {
        startActivity(CaptureRequestActivity.intent(this))
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        when (requestCode) {
            REQ_NOTIFICATION -> renderSettings()
            REQ_CAMERA -> {
                if (grantResults.firstOrNull() != PackageManager.PERMISSION_GRANTED) {
                    settings.faceCam = false
                    toast(getString(R.string.msg_camera_denied))
                } else if (!Settings.canDrawOverlays(this)) {
                    toast(getString(R.string.settings_facecam_need_overlay))
                    openOverlaySettings()
                }
                renderSettings()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        when (requestCode) {
            REQ_PICK_VIDEO -> {
                val uri = data?.data ?: return
                if (resultCode != RESULT_OK) return
                @Suppress("DEPRECATION")
                startActivityForResult(TrimActivity.intent(this, uri, owned = false), REQ_TRIM)
            }
            REQ_TRIM -> if (resultCode == RESULT_OK) {
                thumbnails.clear()
                loadVideos()
            }
            REQ_DELETE -> if (resultCode == RESULT_OK) {
                toast(getString(R.string.deleted))
                loadVideos()
            }
        }
    }

    // endregion

    // region library page

    private fun setupLibraryPage() {
        libraryGrid = findViewById(R.id.library_grid)
        libraryEmpty = findViewById(R.id.library_empty)
        libraryScroll = findViewById(R.id.library_scroll)
        libraryCount = findViewById(R.id.library_count)
        findViewById<View>(R.id.library_refresh).setOnClickListener {
            it.animate().rotationBy(360f).setDuration(500).start()
            thumbnails.clear()
            loadVideos()
        }
        findViewById<View>(R.id.library_import).setOnClickListener { pickVideo() }
        findViewById<View>(R.id.library_empty_button).setOnClickListener { selectTab(TAB_RECORD) }
    }

    private fun loadVideos() {
        if (io.isShutdown) return
        io.execute {
            val list = Storage.videos(this)
            main.post {
                if (isDestroyed) return@post
                videos = list
                renderLibrary()
                renderRecent()
            }
        }
    }

    private fun renderLibrary() {
        libraryCount.text = getString(R.string.library_count, videos.size)
        libraryEmpty.visibility = if (videos.isEmpty()) View.VISIBLE else View.GONE
        libraryScroll.visibility = if (videos.isEmpty()) View.GONE else View.VISIBLE
        libraryGrid.removeAllViews()
        videos.chunked(2).forEach { pair ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            pair.forEach { row.addView(createVideoCard(it, row)) }
            if (pair.size == 1) {
                row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
            }
            libraryGrid.addView(row, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
    }

    private fun createVideoCard(video: Storage.Video, parent: ViewGroup): View {
        val card = inflater.inflate(R.layout.item_video, parent, false)
        val frame = card.findViewById<RatioFrameLayout>(R.id.thumb_frame)
        frame.ratio = 4f / 3f
        thumbnails.load(video, card.findViewById(R.id.thumb))
        card.findViewById<TextView>(R.id.duration).text = Formats.clock(video.durationMs)
        card.findViewById<TextView>(R.id.title).text = Formats.date(video.dateMs)
        card.findViewById<TextView>(R.id.meta).text = metaOf(video)
        card.setOnClickListener { showVideoSheet(video) }
        card.findViewById<View>(R.id.more).setOnClickListener { showVideoSheet(video) }
        return card
    }

    private fun metaOf(video: Storage.Video): String {
        val parts = ArrayList<String>()
        parts += Formats.clock(video.durationMs)
        if (video.width > 0 && video.height > 0) parts += "${minOf(video.width, video.height)}p"
        if (video.size > 0) parts += Formats.size(video.size)
        return parts.joinToString("  ·  ")
    }

    private fun showVideoSheet(video: Storage.Video) {
        val dialog = Dialog(this, R.style.Sheet_BaroRec)
        val view = inflater.inflate(R.layout.sheet_video, null)
        dialog.setContentView(view)
        dialog.window?.apply {
            setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT)
            setGravity(Gravity.BOTTOM)
        }
        val sheet = view.findViewById<View>(R.id.sheet)
        sheet.setOnApplyWindowInsetsListener { v, insets ->
            val bottom = if (Build.VERSION.SDK_INT >= 30) {
                insets.getInsets(android.view.WindowInsets.Type.navigationBars()).bottom
            } else {
                @Suppress("DEPRECATION") insets.systemWindowInsetBottom
            }
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, (12 * resources.displayMetrics.density).toInt() + bottom)
            insets
        }

        val thumb = view.findViewById<ImageView>(R.id.sheet_thumb)
        thumb.clipToOutline = true
        thumbnails.load(video, thumb)
        view.findViewById<TextView>(R.id.sheet_title).text = Formats.date(video.dateMs)
        view.findViewById<TextView>(R.id.sheet_meta).text = metaOf(video)

        fun row(id: Int, icon: Int, label: Int, danger: Boolean = false, action: () -> Unit) {
            val row = view.findViewById<View>(id)
            val iconView = row.findViewById<ImageView>(R.id.row_icon)
            iconView.setImageResource(icon)
            val labelView = row.findViewById<TextView>(R.id.row_label)
            labelView.setText(label)
            if (danger) {
                labelView.setTextColor(getColor(R.color.accent))
                iconView.setColorFilter(getColor(R.color.accent))
            }
            row.setOnClickListener {
                dialog.dismiss()
                action()
            }
        }
        row(R.id.sheet_play, R.drawable.ic_play, R.string.sheet_play) { play(video) }
        row(R.id.sheet_trim, R.drawable.ic_cut, R.string.sheet_trim) {
            @Suppress("DEPRECATION")
            startActivityForResult(TrimActivity.intent(this, video.uri, owned = true), REQ_TRIM)
        }
        row(R.id.sheet_compress, R.drawable.ic_compress, R.string.sheet_compress) { chooseCompression(video) }
        row(R.id.sheet_share, R.drawable.ic_share, R.string.sheet_share) { share(video) }
        row(R.id.sheet_delete, R.drawable.ic_delete, R.string.sheet_delete, danger = true) { confirmDelete(video) }
        dialog.show()
    }

    private fun play(video: Storage.Video) {
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(video.uri, "video/mp4")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(intent)
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.err_no_player))
        }
    }

    private fun chooseCompression(video: Storage.Video) {
        if (RecorderState.isActive) {
            toast(getString(R.string.compress_busy))
            return
        }
        // 0 = 해상도 그대로(화질 유지)
        val targets = intArrayOf(0, 1080)
        val labels = arrayOf(getString(R.string.compress_keep), getString(R.string.compress_1080))
        AlertDialog.Builder(this)
            .setTitle(R.string.compress_title)
            .setItems(labels) { _, which -> compress(video, targets[which]) }
            .setNegativeButton(R.string.cancel, null)
            .show()
            .tintButtons()
    }

    /** 사본을 만들어 다시 인코딩한다. 진행률 대화상자에서 취소할 수 있다. */
    private fun compress(video: Storage.Video, target: Int) {
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val bar = android.widget.ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
            max = 100
            progressTintList = android.content.res.ColorStateList.valueOf(getColor(R.color.accent))
        }
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.FrameLayout(this).apply { setPadding(pad, pad / 2, pad, 0); addView(bar) }
        val dialog = AlertDialog.Builder(this)
            .setTitle(getString(R.string.compress_progress, 0))
            .setView(box)
            .setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> cancelled.set(true) }
            .show()
            .tintButtons()

        val app = applicationContext
        Thread({
            val name = video.title + "_small.mp4"
            val target2 = Storage.createVideo(app, name)
            var ok = false
            var newSize = 0L
            if (target2 != null) {
                ok = runCatching {
                    app.contentResolver.openFileDescriptor(target2, "rw")?.use { pfd ->
                        VideoCompressor(app, video.uri, target, pfd.fileDescriptor,
                            onProgress = { p -> main.post { if (dialog.isShowing) { bar.progress = p; dialog.setTitle(getString(R.string.compress_progress, p)) } } },
                            isCancelled = { cancelled.get() },
                        ).run()
                    } ?: false
                }.getOrDefault(false)
                if (ok) {
                    Storage.publish(app, target2)
                    newSize = runCatching {
                        app.contentResolver.openFileDescriptor(target2, "r")?.use { it.statSize } ?: 0L
                    }.getOrDefault(0L)
                } else {
                    Storage.discard(app, target2)
                }
            }
            main.post {
                if (dialog.isShowing) dialog.dismiss()
                when {
                    cancelled.get() -> toast(getString(R.string.compress_cancelled))
                    ok -> {
                        toast(getString(R.string.compress_done, Formats.size(video.size), Formats.size(newSize)))
                        loadVideos()
                    }
                    else -> toast(getString(R.string.compress_failed))
                }
            }
        }, "BaroRec-compress").start()
    }

    private fun share(video: Storage.Video) {
        val send = Intent(Intent.ACTION_SEND)
            .setType("video/mp4")
            .putExtra(Intent.EXTRA_STREAM, video.uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        startActivity(Intent.createChooser(send, getString(R.string.share_title)))
    }

    private fun confirmDelete(video: Storage.Video) {
        AlertDialog.Builder(this)
            .setTitle(R.string.delete_title)
            .setMessage(R.string.delete_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.sheet_delete) { _, _ -> delete(video) }
            .show()
            .tintButtons()
    }

    private fun delete(video: Storage.Video) {
        try {
            contentResolver.delete(video.uri, null, null)
            toast(getString(R.string.deleted))
            loadVideos()
        } catch (e: SecurityException) {
            // 앱을 다시 설치한 경우 등: 사용자에게 삭제 승인을 받는다.
            val sender = when {
                Build.VERSION.SDK_INT >= 30 ->
                    MediaStore.createDeleteRequest(contentResolver, listOf(video.uri)).intentSender
                e is RecoverableSecurityException -> e.userAction.actionIntent.intentSender
                else -> null
            }
            if (sender == null) {
                toast(getString(R.string.err_open_file))
                return
            }
            runCatching {
                @Suppress("DEPRECATION")
                startIntentSenderForResult(sender, REQ_DELETE, null, 0, 0, 0)
            }
        }
    }

    private fun pickVideo() {
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT)
            .addCategory(Intent.CATEGORY_OPENABLE)
            .setType("video/*")
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(intent, REQ_PICK_VIDEO)
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.err_open_file))
        }
    }

    // endregion

    // region settings page

    private fun setupSettingsPage() {
        val resA = findViewById<TextView>(R.id.seg_res_a)
        val resB = findViewById<TextView>(R.id.seg_res_b)
        val fpsA = findViewById<TextView>(R.id.seg_fps_a)
        val fpsB = findViewById<TextView>(R.id.seg_fps_b)
        resA.setOnClickListener { settings.resolution = 720; renderSettings() }
        resB.setOnClickListener { settings.resolution = 1080; renderSettings() }
        fpsA.setOnClickListener { settings.fps = 30; renderSettings() }
        fpsB.setOnClickListener { settings.fps = 60; renderSettings() }

        findViewById<View>(R.id.row_mic).setOnClickListener {
            settings.mic = !settings.mic
            renderSettings()
        }
        findViewById<View>(R.id.row_facecam).setOnClickListener { toggleFaceCam() }
        findViewById<View>(R.id.row_internal).setOnClickListener {
            settings.internalAudio = !settings.internalAudio
            renderSettings()
        }
        findViewById<View>(R.id.row_countdown).setOnClickListener {
            settings.countdown = !settings.countdown
            renderSettings()
        }
        val timeLimitAction = View.OnClickListener { chooseTimeLimit() }
        findViewById<View>(R.id.row_time_limit).setOnClickListener(timeLimitAction)
        findViewById<View>(R.id.value_time_limit).setOnClickListener(timeLimitAction)
        findViewById<View>(R.id.row_rotate).setOnClickListener {
            settings.keepOnRotate = !settings.keepOnRotate
            renderSettings()
        }
        findViewById<View>(R.id.row_double_tap).setOnClickListener {
            settings.doubleTapCapture = !settings.doubleTapCapture
            renderSettings()
        }
        findViewById<View>(R.id.row_hide_menu).setOnClickListener {
            settings.hideMenuWhileRecording = !settings.hideMenuWhileRecording
            renderSettings()
        }
        findViewById<View>(R.id.row_screen_off).setOnClickListener {
            settings.pauseOnScreenOff = !settings.pauseOnScreenOff
            renderSettings()
        }
        val overlayAction = View.OnClickListener { openOverlaySettings() }
        findViewById<View>(R.id.row_overlay).setOnClickListener(overlayAction)
        findViewById<View>(R.id.button_overlay).setOnClickListener(overlayAction)
        val notificationAction = View.OnClickListener { requestNotificationPermission() }
        findViewById<View>(R.id.row_notification).setOnClickListener(notificationAction)
        findViewById<View>(R.id.button_notification).setOnClickListener(notificationAction)

        findViewById<View>(R.id.row_help).setOnClickListener {
            startActivity(Intent(this, HelpActivity::class.java))
        }

        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        findViewById<TextView>(R.id.version).text = getString(R.string.version_format, version)
    }

    private fun renderSettings() {
        val res = settings.resolution
        findViewById<View>(R.id.seg_res_a).isSelected = res == 720
        findViewById<View>(R.id.seg_res_b).isSelected = res == 1080
        val fps = settings.fps
        findViewById<View>(R.id.seg_fps_a).isSelected = fps == 30
        findViewById<View>(R.id.seg_fps_b).isSelected = fps == 60
        findViewById<TextView>(R.id.fps_caption).setText(
            if (fps == 60) R.string.settings_fps_caption_60 else R.string.settings_fps_caption_30)
        findViewById<Switch>(R.id.switch_mic).isChecked = settings.mic
        findViewById<Switch>(R.id.switch_internal).isChecked = settings.internalAudio
        findViewById<Switch>(R.id.switch_facecam).isChecked = settings.faceCam
        findViewById<TextView>(R.id.caption_facecam).setText(when {
            settings.faceCam && !Settings.canDrawOverlays(this) -> R.string.settings_facecam_need_overlay
            else -> R.string.settings_facecam_caption
        })
        findViewById<Switch>(R.id.switch_countdown).isChecked = settings.countdown
        findViewById<Switch>(R.id.switch_screen_off).isChecked = settings.pauseOnScreenOff
        findViewById<Switch>(R.id.switch_hide_menu).isChecked = settings.hideMenuWhileRecording
        findViewById<Switch>(R.id.switch_double_tap).isChecked = settings.doubleTapCapture
        findViewById<Switch>(R.id.switch_rotate).isChecked = settings.keepOnRotate
        val limit = settings.timeLimitMinutes
        findViewById<TextView>(R.id.value_time_limit).text =
            if (limit == 0) getString(R.string.settings_time_limit_off) else getString(R.string.settings_time_limit_choice, limit)
        findViewById<TextView>(R.id.caption_time_limit).text =
            if (limit == 0) getString(R.string.settings_time_limit_caption) else getString(R.string.settings_time_limit_value, limit)

        renderPermission(R.id.state_overlay, R.id.button_overlay, Settings.canDrawOverlays(this))
        val notificationsGranted = Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        renderPermission(R.id.state_notification, R.id.button_notification, notificationsGranted)
        renderChips()
    }

    /** 페이스캠 켜기/끄기. 켤 때 전면 카메라, 카메라 권한, 플로팅 권한을 확인한다. */
    private fun toggleFaceCam() {
        if (settings.faceCam) {
            settings.faceCam = false
            renderSettings()
            return
        }
        if (!FaceCam.hasFrontCamera(this)) {
            toast(getString(R.string.settings_facecam_no_camera))
            return
        }
        settings.faceCam = true
        renderSettings()
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.CAMERA), REQ_CAMERA)
        } else if (!Settings.canDrawOverlays(this)) {
            toast(getString(R.string.settings_facecam_need_overlay))
            openOverlaySettings()
        }
    }

    private fun chooseTimeLimit() {
        val choices = AppSettings.TIME_LIMIT_CHOICES
        val labels = choices.map {
            if (it == 0) getString(R.string.settings_time_limit_off) else getString(R.string.settings_time_limit_choice, it)
        }.toTypedArray()
        val current = choices.indexOf(settings.timeLimitMinutes).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.settings_time_limit)
            .setSingleChoiceItems(labels, current) { dialog, which ->
                settings.timeLimitMinutes = choices[which]
                renderSettings()
                dialog.dismiss()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
            .tintButtons()
    }

    private fun renderPermission(stateId: Int, buttonId: Int, granted: Boolean) {
        val state = findViewById<TextView>(stateId)
        state.setText(if (granted) R.string.perm_granted else R.string.perm_denied)
        state.setTextColor(getColor(if (granted) R.color.green else R.color.amber))
        findViewById<View>(buttonId).visibility = if (granted) View.GONE else View.VISIBLE
    }

    private fun openOverlaySettings() {
        val intent = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
        runCatching { startActivity(intent) }
    }

    private fun requestNotificationPermission() {
        if (Build.VERSION.SDK_INT < 33) return
        if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) return
        if (!settings.askedNotification || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            settings.askedNotification = true
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_NOTIFICATION)
        } else {
            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
            runCatching { startActivity(intent) }
        }
    }

    // endregion

    // region update

    /** 업데이트 표시점과 도움말 항목을 갱신하고, 받아 둔 새 버전이 있으면 설치를 묻는다. */
    private fun renderUpdate() {
        val has = Updater.hasUpdate
        navItems[TAB_SETTINGS].findViewById<View>(R.id.nav_badge).visibility = if (has) View.VISIBLE else View.GONE
        findViewById<View>(R.id.help_badge).visibility = if (has) View.VISIBLE else View.GONE
        findViewById<TextView>(R.id.caption_help).text =
            getString(R.string.help_row_caption, Updater.currentVersion(this))

        val ready = Updater.state as? Updater.State.Ready ?: return
        if (promptedVersion == ready.release.version || RecorderState.isActive || isFinishing) return
        promptedVersion = ready.release.version
        AlertDialog.Builder(this)
            .setTitle(getString(R.string.update_dialog_title, ready.release.version))
            .setMessage(
                if (ready.release.notes.isBlank()) getString(R.string.update_dialog_message)
                else getString(R.string.update_dialog_message) + "\n\n" + ready.release.notes.take(600)
            )
            .setNegativeButton(R.string.update_later, null)
            .setPositiveButton(R.string.update_action_install) { _, _ -> HelpActivity.startInstall(this) }
            .show()
            .tintButtons()
    }

    // endregion

    private fun toast(message: String) = Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
}
