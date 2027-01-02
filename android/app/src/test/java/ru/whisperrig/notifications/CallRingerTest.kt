package ru.whisperrig.notifications

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.whisperrig.data.CallPlaybackPolicy
import ru.whisperrig.data.IncomingCall

class CallRingerTest {
    @Test
    fun `computes expiry delay and clamps past time`() {
        assertEquals(90_000L, callExpiryDelayMillis(100_000L, 10_000L))
        assertEquals(0L, callExpiryDelayMillis(10_000L, 10_000L))
        assertEquals(0L, callExpiryDelayMillis(5_000L, 10_000L))
    }

    @Test
    fun `uses fallback ttl when expiry is missing or unparsable`() {
        assertEquals(CALL_FALLBACK_TTL_MILLIS, callExpiryDelayMillis(null, 10_000L))
        assertEquals(30_000L, callExpiryDelayMillis(null, 10_000L, fallbackMillis = 30_000L))
        val call = IncomingCall(
            callId = 1,
            from = "kate",
            to = "stepan",
            phrase = "фраза",
            expiresAt = "bad",
            expiresAtMillis = null,
            hasAudio = false,
        )
        assertTrue(CallPlaybackPolicy.shouldRing(call, 10_000L))
    }
}
