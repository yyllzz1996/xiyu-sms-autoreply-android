package com.xiyu.smsautoreply

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject

data class RecentSmsItem(
    val sender: String,
    val body: String,
    val timestampMs: Long
)

object SmsHelper {
    private const val TAG = "XiyuSmsHelper"
    private const val PREFS_RECENT = "xiyu_recent_sms_cache"
    private const val KEY_RECENT_JSON = "recent_items"
    private const val MAX_RECENT = 30

    fun sendSms(context: Context, destination: String, text: String): Result<Unit> {
        if (destination.isBlank() || text.isBlank()) {
            return Result.failure(IllegalArgumentException("收件号码或短信内容不能为空"))
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            return Result.failure(SecurityException("尚未授予发送短信权限（SEND_SMS）"))
        }

        return runCatching {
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
            Log.i(TAG, "已向 $destination 发送短信：${text.take(24)}")
        }
    }

    fun recordIncomingSms(context: Context, sender: String, body: String, timestampMs: Long = System.currentTimeMillis()) {
        if (sender.isBlank() || body.isBlank()) return
        synchronized(this) {
            val existing = loadCachedBroadcastSms(context).toMutableList()
            existing.add(0, RecentSmsItem(sender = sender.trim(), body = body.trim(), timestampMs = timestampMs))
            val deduped = deduplicateSms(existing).take(MAX_RECENT)
            val arr = JSONArray()
            for (item in deduped) {
                arr.put(
                    JSONObject().apply {
                        put("sender", item.sender)
                        put("body", item.body)
                        put("timestampMs", item.timestampMs)
                    }
                )
            }
            context.applicationContext
                .getSharedPreferences(PREFS_RECENT, Context.MODE_PRIVATE)
                .edit()
                .putString(KEY_RECENT_JSON, arr.toString())
                .apply()
        }
    }

    fun loadRecentIncomingSms(context: Context, limit: Int = 25): List<RecentSmsItem> {
        val combined = mutableListOf<RecentSmsItem>()
        combined.addAll(loadCachedBroadcastSms(context))
        combined.addAll(querySystemInboxSms(context, limit))
        return deduplicateSms(combined)
            .sortedByDescending { it.timestampMs }
            .take(limit)
    }

    private fun loadCachedBroadcastSms(context: Context): List<RecentSmsItem> {
        val json = context.applicationContext
            .getSharedPreferences(PREFS_RECENT, Context.MODE_PRIVATE)
            .getString(KEY_RECENT_JSON, null)
            ?: return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val s = obj.optString("sender").trim()
                    val b = obj.optString("body").trim()
                    val t = obj.optLong("timestampMs", 0L)
                    if (s.isNotEmpty() && b.isNotEmpty()) {
                        add(RecentSmsItem(s, b, t))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun querySystemInboxSms(context: Context, limit: Int): List<RecentSmsItem> {
        val hasReadSms = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasReadSms) return emptyList()

        return runCatching {
            val list = mutableListOf<RecentSmsItem>()
            val projection = arrayOf(
                Telephony.Sms.ADDRESS,
                Telephony.Sms.BODY,
                Telephony.Sms.DATE
            )
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                while (cursor.moveToNext() && list.size < limit) {
                    val sender = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty().trim() else ""
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty().trim() else ""
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    if (body.isNotEmpty()) {
                        list.add(RecentSmsItem(sender = sender.ifEmpty { "未知号码" }, body = body, timestampMs = date))
                    }
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun deduplicateSms(items: List<RecentSmsItem>): List<RecentSmsItem> {
        val seen = HashSet<String>()
        val result = ArrayList<RecentSmsItem>(items.size)
        for (item in items.sortedByDescending { it.timestampMs }) {
            val minuteBucket = item.timestampMs / 60_000L
            val key = "${RuleEngine.normalizePhone(item.sender)}|${item.body}|$minuteBucket"
            if (seen.add(key)) {
                result.add(item)
            }
        }
        return result
    }
}
