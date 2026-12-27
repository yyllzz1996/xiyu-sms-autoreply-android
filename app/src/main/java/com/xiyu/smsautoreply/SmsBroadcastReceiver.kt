package com.xiyu.smsautoreply

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Telephony
import android.telephony.SmsManager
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
            val decision = RuleEngine.evaluate(sender = sender, body = fullBody)

            Log.i(TAG, "收到来自 $sender 的短信，决策：${decision.reason}")

            if (decision.shouldReply && !decision.replyText.isNullOrBlank()) {
                val pendingResult = goAsync()
                val delayMs = (decision.delaySeconds * 1000L).coerceAtLeast(0L)
                Handler(Looper.getMainLooper()).postDelayed({
                    try {
                        sendSmsReply(context, sender, decision.replyText)
                    } finally {
                        pendingResult.finish()
                    }
                }, delayMs)
            }
        }
    }

    private fun sendSmsReply(context: Context, destination: String, text: String) {
        val smsManager: SmsManager = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }

        val parts = smsManager.divideMessage(text)
        if (parts.size > 1) {
            smsManager.sendMultipartTextMessage(destination, null, parts, null, null)
        } else {
            smsManager.sendTextMessage(destination, null, text, null, null)
        }
        Log.i(TAG, "已向 $destination 自动回复：${text.take(24)}...")
    }

    companion object {
        private const val TAG = "SmsAutoReplyReceiver"
    }
}
