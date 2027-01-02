package ru.whisperrig.notifications

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import ru.whisperrig.data.CallRepository
import ru.whisperrig.data.CallStateFrame
import ru.whisperrig.data.CallPlaybackPolicy
import ru.whisperrig.data.IncomingCall

/** Входящий вызов: громкое уведомление с действиями и цикл рингера до ответа/отклонения/TTL. */
class CallController(
    context: Context,
    private val repository: CallRepository,
) {
    private val appContext = context.applicationContext
    private val notifier = WhisperNotifier(appContext)
    private val ringer = CallRinger(appContext)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private var currentCallId: Long? = null

    fun onCall(call: IncomingCall): Boolean {
        if (!CallPlaybackPolicy.shouldRing(call, System.currentTimeMillis())) {
            val wasCurrent = synchronized(lock) {
                if (currentCallId == call.callId) {
                    currentCallId = null
                    true
                } else {
                    false
                }
            }
            if (wasCurrent) ringer.stop()
            notifier.cancelCall(call.callId)
            return true
        }
        val previous = synchronized(lock) {
            val old = currentCallId
            currentCallId = call.callId
            old
        }
        if (previous != null && previous != call.callId) {
            notifier.cancelCall(previous)
        }
        notifier.showCall(call)
        ringer.start(
            call,
            scope,
            { callId -> if (call.hasAudio) repository.fetchAudio(callId) else null },
        ) { onExpired(call.callId) }
        return true
    }

    fun onCallState(frame: CallStateFrame) {
        if (!CallPlaybackPolicy.endsCall(frame.state)) return
        val matches = synchronized(lock) {
            if (currentCallId == frame.callId) {
                currentCallId = null
                true
            } else {
                false
            }
        }
        if (matches) ringer.stop()
        notifier.cancelCall(frame.callId)
    }

    fun ackAndStop(callId: Long, action: String) {
        stopFor(callId)
        if (callId > 0) {
            scope.launch { repository.ack(callId, action) }
        }
    }

    fun stopAndDismiss() {
        synchronized(lock) {
            currentCallId = null
            ringer.stop()
        }
        notifier.cancelActiveCalls()
    }

    private fun onExpired(callId: Long) {
        stopFor(callId)
    }

    private fun stopFor(callId: Long) {
        val matches = synchronized(lock) {
            if (currentCallId == callId) {
                currentCallId = null
                true
            } else {
                false
            }
        }
        if (matches) ringer.stop()
        if (callId > 0) notifier.cancelCall(callId)
    }
}
