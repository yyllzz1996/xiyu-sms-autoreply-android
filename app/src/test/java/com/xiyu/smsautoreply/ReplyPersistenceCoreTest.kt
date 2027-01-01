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
    fun partitionPendingTasksSeparatesDueRemainingAndExpired() {
        val now = 2_000_000L
        val expiredTask = PendingReplyTask(
            id = "expired",
            destination = "106582961",
            text = "111111",
            subId = 1,
            dueAtMs = now - 35 * 60_000L,
            createdAtMs = now - 36 * 60_000L,
            sourceChannel = "广播"
        )
        val dueTask = PendingReplyTask(
            id = "due",
            destination = "106582961",
            text = "222222",
            subId = 1,
            dueAtMs = now - 1_000L,
            createdAtMs = now - 61_000L,
            sourceChannel = "广播"
        )
        val futureTask = PendingReplyTask(
            id = "future",
            destination = "106582961",
            text = "333333",
            subId = 2,
            dueAtMs = now + 45_000L,
            createdAtMs = now - 15_000L,
            sourceChannel = "补漏"
        )

        val plan = ReplyPersistenceCore.partitionPendingTasks(
            tasks = listOf(futureTask, expiredTask, dueTask),
            nowMs = now
        )

        assertEquals(listOf("expired"), plan.expired.map { it.id })
        assertEquals(listOf("due"), plan.dueNow.map { it.id })
        assertEquals(listOf("future"), plan.remaining.map { it.id })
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
}
