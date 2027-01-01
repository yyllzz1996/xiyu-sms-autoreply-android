package com.xiyu.smsautoreply

import android.content.Context
import android.util.Log

object AutoReplyDispatcher {
    private const val TAG = "AutoReplyDispatcher"
    const val DEFAULT_CATCHUP_WINDOW_MS = ReplyPersistenceCore.MAX_REPLY_AGE_MS

    fun onIncomingSms(
        context: Context,
        channel: String,
        sender: String,
        body: String,
        subId: Int = -1,
        smsTimestampMs: Long = System.currentTimeMillis()
    ) {
        val cleanSender = sender.trim()
        val cleanBody = body.trim()
        if (cleanSender.isEmpty() || cleanBody.isEmpty()) return

        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val effectiveSmsTs = if (smsTimestampMs > 0L) smsTimestampMs else nowMs
        val normalizedSender = RuleEngine.normalizePhone(cleanSender)
        val isFirstTime = ReplyPersistenceStore.tryMarkHandled(
            context = appCtx,
            normalizedSender = normalizedSender,
            body = cleanBody,
            nowMs = nowMs
        )
        if (!isFirstTime) {
            Log.d(TAG, "[$channel] 30分钟持久化去重命中，跳过重复：$cleanSender")
            return
        }

        if (ReplyPersistenceCore.isSmsExpired(effectiveSmsTs, nowMs)) {
            val ageMin = ((nowMs - effectiveSmsTs) / 60_000L).coerceAtLeast(10L)
            ReplyPersistenceStore.recordExpiredSkip(appCtx, nowMs)
            Log.i(TAG, "[$channel] 来信距今已超过 10 分钟（约 ${ageMin} 分钟），按已过期跳过：$cleanSender")
            ExecutionLogStore.append(
                context = appCtx,
                channel = channel,
                sender = cleanSender,
                subId = subId,
                summary = "已过期不再回复",
                detail = "来信距今已超 10 分钟（约 ${ageMin} 分钟前），按已过期跳过：${cleanBody.take(30)}",
                success = false,
                timestampMs = nowMs
            )
            return
        }

        RuleEngine.ensureInitialized(appCtx)
        SmsHelper.recordIncomingSms(appCtx, cleanSender, cleanBody, effectiveSmsTs, subId)

        val decision = RuleEngine.evaluate(sender = cleanSender, body = cleanBody)
        Log.i(TAG, "[$channel] 收到来自 $cleanSender (subId=$subId) 的短信，决策：${decision.reason}")

        if (decision.shouldReply && !decision.replyText.isNullOrBlank()) {
            val replyText = decision.replyText
            val delaySec = decision.delaySeconds.coerceAtLeast(0)
            ExecutionLogStore.append(
                context = appCtx,
                channel = channel,
                sender = cleanSender,
                subId = subId,
                summary = decision.reason,
                detail = "已落盘待发，${if (delaySec > 0) "停顿 ${delaySec} 秒后" else "立即"}回复：$replyText",
                success = true,
                timestampMs = nowMs
            )

            // 先持久化待发任务，即使进程在延迟期间被杀，服务恢复或看门狗也能续发
            ReplyPersistenceStore.enqueuePendingReply(
                context = appCtx,
                destination = cleanSender,
                text = replyText,
                subId = subId,
                delaySeconds = delaySec,
                sourceChannel = channel,
                nowMs = nowMs,
                smsTimestampMs = effectiveSmsTs
            )

            val startResult = AutoReplyForegroundService.triggerPendingDrain(
                context = appCtx,
                source = channel
            )
            if (startResult !is StartServiceResult.Started) {
                if (delaySec == 0) {
                    Log.w(TAG, "前台服务未能立即拉起，直接排空待发队列兜底")
                    drainDuePendingReplies(appCtx, trigger = "$channel-直接兜底")
                } else {
                    Log.w(TAG, "前台服务受限，已交由 WorkManager 在 ${delaySec}s 后唤醒补发")
                    KeepAliveWatchdogWorker.enqueueDelayedDrain(appCtx, delaySec.toLong())
                }
            }
        } else {
            ExecutionLogStore.append(
                context = appCtx,
                channel = channel,
                sender = cleanSender,
                subId = subId,
                summary = "未自动回复：${decision.reason}",
                detail = "来信：${cleanBody.take(40)}",
                success = false,
                timestampMs = nowMs
            )
        }
    }

    /**
     * 原子认领并发送所有已到期的持久化待发任务，返回尚未到期的任务供调用方预约定时。
     */
    fun drainDuePendingReplies(context: Context, trigger: String): List<PendingReplyTask> {
        val appCtx = context.applicationContext
        val nowMs = System.currentTimeMillis()
        val plan = ReplyPersistenceStore.claimDuePendingReplies(appCtx, nowMs)
        for (expired in plan.expired) {
            ReplyPersistenceStore.recordExpiredSkip(appCtx, nowMs)
            ExecutionLogStore.append(
                context = appCtx,
                channel = trigger,
                sender = expired.destination,
                subId = expired.subId,
                summary = "已过期不再回复",
                detail = "距离来信超过 10 分钟，按已过期跳过：${expired.text.take(24)}",
                success = false,
                timestampMs = nowMs
            )
        }
        for (task in plan.dueNow) {
            Log.i(TAG, "[$trigger] 执行持久化待发任务：${task.destination} (subId=${task.subId})")
            SmsHelper.sendSms(appCtx, task.destination, task.text, task.subId)
        }
        return plan.remaining
    }

    /**
     * 补漏扫描：扫描最近 windowMs（默认 10 分钟）内收件箱短信，补处理进程被杀期间漏掉的消息。
     * 超过 10 分钟的短信按已过期处理，不再回复。
     * 返回本轮扫描到的候选短信数量（去重后仅处理未处理过的）。
     */
    fun runCatchUpScan(
        context: Context,
        windowMs: Long = DEFAULT_CATCHUP_WINDOW_MS,
        trigger: String
    ): Int {
        val appCtx = context.applicationContext
        RuleEngine.ensureInitialized(appCtx)
        if (!RuleEngine.masterEnabled) return 0

        val nowMs = System.currentTimeMillis()
        val baseline = ReplyPersistenceStore.ensureMonitoringBaseline(appCtx, nowMs)
        val sinceMs = ReplyPersistenceCore.computeEffectiveCatchUpSince(
            nowMs = nowMs,
            windowMs = windowMs,
            monitoringStartedAtMs = baseline
        )
        val candidates = SmsHelper.queryInboxSince(appCtx, sinceMs = sinceMs, limit = 20)
        ReplyPersistenceStore.recordCatchUpScan(appCtx, nowMs)

        var processed = 0
        for (sms in candidates) {
            val beforeKey = ReplyPersistenceCore.buildDedupKey(
                RuleEngine.normalizePhone(sms.sender),
                sms.body
            )
            // onIncomingSms 内部自带持久化去重与 10 分钟过期校验，重复调用完全幂等
            Log.d(TAG, "[$trigger] 补漏检查短信 key=$beforeKey ts=${sms.timestampMs}")
            onIncomingSms(
                context = appCtx,
                channel = "补漏扫描($trigger)",
                sender = sms.sender,
                body = sms.body,
                subId = sms.subId,
                smsTimestampMs = sms.timestampMs
            )
            processed++
        }
        return processed
    }
}
