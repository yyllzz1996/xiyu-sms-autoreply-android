package com.xiyu.smsautoreply

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class ExecutionLogEntry(
    val timestampMs: Long,
    val channel: String,
    val sender: String,
    val subId: Int,
    val summary: String,
    val detail: String,
    val success: Boolean
)

object ExecutionLogStore {
    private const val PREFS_NAME = "xiyu_exec_logs"
    private const val KEY_LOGS_JSON = "logs_json"
    private const val MAX_LOGS = 50
    private val lock = Any()

    fun append(
        context: Context,
        channel: String,
        sender: String,
        subId: Int,
        summary: String,
        detail: String,
        success: Boolean,
        timestampMs: Long = System.currentTimeMillis()
    ) {
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            val current = readLocked(prefs.getString(KEY_LOGS_JSON, null)).toMutableList()
            current.add(
                0,
                ExecutionLogEntry(
                    timestampMs = timestampMs,
                    channel = channel,
                    sender = sender.ifBlank { "未知号码" },
                    subId = subId,
                    summary = summary,
                    detail = detail,
                    success = success
                )
            )
            val trimmed = current.take(MAX_LOGS)
            val arr = JSONArray()
            for (item in trimmed) {
                arr.put(
                    JSONObject().apply {
                        put("timestampMs", item.timestampMs)
                        put("channel", item.channel)
                        put("sender", item.sender)
                        put("subId", item.subId)
                        put("summary", item.summary)
                        put("detail", item.detail)
                        put("success", item.success)
                    }
                )
            }
            prefs.edit().putString(KEY_LOGS_JSON, arr.toString()).apply()
        }
    }

    fun getLogs(context: Context): List<ExecutionLogEntry> {
        synchronized(lock) {
            val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            return readLocked(prefs.getString(KEY_LOGS_JSON, null))
        }
    }

    fun clear(context: Context) {
        synchronized(lock) {
            context.applicationContext
                .getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_LOGS_JSON)
                .apply()
        }
    }

    private fun readLocked(jsonStr: String?): List<ExecutionLogEntry> {
        if (jsonStr.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(jsonStr)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    add(
                        ExecutionLogEntry(
                            timestampMs = obj.optLong("timestampMs", 0L),
                            channel = obj.optString("channel", ""),
                            sender = obj.optString("sender", "未知号码"),
                            subId = obj.optInt("subId", -1),
                            summary = obj.optString("summary", ""),
                            detail = obj.optString("detail", ""),
                            success = obj.optBoolean("success", false)
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }
}
