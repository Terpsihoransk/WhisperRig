package ru.whisperrig.data

internal const val SAMPLE_LEAD_ID = "11111111-1111-1111-1111-111111111111"
internal const val SAMPLE_NOTE_ID = "22222222-2222-2222-2222-222222222222"

internal fun sampleLead(
    id: String = SAMPLE_LEAD_ID,
    shortId: String = "L-1",
    status: String = "new",
    revision: Long = 1,
    name: String = "Анна",
    messenger: String = "telegram",
    contact: String = "@anna",
    businessArea: String = "Сайт",
    requestText: String = "Нужен сайт",
    sourceUrl: String = "https://studio.example/",
    consentAt: String? = "2027-01-02T07:30:00Z",
    consentVersion: String? = "v1",
    anonymizedAt: String? = null,
    anonymized: Boolean = false,
    notesCount: Int = 0,
    linked: Boolean = true,
    syncFailed: Boolean = false,
    createdAt: String = "2027-01-02T07:32:00Z",
    updatedAt: String = "2027-01-02T07:32:00Z",
): LeadDto = LeadDto(
    id = id,
    shortId = shortId,
    createdAt = createdAt,
    updatedAt = updatedAt,
    status = status,
    revision = revision,
    name = name,
    messenger = messenger,
    contact = contact,
    businessArea = businessArea,
    requestText = requestText,
    sourceUrl = sourceUrl,
    utmSource = "yandex",
    utmMedium = "cpc",
    utmCampaign = "crm",
    consentAt = consentAt,
    consentVersion = consentVersion,
    anonymizedAt = anonymizedAt,
    anonymized = anonymized,
    notesCount = notesCount,
    telegram = LeadTelegramDto(linked = linked, syncFailed = syncFailed),
)

internal fun sampleLeadNote(
    id: String = SAMPLE_NOTE_ID,
    leadId: String = SAMPLE_LEAD_ID,
    author: String = "kate",
    source: String = "web",
    text: String = "Позвонить вечером",
    editedAt: String? = null,
    revision: Long = 1,
    timestampLabel: String = "02.01.2027 14:32",
): LeadNoteDto = LeadNoteDto(
    id = id,
    leadId = leadId,
    createdAt = "2027-01-02T07:32:00Z",
    updatedAt = "2027-01-02T07:32:00Z",
    author = author,
    source = source,
    text = text,
    editedAt = editedAt,
    revision = revision,
    timestampLabel = timestampLabel,
)

internal fun sampleLeadEvent(
    id: Long = 1,
    kind: String = "lead_created",
    actor: String = "kate",
    source: String = "web",
    at: String = "2027-01-02T07:32:00Z",
    noteId: String? = null,
    changedFields: List<String> = emptyList(),
    oldStatus: String? = null,
    newStatus: String? = null,
): LeadEventDto = LeadEventDto(
    id = id,
    at = at,
    actor = actor,
    source = source,
    kind = kind,
    noteId = noteId,
    changedFields = changedFields,
    oldStatus = oldStatus,
    newStatus = newStatus,
)

internal fun sampleLeadDetail(
    lead: LeadDto = sampleLead(),
    notes: List<LeadNoteDto> = listOf(sampleLeadNote(leadId = lead.id)),
    history: List<LeadEventDto> = listOf(sampleLeadEvent()),
    telegramSynced: Boolean = true,
    telegramError: String? = null,
    note: LeadNoteDto? = null,
    deletedNoteId: String? = null,
    changedFields: List<String> = emptyList(),
): LeadDetailDto = LeadDetailDto(
    lead = lead,
    notes = notes,
    history = history,
    telegramSynced = telegramSynced,
    telegramError = telegramError,
    note = note,
    deletedNoteId = deletedNoteId,
    changedFields = changedFields,
)

internal fun sampleLeadList(
    items: List<LeadDto> = listOf(sampleLead(id = "lead-1")),
    nextCursor: String? = null,
    counts: Map<String, Int> = mapOf("new" to items.size),
): LeadListDto = LeadListDto(items = items, nextCursor = nextCursor, counts = counts)

internal fun sampleLeadBoard(
    columns: Map<String, LeadBoardColumnDto> = LEAD_STATUSES.associateWith { status ->
        LeadBoardColumnDto(
            items = if (status == "new") listOf(sampleLead()) else emptyList(),
            nextCursor = null,
        )
    },
    counts: Map<String, Int> = mapOf("new" to 1),
): LeadBoardDto = LeadBoardDto(columns = columns, counts = counts)

internal fun leadDetailJson(detail: LeadDetailDto): String =
    WhisperRigJson.encodeToString(LeadDetailDto.serializer(), detail)
