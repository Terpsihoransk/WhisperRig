import { useCallback, useEffect, useState } from 'react'
import { ApiError, apiFetch } from './api'
import { ConfirmDialog, DangerZone, ErrorState, LoadingState, QuietStatus, SectionHero, SelectField } from './ui'
import {
  backupItems,
  formatBytes,
  formatNumber,
  formatPercent,
  formatResetIn,
  formatTime,
  formatUptime,
  serviceStateText,
  serviceStopReason,
  usageAccounts,
} from './dashboard'
import type { DashboardData, OpenCodeGoAccount, UsageMeter } from './dashboard'
import type {
  ActionResult,
  AuditItem,
  AuditResponse,
  Confirmation,
  LogsResponse,
  ServerCatalog,
} from './server'

const LOG_LINE_OPTIONS = [100, 200, 500] as const
const DEFAULT_LOG_UNIT = 'youtrack-dispatcher'

const SERVICE_ACTION_VERBS: Record<string, string> = {
  'service.start': 'Запустить',
  'service.stop': 'Остановить',
  'service.restart': 'Перезапустить',
}

type GaugeTone = 'ok' | 'warn' | 'error' | 'off'

export type { GaugeTone }

type DialogState = {
  action: string
  label: string
  unit: string | null
  description: string
}

const RESULT_LABELS: Record<string, string> = {
  success: 'успешно',
  error: 'ошибка',
  action_not_allowed: 'действие вне белого списка',
  unit_not_allowed: 'сервис вне белого списка',
  unit_required: 'не указан сервис',
  container_not_allowed: 'контейнер вне белого списка',
  container_required: 'не указан контейнер',
  docker_unavailable: 'Docker недоступен',
  log_not_allowed: 'недопустимое имя лога',
  log_not_found: 'лог не найден',
  unexpected_unit: 'лишний параметр',
  unexpected_container: 'лишний параметр',
  confirmation_not_found: 'подтверждение не найдено',
  confirmation_expired: 'срок подтверждения истёк',
  confirmation_user_mismatch: 'подтверждение другого пользователя',
  confirm_word_invalid: 'неверное слово подтверждения',
}

const EVENT_LABELS: Record<string, string> = {
  action_requested: 'Запрошено',
  action_executed: 'Выполнено',
  action_refused: 'Отклонено',
  logs_refused: 'Логи отклонены',
}

function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof ApiError || err instanceof Error) {
    return err.message || fallback
  }
  return fallback
}

function actionName(catalog: ServerCatalog | null, action: string | null): string {
  if (!action) {
    return '—'
  }
  const operation = catalog?.action_labels?.[action]
  if (operation) {
    return operation
  }
  const service = catalog?.service_actions.find((item) => item.action === action)
  if (service) {
    return service.label
  }
  const docker = catalog?.docker_actions.find((item) => item.action === action)
  if (docker) {
    return docker.label
  }
  if (catalog?.cleanup.action === action) {
    return catalog.cleanup.label
  }
  if (catalog?.reboot.action === action) {
    return catalog.reboot.label
  }
  return action
}

function unitName(catalog: ServerCatalog | null, unit: string | null): string {
  if (!unit) {
    return '—'
  }
  return catalog?.units.find((item) => item.unit === unit)?.label ?? unit
}

function auditResultText(item: AuditItem): string {
  if (item.event === 'action_executed') {
    return item.result === 'success' ? 'успешно' : 'ошибка'
  }
  if (item.event === 'action_requested') {
    return 'ожидает подтверждения'
  }
  if (item.event === 'logs_refused') {
    if (item.action === 'logs.read' && item.result === 'unit_not_allowed') {
      return 'сервис вне белого списка'
    }
    if (item.action === 'docker.logs' && item.result === 'container_not_allowed') {
      return 'контейнер вне белого списка'
    }
  }
  return RESULT_LABELS[item.result ?? ''] ?? item.result ?? '—'
}

function auditTitle(item: AuditItem, catalog: ServerCatalog | null): string {
  const base = EVENT_LABELS[item.event] ?? item.event
  const logName = typeof item.details.log === 'string' ? item.details.log : null
  if (item.event === 'logs_refused') {
    if (item.container) {
      return `Отклонён просмотр логов контейнера ${item.container}`
    }
    if (logName) {
      return `Отклонён просмотр логов запуска ${logName}`
    }
    return `Отклонён просмотр логов: ${unitName(catalog, item.unit)}`
  }
  if (item.action === 'logs.read' || item.action === 'dispatcher.logs') {
    const target = item.container
      ? `контейнера ${item.container}`
      : logName
        ? `запуска ${logName}`
        : unitName(catalog, item.unit)
    return `${base}: логи ${target}`
  }
  const target = item.container
    ? `контейнер ${item.container}`
    : item.unit
      ? unitName(catalog, item.unit)
      : ''
  return `${base}: ${actionName(catalog, item.action)}${target ? ` · ${target}` : ''}`
}

