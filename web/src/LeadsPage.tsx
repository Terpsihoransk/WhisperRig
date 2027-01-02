import { useEffect, useRef, useState } from 'react'
import type { DragEvent, FormEvent } from 'react'
import { ApiError, apiFetch } from './api'
import {
  EMPTY_COUNTS,
  FIELD_LABELS,
  LEAD_STATUSES,
  LEAD_STATUS_LABELS,
  LEAD_STATUS_TONES,
  MESSENGERS,
  activeCount,
  buildBoardParams,
  buildListParams,
  clipText,
  formatFullDate,
  formatLeadDate,
  formatTime,
  historyActor,
  historyText,
  mergeLeadItems,
  messengerLabel,
  noteMeta,
  normalizeSearch,
  notesLabel,
  pluralLeads,
  searchError,
  sourceLabel,
  toQueryString,
  totalCount,
  utmLine,
} from './leads'
import type {
  LeadBoardResponse,
  LeadDeleteResponse,
  LeadDetail,
  LeadHistoryEvent,
  LeadListResponse,
  LeadNote,
  LeadStatus,
  LeadSummary,
  PeriodDays,
  SearchMatch,
} from './leads'
import {
  ConfirmDialog,
  DangerZone,
  Drawer,
  EmptyState,
  ErrorState,
  LoadingState,
  QuietStatus,
} from './ui'

type ViewMode = 'kanban' | 'list'
type Notice = { tone: 'ok' | 'warn' | 'error'; text: string }
type LeadDraft = {
  name: string
  messenger: string
  contact: string
  business_area: string
  request_text: string
  status: LeadStatus
}

const VIEW_STORAGE_KEY = 'whisperrig.leads.view'

function initialView(): ViewMode {
  try {
    const stored = window.localStorage.getItem(VIEW_STORAGE_KEY)
    if (stored === 'kanban' || stored === 'list') {
      return stored
    }
  } catch {
    // localStorage может быть недоступен
  }
  return window.innerWidth >= 900 ? 'kanban' : 'list'
}

function draftFromLead(lead: LeadSummary): LeadDraft {
  return {
    name: lead.name,
    messenger: lead.messenger,
    contact: lead.contact,
    business_area: lead.business_area,
    request_text: lead.request_text,
    status: lead.status,
  }
}

function findLead(
  board: LeadBoardResponse | null,
  listItems: LeadSummary[],
  leadId: string,
): LeadSummary | null {
  for (const status of LEAD_STATUSES) {
    const found = board?.columns[status]?.items.find((item) => item.id === leadId)
    if (found) {
      return found
    }
  }
  return listItems.find((item) => item.id === leadId) ?? null
}

function StatusBadge({ status }: { status: LeadStatus }) {
  const tone = LEAD_STATUS_TONES[status]
  return <span className={`badge badge--${tone}`}>{LEAD_STATUS_LABELS[status]}</span>
}

function LeadCard({
  lead,
  onOpen,
  onStatusChange,
  onRetryTelegram,
  onDragStart,
  dragging,
}: {
  lead: LeadSummary
  onOpen: () => void
  onStatusChange: (status: LeadStatus) => void
  onRetryTelegram: () => void
  onDragStart: (event: DragEvent<HTMLElement>) => void
  dragging: boolean
}) {
  return (
    <article
      className={
        lead.anonymized
          ? 'lead-card lead-card--anonymized'
          : dragging
            ? 'lead-card lead-card--dragging'
            : 'lead-card'
      }
      draggable
      tabIndex={0}
      role="button"
      aria-label={`Заявка ${lead.name}, ${LEAD_STATUS_LABELS[lead.status]}`}
      onClick={onOpen}
      onKeyDown={(event) => {
        if (event.target !== event.currentTarget) {
          return
        }
        if (event.key === 'Enter' || event.key === ' ') {
          event.preventDefault()
          onOpen()
        }
      }}
      onDragStart={onDragStart}
    >
      <span className="lead-card__top">
        <span className="lead-card__name">{lead.name}</span>
        <span className="lead-card__id">{lead.short_id}</span>
      </span>
      <span className="lead-card__contact">
        {lead.contact} · {messengerLabel(lead.messenger)}
      </span>
      <span className="lead-card__area">{lead.business_area}</span>
      <span className="lead-card__area">{clipText(lead.request_text, 70)}</span>
      <span className="lead-card__foot">
        <span>{formatLeadDate(lead.created_at)}</span>
        <span className="lead-card__notes">{notesLabel(lead.notes_count)}</span>
      </span>
      {lead.anonymized && <span className="lead-card__anonymized">Контакт обезличен</span>}
      {lead.telegram.sync_failed && (
        <button
          type="button"
          className="lead-card__flag"
          onClick={(event) => {
            event.stopPropagation()
            onRetryTelegram()
          }}
        >
          Telegram не обновлён · повторить
        </button>
      )}
      <label
        className="lead-card__status"
        onClick={(event) => event.stopPropagation()}
        onKeyDown={(event) => event.stopPropagation()}
      >
        <span className="visually-hidden">Статус заявки {lead.name}</span>
        <select
          value={lead.status}
          aria-label={`Статус заявки ${lead.name}`}
          onChange={(event) => onStatusChange(event.target.value as LeadStatus)}
        >
          {LEAD_STATUSES.map((status) => (
            <option key={status} value={status}>
              {LEAD_STATUS_LABELS[status]}
            </option>
          ))}
        </select>
      </label>
    </article>
  )
}

