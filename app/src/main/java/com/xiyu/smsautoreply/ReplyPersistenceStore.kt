package com.xiyu.smsautoreply

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

data class HandledSmsRecord(
    val key: String,
    val handledAtMs: Long
)

data class PendingReplyTask(
    val id: String,
    val destination: String,
    val text: String,
    val subId: Int,
    val dueAtMs: Long,
    val createdAtMs: Long,
    val sourceChannel: String,
    val smsTimestampMs: Long = createdAtMs
)

data class PendingDrainPlan(
    val dueNow: List<PendingReplyTask>,
    val remaining: List<PendingReplyTask>,
    val expired: List<PendingReplyTask>
)

internal object ReplyPersistenceCore {
    const val DEDUP_RETENTION_MS = 30 * 60_000L
    const val MAX_HANDLED_RECORDS = 200
    const val MAX_PENDING_TASKS = 50
    const val MAX_REPLY_AGE_MS = 10 * 60_000L
    const val PENDING_EXPIRY_MS = MAX_REPLY_AGE_MS
    const val EXPIRED_STATS_WINDOW_MS = 7L * 24 * 60 * 60_000L
    const val MAX_EXPIRED_TIMESTAMPS = 200

    fun buildDedupKey(normalizedSender: String, body: String): String {
        return "$normalizedSender|${body.trim().hashCode()}"
    }

    fun isSmsExpired(
        smsTimestampMs: Long,
        nowMs: Long,
        maxAgeMs: Long = MAX_REPLY_AGE_MS
    ): Boolean {
        if (smsTimestampMs <= 0L) return false
        return (nowMs - smsTimestampMs) > maxAgeMs
    }

    fun pruneExpiredTimestamps(
        timestamps: List<Long>,
        nowMs: Long,
        windowMs: Long = EXPIRED_STATS_WINDOW_MS
    ): List<Long> {
        return timestamps
            .filter { ts -> ts > 0L && (nowMs - ts) in 0..windowMs }
            .sortedDescending()
            .take(MAX_EXPIRED_TIMESTAMPS)
    }

    fun pruneHandled(
        records: List<HandledSmsRecord>,
        nowMs: Long,
        retentionMs: Long = DEDUP_RETENTION_MS
    ): List<HandledSmsRecord> {
        return records
            .filter { (nowMs - it.handledAtMs) in 0..retentionMs }
            .sortedByDescending { it.handledAtMs }
            .distinctBy { it.key }
            .take(MAX_HANDLED_RECORDS)
    }

    fun isAlreadyHandled(
        records: List<HandledSmsRecord>,
        key: String,
        nowMs: Long,
        retentionMs: Long = DEDUP_RETENTION_MS
    ): Boolean {
        return records.any { it.key == key && (nowMs - it.handledAtMs) in 0..retentionMs }
    }

    fun partitionPendingTasks(
        tasks: List<PendingReplyTask>,
        nowMs: Long,
        expiryMs: Long = PENDING_EXPIRY_MS
    ): PendingDrainPlan {
        val dueNow = mutableListOf<PendingReplyTask>()
        val remaining = mutableListOf<PendingReplyTask>()
        val expired = mutableListOf<PendingReplyTask>()
        for (task in tasks.sortedBy { it.dueAtMs }) {
            val originTs = when {
                task.smsTimestampMs > 0L -> task.smsTimestampMs
                task.createdAtMs > 0L -> task.createdAtMs
                else -> task.dueAtMs
            }
            when {
                (nowMs - originTs) > expiryMs -> expired.add(task)
                task.dueAtMs <= nowMs -> dueNow.add(task)
                else -> remaining.add(task)
            }
        }
        return PendingDrainPlan(dueNow = dueNow, remaining = remaining, expired = expired)
    }

    fun computeEffectiveCatchUpSince(
        nowMs: Long,
        windowMs: Long,
        monitoringStartedAtMs: Long
    ): Long {
        val windowStart = (nowMs - windowMs).coerceAtLeast(0L)
        return if (monitoringStartedAtMs > 0L) {
            maxOf(windowStart, monitoringStartedAtMs)
        } else {
            windowStart
        }
    }
}

object ReplyPersistenceStore {
    private const val PREFS_NAME = "xiyu_reply_persistence"
    private const val KEY_HANDLED_JSON = "handled_sms_json"
    private const val KEY_PENDING_JSON = "pending_replies_json"
    private const val KEY_MONITOR_STARTED_AT = "monitor_started_at_ms"
    private const val KEY_LAST_CATCHUP_AT = "last_catchup_at_ms"
    private const val KEY_LAST_WATCHDOG_AT = "last_watchdog_at_ms"
    private const val KEY_EXPIRED_SKIP_COUNT = "expired_skip_count"
    private const val KEY_LAST_EXPIRED_SKIP_AT = "last_expired_skip_at_ms"
    private const val KEY_EXPIRED_TIMESTAMPS_JSON = "expired_skip_timestamps_json"
    private val lock = Any()