function sectionTone(status: string | null | undefined, hasError = false): GaugeTone {
  if (hasError || status === 'error') {
    return 'error'
  }
  if (status === 'warning') {
    return 'warn'
  }
  if (status === 'ok') {
    return 'ok'
  }
  return 'off'
}

function statusWord(tone: GaugeTone): string {
  switch (tone) {
    case 'ok':
      return 'Норма'
    case 'warn':
      return 'Внимание'
    case 'error':
      return 'Ошибка'
    default:
      return 'Нет данных'
  }
}

function usageAccountBadge(account: OpenCodeGoAccount): { tone: GaugeTone; label: string } {
  if (account.error) {
    return { tone: 'error', label: 'Ошибка' }
  }
  if (account.meters.some((meter) => meter.exhausted)) {
    return { tone: 'error', label: 'Исчерпан' }
  }
  if (account.meters.length === 0) {
    return { tone: 'off', label: 'Нет данных' }
  }
  if (account.meters.some((meter) => meter.used_percent >= 90)) {
    return { tone: 'warn', label: 'Внимание' }
  }
  return { tone: 'ok', label: 'Норма' }
}

function usageMeterTone(meter: UsageMeter): GaugeTone {
  if (meter.exhausted || meter.used_percent >= 100) {
    return 'error'
  }
  if (meter.used_percent >= 90) {
    return 'warn'
  }
  return 'ok'
}

function usageAmountText(meter: UsageMeter): string {
  if (typeof meter.used_usd !== 'number' || typeof meter.limit_usd !== 'number') {
    return ''
  }
  return `$${meter.used_usd.toFixed(2)} из $${meter.limit_usd.toFixed(2)}`
}

function metricTone(value: number | null, warn: number, error: number): GaugeTone {
  if (value === null) {
    return 'off'
  }
  if (value >= error) {
    return 'error'
  }
  if (value >= warn) {
    return 'warn'
  }
  return 'ok'
}

function splitBytes(bytes: number): { value: string; unit: string } {
  if (bytes >= 1024 ** 3) {
    return {
      value: new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(bytes / 1024 ** 3),
      unit: 'ГиБ',
    }
  }
  if (bytes >= 1024 ** 2) {
    return {
      value: new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(bytes / 1024 ** 2),
      unit: 'МиБ',
    }
  }
  return {
    value: new Intl.NumberFormat('ru-RU', { maximumFractionDigits: 1 }).format(bytes / 1024),
    unit: 'КиБ',
  }
}

function formatCelsius(value: number | null): string {
  return value === null ? '—' : `${value.toFixed(0)} °C`
}

export function Gauge({
  title,
  value,
  unit,
  caption,
  percent,
  tone,
  ariaLabel,
}: {
  title: string
  value: string
  unit: string
  caption: string
  percent: number | null
  tone: GaugeTone
  ariaLabel: string
}) {
  const clamped = percent === null ? 0 : Math.max(0, Math.min(100, percent))
  const angle = (150 + (clamped / 100) * 240) * (Math.PI / 180)
  const needleX = 110 + 62 * Math.cos(angle)
  const needleY = 100 + 62 * Math.sin(angle)
  const arc = 'M42.5 139 A78 78 0 1 1 177.5 139'

  return (
    <figure className={`gauge-card gauge-card--${tone}`} role="img" aria-label={ariaLabel}>
      <svg className="gauge-svg" viewBox="0 0 220 160" aria-hidden="true">
        <path className="g-track" d={arc} />
        {clamped > 0 && (
          <path
            className="g-value"
            d={arc}
            pathLength={100}
            strokeDasharray={`${clamped} 100`}
          />
        )}
        <path
          className="g-tick"
          d="M35.5 143 L28.6 147 M35.5 57 L28.6 53 M110 14 L110 6 M184.5 57 L191.4 53 M184.5 143 L191.4 147"
        />
        <line className="g-needle" x1="110" y1="100" x2={needleX} y2={needleY} />
        <circle className="g-hub" cx="110" cy="100" r="5" />
        <text className="g-num" x="110" y="128" textAnchor="middle">
          {value}
        </text>
        <text className="g-unit" x="110" y="144" textAnchor="middle">
          {unit}
        </text>
      </svg>
      <figcaption>
        <span className="gauge-title">{title}</span>
        <span className="gauge-cap">{caption}</span>
        <span className={`badge badge--${tone}`}>{statusWord(tone)}</span>
      </figcaption>
    </figure>
  )
}

