package com.xiyu.smsautoreply

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat

class AutoReplyForegroundService : Service() {

    override fun onCreate() {
        super.onCreate()
        createChannelIfNeeded()
        startForeground(NOTIFICATION_ID, buildNotification())
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createChannelIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "短信自动回复常驻服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持关键词短信监听在后台稳定运行"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        RuleEngine.ensureInitialized(this)
        val activeCount = RuleEngine.getRules().count { it.enabled }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("息语短信自动回复运行中")
            .setContentText("已启用 $activeCount 条关键词触发规则")
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "sms_autoreply_channel"
        private const val NOTIFICATION_ID = 1001
    }
}
