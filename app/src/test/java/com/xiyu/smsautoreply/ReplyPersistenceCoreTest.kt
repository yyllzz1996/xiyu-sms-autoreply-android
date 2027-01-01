package com.xiyu.smsautoreply

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReplyPersistenceCoreTest {

    @Test
    fun dedupPreventsDuplicateWithinRetentionAndExpiresAfterWindow() {
        val now = 1_000_000L
        val key = ReplyPersistenceCore.buildDedupKey("106582961", "回复720711同意")
        val records = listOf(HandledSmsRecord(key = key, handledAtMs = now - 5 * 60_000L))

        assertTrue(ReplyPersistenceCore.isAlreadyHandled(records, key, now))

        val later = now + 31 * 60_000L
        assertFalse(ReplyPersistenceCore.isAlreadyHandled(records, key, later))
        assertTrue(ReplyPersistenceCore.pruneHandled(records, later).isEmpty())
    }

    @Test
    fun partitionPendingTasksSeparatesDueRemainingAndExpiredByTenMinuteRule() {
        val now = 2_000_000L
        val expiredByWatchdogDelay = PendingReplyTask(
            id = "expired_watchdog",
            destination = "106582961",
            text = "111111",
            subId = 1,
            dueAtMs = now - 14 * 60_000L,
            createdAtMs = now - 15 * 60_000L,
            sourceChannel = "广播",
            smsTimestampMs = now - 15 * 60_000L
        )
        val expiredByOriginalSmsAge = PendingReplyTask(
            id = "expired_sms_age",
            destination = "106582961",
            text = "444444",
            subId = 1,
            dueAtMs = now - 1_000L,
            createdAtMs = now - 60_000L,
            sourceChannel = "补漏",
            smsTimestampMs = now - (10 * 60_000L + 1_000L)
        )
        val dueWithinTenMin = PendingReplyTask(
            id = "due",
            destination = "106582961",
            text = "222222",
            subId = 1,
            dueAtMs = now - 1_000L,
            createdAtMs = now - 61_000L,
            sourceChannel = "广播",
            smsTimestampMs = now - 9 * 60_000L
        )
        val futureWithinTenMin = PendingReplyTask(
            id = "future",
            destination = "106582961",
            text = "333333",
            subId = 2,
            dueAtMs = now + 45_000L,
            createdAtMs = now - 15_000L,
            sourceChannel = "补漏",
            smsTimestampMs = now - 2 * 60_000L
        )

        val plan = ReplyPersistenceCore.partitionPendingTasks(
            tasks = listOf(futureWithinTenMin, expiredByWatchdogDelay, expiredByOriginalSmsAge, dueWithinTenMin),
            nowMs = now
        )

        assertEquals(listOf("expired_watchdog", "expired_sms_age"), plan.expired.map { it.id })
        assertEquals(listOf("due"), plan.dueNow.map { it.id })
        assertEquals(listOf("future"), plan.remaining.map { it.id })
    }

    @Test
    fun isSmsExpiredEnforcesStrictTenMinuteCutoff() {
        val now = 5_000_000L
        val tenMin = 10 * 60_000L

        assertFalse(ReplyPersistenceCore.isSmsExpired(now - tenMin, now))
        assertTrue(ReplyPersistenceCore.isSmsExpired(now - tenMin - 1L, now))
        assertTrue(ReplyPersistenceCore.isSmsExpired(now - 15 * 60_000L, now))
        assertFalse(ReplyPersistenceCore.isSmsExpired(0L, now))
        assertFalse(ReplyPersistenceCore.isSmsExpired(now + 5_000L, now))
    }

    @Test
    fun catchUpSinceNeverScansBeforeMonitoringBaseline() {
        val now = 10_000_000L
        val tenMin = 10 * 60_000L

        val recentBaseline = now - 2 * 60_000L
        assertEquals(
            recentBaseline,
            ReplyPersistenceCore.computeEffectiveCatchUpSince(now, tenMin, recentBaseline)
        )

        val oldBaseline = now - 60 * 60_000L
        assertEquals(
            now - tenMin,
            ReplyPersistenceCore.computeEffectiveCatchUpSince(now, tenMin, oldBaseline)
        )
    }

    @Test
    fun expiredSkipTimestampsAutoPruneAfterSevenDays() {
        val dayMs = 24L * 60 * 60_000L
        val now = 20 * dayMs
        val recent1 = now - 1 * dayMs
        val boundary7d = now - 7 * dayMs
        val olderThan7d = now - 7 * dayMs - 1L

        val pruned = ReplyPersistenceCore.pruneExpiredTimestamps(
            timestamps = listOf(olderThan7d, boundary7d, recent1),
            nowMs = now
        )
        assertEquals(listOf(recent1, boundary7d), pruned)

        val allExpired = ReplyPersistenceCore.pruneExpiredTimestamps(
            timestamps = listOf(olderThan7d, now - 10 * dayMs),
            nowMs = now
        )
        assertTrue(allExpired.isEmpty())
    }

    @Test
    fun resolveEffectiveSubIdValidatesActiveSimsAndFallsBackSafely() {
        val active = setOf(2, 5)

        val valid = SmsSendCore.resolveEffectiveSubId(
            requestedSubId = 5,
            activeSubIds = active,
            defaultSmsSubId = 2
        )
        assertEquals(5, valid.effectiveSubId)
        assertEquals(null, valid.fallbackReason)

        val stale = SmsSendCore.resolveEffectiveSubId(
            requestedSubId = 9,
            activeSubIds = active,
            defaultSmsSubId = 2
        )
        assertEquals(2, stale.effectiveSubId)
        assertTrue(stale.fallbackReason != null)

        val staleSingleSim = SmsSendCore.resolveEffectiveSubId(
            requestedSubId = 9,
            activeSubIds = setOf(4),
            defaultSmsSubId = -1
        )
        assertEquals(4, staleSingleSim.effectiveSubId)
        assertTrue(staleSingleSim.fallbackReason != null)

        val unspecified = SmsSendCore.resolveEffectiveSubId(
            requestedSubId = -1,
            activeSubIds = active,
            defaultSmsSubId = 2
        )
        assertEquals(2, unspecified.effectiveSubId)
        assertEquals(null, unspecified.fallbackReason)

        val noPerm = SmsSendCore.resolveEffectiveSubId(
            requestedSubId = 5,
            activeSubIds = null,
            defaultSmsSubId = 2
        )
        assertEquals(5, noPerm.effectiveSubId)
        assertEquals(null, noPerm.fallbackReason)
    }

    @Test
    fun sentStatusReceiverMapsRateLimitAndNoDefaultSmsAppErrors() {
        val (limitMsg, limitOk) = SmsSentStatusReceiver.resolveStatus(
            android.telephony.SmsManager.RESULT_ERROR_LIMIT_EXCEEDED
        )
        assertFalse(limitOk)
        assertTrue(limitMsg.contains("限流"))

        val (noDefaultMsg, noDefaultOk) = SmsSentStatusReceiver.resolveStatus(
            android.telephony.SmsManager.RESULT_NO_DEFAULT_SMS_APP
        )
        assertFalse(noDefaultOk)
        assertTrue(noDefaultMsg.contains("默认短信应用"))
    }
}