export function MetricCell({ value, label }: { value: string; label: string }) {
  return (
    <div className="metric-cell">
      <span className="metric-cell__value">{value}</span>
      <span className="metric-cell__label">{label}</span>
    </div>
  )
}

function ServerGauges({ data }: { data: DashboardData }) {
  const { metrics } = data
  const memory = metrics.memory
  const disk = metrics.disk
  const swap = metrics.swap
  const cpuTemp = metrics.temperatures.cpu.celsius
  const gpuTemp = metrics.temperatures.gpu.celsius
  const nvmeTemp = metrics.temperatures.nvme.celsius

  const memoryTone = metricTone(memory?.percent ?? null, 80, 90)
  const diskTone = metricTone(disk?.percent ?? null, 80, 90)
  const cpuTone = metricTone(cpuTemp, 70, 85)

  const memoryUsed = memory ? splitBytes(memory.used_bytes) : null
  const memoryTotal = memory ? splitBytes(memory.total_bytes) : null
  const memoryCaption = memory
    ? `свободно ${formatBytes(Math.max(0, memory.total_bytes - memory.used_bytes))} · подкачка ${
        swap ? `${formatBytes(swap.used_bytes)} из ${formatBytes(swap.total_bytes)}` : '—'
      }`
    : 'Метрика памяти недоступна'

  const diskUsed = disk ? splitBytes(disk.used_bytes) : null
  const diskTotal = disk ? splitBytes(disk.total_bytes) : null
  const diskCaption = disk
    ? `свободно ${formatBytes(disk.free_bytes)} · занято ${formatPercent(disk.percent)}`
    : 'Метрика диска недоступна'

  const cpuCaption =
    cpuTemp === null
      ? 'Датчик температуры недоступен'
      : `видеокарта ${formatCelsius(gpuTemp)} · NVMe ${formatCelsius(nvmeTemp)}`

  const load = metrics.load_average
    ? metrics.load_average.map((item) => item.toFixed(2)).join(' / ')
    : '—'

  return (
    <section className="panel metrics-panel" aria-labelledby="server-gauges-title">
      <div className="panel__head">
        <h2 className="panel__title" id="server-gauges-title">Приборы</h2>
        <span className="panel__meta">Живые значения из дашборда · шкалы 0–100% и 0–100 °C, время UTC+7</span>
      </div>
      <div className="gauges">
          <Gauge
            title="Память"
            value={memoryUsed?.value ?? '—'}
            unit={memoryUsed && memoryTotal ? `${memoryUsed.unit} из ${memoryTotal.value} ${memoryTotal.unit}` : 'нет данных'}
            caption={memoryCaption}
            percent={memory?.percent ?? null}
            tone={memoryTone}
            ariaLabel={
              memory
                ? `Память: ${statusWord(memoryTone)}, занято ${formatBytes(memory.used_bytes)} из ${formatBytes(memory.total_bytes)}, ${formatPercent(memory.percent)}; ${memoryCaption}`
                : 'Память: нет данных'
            }
          />
          <Gauge
            title="Диск"
            value={diskUsed?.value ?? '—'}
            unit={diskUsed && diskTotal ? `${diskUsed.unit} из ${diskTotal.value} ${diskTotal.unit}` : 'нет данных'}
            caption={diskCaption}
            percent={disk?.percent ?? null}
            tone={diskTone}
            ariaLabel={
              disk
                ? `Диск ${disk.mount}: ${statusWord(diskTone)}, занято ${formatBytes(disk.used_bytes)} из ${formatBytes(disk.total_bytes)}, ${formatPercent(disk.percent)}; ${diskCaption}`
                : 'Диск: нет данных'
            }
          />
          <Gauge
            title="Температура CPU"
            value={cpuTemp === null ? '—' : formatNumber(cpuTemp, 0)}
            unit="°C · шкала 0–100"
            caption={cpuCaption}
            percent={cpuTemp}
            tone={cpuTone}
            ariaLabel={
              cpuTemp === null
                ? 'Температура CPU: нет данных'
                : `Температура CPU: ${statusWord(cpuTone)}, ${formatNumber(cpuTemp, 1)} °C; видеокарта ${formatCelsius(gpuTemp)}, NVMe ${formatCelsius(nvmeTemp)}`
            }
          />
      </div>
      <div className="metric-strip" aria-label="Текущие показатели сервера">
        <MetricCell value={load} label="нагрузка за 1, 5 и 15 мин" />
        <MetricCell
          value={metrics.gpu_busy_percent === null ? '—' : `${metrics.gpu_busy_percent}%`}
          label={`загрузка GPU${gpuTemp === null ? '' : `, ${formatCelsius(gpuTemp)}`}`}
        />
        <MetricCell
          value={swap ? `${formatBytes(swap.used_bytes)} из ${formatBytes(swap.total_bytes)}` : '—'}
          label="подкачка"
        />
        <MetricCell value={formatUptime(metrics.uptime_seconds)} label="uptime сервера" />
        <MetricCell
          value={metrics.cpu_freq_ghz === null ? '—' : `${metrics.cpu_freq_ghz.toFixed(2)} GHz`}
          label="частота CPU"
        />
        {metrics.network.map((item) => (
          <MetricCell
            key={item.interface}
            value={`↓ ${formatNumber(item.rx_kib_per_s)} · ↑ ${formatNumber(item.tx_kib_per_s)} KiB/s`}
            label={`сеть ${item.interface}`}
          />
        ))}
      </div>
      {metrics.errors.length > 0 && (
        <p className="tile-error" role="alert">
          Нет части метрик: {metrics.errors.join('; ')}
        </p>
      )}
    </section>
  )
}

