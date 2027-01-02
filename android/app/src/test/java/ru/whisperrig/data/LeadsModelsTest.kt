package ru.whisperrig.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LeadsModelsTest {
    @Test
    fun `parses lead list detail board and delete dtos with snake case fields`() {
        val list = WhisperRigJson.decodeFromString(
            LeadListDto.serializer(),
            """
            {
              "items": [{
                "id": "lead-1",
                "short_id": "L-7",
                "created_at": "2027-01-02T07:32:00Z",
                "updated_at": "2027-01-02T08:00:00Z",
                "status": "in_progress",
                "revision": 4,
                "name": "Анна",
                "messenger": "telegram",
                "contact": "@anna",
                "business_area": "Сайт",
                "request_text": "Нужен лендинг",
                "source_url": "https://studio.example/",
                "utm_source": "yandex",
                "utm_medium": "cpc",
                "utm_campaign": "crm",
                "utm_content": "banner",
                "utm_term": "сайт",
                "consent_at": "2027-01-02T07:30:00Z",
                "consent_version": "v1",
                "anonymized_at": null,
                "anonymized": false,
                "notes_count": 2,
                "telegram": {"linked": true, "sync_failed": true}
              }],
              "next_cursor": "cursor-2",
              "counts": {"new": 1, "in_progress": 2}
            }
            """.trimIndent(),
        )
        val lead = list.items.single()
        assertEquals("lead-1", lead.id)
        assertEquals("L-7", lead.shortId)
        assertEquals("in_progress", lead.status)
        assertEquals(4L, lead.revision)
        assertEquals("https://studio.example/", lead.sourceUrl)
        assertEquals("yandex", lead.utmSource)
        assertEquals("сайт", lead.utmTerm)
        assertEquals("v1", lead.consentVersion)
        assertEquals(2, lead.notesCount)
        assertTrue(lead.telegram.linked)
        assertTrue(lead.telegram.syncFailed)
        assertEquals("cursor-2", list.nextCursor)
        assertEquals(2, list.counts["in_progress"])

        val detail = WhisperRigJson.decodeFromString(
            LeadDetailDto.serializer(),
            """
            {
              "lead": {"id": "lead-1", "short_id": "L-7", "status": "new", "revision": 1, "name": "Анна"},
              "notes": [{
                "id": "note-1", "lead_id": "lead-1",
                "created_at": "2027-01-02T07:32:00Z", "updated_at": "2027-01-02T07:33:00Z",
                "author": "telegram", "source": "telegram", "text": "Привет",
                "edited_at": "2027-01-02T08:05:00Z", "revision": 2,
                "timestamp_label": "02.01.2027 14:32"
              }],
              "history": [{
                "id": 9, "at": "2027-01-02T07:32:00Z", "actor": "kate", "source": "web",
                "kind": "lead_updated", "note_id": null,
                "changed_fields": ["status", "name"], "old_status": "new", "new_status": "done"
              }],
              "telegram_synced": false,
              "telegram_error": "Telegram недоступен",
              "deleted_note_id": "note-1",
              "changed_fields": ["status"]
            }
            """.trimIndent(),
        )
        assertEquals("lead-1", detail.lead.id)
        assertEquals("02.01.2027 14:32", detail.notes.single().timestampLabel)
        assertEquals(listOf("status", "name"), detail.history.single().changedFields)
        assertEquals("Telegram недоступен", detail.telegramError)
        assertEquals(false, detail.telegramSynced)
        assertEquals("note-1", detail.deletedNoteId)
        assertEquals(listOf("status"), detail.changedFields)

        val board = WhisperRigJson.decodeFromString(
            LeadBoardDto.serializer(),
            """{"columns":{"new":{"items":[],"next_cursor":"n1"}},"counts":{"new":0}}""",
        )
        assertEquals("n1", board.columns["new"]?.nextCursor)
        assertEquals(emptyList<LeadDto>(), board.columns["new"]?.items)

        val deleted = WhisperRigJson.decodeFromString(
            LeadDeleteDto.serializer(),
            """{"deleted":true,"id":"lead-1","telegram_synced":false,"telegram_error":"нет связи"}""",
        )
        assertTrue(deleted.deleted)
        assertEquals(false, deleted.telegramSynced)
        assertEquals("нет связи", deleted.telegramError)
    }

    @Test
    fun `parses me features with default false`() {
        val withLead = WhisperRigJson.decodeFromString(
            MeResponse.serializer(),
            """{"user":{"id":1,"username":"kate"},"device":{},"features":{"leads":true}}""",
        )
        assertTrue(withLead.features.leads)

        val legacy = WhisperRigJson.decodeFromString(
            MeResponse.serializer(),
            """{"user":{"id":1,"username":"kate"}}""",
        )
        assertEquals(false, legacy.features.leads)
    }

    @Test
    fun `formats dates and times in novosibirsk zone`() {
        assertEquals("2 янв, 14:32", formatLeadDate("2027-01-02T07:32:00Z"))
        assertEquals("2 янв, 07:32", formatLeadDate("2027-01-02T07:32:00+07:00"))
        assertEquals("15:02", formatLeadTime("2027-01-02T08:02:00Z"))
        assertEquals("02.01.2027 14:32", formatLeadFullDate("2027-01-02T07:32:00Z"))
        assertEquals("—", formatLeadDate(""))
        assertEquals("—", formatLeadDate("not-a-date"))
        assertEquals("—", formatLeadTime(null))
        assertEquals("—", formatLeadFullDate("oops"))
    }

    @Test
    fun `declines note and lead counts`() {
        assertEquals("1 заметка", pluralNotes(1))
        assertEquals("2 заметки", pluralNotes(2))
        assertEquals("5 заметок", pluralNotes(5))
        assertEquals("11 заметок", pluralNotes(11))
        assertEquals("21 заметка", pluralNotes(21))
        assertEquals("22 заметки", pluralNotes(22))
        assertEquals("1 заявка", pluralLeads(1))
        assertEquals("2 заявки", pluralLeads(2))
        assertEquals("5 заявок", pluralLeads(5))
        assertEquals("12 заявок", pluralLeads(12))
    }

    @Test
    fun `formats note meta history and labels`() {
        assertEquals("Новые", leadStatusLabel("new"))
        assertEquals("Обратная связь", leadStatusLabel("contacted"))
        assertEquals("В работе", leadStatusLabel("in_progress"))
        assertEquals("В поддержке", leadStatusLabel("support"))
        assertEquals("Выполнено", leadStatusLabel("done"))
        assertEquals("Закрыта", leadStatusLabel("closed"))
        assertEquals("ВКонтакте", leadMessengerLabel("vk"))
        assertEquals("WhatsApp", leadMessengerLabel("whatsapp"))
        assertEquals("Имя", leadFieldLabel("name"))
        assertEquals("веб", leadSourceLabel("web"))
        assertEquals("Telegram", leadAuthorLabel("telegram"))
        assertEquals("импорт", leadAuthorLabel("legacy"))

        val note = sampleLeadNote(
            author = "kate",
            timestampLabel = "02.01.2027 14:32",
            editedAt = "2027-01-02T08:05:00Z",
        )
        assertEquals("[02.01.2027 14:32] · веб · изм. 15:05", leadNoteMeta(note))
        assertEquals(
            "[02.01.2027 14:32] · Telegram",
            leadNoteMeta(note.copy(author = "telegram", editedAt = null)),
        )

        assertEquals("Заявка создана", leadHistoryText(sampleLeadEvent(kind = "lead_created")))
        assertEquals("Заметка добавлена", leadHistoryText(sampleLeadEvent(kind = "note_added")))
        assertEquals("Заметка изменена", leadHistoryText(sampleLeadEvent(kind = "note_edited")))
        assertEquals("Заметка удалена", leadHistoryText(sampleLeadEvent(kind = "note_deleted")))
        assertEquals(
            "Статус: Новые → Выполнено",
            leadHistoryText(
                sampleLeadEvent(kind = "lead_updated", oldStatus = "new", newStatus = "done", changedFields = listOf("status")),
            ),
        )
        assertEquals(
            "Изменены поля: Имя, Контакт",
            leadHistoryText(
                sampleLeadEvent(
                    kind = "lead_updated",
                    changedFields = listOf("name", "contact"),
                ),
            ),
        )
        assertEquals(
            "Статус: Новые → В работе · Изменены поля: Имя",
            leadHistoryText(
                sampleLeadEvent(
                    kind = "lead_updated",
                    oldStatus = "new",
                    newStatus = "in_progress",
                    changedFields = listOf("status", "name"),
                ),
            ),
        )
        assertEquals(
            "Заявка изменена",
            leadHistoryText(sampleLeadEvent(kind = "lead_updated")),
        )
        assertEquals(
            "кастом",
            leadHistoryText(sampleLeadEvent(kind = "кастом")),
        )
    }

    @Test
    fun `validates search query and builds params`() {
        assertEquals(null, leadSearchHint(""))
        assertEquals(null, leadSearchHint("  "))
        assertEquals("Введите минимум 3 символа", leadSearchHint(" a "))
        assertEquals(null, leadSearchHint(" abc "))
        assertEquals("abc def", normalizeLeadSearch("  abc   def  "))

        val params = LeadQuery(
            status = "new",
            from = "2027-01-01T00:00:00Z",
            q = "  ан  ",
            match = "prefix",
            limit = 20,
            cursor = "c1",
        ).toParams()
        assertEquals("new", params["status"])
        assertEquals("ан", params["q"])
        assertEquals("prefix", params["match"])
        assertEquals(20, params["limit"])
        assertEquals("c1", params["cursor"])
        assertEquals(null, params["to"])

        val noQuery = LeadQuery(q = " ", match = "contains", limit = 20).toParams()
        assertEquals(mapOf<String, Any>("limit" to 20), noQuery)

        val board = LeadBoardQuery(from = "f", q = "abc", match = "contains").toParams()
        assertEquals(mapOf<String, Any>("from" to "f", "q" to "abc", "match" to "contains"), board)
    }

    @Test
    fun `builds update body and parses conflict payload`() {
        val body = leadUpdateBody(3L, mapOf("name" to "Анна", "status" to "done"))
        assertEquals("3", body["revision"]?.toString())
        assertEquals("\"Анна\"", body["name"]?.toString())
        assertEquals("\"done\"", body["status"]?.toString())

        val detail = sampleLeadDetail(lead = sampleLead(name = "Свежая"))
        val parsed = parseLeadDetailPayload(leadDetailJson(detail))
        assertEquals("Свежая", parsed?.lead?.name)
        assertNull(parseLeadDetailPayload(null))
        assertNull(parseLeadDetailPayload(""))
        assertNull(parseLeadDetailPayload("not json"))

        val lead = sampleLead(notesCount = 2)
        assertEquals("2 заметки", pluralNotes(lead.notesCount))
        assertEquals("yandex / cpc / crm", leadUtmLine(lead))
        assertEquals("—", leadUtmLine(lead.copy(utmSource = " ", utmMedium = "", utmCampaign = "")))
        assertEquals("Нужен…", clipLeadText("Нужен сайт", 6))
        assertEquals("Нужен сайт", clipLeadText("  Нужен сайт  ", 20))
        assertEquals(3, leadTotalCount(mapOf("new" to 1, "done" to 2)))
        assertEquals(1, leadActiveCount(mapOf("new" to 1, "done" to 2)))
    }
}
