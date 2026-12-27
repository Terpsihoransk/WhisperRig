import { useCallback, useEffect, useState } from 'react'
import { ApiError, apiFetch } from './api'
import { formatMsTime, formatTime } from './dashboard'
import { ConfirmDialog, DangerZone, Drawer, QuietStatus, SectionHero, SelectField } from './ui'
import {
  formatElapsed,
  outcomeTone,
} from './dispatcher'
import type {
  DispatcherErrorEntry,
  DispatcherJobDetail,
  DispatcherLog,
  DispatcherLogResponse,
  DispatcherLogsResponse,
  DispatcherStatus,
} from './dispatcher'
import type { ActionResult, Confirmation } from './server'

const LOG_LINE_OPTIONS = [100, 200, 500] as const
const LOG_DISPLAY_OPTIONS = [10, 50, 100] as const
const SERVICE_UNIT = 'youtrack-dispatcher'
const DISPATCHER_LEDE =
  'Служба диспетчера YouTrack, активные и последний запуски, ошибки и логи.'

const SERVICE_ACTIONS = [
  { action: 'service.start', label: 'Запустить' },
  { action: 'service.stop', label: 'Остановить' },
  { action: 'service.restart', label: 'Перезапустить' },
] as const

type DialogState = {
  action: string
  label: string
  description: string
}

function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof ApiError || err instanceof Error) {
    return err.message || fallback
  }
  return fallback
}

function Metric({ label, value }: { label: string; value: string }) {
  return (
    <div className="metric">
      <span className="metric-label">{label}</span>
      <span className="metric-value">{value}</span>
    </div>
  )
}

function textOr(value: string | null, fallback = '—'): string {
  return value && value.trim() ? value : fallback
}

function ErrorList({
  items,
  empty,
}: {
  items: DispatcherErrorEntry[]
  empty: string
}) {
  if (items.length === 0) {
    return <p className="muted small">{empty}</p>
  }
  return (
    <ul className="status-list">
      {items.map((item, index) => (
        <li key={`${item.at ?? 'x'}-${index}`}>
          <span className="status-name">{item.text ?? '—'}</span>
          <span className="muted small">{item.at ? formatMsTime(item.at) : '—'}</span>
        </li>
      ))}
    </ul>
  )
}

function JobLogButton({
  job,
  selectedLog,
  onOpen,
}: {
  job: DispatcherJobDetail
  selectedLog: string | null
  onOpen: (name: string) => void
}) {
  if (!job.log_name) {
    return <span className="muted small">лог не указан</span>
  }
  return (
    <button
      type="button"
      className="secondary small-button"
      onClick={() => {
        if (job.log_name) {
          onOpen(job.log_name)
        }
      }}
    >
      {selectedLog === job.log_name ? 'Лог открыт' : 'Открыть лог'}
    </button>
  )
}

function logTimestamp(log: DispatcherLog): number {
  const time = new Date(log.modified_at).getTime()
  return Number.isNaN(time) ? 0 : time
}

function Chronicle({
  logs,
  activeJobs,
  onOpen,
  busy,
}: {
  logs: DispatcherLog[]
  activeJobs: DispatcherJobDetail[]
  onOpen: (name: string) => void
  busy: boolean
}) {
  const sorted = logs
    .slice()
    .sort((a, b) => logTimestamp(a) - logTimestamp(b))
    .slice(-24)
  const maxKb = Math.max(1, ...sorted.map((log) => Math.max(log.size_kb, 1)))
  const activeKeys = new Set(
    activeJobs.map((job) => `${job.issue ?? ''}:${job.role ?? ''}`),
  )
  return (
    <section className="panel chronicle" aria-labelledby="dispatcher-chronicle-title">
      <div className="panel__head">
        <h2 className="panel__title" id="dispatcher-chronicle-title">
          Хроника запусков
        </h2>
        <span className="panel__meta">
          {sorted.length > 0
            ? `последние ${sorted.length}${logs.length > sorted.length ? ` из ${logs.length}` : ''} · высота — размер лога`
            : 'runs/*.log'}
        </span>
      </div>
      {sorted.length === 0 ? (
        <p className="muted">Логов запусков пока нет.</p>
      ) : (
        <>
          <ol className="chronicle-bars" aria-label="Хроника последних запусков">
            {sorted.map((log) => {
              const time = logTimestamp(log)
              const timeText =
                time > 0
                  ? new Date(time).toLocaleTimeString('ru-RU', {
                      hour: '2-digit',
                      minute: '2-digit',
                      timeZone: 'Asia/Novosibirsk',
                    })
                  : log.modified_at
              const height = Math.max(10, Math.round((Math.max(log.size_kb, 1) / maxKb) * 100))
              const label = `${timeText} · ${log.issue ?? 'без задачи'}${log.role ? ` · ${log.role}` : ''} · ${log.size_kb} КБ`
              const isActive = activeKeys.has(`${log.issue ?? ''}:${log.role ?? ''}`)
              return (
                <li key={log.name} className="chronicle-bars__item">
                  <button
                    type="button"
                    className={isActive ? 'chronicle-bar chronicle-bar--active' : 'chronicle-bar'}
                    style={{ height: `${height}%` }}
                    title={label}
                    aria-label={`Открыть лог: ${label}`}
                    onClick={() => onOpen(log.name)}
                    disabled={busy}
                  >
                    <span className="chronicle-bar__label">{log.issue ?? '—'}</span>
                  </button>
                </li>
              )
            })}
          </ol>
          <p className="muted small">
            Нажмите на столбец, чтобы открыть лог запуска в выдвижной панели.
          </p>
        </>
      )}
    </section>
  )
}

