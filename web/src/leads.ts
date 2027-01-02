export type LeadStatus = 'new' | 'contacted' | 'in_progress' | 'support' | 'done' | 'closed'

export const LEAD_STATUSES: readonly LeadStatus[] = [
  'new',
  'contacted',
  'in_progress',
  'support',
  'done',
  'closed',
]

export const ACTIVE_STATUSES: readonly LeadStatus[] = ['new', 'contacted', 'in_progress', 'support']

export const LEAD_STATUS_LABELS: Record<LeadStatus, string> = {
  new: 'Новые',
  contacted: 'Обратная связь',
  in_progress: 'В работе',
  support: 'В поддержке',
  done: 'Выполнено',
  closed: 'Закрыта',
}

export const LEAD_STATUS_TONES: Record<LeadStatus, 'accent' | 'cyan' | 'warn' | 'ok' | 'off'> = {
  new: 'accent',
  contacted: 'cyan',
  in_progress: 'warn',
  support: 'ok',
  done: 'off',
  closed: 'off',
}

export const MESSENGER_LABELS: Record<string, string> = {
  telegram: 'Telegram',
  max: 'Max',
  vk: 'ВКонтакте',
  whatsapp: 'WhatsApp',
}

export const MESSENGERS = ['telegram', 'max', 'vk', 'whatsapp'] as const

export const FIELD_LABELS: Record<string, string> = {
  name: 'Имя',
  messenger: 'Мессенджер',
  contact: 'Контакт',
  business_area: 'Сфера',
  request_text: 'Что требуется',
  status: 'Статус',
  text: 'Текст заметки',
}

export const SEARCH_MIN_LENGTH = 3

export type LeadTelegramState = {
  linked: boolean
  sync_failed: boolean
}

export type LeadSummary = {
  id: string
  short_id: string
  created_at: string
  updated_at: string
  status: LeadStatus
  revision: number
  name: string
  messenger: string
  contact: string
  business_area: string
  request_text: string
  source_url: string
  utm_source: string
  utm_medium: string
  utm_campaign: string
  utm_content: string
  utm_term: string
  consent_at: string | null
  consent_version: string | null
  anonymized_at: string | null
  anonymized: boolean
  notes_count: number
  telegram: LeadTelegramState
}

export type LeadNote = {
  id: string
  lead_id: string
  created_at: string
  updated_at: string
  author: string
  source: string
  text: string
  edited_at: string | null
  revision: number
  timestamp_label: string
}

export type LeadHistoryEvent = {
  id: number
  at: string
  actor: string
  source: string
  kind: string
  note_id: string | null
  changed_fields: string[]
  old_status: LeadStatus | null
  new_status: LeadStatus | null
}

export type LeadDetail = {
  lead: LeadSummary
  notes: LeadNote[]
  history: LeadHistoryEvent[]
  telegram_synced: boolean
  telegram_error?: string | null
  note?: LeadNote | null
  deleted_note_id?: string
  changed_fields?: string[]
}

export type LeadListResponse = {
  items: LeadSummary[]
  next_cursor: string | null
  counts: Record<LeadStatus, number>
}

export type LeadBoardColumn = {
  items: LeadSummary[]
  next_cursor: string | null
}

export type LeadBoardResponse = {
  columns: Record<LeadStatus, LeadBoardColumn>
  counts: Record<LeadStatus, number>
}

export type LeadDeleteResponse = {
  deleted: boolean
  id: string
  telegram_synced: boolean
  telegram_error?: string | null
}

export type SearchMatch = 'contains' | 'prefix'
export type PeriodDays = 0 | 7 | 30

export function normalizeSearch(raw: string): string {
  return raw.replace(/\s+/g, ' ').trim()
}

export function searchError(raw: string): string | null {
  const query = normalizeSearch(raw)
  if (query.length === 0) {
    return null
  }
  if (query.length < SEARCH_MIN_LENGTH) {
    return 'Введите минимум 3 символа'
  }
  return null
}

function periodFrom(periodDays: PeriodDays, now: Date): string | null {
  if (!periodDays) {
    return null
  }
  return new Date(now.getTime() - periodDays * 86400000).toISOString()
}

export function buildListParams(options: {
  status?: string
  periodDays: PeriodDays
  q: string
  match: SearchMatch
  cursor?: string | null
  limit?: number
  now?: Date
}): Record<string, string> {
  const params: Record<string, string> = {}
  if (options.status) {
    params.status = options.status
  }
  const from = periodFrom(options.periodDays, options.now ?? new Date())
  if (from) {
    params.from = from
  }
  const q = normalizeSearch(options.q)
  if (q) {
    params.q = q
    params.match = options.match
  }
  if (options.limit) {
    params.limit = String(options.limit)
  }
  if (options.cursor) {
    params.cursor = options.cursor
  }
  return params
}

export function buildBoardParams(options: {
  periodDays: PeriodDays
  q: string
  match: SearchMatch
  now?: Date
}): Record<string, string> {
  const params = buildListParams({
    periodDays: options.periodDays,
    q: options.q,
    match: options.match,
    now: options.now,
  })
  return params
}

export function toQueryString(params: Record<string, string>): string {
  const search = new URLSearchParams()
  for (const [key, value] of Object.entries(params)) {
    if (value !== '') {
      search.set(key, value)
    }
  }
  const text = search.toString()
  return text ? `?${text}` : ''
}

export const EMPTY_COUNTS: Record<LeadStatus, number> = {
  new: 0,
  contacted: 0,
  in_progress: 0,
  support: 0,
  done: 0,
  closed: 0,
}

