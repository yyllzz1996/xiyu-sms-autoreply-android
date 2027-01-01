package com.xiyu.smsautoreply

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Telephony
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

class AutoReplyForegroundService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var inboxObserver: ContentObserver? = null
    private var lastObservedKey: String? = null

    override fun onCreate() {
        super.onCreate()
        createChannelIfNeeded()
        promoteToForeground()
        registerInboxObserver()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        promoteToForeground()
        if (intent?.action == ACTION_SCHEDULE_REPLY) {
            val dest = intent.getStringExtra(EXTRA_DESTINATION).orEmpty()
            val text = intent.getStringExtra(EXTRA_TEXT).orEmpty()
            val subId = intent.getIntExtra(EXTRA_SUB_ID, -1)
            val delaySec = intent.getIntExtra(EXTRA_DELAY_SECONDS, 0).coerceAtLeast(0)
            if (dest.isNotBlank() && text.isNotBlank()) {
                val delayMs = delaySec * 1000L
                Log.i(TAG, "前台服务已接管回复任务：$dest (subId=$subId)，延迟 ${delaySec}s")
                mainHandler.postDelayed({
                    SmsHelper.sendSms(applicationContext, dest, text, subId)
                }, delayMs)
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        inboxObserver?.let { observer ->
            runCatching { contentResolver.unregisterContentObserver(observer) }
        }
        inboxObserver = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun promoteToForeground() {
        val notification = buildNotification()
        val fgsType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE
        } else {
            0
        }
        runCatching {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, notification, fgsType)
        }.onFailure { err ->
            Log.e(TAG, "startForeground 失败：${err.message}")
        }
    }

    private fun registerInboxObserver() {
        val hasReadSms = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasReadSms || inboxObserver != null) return

        val observer = object : ContentObserver(mainHandler) {
            override fun onChange(selfChange: Boolean, uri: Uri?) {
                super.onChange(selfChange, uri)
                handleInboxChanged()
            }
        }
        runCatching {
            contentResolver.registerContentObserver(
                Telephony.Sms.Inbox.CONTENT_URI,
                true,
                observer
            )
            inboxObserver = observer
        }.onFailure { err ->
            Log.w(TAG, "注册收件箱兜底监听失败：${err.message}")
        }
    }

    private fun handleInboxChanged() {
        mainHandler.postDelayed({
            val latest = SmsHelper.queryLatestInboxSms(applicationContext) ?: return@postDelayed
            val ageMs = System.currentTimeMillis() - latest.timestampMs
            if (ageMs < -5_000L || ageMs > 30_000L) return@postDelayed
            val key = "${RuleEngine.normalizePhone(latest.sender)}|${latest.timestampMs}|${latest.body.hashCode()}"
            if (key == lastObservedKey) return@postDelayed
            lastObservedKey = key
            AutoReplyDispatcher.onIncomingSms(
                context = applicationContext,
                channel = "收件箱兜底",
                sender = latest.sender,
                body = latest.body,
                subId = latest.subId
            )
        }, 600L)
    }

    private fun createChannelIfNeeded() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "短信自动回复常驻服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持关键词短信监听与延迟自动回复在后台稳定运行"
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(): Notification {
        RuleEngine.ensureInitialized(this)
        val activeCount = RuleEngine.getRules().count { it.enabled }
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val openPendingIntent = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_email)
            .setContentTitle("息语短信自动回复运行中")
            .setContentText("已启用 $activeCount 条规则 · 双卡原路与兜底监听就绪")
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "AutoReplyFgs"
        private const val CHANNEL_ID = "sms_autoreply_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_SCHEDULE_REPLY = "com.xiyu.smsautoreply.ACTION_SCHEDULE_REPLY"
        const val EXTRA_DESTINATION = "extra_destination"
        const val EXTRA_TEXT = "extra_text"
        const val EXTRA_SUB_ID = "extra_sub_id"
        const val EXTRA_DELAY_SECONDS = "extra_delay_seconds"

        fun startKeepAlive(context: Context) {
            val intent = Intent(context.applicationContext, AutoReplyForegroundService::class.java)
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    context.applicationContext.startForegroundService(intent)
                } else {
                    context.applicationContext.startService(intent)
                }
            }.onFailure { err ->
                Log.w(TAG, "启动保活服务失败：${err.message}")
            }
        }

        fun scheduleReply(
            context: Context,
            destination: String,
            text: String,
            subId: Int,
            delaySeconds: Int
        ) {
            val intent = Intent(context.applicationContext, AutoReplyForegroundService::class.java).apply {
                action = ACTION_SCHEDULE_REPLY
                putExtra(EXTRA_DESTINATION, destination)
                putExtra(EXTRA_TEXT, text)
                putExtra(EXTRA_SUB_ID, subId)
                putExtra(EXTRA_DELAY_SECONDS, delaySeconds)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.applicationContext.startForegroundService(intent)
            } else {
                context.applicationContext.startService(intent)
            }
        }
    }
}