function serviceBadge(
  status: DashboardData['services']['items'][number] | undefined,
): { tone: GaugeTone; label: string; desc: string } {
  if (!status) {
    return { tone: 'off', label: 'Нет данных', desc: 'нет данных' }
  }
  const stateText = serviceStateText(status.state, status.remaining_processes)
  const desc = status.error ? `${stateText} · ${status.error}` : stateText
  if (status.error) {
    return { tone: 'error', label: 'Ошибка', desc }
  }
  if (status.state === 'active') {
    return { tone: 'ok', label: 'Активна', desc }
  }
  if (status.state === 'activating' || status.state === 'reloading') {
    return { tone: 'warn', label: 'Запускается', desc }
  }
  if (status.state === 'deactivating') {
    if (status.remaining_processes && status.remaining_processes > 0) {
      return {
        tone: 'warn',
        label: `Остановлен, осталось процессов: ${status.remaining_processes}`,
        desc,
      }
    }
    return { tone: 'warn', label: 'Останавливается', desc }
  }
  if (status.state === 'inactive' || status.state === 'dead') {
    return { tone: 'off', label: 'Остановлена', desc }
  }
  return { tone: 'error', label: 'Ошибка', desc }
}

const SERVER_LEDE =
  'Метрики сервера, службы и действия из белого списка. Опасные операции требуют подтверждения и пишутся в журнал.'

