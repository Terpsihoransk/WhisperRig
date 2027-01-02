package ru.whisperrig.data

interface CallRepository {
    suspend fun fetchAudio(callId: Long): ByteArray?
    suspend fun ack(callId: Long, action: String): Boolean
}

class DefaultCallRepository(
    private val api: WhisperRigApi,
    private val auth: AuthRepository,
) : CallRepository {
    override suspend fun fetchAudio(callId: Long): ByteArray? {
        val token = auth.currentToken() ?: return null
        return runCatching { api.fetchCallAudio(auth.currentServerUrl(), token, callId) }.getOrNull()
    }

    override suspend fun ack(callId: Long, action: String): Boolean {
        if (callId <= 0) return false
        val token = auth.currentToken() ?: return false
        return runCatching {
            api.ackCall(auth.currentServerUrl(), token, callId, action)
            true
        }.getOrDefault(false)
    }
}
