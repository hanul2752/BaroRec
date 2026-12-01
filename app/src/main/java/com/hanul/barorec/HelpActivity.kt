package com.hanul.barorec

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.ProgressBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.hanul.barorec.Updater.State

/** 도움말: 버전 표시, 업데이트 확인·설치, 사용 방법, 문제 해결. */
class HelpActivity : Activity() {

    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var notes: TextView
    private lateinit var action: TextView
    private lateinit var autoSwitch: Switch

    private val listener: () -> Unit = { render() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_help)
        Insets.applyEdgeToEdge(this, findViewById(R.id.root), top = true, bottom = true)

        status = findViewById(R.id.update_status)
        progress = findViewById(R.id.update_progress)
        notes = findViewById(R.id.update_notes)
        action = findViewById(R.id.update_action)
        autoSwitch = findViewById(R.id.switch_auto_update)

        findViewById<View>(R.id.back).setOnClickListener { finish() }
        findViewById<TextView>(R.id.current_version).text =
            getString(R.string.help_version, Updater.currentVersion(this))
        findViewById<TextView>(R.id.help_footer).text = getString(R.string.help_footer, Updater.REPOSITORY)
        findViewById<View>(R.id.row_auto_update).setOnClickListener {
            Updater.setAutoEnabled(this, !Updater.isAutoEnabled(this))
            render()
        }
        action.setOnClickListener { onAction() }
    }

    override fun onResume() {
        super.onResume()
        Updater.addListener(listener)
        render()
    }

    override fun onPause() {
        super.onPause()
        Updater.removeListener(listener)
    }

    private fun onAction() {
        when (Updater.state) {
            is State.Idle, is State.UpToDate -> Updater.check(this, download = true)
            is State.Available -> Updater.download(this)
            is State.Failed -> {
                if ((Updater.state as State.Failed).release != null) Updater.download(this)
                else Updater.check(this, download = true)
            }
            is State.Ready -> startInstall(this)
            else -> Unit
        }
    }

    private fun render() {
        val s = Updater.state
        autoSwitch.isChecked = Updater.isAutoEnabled(this)
        val (text, color) = statusOf(this, s)
        status.text = text
        status.setTextColor(color)
        status.background = GradientDrawable().apply {
            cornerRadius = 16f * resources.displayMetrics.density
            setColor((color and 0x00FFFFFF) or 0x24000000)
        }
        status.setCompoundDrawablesRelativeWithIntrinsicBounds(
            GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(color)
                val d = (8 * resources.displayMetrics.density).toInt()
                setSize(d, d)
            }, null, null, null,
        )

        if (s is State.Downloading) {
            progress.visibility = View.VISIBLE
            progress.progress = s.progress
        } else {
            progress.visibility = View.GONE
        }

        val release = when (s) {
            is State.Available -> s.release
            is State.Downloading -> s.release
            is State.Ready -> s.release
            is State.Failed -> s.release
            else -> null
        }
        if (release != null && release.notes.isNotBlank()) {
            notes.visibility = View.VISIBLE
            notes.text = release.notes
        } else {
            notes.visibility = View.GONE
        }

        val (label, enabled) = when (s) {
            is State.Idle, is State.UpToDate -> getString(R.string.update_action_check) to true
            is State.Available -> getString(R.string.update_action_download) to true
            is State.Ready -> getString(R.string.update_action_install) to true
            is State.Failed -> getString(R.string.update_action_retry) to true
            else -> getString(R.string.update_action_wait) to false
        }
        action.text = label
        action.isEnabled = enabled
        action.alpha = if (enabled) 1f else 0.5f
        action.setBackgroundResource(
            if (s is State.Ready || s is State.Available) R.drawable.bg_button_primary else R.drawable.bg_button_secondary
        )
    }

    companion object {

        /** 업데이트 상태 문구와 표시 색. */
        fun statusOf(context: Context, s: State): Pair<String, Int> = when (s) {
            is State.Idle -> context.getString(R.string.update_unknown) to context.getColor(R.color.text2)
            is State.Checking -> context.getString(R.string.update_checking) to context.getColor(R.color.text2)
            is State.UpToDate -> context.getString(R.string.update_latest) to context.getColor(R.color.green)
            is State.Available -> context.getString(R.string.update_available, s.release.version) to context.getColor(R.color.accent)
            is State.Downloading -> context.getString(R.string.update_downloading, s.release.version, s.progress) to context.getColor(R.color.accent)
            is State.Ready -> context.getString(R.string.update_ready, s.release.version) to context.getColor(R.color.accent)
            is State.Installing -> context.getString(R.string.update_installing) to context.getColor(R.color.accent)
            is State.Failed -> s.message to context.getColor(R.color.amber)
        }

        /** 설치 권한을 확인하고 설치를 시작한다. 녹화 중에는 하지 않는다. */
        fun startInstall(activity: Activity) {
            if (RecorderState.isActive) {
                Toast.makeText(activity, R.string.update_recording, Toast.LENGTH_LONG).show()
                return
            }
            if (!activity.packageManager.canRequestPackageInstalls()) {
                Toast.makeText(activity, R.string.update_need_permission, Toast.LENGTH_LONG).show()
                val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}"))
                runCatching { activity.startActivity(intent) }
                return
            }
            Updater.install(activity)
        }
    }
}
