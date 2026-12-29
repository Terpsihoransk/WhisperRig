import test from 'node:test'
import assert from 'node:assert/strict'
import {
  DISPATCHER_SLOTS,
  EMPTY_EXTRAS,
  backupItems,
  buildRoleViews,
  dashboardAttention,
  entitySummaries,
  formatOutcome,
  formatResetIn,
  formatSnapshotTime,
  formatTime,
  isProblemNotification,
  latestNotifications,
  localizeOutcomeWords,
  mergeNotifications,
  outcomeTone,
  plural,
  problemNotifications,
  problemTileStatus,
  roleContext,
  shiftState,
  serverTileStatus,
  serviceStateText,
  serviceStopReason,
  slotCaption,
  usageAccounts,
} from '../src/dashboard.ts'

function makeData(overrides = {}) {
  const base = {
    generated_at: '2026-12-26T18:07:05+00:00',
    metrics: {
      errors: [],
      uptime_seconds: 12540,
      cpu_percent: 12.4,
      load_average: [0.5, 0.4, 0.3],
      cpu_freq_ghz: 3.2,
      gpu_busy_percent: 5,
      memory: { used_bytes: 8.6 * 1024 ** 3, total_bytes: 15.5 * 1024 ** 3, percent: 55.5 },
      swap: { used_bytes: 0, total_bytes: 1024 ** 3, percent: 0 },
      disk: { mount: '/', used_bytes: 90 * 1024 ** 3, free_bytes: 378 * 1024 ** 3, total_bytes: 468 * 1024 ** 3, percent: 19.2 },
      temperatures: {
        cpu: { label: 'CPU', celsius: 63.2 },
        gpu: { label: 'GPU', celsius: 41 },
        nvme: { label: 'NVMe', celsius: 38 },
      },
      network: [],
    },
    services: {
      error: null,
      items: [
        { unit: 'youtrack-dispatcher', label: 'Диспетчер YouTrack', state: 'active', active: true, error: null },
        { unit: 'whisperrig', label: 'WhisperRig', state: 'active', active: true, error: null },
      ],
    },
    checks: { error: null, items: [] },
    docker: {
      error: null,
      containers: [],
      summary: { total: 10, running: 10, healthy: 5, unhealthy: 0, stopped: 0 },
    },
    backup: { error: null, status: 'ok', latest_file: 'x', age_seconds: 10, checked_path: '/x', detail: 'только что' },
    backups: {
      postgresql: { error: null, status: 'ok', latest_file: 'x', age_seconds: 10, checked_path: '/x', detail: 'только что' },
      youtrack: { error: null, status: 'ok', latest_file: 'x', age_seconds: 10, checked_path: '/x', detail: 'только что' },
      whisperrig: { error: null, status: 'ok', latest_file: 'x', age_seconds: 10, checked_path: '/x', detail: 'только что' },
      magic_context: { error: null, status: 'ok', latest_file: 'magic-context-2026-12-28.db', age_seconds: 10, checked_path: '/mnt/router-backup/backup-server/magic-context', detail: 'только что' },
    },
    opencode_go: { error: null, plan: 'OpenCode Go', meters: [], note: null, checked_at: '2026-12-26T18:07:05+00:00' },
    sections: {
      docker: { status: 'ok', summary: 'Контейнеров: 10, запущено: 10', error: null },
      dispatcher: {
        status: 'ok',
        summary: 'Сервис: активен',
        error: null,
        service_state: 'active',
        active_jobs: [],
        last_job: null,
        error_count: 0,
        last_error: null,
        last_poll_at: 1798363942048,
        last_poll_ok_at: 1798363942048,
        last_poll_duration_ms: 1200,
        poll_interval_seconds: 30,
        last_project: 'WhisperRig',
        recent_errors: [],
        network_error_count: 0,
        last_network_error: null,
        recent_network_errors: [],
        consecutive_poll_failures: 0,
        last_action: null,
        recent_actions: [],
      },
      jarvis: { status: 'ok', summary: 'Сервис: активен', error: null, reminders_count: 0, alarm_enabled: true, opencode_enabled: true },
      opencode: {
        status: 'ok',
        summary: 'Экземпляры OpenCode: kate — активен, stepan — активен',
        error: null,
        instances: [
          { user: 'kate', unit: 'opencode-server', state: 'active', active: true, error: null },
          { user: 'stepan', unit: 'opencode-server-stepan', state: 'active', active: true, error: null },
        ],
      },
      youtrack: { status: 'ok', summary: 'Контейнер: запущен · HTTP: 200', error: null },
    },
    problems: { count: 0, items: [] },
  }
  return { ...base, ...overrides, sections: { ...base.sections, ...(overrides.sections ?? {}) } }
}

