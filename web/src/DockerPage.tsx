import { useCallback, useEffect, useRef, useState } from 'react'
import { ApiError, apiFetch } from './api'
import { ConfirmDialog, Drawer, EmptyState, ErrorState, LoadingState, QuietStatus, SectionHero, SelectField } from './ui'
import { dockerStateText, formatTime } from './dashboard'
import type { ActionResult, Confirmation } from './server'
import type { DockerContainer, DockerContainersResponse, DockerLogsResponse } from './docker'

const LOG_LINE_OPTIONS = [100, 200, 500] as const
const DOCKER_LEDE =
  'Контейнеры, их состояние, логи и остановка через подтверждение. Удаление и exec запрещены.'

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

export function DockerPage({ lede = DOCKER_LEDE }: { lede?: string }) {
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
      setSelectedName((current) =>
        current && data.containers.some((item) => item.name === current) ? current : null,
      )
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

  function closeDrawer() {
    logsRequest.current += 1
    setSelectedName(null)
    setLogs(null)
    setLogsLoading(false)
  }

  function openAction(action: string, label: string, container: string, description: string) {
    setActionError('')
    setActionResult(null)
    setDialog({ action, label, container, description })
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
      <SectionHero
        title="Docker"
        lede={lede}
        meta={
          containers
            ? `docker ps · healthy ${healthy} · unhealthy ${unhealthy}`
            : 'docker ps'
        }
        metric={
          containers
            ? {
                value: (
                  <>
                    {running}
                    <small>/{containers.length}</small>
                  </>
                ),
                label: 'контейнеров запущено',
                ariaLabel: `${running} из ${containers.length} контейнеров запущены`,
              }
            : undefined
        }
        actions={
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => loadContainers()}
            disabled={containersLoading || busy}
          >
            {containersLoading ? 'Обновляем…' : 'Обновить'}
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

      <section className="panel" aria-labelledby="containers-title">
        <div className="panel__head">
          <h2 className="panel__title" id="containers-title">
            Контейнеры
          </h2>
          <span className="panel__meta">
            {containers
              ? `docker ps · ${running} из ${containers.length} запущены · остановлено ${stopped}`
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
          <ul className="docker-list">
            {containers.map((container) => {
              const status = containerStatus(container)
              const isOpen = container.name === selectedName
              const ports = container.ports
                ? container.ports.length > 34
                  ? `${container.ports.slice(0, 31)}…`
                  : container.ports
                : 'порты не опубликованы'
              return (
                <li key={container.name}>
                  <button
                    type="button"
                    className={isOpen ? 'docker-row docker-row--active' : 'docker-row'}
                    onClick={() => selectContainer(container.name)}
                    aria-label={`Открыть контейнер ${container.name}: ${status.label}, ${ports}`}
                    aria-pressed={isOpen}
                  >
                    <span className="docker-row__main">
                      <span className="svc-name">{container.name}</span>
                      <span className="docker-row__ports" title={container.ports || undefined}>
                        {ports}
                      </span>
                    </span>
                    <QuietStatus tone={status.tone}>{status.label}</QuietStatus>
                    <span className="docker-row__open" aria-hidden="true">
                      Открыть
                    </span>
                  </button>
                </li>
              )
            })}
          </ul>
        ) : null}
        <p className="field__hint">
          Старт, стоп и перезапуск входят в белый список, требуют подтверждения и записываются в
          журнал действий. Удаление и exec запрещены. Нажмите на строку, чтобы открыть детали и
          логи контейнера.
        </p>
      </section>

      {selected && (
        <Drawer
          title={selected.name}
          subtitle={`${selected.image} · ${dockerStateText(selected.state)}`}
          onClose={closeDrawer}
        >
          <div className="metrics-grid">
            <Metric label="Образ" value={selected.image} />
            <Metric label="Состояние" value={dockerStateText(selected.state)} />
            <Metric label="Health" value={selected.health ?? '—'} />
            <Metric label="Статус" value={selected.status} />
            <Metric label="Порты" value={selected.ports || '—'} />
          </div>

          <div className="cluster">
            {CONTAINER_ACTIONS.map((option) => (
              <button
                key={option.action}
                type="button"
                className={option.action === 'docker.start' ? 'btn btn--primary' : 'btn'}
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

          <section aria-labelledby="container-logs-title">
            <div className="panel__head">
              <h3 className="panel__title" id="container-logs-title">
                Логи контейнера
              </h3>
              <span className="panel__meta">docker logs --tail</span>
            </div>
            <div className="logs-controls">
              <SelectField
                label="Строк"
                value={String(logLineCount)}
                onChange={(value) => setLogLineCount(Number(value))}
                options={LOG_LINE_OPTIONS.map((option) => ({
                  value: String(option),
                  label: String(option),
                }))}
              />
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
              <pre className="log log-view" role="region" tabIndex={0} aria-label={`Логи контейнера ${logs.container}`}>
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
        </Drawer>
      )}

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
