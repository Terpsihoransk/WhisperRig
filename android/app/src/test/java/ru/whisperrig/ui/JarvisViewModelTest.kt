package ru.whisperrig.ui

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import ru.whisperrig.MainDispatcherRule
import ru.whisperrig.audio.JarvisAudioPlayer
import ru.whisperrig.audio.JarvisRecorder
import ru.whisperrig.audio.JarvisRecorderError
import ru.whisperrig.audio.JarvisRecorderException
import ru.whisperrig.audio.JarvisRecording
import ru.whisperrig.data.ApiException
import ru.whisperrig.data.JarvisAlarmDto
import ru.whisperrig.data.JarvisAlarmTestResponseDto
import ru.whisperrig.data.JarvisCommandResponseDto
import ru.whisperrig.data.JarvisReminderDto
import ru.whisperrig.data.JarvisRepository
import ru.whisperrig.data.JarvisServiceInfoDto
import ru.whisperrig.data.JarvisSettingsDto
import ru.whisperrig.data.JarvisStatusPayloadDto
import ru.whisperrig.data.JarvisStatusResponseDto
import ru.whisperrig.data.JarvisVoiceAudioDto
import ru.whisperrig.data.JarvisVoiceResponseDto
import ru.whisperrig.data.NetworkException
import ru.whisperrig.data.UnauthorizedException
import java.time.OffsetDateTime
import java.util.Base64

private data class JarvisUpdateCall(
    val id: String,
    val kind: String,
    val due: Double,
    val text: String,
)

private class FakeJarvisRepository : JarvisRepository {
    var statusCalls = 0
    var statusHandler: suspend () -> JarvisStatusResponseDto = { sampleJarvisStatus() }
    var auditCalls = 0
    var auditHandler: suspend () -> List<JsonObject> = {
        listOf(JsonObject(mapOf("action" to JsonPrimitive("будильник выключен"))))
    }
    var createCalls = 0
    var lastCreate: Triple<String, Double, String>? = null
    var createHandler: suspend (String, Double, String) -> JarvisReminderDto? = { kind, due, text ->
        JarvisReminderDto(id = "r-new", kind = kind, due = due, text = text)
    }
    var updateCalls = 0
    var lastUpdate: JarvisUpdateCall? = null
    var updateHandler: suspend (String, String, Double, String) -> JarvisReminderDto? = { id, kind, due, text ->
        JarvisReminderDto(id = id, kind = kind, due = due, text = text)
    }
    var deleteCalls = 0
    var lastDelete: String? = null
    var deleteHandler: suspend (String) -> Boolean = { true }
    var alarmCalls = 0
    var lastAlarm: Boolean? = null
    var alarmHandler: suspend (Boolean) -> JarvisAlarmDto? = { enabled ->
        JarvisAlarmDto(enabled = enabled, time = "05:50")
    }
    var testAlarmCalls = 0
    var testAlarmHandler: suspend () -> JarvisAlarmTestResponseDto = {
        JarvisAlarmTestResponseDto(scheduled = true)
    }
    var openCodeCalls = 0
    var lastOpenCode: Boolean? = null
    var openCodeHandler: suspend (Boolean) -> JarvisSettingsDto = { enabled ->
        JarvisSettingsDto(opencodeEnabled = enabled)
    }
    var commandCalls = 0
    var lastCommand: String? = null
    var commandHandler: suspend (String) -> JarvisCommandResponseDto = { text ->
        JarvisCommandResponseDto(handled = true, answer = "Сейчас 01:07", person = "Катя", text = text)
    }
    var voiceCalls = 0
    var lastVoiceAudio: ByteArray? = null
    var lastVoiceSynthesize: Boolean? = null
    var voiceHandler: suspend (ByteArray, Boolean) -> JarvisVoiceResponseDto = { _, synthesize ->
        JarvisVoiceResponseDto(
            ok = true,
            user = "kate",
            person = "Катя",
            text = "который час",
            handled = true,
            answer = "Сейчас 01:07",
            audio = if (synthesize) {
                JarvisVoiceAudioDto(base64 = Base64.getEncoder().encodeToString("RIFF-audio".toByteArray()))
            } else {
                null
            },
        )
    }

    override suspend fun fetchStatus(): JarvisStatusResponseDto {
        statusCalls += 1
        return statusHandler()
    }

    override suspend fun fetchAudit(limit: Int, kind: String): List<JsonObject> {
        auditCalls += 1
        return auditHandler()
    }