test('пустая смена даёт «Агентов нет», 0 / 3 и честную хронику', () => {
  const state = shiftState(makeData())
  assert.equal(state.title, 'Агентов нет')
  assert.equal(state.slotsUsed, 0)
  assert.equal(state.slotsFree, DISPATCHER_SLOTS)
  assert.equal(state.slotsCaption, 'слотов занято из трёх')
  assert.match(state.lede, /Свободно 3 из 3 слотов/)
  assert.match(state.lede, /каждые 30 с/)
  assert.match(state.lede, /ошибок 0/)
  assert.match(state.lede, /Джарвис на связи/)
})

test('активная задача даёт «Смена идёт» и один занятый слот', () => {
  const data = makeData()
  data.sections.dispatcher.active_jobs = [
    { issue: 'WR-25', role: 'developer', agent: 'kate-developer', user: 'kate', project: 'WhisperRig', started_at: 1798363641727 },
  ]
  const state = shiftState(data)
  assert.equal(state.title, 'Смена идёт')
  assert.equal(state.slotsUsed, 1)
  assert.equal(state.slotsCaption, 'слот занят из трёх')
  assert.match(state.lede, /WR-25 в работе: developer, kate-developer, kate/)
})

test('остановленный диспетчер без задач даёт состояние ошибки', () => {
  const data = makeData()
  data.sections.dispatcher.status = 'error'
  data.sections.dispatcher.error = 'Сервис не активен (остановлен)'
  const state = shiftState(data)
  assert.equal(state.title, 'Диспетчер недоступен')
  assert.match(state.lede, /Сервис не активен/)
})

test('орбита ролей различает активную, успешную, ошибочную и пустую роль', () => {
  const data = makeData()
  data.sections.dispatcher.active_jobs = [
    { issue: 'WR-25', role: 'developer', agent: 'kate-developer', user: 'kate', project: 'WhisperRig', started_at: 1798363641727, elapsed_seconds: 300 },
  ]
  data.sections.dispatcher.last_job = {
    issue: 'WR-24',
    role: 'reviewer',
    agent: 'kate-code-reviewer',
    user: 'kate',
    outcome: 'success',
    finished_at: 1798363940741,
  }
  const views = buildRoleViews(data)
  const byRole = Object.fromEntries(views.map((view) => [view.role, view]))
  assert.equal(byRole.developer.state, 'active')
  assert.equal(byRole.developer.statusLabel, 'В работе')
  assert.equal(byRole.reviewer.state, 'recent')
  assert.equal(byRole.reviewer.statusLabel, 'Успех')
  assert.equal(byRole.analyst.state, 'idle')
  assert.equal(byRole.analyst.statusLabel, 'Нет запусков')
  assert.match(roleContext(byRole.developer), /Сейчас в работе WR-25 в проекте WhisperRig/)
  assert.match(roleContext(byRole.reviewer), /Последний запуск в срезе: WR-24, успех/)
  assert.match(roleContext(byRole.analyst), /запусков этой роли нет/)
})

test('ошибочный последний запуск роли показывает ошибку', () => {
  const data = makeData()
  data.sections.dispatcher.last_job = { issue: 'WR-1', role: 'tester', outcome: 'failure', finished_at: 1798363940741 }
  const tester = buildRoleViews(data).find((view) => view.role === 'tester')
  assert.equal(tester.state, 'error')
  assert.equal(tester.statusLabel, 'Ошибка')
  assert.equal(tester.statusTone, 'error')
})

