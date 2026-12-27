package ru.whisperrig.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthModelsTest {
    @Test
    fun `login request always sends android client and device name`() {
        val encoded = WhisperRigJson.encodeToString(
            LoginRequest.serializer(),
            LoginRequest(
                username = "alice",
                password = "secret",
                client = "android",
                deviceName = "Test Phone",
            ),
        )

        assertTrue(encoded.contains("\"client\":\"android\""))
        assertTrue(encoded.contains("\"device_name\":\"Test Phone\""))
    }

    @Test
    fun `parses login response with device token`() {
        val response = WhisperRigJson.decodeFromString(
            LoginResponse.serializer(),
            """
            {
              "user": {"id": 1, "username": "alice", "created_at": "2026-12-26T00:00:00+00:00"},
              "device": {"id": 4, "name": "Test Phone", "kind": "android"},
              "token": "device-token"
            }
            """.trimIndent(),
        )

        assertEquals("alice", response.user.username)
        assertEquals("android", response.device.kind)
        assertEquals("device-token", response.token)
    }

    @Test
    fun `parses server error envelope`() {
        val error = WhisperRigJson.decodeFromString(
            ErrorEnvelope.serializer(),
            """{"error":{"code":"invalid_credentials","message":"Неверный логин или пароль"}}""",
        )

        assertEquals("invalid_credentials", error.error.code)
        assertEquals("Неверный логин или пароль", error.error.message)
    }
}
