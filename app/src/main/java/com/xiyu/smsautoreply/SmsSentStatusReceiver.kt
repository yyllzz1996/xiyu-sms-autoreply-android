package com.xiyu.smsautoreply

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.SmsManager
import android.util.Log

class SmsSentStatusReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val destination = intent.getStringExtra(EXTRA_DESTINATION).orEmpty()
        val subId = intent.getIntExtra(EXTRA_SUB_ID, -1)
        val preview = intent.getStringExtra(EXTRA_PREVIEW).orEmpty()
        val partIndex = intent.getIntExtra(EXTRA_PART_INDEX, 1)
        val partCount = intent.getIntExtra(EXTRA_PART_COUNT, 1)

        val (baseSummary, success) = resolveStatus(resultCode)
        val summary = if (partCount > 1) "$baseSummary（分片 $partIndex/$partCount）" else baseSummary
        val detail = "预览：$preview"
        Log.i(TAG, "$destination (subId=$subId) -> $summary | $detail")
        ExecutionLogStore.append(
            context = context,
            channel = "发送回执",
            sender = destination,
            subId = subId,
            summary = summary,
            detail = detail,
            success = success
        )
    }

    companion object {
        private const val TAG = "SmsSentStatusReceiver"
        const val EXTRA_DESTINATION = "extra_destination"
        const val EXTRA_SUB_ID = "extra_sub_id"
        const val EXTRA_PREVIEW = "extra_preview"
        const val EXTRA_PART_INDEX = "extra_part_index"
        const val EXTRA_PART_COUNT = "extra_part_count"

        internal fun resolveStatus(resultCode: Int): Pair<String, Boolean> {
            return when (resultCode) {
                Activity.RESULT_OK -> "系统回执：发送成功" to true
                SmsManager.RESULT_ERROR_SHORT_CODE_NOT_ALLOWED ->
                    "被系统拦截：短号/付费短信权限未设为始终允许" to false
                SmsManager.RESULT_ERROR_SHORT_CODE_NEVER_ALLOWED ->
                    "被系统拦截：短号/付费短信权限已禁止，请到系统设置改为始终允许" to false
                SmsManager.RESULT_ERROR_LIMIT_EXCEEDED ->
                    "发送失败：短时间内发送过于频繁，已被系统限流" to false
                SmsManager.RESULT_NO_DEFAULT_SMS_APP ->
                    "发送失败：系统未设置默认短信应用，无法发送" to false
                SmsManager.RESULT_ERROR_NO_SERVICE -> "发送失败：当前卡无信号" to false
                SmsManager.RESULT_ERROR_RADIO_OFF -> "发送失败：飞行模式或关闭射频" to false
                SmsManager.RESULT_ERROR_GENERIC_FAILURE ->
                    "发送失败：被系统后台拦截或卡槽/余额异常，请检查发送短信与付费短信权限" to false
                else -> "发送失败：未知错误码($resultCode)" to false
            }
        }
    }
}
