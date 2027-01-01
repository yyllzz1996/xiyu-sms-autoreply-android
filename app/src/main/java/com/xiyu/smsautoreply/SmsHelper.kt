package com.xiyu.smsautoreply

import android.Manifest
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import android.telephony.SmsManager
import android.telephony.SubscriptionManager
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicInteger

data class RecentSmsItem(
    val sender: String,
    val body: String,
    val timestampMs: Long,
    val subId: Int = -1
)

internal data class SubIdResolution(
    val effectiveSubId: Int,
    val fallbackReason: String? = null
)

internal object SmsSendCore {
    fun resolveEffectiveSubId(
        requestedSubId: Int,
        activeSubIds: Set<Int>?,
        defaultSmsSubId: Int
    ): SubIdResolution {
        val validDefault = defaultSmsSubId.takeIf {
            it > 0 && (activeSubIds == null || it in activeSubIds)
        } ?: -1

        if (requestedSubId <= 0) {
            return SubIdResolution(effectiveSubId = validDefault)
        }

        if (activeSubIds != null && requestedSubId !in activeSubIds) {
            val fallbackSubId = when {
                validDefault > 0 -> validDefault
                activeSubIds.size == 1 -> activeSubIds.first()
                else -> -1
            }
            return SubIdResolution(
                effectiveSubId = fallbackSubId,
                fallbackReason = "原卡槽 subId=$requestedSubId 已失效，已切换至默认卡(subId=$fallbackSubId)"
            )
        }

        return SubIdResolution(effectiveSubId = requestedSubId)
    }
}

object SmsHelper {
    private const val TAG = "XiyuSmsHelper"
    private const val PREFS_RECENT = "xiyu_recent_sms_cache"
    private const val KEY_RECENT_JSON = "recent_items"
    private const val MAX_RECENT = 30
    private val requestCodeGen = AtomicInteger(1000)

    fun sendSms(
        context: Context,
        destination: String,
        text: String,
        subId: Int = -1
    ): Result<Unit> {
        if (destination.isBlank() || text.isBlank()) {
            return Result.failure(IllegalArgumentException("收件号码或短信内容不能为空"))
        }
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.SEND_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            ExecutionLogStore.append(
                context = context,
                channel = "发送",
                sender = destination,
                subId = subId,
                summary = "发送失败：缺少 SEND_SMS 权限",
                detail = "预览：${text.take(20)}",
                success = false
            )
            return Result.failure(SecurityException("尚未授予发送短信权限（SEND_SMS）"))
        }

        val activeSubIds = queryActiveSubIds(context)
        val defaultSmsSubId = runCatching {
            SubscriptionManager.getDefaultSmsSubscriptionId()
        }.getOrDefault(-1)
        val resolution = SmsSendCore.resolveEffectiveSubId(
            requestedSubId = subId,
            activeSubIds = activeSubIds,
            defaultSmsSubId = defaultSmsSubId
        )
        val effectiveSubId = resolution.effectiveSubId
        resolution.fallbackReason?.let { reason ->
            Log.w(TAG, "$destination: $reason")
            ExecutionLogStore.append(
                context = context,
                channel = "双卡校验",
                sender = destination,
                subId = effectiveSubId,
                summary = "原卡槽无效，已自动回退默认卡",
                detail = reason,
                success = true
            )
        }