export function totalCount(counts: Record<LeadStatus, number>): number {
  return LEAD_STATUSES.reduce((sum, status) => sum + (counts[status] ?? 0), 0)
}

export function activeCount(counts: Record<LeadStatus, number>): number {
  return ACTIVE_STATUSES.reduce((sum, status) => sum + (counts[status] ?? 0), 0)
}

export function notesLabel(count: number): string {
  const mod10 = count % 10
  const mod100 = count % 100
  let word = 'заметок'
  if (mod10 === 1 && mod100 !== 11) {
    word = 'заметка'
  } else if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
    word = 'заметки'
  }
  return `${count} ${word}`
}

export function pluralLeads(count: number): string {
  const mod10 = count % 10
  const mod100 = count % 100
  let word = 'заявок'
  if (mod10 === 1 && mod100 !== 11) {
    word = 'заявка'
  } else if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
    word = 'заявки'
  }
  return `${count} ${word}`
}

const MONTHS_SHORT = [
  'янв',
  'фев',
  'мар',
  'апр',
  'мая',
  'июн',
  'июл',
  'авг',
  'сен',
  'окт',
  'ноя',
  'дек',
]

const partsFormatter = new Intl.DateTimeFormat('ru-RU', {
  timeZone: 'Asia/Novosibirsk',
  year: 'numeric',
  month: '2-digit',
  day: '2-digit',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

function dateParts(iso: string): {
  year: string
  month: string
  day: string
  hour: string
  minute: string
} {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) {
    return { year: '—', month: '', day: '', hour: '—', minute: '' }
  }
  const parts = partsFormatter.formatToParts(date)
  const map: Record<string, string> = {}
  for (const part of parts) {
    map[part.type] = part.value
  }
  return {
    year: map.year ?? '',
    month: map.month ?? '',
    day: map.day ?? '',
    hour: map.hour ?? '',
    minute: map.minute ?? '',
  }
}

export function formatLeadDate(iso: string): string {
  const p = dateParts(iso)
  if (!p.month) {
    return '—'
  }
  const month = MONTHS_SHORT[Math.max(0, Math.min(11, Number(p.month) - 1))] ?? p.month
  return `${Number(p.day)} ${month}, ${p.hour}:${p.minute}`
}

export function formatFullDate(iso: string | null): string {
  if (!iso) {
    return '—'
  }
  const p = dateParts(iso)
  if (!p.month) {
    return '—'
  }
  return `${p.day}.${p.month}.${p.year} ${p.hour}:${p.minute}`
}

export function formatTime(iso: string): string {
  const p = dateParts(iso)
  return `${p.hour}:${p.minute}`
}

export function sourceLabel(source: string): string {
  switch (source) {
    case 'web':
      return 'веб'
    case 'telegram':
      return 'Telegram'
    case 'import':
      return 'импорт'
    default:
      return source
  }
}

export function authorLabel(author: string): string {
  switch (author) {
    case 'kate':
      return 'веб'
    case 'telegram':
      return 'Telegram'
    case 'legacy':
      return 'импорт'
    default:
      return author
  }
}

export function noteMeta(note: LeadNote): string {
  const base = `[${note.timestamp_label}] · ${authorLabel(note.author)}`
  if (note.edited_at) {
    return `${base} · изм. ${formatTime(note.edited_at)}`
  }
  return base
}

export function historyText(event: LeadHistoryEvent): string {
  switch (event.kind) {
    case 'lead_created':
      return 'Заявка создана'
    case 'note_added':
      return 'Заметка добавлена'
    case 'note_edited':
      return 'Заметка изменена'
    case 'note_deleted':
      return 'Заметка удалена'
    case 'lead_updated': {
      const parts: string[] = []
      if (event.old_status && event.new_status && event.old_status !== event.new_status) {
        parts.push(
          `Статус: ${LEAD_STATUS_LABELS[event.old_status]} → ${LEAD_STATUS_LABELS[event.new_status]}`,
        )
      }
      const otherFields = event.changed_fields.filter((field) => field !== 'status')
      if (otherFields.length > 0) {
        const names = otherFields.map((field) => FIELD_LABELS[field] ?? field).join(', ')
        parts.push(`Изменены поля: ${names}`)
      }
      return parts.length > 0 ? parts.join(' · ') : 'Заявка изменена'
    }
    default:
      return event.kind
  }
}

export function historyActor(event: LeadHistoryEvent): string {
  if (event.actor === 'kate') {
    return 'kate'
  }
  if (event.actor === 'telegram') {
    return 'Telegram'
  }
  return event.actor
}

export function utmLine(lead: LeadSummary): string {
  const values = [
    lead.utm_source,
    lead.utm_medium,
    lead.utm_campaign,
    lead.utm_content,
    lead.utm_term,
  ]
    .map((value) => value.trim())
    .filter(Boolean)
  return values.length > 0 ? values.join(' / ') : '—'
}

export function mergeLeadItems(existing: LeadSummary[], incoming: LeadSummary[]): LeadSummary[] {
  const seen = new Set(existing.map((item) => item.id))
  const result = [...existing]
  for (const item of incoming) {
    if (!seen.has(item.id)) {
      seen.add(item.id)
      result.push(item)
    }
  }
  return result
}

export function replaceLeadInList(items: LeadSummary[], updated: LeadSummary): LeadSummary[] {
  return items.map((item) => (item.id === updated.id ? updated : item))
}

export function clipText(value: string, limit: number): string {
  const text = value.trim()
  if (text.length <= limit) {
    return text
  }
  return `${text.slice(0, Math.max(0, limit - 1)).trimEnd()}…`
}

export function messengerLabel(messenger: string): string {
  return MESSENGER_LABELS[messenger] ?? messenger
}
