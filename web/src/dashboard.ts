export type SectionStatus = 'ok' | 'warning' | 'error' | 'unknown'

export type BackupInfo = {
  error: string | null
  status: SectionStatus
  latest_file: string | null
  age_seconds: number | null
  checked_path: string
  detail: string | null
}

export type BackupsInfo = {
  postgresql: BackupInfo
  youtrack: BackupInfo
  whisperrig: BackupInfo
  magic_context: BackupInfo
}

export type MetricTemperature = {
  label: string
  celsius: number | null
}

export type DispatcherJob = Record<string, string | number | null>

export type UsageMeter = {
  key: string
  label: string
  used_percent: number
  remaining_percent: number
  exhausted: boolean
  used_usd?: number | null
  limit_usd?: number | null
  resets_at?: string | null
  starts_at?: string | null
}

export type OpenCodeGoAccount = {
  id?: string | null
  label?: string | null
  error: string | null
  plan: string | null
  meters: UsageMeter[]
  note: string | null
  checked_at: string
}

export type OpenCodeGoUsage = OpenCodeGoAccount & {
  accounts?: OpenCodeGoAccount[]
}

export function usageAccounts(usage: OpenCodeGoUsage): OpenCodeGoAccount[] {
  if (Array.isArray(usage.accounts) && usage.accounts.length > 0) {
    return usage.accounts
  }
  return [usage]
}

export type DashboardData = {
  generated_at: string
  metrics: {
    errors: string[]
    uptime_seconds: number | null
    cpu_percent: number | null
    load_average: number[] | null
    cpu_freq_ghz: number | null
    gpu_busy_percent: number | null
    memory: {
      used_bytes: number
      total_bytes: number
      percent: number
    } | null
    swap: {
      used_bytes: number
      total_bytes: number
      percent: number
    } | null
    disk: {
      mount: string
      used_bytes: number
      free_bytes: number
      total_bytes: number
      percent: number
    } | null
    temperatures: {
      cpu: MetricTemperature
      gpu: MetricTemperature
      nvme: MetricTemperature
    }
    network: Array<{
      interface: string
      rx_kib_per_s: number | null
      tx_kib_per_s: number | null
    }>
  }
  services: {
    error: string | null
    items: Array<{
      unit: string
      label: string
      state: string | null
      active: boolean | null
      error: string | null
      main_pid?: number | null
      remaining_processes?: number | null
    }>
  }
  checks: {
    error: string | null
    items: Array<{
      key: string
      label: string
      ok: boolean
      detail: string
      error: string | null
    }>
  }
  docker: {
    error: string | null
    containers: Array<{
      name: string
      state: string
      status: string
      health: 'healthy' | 'unhealthy' | 'starting' | null
    }>
    summary: {
      total: number
      running: number
      healthy: number
      unhealthy: number
      stopped: number
    }
  }
  backup: BackupInfo
  backups?: Partial<BackupsInfo>
  opencode_go: OpenCodeGoUsage
  sections: {
    docker: {
      status: SectionStatus
      summary: string
      error: string | null
    }
    dispatcher: {
      status: SectionStatus
      summary: string
      error: string | null
      service_state: string | null
      active_jobs: DispatcherJob[]
      last_job: DispatcherJob | null
      error_count: number
      last_error: { text?: string; at?: number } | null
      last_poll_at: number | null
      last_poll_ok_at: number | null
      last_poll_duration_ms: number | null
      poll_interval_seconds: number | null
      last_project: string | null
      recent_errors: Array<{ text?: string; at?: number }>
      network_error_count: number
      last_network_error: { text?: string; at?: number } | null
      recent_network_errors: Array<{ text?: string; at?: number }>
      consecutive_poll_failures: number
      last_action: { at?: number; text?: string; project?: string } | null
      recent_actions: Array<{ at?: number; text?: string; project?: string }>
    }
    jarvis: {
      status: SectionStatus
      summary: string
      error: string | null
      reminders_count: number | null
      alarm_enabled: boolean | null
      opencode_enabled: boolean | null
    }
    opencode: {
      status: SectionStatus
      summary: string
      error: string | null
      instances: Array<{
        user: string
        unit: string
        state: string | null
        active: boolean | null
        error: string | null
        remaining_processes?: number | null
      }>
    }
    youtrack: {
      status: SectionStatus
      summary: string
      error: string | null
    }
  }
  problems: {
    count: number
    items: Array<{
      source: string
      severity: 'warning' | 'error'
      text: string
    }>
  }
}

