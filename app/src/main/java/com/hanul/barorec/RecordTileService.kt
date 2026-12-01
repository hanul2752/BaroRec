package com.hanul.barorec

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.hanul.barorec.RecorderState.Phase

/** 알림창 빠른 설정의 "화면 녹화" 타일. 누르면 녹화를 시작하거나 종료한다. */
class RecordTileService : TileService() {

    companion object {
        /** 녹화 상태가 바뀌면 타일을 다시 그리도록 요청한다. */
        fun refresh(context: Context) {
            runCatching {
                requestListeningState(context, ComponentName(context, RecordTileService::class.java))
            }
        }
    }

    private val listener: () -> Unit = { render() }

    override fun onStartListening() {
        super.onStartListening()
        RecorderState.addListener(listener)
        render()
    }

    override fun onStopListening() {
        RecorderState.removeListener(listener)
        super.onStopListening()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")
    override fun onClick() {
        super.onClick()
        when (RecorderState.phase) {
            Phase.IDLE -> {
                val intent = CaptureRequestActivity.intent(this)
                if (Build.VERSION.SDK_INT >= 34) {
                    val pi = PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE)
                    startActivityAndCollapse(pi)
                } else {
                    @Suppress("DEPRECATION")
                    startActivityAndCollapse(intent)
                }
            }
            Phase.COUNTDOWN, Phase.STARTING -> RecorderService.command(this, RecorderService.ACTION_CANCEL)
            Phase.RECORDING, Phase.PAUSED -> RecorderService.command(this, RecorderService.ACTION_STOP)
            Phase.SAVING -> Unit
        }
    }

    private fun render() {
        val tile = qsTile ?: return
        val phase = RecorderState.phase
        tile.state = when (phase) {
            Phase.IDLE -> Tile.STATE_INACTIVE
            Phase.SAVING -> Tile.STATE_UNAVAILABLE
            else -> Tile.STATE_ACTIVE
        }
        tile.icon = Icon.createWithResource(this, R.drawable.ic_stat_rec)
        tile.label = getString(R.string.tile_label)
        tile.subtitle = getString(
            when (phase) {
                Phase.IDLE -> R.string.tile_idle
                Phase.STARTING, Phase.COUNTDOWN -> R.string.tile_starting
                Phase.RECORDING -> R.string.tile_recording
                Phase.PAUSED -> R.string.tile_paused
                Phase.SAVING -> R.string.tile_saving
            }
        )
        tile.contentDescription = tile.label.toString() + ", " + tile.subtitle
        tile.updateTile()
    }
}