        return runCatching {
            val smsManager = resolveSmsManager(context, effectiveSubId)
            val parts = smsManager.divideMessage(text)
            if (parts.size > 1) {
                val sentIntents = ArrayList<PendingIntent>(parts.size)
                for (i in parts.indices) {
                    sentIntents.add(
                        createSentPendingIntent(
                            context = context,
                            destination = destination,
                            subId = effectiveSubId,
                            preview = parts[i].take(20),
                            partIndex = i + 1,
                            partCount = parts.size
                        )
                    )
                }
                smsManager.sendMultipartTextMessage(destination, null, parts, sentIntents, null)
            } else {
                val sentIntent = createSentPendingIntent(
                    context = context,
                    destination = destination,
                    subId = effectiveSubId,
                    preview = text.take(20),
                    partIndex = 1,
                    partCount = 1
                )
                smsManager.sendTextMessage(destination, null, text, sentIntent, null)
            }
            Log.i(TAG, "已提交发送至 $destination (subId=$effectiveSubId, parts=${parts.size})：${text.take(24)}")
            Unit
        }.onFailure { err ->
            ExecutionLogStore.append(
                context = context,
                channel = "发送",
                sender = destination,
                subId = effectiveSubId,
                summary = "提交发送异常：${err.message ?: err.javaClass.simpleName}",
                detail = "预览：${text.take(20)}",
                success = false
            )
        }
    }

    private fun queryActiveSubIds(context: Context): Set<Int>? {
        val hasPhonePerm = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_PHONE_STATE
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasPhonePerm) return null

        return runCatching {
            val manager = context.getSystemService(SubscriptionManager::class.java)
            val list = manager?.activeSubscriptionInfoList
            if (list.isNullOrEmpty()) {
                null
            } else {
                list.map { it.subscriptionId }.filter { it > 0 }.toSet().takeIf { it.isNotEmpty() }
            }
        }.getOrNull()
    }

    private fun resolveSmsManager(context: Context, subId: Int): SmsManager {
        return if (subId > 0) {
            runCatching {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    context.getSystemService(SmsManager::class.java).createForSubscriptionId(subId)
                } else {
                    @Suppress("DEPRECATION")
                    SmsManager.getSmsManagerForSubscriptionId(subId)
                }
            }.getOrElse {
                defaultSmsManager(context)
            }
        } else {
            defaultSmsManager(context)
        }
    }

    private fun defaultSmsManager(context: Context): SmsManager {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            context.getSystemService(SmsManager::class.java)
        } else {
            @Suppress("DEPRECATION")
            SmsManager.getDefault()
        }
    }

    private fun createSentPendingIntent(
        context: Context,
        destination: String,
        subId: Int,
        preview: String,
        partIndex: Int = 1,
        partCount: Int = 1
    ): PendingIntent {
        val intent = Intent(context.applicationContext, SmsSentStatusReceiver::class.java).apply {
            putExtra(SmsSentStatusReceiver.EXTRA_DESTINATION, destination)
            putExtra(SmsSentStatusReceiver.EXTRA_SUB_ID, subId)
            putExtra(SmsSentStatusReceiver.EXTRA_PREVIEW, preview)
            putExtra(SmsSentStatusReceiver.EXTRA_PART_INDEX, partIndex)
            putExtra(SmsSentStatusReceiver.EXTRA_PART_COUNT, partCount)
        }
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        val reqCode = requestCodeGen.incrementAndGet()
        return PendingIntent.getBroadcast(context.applicationContext, reqCode, intent, flags)
    }

    fun recordIncomingSms(
        context: Context,
        sender: String,
        body: String,
        timestampMs: Long = System.currentTimeMillis(),
        subId: Int = -1
    ) {
        if (sender.isBlank() || body.isBlank()) return
        synchronized(this) {
            val existing = loadCachedBroadcastSms(context).toMutableList()
            existing.add(
                0,
                RecentSmsItem(
                    sender = sender.trim(),
                    body = body.trim(),
                    timestampMs = timestampMs,
                    subId = subId
                )
            )
            val deduped = deduplicateSms(existing).take(MAX_RECENT)
            val arr = JSONArray()
            for (item in deduped) {
                arr.put(
                    JSONObject().apply {
                        put("sender", item.sender)
                        put("body", item.body)
                        put("timestampMs", item.timestampMs)
                        put("subId", item.subId)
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

    fun queryLatestInboxSms(context: Context): RecentSmsItem? {
        return querySystemInboxSms(context, limit = 1).firstOrNull()
    }

    fun queryInboxSince(context: Context, sinceMs: Long, limit: Int = 20): List<RecentSmsItem> {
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
                Telephony.Sms.DATE,
                Telephony.Sms.SUBSCRIPTION_ID
            )
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                "${Telephony.Sms.DATE} >= ?",
                arrayOf(sinceMs.toString()),
                "${Telephony.Sms.DATE} ASC"
            )?.use { cursor ->
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                val subIdx = cursor.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
                while (cursor.moveToNext() && list.size < limit) {
                    val sender = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty().trim() else ""
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty().trim() else ""
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val subId = if (subIdx >= 0 && !cursor.isNull(subIdx)) cursor.getInt(subIdx) else -1
                    if (sender.isNotEmpty() && body.isNotEmpty()) {
                        list.add(
                            RecentSmsItem(
                                sender = sender,
                                body = body,
                                timestampMs = date,
                                subId = subId
                            )
                        )
                    }
                }
            }
            list
        }.getOrDefault(emptyList())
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
                    val subId = obj.optInt("subId", -1)
                    if (s.isNotEmpty() && b.isNotEmpty()) {
                        add(RecentSmsItem(s, b, t, subId))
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
                Telephony.Sms.DATE,
                Telephony.Sms.SUBSCRIPTION_ID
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
                val subIdx = cursor.getColumnIndex(Telephony.Sms.SUBSCRIPTION_ID)
                while (cursor.moveToNext() && list.size < limit) {
                    val sender = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty().trim() else ""
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty().trim() else ""
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else 0L
                    val subId = if (subIdx >= 0 && !cursor.isNull(subIdx)) cursor.getInt(subIdx) else -1
                    if (body.isNotEmpty()) {
                        list.add(
                            RecentSmsItem(
                                sender = sender.ifEmpty { "未知号码" },
                                body = body,
                                timestampMs = date,
                                subId = subId
                            )
                        )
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