    fun ensureMonitoringBaseline(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        synchronized(lock) {
            val prefs = prefs(context)
            val existing = prefs.getLong(KEY_MONITOR_STARTED_AT, 0L)
            if (existing > 0L) return existing
            prefs.edit().putLong(KEY_MONITOR_STARTED_AT, nowMs).commit()
            return nowMs
        }
    }

    fun getMonitoringBaseline(context: Context): Long {
        synchronized(lock) {
            return prefs(context).getLong(KEY_MONITOR_STARTED_AT, 0L)
        }
    }

    /**
     * 原子检查并记录短信指纹：返回 true 表示首次见到并已落盘，false 表示窗口期内已处理过。
     */
    fun tryMarkHandled(
        context: Context,
        normalizedSender: String,
        body: String,
        nowMs: Long = System.currentTimeMillis()
    ): Boolean {
        val key = ReplyPersistenceCore.buildDedupKey(normalizedSender, body)
        synchronized(lock) {
            val prefs = prefs(context)
            val current = ReplyPersistenceCore.pruneHandled(
                readHandledLocked(prefs.getString(KEY_HANDLED_JSON, null)),
                nowMs
            )
            if (ReplyPersistenceCore.isAlreadyHandled(current, key, nowMs)) {
                return false
            }
            val updated = (listOf(HandledSmsRecord(key = key, handledAtMs = nowMs)) + current)
                .take(ReplyPersistenceCore.MAX_HANDLED_RECORDS)
            prefs.edit().putString(KEY_HANDLED_JSON, encodeHandled(updated)).commit()
            return true
        }
    }

    fun enqueuePendingReply(
        context: Context,
        destination: String,
        text: String,
        subId: Int,
        delaySeconds: Int,
        sourceChannel: String,
        nowMs: Long = System.currentTimeMillis(),
        smsTimestampMs: Long = nowMs
    ): PendingReplyTask {
        val effectiveSmsTs = if (smsTimestampMs > 0L) smsTimestampMs else nowMs
        val task = PendingReplyTask(
            id = UUID.randomUUID().toString(),
            destination = destination,
            text = text,
            subId = subId,
            dueAtMs = nowMs + delaySeconds.coerceAtLeast(0) * 1000L,
            createdAtMs = nowMs,
            sourceChannel = sourceChannel,
            smsTimestampMs = effectiveSmsTs
        )
        synchronized(lock) {
            val prefs = prefs(context)
            val current = readPendingLocked(prefs.getString(KEY_PENDING_JSON, null)).toMutableList()
            current.add(task)
            val trimmed = current.takeLast(ReplyPersistenceCore.MAX_PENDING_TASKS)
            prefs.edit().putString(KEY_PENDING_JSON, encodePending(trimmed)).commit()
        }
        return task
    }

    /**
     * 原子认领所有已到期任务（并清理超时任务），从磁盘中先移除再返回，防止并发或崩溃导致重复发送。
     */
    fun claimDuePendingReplies(
        context: Context,
        nowMs: Long = System.currentTimeMillis()
    ): PendingDrainPlan {
        synchronized(lock) {
            val prefs = prefs(context)
            val current = readPendingLocked(prefs.getString(KEY_PENDING_JSON, null))
            val plan = ReplyPersistenceCore.partitionPendingTasks(current, nowMs)
            if (plan.dueNow.isNotEmpty() || plan.expired.isNotEmpty()) {
                prefs.edit().putString(KEY_PENDING_JSON, encodePending(plan.remaining)).commit()
            }
            return plan
        }
    }

    fun getPendingCount(context: Context): Int {
        synchronized(lock) {
            return readPendingLocked(prefs(context).getString(KEY_PENDING_JSON, null)).size
        }
    }

