package com.xiyu.smsautoreply

import android.Manifest
import android.content.ComponentName
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.Worker
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

class KeepAliveWatchdogWorker(
    appContext: Context,
    params: WorkerParameters
) : Worker(appContext, params) {

    override fun doWork(): Result {
        val ctx = applicationContext
        ReplyPersistenceStore.recordWatchdogHeartbeat(ctx)
        RuleEngine.ensureInitialized(ctx)

        val hasSmsPerm = ContextCompat.checkSelfPermission(
            ctx,
            Manifest.permission.RECEIVE_SMS
        ) == PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(
                ctx,
                Manifest.permission.SEND_SMS
            ) == PackageManager.PERMISSION_GRANTED

        if (!hasSmsPerm) {
            Log.d(TAG, "缺少短信权限，看门狗跳过本轮巡检")
            return Result.success()
        }

        // 1. 先直接排空已到期的持久化待发队列（即使前台服务被系统限制也能发出）
        val remaining = AutoReplyDispatcher.drainDuePendingReplies(ctx, trigger = "看门狗巡检")

        // 2. 扫描最近 10 分钟收件箱，补发进程被杀期间漏掉的短信
        AutoReplyDispatcher.runCatchUpScan(ctx, trigger = "看门狗巡检")

        // 3. 若前台服务已死，尝试拉起；失败时不吞异常，由 startKeepAlive 记录日志
        if (!AutoReplyForegroundService.isRunning) {
            AutoReplyForegroundService.startKeepAlive(ctx, source = "看门狗巡检")
        }

        // 4. 若用户已开启通知使用权，顺手请求系统重绑通知监听服务
        nudgeNotificationListenerIfEnabled(ctx)

        // 5. 若仍有未到期的延迟任务且前台服务未运行，按最近一条到期时间预约一次精准唤醒
        if (!AutoReplyForegroundService.isRunning && remaining.isNotEmpty()) {
            val nextDueMs = remaining.minOf { it.dueAtMs }
            val delaySec = ((nextDueMs - System.currentTimeMillis()) / 1000L).coerceAtLeast(2L)
            enqueueDelayedDrain(ctx, delaySec)
        }

        return Result.success()
    }

    private fun nudgeNotificationListenerIfEnabled(context: Context) {
        val enabled = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ).orEmpty()
        if (enabled.contains(context.packageName)) {
            runCatching {
                NotificationListenerService.requestRebind(
                    ComponentName(context, SmsNotificationListenerService::class.java)
                )
            }.onFailure { err ->
                Log.w(TAG, "请求重绑通知监听失败：${err.message}")
            }
        }
    }

    companion object {
        private const val TAG = "KeepAliveWatchdog"
        private const val UNIQUE_PERIODIC_NAME = "xiyu_keepalive_watchdog_periodic"
        private const val UNIQUE_RECOVERY_NAME = "xiyu_keepalive_watchdog_recovery"
        private const val UNIQUE_DELAYED_DRAIN_NAME = "xiyu_pending_reply_drain"

        fun ensurePeriodic(context: Context) {
            runCatching {
                val request = PeriodicWorkRequestBuilder<KeepAliveWatchdogWorker>(
                    15,
                    TimeUnit.MINUTES
                ).build()
                WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                    UNIQUE_PERIODIC_NAME,
                    ExistingPeriodicWorkPolicy.KEEP,
                    request
                )
            }.onFailure { err ->
                Log.w(TAG, "注册周期看门狗失败：${err.message}")
            }
        }

        fun enqueueOneShotRecovery(context: Context, delaySeconds: Long = 3L) {
            runCatching {
                val request = OneTimeWorkRequestBuilder<KeepAliveWatchdogWorker>()
                    .setInitialDelay(delaySeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    UNIQUE_RECOVERY_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request
                )
            }.onFailure { err ->
                Log.w(TAG, "预约自愈看门狗失败：${err.message}")
            }
        }

        fun enqueueDelayedDrain(context: Context, delaySeconds: Long) {
            runCatching {
                val request = OneTimeWorkRequestBuilder<KeepAliveWatchdogWorker>()
                    .setInitialDelay(delaySeconds.coerceAtLeast(1L), TimeUnit.SECONDS)
                    .build()
                WorkManager.getInstance(context.applicationContext).enqueueUniqueWork(
                    UNIQUE_DELAYED_DRAIN_NAME,
                    ExistingWorkPolicy.REPLACE,
                    request
                )
            }.onFailure { err ->
                Log.w(TAG, "预约待发队列唤醒失败：${err.message}")
            }
        }
    }
}
