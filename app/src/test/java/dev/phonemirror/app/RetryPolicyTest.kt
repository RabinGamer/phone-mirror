package dev.phonemirror.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class RetryPolicyTest {
    @Test
    fun delayGrowsAndIsCapped() {
        assertEquals(1_000L, RetryPolicy.delayMs(0))
        assertEquals(2_000L, RetryPolicy.delayMs(1))
        assertEquals(30_000L, RetryPolicy.delayMs(5))
        assertEquals(30_000L, RetryPolicy.delayMs(50))
    }

    @Test
    fun negativeAttemptUsesFirstDelay() {
        assertEquals(1_000L, RetryPolicy.delayMs(-1))
    }

    @Test
    fun delaysNeverDecrease() {
        var previous = 0L
        for (attempt in 0..10) {
            val delay = RetryPolicy.delayMs(attempt)
            assertTrue(delay >= previous)
            previous = delay
        }
    }
}
