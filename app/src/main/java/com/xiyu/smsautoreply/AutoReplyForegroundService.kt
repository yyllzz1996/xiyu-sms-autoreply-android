package com.xiyu.smsautoreply

import android.Manifest
import android.app.ForegroundServiceStartNotAllowedException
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
import java.util.Collections

sealed class StartServiceResult {
    data object Started : StartServiceResult()
    data class BlockedByBackgroundLimit(val reason: String) : StartServiceResult()
    data class Failed(val reason: String) : StartServiceResult()
}

class AutoReplyForegroundService : Service() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private val scheduledTaskIds = Collections.synchronizedSet(HashSet<String>())
    private var inboxObserver: ContentObserver? = null
    private var lastObservedKey: String? = null

    override fun onCreate() {
        super.onCreate()
        isRunning = true
        ReplyPersistenceStore.ensureMonitoringBaseline(this)
        createChannelIfNeeded()
        promoteToForeground()
        registerInboxObserver()
        KeepAliveWatchdogWorker.ensurePeriodic(this)

        // 服务恢复时先排空持久化待发队列，再补扫最近 10 分钟收件箱
        drainAndSchedulePending("服务启动")
        mainHandler.post {
            AutoReplyDispatcher.runCatchUpScan(applicationContext, trigger = "服务启动")
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        isRunning = true
        promoteToForeground()
        when (intent?.action) {
            ACTION_DRAIN_PENDING, ACTION_SCHEDULE_REPLY -> {
                drainAndSchedulePending("前台调度")
            }
            else -> {
                drainAndSchedulePending("保活刷新")
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.w(TAG, "检测到应用从最近任务被划掉，预约看门狗 3 秒后自愈恢复")
        ExecutionLogStore.append(
            context = applicationContext,
            channel = "保活自愈",
            sender = "系统事件",
            subId = -1,
            summary = "检测到最近任务划卡，已预约自愈恢复",
            detail = "3 秒后通过看门狗尝试重启守护服务并补漏扫描",
            success = true
        )
        KeepAliveWatchdogWorker.enqueueOneShotRecovery(applicationContext, delaySeconds = 3L)
    }

    override fun onDestroy() {
        isRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        scheduledTaskIds.clear()
        inboxObserver?.let { observer ->
            runCatching { contentResolver.unregisterContentObserver(observer) }
        }
        inboxObserver = null
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun drainAndSchedulePending(trigger: String) {
        val remaining = AutoReplyDispatcher.drainDuePendingReplies(applicationContext, trigger)
        val nowMs = System.currentTimeMillis()
        for (task in remaining) {
            if (!scheduledTaskIds.add(task.id)) continue
            val delayMs = (task.dueAtMs - nowMs).coerceAtLeast(0L)
            Log.i(TAG, "前台服务已接管持久化待发任务：${task.destination} (subId=${task.subId})，剩余 ${delayMs / 1000}s")
            mainHandler.postDelayed({
                scheduledTaskIds.remove(task.id)
                drainAndSchedulePending("定时到期")
            }, delayMs)
        }
    }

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
            ExecutionLogStore.append(
                context = applicationContext,
                channel = "保活服务",
                sender = "系统事件",
                subId = -1,
                summary = "前台通知提升失败",
                detail = err.message ?: err.javaClass.simpleName,
                success = false
            )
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
                subId = latest.subId,
                smsTimestampMs = latest.timestampMs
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
            .setContentText("已启用 $activeCount 条规则 · 补漏与看门狗守护就绪")
            .setContentIntent(openPendingIntent)
            .setOngoing(true)
            .build()
    }

    companion object {
        private const val TAG = "AutoReplyFgs"
        private const val CHANNEL_ID = "sms_autoreply_channel"
        private const val NOTIFICATION_ID = 1001

        const val ACTION_DRAIN_PENDING = "com.xiyu.smsautoreply.ACTION_DRAIN_PENDING"
        const val ACTION_SCHEDULE_REPLY = "com.xiyu.smsautoreply.ACTION_SCHEDULE_REPLY"

        @Volatile
        var isRunning: Boolean = false
            private set

        fun startKeepAlive(context: Context, source: String = "主动启动"): StartServiceResult {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, AutoReplyForegroundService::class.java)
            return startServiceInternal(appCtx, intent, source)
        }

        fun triggerPendingDrain(context: Context, source: String): StartServiceResult {
            val appCtx = context.applicationContext
            val intent = Intent(appCtx, AutoReplyForegroundService::class.java).apply {
                action = ACTION_DRAIN_PENDING
            }
            return startServiceInternal(appCtx, intent, source)
        }

        private fun startServiceInternal(
            appCtx: Context,
            intent: Intent,
            source: String
        ): StartServiceResult {
            return try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    appCtx.startForegroundService(intent)
                } else {
                    appCtx.startService(intent)
                }
                StartServiceResult.Started
            } catch (err: Throwable) {
                val isBgBlocked = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    err is ForegroundServiceStartNotAllowedException
                val reason = err.message ?: err.javaClass.simpleName
                Log.w(TAG, "[$source] 启动保活服务失败（bgBlocked=$isBgBlocked）：$reason")
                ExecutionLogStore.append(
                    context = appCtx,
                    channel = "保活服务",
                    sender = source,
                    subId = -1,
                    summary = if (isBgBlocked) "后台启动前台服务被系统限制" else "启动保活服务异常",
                    detail = if (isBgBlocked) {
                        "Android 12+ 后台限制拦截，已自动切至看门狗兜底（请在体检页开启自启动与电池无限制）"
                    } else {
                        reason
                    },
                    success = false
                )
                KeepAliveWatchdogWorker.enqueueOneShotRecovery(appCtx, delaySeconds = 5L)
                if (isBgBlocked) {
                    StartServiceResult.BlockedByBackgroundLimit(reason)
                } else {
                    StartServiceResult.Failed(reason)
                }
            }
        }
    }
}