test('неуспешные исходы ci_failed и blocked переводятся и не выглядят успехом', () => {
  const data = makeData()
  data.sections.dispatcher.last_job = {
    issue: 'WR-1',
    role: 'git',
    outcome: 'ci_failed',
    finished_at: 1798363940741,
  }
  const git = buildRoleViews(data).find((view) => view.role === 'git')
  assert.equal(git.state, 'error')
  assert.equal(git.statusLabel, 'Проверки не прошли')
  assert.equal(git.statusTone, 'error')
  assert.match(roleContext(git), /WR-1, проверки не прошли/)

  data.sections.dispatcher.last_job = {
    issue: 'WR-2',
    role: 'git',
    outcome: 'blocked',
    finished_at: 1798363940741,
  }
  const blocked = buildRoleViews(data).find((view) => view.role === 'git')
  assert.equal(blocked.state, 'warning')
  assert.equal(blocked.statusLabel, 'Заблокирован')
  assert.equal(blocked.statusTone, 'warn')
  assert.equal(outcomeTone('ci_failed'), 'error')
  assert.equal(outcomeTone('blocked'), 'warn')
  assert.equal(formatOutcome('ci_failed'), 'проверки не прошли')
  assert.equal(formatOutcome('blocked'), 'заблокирован')
  assert.equal(
    localizeOutcomeWords('tester: ci_failed, git: blocked'),
    'tester: проверки не прошли, git: заблокирован',
  )
})

test('последние уведомления берутся свежими независимо от порядка ответа', () => {
  const items = [
    { id: 1, created_at: '2026-12-26T10:00:00+00:00' },
    { id: 2, created_at: '2026-12-26T11:00:00+00:00' },
    { id: 3, created_at: '2026-12-26T12:00:00+00:00' },
    { id: 4, created_at: '2026-12-26T13:00:00+00:00' },
    { id: 5, created_at: '2026-12-26T14:00:00+00:00' },
    { id: 6, created_at: '2026-12-26T15:00:00+00:00' },
  ]
  assert.deepEqual(
    latestNotifications(items).map((item) => item.id),
    [6, 5, 4, 3, 2],
  )
  assert.deepEqual(
    latestNotifications([...items].reverse(), 3).map((item) => item.id),
    [6, 5, 4],
  )
})

test('лента проблем берёт 3 свежих проблемных уведомления без ответов OpenCode', () => {
  const items = [
    { id: 1, category: 'opencode_reply', kind: 'alert', created_at: '2026-12-26T15:00:00+00:00' },
    { id: 2, category: 'service', kind: 'alert', created_at: '2026-12-26T14:00:00+00:00' },
    { id: 3, category: 'backup', kind: 'warning', created_at: '2026-12-26T13:00:00+00:00' },
    { id: 4, category: 'service', kind: 'recovery', created_at: '2026-12-26T12:00:00+00:00' },
    { id: 5, category: 'dispatcher', kind: 'alert', created_at: '2026-12-26T11:00:00+00:00' },
  ]
  assert.equal(isProblemNotification({ category: 'opencode_reply' }), false)
  assert.equal(isProblemNotification({ category: 'service' }), true)
  assert.deepEqual(
    problemNotifications(items).map((item) => item.id),
    [2, 3, 4],
  )
  assert.deepEqual(
    problemNotifications([...items].reverse(), 2).map((item) => item.id),
    [2, 3],
  )
})

test('mergeNotifications добавляет WS-кадры без дублей и держит свежие сверху', () => {
  const existing = [
    { id: 3, created_at: '2026-12-26T13:00:00+00:00' },
    { id: 2, created_at: '2026-12-26T12:00:00+00:00' },
  ]
  const incoming = [
    { id: 4, created_at: '2026-12-26T14:00:00+00:00' },
    { id: 3, created_at: '2026-12-26T13:00:00+00:00' },
  ]
  assert.deepEqual(
    mergeNotifications(existing, incoming).map((item) => item.id),
    [4, 3, 2],
  )
  assert.deepEqual(
    mergeNotifications(existing, incoming, 2).map((item) => item.id),
    [4, 3],
  )
  assert.deepEqual(
    mergeNotifications([], [{ id: 10, created_at: '2026-12-26T10:00:00+00:00' }]).map((item) => item.id),
    [10],
  )
})