    override suspend fun createReminder(kind: String, due: Double, text: String): JarvisReminderDto? {
        createCalls += 1
        lastCreate = Triple(kind, due, text)
        return createHandler(kind, due, text)
    }

    override suspend fun updateReminder(id: String, kind: String, due: Double, text: String): JarvisReminderDto? {
        updateCalls += 1
        lastUpdate = JarvisUpdateCall(id, kind, due, text)
        return updateHandler(id, kind, due, text)
    }

    override suspend fun deleteReminder(id: String): Boolean {
        deleteCalls += 1
        lastDelete = id
        return deleteHandler(id)
    }

    override suspend fun setAlarm(enabled: Boolean): JarvisAlarmDto? {
        alarmCalls += 1
        lastAlarm = enabled
        return alarmHandler(enabled)
    }

    override suspend fun testAlarm(): JarvisAlarmTestResponseDto {
        testAlarmCalls += 1
        return testAlarmHandler()
    }

    override suspend fun setOpenCode(enabled: Boolean): JarvisSettingsDto {
        openCodeCalls += 1
        lastOpenCode = enabled
        return openCodeHandler(enabled)
    }

    override suspend fun runCommand(text: String): JarvisCommandResponseDto {
        commandCalls += 1
        lastCommand = text
        return commandHandler(text)
    }

    override suspend fun sendVoice(audio: ByteArray, synthesize: Boolean): JarvisVoiceResponseDto {
        voiceCalls += 1
        lastVoiceAudio = audio
        lastVoiceSynthesize = synthesize
        return voiceHandler(audio, synthesize)
    }
}

private class FakeRecording : JarvisRecording {
    var stopCalls = 0
    var cancelCalls = 0
    var stopHandler: () -> ByteArray = { ByteArray(100) { it.toByte() } }

    override fun stop(): ByteArray {
        stopCalls += 1
        return stopHandler()
    }

    override fun cancel() {
        cancelCalls += 1
    }
}

private class FakeRecorder : JarvisRecorder {
    var startCalls = 0
    var startError: Exception? = null
    val recording = FakeRecording()

    override fun start(): JarvisRecording {
        startCalls += 1
        startError?.let { throw it }
        return recording
    }
}

private class FakeJarvisPlayer : JarvisAudioPlayer {
    var playCalls = 0
    var stopCalls = 0
    var releaseCalls = 0
    var lastAudio: ByteArray? = null
    var lastErrorCallback: (() -> Unit)? = null

    override fun play(audio: ByteArray, onError: () -> Unit) {
        playCalls += 1
        lastAudio = audio
        lastErrorCallback = onError
    }

    override fun stop() {
        stopCalls += 1
    }

    override fun release() {
        releaseCalls += 1
    }
}

private fun sampleJarvisStatus(
    alarmEnabled: Boolean = true,
    opencodeEnabled: Boolean = true,
    serviceActive: Boolean = true,
    available: Boolean = true,
    error: String? = null,
    reminders: List<JarvisReminderDto> = listOf(
        JarvisReminderDto(
            id = "r1",
            kind = "reminder",
            due = OffsetDateTime.parse("2026-12-28T10:30:00+07:00").toEpochSecond().toDouble(),
            text = "Проверить бэкап",
            person = "Катя",
        ),
    ),
): JarvisStatusResponseDto = JarvisStatusResponseDto(
    service = JarvisServiceInfoDto(
        unit = "jarvis-voice",
        label = "Джарвис",
        state = if (serviceActive) "active" else "inactive",
        active = serviceActive,
    ),
    available = available,
    jarvis = if (available) {
        JarvisStatusPayloadDto(
            alarm = JarvisAlarmDto(enabled = alarmEnabled, time = "05:50", lastFiredDate = "2026-12-25"),
            reminders = ru.whisperrig.data.JarvisRemindersDto(count = reminders.size, items = reminders),
            settings = JarvisSettingsDto(opencodeEnabled = opencodeEnabled),
        )
    } else {
        null
    },
    error = error,
    errorCode = if (error != null) "unavailable" else null,
)

