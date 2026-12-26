import { useCallback, useEffect, useState } from 'react'
import { ApiError, apiFetch } from './api'
import {
  formatBytes,
  formatNumber,
  formatPercent,
  formatTime,
  formatUptime,
} from './dashboard'
import type { DashboardData } from './dashboard'
import type {
  ActionResult,
  AuditItem,
  AuditResponse,
  Confirmation,
  LogsResponse,
  ServerCatalog,
} from './server'

const TEMPERATURE_KEYS = ['cpu', 'gpu', 'nvme'] as const
const LOG_LINE_OPTIONS = [100, 200, 500] as const
const DEFAULT_LOG_UNIT = 'youtrack-dispatcher'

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

function serviceTone(state: string | null | undefined, error: string | null | undefined): string {
  if (error || !state) {
    return 'error'
  }
  return state === 'active' ? 'ok' : 'error'
}

function auditResultText(item: AuditItem): string {
  if (item.event === 'action_executed') {
    return item.result === 'success' ? 'успешно' : 'ошибка'
  }
  if (item.event === 'action_requested') {
    return 'ожидает подтверждения'
  }
  if (item.event === 'logs_refused' && item.action !== 'dispatcher.logs') {
    return 'сервис вне белого списка'
  }
  return RESULT_LABELS[item.result ?? ''] ?? item.result ?? '—'
}