test('сущности показывают реальные значения и честные «нет данных»', () => {
  const data = makeData()
  data.metrics.uptime_seconds = null
  data.metrics.cpu_percent = null
  data.metrics.memory = null
  data.metrics.disk = null
  data.metrics.temperatures = {
    cpu: { label: 'CPU', celsius: null },
    gpu: { label: 'GPU', celsius: null },
    nvme: { label: 'NVMe', celsius: null },
  }
  data.docker.error = 'Docker недоступен: OSError'
  data.docker.summary = { total: 0, running: 0, healthy: 0, unhealthy: 0, stopped: 0 }
  const entities = entitySummaries(data, {
    opencodeSessionsTotal: 2,
    opencodeSessionsBusy: 1,
    opencodeSessionsError: null,
    youtrackBoards: 2,
    youtrackMyIssues: 27,
    youtrackError: null,
    notificationsCount: 0,
    notificationsError: null,
  })
  const byKey = Object.fromEntries(entities.map((item) => [item.key, item]))
  assert.equal(byKey.server.value, 'нет данных')
  assert.match(byKey.server.meta, /CPU нет данных/)
  assert.match(byKey.server.meta, /память нет данных/)
  assert.match(byKey.server.meta, /диск нет данных/)
  assert.match(byKey.server.meta, /температуры: нет данных/)
  assert.equal(byKey.docker.value, 'нет данных')
  assert.equal(byKey.docker.meta, 'Docker недоступен: OSError')
  assert.equal(byKey.docker.tone, 'error')
  assert.equal(byKey.youtrack.value, '27 задач')
  assert.match(byKey.youtrack.meta, /досок: 2/)
  assert.equal(byKey.opencode.value, '2 из 2 экземпляров')
  assert.match(byKey.opencode.meta, /активных сессий: 1 из 2/)
  assert.equal(byKey.problems.value, '0')
  assert.match(byKey.problems.meta, /активных проблем и уведомлений нет/)
})

test('ошибка источника OpenCode отражается в lede и внимании', () => {
  const data = makeData()
  const extras = { ...EMPTY_EXTRAS, opencodeSessionsError: 'порт недоступен' }
  const state = shiftState(data, extras)
  assert.match(state.lede, /OpenCode — ошибка/)
  const attention = dashboardAttention(data, extras)
  assert.equal(attention.count, 1)
  assert.match(attention.problems[0].text, /OpenCode: порт недоступен/)
})

test('ошибки дополнительных источников переводят сущности в ошибку', () => {
  const data = makeData()
  const entities = entitySummaries(data, {
    ...EMPTY_EXTRAS,
    opencodeSessionsError: '401 Unauthorized',
    youtrackError: '502 Bad Gateway',
    notificationsError: '503 Service Unavailable',
  })
  const byKey = Object.fromEntries(entities.map((item) => [item.key, item]))
  assert.equal(byKey.opencode.status, 'error')
  assert.equal(byKey.opencode.tone, 'error')
  assert.match(byKey.opencode.meta, /сессии: 401 Unauthorized/)
  assert.equal(byKey.youtrack.status, 'error')
  assert.match(byKey.youtrack.meta, /ошибка: 502 Bad Gateway/)
  assert.equal(problemTileStatus(data), 'ok')
  assert.equal(
    problemTileStatus(data, { ...EMPTY_EXTRAS, notificationsError: '503 Service Unavailable' }),
    'error',
  )
  assert.equal(byKey.problems.status, 'error')
  assert.equal(byKey.problems.value, '3')
  assert.match(byKey.problems.meta, /OpenCode: 401 Unauthorized/)
  assert.match(byKey.problems.meta, /YouTrack: 502 Bad Gateway/)
  assert.match(byKey.problems.meta, /Уведомления: 503 Service Unavailable/)
})