export function DispatcherPage({
  lede = DISPATCHER_LEDE,
  initialLog = null,
  onOpenProject,
}: {
  lede?: string
  initialLog?: string | null
  onOpenProject?: (project: string) => void
} = {}) {
  const [status, setStatus] = useState<DispatcherStatus | null>(null)
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [dialog, setDialog] = useState<DialogState | null>(null)
  const [pending, setPending] = useState<Confirmation | null>(null)
  const [busy, setBusy] = useState(false)
  const [actionError, setActionError] = useState('')
  const [actionResult, setActionResult] = useState<{ ok: boolean; message: string } | null>(null)
  const [logDisplayLimit, setLogDisplayLimit] = useState<number>(10)
  const [logList, setLogList] = useState<DispatcherLog[]>([])
  const [logListTotal, setLogListTotal] = useState<number>(0)
  const [logListError, setLogListError] = useState('')
  const [logListLoading, setLogListLoading] = useState(false)
  const [logLineCount, setLogLineCount] = useState<number>(200)
  const [selectedLog, setSelectedLog] = useState<string | null>(null)
  const [logData, setLogData] = useState<DispatcherLogResponse | null>(null)
  const [logLoading, setLogLoading] = useState(false)
  const [logOpen, setLogOpen] = useState(false)

  const loadStatus = useCallback(async (showSpinner = false, fresh = false) => {
    if (showSpinner) {
      setLoading(true)
    }
    try {
      const url = fresh ? '/api/v1/dispatcher/status?fresh=true' : '/api/v1/dispatcher/status'
      const data = await apiFetch<DispatcherStatus>(url)
      setStatus(data)
      setError('')
    } catch (err) {
      setError(errorMessage(err, 'Не удалось загрузить статус диспетчера'))
    } finally {
      if (showSpinner) {
        setLoading(false)
      }
    }
  }, [])

  const loadLogList = useCallback(async (limit: number) => {
    setLogListLoading(true)
    try {
      const data = await apiFetch<DispatcherLogsResponse>(
        `/api/v1/dispatcher/logs?limit=${encodeURIComponent(String(limit))}`,
      )
      setLogList(data.items)
      setLogListTotal(data.total ?? data.items.length)
      setLogListError(data.error ?? '')
    } catch (err) {
      setLogList([])
      setLogListTotal(0)
      setLogListError(errorMessage(err, 'Не удалось загрузить список логов'))
    } finally {
      setLogListLoading(false)
    }
  }, [])

  useEffect(() => {
    // Начальная загрузка статуса и опрос каждые 5 секунд, пока открыта вкладка.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadStatus(true)
    const timer = window.setInterval(() => {
      void loadStatus()
    }, 5000)
    return () => window.clearInterval(timer)
  }, [loadStatus])

  useEffect(() => {
    // Список логов запрашивается с выбранным лимитом (10 по умолчанию / 50 / 100).
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadLogList(logDisplayLimit)
    const timer = window.setInterval(() => {
      void loadLogList(logDisplayLimit)
    }, 5000)
    return () => window.clearInterval(timer)
  }, [loadLogList, logDisplayLimit])

  const loadLog = useCallback(async (name: string, lines: number) => {
    setSelectedLog(name)
    setLogData(null)
    setLogLoading(true)
    setLogOpen(true)
    try {
      const data = await apiFetch<DispatcherLogResponse>(
        `/api/v1/dispatcher/log?name=${encodeURIComponent(name)}&lines=${lines}`,
      )
      setLogData(data)
    } catch (err) {
      setLogData({
        name,
        lines: [],
        error: errorMessage(err, 'Не удалось открыть лог запуска'),
        size_bytes: null,
      })
    } finally {
      setLogLoading(false)
    }
  }, [])

  useEffect(() => {
    if (!initialLog) {
      return
    }
    // Переход со страницы проекта сразу открывает нужный лог запуска.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadLog(initialLog, logLineCount)
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [initialLog])

  function openAction(action: string, label: string) {
    setActionError('')
    setActionResult(null)
    setDialog({
      action,
      label,
      description: `${label} службу «Диспетчер YouTrack» (${SERVICE_UNIT}.service)? Действие входит в белый список и попадёт в журнал действий.`,
    })
  }

  async function requestConfirmation() {
    if (!dialog) {
      return
    }
    setBusy(true)
    setActionError('')
    setActionResult(null)
    try {
      const data = await apiFetch<Confirmation>('/api/v1/server/actions/request', {
        method: 'POST',
        body: JSON.stringify({ action: dialog.action, unit: SERVICE_UNIT }),
      })
      setPending(data)
      setDialog(null)
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось запросить подтверждение'))
      setDialog(null)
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
      const result = await apiFetch<ActionResult>('/api/v1/server/actions/confirm', {
        method: 'POST',
        body: JSON.stringify({ confirmation_id: pending.confirmation_id }),
      })
      setActionResult({ ok: result.status === 'ok', message: result.message })
      setPending(null)
      void loadStatus()
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось выполнить действие'))
      setPending(null)
    } finally {
      setBusy(false)
    }
  }

  const service = status?.service
  const dispatcherErrors = status?.dispatcher_errors
  const activeJobs = status?.active_jobs ?? []
  const lastJob = status?.last_job ?? null

  const serviceTone = service?.active ? 'ok' : service ? 'error' : 'off'
  const lastOutcomeTone = lastJob
    ? outcomeTone(lastJob.outcome) === 'ok'
      ? 'ok'
      : outcomeTone(lastJob.outcome) === 'error'
        ? 'error'
        : outcomeTone(lastJob.outcome) === 'warning'
          ? 'warn'
          : 'off'
    : 'off'

  return (
    <div className="server-page">
      <SectionHero
        title="Диспетчер"
        lede={lede}
        fact={
          status ? (
            activeJobs.length > 0 ? (
              <>
                <QuietStatus tone="ok">Идёт запуск</QuietStatus>
                <span>
                  <strong>{textOr(activeJobs[0].issue)}</strong> · {textOr(activeJobs[0].role)} ·{' '}
                  {textOr(activeJobs[0].project)}
                  {activeJobs.length > 1 ? ` · ещё ${activeJobs.length - 1}` : ''}
                </span>
              </>
            ) : (
              <span className="muted">Сейчас активных задач нет</span>
            )
          ) : undefined
        }
        meta={status ? `обновлено в ${formatTime(status.generated_at)}` : undefined}
        metric={
          status
            ? {
                value: (
                  <>
                    {activeJobs.length}
                    <small>/{Math.max(3, activeJobs.length)}</small>
                  </>
                ),
                label: 'агентов в работе',
                ariaLabel: `Агентов в работе: ${activeJobs.length} из ${Math.max(3, activeJobs.length)}`,
              }
            : undefined
        }
        actions={
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => {
              void loadStatus(true, true)
              void loadLogList(logDisplayLimit)
            }}
            disabled={loading || busy}
          >
            {loading ? 'Обновляем…' : 'Обновить'}
          </button>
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
      {error && (
        <p className="banner banner--error" role="alert">
          <span className="banner__text">{error}</span>
        </p>
      )}

      {loading && !status ? (
        <section className="panel">
          <p className="muted">Загрузка статуса диспетчера…</p>
        </section>
      ) : status ? (
        <>
          <Chronicle
            logs={status.logs}
            activeJobs={activeJobs}
            onOpen={(name) => loadLog(name, logLineCount)}
            busy={busy}
          />

          <section className="panel" aria-labelledby="dispatcher-pulse-title">
            <div className="panel__head">
              <h2 className="panel__title" id="dispatcher-pulse-title">
                Пульс смены
              </h2>
              <QuietStatus tone={serviceTone}>
                {textOr(service?.label ?? null, 'youtrack-dispatcher')} · {service?.state ?? 'нет данных'}
              </QuietStatus>
            </div>
            <p className="muted small">
              {service?.unit ?? SERVICE_UNIT}
              {service?.main_pid ? ` · MainPID ${service.main_pid}` : ''} · последний проект:{' '}
              {textOr(status.last_project)}
            </p>
            <div className="metrics-grid">
              <Metric label="Последний опрос" value={formatMsTime(status.last_poll_at)} />
              <Metric label="Успешный опрос" value={formatMsTime(status.last_poll_ok_at)} />
              <Metric
                label="Длительность опроса"
                value={
                  status.last_poll_duration_ms === null
                    ? '—'
                    : `${Math.round(status.last_poll_duration_ms)} мс`
                }
              />
              <Metric
                label="Интервал опроса"
                value={
                  status.poll_interval_seconds === null
                    ? '—'
                    : `${status.poll_interval_seconds} с`
                }
              />
              <Metric label="Запущен" value={formatMsTime(status.started_at)} />
              <Metric label="Агентов в работе" value={String(activeJobs.length)} />
            </div>
            {status.warnings.length > 0 && (
              <p className="dispatcher-warning" role="status">
                Предупреждения: {status.warnings.join('; ')}
              </p>
            )}
            <DangerZone
              title="Служба"
              hint={`${SERVICE_UNIT} · ${service?.state ?? 'нет данных'}`}
            >
              <p className="muted small">
                Управление службой диспетчера доступно только через белый список и записывается в
                журнал действий.
              </p>
              <div className="cluster">
                {SERVICE_ACTIONS.map((option) => (
                  <button
                    key={option.action}
                    type="button"
                    className={option.action === 'service.start' ? 'btn btn--primary' : 'btn'}
                    disabled={busy}
                    onClick={() => openAction(option.action, option.label)}
                  >
                    {option.label}
                  </button>
                ))}
              </div>
            </DangerZone>
          </section>

          <section className="panel" aria-labelledby="dispatcher-jobs-title">
            <div className="panel__head">
              <h2 className="panel__title" id="dispatcher-jobs-title">
                Кто чем занят
              </h2>
              <span className="panel__meta">Активных job: {activeJobs.length}</span>
            </div>
            {activeJobs.length === 0 ? (
              <p className="muted">Агентов в работе нет.</p>
            ) : (
              <ul className="service-actions-list">
                {activeJobs.map((job, index) => (
                  <li key={`${job.issue ?? 'job'}-${job.role ?? index}-${index}`}>
                    <div className="service-action-head">
                      <QuietStatus tone="ok">
                        {textOr(job.issue)} · {textOr(job.role)}
                      </QuietStatus>
                      {onOpenProject && job.project ? (
                        <button
                          type="button"
                          className="link-button"
                          onClick={() => onOpenProject(job.project ?? '')}
                        >
                          {job.project}
                        </button>
                      ) : (
                        <span className="muted small">{textOr(job.project)}</span>
                      )}
                    </div>
                    <div className="muted small">
                      Агент: {textOr(job.agent)} · пользователь: {textOr(job.user)}
                    </div>
                    <div className="muted small">
                      PID: {job.pid ?? '—'} · старт: {formatMsTime(job.started_at)} · идёт:{' '}
                      {formatElapsed(job.elapsed_seconds)}
                    </div>
                    <div className="cluster">
                      <JobLogButton
                        job={job}
                        selectedLog={selectedLog}
                        onOpen={(name) => loadLog(name, logLineCount)}
                      />
                    </div>
                  </li>
                ))}
              </ul>
            )}
          </section>

          <div className="grid-2">
            <section className="panel" aria-labelledby="dispatcher-last-title">
              <div className="panel__head">
                <h2 className="panel__title" id="dispatcher-last-title">
                  Последний job
                </h2>
                {lastJob && <QuietStatus tone={lastOutcomeTone}>{textOr(lastJob.outcome)}</QuietStatus>}
              </div>
              {!lastJob ? (
                <p className="muted">Завершённых job ещё не было.</p>
              ) : (
                <>
                  <div className="metrics-grid">
                    <Metric label="Задача" value={textOr(lastJob.issue)} />
                    <Metric label="Роль" value={textOr(lastJob.role)} />
                    <Metric label="Агент" value={textOr(lastJob.agent)} />
                    <Metric label="Пользователь" value={textOr(lastJob.user)} />
                    <Metric label="Проект" value={textOr(lastJob.project)} />
                    <Metric label="Итог" value={textOr(lastJob.outcome)} />
                    <Metric label="Финиш" value={formatMsTime(lastJob.finished_at)} />
                    <Metric
                      label="Лог"
                      value={
                        lastJob.log_name
                          ? `${lastJob.log_name}${lastJob.log_size_kb !== null ? ` (${lastJob.log_size_kb} КБ)` : ''}`
                          : '—'
                      }
                    />
                  </div>
                  <div className="cluster">
                    <JobLogButton
                      job={lastJob}
                      selectedLog={selectedLog}
                      onOpen={(name) => loadLog(name, logLineCount)}
                    />
                  </div>
                </>
              )}
            </section>

            <section className="panel" aria-labelledby="dispatcher-errors-title">
              <div className="panel__head">
                <h2 className="panel__title" id="dispatcher-errors-title">
                  Ошибки и сетевые сбои
                </h2>
                <span className="panel__meta">status.json</span>
              </div>
              <div className="metrics-grid">
                <Metric label="Ошибок диспетчера" value={String(dispatcherErrors?.error_count ?? 0)} />
                <Metric
                  label="Сетевых сбоев"
                  value={String(dispatcherErrors?.network_error_count ?? 0)}
                />
                <Metric
                  label="Неудачных опросов подряд"
                  value={String(dispatcherErrors?.consecutive_poll_failures ?? 0)}
                />
                <Metric label="Последнее действие" value={textOr(status.last_action?.text ?? null)} />
              </div>
              <h3>Последняя ошибка</h3>
              {dispatcherErrors?.last_error ? (
                <p className="muted small">
                  {formatMsTime(dispatcherErrors.last_error.at ?? null)} ·{' '}
                  {dispatcherErrors.last_error.text ?? '—'}
                </p>
              ) : (
                <p className="muted small">Ошибок нет.</p>
              )}
              <ErrorList
                items={dispatcherErrors?.recent_errors ?? []}
                empty="Список последних ошибок пуст."
              />
              <h3>Последний сетевой сбой</h3>
              {dispatcherErrors?.last_network_error ? (
                <p className="muted small">
                  {formatMsTime(dispatcherErrors.last_network_error.at ?? null)} ·{' '}
                  {dispatcherErrors.last_network_error.text ?? '—'}
                </p>
              ) : (
                <p className="muted small">Сетевых обрывов не зафиксировано.</p>
              )}
              <ErrorList
                items={dispatcherErrors?.recent_network_errors ?? []}
                empty="Список последних сетевых сбоев пуст."
              />
              {status.recent_actions.length > 0 && (
                <>
                  <h3>Последние действия</h3>
                  <ul className="status-list">
                    {status.recent_actions
                      .slice()
                      .reverse()
                      .map((item, index) => (
                        <li key={`${item.at ?? 'x'}-${index}`}>
                          <span className="status-name">{item.text ?? '—'}</span>
                          <span className="muted small">
                            {formatMsTime(item.at ?? null)}
                            {item.project ? ` · ${item.project}` : ''}
                          </span>
                        </li>
                      ))}
                  </ul>
                </>
              )}
            </section>
          </div>

          <section className="panel" aria-labelledby="dispatcher-projects-title">
            <div className="panel__head">
              <h2 className="panel__title" id="dispatcher-projects-title">
                Проекты под наблюдением
              </h2>
              <span className="panel__meta">распределение задач из state.json</span>
            </div>
            {status.projects.length === 0 ? (
              <p className="muted">Проектов в состоянии диспетчера нет.</p>
            ) : (
              <ul className="service-actions-list">
                {status.projects.map((project) => (
                  <li key={project.name}>
                    <div className="service-action-head">
                      {onOpenProject ? (
                        <button
                          type="button"
                          className="link-button"
                          onClick={() => onOpenProject(project.name)}
                        >
                          {project.name}
                        </button>
                      ) : (
                        <span className="status-name">{project.name}</span>
                      )}
                      <span className="muted small">задач: {project.total}</span>
                    </div>
                    {Object.keys(project.counts).length > 0 && (
                      <div className="cluster">
                        {Object.entries(project.counts).map(([name, count]) => (
                          <span key={name} className="badge badge--off">
                            {name}: {count}
                          </span>
                        ))}
                      </div>
                    )}
                  </li>
                ))}
              </ul>
            )}
          </section>

          <section className="panel" aria-labelledby="dispatcher-logs-title">
            <div className="panel__head">
              <h2 className="panel__title" id="dispatcher-logs-title">
                Логи запусков
              </h2>
              <div className="cluster">
                <span className="muted small">runs/*.log</span>
                <SelectField
                  ariaLabel="Сколько последних логов показывать"
                  value={String(logDisplayLimit)}
                  onChange={(value) => setLogDisplayLimit(Number(value))}
                  disabled={logListLoading && logList.length === 0}
                  options={LOG_DISPLAY_OPTIONS.map((option) => ({
                    value: String(option),
                    label: `Показывать ${option}`,
                  }))}
                />
              </div>
            </div>
            {logListError ? (
              <p className="tile-error" role="alert">
                {logListError}
              </p>
            ) : null}
            {!logListError && logListLoading && logList.length === 0 ? (
              <p className="muted">Загрузка списка логов…</p>
            ) : !logListError && logList.length === 0 ? (
              <p className="muted">Логов запусков нет.</p>
            ) : logList.length > 0 ? (
              <>
                <p className="muted small" role="status">
                  {logListTotal > logList.length
                    ? `Показаны последние ${logList.length} из ${logListTotal}`
                    : `Записей: ${logList.length}`}
                </p>
                <ul className="service-actions-list">
                  {logList.map((log) => (
                    <li
                      key={log.name}
                      className={log.name === selectedLog ? 'log-item-active' : undefined}
                    >
                      <div className="service-action-head">
                        <span className="status-name">
                          {log.name}
                        </span>
                        <span className="muted small">
                          {formatLogDate(log.modified_at)} · {log.size_kb} КБ
                        </span>
                      </div>
                      <div className="muted small">
                        {log.issue ? `Задача: ${log.issue}` : 'Задача не определена'}
                        {log.role ? ` · роль: ${log.role}` : ''}
                      </div>
                      <div className="cluster">
                        <button
                          type="button"
                          className="btn btn--ghost"
                          onClick={() => loadLog(log.name, logLineCount)}
                          disabled={logLoading || busy}
                        >
                          {log.name === selectedLog ? 'Открыть снова' : 'Открыть'}
                        </button>
                      </div>
                    </li>
                  ))}
                </ul>
              </>
            ) : null}
          </section>
        </>
      ) : (
        <section className="panel">
          <p className="muted">Статус недоступен.</p>
        </section>
      )}

      {logOpen && selectedLog && (
        <Drawer
          title={`Лог запуска ${selectedLog}`}
          subtitle={
            logData
              ? `${logData.name}${logData.size_bytes !== null ? ` · ${Math.round(logData.size_bytes / 1024)} КБ` : ''}`
              : selectedLog
          }
          onClose={() => setLogOpen(false)}
        >
          <div className="logs-controls">
            <SelectField
              label="Строк"
              value={String(logLineCount)}
              onChange={(value) => setLogLineCount(Number(value))}
              options={LOG_LINE_OPTIONS.map((option) => ({ value: String(option), label: String(option) }))}
            />
            <button
              type="button"
              className="btn btn--primary"
              onClick={() => loadLog(selectedLog, logLineCount)}
              disabled={!selectedLog || logLoading || busy}
            >
              {logLoading ? 'Загружаем…' : 'Показать логи'}
            </button>
          </div>
          {logData?.error && (
            <p className="tile-error" role="alert">
              {logData.error}
            </p>
          )}
          {logData && logData.lines.length > 0 ? (
            <pre className="log-view" role="region" tabIndex={0} aria-label={`Лог запуска ${logData.name}`}>
              {logData.lines.join('\n')}
            </pre>
          ) : (
            <p className="muted">
              {logLoading
                ? 'Загрузка лога…'
                : logData?.error
                  ? 'Не удалось загрузить лог.'
                  : 'Строк нет.'}
            </p>
          )}
        </Drawer>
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
          text={`${SERVICE_UNIT} · подтверждение действует до ${formatTime(pending.expires_at)}`}
          context={<span>Действие входит в белый список и записывается в журнал.</span>}
          className="dialog--compact"
          confirmLabel={busy ? 'Выполняем…' : 'Подтвердить'}
          busy={busy}
          onCancel={() => setPending(null)}
          onConfirm={() => {
            void confirmAction()
          }}
        />
      )}
    </div>
  )
}

function formatLogDate(value: string): string {
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return value
  }
  return date.toLocaleString('ru-RU')
}