function auditTitle(item: AuditItem, catalog: ServerCatalog | null): string {
  const base = EVENT_LABELS[item.event] ?? item.event
  const logName = typeof item.details.log === 'string' ? item.details.log : null
  if (item.action === 'logs.read' || item.action === 'dispatcher.logs' || item.event === 'logs_refused') {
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

function Metrics({ data }: { data: DashboardData }) {
  const metrics = data.metrics
  const temperatures = TEMPERATURE_KEYS.map((key) => ({ key, ...metrics.temperatures[key] }))
  return (
    <div className="metrics-grid">
      <Metric label="Uptime" value={formatUptime(metrics.uptime_seconds)} />
      <Metric label="CPU" value={formatPercent(metrics.cpu_percent)} />
      <Metric
        label="Load average"
        value={metrics.load_average ? metrics.load_average.map((v) => v.toFixed(2)).join(' ') : '—'}
      />
      <Metric
        label="Частота"
        value={metrics.cpu_freq_ghz === null ? '—' : `${metrics.cpu_freq_ghz.toFixed(2)} GHz`}
      />
      <Metric label="GPU" value={metrics.gpu_busy_percent === null ? '—' : `${metrics.gpu_busy_percent}%`} />
      <Metric
        label="Память"
        value={
          metrics.memory
            ? `${formatBytes(metrics.memory.used_bytes)} / ${formatBytes(metrics.memory.total_bytes)} (${formatPercent(metrics.memory.percent)})`
            : '—'
        }
      />
      <Metric
        label="Swap"
        value={
          metrics.swap
            ? `${formatBytes(metrics.swap.used_bytes)} / ${formatBytes(metrics.swap.total_bytes)} (${formatPercent(metrics.swap.percent)})`
            : '—'
        }
      />
      <Metric
        label={`Диск ${metrics.disk?.mount ?? '/'}`}
        value={
          metrics.disk
            ? `${formatPercent(metrics.disk.percent)} · свободно ${formatBytes(metrics.disk.free_bytes)}`
            : '—'
        }
      />
      {temperatures.map((item) => (
        <Metric
          key={item.key}
          label={item.label}
          value={item.celsius === null ? '—' : `${item.celsius.toFixed(1)}°C`}
        />
      ))}
      {metrics.network.map((item) => (
        <Metric
          key={item.interface}
          label={`Сеть ${item.interface}`}
          value={`↓ ${formatNumber(item.rx_kib_per_s)} KiB/s · ↑ ${formatNumber(item.tx_kib_per_s)} KiB/s`}
        />
      ))}
      {metrics.errors.length > 0 && <p className="tile-error">Нет части метрик: {metrics.errors.join('; ')}</p>}
    </div>
  )
}

function Metric({ label, value }: { label: string; value: string }) {
  return (
    <div className="metric">
      <span className="metric-label">{label}</span>
      <span className="metric-value">{value}</span>
    </div>
  )
}

export function ServerPage({
  dashboard,
  dashboardLoading,
  dashboardError,
  onRefresh,
}: {
  dashboard: DashboardData | null
  dashboardLoading: boolean
  dashboardError: string
  onRefresh: () => void
}) {
  const [catalog, setCatalog] = useState<ServerCatalog | null>(null)
  const [catalogError, setCatalogError] = useState('')
  const [dialog, setDialog] = useState<DialogState | null>(null)
  const [pending, setPending] = useState<Confirmation | null>(null)
  const [word, setWord] = useState('')
  const [busy, setBusy] = useState(false)
  const [actionError, setActionError] = useState('')
  const [actionResult, setActionResult] = useState<{ ok: boolean; message: string } | null>(null)
  const [logUnit, setLogUnit] = useState(DEFAULT_LOG_UNIT)
  const [logLineCount, setLogLineCount] = useState<number>(200)
  const [logs, setLogs] = useState<LogsResponse | null>(null)
  const [logsLoading, setLogsLoading] = useState(false)
  const [audit, setAudit] = useState<AuditItem[]>([])
  const [auditError, setAuditError] = useState('')

  const loadAudit = useCallback(async () => {
    try {
      const data = await apiFetch<AuditResponse>('/api/v1/server/audit?limit=50')
      setAudit(data.items)
      setAuditError('')
    } catch (err) {
      setAuditError(errorMessage(err, 'Не удалось загрузить журнал действий'))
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
      setWord('')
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

  async function confirmAction() {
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
      setWord('')
      onRefresh()
      void loadAudit()
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось выполнить действие'))
      setPending(null)
      setWord('')
      void loadAudit()
    } finally {
      setBusy(false)
    }
  }

  const serviceStates = new Map(
    dashboard?.services.items.map((item) => [item.unit, item]) ?? [],
  )
  const auditByUnit = catalog?.log_units ?? []
  const canSubmitWord = !pending?.requires_word || word.trim().length > 0

  return (
    <div className="server-page">
      {actionError && (
        <p className="banner banner-error" role="alert">
          {actionError}
        </p>
      )}
      {actionResult && (
        <p
          className={actionResult.ok ? 'banner banner-ok' : 'banner banner-error'}
          role="status"
        >
          {actionResult.message}
        </p>
      )}

      <section className="card server-card">
        <header className="tile-header">
          <h2>Метрики сервера</h2>
          {dashboard && <span className="muted small">Данные: {formatTime(dashboard.generated_at)}</span>}
        </header>
        {dashboardError && (
          <p className="tile-error" role="alert">
            {dashboardError}
          </p>
        )}
        {dashboard ? (
          <Metrics data={dashboard} />
        ) : (
          <p className="muted">{dashboardLoading ? 'Загрузка метрик…' : 'Нет данных метрик.'}</p>
        )}
      </section>

      <section className="card server-card">
        <header className="tile-header">
          <h2>Сервисы и действия</h2>
          <span className="muted small">Только белый список</span>
        </header>
        {catalogError && (
          <p className="tile-error" role="alert">
            {catalogError}
          </p>
        )}
        {!catalog ? (
          <p className="muted">Загрузка списка действий…</p>
        ) : (
          <>
            <ul className="service-actions-list">
              {catalog.units.map((unit) => {
                const status = serviceStates.get(unit.unit)
                return (
                  <li key={unit.unit}>
                    <div className="service-action-head">
                      <span className="status-name">
                        <span className={`dot dot-${serviceTone(status?.state, status?.error)}`} />
                        {unit.label}
                      </span>
                      <span className="muted small">
                        {unit.unit} · {status?.error ?? status?.state ?? 'нет данных'}
                      </span>
                    </div>
                    <div className="button-row">
                      {catalog.service_actions.map((option) => (
                        <button
                          key={option.action}
                          type="button"
                          className="secondary small-button"
                          disabled={busy}
                          onClick={() =>
                            openAction(
                              option.action,
                              `${option.label} сервис`,
                              unit.unit,
                              `${option.label} «${unit.label}» (${unit.unit}.service)?`,
                            )
                          }
                        >
                          {option.label}
                        </button>
                      ))}
                    </div>
                  </li>
                )
              })}
            </ul>
            <div className="button-row danger-row">
              <button
                type="button"
                className="secondary"
                disabled={busy}
                onClick={() =>
                  openAction(
                    catalog.cleanup.action,
                    catalog.cleanup.label,
                    null,
                    'Убрать мусор по согласованному белому списку (старые /tmp/opencode, тестовые остатки, кэши npm/pnpm/pip/uv, миниатюры, корзина, кэш Firefox, Docker prune)?',
                  )
                }
              >
                {catalog.cleanup.label}
              </button>
              <button
                type="button"
                className="danger"
                disabled={busy}
                onClick={() =>
                  openAction(
                    catalog.reboot.action,
                    catalog.reboot.label,
                    null,
                    `Перезагрузить whisperrig-server через ${catalog.reboot.delay_seconds} с после подтверждения? Потребуется ввести слово «${catalog.reboot.word}».`,
                  )
                }
              >
                {catalog.reboot.label}
              </button>
            </div>
          </>
        )}
      </section>

      <section className="card server-card">
        <header className="tile-header">
          <h2>Логи сервиса</h2>
          <span className="muted small">journalctl --user</span>
        </header>
        <div className="logs-controls">
          <label>
            Сервис
            <select value={logUnit} onChange={(event) => setLogUnit(event.target.value)}>
              {auditByUnit.map((unit) => (
                <option key={unit.unit} value={unit.unit}>
                  {unit.label} ({unit.unit})
                </option>
              ))}
            </select>
          </label>
          <label>
            Строк
            <select
              value={logLineCount}
              onChange={(event) => setLogLineCount(Number(event.target.value))}
            >
              {LOG_LINE_OPTIONS.map((option) => (
                <option key={option} value={option}>
                  {option}
                </option>
              ))}
            </select>
          </label>
          <button
            type="button"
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
          <pre className="log-view" aria-label={`Логи ${logs.label}`}>
            {logs.lines.join('\n')}
          </pre>
        ) : (
          <p className="muted">{logsLoading ? 'Загрузка логов…' : 'Строк нет.'}</p>
        )}
      </section>

      <section className="card server-card">
        <header className="tile-header">
          <h2>Журнал действий</h2>
          <button type="button" className="secondary small-button" onClick={() => loadAudit()}>
            Обновить
          </button>
        </header>
        {auditError && (
          <p className="tile-error" role="alert">
            {auditError}
          </p>
        )}
        {audit.length === 0 ? (
          <p className="muted">Записей пока нет.</p>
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

      {dialog && (
        <div className="modal-backdrop" role="presentation">
          <div className="modal card" role="dialog" aria-modal="true" aria-labelledby="action-dialog-title">
            <h2 id="action-dialog-title">{dialog.label}</h2>
            <p>{dialog.description}</p>
            <div className="modal-actions">
              <button type="button" className="secondary" onClick={() => setDialog(null)} disabled={busy}>
                Отмена
              </button>
              <button type="button" onClick={() => requestConfirmation()} disabled={busy}>
                {busy ? 'Запрос…' : 'Продолжить'}
              </button>
            </div>
          </div>
        </div>
      )}

      {pending && (
        <div className="modal-backdrop" role="presentation">
          <div className="modal card" role="dialog" aria-modal="true" aria-labelledby="confirm-dialog-title">
            <h2 id="confirm-dialog-title">Подтверждение: {pending.label}</h2>
            <p className="muted small">
              Одноразовое подтверждение действует до {formatTime(pending.expires_at)}
              {pending.unit ? ` · ${pending.unit}` : ''}
            </p>
            {pending.requires_word && (
              <label>
                Введите слово «{catalog?.reboot.word ?? 'ПЕРЕЗАГРУЗИТЬ'}»
                <input
                  value={word}
                  onChange={(event) => setWord(event.target.value)}
                  autoComplete="off"
                  autoCapitalize="characters"
                  disabled={busy}
                />
              </label>
            )}
            <div className="modal-actions">
              <button
                type="button"
                className="secondary"
                onClick={() => {
                  setPending(null)
                  setWord('')
                }}
                disabled={busy}
              >
                Отмена
              </button>
              <button
                type="button"
                className={pending.action === 'server.reboot' ? 'danger' : undefined}
                onClick={() => confirmAction()}
                disabled={busy || !canSubmitWord}
              >
                {busy ? 'Выполняем…' : 'Подтвердить'}
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  )
}
