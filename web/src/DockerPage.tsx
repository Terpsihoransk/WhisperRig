import { useCallback, useEffect, useState } from 'react'
import { ApiError, apiFetch } from './api'
import { formatTime } from './dashboard'
import type { ActionResult, Confirmation } from './server'
import type { DockerContainer, DockerContainersResponse, DockerLogsResponse } from './docker'

const LOG_LINE_OPTIONS = [100, 200, 500] as const

const CONTAINER_ACTIONS = [
  { action: 'docker.start', label: 'Запустить' },
  { action: 'docker.stop', label: 'Остановить' },
  { action: 'docker.restart', label: 'Перезапустить' },
] as const

type DialogState = {
  action: string
  label: string
  container: string
  description: string
}

function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof ApiError || err instanceof Error) {
    return err.message || fallback
  }
  return fallback
}

function containerTone(container: DockerContainer): string {
  if (container.state !== 'running' || container.health === 'unhealthy') {
    return 'error'
  }
  if (container.health === 'starting') {
    return 'warning'
  }
  return 'ok'
}

function Metric({ label, value }: { label: string; value: string }) {
  return (
    <div className="metric">
      <span className="metric-label">{label}</span>
      <span className="metric-value">{value}</span>
    </div>
  )
}

export function DockerPage() {
  const [containers, setContainers] = useState<DockerContainer[] | null>(null)
  const [containersError, setContainersError] = useState('')
  const [containersLoading, setContainersLoading] = useState(true)
  const [selectedName, setSelectedName] = useState<string | null>(null)
  const [logLineCount, setLogLineCount] = useState<number>(200)
  const [logs, setLogs] = useState<DockerLogsResponse | null>(null)
  const [logsLoading, setLogsLoading] = useState(false)
  const [dialog, setDialog] = useState<DialogState | null>(null)
  const [pending, setPending] = useState<Confirmation | null>(null)
  const [busy, setBusy] = useState(false)
  const [actionError, setActionError] = useState('')
  const [actionResult, setActionResult] = useState<{ ok: boolean; message: string } | null>(null)

  const loadContainers = useCallback(async () => {
    setContainersLoading(true)
    try {
      const data = await apiFetch<DockerContainersResponse>('/api/v1/docker/containers')
      if (data.error) {
        setContainers([])
        setContainersError(data.error)
        setSelectedName(null)
        setLogs(null)
        return
      }
      setContainers(data.containers)
      setContainersError('')
      setSelectedName((current) => {
        if (current && data.containers.some((item) => item.name === current)) {
          return current
        }
        return data.containers[0]?.name ?? null
      })
    } catch (err) {
      setContainers([])
      setContainersError(errorMessage(err, 'Не удалось загрузить контейнеры'))
      setSelectedName(null)
      setLogs(null)
    } finally {
      setContainersLoading(false)
    }
  }, [])

  const loadLogs = useCallback(
    async (container: string, lines: number) => {
      if (!container) {
        return
      }
      setLogsLoading(true)
      try {
        const data = await apiFetch<DockerLogsResponse>(
          `/api/v1/docker/logs?container=${encodeURIComponent(container)}&lines=${lines}`,
        )
        setLogs(data)
      } catch (err) {
        setLogs({
          container,
          lines: [],
          error: errorMessage(err, 'Не удалось получить логи контейнера'),
        })
      } finally {
        setLogsLoading(false)
      }
    },
    [],
  )

  useEffect(() => {
    // Начальная загрузка списка контейнеров при открытии вкладки.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadContainers()
  }, [loadContainers])

  const selected = containers?.find((item) => item.name === selectedName) ?? null

  function selectContainer(name: string) {
    setSelectedName(name)
    setLogs(null)
    setActionError('')
    setActionResult(null)
  }

  function openAction(action: string, label: string, description: string) {
    if (!selected) {
      return
    }
    setActionError('')
    setActionResult(null)
    setDialog({ action, label, container: selected.name, description })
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
        body: JSON.stringify({ action: dialog.action, container: dialog.container }),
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
      void loadContainers()
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось выполнить действие'))
      setPending(null)
    } finally {
      setBusy(false)
    }
  }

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
          <h2>Контейнеры Docker</h2>
          <div className="button-row">
            {containers && (
              <span className="muted small">Всего: {containers.length}</span>
            )}
            <button
              type="button"
              className="secondary small-button"
              onClick={() => loadContainers()}
              disabled={containersLoading || busy}
            >
              {containersLoading ? 'Обновляем…' : 'Обновить'}
            </button>
          </div>
        </header>
        {containersError && (
          <p className="tile-error" role="alert">
            {containersError}
          </p>
        )}
        {containers === null ? (
          <p className="muted">Загрузка списка контейнеров…</p>
        ) : containers.length === 0 ? (
          <p className="muted">{containersError ? 'Список недоступен.' : 'Контейнеров нет.'}</p>
        ) : (
          <ul className="service-actions-list">
            {containers.map((container) => (
              <li
                key={container.name}
                className={container.name === selectedName ? 'docker-item-active' : undefined}
              >
                <div className="service-action-head">
                  <span className="status-name">
                    <span className={`dot dot-${containerTone(container)}`} />
                    {container.name}
                  </span>
                  <span className="muted small">
                    {container.state}
                    {container.health ? ` · ${container.health}` : ''}
                  </span>
                </div>
                <div className="muted small">Образ: {container.image}</div>
                <div className="muted small">Порты: {container.ports || '—'}</div>
                <div className="button-row">
                  <button
                    type="button"
                    className="secondary small-button"
                    onClick={() => selectContainer(container.name)}
                    disabled={busy}
                  >
                    {container.name === selectedName ? 'Выбран' : 'Открыть'}
                  </button>
                </div>
              </li>
            ))}
          </ul>
        )}
      </section>

      {selected && (
        <section className="card server-card">
          <header className="tile-header">
            <h2>Контейнер: {selected.name}</h2>
            <span className="muted small">{selected.status}</span>
          </header>
          <div className="metrics-grid">
            <Metric label="Образ" value={selected.image} />
            <Metric label="Состояние" value={selected.state} />
            <Metric label="Health" value={selected.health ?? '—'} />
            <Metric label="Статус" value={selected.status} />
            <Metric label="Порты" value={selected.ports || '—'} />
          </div>
          <div className="button-row danger-row">
            {CONTAINER_ACTIONS.map((option) => (
              <button
                key={option.action}
                type="button"
                className="secondary"
                disabled={busy}
                onClick={() =>
                  openAction(
                    option.action,
                    option.label,
                    `${option.label} контейнер «${selected.name}»?`,
                  )
                }
              >
                {option.label}
              </button>
            ))}
          </div>
        </section>
      )}

      {selected && (
        <section className="card server-card">
          <header className="tile-header">
            <h2>Логи контейнера</h2>
            <span className="muted small">docker logs --tail</span>
          </header>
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
              onClick={() => loadLogs(selected.name, logLineCount)}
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
            <pre className="log-view" aria-label={`Логи контейнера ${logs.container}`}>
              {logs.lines.join('\n')}
            </pre>
          ) : (
            <p className="muted">{logsLoading ? 'Загрузка логов…' : 'Строк нет.'}</p>
          )}
        </section>
      )}

      {dialog && (
        <div className="modal-backdrop" role="presentation">
          <div className="modal card" role="dialog" aria-modal="true" aria-labelledby="docker-dialog-title">
            <h2 id="docker-dialog-title">{dialog.label}</h2>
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
          <div className="modal card" role="dialog" aria-modal="true" aria-labelledby="docker-confirm-title">
            <h2 id="docker-confirm-title">Подтверждение: {pending.label}</h2>
            <p className="muted small">
              Контейнер: {pending.container ?? '—'} · подтверждение действует до{' '}
              {formatTime(pending.expires_at)}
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