    fun recordCatchUpScan(context: Context, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            prefs(context).edit().putLong(KEY_LAST_CATCHUP_AT, nowMs).apply()
        }
    }

    fun getLastCatchUpAt(context: Context): Long {
        synchronized(lock) {
            return prefs(context).getLong(KEY_LAST_CATCHUP_AT, 0L)
        }
    }

    fun recordWatchdogHeartbeat(context: Context, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            prefs(context).edit().putLong(KEY_LAST_WATCHDOG_AT, nowMs).apply()
        }
    }

    fun getLastWatchdogAt(context: Context): Long {
        synchronized(lock) {
            return prefs(context).getLong(KEY_LAST_WATCHDOG_AT, 0L)
        }
    }

    fun recordExpiredSkip(context: Context, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val p = prefs(context)
            val current = loadPrunedExpiredTimestampsLocked(p, nowMs)
            val updated = ReplyPersistenceCore.pruneExpiredTimestamps(listOf(nowMs) + current, nowMs)
            persistExpiredTimestampsLocked(p, updated)
        }
    }

    fun getExpiredSkipCount(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        synchronized(lock) {
            val p = prefs(context)
            return loadPrunedExpiredTimestampsLocked(p, nowMs).size
        }
    }

    fun getLastExpiredSkipAt(context: Context, nowMs: Long = System.currentTimeMillis()): Long {
        synchronized(lock) {
            val p = prefs(context)
            return loadPrunedExpiredTimestampsLocked(p, nowMs).firstOrNull() ?: 0L
        }
    }

    fun resetExpiredSkipStats(context: Context) {
        synchronized(lock) {
            prefs(context).edit()
                .remove(KEY_EXPIRED_TIMESTAMPS_JSON)
                .putInt(KEY_EXPIRED_SKIP_COUNT, 0)
                .putLong(KEY_LAST_EXPIRED_SKIP_AT, 0L)
                .apply()
        }
    }

    private fun loadPrunedExpiredTimestampsLocked(
        p: android.content.SharedPreferences,
        nowMs: Long
    ): List<Long> {
        val rawJson = p.getString(KEY_EXPIRED_TIMESTAMPS_JSON, null)
        if (!rawJson.isNullOrBlank()) {
            val parsed = readExpiredTimestampsLocked(rawJson)
            val pruned = ReplyPersistenceCore.pruneExpiredTimestamps(parsed, nowMs)
            if (pruned.size != parsed.size) {
                persistExpiredTimestampsLocked(p, pruned)
            }
            return pruned
        }
        // 兼容旧版本累计计数：若最近一次过期仍在 7 天内则迁移，否则自动清零
        val legacyCount = p.getInt(KEY_EXPIRED_SKIP_COUNT, 0)
        val legacyLastAt = p.getLong(KEY_LAST_EXPIRED_SKIP_AT, 0L)
        if (legacyCount > 0 && legacyLastAt > 0L) {
            val migrated = ReplyPersistenceCore.pruneExpiredTimestamps(
                List(legacyCount.coerceAtMost(ReplyPersistenceCore.MAX_EXPIRED_TIMESTAMPS)) { legacyLastAt },
                nowMs
            )
            persistExpiredTimestampsLocked(p, migrated)
            return migrated
        }
        return emptyList()
    }

    private fun persistExpiredTimestampsLocked(
        p: android.content.SharedPreferences,
        timestamps: List<Long>
    ) {
        val arr = JSONArray()
        for (ts in timestamps) {
            arr.put(ts)
        }
        p.edit()
            .putString(KEY_EXPIRED_TIMESTAMPS_JSON, arr.toString())
            .putInt(KEY_EXPIRED_SKIP_COUNT, timestamps.size)
            .putLong(KEY_LAST_EXPIRED_SKIP_AT, timestamps.firstOrNull() ?: 0L)
            .apply()
    }

    private fun readExpiredTimestampsLocked(jsonStr: String): List<Long> {
        return runCatching {
            val arr = JSONArray(jsonStr)
            buildList {
                for (i in 0 until arr.length()) {
                    val ts = arr.optLong(i, 0L)
                    if (ts > 0L) add(ts)
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun readHandledLocked(jsonStr: String?): List<HandledSmsRecord> {
        if (jsonStr.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(jsonStr)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val key = obj.optString("key")
                    val ts = obj.optLong("handledAtMs", 0L)
                    if (key.isNotEmpty() && ts > 0L) {
                        add(HandledSmsRecord(key, ts))
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodeHandled(records: List<HandledSmsRecord>): String {
        val arr = JSONArray()
        for (rec in records) {
            arr.put(
                JSONObject().apply {
                    put("key", rec.key)
                    put("handledAtMs", rec.handledAtMs)
                }
            )
        }
        return arr.toString()
    }

    private fun readPendingLocked(jsonStr: String?): List<PendingReplyTask> {
        if (jsonStr.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(jsonStr)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    val id = obj.optString("id")
                    val dest = obj.optString("destination")
                    val text = obj.optString("text")
                    if (id.isNotEmpty() && dest.isNotEmpty() && text.isNotEmpty()) {
                        val dueAtMs = obj.optLong("dueAtMs", 0L)
                        val createdAtMs = obj.optLong("createdAtMs", 0L)
                        val smsTimestampMs = obj.optLong("smsTimestampMs", 0L)
                            .takeIf { it > 0L }
                            ?: createdAtMs.takeIf { it > 0L }
                            ?: dueAtMs
                        add(
                            PendingReplyTask(
                                id = id,
                                destination = dest,
                                text = text,
                                subId = obj.optInt("subId", -1),
                                dueAtMs = dueAtMs,
                                createdAtMs = createdAtMs,
                                sourceChannel = obj.optString("sourceChannel", "待发队列"),
                                smsTimestampMs = smsTimestampMs
                            )
                        )
                    }
                }
            }
        }.getOrDefault(emptyList())
    }

    private fun encodePending(tasks: List<PendingReplyTask>): String {
        val arr = JSONArray()
        for (t in tasks) {
            arr.put(
                JSONObject().apply {
                    put("id", t.id)
                    put("destination", t.destination)
                    put("text", t.text)
                    put("subId", t.subId)
                    put("dueAtMs", t.dueAtMs)
                    put("createdAtMs", t.createdAtMs)
                    put("sourceChannel", t.sourceChannel)
                    put("smsTimestampMs", t.smsTimestampMs)
                }
            )
        }
        return arr.toString()
    }
}