function LeadDrawer({
  leadId,
  onClose,
  onChanged,
  onDeleted,
  onUnauthorized,
}: {
  leadId: string
  onClose: () => void
  onChanged: () => void
  onDeleted: (leadId: string, result: LeadDeleteResponse) => void
  onUnauthorized: () => void
}) {
  const [detail, setDetail] = useState<LeadDetail | null>(null)
  const [loading, setLoading] = useState(true)
  const [loadError, setLoadError] = useState('')
  const [reloadTick, setReloadTick] = useState(0)
  const [draft, setDraft] = useState<LeadDraft | null>(null)
  const [saving, setSaving] = useState(false)
  const [notice, setNotice] = useState<Notice | null>(null)
  const [noteDraft, setNoteDraft] = useState('')
  const [noteBusy, setNoteBusy] = useState(false)
  const [editingId, setEditingId] = useState<string | null>(null)
  const [editText, setEditText] = useState('')
  const [noteNotice, setNoteNotice] = useState<Notice | null>(null)
  const [confirmNote, setConfirmNote] = useState<LeadNote | null>(null)
  const [deleteLeadOpen, setDeleteLeadOpen] = useState(false)
  const [deleting, setDeleting] = useState(false)

  useEffect(() => {
    let cancelled = false
    async function load() {
      setLoading(true)
      setLoadError('')
      try {
        const data = await apiFetch<LeadDetail>(`/api/v1/leads/${leadId}`)
        if (!cancelled) {
          setDetail(data)
          setDraft(draftFromLead(data.lead))
        }
      } catch (err) {
        if (!cancelled) {
          if (err instanceof ApiError && err.status === 401) {
            onUnauthorized()
            return
          }
          setLoadError(err instanceof Error ? err.message : 'Не удалось загрузить заявку')
        }
      } finally {
        if (!cancelled) {
          setLoading(false)
        }
      }
    }
    void load()
    return () => {
      cancelled = true
    }
  }, [leadId, reloadTick, onUnauthorized])

  function handleError(err: unknown, fallback: string) {
    if (err instanceof ApiError && err.status === 401) {
      onUnauthorized()
      return
    }
    setNotice({ tone: 'error', text: err instanceof Error ? err.message : fallback })
  }

  function applyLeadDetail(data: LeadDetail, resetDraft: boolean) {
    setDetail(data)
    if (resetDraft) {
      setDraft(draftFromLead(data.lead))
    }
  }

  function telegramNotice(data: LeadDetail): Notice | null {
    if (data.telegram_synced === false) {
      return {
        tone: 'warn',
        text:
          data.telegram_error ||
          'Сохранено, но карточка в Telegram не обновлена. Попробуйте повторить отправку.',
      }
    }
    return null
  }

  async function saveLead() {
    if (!detail || !draft) {
      return
    }
    const changes: Record<string, string | number> = {}
    const fields: Array<keyof LeadDraft> = [
      'name',
      'messenger',
      'contact',
      'business_area',
      'request_text',
      'status',
    ]
    for (const field of fields) {
      const value = draft[field].trim()
      if (!value) {
        setNotice({ tone: 'error', text: `Поле «${FIELD_LABELS[field]}» не может быть пустым` })
        return
      }
      if (value !== String(detail.lead[field] ?? '')) {
        changes[field] = value
      }
    }
    if (Object.keys(changes).length === 0) {
      setNotice({ tone: 'ok', text: 'Изменений нет' })
      return
    }
    setSaving(true)
    setNotice(null)
    try {
      const data = await apiFetch<LeadDetail>(`/api/v1/leads/${leadId}`, {
        method: 'PATCH',
        body: JSON.stringify({ revision: detail.lead.revision, ...changes }),
      })
      applyLeadDetail(data, true)
      setNotice(telegramNotice(data))
      onChanged()
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        const fresh = err.body as LeadDetail | null
        if (fresh && fresh.lead) {
          applyLeadDetail(fresh, true)
        }
        setNotice({ tone: 'warn', text: 'Заявка изменилась. Показаны свежие данные.' })
        onChanged()
      } else {
        handleError(err, 'Не удалось сохранить заявку')
      }
    } finally {
      setSaving(false)
    }
  }

  async function addNote(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const text = noteDraft.trim()
    if (!text) {
      setNoteNotice({ tone: 'error', text: 'Напишите текст заметки' })
      return
    }
    setNoteBusy(true)
    setNoteNotice(null)
    try {
      const data = await apiFetch<LeadDetail>(`/api/v1/leads/${leadId}/notes`, {
        method: 'POST',
        body: JSON.stringify({ text }),
      })
      applyLeadDetail(data, false)
      setNoteDraft('')
      setNotice(telegramNotice(data))
      onChanged()
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        onUnauthorized()
        return
      }
      setNoteNotice({ tone: 'error', text: err instanceof Error ? err.message : 'Не удалось добавить заметку' })
    } finally {
      setNoteBusy(false)
    }
  }

  async function saveNote(noteId: string) {
    const text = editText.trim()
    if (!text) {
      setNoteNotice({ tone: 'error', text: 'Текст заметки не может быть пустым' })
      return
    }
    const note = detail?.notes.find((item) => item.id === noteId)
    if (!note) {
      setNoteNotice({ tone: 'warn', text: 'Заметка изменилась. Обновите карточку.' })
      setReloadTick((value) => value + 1)
      return
    }
    setNoteBusy(true)
    setNoteNotice(null)
    try {
      const data = await apiFetch<LeadDetail>(
        `/api/v1/leads/${leadId}/notes/${noteId}`,
        {
          method: 'PATCH',
          body: JSON.stringify({ revision: note.revision, text }),
        },
      )
      applyLeadDetail(data, false)
      setEditingId(null)
      setEditText('')
      setNotice(telegramNotice(data))
      onChanged()
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        const fresh = err.body as (LeadDetail & { note?: LeadNote | null }) | null
        if (fresh && fresh.lead) {
          applyLeadDetail(fresh, false)
        }
        const freshNote = fresh?.note ?? fresh?.notes.find((item) => item.id === noteId)
        setNoteNotice({
          tone: 'warn',
          text: `Заметка изменилась. Свежий текст: «${freshNote?.text ?? ''}». Ваш текст сохранён — нажмите «Сохранить» ещё раз.`,
        })
        onChanged()
      } else if (err instanceof ApiError && err.status === 401) {
        onUnauthorized()
      } else {
        setNoteNotice({
          tone: 'error',
          text: err instanceof Error ? err.message : 'Не удалось сохранить заметку',
        })
      }
    } finally {
      setNoteBusy(false)
    }
  }

  async function deleteNote(note: LeadNote) {
    setNoteBusy(true)
    setNoteNotice(null)
    try {
      const data = await apiFetch<LeadDetail>(
        `/api/v1/leads/${leadId}/notes/${note.id}?revision=${note.revision}`,
        { method: 'DELETE' },
      )
      applyLeadDetail(data, false)
      setConfirmNote(null)
      setNotice(telegramNotice(data))
      onChanged()
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        const fresh = err.body as (LeadDetail & { note?: LeadNote | null }) | null
        if (fresh && fresh.lead) {
          applyLeadDetail(fresh, false)
        }
        const freshNote = fresh?.note ?? fresh?.notes.find((item) => item.id === note.id)
        setConfirmNote(null)
        setNoteNotice({
          tone: 'warn',
          text: `Заметка изменилась. Свежий текст: «${freshNote?.text ?? ''}». Повторите удаление при необходимости.`,
        })
        onChanged()
      } else if (err instanceof ApiError && err.status === 401) {
        onUnauthorized()
      } else {
        setNoteNotice({
          tone: 'error',
          text: err instanceof Error ? err.message : 'Не удалось удалить заметку',
        })
      }
    } finally {
      setNoteBusy(false)
    }
  }

  async function retryTelegram() {
    setNotice(null)
    try {
      const data = await apiFetch<LeadDetail>(`/api/v1/leads/${leadId}/telegram-sync`, {
        method: 'POST',
      })
      applyLeadDetail(data, false)
      setNotice(
        data.telegram_synced
          ? { tone: 'ok', text: 'Карточка в Telegram обновлена' }
          : telegramNotice(data),
      )
      onChanged()
    } catch (err) {
      handleError(err, 'Не удалось повторить отправку карточки')
    }
  }

  async function deleteLead() {
    setDeleting(true)
    try {
      const result = await apiFetch<LeadDeleteResponse>(`/api/v1/leads/${leadId}`, {
        method: 'DELETE',
      })
      onDeleted(leadId, result)
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        onUnauthorized()
        return
      }
      setNotice({ tone: 'error', text: err instanceof Error ? err.message : 'Не удалось удалить заявку' })
      setDeleteLeadOpen(false)
    } finally {
      setDeleting(false)
    }
  }

  const lead = detail?.lead
  return (
    <Drawer
      title={lead?.name ?? 'Заявка'}
      subtitle={
        lead
          ? `заявка ${lead.short_id} · ${formatLeadDate(lead.created_at)} · ${messengerLabel(lead.messenger)}`
          : 'загрузка карточки'
      }
      onClose={onClose}
    >
      {loading && !detail ? (
        <LoadingState label="Загрузка заявки…" />
      ) : loadError && !detail ? (
        <ErrorState
          title="Заявка не загружена"
          text={loadError}
          actionLabel="Повторить"
          onAction={() => setReloadTick((value) => value + 1)}
        />
      ) : detail && draft && lead ? (
        <div className="lead-drawer">
          {notice && (
            <div className={`banner banner--${notice.tone === 'error' ? 'error' : 'warn'}`} role="status">
              <span className="banner__text">{notice.text}</span>
              {notice.tone === 'ok' && (
                <button type="button" className="btn btn--ghost" onClick={() => setNotice(null)}>
                  Закрыть
                </button>
              )}
            </div>
          )}
          {detail.telegram_synced === false && (
            <div className="banner banner--warn" role="status">
              <span className="banner__text">
                {detail.telegram_error || 'Карточка в Telegram не обновлена.'}
              </span>
              <button type="button" className="btn" onClick={() => void retryTelegram()}>
                Повторить отправку карточки
              </button>
            </div>
          )}

          <div className="lead-drawer__actions">
            <label className="field">
              <span className="field__label">Статус</span>
              <select
                value={draft.status}
                onChange={(event) =>
                  setDraft({ ...draft, status: event.target.value as LeadStatus })
                }
                aria-label="Статус заявки"
              >
                {LEAD_STATUSES.map((status) => (
                  <option key={status} value={status}>
                    {LEAD_STATUS_LABELS[status]}
                  </option>
                ))}
              </select>
            </label>
            <span className="lead-drawer__hint">
              Изменения сохраняются кнопкой и дублируются в Telegram.
            </span>
            <button
              type="button"
              className="btn btn--primary"
              onClick={() => void saveLead()}
              disabled={saving}
            >
              {saving ? 'Сохраняем…' : 'Сохранить'}
            </button>
          </div>

          <div className="lead-form-grid">
            <label className="field">
              <span className="field__label">Имя</span>
              <input
                value={draft.name}
                onChange={(event) => setDraft({ ...draft, name: event.target.value })}
                maxLength={100}
              />
            </label>
            <label className="field">
              <span className="field__label">Мессенджер</span>
              <select
                value={draft.messenger}
                onChange={(event) => setDraft({ ...draft, messenger: event.target.value })}
              >
                {MESSENGERS.map((messenger) => (
                  <option key={messenger} value={messenger}>
                    {messengerLabel(messenger)}
                  </option>
                ))}
              </select>
            </label>
            <label className="field">
              <span className="field__label">
                Контакт {lead.anonymized && <span className="lead-readonly__flag">обезличен</span>}
              </span>
              <input
                value={draft.contact}
                onChange={(event) => setDraft({ ...draft, contact: event.target.value })}
                maxLength={150}
                disabled={lead.anonymized}
              />
            </label>
            <label className="field">
              <span className="field__label">Сфера или ниша</span>
              <input
                value={draft.business_area}
                onChange={(event) => setDraft({ ...draft, business_area: event.target.value })}
                maxLength={150}
              />
            </label>
            <label className="field field--full">
              <span className="field__label">Что требуется</span>
              <textarea
                value={draft.request_text}
                onChange={(event) => setDraft({ ...draft, request_text: event.target.value })}
                maxLength={2000}
              />
            </label>
          </div>

          <dl className="lead-readonly">
            <div>
              <dt>Источник</dt>
              <dd>{lead.source_url || '—'}</dd>
            </div>
            <div>
              <dt>UTM</dt>
              <dd>{utmLine(lead)}</dd>
            </div>
            <div>
              <dt>Согласие</dt>
              <dd>
                {lead.consent_at
                  ? `да · ${formatFullDate(lead.consent_at)} · версия ${lead.consent_version ?? '—'}`
                  : 'нет'}
              </dd>
            </div>
            <div>
              <dt>Telegram</dt>
              <dd>
                {lead.telegram.linked
                  ? lead.telegram.sync_failed
                    ? 'карточка не обновлена'
                    : 'карточка синхронизирована'
                  : 'карточка не привязана'}
              </dd>
            </div>
            {lead.anonymized && lead.anonymized_at && (
              <div>
                <dt>Обезличена</dt>
                <dd>{formatFullDate(lead.anonymized_at)}</dd>
              </div>
            )}
          </dl>

          <section className="lead-section" aria-labelledby="lead-notes-title">
            <div className="lead-section__head">
              <h2 id="lead-notes-title">Заметки</h2>
              <span className="lead-section__hint">{notesLabel(detail.notes.length)}</span>
            </div>
            {noteNotice && (
              <p
                className={`lead-inline-note lead-inline-note--${noteNotice.tone}`}
                role="status"
              >
                {noteNotice.text}
              </p>
            )}
            {detail.notes.length === 0 && <p className="lead-section__empty">Заметок пока нет.</p>}
            {detail.notes.map((note) => (
              <article className="lead-note" key={note.id}>
                <div className="lead-note__meta">
                  <span>{noteMeta(note)}</span>
                  {editingId !== note.id && (
                    <span className="lead-note__actions">
                      <button
                        type="button"
                        className="lead-link-btn"
                        onClick={() => {
                          setEditingId(note.id)
                          setEditText(note.text)
                          setNoteNotice(null)
                        }}
                        disabled={noteBusy}
                      >
                        Изменить
                      </button>
                      <button
                        type="button"
                        className="lead-link-btn lead-link-btn--danger"
                        onClick={() => setConfirmNote(note)}
                        disabled={noteBusy}
                      >
                        Удалить
                      </button>
                    </span>
                  )}
                </div>
                {editingId === note.id ? (
                  <div className="lead-note__edit">
                    <label className="visually-hidden" htmlFor={`note-edit-${note.id}`}>
                      Текст заметки
                    </label>
                    <textarea
                      id={`note-edit-${note.id}`}
                      value={editText}
                      onChange={(event) => setEditText(event.target.value)}
                      maxLength={2000}
                    />
                    <div className="lead-note__edit-actions">
                      <button
                        type="button"
                        className="btn btn--primary"
                        onClick={() => void saveNote(note.id)}
                        disabled={noteBusy}
                      >
                        Сохранить
                      </button>
                      <button
                        type="button"
                        className="btn"
                        onClick={() => {
                          setEditingId(null)
                          setEditText('')
                          setNoteNotice(null)
                        }}
                        disabled={noteBusy}
                      >
                        Отмена
                      </button>
                    </div>
                  </div>
                ) : (
                  <p className="lead-note__text">{note.text}</p>
                )}
              </article>
            ))}
            <form className="lead-add-note" onSubmit={addNote}>
              <label className="visually-hidden" htmlFor="lead-new-note">
                Новая заметка
              </label>
              <textarea
                id="lead-new-note"
                value={noteDraft}
                onChange={(event) => setNoteDraft(event.target.value)}
                placeholder="Добавить заметку…"
                maxLength={2000}
              />
              <div>
                <button type="submit" className="btn" disabled={noteBusy}>
                  Добавить заметку
                </button>
              </div>
            </form>
          </section>

          <section className="lead-section" aria-labelledby="lead-history-title">
            <div className="lead-section__head">
              <h2 id="lead-history-title">История</h2>
              <span className="lead-section__hint">без персональных данных</span>
            </div>
            {detail.history.length === 0 ? (
              <p className="lead-section__empty">Событий пока нет.</p>
            ) : (
              <ul className="lead-history">
                {detail.history.map((event: LeadHistoryEvent) => (
                  <li key={event.id}>
                    <time dateTime={event.at}>{formatTime(event.at)}</time>
                    <span>
                      {historyText(event)} · {historyActor(event)} · {sourceLabel(event.source)}
                    </span>
                  </li>
                ))}
              </ul>
            )}
          </section>

          <DangerZone title="Удалить заявку" hint="Полное удаление без архива">
            <div className="lead-danger">
              <p>
                Полное удаление: заявка, заметки и история удаляются без архива. В Telegram
                карточка станет «Заявка {lead.short_id} удалена».
              </p>
              <div>
                <button
                  type="button"
                  className="btn btn--danger"
                  onClick={() => setDeleteLeadOpen(true)}
                >
                  Удалить заявку
                </button>
              </div>
            </div>
          </DangerZone>

          {confirmNote && (
            <ConfirmDialog
              title="Удалить заметку?"
              text={`Заметка «${clipText(confirmNote.text, 80)}» будет удалена без возможности восстановления.`}
              confirmLabel="Удалить"
              danger
              busy={noteBusy}
              onCancel={() => setConfirmNote(null)}
              onConfirm={() => void deleteNote(confirmNote)}
            />
          )}
          {deleteLeadOpen && (
            <ConfirmDialog
              title="Удалить заявку полностью?"
              text={`Заявка «${lead.name}» (${lead.short_id}) будет удалена без архива. Заметки и история удалятся без возможности восстановления.`}
              context={
                <span>
                  {lead.contact} · {lead.business_area}
                </span>
              }
              confirmLabel="Удалить заявку"
              danger
              requireWord="УДАЛИТЬ"
              busy={deleting}
              onCancel={() => setDeleteLeadOpen(false)}
              onConfirm={() => void deleteLead()}
            />
          )}
        </div>
      ) : (
        <ErrorState
          title="Заявка не загружена"
          text="Нет данных заявки"
          actionLabel="Повторить"
          onAction={() => setReloadTick((value) => value + 1)}
        />
      )}
    </Drawer>
  )
}

