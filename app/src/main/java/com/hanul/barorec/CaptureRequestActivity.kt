package com.hanul.barorec

import android.Manifest
import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Bundle
import android.widget.Toast

/**
 * 녹화 시작 절차(권한 확인 → 화면 공유 승인 → 녹화 서비스 시작)를 처리하는 투명 화면.
 * 앱의 녹화 버튼과 빠른 설정 타일이 함께 쓴다.
 */
class CaptureRequestActivity : Activity() {

    companion object {
        private const val REQ_PERMISSIONS = 1
        private const val REQ_CAPTURE = 2

        fun intent(context: Context): Intent =
            Intent(context, CaptureRequestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private lateinit var settings: AppSettings
    private var started = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        settings = AppSettings.of(this)
        started = savedInstanceState?.getBoolean("started") ?: false
        if (!started) {
            started = true
            begin()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("started", started)
    }

    private fun begin() {
        if (RecorderState.isActive) {
            finish()
            return
        }
        if (Storage.freeBytes() < Storage.MIN_FREE_BYTES) {
            toast(getString(R.string.err_need_space))
            finish()
            return
        }
        val needed = ArrayList<String>()
        if (Build.VERSION.SDK_INT >= 33 && !settings.askedNotification &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            settings.askedNotification = true
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if ((settings.mic || settings.internalAudio) &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (settings.faceCam && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            needed += Manifest.permission.CAMERA
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        } else {
            requestCapture()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMISSIONS) return
        val micIndex = permissions.indexOf(Manifest.permission.RECORD_AUDIO)
        if (micIndex >= 0 && grantResults.getOrNull(micIndex) != PackageManager.PERMISSION_GRANTED) {
            toast(getString(R.string.msg_mic_denied))
        }
        val camIndex = permissions.indexOf(Manifest.permission.CAMERA)
        if (camIndex >= 0 && grantResults.getOrNull(camIndex) != PackageManager.PERMISSION_GRANTED) {
            toast(getString(R.string.msg_camera_denied))
        }
        requestCapture()
    }

    private fun requestCapture() {
        val manager = getSystemService(MediaProjectionManager::class.java)
        try {
            @Suppress("DEPRECATION")
            startActivityForResult(manager.createScreenCaptureIntent(), REQ_CAPTURE)
        } catch (e: ActivityNotFoundException) {
            toast(getString(R.string.err_start, e.message ?: ""))
            finish()
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_CAPTURE) return
        if (resultCode == RESULT_OK && data != null) {
            val intent = Intent(this, RecorderService::class.java)
                .setAction(RecorderService.ACTION_START)
                .putExtra(RecorderService.EXTRA_RESULT_CODE, resultCode)
                .putExtra(RecorderService.EXTRA_DATA, data)
            startForegroundService(intent)
        } else {
            toast(getString(R.string.err_no_consent))
        }
        finish()
    }

    override fun finish() {
        super.finish()
        @Suppress("DEPRECATION")
        overridePendingTransition(0, 0)
    }

    private fun toast(message: String) = Toast.makeText(applicationContext, message, Toast.LENGTH_SHORT).show()
}
