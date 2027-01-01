package com.xiyu.smsautoreply

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat

class BootCompletedReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action
        if (action != Intent.ACTION_BOOT_COMPLETED && action != Intent.ACTION_MY_PACKAGE_REPLACED) {
            return
        }
        val appCtx = context.applicationContext
        val canReceive = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED
        val canSend = ContextCompat.checkSelfPermission(
            appCtx,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (canReceive && canSend) {
            KeepAliveWatchdogWorker.ensurePeriodic(appCtx)
            KeepAliveWatchdogWorker.enqueueOneShotRecovery(appCtx, delaySeconds = 5L)
            val source = if (action == Intent.ACTION_BOOT_COMPLETED) "开机自启" else "应用更新"
            AutoReplyForegroundService.startKeepAlive(appCtx, source = source)
        }
    }
}