const SERVICE_STATES: Record<string, string> = {
  active: 'активен',
  inactive: 'остановлен',
  failed: 'ошибка',
  activating: 'запускается',
  deactivating: 'останавливается',
  unknown: 'неизвестно',
}

const DOCKER_STATES: Record<string, string> = {
  running: 'запущен',
  healthy: 'здоров',
  unhealthy: 'нездоров',
  starting: 'проверка',
  exited: 'остановлен',
  created: 'создан',
  paused: 'приостановлен',
  restarting: 'перезапускается',
  dead: 'остановлен',
}

export function serviceStateText(
  state: string | null | undefined,
  remainingProcesses?: number | null,
): string {
  if (state === 'deactivating' && remainingProcesses && remainingProcesses > 0) {
    return `основной процесс остановлен, осталось процессов: ${remainingProcesses}`
  }
  if (!state) {
    return '—'
  }
  return SERVICE_STATES[state] ?? 'неизвестно'
}

export function dockerStateText(state: string | null | undefined): string {
  if (!state) {
    return '—'
  }
  return DOCKER_STATES[state] ?? 'неизвестно'
}

export function formatBytes(bytes: number): string {
  if (bytes >= 1024 ** 3) {
    return `${(bytes / 1024 ** 3).toFixed(2)} ГиБ`
  }
  if (bytes >= 1024 ** 2) {
    return `${(bytes / 1024 ** 2).toFixed(1)} МиБ`
  }
  const kib = bytes / 1024
  return `${Number.isInteger(kib) ? kib : kib.toFixed(1)} КиБ`
}

export function formatPercent(value: number | null): string {
  return value === null ? '—' : `${value.toFixed(1)}%`
}

export function formatNumber(value: number | null, digits = 1): string {
  return value === null ? '—' : value.toFixed(digits)
}