test('серверная сущность содержит uptime, CPU, память, диск и температуры', () => {
  const data = makeData()
  const server = entitySummaries(data).find((item) => item.key === 'server')
  assert.equal(server.value, '3 ч 29 м')
  assert.match(server.meta, /CPU 12,4%/)
  assert.match(server.meta, /память 8,6 ГиБ из 15,5 ГиБ/)
  assert.match(server.meta, /диск 19,2%/)
  assert.match(server.meta, /CPU 63 °C, GPU 41 °C, NVMe 38 °C/)
})

test('остановка диспетчера объясняет, какой job она ждёт', () => {
  assert.equal(serviceStopReason('youtrack-dispatcher', { state: 'active' }, []), null)
  assert.equal(
    serviceStopReason('youtrack-dispatcher', { state: 'deactivating', remaining_processes: 2 }, []),
    null,
  )
  assert.equal(
    serviceStopReason('youtrack-dispatcher', { state: 'deactivating' }, [
      { issue: 'WR-59', role: 'docs', agent: 'kate-docs' },
    ]),
    'плавная остановка: ждёт завершения WR-59 · docs · (kate-docs)',
  )
  assert.equal(
    serviceStopReason('youtrack-dispatcher', { state: 'deactivating' }, [
      { issue: 'WR-59', role: 'docs', agent: 'kate-docs' },
      { issue: 'WR-66', role: 'tester', agent: 'kate-tester' },
    ]),
    'плавная остановка: ждёт завершения WR-59 · docs · (kate-docs) и ещё 1',
  )
  assert.equal(
    serviceStopReason('youtrack-dispatcher', { state: 'deactivating' }, []),
    'плавная остановка: ждёт завершения активных задач',
  )
  assert.equal(
    serviceStopReason('jarvis-voice', { state: 'deactivating' }, []),
    'дожидается завершения процессов службы',
  )
})

test('время и снимок форматируются в UTC+7', () => {
  assert.equal(formatTime('2026-12-26T18:07:05+00:00'), '01:07:05')
  assert.equal(formatSnapshotTime('2026-12-26T18:07:05+00:00'), '01:07:05')
})

test('статусы исходов и действий переводятся на русский', () => {
  assert.equal(formatOutcome('success'), 'успех')
  assert.equal(formatOutcome('failure'), 'ошибка')
  assert.equal(formatOutcome('ci_failed'), 'проверки не прошли')
  assert.equal(formatOutcome('blocked'), 'заблокирован')
  assert.equal(formatOutcome(null), '—')
  assert.equal(
    localizeOutcomeWords('Готово: WR-24 · tester: success'),
    'Готово: WR-24 · tester: успех',
  )
  assert.equal(
    localizeOutcomeWords('Диспетчер: последний запуск WR-1 (git) завершился: failure'),
    'Диспетчер: последний запуск WR-1 (git) завершился: ошибка',
  )
})

test('внимание не дублирует остановленную службу и не считает историю уведомлений', () => {
  const data = makeData()
  data.services.items.push({
    unit: 'jarvis-voice',
    label: 'Джарвис',
    state: 'inactive',
    active: false,
    error: null,
  })
  data.problems = {
    count: 2,
    items: [
      { source: 'services', severity: 'error', text: 'Сервис Джарвис (jarvis-voice): остановлен' },
      { source: 'backup', severity: 'warning', text: 'Бэкап PostgreSQL: последний дамп старый' },
    ],
  }
  const attention = dashboardAttention(data, {
    ...EMPTY_EXTRAS,
    opencodeSessionsError: 'нет связи с экземпляром',
  })
  assert.equal(attention.stoppedServices.length, 1)
  assert.equal(attention.stoppedServices[0].unit, 'jarvis-voice')
  assert.deepEqual(
    attention.problems.map((item) => item.source),
    ['backup', 'opencode'],
  )
  assert.equal(attention.count, 3)
})

