package com.xiyu.smsautoreply

import android.app.Notification
import android.content.ComponentName
import android.os.Handler
import android.os.Looper
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.util.Log

class SmsNotificationListenerService : NotificationListenerService() {

    private val handler = Handler(Looper.getMainLooper())

    override fun onListenerConnected() {
        super.onListenerConnected()
        Log.i(TAG, "通知监听服务已连接，拉起保活前台服务")
        KeepAliveWatchdogWorker.ensurePeriodic(applicationContext)
        AutoReplyForegroundService.startKeepAlive(applicationContext, source = "通知监听连接")
    }

    override fun onListenerDisconnected() {
        super.onListenerDisconnected()
        Log.w(TAG, "通知监听服务断开，请求系统重新绑定")
        runCatching {
            requestRebind(ComponentName(this, SmsNotificationListenerService::class.java))
        }.onFailure { err ->
            Log.w(TAG, "requestRebind 失败：${err.message}")
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName.orEmpty()
        if (pkg !in SMS_PACKAGES) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim().orEmpty()
        val normalText = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val body = bigText.ifEmpty { normalText }

        if (title.isBlank() || body.isBlank()) return

        val notifPostTime = sbn.postTime.takeIf { it > 0L } ?: System.currentTimeMillis()
        // 延迟 1500ms 再兜底分发，让主通道 SMS_RECEIVED 广播（携带精确 subId 卡槽）优先处理并去重
        handler.postDelayed({
            AutoReplyDispatcher.onIncomingSms(
                context = applicationContext,
                channel = "通知兜底",
                sender = title,
                body = body,
                subId = -1,
                smsTimestampMs = notifPostTime
            )
        }, 1500L)
    }

    companion object {
        private const val TAG = "SmsNotifListener"
        private val SMS_PACKAGES = setOf(
            "com.android.mms",
            "com.google.android.apps.messaging",
            "com.samsung.android.messaging",
            "com.huawei.message",
            "com.hihonor.mms",
            "com.vivo.message",
            "com.coloros.mms",
            "com.oplus.mms",
            "com.miui.mms",
            "com.oneplus.mms"
        )
    }
}