export function ServerPage({
  dashboard,
  dashboardLoading,
  dashboardError,
  onRefresh,
  lede = SERVER_LEDE,
}: {
  dashboard: DashboardData | null
  dashboardLoading: boolean
  dashboardError: string
  onRefresh: () => void
  lede?: string
}) {
  const [catalog, setCatalog] = useState<ServerCatalog | null>(null)
  const [catalogError, setCatalogError] = useState('')
  const [dialog, setDialog] = useState<DialogState | null>(null)
  const [pending, setPending] = useState<Confirmation | null>(null)
  const [busy, setBusy] = useState(false)
  const [actionError, setActionError] = useState('')
  const [actionResult, setActionResult] = useState<{ ok: boolean; message: string } | null>(null)
  const [logUnit, setLogUnit] = useState(DEFAULT_LOG_UNIT)
  const [logLineCount, setLogLineCount] = useState<number>(200)
  const [logs, setLogs] = useState<LogsResponse | null>(null)
  const [logsLoading, setLogsLoading] = useState(false)
  const [audit, setAudit] = useState<AuditItem[]>([])
  const [auditError, setAuditError] = useState('')
  const [auditLoading, setAuditLoading] = useState(true)
  const [auditLoaded, setAuditLoaded] = useState(false)

  const loadAudit = useCallback(async () => {
    setAuditLoading(true)
    try {
      const data = await apiFetch<AuditResponse>('/api/v1/server/audit?limit=50')
      setAudit(data.items)
      setAuditError('')
      setAuditLoaded(true)
    } catch (err) {
      setAuditError(errorMessage(err, 'Не удалось загрузить журнал действий'))
    } finally {
      setAuditLoading(false)
    }
  }, [])

  const loadLogs = useCallback(async (unit: string, lines: number) => {
    if (!unit) {
      return
    }
    setLogsLoading(true)
    try {
      const data = await apiFetch<LogsResponse>(
        `/api/v1/server/logs?unit=${encodeURIComponent(unit)}&lines=${lines}`,
      )
      setLogs(data)
    } catch (err) {
      setLogs({ unit, label: unit, lines: [], error: errorMessage(err, 'Не удалось получить логи') })
    } finally {
      setLogsLoading(false)
    }
  }, [])

  const loadCatalog = useCallback(async () => {
    try {
      const data = await apiFetch<ServerCatalog>('/api/v1/server/actions')
      setCatalog(data)
      setCatalogError('')
    } catch (err) {
      setCatalogError(errorMessage(err, 'Не удалось загрузить список действий'))
    }
  }, [])

  useEffect(() => {
    // Начальная загрузка каталога действий, журнала и логов выбранного юнита.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadCatalog()
    void loadAudit()
    void loadLogs(DEFAULT_LOG_UNIT, 200)
  }, [loadCatalog, loadAudit, loadLogs])

  function openAction(action: string, label: string, unit: string | null, description: string) {
    setActionError('')
    setActionResult(null)
    setDialog({ action, label, unit, description })
  }

  function requestServiceAction(action: string, unit: string, unitLabel: string) {
    const verb = SERVICE_ACTION_VERBS[action] ?? action
    const selfRestart =
      unit === 'whisperrig'
        ? ' Панель перезапустит службу сама: страница может на несколько секунд стать недоступна.'
        : ''
    const stopDispatcher =
      action === 'service.stop' && unit === 'youtrack-dispatcher'
        ? ' Если сейчас выполняется задача, диспетчер дождётся её завершения — остановка может занять до 60 минут.'
        : ''
    openAction(
      action,
      `${verb} службу`,
      unit,
      `${verb} службу «${unitLabel}» (${unit}.service)? Действие входит в белый список, требует подтверждения и записывается в журнал.${selfRestart}${stopDispatcher}`,
    )
  }

  async function requestConfirmation() {
    if (!dialog) {
      return
    }
    setBusy(true)
    setActionError('')
    setActionResult(null)
    try {
      const body: { action: string; unit?: string } = { action: dialog.action }
      if (dialog.unit) {
        body.unit = dialog.unit
      }
      const data = await apiFetch<Confirmation>('/api/v1/server/actions/request', {
        method: 'POST',
        body: JSON.stringify(body),
      })
      setPending(data)
      setDialog(null)
      void loadAudit()
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось запросить подтверждение'))
      setDialog(null)
      void loadAudit()
    } finally {
      setBusy(false)
    }
  }

  async function confirmAction(word: string) {
    if (!pending) {
      return
    }
    setBusy(true)
    setActionError('')
    try {
      const body: { confirmation_id: string; word?: string } = {
        confirmation_id: pending.confirmation_id,
      }
      if (pending.requires_word) {
        body.word = word
      }
      const result = await apiFetch<ActionResult>('/api/v1/server/actions/confirm', {
        method: 'POST',
        body: JSON.stringify(body),
      })
      setActionResult({ ok: result.status === 'ok', message: result.message })
      setPending(null)
      onRefresh()
      void loadAudit()
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось выполнить действие'))
      setPending(null)
      void loadAudit()
    } finally {
      setBusy(false)
    }
  }

  const serviceStates = new Map(dashboard?.services.items.map((item) => [item.unit, item]) ?? [])
  const activeJobs = dashboard?.sections.dispatcher.active_jobs ?? []
  const serviceRows: Array<{
    unit: string
    label: string
    allowed: boolean
    restartOnly: boolean
  }> = []
  const seenUnits = new Set<string>()
  for (const unit of catalog?.units ?? []) {
    serviceRows.push({ unit: unit.unit, label: unit.label, allowed: true, restartOnly: false })
    seenUnits.add(unit.unit)
  }
  for (const unit of catalog?.restart_only_units ?? []) {
    if (!seenUnits.has(unit.unit)) {
      serviceRows.push({ unit: unit.unit, label: unit.label, allowed: false, restartOnly: true })
      seenUnits.add(unit.unit)
    }
  }
  for (const item of dashboard?.services.items ?? []) {
    if (!seenUnits.has(item.unit)) {
      serviceRows.push({
        unit: item.unit,
        label: item.label,
        allowed: false,
        restartOnly: false,
      })
      seenUnits.add(item.unit)
    }
  }
  const activeServices = (dashboard?.services.items ?? []).filter((item) => item.active === true).length
  const totalServices = dashboard?.services.items.length ?? 0
  const auditByUnit = catalog?.log_units ?? []
  const stoppingDispatcher =
    pending?.action === 'service.stop' && pending.unit === 'youtrack-dispatcher'

  return (
    <div className="server-page">
      <SectionHero
        title="Сервер"
        lede={lede}
        metric={
          dashboard && totalServices > 0
            ? {
                value: (
                  <>
                    {activeServices}
                    <small>/{totalServices}</small>
                  </>
                ),
                label: 'служб активно',
                ariaLabel: `${activeServices} из ${totalServices} служб активны`,
              }
            : undefined
        }
        actions={
          <>
            <button
              type="button"
              className="btn btn--primary"
              onClick={onRefresh}
              disabled={dashboardLoading || busy}
            >
              {dashboardLoading ? 'Обновляем…' : 'Обновить'}
            </button>
            {catalog && (
              <button
                type="button"
                className="btn"
                disabled={busy}
                onClick={() =>
                  openAction(
                    catalog.cleanup.action,
                    'Убрать мусор?',
                    null,
                    'Уборка пройдёт только по белому списку: временные каталоги, кэши пакетов и неиспользуемые образы Docker. Файлы проектов и базы данных не затрагиваются.',
                  )
                }
              >
                {catalog.cleanup.label}
              </button>
            )}
          </>
        }
      />
      {actionError && (
        <p className="banner banner--error" role="alert">
          <span className="banner__text">{actionError}</span>
        </p>
      )}
      {actionResult && (
        <p
          className={actionResult.ok ? 'banner banner--ok' : 'banner banner--error'}
          role="status"
        >
          <span className="banner__text">{actionResult.message}</span>
        </p>
      )}

      {dashboardError && (
        <p className="banner banner--error" role="alert">
          <span className="banner__text">{dashboardError}</span>
        </p>
      )}

      {dashboardLoading && !dashboard ? (
        <section className="panel">
          <LoadingState label="Загрузка метрик и служб сервера…" />
        </section>
      ) : dashboard ? (
        <ServerGauges data={dashboard} />
      ) : (
        <section className="panel">
          <ErrorState
            title="Нет данных сервера"
            text={dashboardError || 'Снимок дашборда ещё не получен.'}
            actionLabel="Повторить"
            onAction={onRefresh}
            busy={dashboardLoading}
          />
        </section>
      )}

      <div className="grid-2">
        <div className="main-stack">
          <section className="panel" aria-labelledby="subscription-title">
            <div className="panel__head">
              <h2 className="panel__title" id="subscription-title">
                Подписка
              </h2>
              <span className="panel__meta">OpenCode Go · только чтение</span>
            </div>
            {dashboard ? (
              <ul className="data-list">
                {usageAccounts(dashboard.opencode_go).map((account, index) => {
                  const badge = usageAccountBadge(account)
                  const name = account.label || account.plan || 'OpenCode Go'
                  return (
                    <li className="data-row data-row--usage" key={account.id ?? `${name}-${index}`}>
                      <div className="usage-account">
                        <div className="usage-account__head">
                          <span className="data-row__main">
                            <span>{name}</span>
                            {account.plan && account.plan !== name && (
                              <span className="data-row__meta">{account.plan}</span>
                            )}
                          </span>
                          <span className={`badge badge--${badge.tone}`}>{badge.label}</span>
                        </div>
                        {account.error ? (
                          <p className="tile-error" role="alert">
                            {account.error}
                          </p>
                        ) : account.meters.length > 0 ? (
                          <div className="usage-meters">
                            {account.meters.map((meter) => {
                              const tone = usageMeterTone(meter)
                              const amount = usageAmountText(meter)
                              return (
                                <div className="usage-meter" key={meter.key}>
                                  <div className="usage-meter__head">
                                    <span>{meter.label}</span>
                                    <span className="usage-meter__value">
                                      {meter.used_percent}%{amount ? ` · ${amount}` : ''}
                                    </span>
                                  </div>
                                  <div
                                    className="usage-meter__track"
                                    role="progressbar"
                                    aria-label={`${name}: ${meter.label}`}
                                    aria-valuemin={0}
                                    aria-valuemax={100}
                                    aria-valuenow={meter.used_percent}
                                  >
                                    <span
                                      className={`usage-meter__fill usage-meter__fill--${tone}`}
                                      style={{
                                        width: `${Math.min(100, Math.max(0, meter.used_percent))}%`,
                                      }}
                                    />
                                  </div>
                                  {meter.resets_at && (
                                    <span className="usage-meter__reset">
                                      Сброс через {formatResetIn(meter.resets_at)}
                                    </span>
                                  )}
                                </div>
                              )
                            })}
                          </div>
                        ) : (
                          <span className="muted">{account.note ?? '—'}</span>
                        )}
                      </div>
                    </li>
                  )
                })}
              </ul>
            ) : (
              <p className="muted">Нет данных снимка.</p>
            )}
            <p className="field__hint">
              Лимиты обновляются раз в 2 минуты; ключи аккаунтов не показываются.
            </p>
          </section>

          <section className="panel" aria-labelledby="services-title">
          <div className="panel__head">
            <h2 className="panel__title" id="services-title">
              Службы
            </h2>
            <span className="panel__meta">
              {dashboard && totalServices > 0
                ? `systemctl --user · ${activeServices} из ${totalServices} активны`
                : 'systemctl --user · белый список'}
            </span>
          </div>
          {catalogError && (
            <p className="tile-error" role="alert">
              {catalogError}
            </p>
          )}
          {serviceRows.length === 0 ? (
            dashboardLoading ? (
              <p className="muted">Загрузка списка служб…</p>
            ) : (
              <p className="muted">Службы недоступны.</p>
            )
          ) : (
            <ul className="svc-list">
              {serviceRows.map((row) => {
                const status = serviceStates.get(row.unit)
                const badge = serviceBadge(status)
                const waitReason = serviceStopReason(row.unit, status, activeJobs)
                const checked = status?.state === 'active'
                return (
                  <li className="svc-row" key={row.unit}>
                    <span className="svc-row__id">
                      <span>
                        <span className="svc-name">{row.unit}</span>
                        <span className="svc-desc">
                          {row.label}
                          {status?.error ? ` · ${status.error}` : ''}
                          {waitReason ? ` · ${waitReason}` : ''}
                        </span>
                      </span>
                    </span>
                    <span className="svc-row__controls">
                      <QuietStatus tone={badge.tone}>{badge.label}</QuietStatus>
                      <button
                        type="button"
                        className="switch"
                        role="switch"
                        aria-checked={checked}
                        aria-label={
                          row.allowed
                            ? `${checked ? 'Остановить' : 'Запустить'} службу ${row.label}`
                            : row.restartOnly
                              ? `Запуск и остановка службы ${row.label} из панели недоступны; доступен только перезапуск`
                              : `Служба ${row.label} вне белого списка`
                        }
                        disabled={!row.allowed || busy}
                        onClick={() =>
                          requestServiceAction(
                            checked ? 'service.stop' : 'service.start',
                            row.unit,
                            row.label,
                          )
                        }
                      >
                        <span className="switch__track">
                          <span className="switch__thumb" />
                        </span>
                      </button>
                      {(row.allowed || row.restartOnly) && (
                        <button
                          type="button"
                          className="btn btn--ghost"
                          disabled={busy}
                          onClick={() =>
                            requestServiceAction('service.restart', row.unit, row.label)
                          }
                        >
                          Перезапустить
                        </button>
                      )}
                    </span>
                  </li>
                )
              })}
            </ul>
          )}
          {catalog && (
            <p className="field__hint">
              Действия доступны только для служб из белого списка; запрос, результат и отказ
              записываются в журнал аудита.
            </p>
          )}
        </section>
        </div>

        <div className="side-stack">
          <section className="panel" aria-labelledby="white-title">
            <div className="panel__head">
              <h2 className="panel__title" id="white-title">
                Белый список действий
              </h2>
              <span className="panel__meta">подтверждение и аудит</span>
            </div>
            <ul className="data-list">
              <li className="data-row">
                <span className="data-row__main">Запуск, остановка и перезапуск шести служб и перезапуск WhisperRig</span>
              </li>
              <li className="data-row">
                <span className="data-row__main">Старт, стоп и перезапуск контейнеров</span>
              </li>
              <li className="data-row">
                <span className="data-row__main">Уборка мусора по белому списку</span>
              </li>
              <li className="data-row">
                <span className="data-row__main">Отложенная перезагрузка сервера</span>
              </li>
              <li className="data-row">
                <span className="data-row__main">Чтение журналов и логов</span>
              </li>
            </ul>
            <p className="field__hint">
              Операции вне белого списка недоступны; повторная перезагрузка требует ввода слова
              подтверждения.
            </p>
          </section>

          <section className="panel" aria-labelledby="backup-title">
            <div className="panel__head">
              <h2 className="panel__title" id="backup-title">
                Бэкапы
              </h2>
              <span className="panel__meta">только чтение</span>
            </div>
            {dashboard ? (
              <ul className="data-list">
                {backupItems(dashboard).map(({ key, label, backup }) => {
                  const tone = sectionTone(backup.status, Boolean(backup.error))
                  return (
                    <li className="data-row" key={key}>
                      <span className="data-row__main">
                        <span>Бэкап {label}</span>
                        <span className={`badge badge--${tone}`}>{statusWord(tone)}</span>
                      </span>
                      <span className="data-row__end">
                        {backup.error ?? backup.detail ?? '—'}
                      </span>
                    </li>
                  )
                })}
              </ul>
            ) : (
              <p className="muted">Нет данных снимка.</p>
            )}
          </section>
        </div>
      </div>

      <section className="panel" aria-labelledby="logs-title">
        <div className="panel__head">
          <h2 className="panel__title" id="logs-title">
            Логи сервиса
          </h2>
          <span className="panel__meta">journalctl --user</span>
        </div>
        <div className="logs-controls">
          <SelectField
            label="Сервис"
            value={logUnit}
            onChange={setLogUnit}
            options={auditByUnit.map((unit) => ({
              value: unit.unit,
              label: `${unit.label} (${unit.unit})`,
            }))}
          />
          <SelectField
            label="Строк"
            value={String(logLineCount)}
            onChange={(value) => setLogLineCount(Number(value))}
            options={LOG_LINE_OPTIONS.map((option) => ({ value: String(option), label: String(option) }))}
          />
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => loadLogs(logUnit, logLineCount)}
            disabled={logsLoading || busy}
          >
            {logsLoading ? 'Загружаем…' : 'Показать логи'}
          </button>
        </div>
        {logs?.error && (
          <p className="tile-error" role="alert">
            {logs.error}
          </p>
        )}
        {logs && logs.lines.length > 0 ? (
          <pre className="log log-view" aria-label={`Логи ${logs.label}`}>
            {logs.lines.join('\n')}
          </pre>
        ) : (
          <p className="muted">{logsLoading ? 'Загрузка логов…' : 'Строк нет.'}</p>
        )}
        <p className="field__hint">
          Показываются только журналы разрешённых юнитов; токены и пароли в строки не попадают.
        </p>
      </section>

      <section className="panel" aria-labelledby="audit-title">
        <div className="panel__head">
          <h2 className="panel__title" id="audit-title">
            Журнал действий
          </h2>
          <button
            type="button"
            className="btn btn--ghost"
            onClick={() => void loadAudit()}
            disabled={auditLoading}
          >
            {auditLoading ? 'Обновляем…' : 'Обновить'}
          </button>
        </div>
        {auditError && (
          <p className="tile-error" role="alert">
            {auditError}
          </p>
        )}
        {auditLoading && audit.length === 0 ? (
          <p className="muted" role="status">
            Загрузка журнала действий…
          </p>
        ) : audit.length === 0 ? (
          !auditError && auditLoaded && <p className="muted">Записей пока нет.</p>
        ) : (
          <ul className="audit-list">
            {audit.map((item) => (
              <li key={item.id}>
                <div>
                  <strong>{auditTitle(item, catalog)}</strong>
                  <div className="muted small">
                    {formatTime(item.at)} · {item.username ?? '—'} ·{' '}
                    {auditResultText(item)}
                    {item.message ? ` · ${item.message}` : ''}
                  </div>
                </div>
              </li>
            ))}
          </ul>
        )}
      </section>

      {catalog && (
        <DangerZone title="Опасные действия" hint="перезагрузка сервера · двойное подтверждение">
          <p className="muted small">
            Перезагрузка затронет все службы и контейнеры на whisperrig-server. Действие входит в белый список,
            требует ввода слова «{catalog.reboot.word}» и записывается в журнал.
          </p>
          <div className="cluster">
            <button
              type="button"
              className="btn btn--danger"
              disabled={busy}
              onClick={() =>
                openAction(
                  catalog.reboot.action,
                  'Перезагрузить сервер?',
                  null,
                  `Перезагрузить whisperrig-server через ${catalog.reboot.delay_seconds} с после подтверждения? Потребуется ввести слово «${catalog.reboot.word}».`,
                )
              }
            >
              {catalog.reboot.label}
            </button>
          </div>
        </DangerZone>
      )}

      {dialog && (
        <ConfirmDialog
          title={dialog.label}
          text={dialog.description}
          className="dialog--compact"
          confirmLabel={busy ? 'Запрос…' : 'Продолжить'}
          busy={busy}
          onCancel={() => setDialog(null)}
          onConfirm={() => {
            void requestConfirmation()
          }}
        />
      )}

      {pending && (
        <ConfirmDialog
          title={`Подтверждение: ${pending.label}`}
          text={`Одноразовое подтверждение действует до ${formatTime(pending.expires_at)}${pending.unit ? ` · ${pending.unit}` : ''}`}
          className="dialog--compact"
          context={
            <span>
              {busy && stoppingDispatcher
                ? 'Диспетчер останавливается: если сейчас выполняется задача, он дождётся её завершения (до 60 минут).'
                : 'Действие входит в белый список и записывается в журнал.'}
            </span>
          }
          confirmLabel={
            busy ? (stoppingDispatcher ? 'Останавливается…' : 'Выполняем…') : 'Подтвердить'
          }
          danger={pending.action === 'server.reboot'}
          requireWord={
            pending.requires_word ? (catalog?.reboot.word ?? 'ПЕРЕЗАГРУЗИТЬ') : undefined
          }
          busy={busy}
          onCancel={() => setPending(null)}
          onConfirm={(confirmWord) => {
            void confirmAction(confirmWord)
          }}
        />
      )}
    </div>
  )
}
