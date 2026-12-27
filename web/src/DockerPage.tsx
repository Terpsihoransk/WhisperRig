import { useCallback, useEffect, useRef, useState } from 'react'
import { ApiError, apiFetch } from './api'
import { ConfirmDialog, EmptyState, ErrorState, LoadingState } from './ui'
import { dockerStateText, formatTime } from './dashboard'
import type { ActionResult, Confirmation } from './server'
import type { DockerContainer, DockerContainersResponse, DockerLogsResponse } from './docker'

const LOG_LINE_OPTIONS = [100, 200, 500] as const

const CONTAINER_ACTIONS = [
  { action: 'docker.start', label: 'Запустить' },
  { action: 'docker.stop', label: 'Остановить' },
  { action: 'docker.restart', label: 'Перезапустить' },
] as const

type GaugeTone = 'ok' | 'warn' | 'error' | 'off'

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

function containerStatus(container: DockerContainer): { tone: GaugeTone; label: string } {
  if (container.state !== 'running') {
    if (container.state === 'restarting') {
      return { tone: 'warn', label: 'Перезапускается' }
    }
    const labels: Record<string, string> = {
      exited: 'Остановлен',
      dead: 'Остановлен',
      created: 'Создан',
      paused: 'Приостановлен',
    }
    return { tone: 'off', label: labels[container.state] ?? dockerStateText(container.state) }
  }
  if (container.health === 'unhealthy') {
    return { tone: 'error', label: 'Unhealthy' }
  }
  if (container.health === 'starting') {
    return { tone: 'warn', label: 'Проверка' }
  }
  if (container.health === 'healthy') {
    return { tone: 'ok', label: 'Запущен · healthy' }
  }
  return { tone: 'ok', label: 'Запущен' }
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
  const logsRequest = useRef(0)

  const loadContainers = useCallback(async () => {
    setContainersLoading(true)
    try {
      const data = await apiFetch<DockerContainersResponse>('/api/v1/docker/containers')
      if (data.error) {
        logsRequest.current += 1
        setContainers([])
        setContainersError(data.error)
        setSelectedName(null)
        setLogs(null)
        setLogsLoading(false)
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
      logsRequest.current += 1
      setContainers([])
      setContainersError(errorMessage(err, 'Не удалось загрузить контейнеры'))
      setSelectedName(null)
      setLogs(null)
      setLogsLoading(false)
    } finally {
      setContainersLoading(false)
    }
  }, [])

  const loadLogs = useCallback(async (container: string, lines: number) => {
    if (!container) {
      return
    }
    const seq = ++logsRequest.current
    setLogsLoading(true)
    try {
      const data = await apiFetch<DockerLogsResponse>(
        `/api/v1/docker/logs?container=${encodeURIComponent(container)}&lines=${lines}`,
      )
      if (seq !== logsRequest.current) {
        return
      }
      setLogs(data)
    } catch (err) {
      if (seq !== logsRequest.current) {
        return
      }
      setLogs({
        container,
        lines: [],
        error: errorMessage(err, 'Не удалось получить логи контейнера'),
      })
    } finally {
      if (seq === logsRequest.current) {
        setLogsLoading(false)
      }
    }
  }, [])

  useEffect(() => {
    // Начальная загрузка списка контейнеров при открытии вкладки.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadContainers()
  }, [loadContainers])

  const selected = containers?.find((item) => item.name === selectedName) ?? null

  function selectContainer(name: string) {
    if (name === selectedName) {
      return
    }
    logsRequest.current += 1
    setSelectedName(name)
    setLogs(null)
    setLogsLoading(false)
    setActionError('')
    setActionResult(null)
  }

  function openAction(action: string, label: string, container: string, description: string) {
    setActionError('')
    setActionResult(null)
    setDialog({ action, label, container, description })
  }

  function requestContainerToggle(container: DockerContainer) {
    const running = container.state === 'running'
    openAction(
      running ? 'docker.stop' : 'docker.start',
      running ? 'Остановить контейнер?' : 'Запустить контейнер?',
      container.name,
      running
        ? `Остановить контейнер «${container.name}»? Связанный с ним сервис станет недоступен до запуска контейнера; остальные контейнеры продолжат работу.`
        : `Запустить контейнер «${container.name}»? Он снова начнёт принимать трафик и выполнять свою работу.`,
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

  const running = containers?.filter((item) => item.state === 'running').length ?? 0
  const stopped = containers ? containers.length - running : 0
  const unhealthy = containers?.filter((item) => item.health === 'unhealthy').length ?? 0
  const healthy = containers?.filter((item) => item.health === 'healthy').length ?? 0

  return (
    <div className="server-page">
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

      <div className="cluster">
        <button
          type="button"
          className="btn"
          onClick={() => loadContainers()}
          disabled={containersLoading || busy}
        >
          {containersLoading ? 'Обновляем…' : 'Обновить'}
        </button>
        {containers && (
          <>
            <span className="badge badge--ok">Запущено {running}</span>
            <span className="badge badge--off">Остановлено {stopped}</span>
            <span className={unhealthy > 0 ? 'badge badge--error' : 'badge badge--off'}>
              Unhealthy {unhealthy}
            </span>
            <span className="badge badge--cyan">Healthy {healthy}</span>
          </>
        )}
      </div>

      <div className="grid-2">
        <section className="panel" aria-labelledby="containers-title">
          <div className="panel__head">
            <h2 className="panel__title" id="containers-title">
              Контейнеры
            </h2>
            <span className="panel__meta">
              {containers
                ? `docker ps · ${running} из ${containers.length} запущены`
                : 'docker ps'}
            </span>
          </div>
          {containersError && (
            <ErrorState
              title="Docker недоступен"
              text={containersError}
              actionLabel="Повторить"
              onAction={() => loadContainers()}
              busy={containersLoading}
            />
          )}
          {!containersError && containers === null ? (
            <LoadingState label="Загрузка списка контейнеров…" />
          ) : !containersError && containers && containers.length === 0 ? (
            <EmptyState
              title="Контейнеров нет"
              text="Docker запущен, но контейнеров пока нет."
            />
          ) : !containersError && containers ? (
            <ul className="svc-list">
              {containers.map((container) => {
                const status = containerStatus(container)
                const isRunning = container.state === 'running'
                const isSelected = container.name === selectedName
                return (
                  <li
                    key={container.name}
                    className={isSelected ? 'svc-row svc-row--active' : 'svc-row'}
                  >
                    <span className="svc-row__id">
                      <span className={`lamp lamp--${status.tone}`} aria-hidden="true" />
                      <span>
                        <span className="svc-name">{container.name}</span>
                        <span className="svc-desc">
                          {container.image}
                          {container.ports ? `; ${container.ports}` : '; порты не опубликованы'}
                          {container.health ? `; ${container.health}` : ''}
                        </span>
                      </span>
                    </span>
                    <span className="svc-row__controls">
                      <span className={`badge badge--${status.tone}`}>{status.label}</span>
                      <button
                        type="button"
                        className="switch"
                        role="switch"
                        aria-checked={isRunning}
                        aria-label={
                          isRunning
                            ? `Остановить контейнер ${container.name}`
                            : `Запустить контейнер ${container.name}`
                        }
                        disabled={busy}
                        onClick={() => requestContainerToggle(container)}
                      >
                        <span className="switch__track">
                          <span className="switch__thumb" />
                        </span>
                      </button>
                      <button
                        type="button"
                        className="btn btn--ghost"
                        disabled={busy}
                        onClick={() =>
                          openAction(
                            'docker.restart',
                            'Перезапустить контейнер?',
                            container.name,
                            `Перезапустить контейнер «${container.name}»? Связанный с ним сервис прервётся на несколько секунд.`,
                          )
                        }
                      >
                        Перезапустить
                      </button>
                      <button
                        type="button"
                        className="btn btn--ghost"
                        onClick={() => selectContainer(container.name)}
                        aria-pressed={isSelected}
                      >
                        {isSelected ? 'Выбран' : 'Логи'}
                      </button>
                    </span>
                  </li>
                )
              })}
            </ul>
          ) : null}
          <p className="field__hint">
            Старт, стоп и перезапуск входят в белый список, требуют подтверждения и записываются в
            журнал действий. Удаление и exec запрещены.
          </p>
        </section>

        <div className="side-stack">
          {selected && (
            <section className="panel" aria-labelledby="selected-title">
              <div className="panel__head">
                <h2 className="panel__title" id="selected-title">
                  Контейнер: {selected.name}
                </h2>
                <span className="panel__meta">{selected.status}</span>
              </div>
              <div className="metrics-grid">
                <Metric label="Образ" value={selected.image} />
                <Metric label="Состояние" value={dockerStateText(selected.state)} />
                <Metric label="Health" value={selected.health ?? '—'} />
                <Metric label="Статус" value={selected.status} />
                <Metric label="Порты" value={selected.ports || '—'} />
              </div>
              <div className="button-row danger-row">
                {CONTAINER_ACTIONS.map((option) => (
                  <button
                    key={option.action}
                    type="button"
                    className="btn btn--ghost"
                    disabled={busy}
                    onClick={() =>
                      openAction(
                        option.action,
                        `${option.label} контейнер?`,
                        selected.name,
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
            <section className="panel" aria-labelledby="container-logs-title">
              <div className="panel__head">
                <h2 className="panel__title" id="container-logs-title">
                  Логи контейнера
                </h2>
                <span className="panel__meta">docker logs --tail</span>
              </div>
              <div className="logs-controls">
                <label className="field">
                  <span className="field__label">Строк</span>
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
                  className="btn btn--primary"
                  onClick={() => loadLogs(selected.name, logLineCount)}
                  disabled={logsLoading || busy}
                >
                  {logsLoading ? 'Загружаем…' : 'Показать логи'}
                </button>
              </div>
              {logs?.error ? (
                <p className="tile-error" role="alert">
                  {logs.error}
                </p>
              ) : logs && logs.lines.length > 0 ? (
                <pre className="log log-view" aria-label={`Логи контейнера ${logs.container}`}>
                  {logs.lines.join('\n')}
                </pre>
              ) : logsLoading ? (
                <p className="muted" role="status">
                  Загрузка логов…
                </p>
              ) : logs ? (
                <p className="muted">Строк нет.</p>
              ) : (
                <p className="muted">Нажмите «Показать логи», чтобы загрузить журнал контейнера.</p>
              )}
            </section>
          )}

          <section className="panel" aria-labelledby="docker-rules-title">
            <div className="panel__head">
              <h2 className="panel__title" id="docker-rules-title">
                Что разрешено
              </h2>
              <span className="panel__meta">без удаления</span>
            </div>
            <ul className="data-list">
              <li className="data-row">
                <span className="data-row__main">Старт, стоп и перезапуск контейнеров</span>
              </li>
              <li className="data-row">
                <span className="data-row__main">Просмотр логов контейнера</span>
              </li>
              <li className="data-row">
                <span className="data-row__main">Удаление и exec запрещены</span>
              </li>
            </ul>
          </section>
        </div>
      </div>

      {dialog && (
        <ConfirmDialog
          title={dialog.label}
          text={dialog.description}
          className="dialog--compact"
          context={<span>Действие входит в белый список, требует подтверждения и записывается в журнал.</span>}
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
          text={`Одноразовое подтверждение действует до ${formatTime(pending.expires_at)}`}
          className="dialog--compact"
          context={<span>Контейнер: {pending.container ?? '—'} · действие записывается в журнал.</span>}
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