@OptIn(ExperimentalCoroutinesApi::class)
class JarvisViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    private val repository = FakeJarvisRepository()
    private val server = FakeServerRepository()
    private val auth = SectionFakeAuth()
    private val recorder = FakeRecorder()
    private val player = FakeJarvisPlayer()
    private val fixedNowMillis = OffsetDateTime.parse("2026-12-27T01:07:00+07:00").toInstant().toEpochMilli()

    private fun viewModel() = JarvisViewModel(
        repository = repository,
        server = server,
        auth = auth,
        recorder = recorder,
        player = player,
        workerDispatcher = mainDispatcherRule.dispatcher,
        nowMillis = { fixedNowMillis },
    )

    @Test
    fun `start loads status and audit once`() {
        val vm = viewModel()

        vm.start()
        vm.start()

        assertNotNull(vm.state.value.status)
        assertTrue(vm.state.value.jarvisAvailable)
        assertEquals(1, repository.statusCalls)
        assertEquals(1, repository.auditCalls)
        assertEquals(1, vm.state.value.audit.size)
        assertFalse(vm.state.value.loading)
        assertFalse(vm.state.value.refreshing)
        assertNull(vm.state.value.error)
    }

    @Test
    fun `unavailable status skips audit and disables data`() {
        repository.statusHandler = {
            sampleJarvisStatus(serviceActive = true, available = false, error = "Сервис Джарвиса недоступен")
        }
        val vm = viewModel()

        vm.start()

        val state = vm.state.value
        assertFalse(state.jarvisAvailable)
        assertEquals(true, state.serviceActive)
        assertEquals("Сервис Джарвиса недоступен", state.status?.error)
        assertTrue(state.audit.isEmpty())
        assertEquals(0, repository.auditCalls)
        assertFalse(state.loading)
    }

    @Test
    fun `initial network error shows error and retry recovers`() {
        var fail = true
        repository.statusHandler = {
            if (fail) throw NetworkException("offline")
            sampleJarvisStatus()
        }
        val vm = viewModel()

        vm.start()
        assertEquals(DashboardError.Network, vm.state.value.error)
        assertNull(vm.state.value.status)
        assertFalse(vm.state.value.loading)

        fail = false
        vm.refresh()

        assertNotNull(vm.state.value.status)
        assertNull(vm.state.value.error)
        assertEquals(2, repository.statusCalls)
        assertEquals(1, repository.auditCalls)
    }

    @Test
    fun `polling refreshes status and keeps previous data on error`() {
        val vm = viewModel()
        vm.start()
        assertEquals(1, repository.statusCalls)

        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(JARVIS_POLL_INTERVAL_MS + 1)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        assertEquals(2, repository.statusCalls)

        repository.statusHandler = { throw NetworkException("offline") }
        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(JARVIS_POLL_INTERVAL_MS + 1)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()

        assertEquals(DashboardError.Network, vm.state.value.error)
        assertNotNull(vm.state.value.status)
    }

    @Test
    fun `audit error does not break status`() {
        repository.auditHandler = { throw ApiException(500, "server_error", "Сбой журнала") }
        val vm = viewModel()

        vm.start()

        assertNotNull(vm.state.value.status)
        assertEquals(DashboardError.Server("Сбой журнала"), vm.state.value.auditError)
        assertTrue(vm.state.value.audit.isEmpty())
    }

    @Test
    fun `toggle alarm sends opposite state and reloads`() {
        var alarmEnabled = true
        repository.statusHandler = { sampleJarvisStatus(alarmEnabled = alarmEnabled) }
        repository.alarmHandler = { enabled ->
            alarmEnabled = enabled
            JarvisAlarmDto(enabled = enabled, time = "05:50")
        }
        val vm = viewModel()
        vm.start()

        vm.toggleAlarm()

        assertEquals(1, repository.alarmCalls)
        assertEquals(false, repository.lastAlarm)
        assertEquals(false, vm.state.value.status?.jarvis?.alarm?.enabled)
        assertEquals(JarvisNotice.Local(JarvisNoticeKind.AlarmDisabled), vm.state.value.notice)
        assertEquals(2, repository.statusCalls)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `toggle opencode sends opposite state and reloads`() {
        var opencodeEnabled = true
        repository.statusHandler = { sampleJarvisStatus(opencodeEnabled = opencodeEnabled) }
        repository.openCodeHandler = { enabled ->
            opencodeEnabled = enabled
            JarvisSettingsDto(opencodeEnabled = enabled)
        }
        val vm = viewModel()
        vm.start()

        vm.toggleOpenCode()

        assertEquals(1, repository.openCodeCalls)
        assertEquals(false, repository.lastOpenCode)
        assertEquals(false, vm.state.value.status?.jarvis?.settings?.opencodeEnabled)
        assertEquals(JarvisNotice.Local(JarvisNoticeKind.OpenCodeDisabled), vm.state.value.notice)
    }

    @Test
    fun `alarm test reports already scheduled`() {
        repository.testAlarmHandler = { JarvisAlarmTestResponseDto(scheduled = false, alreadyScheduled = true) }
        val vm = viewModel()
        vm.start()

        vm.testAlarm()

        assertEquals(1, repository.testAlarmCalls)
        assertEquals(JarvisNotice.Local(JarvisNoticeKind.AlarmTestAlreadyScheduled), vm.state.value.notice)
    }

    @Test
    fun `toggle action error is reported without clearing data`() {
        repository.alarmHandler = { throw ApiException(503, "jarvis_unavailable", "Сервис Джарвиса недоступен") }
        val vm = viewModel()
        vm.start()

        vm.toggleAlarm()

        assertEquals(DashboardError.Server("Сервис Джарвиса недоступен"), vm.state.value.actionError)
        assertNotNull(vm.state.value.status)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `reminder create validates fields and submits due in UTC+7`() {
        val vm = viewModel()
        vm.start()

        vm.openCreateReminder()
        val form = vm.state.value.reminderForm
        assertNotNull(form)
        assertEquals(JarvisReminderMode.Create, form?.mode)
        assertEquals("27.12.2026 02:07", form?.dueInput)

        vm.submitReminder()
        assertEquals(JarvisReminderFormError.TextRequired, vm.state.value.reminderFormLocalError)
        assertEquals(0, repository.createCalls)

        vm.updateReminderText("Проверить бэкап")
        vm.updateReminderDue("31.02.2026 10:00")
        vm.submitReminder()
        assertEquals(JarvisReminderFormError.DueInvalid, vm.state.value.reminderFormLocalError)
        assertEquals(0, repository.createCalls)

        vm.updateReminderDue("28.12.2026 10:30")
        vm.submitReminder()

        assertEquals(1, repository.createCalls)
        assertEquals(
            Triple(
                "reminder",
                OffsetDateTime.parse("2026-12-28T10:30:00+07:00").toEpochSecond().toDouble(),
                "Проверить бэкап",
            ),
            repository.lastCreate,
        )
        assertNull(vm.state.value.reminderForm)
        assertEquals(JarvisNotice.Local(JarvisNoticeKind.ReminderCreated), vm.state.value.notice)
        assertEquals(2, repository.statusCalls)
    }

    @Test
    fun `reminder create error keeps form and input`() {
        repository.createHandler = { _, _, _ ->
            throw ApiException(422, "jarvis_bad_request", "Некорректное напоминание")
        }
        val vm = viewModel()
        vm.start()
        vm.openCreateReminder()
        vm.updateReminderText("Текст")
        vm.updateReminderDue("28.12.2026 10:30")

        vm.submitReminder()

        assertEquals(DashboardError.Server("Некорректное напоминание"), vm.state.value.reminderFormError)
        assertEquals("Текст", vm.state.value.reminderForm?.text)
        assertEquals("28.12.2026 10:30", vm.state.value.reminderForm?.dueInput)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `reminder edit prefills and updates`() {
        val vm = viewModel()
        vm.start()
        val item = vm.state.value.status?.jarvis?.reminders?.items?.single()!!

        vm.openEditReminder(item)
        assertEquals(JarvisReminderMode.Edit, vm.state.value.reminderForm?.mode)
        assertEquals("28.12.2026 10:30", vm.state.value.reminderForm?.dueInput)
        assertEquals("Проверить бэкап", vm.state.value.reminderForm?.text)

        vm.updateReminderKind("timer")
        vm.updateReminderText("Проверить ещё раз")
        vm.submitReminder()

        assertEquals(1, repository.updateCalls)
        assertEquals(
            JarvisUpdateCall(
                id = "r1",
                kind = "timer",
                due = OffsetDateTime.parse("2026-12-28T10:30:00+07:00").toEpochSecond().toDouble(),
                text = "Проверить ещё раз",
            ),
            repository.lastUpdate,
        )
        assertNull(vm.state.value.reminderForm)
        assertEquals(JarvisNotice.Local(JarvisNoticeKind.ReminderUpdated), vm.state.value.notice)
    }

    @Test
    fun `reminder delete confirms and reports result`() {
        repository.deleteHandler = { false }
        val vm = viewModel()
        vm.start()
        val item = vm.state.value.status?.jarvis?.reminders?.items?.single()!!

        vm.requestDeleteReminder(item)
        assertEquals("r1", vm.state.value.deleteTarget?.id)
        vm.confirmDeleteReminder()

        assertEquals(1, repository.deleteCalls)
        assertEquals("r1", repository.lastDelete)
        assertNull(vm.state.value.deleteTarget)
        assertEquals(JarvisNotice.Local(JarvisNoticeKind.ReminderAlreadyDeleted), vm.state.value.notice)
        assertFalse(vm.state.value.busy)
    }

    @Test
    fun `service action requests confirmation and confirms with jarvis unit`() {
        val vm = viewModel()
        vm.start()

        vm.openServiceAction("service.restart", "Перезапустить", "Описание")
        assertNotNull(vm.state.value.dialog)
        vm.requestServiceConfirmation()

        assertEquals(1, server.requestCalls)
        assertEquals(Triple("service.restart", "jarvis-voice", null), server.lastRequest)
        assertNotNull(vm.state.value.pending)
        assertNull(vm.state.value.dialog)

        vm.confirmServiceAction()

        assertEquals(1, server.confirmCalls)
        assertEquals("conf-1" to null, server.lastConfirm)
        assertNull(vm.state.value.pending)
        assertEquals(JarvisNotice.Server(true, "Готово"), vm.state.value.notice)
        assertEquals(2, repository.statusCalls)
    }

    @Test
    fun `command submits and clears input on success`() {
        val vm = viewModel()
        vm.start()
        vm.updateCommandInput("который час")

        vm.submitCommand()

        assertEquals(1, repository.commandCalls)
        assertEquals("который час", repository.lastCommand)
        assertEquals("Сейчас 01:07", vm.state.value.commandResult?.answer)
        assertEquals("", vm.state.value.commandInput)
        assertFalse(vm.state.value.commandSending)
        assertNull(vm.state.value.commandError)
    }

    @Test
    fun `command error keeps input`() {
        repository.commandHandler = { throw NetworkException("offline") }
        val vm = viewModel()
        vm.start()
        vm.updateCommandInput("который час")

        vm.submitCommand()

        assertEquals(DashboardError.Network, vm.state.value.commandError)
        assertEquals("который час", vm.state.value.commandInput)
        assertNull(vm.state.value.commandResult)
        assertFalse(vm.state.value.commandSending)
    }

    @Test
    fun `voice records stops uploads wav and plays answer`() {
        val vm = viewModel()
        vm.start()

        vm.startVoice()
        assertEquals(JarvisVoiceState.Recording, vm.state.value.voiceState)
        assertEquals(1, recorder.startCalls)

        vm.stopVoice()

        assertEquals(JarvisVoiceState.Idle, vm.state.value.voiceState)
        assertEquals(1, recorder.recording.stopCalls)
        assertEquals(1, repository.voiceCalls)
        assertTrue((repository.lastVoiceAudio?.size ?: 0) > 44)
        assertEquals(true, repository.lastVoiceSynthesize)
        assertEquals("который час", vm.state.value.voiceResult?.text)
        assertNull(vm.state.value.voiceError)
        assertNull(vm.state.value.voiceNetworkError)
        assertEquals(1, player.playCalls)
        assertArrayEquals("RIFF-audio".toByteArray(), player.lastAudio)
        assertTrue(player.stopCalls >= 1)
    }

    @Test
    fun `voice without synthesize skips playback`() {
        val vm = viewModel()
        vm.start()
        vm.setSynthesize(false)

        vm.startVoice()
        vm.stopVoice()

        assertEquals(false, repository.lastVoiceSynthesize)
        assertEquals(0, player.playCalls)
        assertNotNull(vm.state.value.voiceResult)
    }

    @Test
    fun `voice auto stops after fifteen seconds`() {
        val vm = viewModel()
        vm.start()
        vm.startVoice()

        mainDispatcherRule.dispatcher.scheduler.advanceTimeBy(15_001)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()

        assertEquals(1, recorder.recording.stopCalls)
        assertEquals(JarvisVoiceState.Idle, vm.state.value.voiceState)
        assertEquals(1, repository.voiceCalls)
    }

    @Test
    fun `cancel voice stops recording without upload`() {
        val vm = viewModel()
        vm.start()
        vm.startVoice()
        assertEquals(JarvisVoiceState.Recording, vm.state.value.voiceState)

        vm.cancelVoice()

        assertEquals(JarvisVoiceState.Idle, vm.state.value.voiceState)
        assertEquals(1, recorder.recording.cancelCalls)
        assertEquals(0, repository.voiceCalls)
        assertEquals(0, recorder.recording.stopCalls)
    }

    @Test
    fun `cancel voice during processing aborts request and playback`() {
        val gate = CompletableDeferred<Unit>()
        repository.voiceHandler = { _, _ ->
            gate.await()
            JarvisVoiceResponseDto(
                ok = true,
                person = "Катя",
                text = "который час",
                handled = true,
                answer = "Сейчас 01:07",
                audio = JarvisVoiceAudioDto(
                    base64 = Base64.getEncoder().encodeToString("RIFF-audio".toByteArray()),
                ),
            )
        }
        val vm = viewModel()
        vm.start()
        vm.startVoice()
        vm.stopVoice()
        assertEquals(JarvisVoiceState.Processing, vm.state.value.voiceState)
        assertEquals(1, repository.voiceCalls)

        vm.cancelVoice()

        assertEquals(JarvisVoiceState.Idle, vm.state.value.voiceState)
        gate.complete(Unit)
        mainDispatcherRule.dispatcher.scheduler.runCurrent()
        assertNull(vm.state.value.voiceResult)
        assertNull(vm.state.value.voiceNetworkError)
        assertEquals(0, player.playCalls)
    }

    @Test
    fun `voice recorder errors are reported without uploading`() {
        recorder.startError = JarvisRecorderException(JarvisRecorderError.PermissionDenied)
        val vm = viewModel()
        vm.start()

        vm.startVoice()

        assertEquals(JarvisVoiceError.PermissionDenied, vm.state.value.voiceError)
        assertEquals(JarvisVoiceState.Idle, vm.state.value.voiceState)
        assertEquals(0, repository.voiceCalls)

        recorder.startError = null
        recorder.recording.stopHandler = { ByteArray(44) }
        vm.startVoice()
        vm.stopVoice()

        assertEquals(JarvisVoiceError.EmptyRecording, vm.state.value.voiceError)
        assertEquals(0, repository.voiceCalls)
    }

    @Test
    fun `voice upload error shows network error and returns to idle`() {
        repository.voiceHandler = { _, _ -> throw NetworkException("offline") }
        val vm = viewModel()
        vm.start()

        vm.startVoice()
        vm.stopVoice()

        assertEquals(DashboardError.Network, vm.state.value.voiceNetworkError)
        assertNull(vm.state.value.voiceResult)
        assertEquals(JarvisVoiceState.Idle, vm.state.value.voiceState)
    }

    @Test
    fun `voice permission denial and playback failure are reported`() {
        val vm = viewModel()
        vm.start()
        vm.reportVoicePermissionDenied()
        assertEquals(JarvisVoiceError.PermissionDenied, vm.state.value.voiceError)

        vm.startVoice()
        vm.stopVoice()
        assertNull(vm.state.value.voiceError)
        val onError = player.lastErrorCallback
        assertNotNull(onError)
        onError?.invoke()
        assertEquals(JarvisVoiceError.PlaybackFailed, vm.state.value.voiceError)

        repository.voiceHandler = { _, _ ->
            JarvisVoiceResponseDto(ok = true, audio = JarvisVoiceAudioDto(base64 = "%%%"))
        }
        player.lastErrorCallback = null
        val playsBefore = player.playCalls
        vm.startVoice()
        vm.stopVoice()
        assertEquals(JarvisVoiceError.PlaybackFailed, vm.state.value.voiceError)
        assertEquals(playsBefore, player.playCalls)
    }

    @Test
    fun `unauthorized ends session on start and voice`() {
        repository.statusHandler = { throw UnauthorizedException() }
        val vm = viewModel()

        vm.start()

        assertTrue(vm.state.value.sessionEnded)
        assertEquals(1, auth.clearCalls)
        assertNull(auth.token)

        auth.token = "tok-2"
        val vm2 = viewModel()
        repository.statusHandler = { sampleJarvisStatus() }
        vm2.start()
        repository.voiceHandler = { _, _ -> throw UnauthorizedException() }
        vm2.startVoice()
        vm2.stopVoice()

        assertTrue(vm2.state.value.sessionEnded)
        assertEquals(JarvisVoiceState.Idle, vm2.state.value.voiceState)
    }
}
