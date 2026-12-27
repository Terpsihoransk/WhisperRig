import { useCallback, useEffect, useState } from 'react'
import { ApiError, apiFetch } from './api'
import { formatMsTime, formatTime } from './dashboard'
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

export function DispatcherPage() {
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
      {error && (
        <p className="banner banner-error" role="alert">
          {error}
        </p>
      )}

      <section className="card server-card">
        <header className="tile-header">
          <h2>Диспетчер YouTrack</h2>
          <div className="button-row">
            {status && <span className="muted small">Данные: {formatTime(status.generated_at)}</span>}
            <button
              type="button"
              className="secondary small-button"
              onClick={() => {
                void loadStatus(true, true)
                void loadLogList(logDisplayLimit)
              }}
              disabled={loading || busy}
            >
              {loading ? 'Обновляем…' : 'Обновить'}
            </button>
          </div>
        </header>
        {loading && !status ? (
          <p className="muted">Загрузка статуса диспетчера…</p>
        ) : status ? (
          <>
            <p>
              <span className={`dot dot-${service?.active ? 'ok' : 'error'}`} />{' '}
              <strong>{textOr(service?.label ?? null, 'youtrack-dispatcher')}</strong>{' '}
              <span className="muted small">
                {service?.unit ?? SERVICE_UNIT} · {service?.state ?? 'нет данных'}
                {service?.main_pid ? ` · MainPID ${service.main_pid}` : ''}
              </span>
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
              <Metric label="Последний проект" value={textOr(status.last_project)} />
            </div>
            <div className="button-row">
              {SERVICE_ACTIONS.map((option) => (
                <button
                  key={option.action}
                  type="button"
                  className="secondary"
                  disabled={busy}
                  onClick={() => openAction(option.action, option.label)}
                >
                  {option.label}
                </button>
              ))}
            </div>
            {status.warnings.length > 0 && (
              <ul className="problem-list">
                {status.warnings.map((item, index) => (
                  <li key={index} className="problem problem-warning">
                    {item}
                  </li>
                ))}
              </ul>
            )}
          </>
        ) : (
          <p className="muted">Статус недоступен.</p>
        )}
      </section>

      {status && (
        <>
          <section className="card server-card">
            <header className="tile-header">
              <h2>Кто чем занят</h2>
              <span className="muted small">Активных job: {activeJobs.length}</span>
            </header>
            {activeJobs.length === 0 ? (
              <p className="muted">Агентов в работе нет.</p>
            ) : (
              <ul className="service-actions-list">
                {activeJobs.map((job, index) => (
                  <li key={`${job.issue ?? 'job'}-${job.role ?? index}-${index}`}>
                    <div className="service-action-head">
                      <span className="status-name">
                        <span className="dot dot-ok" />
                        {textOr(job.issue)} · {textOr(job.role)}
                      </span>
                      <span className="muted small">{textOr(job.project)}</span>
                    </div>
                    <div className="muted small">
                      Агент: {textOr(job.agent)} · пользователь: {textOr(job.user)}
                    </div>
                    <div className="muted small">
                      PID: {job.pid ?? '—'} · старт: {formatMsTime(job.started_at)} · идёт:{' '}
                      {formatElapsed(job.elapsed_seconds)}
                    </div>
                    <div className="button-row">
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

          <section className="card server-card">
            <header className="tile-header">
              <h2>Последний job</h2>
              {lastJob && (
                <span className={`badge badge-${lastJob.outcome ? outcomeTone(lastJob.outcome) : 'unknown'}`}>
                  {textOr(lastJob.outcome)}
                </span>
              )}
            </header>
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
                <div className="button-row">
                  <JobLogButton
                    job={lastJob}
                    selectedLog={selectedLog}
                    onOpen={(name) => loadLog(name, logLineCount)}
                  />
                </div>
              </>
            )}
          </section>

          <section className="card server-card">
            <header className="tile-header">
              <h2>Ошибки и сетевые сбои</h2>
              <span className="muted small">status.json</span>
            </header>
            <div className="metrics-grid">
              <Metric label="Ошибок диспетчера" value={String(dispatcherErrors?.error_count ?? 0)} />
              <Metric label="Сетевых сбоев" value={String(dispatcherErrors?.network_error_count ?? 0)} />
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

          <section className="card server-card">
            <header className="tile-header">
              <h2>Проекты под наблюдением</h2>
              <span className="muted small">распределение задач из state.json</span>
            </header>
            {status.projects.length === 0 ? (
              <p className="muted">Проектов в состоянии диспетчера нет.</p>
            ) : (
              <ul className="service-actions-list">
                {status.projects.map((project) => (
                  <li key={project.name}>
                    <div className="service-action-head">
                      <span className="status-name">{project.name}</span>
                      <span className="muted small">задач: {project.total}</span>
                    </div>
                    {Object.keys(project.counts).length > 0 && (
                      <div className="button-row">
                        {Object.entries(project.counts).map(([name, count]) => (
                          <span key={name} className="badge badge-unknown">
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

          <section className="card server-card">
            <header className="tile-header">
              <h2>Логи запусков</h2>
              <div className="button-row">
                <span className="muted small">runs/*.log</span>
                <label className="muted small">
                  Показывать{' '}
                  <select
                    value={logDisplayLimit}
                    onChange={(event) => setLogDisplayLimit(Number(event.target.value))}
                    aria-label="Сколько последних логов показывать"
                    disabled={logListLoading && logList.length === 0}
                  >
                    {LOG_DISPLAY_OPTIONS.map((option) => (
                      <option key={option} value={option}>
                        {option}
                      </option>
                    ))}
                  </select>
                </label>
              </div>
            </header>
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
                          <span
                            className={`dot dot-${log.name === selectedLog ? 'ok' : 'unknown'}`}
                          />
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
                      <div className="button-row">
                        <button
                          type="button"
                          className="secondary small-button"
                          onClick={() => loadLog(log.name, logLineCount)}
                          disabled={logLoading || busy}
                        >
                          {log.name === selectedLog ? 'Открыт' : 'Открыть'}
                        </button>
                      </div>
                    </li>
                  ))}
                </ul>
              </>
            ) : null}
          </section>
        </>
      )}

      <section className="card server-card">
        <header className="tile-header">
          <h2>Лог запуска</h2>
          <div className="logs-controls">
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
              onClick={() => selectedLog && loadLog(selectedLog, logLineCount)}
              disabled={!selectedLog || logLoading || busy}
            >
              {logLoading ? 'Загружаем…' : 'Показать логи'}
            </button>
          </div>
        </header>
        {logData?.error && (
          <p className="tile-error" role="alert">
            {logData.error}
          </p>
        )}
        {logData && logData.lines.length > 0 ? (
          <pre className="log-view" aria-label={`Лог запуска ${logData.name}`}>
            {logData.lines.join('\n')}
          </pre>
        ) : (
          <p className="muted">
            {logLoading
              ? 'Загрузка лога…'
              : selectedLog
                ? 'Строк нет.'
                : 'Выберите лог в списке выше или нажмите «Открыть лог» у задачи.'}
          </p>
        )}
      </section>

      {dialog && (
        <div className="modal-backdrop" role="presentation">
          <div className="modal card" role="dialog" aria-modal="true" aria-labelledby="dispatcher-dialog-title">
            <h2 id="dispatcher-dialog-title">{dialog.label}</h2>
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
          <div className="modal card" role="dialog" aria-modal="true" aria-labelledby="dispatcher-confirm-title">
            <h2 id="dispatcher-confirm-title">Подтверждение: {pending.label}</h2>
            <p className="muted small">
              {SERVICE_UNIT} · подтверждение действует до {formatTime(pending.expires_at)}
            </p>
            <div className="modal-actions">
              <button
                type="button"
                className="secondary"
                onClick={() => setPending(null)}
                disabled={busy}
              >
                Отмена
              </button>
              <button type="button" onClick={() => confirmAction()} disabled={busy}>
                {busy ? 'Выполняем…' : 'Подтвердить'}
              </button>
            </div>
          </div>
        </div>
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