export function formatUptime(seconds: number | null): string {
  if (seconds === null) {
    return '—'
  }
  const days = Math.floor(seconds / 86400)
  const hours = Math.floor((seconds % 86400) / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  if (days > 0) {
    return `${days} д ${hours} ч ${minutes} м`
  }
  if (hours > 0) {
    return `${hours} ч ${minutes} м`
  }
  return `${minutes} м`
}

const SERVER_TIME_ZONE = 'Asia/Novosibirsk'

const SNAPSHOT_TIME_FORMAT = new Intl.DateTimeFormat('ru-RU', {
  timeZone: SERVER_TIME_ZONE,
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

export function formatTime(iso: string): string {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) {
    return iso
  }
  return date.toLocaleTimeString('ru-RU', {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
    hour12: false,
    timeZone: SERVER_TIME_ZONE,
  })
}

export function formatSnapshotTime(iso: string): string {
  const date = new Date(iso)
  return Number.isNaN(date.getTime()) ? iso : SNAPSHOT_TIME_FORMAT.format(date)
}

export function formatMsTime(ms: number | null): string {
  if (ms === null) {
    return '—'
  }
  return formatTime(new Date(ms).toISOString())
}

export function formatResetIn(iso: string | null | undefined, nowMs: number = Date.now()): string {
  if (!iso) {
    return '—'
  }
  const target = new Date(iso).getTime()
  if (Number.isNaN(target)) {
    return iso
  }
  const diffMs = target - nowMs
  if (diffMs <= 0) {
    return 'скоро'
  }
  const totalMinutes = Math.floor(diffMs / 60_000)
  if (totalMinutes < 60) {
    return `${totalMinutes} мин`
  }
  const totalHours = Math.floor(totalMinutes / 60)
  if (totalHours < 24) {
    const minutes = totalMinutes % 60
    return minutes > 0 ? `${totalHours} ч ${minutes} мин` : `${totalHours} ч`
  }
  const days = Math.floor(totalHours / 24)
  const hours = totalHours % 24
  return hours > 0 ? `${days} дн ${hours} ч` : `${days} дн`
}

export function flagText(value: boolean | null): string {
  if (value === null) {
    return '—'
  }
  return value ? 'вкл' : 'выкл'
}

export function problemTileStatus(
  data: DashboardData,
  extras?: DashboardExtras,
): SectionStatus {
  const items = [...data.problems.items, ...(extras ? sourceProblems(extras) : [])]
  if (items.some((item) => item.severity === 'error')) {
    return 'error'
  }
  if (items.length > 0) {
    return 'warning'
  }
  return 'ok'
}

export function backupItems(data: DashboardData): Array<{ key: string; label: string; backup: BackupInfo }> {
  const labels: Array<[keyof BackupsInfo, string]> = [
    ['postgresql', 'PostgreSQL'],
    ['youtrack', 'YouTrack'],
    ['whisperrig', 'WhisperRig'],
    ['magic_context', 'Magic Context'],
  ]
  const items: Array<{ key: string; label: string; backup: BackupInfo }> = []
  for (const [key, label] of labels) {
    const backup = data.backups?.[key] ?? (key === 'postgresql' ? data.backup : undefined)
    if (backup) {
      items.push({ key, label, backup })
    }
  }
  return items
}

export function serverTileStatus(data: DashboardData): SectionStatus {
  const metrics = data.metrics
  const services = data.services
  const checks = data.checks
  const usage = data.opencode_go
  const accounts = usageAccounts(usage)
  const backups = backupItems(data).map((item) => item.backup)
  if (
    services.error ||
    services.items.some((item) => !item.active || item.error) ||
    checks.items.some((item) => !item.ok)
  ) {
    return 'error'
  }
  if (
    backups.some((backup) => backup.error || backup.status === 'error') ||
    accounts.some((account) => account.meters.some((m) => m.exhausted))
  ) {
    return 'error'
  }
  if (
    metrics.errors.length > 0 ||
    backups.some((backup) => backup.status === 'warning') ||
    accounts.some((account) => Boolean(account.error))
  ) {
    return 'warning'
  }
  return 'ok'
}


export const DISPATCHER_SLOTS = 3

export type StatusTone = 'ok' | 'warn' | 'error' | 'accent' | 'off'

export const ORBIT_ROLES: ReadonlyArray<{ role: string; description: string }> = [
  {
    role: 'analyst',
    description: 'Готовит конкретное ТЗ по короткой задаче и проверяет актуальный код проекта.',
  },
  {
    role: 'developer',
    description:
      'Ведёт разработку задачи: пишет код, запускает проверки и передаёт результат на ревью.',
  },
  {
    role: 'reviewer',
    description:
      'Проверяет изменения агента разработки: читает дифф, ищет регрессии и оставляет замечания.',
  },
  {
    role: 'tester',
    description: 'Выполняет сборку и тесты задачи, фиксирует вердикт PASS или FAIL.',
  },
  {
    role: 'git',
    description: 'Мержит проверенный pull request после зелёных проверок.',
  },
  {
    role: 'acceptance',
    description:
      'Проверяет задачу как заказчик и ручной тестировщик: UI, дизайн, сценарии и эндпоинты.',
  },
  {
    role: 'docs',
    description: 'Обновляет документацию проекта по изменениям задачи и связанные чек-листы.',
  },
  {
    role: 'methodologist',
    description: 'Проверяет причинность, доказательность, фальсификаторы и формулировки.',
  },
  {
    role: 'data_steward',
    description: 'Проверяет лицензии, персональные данные, сроки хранения и провенанс.',
  },
]

const OUTCOME_WORDS: Record<string, string> = {
  success: 'успех',
  ok: 'успех',
  failure: 'ошибка',
  failed: 'ошибка',
  error: 'ошибка',
  timeout: 'таймаут',
  ci_failed: 'проверки не прошли',
  blocked: 'заблокирован',
}

export function formatOutcome(outcome: string | null | undefined): string {
  const text = (outcome ?? '').trim()
  if (!text) {
    return '—'
  }
  return OUTCOME_WORDS[text.toLowerCase()] ?? 'неизвестный исход'
}

export function outcomeTone(outcome: string | null | undefined): StatusTone {
  const text = (outcome ?? '').trim().toLowerCase()
  if (!text) {
    return 'off'
  }
  if (text === 'success' || text === 'ok') {
    return 'ok'
  }
  if (
    text === 'failure' ||
    text === 'failed' ||
    text === 'error' ||
    text === 'timeout' ||
    text === 'ci_failed'
  ) {
    return 'error'
  }
  return 'warn'
}

export function localizeOutcomeWords(text: string): string {
  return text.replace(
    /\b(success|ok|failure|failed|error|timeout|ci_failed|blocked)\b/gi,
    (match) => OUTCOME_WORDS[match.toLowerCase()] ?? match,
  )
}

export function sectionStatusText(status: SectionStatus): string {
  switch (status) {
    case 'ok':
      return 'Норма'
    case 'warning':
      return 'Внимание'
    case 'error':
      return 'Ошибка'
    default:
      return 'Нет данных'
  }
}

export function sectionStatusTone(status: SectionStatus): StatusTone {
  switch (status) {
    case 'ok':
      return 'ok'
    case 'warning':
      return 'warn'
    case 'error':
      return 'error'
    default:
      return 'off'
  }
}

export function plural(n: number, one: string, few: string, many: string): string {
  const abs = Math.abs(n) % 100
  const last = abs % 10
  if (abs > 10 && abs < 20) {
    return `${n} ${many}`
  }
  if (last === 1) {
    return `${n} ${one}`
  }
  if (last >= 2 && last <= 4) {
    return `${n} ${few}`
  }
  return `${n} ${many}`
}

export function formatPercentRu(value: number | null): string {
  if (value === null) {
    return 'нет данных'
  }
  return `${new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(value)}%`
}

export function formatGib(bytes: number | null | undefined): string {
  if (bytes === null || bytes === undefined) {
    return 'нет данных'
  }
  const value = new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(
    bytes / 1024 ** 3,
  )
  return `${value} ГиБ`
}

export function formatElapsedCompact(seconds: number | null): string {
  if (seconds === null) {
    return '—'
  }
  const value = Math.max(0, Math.round(seconds))
  if (value < 60) {
    return `${value} с`
  }
  if (value < 3600) {
    return `${Math.floor(value / 60)} мин ${value % 60} с`
  }
  return `${Math.floor(value / 3600)} ч ${Math.floor((value % 3600) / 60)} мин`
}

export function slotCaption(count: number): string {
  if (count % 10 === 1 && count % 100 !== 11) {
    return 'слот занят из трёх'
  }
  return 'слотов занято из трёх'
}

export function jobText(job: DispatcherJob | null, key: string): string | null {
  if (!job) {
    return null
  }
  const value = job[key]
  if (value === null || value === undefined) {
    return null
  }
  const text = String(value).trim()
  return text || null
}

export function jobTimeValue(job: DispatcherJob | null, key: string): number | null {
  if (!job) {
    return null
  }
  const value = job[key]
  return typeof value === 'number' ? value : null
}

// Причина ожидания для службы в состоянии deactivating: для диспетчера показываем
// активный job (плавная остановка ждёт его завершения), для остальных — общую подпись.
export function serviceStopReason(
  unit: string,
  status: { state?: string | null; remaining_processes?: number | null } | undefined,
  activeJobs: readonly DispatcherJob[],
): string | null {
  if (!status || status.state !== 'deactivating') {
    return null
  }
  if (status.remaining_processes && status.remaining_processes > 0) {
    return null
  }
  if (unit !== 'youtrack-dispatcher') {
    return 'дожидается завершения процессов службы'
  }
  if (activeJobs.length === 0) {
    return 'плавная остановка: ждёт завершения активных задач'
  }
  const first = activeJobs[0]
  const issue = jobText(first, 'issue')
  const role = jobText(first, 'role')
  const agent = jobText(first, 'agent')
  const parts = [issue, role, agent ? `(${agent})` : null].filter(Boolean)
  const more = activeJobs.length > 1 ? ` и ещё ${activeJobs.length - 1}` : ''
  return `плавная остановка: ждёт завершения ${parts.length > 0 ? parts.join(' · ') : 'активной задачи'}${more}`
}

function joinRu(items: string[]): string {
  if (items.length <= 1) {
    return items[0] ?? ''
  }
  return `${items.slice(0, -1).join(', ')} и ${items[items.length - 1]}`
}

function entityStatuses(
  data: DashboardData,
  extras: DashboardExtras,
): Array<{ label: string; status: SectionStatus }> {
  return [
    { label: 'Сервер', status: serverTileStatus(data) },
    { label: 'Docker', status: data.sections.docker.status },
    { label: 'YouTrack', status: extras.youtrackError ? 'error' : data.sections.youtrack.status },
    { label: 'OpenCode', status: extras.opencodeSessionsError ? 'error' : data.sections.opencode.status },
    { label: 'Джарвис', status: data.sections.jarvis.status },
  ]
}

export type ShiftState = {
  title: string
  lede: string
  slotsUsed: number
  slotsFree: number
  slotsCaption: string
}

export function shiftState(data: DashboardData, extras: DashboardExtras = EMPTY_EXTRAS): ShiftState {
  const dispatcher = data.sections.dispatcher
  const activeJobs = dispatcher.active_jobs
  const slotsUsed = activeJobs.length
  const slotsFree = Math.max(0, DISPATCHER_SLOTS - slotsUsed)
  const parts: string[] = []

  let title = 'Агентов нет'
  if (dispatcher.status === 'error' && activeJobs.length === 0) {
    title = 'Диспетчер недоступен'
    parts.push(
      dispatcher.error ? `Диспетчер недоступен: ${dispatcher.error}.` : 'Диспетчер недоступен.',
    )
    parts.push(`Свободно ${slotsFree} из ${DISPATCHER_SLOTS} слотов.`)
  } else if (activeJobs.length > 0) {
    title = 'Смена идёт'
    const jobs = activeJobs
      .map((job) => {
        const issue = jobText(job, 'issue') ?? 'Задача без номера'
        const details = [
          jobText(job, 'role'),
          jobText(job, 'agent'),
          jobText(job, 'user'),
        ].filter((item): item is string => item !== null)
        return `${issue} в работе${details.length ? `: ${details.join(', ')}` : ''}`
      })
      .join('; ')
    parts.push(`${jobs}.`)
  } else {
    parts.push(`Свободно ${slotsFree} из ${DISPATCHER_SLOTS} слотов.`)
  }

  const pollParts: string[] = []
  if (dispatcher.poll_interval_seconds !== null) {
    pollParts.push(
      `Диспетчер опрашивает YouTrack каждые ${new Intl.NumberFormat('ru-RU').format(
        dispatcher.poll_interval_seconds,
      )} с`,
    )
  } else {
    pollParts.push('Диспетчер опрашивает YouTrack')
  }
  pollParts.push(`ошибок ${dispatcher.error_count}`)
  if ((dispatcher.network_error_count ?? 0) > 0) {
    pollParts.push(`сетевых сбоев ${dispatcher.network_error_count}`)
  }
  parts.push(`${pollParts.join(', ')}.`)

  if (activeJobs.length === 0 && dispatcher.last_job) {
    const issue = jobText(dispatcher.last_job, 'issue')
    const role = jobText(dispatcher.last_job, 'role')
    const outcome = formatOutcome(jobText(dispatcher.last_job, 'outcome'))
    if (issue) {
      parts.push(
        `Последний запуск: ${issue}${role ? ` (${role}` : ''}${
          role ? `, ${outcome})` : ''
        }.`,
      )
    }
  }

  const entities = entityStatuses(data, extras)
  const okNames = entities
    .filter((item) => item.status === 'ok')
    .map((item) => item.label)
  const bad = entities.filter((item) => item.status !== 'ok')
  if (bad.length === 0) {
    parts.push(`${joinRu(okNames)} на связи.`)
  } else if (okNames.length > 0) {
    const badText = bad
      .map((item) => `${item.label} — ${sectionStatusText(item.status).toLowerCase()}`)
      .join(', ')
    parts.push(`${joinRu(okNames)} на связи; требуют внимания: ${badText}.`)
  } else {
    const badText = bad
      .map((item) => `${item.label} — ${sectionStatusText(item.status).toLowerCase()}`)
      .join(', ')
    parts.push(`Требуют внимания: ${badText}.`)
  }

  return {
    title,
    lede: parts.join(' '),
    slotsUsed,
    slotsFree,
    slotsCaption: slotCaption(slotsUsed),
  }
}

export type AttentionSummary = {
  count: number
  problems: DashboardData['problems']['items']
  stoppedServices: DashboardData['services']['items']
}

export function sourceProblems(extras: DashboardExtras): DashboardData['problems']['items'] {
  const problems: DashboardData['problems']['items'] = []
  if (extras.opencodeSessionsError) {
    problems.push({
      source: 'opencode',
      severity: 'error',
      text: `OpenCode: ${extras.opencodeSessionsError}`,
    })
  }
  if (extras.youtrackError) {
    problems.push({ source: 'youtrack', severity: 'error', text: `YouTrack: ${extras.youtrackError}` })
  }
  if (extras.notificationsError) {
    problems.push({
      source: 'notifications',
      severity: 'error',
      text: `Уведомления: ${extras.notificationsError}`,
    })
  }
  return problems
}

export function dashboardAttention(
  data: DashboardData,
  extras: DashboardExtras = EMPTY_EXTRAS,
): AttentionSummary {
  const stoppedServices = data.services.items.filter((item) => item.active === false)
  // Проблема остановленной службы уже показана в блоке с кнопкой запуска.
  const prefixes = stoppedServices.flatMap((item) => [
    `Сервис ${item.label}:`,
    `Сервис ${item.label} (`,
  ])
  const problems = [...data.problems.items, ...sourceProblems(extras)].filter(
    (problem) =>
      problem.source !== 'services' || !prefixes.some((prefix) => problem.text.startsWith(prefix)),
  )
  return { count: problems.length + stoppedServices.length, problems, stoppedServices }
}

export type RoleView = {
  role: string
  description: string
  state: 'active' | 'recent' | 'warning' | 'error' | 'idle'
  statusLabel: string
  statusTone: StatusTone
  job: DispatcherJob | null
  lastJob: DispatcherJob | null
}

function outcomeStatusLabel(outcome: string, tone: StatusTone): string {
  const text = outcome.trim().toLowerCase()
  if (!text) {
    return 'Завершён'
  }
  if (text === 'timeout') {
    return 'Таймаут'
  }
  if (text === 'ci_failed') {
    return 'Проверки не прошли'
  }
  if (text === 'blocked') {
    return 'Заблокирован'
  }
  if (tone === 'error') {
    return 'Ошибка'
  }
  return formatOutcome(outcome)
}

export function buildRoleViews(data: DashboardData): RoleView[] {
  const activeJobs = data.sections.dispatcher.active_jobs
  const last = data.sections.dispatcher.last_job
  const known = new Set(ORBIT_ROLES.map((item) => item.role))
  const extraRoles: Array<{ role: string; description: string }> = []
  for (const job of activeJobs) {
    const role = jobText(job, 'role')
    if (role && !known.has(role) && !extraRoles.some((item) => item.role === role)) {
      extraRoles.push({ role, description: 'Роль из орбиты диспетчера.' })
    }
  }

  return [...ORBIT_ROLES, ...extraRoles].map(({ role, description }) => {
    const job = activeJobs.find((item) => jobText(item, 'role') === role) ?? null
    const lastJob = !job && last && jobText(last, 'role') === role ? last : null
    if (job) {
      return {
        role,
        description,
        state: 'active',
        statusLabel: 'В работе',
        statusTone: 'accent',
        job,
        lastJob: null,
      }
    }
    if (lastJob) {
      const outcome = jobText(lastJob, 'outcome') ?? ''
      const tone = outcomeTone(outcome)
      if (tone === 'ok') {
        return {
          role,
          description,
          state: 'recent',
          statusLabel: 'Успех',
          statusTone: 'ok',
          job: null,
          lastJob,
        }
      }
      if (tone === 'error') {
        return {
          role,
          description,
          state: 'error',
          statusLabel: outcomeStatusLabel(outcome, tone),
          statusTone: 'error',
          job: null,
          lastJob,
        }
      }
      return {
        role,
        description,
        state: 'warning',
        statusLabel: outcomeStatusLabel(outcome, tone),
        statusTone: tone === 'warn' ? 'warn' : 'off',
        job: null,
        lastJob,
      }
    }
    return {
      role,
      description,
      state: 'idle',
      statusLabel: 'Нет запусков',
      statusTone: 'off',
      job: null,
      lastJob: null,
    }
  })
}

export function roleContext(view: RoleView): string {
  if (view.job) {
    const issue = jobText(view.job, 'issue')
    const project = jobText(view.job, 'project')
    return `${view.description} Сейчас в работе ${issue ?? 'задача без номера'}${
      project ? ` в проекте ${project}` : ''
    }.`
  }
  if (view.lastJob) {
    const issue = jobText(view.lastJob, 'issue')
    const outcome = formatOutcome(jobText(view.lastJob, 'outcome'))
    return `${view.description} Последний запуск в срезе: ${
      issue ?? 'задача не указана'
    }, ${outcome}.`
  }
  return `${view.description} В текущем срезе запусков этой роли нет; роль свободна.`
}

export type NotificationItem = {
  id: number
  category: string
  kind: string
  severity: string
  title: string
  body: string
  created_at: string
}

// API отдаёт уведомления от новых к старым; сортируем явно, чтобы не зависеть от порядка ответа.
export function latestNotifications<T extends { id: number; created_at: string }>(
  items: readonly T[],
  limit = 5,
): T[] {
  return [...items]
    .sort((a, b) => b.created_at.localeCompare(a.created_at) || b.id - a.id)
    .slice(0, limit)
}

// Ответы в отслеживаемых сессиях (opencode_reply) — не проблемы, в ленту проблем не входят.
export const PROBLEM_NOTIFICATION_CATEGORIES = new Set([
  'service',
  'dispatcher',
  'agent_job',
  'backup',
  'subscription',
  'jarvis',
])

export function isProblemNotification(item: { category?: string }): boolean {
  return typeof item.category === 'string' && PROBLEM_NOTIFICATION_CATEGORIES.has(item.category)
}

export function problemNotifications<T extends { id: number; created_at: string; category?: string }>(
  items: readonly T[],
  limit = 3,
): T[] {
  return latestNotifications(
    items.filter((item) => isProblemNotification(item)),
    limit,
  )
}

// Слияние истории из API с живыми WS-кадрами notification без дублей по id.
export function mergeNotifications<T extends { id: number; created_at: string }>(
  existing: readonly T[],
  incoming: readonly T[],
  limit = 20,
): T[] {
  const byId = new Map<number, T>()
  for (const item of [...existing, ...incoming]) {
    byId.set(item.id, item)
  }
  return latestNotifications([...byId.values()], limit)
}

export type DashboardExtras = {
  opencodeSessionsTotal: number | null
  opencodeSessionsBusy: number | null
  opencodeSessionsError: string | null
  youtrackBoards: number | null
  youtrackMyIssues: number | null
  youtrackError: string | null
  notificationsCount: number | null
  notificationsError: string | null
}

export const EMPTY_EXTRAS: DashboardExtras = {
  opencodeSessionsTotal: null,
  opencodeSessionsBusy: null,
  opencodeSessionsError: null,
  youtrackBoards: null,
  youtrackMyIssues: null,
  youtrackError: null,
  notificationsCount: null,
  notificationsError: null,
}

export type EntitySummary = {
  key: 'server' | 'docker' | 'youtrack' | 'opencode' | 'jarvis' | 'problems'
  name: string
  status: SectionStatus
  tone: StatusTone
  value: string
  meta: string
  error: string | null
}

export function entitySummaries(
  data: DashboardData,
  extras: DashboardExtras = EMPTY_EXTRAS,
): EntitySummary[] {
  const metrics = data.metrics
  const temps = [
    ['CPU', metrics.temperatures.cpu.celsius],
    ['GPU', metrics.temperatures.gpu.celsius],
    ['NVMe', metrics.temperatures.nvme.celsius],
  ] as const
  const tempTexts = temps.flatMap(([label, value]) =>
    value === null ? [] : [`${label} ${value.toFixed(0)} °C`],
  )
  const temperatureText = tempTexts.length ? tempTexts.join(', ') : 'температуры: нет данных'
  const memoryText = metrics.memory
    ? `${formatGib(metrics.memory.used_bytes)} из ${formatGib(metrics.memory.total_bytes)}`
    : 'нет данных'
  const diskText = metrics.disk ? formatPercentRu(metrics.disk.percent) : 'нет данных'
  const serverMeta = [
    `CPU ${formatPercentRu(metrics.cpu_percent)}`,
    `память ${memoryText}`,
    `диск ${diskText}`,
    temperatureText,
  ].join(' · ')
  const serverError = data.services.error ?? metrics.errors[0] ?? null
  const serverStatus = serverTileStatus(data)

  const docker = data.docker
  const dockerStatus: SectionStatus = docker.error ? 'error' : data.sections.docker.status
  const dockerValue = docker.error ? 'нет данных' : `${docker.summary.running} из ${docker.summary.total}`
  const dockerMeta = docker.error
    ? docker.error
    : docker.summary.total === 0
      ? 'контейнеров нет'
      : [
          docker.summary.stopped > 0 ? `остановлено: ${docker.summary.stopped}` : 'запущены',
          docker.summary.unhealthy > 0
            ? `нездоровых: ${docker.summary.unhealthy}`
            : 'unhealthy нет',
        ].join(', ')

  const youtrackStatus: SectionStatus =
    data.sections.youtrack.error || extras.youtrackError
      ? 'error'
      : data.sections.youtrack.status
  const youtrackValue =
    extras.youtrackMyIssues !== null
      ? plural(extras.youtrackMyIssues, 'задача', 'задачи', 'задач')
      : extras.youtrackBoards !== null
        ? plural(extras.youtrackBoards, 'доска', 'доски', 'досок')
        : 'нет данных'
  const youtrackMetaParts: string[] = []
  if (extras.youtrackBoards !== null) {
    youtrackMetaParts.push(`досок: ${extras.youtrackBoards}`)
  }
  if (data.sections.youtrack.summary) {
    youtrackMetaParts.push(data.sections.youtrack.summary)
  }
  if (extras.youtrackError) {
    youtrackMetaParts.push(`ошибка: ${extras.youtrackError}`)
  }
  if (data.sections.youtrack.error) {
    youtrackMetaParts.push(data.sections.youtrack.error)
  }

  const opencodeSection = data.sections.opencode
  const activeInstances = opencodeSection.instances.filter((item) => item.active === true).length
  const totalInstances = opencodeSection.instances.length
  const opencodeStatus: SectionStatus =
    extras.opencodeSessionsError || opencodeSection.error ? 'error' : opencodeSection.status
  const opencodeValue =
    totalInstances > 0 ? `${activeInstances} из ${totalInstances} экземпляров` : 'нет данных'
  const sessionsText =
    extras.opencodeSessionsTotal !== null && extras.opencodeSessionsBusy !== null
      ? `${extras.opencodeSessionsBusy} из ${extras.opencodeSessionsTotal}`
      : 'нет данных'
  const instanceTexts = opencodeSection.instances.map(
    (item) => `${item.user}: ${item.error ?? serviceStateText(item.state, item.remaining_processes)}`,
  )
  const opencodeMetaParts = [`активных сессий: ${sessionsText}`]
  if (extras.opencodeSessionsError) {
    opencodeMetaParts.push(`сессии: ${extras.opencodeSessionsError}`)
  }
  if (instanceTexts.length > 0) {
    opencodeMetaParts.push(instanceTexts.join(', '))
  } else {
    opencodeMetaParts.push('нет данных об экземплярах')
  }
  if (opencodeSection.error) {
    opencodeMetaParts.push(opencodeSection.error)
  }

  const jarvis = data.sections.jarvis
  const jarvisValue =
    jarvis.alarm_enabled === null
      ? 'нет данных'
      : jarvis.alarm_enabled
        ? 'Будильник вкл'
        : 'Будильник выкл'
  const jarvisMeta = [
    `напоминаний: ${jarvis.reminders_count ?? 'нет данных'}`,
    `OpenCode: ${flagText(jarvis.opencode_enabled)}`,
    jarvis.summary,
    jarvis.error,
  ]
    .filter(Boolean)
    .join(' · ')

  const sourceIssues = sourceProblems(extras)
  const problemsStatus = problemTileStatus(data, extras)
  const problemCount = data.problems.count + sourceIssues.length
  const notificationsCount = extras.notificationsCount
  const problemsMetaParts: string[] = []
  if (problemCount === 0 && (notificationsCount === null || notificationsCount === 0)) {
    problemsMetaParts.push('активных проблем и уведомлений нет')
  } else {
    problemsMetaParts.push(`проблем: ${problemCount}`)
    if (notificationsCount !== null) {
      problemsMetaParts.push(`последних уведомлений: ${notificationsCount}`)
    }
  }
  for (const issue of sourceIssues) {
    problemsMetaParts.push(issue.text)
  }

  return [
    {
      key: 'server',
      name: 'Сервер',
      status: serverStatus,
      tone: sectionStatusTone(serverStatus),
      value: metrics.uptime_seconds === null ? 'нет данных' : formatUptime(metrics.uptime_seconds),
      meta: serverMeta,
      error: serverError,
    },
    {
      key: 'docker',
      name: 'Docker',
      status: dockerStatus,
      tone: sectionStatusTone(dockerStatus),
      value: dockerValue,
      meta: dockerMeta,
      error: docker.error,
    },
    {
      key: 'youtrack',
      name: 'YouTrack',
      status: youtrackStatus,
      tone: sectionStatusTone(youtrackStatus),
      value: youtrackValue,
      meta: youtrackMetaParts.join(' · ') || 'нет данных',
      error: data.sections.youtrack.error ?? extras.youtrackError,
    },
    {
      key: 'opencode',
      name: 'OpenCode',
      status: opencodeStatus,
      tone: sectionStatusTone(opencodeStatus),
      value: opencodeValue,
      meta: opencodeMetaParts.join(' · '),
      error: opencodeSection.error ?? extras.opencodeSessionsError,
    },
    {
      key: 'jarvis',
      name: 'Джарвис',
      status: jarvis.status,
      tone: sectionStatusTone(jarvis.status),
      value: jarvisValue,
      meta: jarvisMeta,
      error: jarvis.error,
    },
    {
      key: 'problems',
      name: 'Проблемы',
      status: problemsStatus,
      tone: sectionStatusTone(problemsStatus),
      value: String(problemCount),
      meta: problemsMetaParts.join(' · '),
      error: extras.notificationsError || sourceIssues[0]?.text || null,
    },
  ]
}