test('русские склонения и подпись слотов', () => {
  assert.equal(plural(1, 'задача', 'задачи', 'задач'), '1 задача')
  assert.equal(plural(2, 'задача', 'задачи', 'задач'), '2 задачи')
  assert.equal(plural(5, 'задача', 'задачи', 'задач'), '5 задач')
  assert.equal(plural(11, 'задача', 'задачи', 'задач'), '11 задач')
  assert.equal(slotCaption(0), 'слотов занято из трёх')
  assert.equal(slotCaption(1), 'слот занят из трёх')
  assert.equal(slotCaption(2), 'слотов занято из трёх')
})

test('backupItems показывает Magic Context', () => {
  const items = backupItems(makeData())
  assert.deepEqual(
    items.map(({ key, label }) => [key, label]),
    [
      ['postgresql', 'PostgreSQL'],
      ['youtrack', 'YouTrack'],
      ['whisperrig', 'WhisperRig'],
      ['magic_context', 'Magic Context'],
    ],
  )
})

test('остановка службы с оставшимися процессами показывает факт и число', () => {
  assert.equal(serviceStateText('deactivating'), 'останавливается')
  assert.equal(
    serviceStateText('deactivating', 3),
    'основной процесс остановлен, осталось процессов: 3',
  )
  assert.equal(serviceStateText('deactivating', 0), 'останавливается')
  assert.equal(serviceStateText('active', 3), 'активен')
})

test('несколько аккаунтов OpenCode Go и формат сброса', () => {
  const data = makeData()
  data.opencode_go = {
    error: null,
    plan: 'OpenCode Go Teams',
    meters: [
      { key: 'fiveHour', label: 'За пять часов', used_percent: 10, remaining_percent: 90, exhausted: false },
    ],
    note: null,
    checked_at: '2026-12-29T10:00:00+00:00',
    accounts: [
      {
        id: 'server-account',
        label: 'server-account',
        error: null,
        plan: 'OpenCode Go Teams',
        meters: [
          { key: 'fiveHour', label: 'За пять часов', used_percent: 10, remaining_percent: 90, exhausted: false },
          { key: 'week', label: 'За неделю', used_percent: 20, remaining_percent: 80, exhausted: false },
          { key: 'month', label: 'За месяц', used_percent: 30, remaining_percent: 70, exhausted: false },
        ],
        note: null,
        checked_at: '2026-12-29T10:00:00+00:00',
      },
      {
        id: 'laptop-account',
        label: 'laptop-account',
        error: null,
        plan: 'OpenCode Go Plus',
        meters: [
          { key: 'month', label: 'За месяц', used_percent: 100, remaining_percent: 0, exhausted: true },
        ],
        note: null,
        checked_at: '2026-12-29T10:00:00+00:00',
      },
    ],
  }
  assert.deepEqual(
    usageAccounts(data.opencode_go).map((account) => account.label),
    ['server-account', 'laptop-account'],
  )
  assert.equal(serverTileStatus(data), 'error')
  data.opencode_go.accounts[1].meters[0] = {
    key: 'month',
    label: 'За месяц',
    used_percent: 40,
    remaining_percent: 60,
    exhausted: false,
  }
  data.opencode_go.accounts[1].error = 'HTTP 401'
  assert.equal(serverTileStatus(data), 'warning')
  const legacy = makeData().opencode_go
  assert.equal(usageAccounts(legacy).length, 1)
  assert.equal(formatResetIn('2026-12-29T10:30:00Z', Date.parse('2026-12-29T10:00:00Z')), '30 мин')
  assert.equal(formatResetIn('2026-12-29T12:15:00Z', Date.parse('2026-12-29T10:00:00Z')), '2 ч 15 мин')
  assert.equal(formatResetIn('2027-01-04T00:00:00Z', Date.parse('2026-12-29T10:00:00Z')), '5 дн 14 ч')
  assert.equal(formatResetIn('2026-12-29T09:00:00Z', Date.parse('2026-12-29T10:00:00Z')), 'скоро')
})
