package com.xiyu.smsautoreply

import android.content.Context
import android.util.Log

object AutoReplyDispatcher {
    private const val TAG = "AutoReplyDispatcher"
    private const val DEDUP_WINDOW_MS = 60_000L
    private val recentHandledMap = LinkedHashMap<String, Long>()
    private val lock = Any()

    fun onIncomingSms(
        context: Context,
        channel: String,
        sender: String,
        body: String,
        subId: Int = -1
    ) {
        val cleanSender = sender.trim()
        val cleanBody = body.trim()
        if (cleanSender.isEmpty() || cleanBody.isEmpty()) return

        val nowMs = System.currentTimeMillis()
        val dedupKey = "${RuleEngine.normalizePhone(cleanSender)}|${cleanBody.hashCode()}"
        val isDuplicate = synchronized(lock) {
            pruneOldEntriesLocked(nowMs)
            val prev = recentHandledMap[dedupKey]
            if (prev != null && (nowMs - prev) < DEDUP_WINDOW_MS) {
                true
            } else {
                recentHandledMap[dedupKey] = nowMs
                false
            }
        }
        if (isDuplicate) {
            Log.d(TAG, "[$channel] 60秒内已由其他通道处理，跳过重复：$cleanSender")
            return
        }

        val appCtx = context.applicationContext
        RuleEngine.ensureInitialized(appCtx)
        SmsHelper.recordIncomingSms(appCtx, cleanSender, cleanBody, nowMs, subId)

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
                detail = "准备${if (delaySec > 0) "停顿 ${delaySec} 秒后" else "立即"}回复：$replyText",
                success = true,
                timestampMs = nowMs
            )

            val scheduled = runCatching {
                AutoReplyForegroundService.scheduleReply(
                    context = appCtx,
                    destination = cleanSender,
                    text = replyText,
                    subId = subId,
                    delaySeconds = delaySec
                )
            }.isSuccess

            if (!scheduled) {
                Log.w(TAG, "无法拉起前台服务调度回复，直接调用 SmsHelper.sendSms 兜底")
                SmsHelper.sendSms(appCtx, cleanSender, replyText, subId)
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

    private fun pruneOldEntriesLocked(nowMs: Long) {
        val iterator = recentHandledMap.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            if ((nowMs - entry.value) >= DEDUP_WINDOW_MS) {
                iterator.remove()
            }
        }
    }
}
