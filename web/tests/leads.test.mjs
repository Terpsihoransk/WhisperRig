import test from 'node:test'
import assert from 'node:assert/strict'
import {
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
  notesLabel,
  normalizeSearch,
  pluralLeads,
  replaceLeadInList,
  searchError,
  sourceLabel,
  toQueryString,
  totalCount,
  utmLine,
} from '../src/leads.ts'

const NOW = new Date('2027-01-02T10:00:00.000Z')

test('поиск требует минимум три символа и нормализует пробелы', () => {
  assert.equal(normalizeSearch('  Анна   Петрова '), 'Анна Петрова')
  assert.equal(searchError(''), null)
  assert.equal(searchError('  '), null)
  assert.match(searchError('ан'), /3 символа/)
  assert.equal(searchError('аня'), null)
})

test('параметры списка учитывают статус, период, поиск и курсор', () => {
  const params = buildListParams({
    status: 'new',
    periodDays: 7,
    q: '  анна ',
    match: 'prefix',
    limit: 20,
    cursor: 'next',
    now: NOW,
  })
  assert.deepEqual(params, {
    status: 'new',
    from: '2026-12-26T10:00:00.000Z',
    q: 'анна',
    match: 'prefix',
    limit: '20',
    cursor: 'next',
  })
  const all = buildListParams({ periodDays: 0, q: '', match: 'contains', now: NOW })
  assert.deepEqual(all, {})
  const contains = buildListParams({ periodDays: 30, q: 'abc', match: 'contains', now: NOW })
  assert.equal(contains.from, '2026-12-03T10:00:00.000Z')
  assert.equal(contains.match, 'contains')
})

test('параметры канбана не содержат статус и курсор', () => {
  const params = buildBoardParams({ periodDays: 0, q: 'анна', match: 'contains', now: NOW })
  assert.deepEqual(params, { q: 'анна', match: 'contains' })
  assert.equal(toQueryString(params), '?q=%D0%B0%D0%BD%D0%BD%D0%B0&match=contains')
  assert.equal(toQueryString({}), '')
})

test('счётчики, склонения и подписи', () => {
  const counts = { new: 1, contacted: 2, in_progress: 0, support: 1, done: 3, closed: 0 }
  assert.equal(totalCount(counts), 7)
  assert.equal(activeCount(counts), 4)
  assert.equal(pluralLeads(1), '1 заявка')
  assert.equal(pluralLeads(2), '2 заявки')
  assert.equal(pluralLeads(11), '11 заявок')
  assert.equal(notesLabel(0), '0 заметок')
  assert.equal(notesLabel(1), '1 заметка')
  assert.equal(notesLabel(2), '2 заметки')
  assert.equal(notesLabel(5), '5 заметок')
  assert.equal(messengerLabel('whatsapp'), 'WhatsApp')
  assert.equal(messengerLabel('vk'), 'ВКонтакте')
})

test('даты и время форматируются в часовом поясе Asia/Novosibirsk', () => {
  assert.equal(formatLeadDate('2027-01-02T07:42:00+00:00'), '2 янв, 14:42')
  assert.equal(formatFullDate('2027-01-02T07:42:00+00:00'), '02.01.2027 14:42')
  assert.equal(formatFullDate(null), '—')
  assert.equal(formatTime('2027-01-02T08:02:00+00:00'), '15:02')
})

test('мета заметки показывает источник и время правки', () => {
  const note = {
    id: 'n1',
    lead_id: 'l1',
    created_at: '2027-01-02T07:35:00+00:00',
    updated_at: '2027-01-02T07:35:00+00:00',
    author: 'kate',
    source: 'web',
    text: 'Текст',
    edited_at: null,
    revision: 1,
    timestamp_label: '02.01.2027 14:35',
  }
  assert.equal(noteMeta(note), '[02.01.2027 14:35] · веб')
  assert.equal(
    noteMeta({ ...note, edited_at: '2027-01-02T08:02:00+00:00' }),
    '[02.01.2027 14:35] · веб · изм. 15:02',
  )
  assert.equal(sourceLabel('telegram'), 'Telegram')
  assert.equal(sourceLabel('import'), 'импорт')
})

test('история описывает статус, поля и заметки без значений', () => {
  const base = {
    id: 1,
    at: '2027-01-02T08:02:00+00:00',
    actor: 'kate',
    source: 'web',
    kind: 'lead_updated',
    note_id: null,
    changed_fields: [],
    old_status: null,
    new_status: null,
  }
  assert.equal(historyText({ ...base, kind: 'lead_created' }), 'Заявка создана')
  assert.equal(historyText({ ...base, kind: 'note_added' }), 'Заметка добавлена')
  assert.equal(historyText({ ...base, kind: 'note_edited' }), 'Заметка изменена')
  assert.equal(historyText({ ...base, kind: 'note_deleted' }), 'Заметка удалена')
  assert.equal(
    historyText({
      ...base,
      old_status: 'new',
      new_status: 'in_progress',
      changed_fields: ['name', 'status'],
    }),
    'Статус: Новые → В работе · Изменены поля: Имя',
  )
  assert.equal(
    historyText({ ...base, changed_fields: ['contact', 'request_text'] }),
    'Изменены поля: Контакт, Что требуется',
  )
  assert.equal(historyActor(base), 'kate')
  assert.equal(historyActor({ ...base, actor: 'telegram' }), 'Telegram')
})

test('UTM собирается из непустых меток', () => {
  const lead = {
    utm_source: 'yandex',
    utm_medium: 'cpc',
    utm_campaign: 'sites',
    utm_content: '',
    utm_term: '',
  }
  assert.equal(utmLine(lead), 'yandex / cpc / sites')
  assert.equal(
    utmLine({ ...lead, utm_source: '', utm_medium: '', utm_campaign: '' }),
    '—',
  )
})

test('догрузка объединяет записи без дублей и заменяет обновлённую', () => {
  const a = { id: '1', name: 'Анна' }
  const b = { id: '2', name: 'Михаил' }
  assert.deepEqual(mergeLeadItems([a], [a, b]), [a, b])
  assert.deepEqual(replaceLeadInList([a, b], { id: '2', name: 'Михаил П.' }), [
    a,
    { id: '2', name: 'Михаил П.' },
  ])
  assert.equal(clipText('abcdefghij', 5), 'abcd…')
})
