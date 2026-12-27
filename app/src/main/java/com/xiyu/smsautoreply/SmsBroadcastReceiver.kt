package com.xiyu.smsautoreply

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.util.Log

class SmsBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        RuleEngine.ensureInitialized(context)

        // 合并长短信分片，按发信人聚合完整正文
        val groupedBySender = messages.groupBy { it.originatingAddress.orEmpty() }

        for ((sender, segments) in groupedBySender) {
            if (sender.isBlank()) continue
            val fullBody = segments.joinToString(separator = "") { it.messageBody.orEmpty() }

            // 缓存最近收到的真短信，方便用户在 App 内直接点选进行“傻瓜式示范教学”
            SmsHelper.recordIncomingSms(context, sender, fullBody)

            val decision = RuleEngine.evaluate(sender = sender, body = fullBody)
            Log.i(TAG, "收到来自 $sender 的短信，决策：${decision.reason}")

            if (decision.shouldReply && !decision.replyText.isNullOrBlank()) {
                val pendingResult = goAsync()
                val delayMs = (decision.delaySeconds * 1000L).coerceAtLeast(0L)
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        SmsHelper.sendSms(context, sender, decision.replyText)
                    } finally {
                        pendingResult.finish()
                    }
                }, delayMs)
            }
        }
    }

    companion object {
        private const val TAG = "SmsAutoReplyReceiver"
    }
}
