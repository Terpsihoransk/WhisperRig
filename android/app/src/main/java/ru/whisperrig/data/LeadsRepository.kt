package ru.whisperrig.data

data class LeadListRequest(
    val status: String? = null,
    val from: String? = null,
    val to: String? = null,
    val q: String? = null,
    val match: String = "contains",
    val limit: Int = 20,
    val cursor: String? = null,
)

interface LeadsRepository {
    suspend fun fetchList(request: LeadListRequest): LeadListDto
    suspend fun fetchBoard(from: String? = null, to: String? = null, q: String? = null, match: String = "contains"): LeadBoardDto
    suspend fun fetchDetail(leadId: String): LeadDetailDto
    suspend fun updateLead(leadId: String, revision: Long, changes: Map<String, String>): LeadDetailDto
    suspend fun addNote(leadId: String, text: String): LeadDetailDto
    suspend fun updateNote(leadId: String, noteId: String, revision: Long, text: String): LeadDetailDto
    suspend fun deleteNote(leadId: String, noteId: String, revision: Long): LeadDetailDto
    suspend fun deleteLead(leadId: String): LeadDeleteDto
    suspend fun syncTelegram(leadId: String): LeadDetailDto
}

class DefaultLeadsRepository(
    private val api: WhisperRigApi,
    private val auth: AuthRepository,
) : LeadsRepository {
    override suspend fun fetchList(request: LeadListRequest): LeadListDto = auth.authorized { url, token ->
        val query = LeadQuery(
            status = request.status?.takeIf { it.isNotBlank() },
            from = request.from?.takeIf { it.isNotBlank() },
            to = request.to?.takeIf { it.isNotBlank() },
            q = request.q?.trim()?.takeIf { it.isNotEmpty() },
            match = request.match.takeIf { request.q?.isNotBlank() == true },
            limit = request.limit,
            cursor = request.cursor?.takeIf { it.isNotBlank() },
        )
        api.fetchLeads(url, token, query)
    }

    override suspend fun fetchBoard(
        from: String?,
        to: String?,
        q: String?,
        match: String,
    ): LeadBoardDto = auth.authorized { url, token ->
        val query = LeadBoardQuery(
            from = from?.takeIf { it.isNotBlank() },
            to = to?.takeIf { it.isNotBlank() },
            q = q?.trim()?.takeIf { it.isNotEmpty() },
            match = match.takeIf { q?.isNotBlank() == true },
        )
        api.fetchLeadsBoard(url, token, query)
    }

    override suspend fun fetchDetail(leadId: String): LeadDetailDto = auth.authorized { url, token ->
        api.fetchLead(url, token, leadId)
    }

    override suspend fun updateLead(
        leadId: String,
        revision: Long,
        changes: Map<String, String>,
    ): LeadDetailDto = auth.authorized { url, token ->
        api.updateLead(url, token, leadId, leadUpdateBody(revision, changes))
    }

    override suspend fun addNote(leadId: String, text: String): LeadDetailDto = auth.authorized { url, token ->
        api.addLeadNote(url, token, leadId, LeadNoteCreateBody(text))
    }

    override suspend fun updateNote(
        leadId: String,
        noteId: String,
        revision: Long,
        text: String,
    ): LeadDetailDto = auth.authorized { url, token ->
        api.updateLeadNote(url, token, leadId, noteId, LeadNoteUpdateBody(revision, text))
    }

    override suspend fun deleteNote(
        leadId: String,
        noteId: String,
        revision: Long,
    ): LeadDetailDto = auth.authorized { url, token ->
        api.deleteLeadNote(url, token, leadId, noteId, revision)
    }

    override suspend fun deleteLead(leadId: String): LeadDeleteDto = auth.authorized { url, token ->
        api.deleteLead(url, token, leadId)
    }

    override suspend fun syncTelegram(leadId: String): LeadDetailDto = auth.authorized { url, token ->
        api.syncLeadTelegram(url, token, leadId)
    }
}
