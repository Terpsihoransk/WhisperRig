package ru.whisperrig.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CallRingerTest {
    @Test
    fun `computes expiry delay and clamps past time`() {
        assertEquals(90_000L, callExpiryDelayMillis(100_000L, 10_000L))
        assertEquals(0L, callExpiryDelayMillis(10_000L, 10_000L))
        assertEquals(0L, callExpiryDelayMillis(5_000L, 10_000L))
        assertNull(callExpiryDelayMillis(null, 10_000L))
    }
}
