package com.xiyu.smsautoreply

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony

class SmsBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val messages = Telephony.Sms.Intents.getMessagesFromIntent(intent)
        if (messages.isNullOrEmpty()) return

        val subId = intent.getIntExtra(
            "subscription",
            intent.getIntExtra("android.telephony.extra.SUBSCRIPTION_INDEX", -1)
        )

        // 合并长短信分片，按发信人聚合完整正文
        val groupedBySender = messages.groupBy { it.originatingAddress.orEmpty() }

        for ((sender, segments) in groupedBySender) {
            if (sender.isBlank()) continue
            val fullBody = segments.joinToString(separator = "") { it.messageBody.orEmpty() }
            val smsTs = segments.map { it.timestampMillis }.filter { it > 0L }.minOrNull()
                ?: System.currentTimeMillis()
            AutoReplyDispatcher.onIncomingSms(
                context = context,
                channel = "短信广播",
                sender = sender,
                body = fullBody,
                subId = subId,
                smsTimestampMs = smsTs
            )
        }
    }
}