export function LeadsPage({ onUnauthorized }: { onUnauthorized: () => void }) {
  const [view, setView] = useState<ViewMode>(initialView)
  const [period, setPeriod] = useState<PeriodDays>(0)
  const [match, setMatch] = useState<SearchMatch>('contains')
  const [searchDraft, setSearchDraft] = useState('')
  const [searchQuery, setSearchQuery] = useState('')
  const [searchHint, setSearchHint] = useState('')
  const [statusFilter, setStatusFilter] = useState<'' | LeadStatus>('')
  const [counts, setCounts] = useState<Record<LeadStatus, number>>(EMPTY_COUNTS)
  const [board, setBoard] = useState<LeadBoardResponse | null>(null)
  const [listItems, setListItems] = useState<LeadSummary[]>([])
  const [nextCursor, setNextCursor] = useState<string | null>(null)
  const [loading, setLoading] = useState(true)
  const [loadingMore, setLoadingMore] = useState(false)
  const [error, setError] = useState('')
  const [reloadTick, setReloadTick] = useState(0)
  const silentReloadRef = useRef(false)
  const [notice, setNotice] = useState<Notice | null>(null)
  const [selectedId, setSelectedId] = useState<string | null>(null)
  const [dragOver, setDragOver] = useState<LeadStatus | null>(null)
  const [draggingId, setDraggingId] = useState<string | null>(null)

  function refresh(silent = false) {
    silentReloadRef.current = silent
    setReloadTick((value) => value + 1)
  }

  useEffect(() => {
    let cancelled = false
    const silent = silentReloadRef.current
    silentReloadRef.current = false
    async function load() {
      if (!silent) {
        setLoading(true)
      }
      setError('')
      try {
        if (view === 'kanban') {
          const params = buildBoardParams({
            periodDays: period,
            q: searchQuery,
            match,
          })
          const data = await apiFetch<LeadBoardResponse>(
            `/api/v1/leads/board${toQueryString(params)}`,
          )
          if (!cancelled) {
            setBoard(data)
            setCounts(data.counts)
          }
        } else {
          const params = buildListParams({
            status: statusFilter || undefined,
            periodDays: period,
            q: searchQuery,
            match,
            limit: 20,
          })
          const data = await apiFetch<LeadListResponse>(`/api/v1/leads${toQueryString(params)}`)
          if (!cancelled) {
            setListItems(data.items)
            setNextCursor(data.next_cursor)
            setCounts(data.counts)
          }
        }
      } catch (err) {
        if (cancelled) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          onUnauthorized()
          return
        }
        setError(err instanceof Error ? err.message : 'Не удалось загрузить заявки')
      } finally {
        if (!cancelled && !silent) {
          setLoading(false)
        }
      }
    }
    void load()
    return () => {
      cancelled = true
    }
  }, [view, period, searchQuery, match, statusFilter, reloadTick, onUnauthorized])

  function changeView(next: ViewMode) {
    if (next === view) {
      return
    }
    setView(next)
    try {
      window.localStorage.setItem(VIEW_STORAGE_KEY, next)
    } catch {
      // ignore
    }
  }

  function submitSearch(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const validation = searchError(searchDraft)
    if (validation) {
      setSearchHint(validation)
      return
    }
    setSearchHint('')
    const query = normalizeSearch(searchDraft)
    if (query === searchQuery) {
      refresh()
    } else {
      setSearchQuery(query)
    }
  }

  function handleActionError(err: unknown, fallback: string) {
    if (err instanceof ApiError && err.status === 401) {
      onUnauthorized()
      return
    }
    setNotice({ tone: 'error', text: err instanceof Error ? err.message : fallback })
  }

  async function loadMoreColumn(status: LeadStatus) {
    const column = board?.columns[status]
    if (!column?.next_cursor) {
      return
    }
    setLoadingMore(true)
    try {
      const params = buildListParams({
        status,
        periodDays: period,
        q: searchQuery,
        match,
        limit: 20,
        cursor: column.next_cursor,
      })
      const data = await apiFetch<LeadListResponse>(`/api/v1/leads${toQueryString(params)}`)
      setBoard((prev) =>
        prev
          ? {
              ...prev,
              columns: {
                ...prev.columns,
                [status]: {
                  items: mergeLeadItems(prev.columns[status].items, data.items),
                  next_cursor: data.next_cursor,
                },
              },
            }
          : prev,
      )
      setCounts(data.counts)
    } catch (err) {
      handleActionError(err, 'Не удалось загрузить ещё')
    } finally {
      setLoadingMore(false)
    }
  }

  async function loadMoreList() {
    if (!nextCursor) {
      return
    }
    setLoadingMore(true)
    try {
      const params = buildListParams({
        status: statusFilter || undefined,
        periodDays: period,
        q: searchQuery,
        match,
        limit: 20,
        cursor: nextCursor,
      })
      const data = await apiFetch<LeadListResponse>(`/api/v1/leads${toQueryString(params)}`)
      setListItems((prev) => mergeLeadItems(prev, data.items))
      setNextCursor(data.next_cursor)
      setCounts(data.counts)
    } catch (err) {
      handleActionError(err, 'Не удалось загрузить ещё')
    } finally {
      setLoadingMore(false)
    }
  }

  async function changeStatus(leadId: string, status: LeadStatus) {
    const lead = findLead(board, listItems, leadId)
    if (!lead || lead.status === status) {
      return
    }
    try {
      const data = await apiFetch<LeadDetail>(`/api/v1/leads/${leadId}`, {
        method: 'PATCH',
        body: JSON.stringify({ revision: lead.revision, status }),
      })
      if (data.telegram_synced === false) {
        setNotice({
          tone: 'warn',
          text: 'Статус сохранён, но карточка в Telegram не обновлена. Повторите отправку из карточки заявки.',
        })
      } else {
        setNotice(null)
      }
      refresh(true)
    } catch (err) {
      if (err instanceof ApiError && err.status === 409) {
        setNotice({ tone: 'warn', text: 'Заявка изменилась. Показаны свежие данные.' })
        refresh(true)
        return
      }
      handleActionError(err, 'Не удалось сменить статус')
      refresh(true)
    }
  }

  async function retryTelegram(leadId: string) {
    try {
      const data = await apiFetch<LeadDetail>(`/api/v1/leads/${leadId}/telegram-sync`, {
        method: 'POST',
      })
      setNotice(
        data.telegram_synced
          ? { tone: 'ok', text: 'Карточка в Telegram обновлена.' }
          : {
              tone: 'warn',
              text: data.telegram_error || 'Карточка в Telegram не обновлена.',
            },
      )
      refresh(true)
    } catch (err) {
      handleActionError(err, 'Не удалось повторить отправку карточки')
    }
  }

  const total = totalCount(counts)
  const active = activeCount(counts)
  const hasFilters = Boolean(statusFilter || searchQuery || period !== 0)

  return (
    <>
      <header className="section-hero leads-hero">
        <div className="section-hero__text">
          <h1>Лиды</h1>
          <p className="section-hero__lede">
            Заявки с лендинга studio.chernyshova.tech: статусы, заметки и связь с Telegram в одном
            месте.
          </p>
          <div className="section-hero__fact leads-hero__fact">
            <span className="badge badge--accent">{pluralLeads(total)}</span>
            <span>{active} активных</span>
            <span className="leads-hero__counts">
              {LEAD_STATUSES.map((status) => (
                <QuietStatus key={status} tone={LEAD_STATUS_TONES[status]}>
                  {LEAD_STATUS_LABELS[status]}: {counts[status] ?? 0}
                </QuietStatus>
              ))}
            </span>
          </div>
        </div>
        <div className="section-hero__side">
          <div className="section-hero__actions">
            <button type="button" className="btn" onClick={() => refresh()} disabled={loading}>
              Обновить
            </button>
          </div>
        </div>
      </header>

      {notice && (
        <div className={`banner banner--${notice.tone === 'error' ? 'error' : 'warn'}`} role="status">
          <span className="banner__text">{notice.text}</span>
          <button type="button" className="btn btn--ghost" onClick={() => setNotice(null)}>
            Закрыть
          </button>
        </div>
      )}
      {error && (
        <p className="banner banner--error" role="alert">
          <span className="banner__text">{error}</span>
        </p>
      )}

      <section className="leads-toolbar" aria-label="Фильтры и вид">
        <form className="leads-toolbar__filters" onSubmit={submitSearch}>
          <label className="field leads-search" htmlFor="lead-search">
            <span className="field__label">Поиск</span>
            <input
              id="lead-search"
              type="search"
              value={searchDraft}
              placeholder="Имя, контакт, сфера — от 3 символов"
              onChange={(event) => {
                setSearchDraft(event.target.value)
                if (searchHint) {
                  setSearchHint('')
                }
              }}
            />
          </label>
          <label className="field" htmlFor="lead-mode">
            <span className="field__label">Режим</span>
            <select
              id="lead-mode"
              value={match}
              onChange={(event) => setMatch(event.target.value as SearchMatch)}
            >
              <option value="contains">содержит</option>
              <option value="prefix">начинается с</option>
            </select>
          </label>
          <label className="field" htmlFor="lead-period">
            <span className="field__label">Период</span>
            <select
              id="lead-period"
              value={period}
              onChange={(event) => setPeriod(Number(event.target.value) as PeriodDays)}
            >
              <option value={0}>за всё время</option>
              <option value={7}>за 7 дней</option>
              <option value={30}>за 30 дней</option>
            </select>
          </label>
          {view === 'list' && (
            <label className="field" htmlFor="lead-status-filter">
              <span className="field__label">Статус</span>
              <select
                id="lead-status-filter"
                value={statusFilter}
                onChange={(event) => setStatusFilter(event.target.value as '' | LeadStatus)}
              >
                <option value="">все статусы</option>
                {LEAD_STATUSES.map((status) => (
                  <option key={status} value={status}>
                    {LEAD_STATUS_LABELS[status]}
                  </option>
                ))}
              </select>
            </label>
          )}
          <button type="submit" className="btn leads-toolbar__submit">
            Найти
          </button>
          {searchHint && (
            <p className="field__hint leads-toolbar__hint" role="alert">
              {searchHint}
            </p>
          )}
        </form>
        <div className="leads-toolbar__right">
          <div className="segmented" role="group" aria-label="Вид списка">
            <button
              type="button"
              className="segmented__btn"
              data-view="kanban"
              aria-pressed={view === 'kanban'}
              onClick={() => changeView('kanban')}
            >
              Канбан
            </button>
            <button
              type="button"
              className="segmented__btn"
              data-view="list"
              aria-pressed={view === 'list'}
              onClick={() => changeView('list')}
            >
              Список
            </button>
          </div>
        </div>
      </section>

      {loading ? (
        <LoadingState label="Загрузка заявок…" />
      ) : error && !board && listItems.length === 0 ? (
        <ErrorState
          title="Заявки не загружены"
          text={error}
          actionLabel="Повторить"
          onAction={() => refresh()}
        />
      ) : view === 'kanban' ? (
        <section className="leads-board-wrap" aria-label="Канбан заявок">
          <div className="leads-board">
            {LEAD_STATUSES.map((status) => {
              const column = board?.columns[status] ?? { items: [], next_cursor: null }
              return (
                <section
                  className={
                    dragOver === status ? 'lead-col lead-col--drop' : 'lead-col'
                  }
                  data-status={status}
                  key={status}
                  onDragOver={(event) => {
                    event.preventDefault()
                    event.dataTransfer.dropEffect = 'move'
                    if (dragOver !== status) {
                      setDragOver(status)
                    }
                  }}
                  onDragLeave={(event) => {
                    if (event.currentTarget === event.target) {
                      setDragOver(null)
                    }
                  }}
                  onDrop={(event) => {
                    event.preventDefault()
                    setDragOver(null)
                    setDraggingId(null)
                    try {
                      const payload = JSON.parse(
                        event.dataTransfer.getData('text/plain'),
                      ) as { id?: string }
                      if (payload.id) {
                        void changeStatus(payload.id, status)
                      }
                    } catch {
                      // некорректные данные перетаскивания игнорируем
                    }
                  }}
                >
                  <header className="lead-col__head">
                    <QuietStatus tone={LEAD_STATUS_TONES[status]}>
                      {LEAD_STATUS_LABELS[status]}
                    </QuietStatus>
                    <span className="lead-col__count">{counts[status] ?? 0}</span>
                  </header>
                  <div className="lead-col__cards">
                    {column.items.length === 0 && <p className="lead-col__empty">Нет заявок</p>}
                    {column.items.map((lead) => (
                      <LeadCard
                        key={lead.id}
                        lead={lead}
                        dragging={draggingId === lead.id}
                        onOpen={() => setSelectedId(lead.id)}
                        onStatusChange={(next) => void changeStatus(lead.id, next)}
                        onRetryTelegram={() => void retryTelegram(lead.id)}
                        onDragStart={(event) => {
                          event.dataTransfer.effectAllowed = 'move'
                          event.dataTransfer.setData(
                            'text/plain',
                            JSON.stringify({ id: lead.id }),
                          )
                          setDraggingId(lead.id)
                        }}
                      />
                    ))}
                    {column.next_cursor && (
                      <button
                        type="button"
                        className="btn btn--ghost lead-col__more"
                        onClick={() => void loadMoreColumn(status)}
                        disabled={loadingMore}
                      >
                        Показать ещё
                      </button>
                    )}
                  </div>
                </section>
              )
            })}
          </div>
        </section>
      ) : listItems.length === 0 ? (
        hasFilters ? (
          <EmptyState
            title="Ничего не найдено"
            text="Попробуйте изменить период, статус или поисковый запрос."
          />
        ) : (
          <EmptyState title="Заявок нет" text="Новые заявки с лендинга появятся здесь." />
        )
      ) : (
        <section className="leads-list-section" aria-label="Список заявок">
          <div className="leads-list-wrap">
            <table className="leads-list">
              <thead>
                <tr>
                  <th>Заявка</th>
                  <th>Контакт</th>
                  <th>Сфера</th>
                  <th>Статус</th>
                  <th>Дата</th>
                  <th>Заметки</th>
                </tr>
              </thead>
              <tbody>
                {listItems.map((lead) => (
                  <tr
                    key={lead.id}
                    tabIndex={0}
                    className="leads-list__row"
                    onClick={() => setSelectedId(lead.id)}
                    onKeyDown={(event) => {
                      if (event.key === 'Enter' || event.key === ' ') {
                        event.preventDefault()
                        setSelectedId(lead.id)
                      }
                    }}
                  >
                    <td>
                      <span className="leads-list__name">{lead.name}</span>
                      <br />
                      <span className="leads-list__sub">
                        {lead.short_id} · {clipText(lead.request_text, 50)}
                      </span>
                    </td>
                    <td>
                      {lead.contact}
                      <br />
                      <span className="leads-list__sub">{messengerLabel(lead.messenger)}</span>
                    </td>
                    <td>{lead.business_area}</td>
                    <td>
                      <StatusBadge status={lead.status} />
                    </td>
                    <td>{formatLeadDate(lead.created_at)}</td>
                    <td>{lead.notes_count}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          <div className="leads-cards">
            {listItems.map((lead) => (
              <button
                type="button"
                key={lead.id}
                className={
                  lead.anonymized
                    ? 'leads-list-card leads-list-card--anonymized'
                    : 'leads-list-card'
                }
                onClick={() => setSelectedId(lead.id)}
              >
                <span className="leads-list-card__top">
                  <span className="leads-list__name">{lead.name}</span>
                  <span className="leads-list__sub">{lead.short_id}</span>
                </span>
                <span className="leads-list-card__line">
                  {lead.contact} · {messengerLabel(lead.messenger)}
                </span>
                <span className="leads-list-card__line">{lead.business_area}</span>
                <span className="leads-list-card__line">{clipText(lead.request_text, 70)}</span>
                <span className="leads-list-card__foot">
                  <StatusBadge status={lead.status} />
                  <span>
                    {formatLeadDate(lead.created_at)} · {notesLabel(lead.notes_count)}
                  </span>
                </span>
                {lead.telegram.sync_failed && (
                  <span className="lead-card__flag">Telegram не обновлён</span>
                )}
              </button>
            ))}
          </div>
          {nextCursor && (
            <div className="leads-more">
              <button
                type="button"
                className="btn"
                onClick={() => void loadMoreList()}
                disabled={loadingMore}
              >
                {loadingMore ? 'Загрузка…' : 'Показать ещё'}
              </button>
            </div>
          )}
        </section>
      )}

      {selectedId && (
        <LeadDrawer
          leadId={selectedId}
          onClose={() => setSelectedId(null)}
          onChanged={() => refresh(true)}
          onDeleted={(_leadId, result) => {
            setSelectedId(null)
            refresh(true)
            setNotice(
              result.telegram_synced
                ? { tone: 'ok', text: 'Заявка удалена.' }
                : {
                    tone: 'warn',
                    text:
                      result.telegram_error ||
                      'Заявка удалена, но карточка в Telegram не обновлена. Удалите сообщение вручную.',
                  },
            )
          }}
          onUnauthorized={onUnauthorized}
        />
      )}
    </>
  )
}
