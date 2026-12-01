package com.hanul.barorec

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build

/** PackageInstaller 세션 결과를 받아 설치 확인 화면을 띄우거나 실패를 알린다. */
class InstallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm: Intent? = if (Build.VERSION.SDK_INT >= 33) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION") intent.getParcelableExtra(Intent.EXTRA_INTENT)
                }
                if (confirm == null) {
                    Updater.onInstallFailed(context)
                    return
                }
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                runCatching { context.startActivity(confirm) }.onFailure { Updater.onInstallFailed(context) }
            }
            PackageInstaller.STATUS_SUCCESS -> Unit // 앱이 새 버전으로 교체된다.
            PackageInstaller.STATUS_FAILURE_ABORTED -> Updater.onInstallCancelled()
            else -> Updater.onInstallFailed(context)
        }
    }
}
