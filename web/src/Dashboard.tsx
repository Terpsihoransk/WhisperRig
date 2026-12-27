import { useEffect, useState } from 'react'
import type { ReactNode } from 'react'
import type { Device, MeResponse } from './api'
import {
  backupItems,
  dockerStateText,
  flagText,
  formatBytes,
  formatMsTime,
  formatNumber,
  formatPercent,
  formatUptime,
  problemTileStatus,
  serverTileStatus,
  serviceStateText,
} from './dashboard'
import type { DashboardData, DispatcherJob, SectionStatus } from './dashboard'
import { AgentsPage } from './AgentsPage'
import { DispatcherPage } from './DispatcherPage'
import { JarvisPage } from './JarvisPage'
import { NAV_ITEMS } from './nav'
import type { PageId } from './nav'
import { OpenCodePage } from './OpenCode'
import { DockerPage } from './DockerPage'
import { ServerPage } from './ServerPage'
import type { Theme } from './theme'
import {
  ConfirmDialog,
  EmptyState,
  ErrorState,
  LoadingState,
  OfflineBanner,
  ThemeToggle,
  Toast,
} from './ui'
import type { StatusTone, ToastMessage } from './ui'
import { YouTrackPage } from './YouTrack'

const TEMPERATURE_KEYS = ['cpu', 'gpu', 'nvme'] as const

const DATE_FORMAT = new Intl.DateTimeFormat('ru-RU', {
  timeZone: 'Asia/Novosibirsk',
  weekday: 'short',
  day: 'numeric',
  month: 'long',
  year: 'numeric',
})

const TIME_FORMAT = new Intl.DateTimeFormat('ru-RU', {
  timeZone: 'Asia/Novosibirsk',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

const SNAPSHOT_TIME_FORMAT = new Intl.DateTimeFormat('ru-RU', {
  timeZone: 'Asia/Novosibirsk',
  hour: '2-digit',
  minute: '2-digit',
  second: '2-digit',
  hour12: false,
})

function formatSnapshotTime(iso: string): string {
  const date = new Date(iso)
  return Number.isNaN(date.getTime()) ? iso : SNAPSHOT_TIME_FORMAT.format(date)
}

const SECTION_LEDES: Record<'server' | 'docker' | 'dispatcher' | 'settings', string> = {
  server: 'Метрики сервера, службы и действия из белого списка. Опасные операции требуют подтверждения и пишутся в журнал.',
  docker: 'Контейнеры, их состояние, логи и остановка через подтверждение. Удаление и exec запрещены.',
  dispatcher: 'Служба диспетчера YouTrack, активные и последний запуски, ошибки и логи.',
  settings: 'Раздел находится в разработке: профиль, настройки уведомлений и тихие часы появятся в следующих задачах.',
}

function usePageClock(): { date: string; time: string } {
  const [now, setNow] = useState(() => new Date())
  useEffect(() => {
    const timer = window.setInterval(() => setNow(new Date()), 15000)
    return () => window.clearInterval(timer)
  }, [])
  return {
    date: DATE_FORMAT.format(now).replace(/\s*г\.$/, ''),
    time: TIME_FORMAT.format(now),
  }
}

function statusText(status: SectionStatus): string {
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

function statusTone(status: SectionStatus): StatusTone {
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

function StatusBadge({ status }: { status: SectionStatus }) {
  return <span className={`badge badge--${statusTone(status)}`}>{statusText(status)}</span>
}

function jobValue(job: DispatcherJob, key: string): string {
  const value = job[key]
  return value === null || value === undefined ? '—' : String(value)
}

function jobTime(job: DispatcherJob, key: string): string {
  const value = job[key]
  if (typeof value === 'number') {
    return formatMsTime(value)
  }
  return value === null || value === undefined ? '—' : String(value)
}

function Tile({
  title,
  status,
  error,
  className,
  children,
}: {
  title: string
  status: SectionStatus
  error?: string | null
  className?: string
  children: ReactNode
}) {
  return (
    <section className={`panel tile${className ? ` ${className}` : ''}`}>
      <header className="tile-header">
        <h2>{title}</h2>
        <StatusBadge status={status} />
      </header>
      {error && (
        <p className="tile-error" role="alert">
          {error}
        </p>
      )}
      {children}
    </section>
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

function DashboardTiles({
  data,
  onPageChange,
}: {
  data: DashboardData
  onPageChange: (page: PageId) => void
}) {
  const metrics = data.metrics
  const temperatures = TEMPERATURE_KEYS.map((key) => ({ key, ...metrics.temperatures[key] }))

  return (
    <div className="tiles">
      <Tile title="Сервер" status={serverTileStatus(data)} className="tile-wide" error={data.services.error}>
        {metrics.errors.length > 0 && (
          <ul className="problem-list">
            {metrics.errors.map((item) => (
              <li key={item} className="problem problem-warning">
                {item}
              </li>
            ))}
          </ul>
        )}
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
          <Metric
            label="GPU"
            value={metrics.gpu_busy_percent === null ? '—' : `${metrics.gpu_busy_percent}%`}
          />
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
        </div>

        <h3>Сервисы</h3>
        {data.services.items.length === 0 ? (
          <p className="muted">Нет данных о сервисах.</p>
        ) : (
          <ul className="status-list">
            {data.services.items.map((item) => (
              <li key={item.unit}>
                <span className="status-name">{item.label}</span>
                <span className="muted small">
                  {item.error ?? serviceStateText(item.state)}
                </span>
              </li>
            ))}
          </ul>
        )}

        <h3>Проверки</h3>
        <ul className="status-list">
          {data.checks.items.map((item) => (
            <li key={item.key} className={item.ok ? undefined : 'status-bad'}>
              <span className="status-name">
                <span className={`dot dot-${item.ok ? 'ok' : 'error'}`} />
                {item.label}
              </span>
              <span className="muted small">{item.ok ? item.detail : (item.error ?? item.detail)}</span>
            </li>
          ))}
        </ul>

        <div className="subgrid">
          <div>
            <h3>Бэкапы БД</h3>
            <ul className="status-list">
              {backupItems(data).map(({ key, label, backup }) => (
                <li key={key}>
                  <span className="status-name">{label}</span>
                  {backup.error ? (
                    <span className="tile-error" role="alert">
                      {backup.error}
                    </span>
                  ) : (
                    <span>
                      <StatusBadge status={backup.status} />{' '}
                      {backup.detail ?? '—'}
                      {backup.latest_file && (
                        <span className="muted small"> · {backup.latest_file}</span>
                      )}
                    </span>
                  )}
                </li>
              ))}
            </ul>
          </div>
          <div>
            <h3>Подписка OpenCode Go</h3>
            {data.opencode_go.error ? (
              <p className="tile-error" role="alert">
                {data.opencode_go.error}
              </p>
            ) : (
              <>
                <p className="small">
                  {data.opencode_go.plan ?? 'OpenCode Go'}
                  {data.opencode_go.note ? ` · ${data.opencode_go.note}` : ''}
                </p>
                <ul className="status-list">
                  {data.opencode_go.meters.map((meter) => (
                    <li key={meter.key}>
                      <span className="status-name">{meter.label}</span>
                      <span className={meter.exhausted ? 'usage-exhausted' : 'muted small'}>
                        {meter.used_percent}% {meter.exhausted ? '(исчерпан)' : ''}
                      </span>
                    </li>
                  ))}
                </ul>
              </>
            )}
          </div>
        </div>
      </Tile>

      <Tile title="Docker" status={data.sections.docker.status} error={data.docker.error}>
        <p className="summary">{data.sections.docker.summary}</p>
        {!data.docker.error &&
          (data.docker.containers.length === 0 ? (
            <p className="muted">Контейнеров нет.</p>
          ) : (
            <ul className="status-list">
              {data.docker.containers.map((container) => (
                <li key={container.name}>
                  <span className="status-name">
                    <span
                      className={`dot dot-${
                        container.state !== 'running' || container.health === 'unhealthy'
                          ? 'error'
                          : container.health === 'starting'
                            ? 'warning'
                            : 'ok'
                      }`}
                    />
                    {container.name}
                  </span>
                  <span className="muted small">
                    {dockerStateText(container.health ?? container.state)}
                  </span>
                </li>
              ))}
            </ul>
          ))}
      </Tile>

      <Tile
        title="Диспетчер"
        status={data.sections.dispatcher.status}
        error={data.sections.dispatcher.error}
      >
        <p className="summary">{data.sections.dispatcher.summary}</p>
        <h3>Кто чем занят</h3>
        {data.sections.dispatcher.active_jobs.length === 0 ? (
          <p className="muted small">Агентов в работе нет.</p>
        ) : (
          <ul className="status-list dispatcher-jobs">
            {data.sections.dispatcher.active_jobs.map((job, index) => (
              <li className="dispatcher-job" key={`${jobValue(job, 'issue')}-${index}`}>
                <span className="status-name dispatcher-job__main">
                  {jobValue(job, 'issue')} · {jobValue(job, 'role')}
                </span>
                <span className="muted small dispatcher-job__meta">
                  {jobValue(job, 'agent')} · {jobValue(job, 'user')} · {jobValue(job, 'project')} · с{' '}
                  {jobTime(job, 'started_at')}
                </span>
              </li>
            ))}
          </ul>
        )}
        {data.sections.dispatcher.last_job && (
          <>
            <h3>Последний job</h3>
            <p className="small">
              {jobValue(data.sections.dispatcher.last_job, 'issue')} ·{' '}
              {jobValue(data.sections.dispatcher.last_job, 'role')} ·{' '}
              {jobValue(data.sections.dispatcher.last_job, 'agent')} ·{' '}
              {jobValue(data.sections.dispatcher.last_job, 'user')} ·{' '}
              {jobValue(data.sections.dispatcher.last_job, 'outcome')} ·{' '}
              {jobTime(data.sections.dispatcher.last_job, 'finished_at')}
            </p>
          </>
        )}
        <h3>Ошибки и сеть</h3>
        <ul className="status-list">
          <li>
            <span className="status-name">Ошибок</span>
            <span className="muted small">{data.sections.dispatcher.error_count}</span>
          </li>
          <li>
            <span className="status-name">Сетевых сбоев</span>
            <span className="muted small">{data.sections.dispatcher.network_error_count ?? 0}</span>
          </li>
          <li>
            <span className="status-name">Неудачных опросов подряд</span>
            <span className="muted small">
              {data.sections.dispatcher.consecutive_poll_failures ?? 0}
            </span>
          </li>
        </ul>
        <p className="muted small">
          {data.sections.dispatcher.last_poll_at !== null
            ? `Опрос: ${formatMsTime(data.sections.dispatcher.last_poll_at)}`
            : 'Опрос: —'}
          {data.sections.dispatcher.last_poll_ok_at !== null
            ? ` · успешный: ${formatMsTime(data.sections.dispatcher.last_poll_ok_at)}`
            : ''}
        </p>
        {data.sections.dispatcher.last_error?.text && (
          <p className="muted small">
            Ошибка{data.sections.dispatcher.last_error.at
              ? ` (${formatMsTime(data.sections.dispatcher.last_error.at)})`
              : ''}
            : {data.sections.dispatcher.last_error.text}
          </p>
        )}
        {data.sections.dispatcher.last_network_error?.text && (
          <p className="muted small">
            Сеть{data.sections.dispatcher.last_network_error.at
              ? ` (${formatMsTime(data.sections.dispatcher.last_network_error.at)})`
              : ''}
            : {data.sections.dispatcher.last_network_error.text}
          </p>
        )}
        <button
          type="button"
          className="btn small-button"
          onClick={() => onPageChange('dispatcher')}
        >
          Открыть раздел
        </button>
      </Tile>

      <Tile title="Джарвис" status={data.sections.jarvis.status} error={data.sections.jarvis.error}>
        <p className="summary">{data.sections.jarvis.summary}</p>
        <ul className="status-list">
          <li>
            <span className="status-name">Напоминания</span>
            <span className="muted small">{data.sections.jarvis.reminders_count ?? '—'}</span>
          </li>
          <li>
            <span className="status-name">Будильник</span>
            <span className="muted small">{flagText(data.sections.jarvis.alarm_enabled)}</span>
          </li>
          <li>
            <span className="status-name">Поход в OpenCode</span>
            <span className="muted small">{flagText(data.sections.jarvis.opencode_enabled)}</span>
          </li>
        </ul>
        <button
          type="button"
          className="btn small-button"
          onClick={() => onPageChange('jarvis')}
        >
          Открыть раздел
        </button>
      </Tile>

      <Tile title="OpenCode" status={data.sections.opencode.status} error={data.sections.opencode.error}>
        <p className="summary">{data.sections.opencode.summary}</p>
        <ul className="status-list">
          {data.sections.opencode.instances.map((instance) => (
            <li key={instance.unit}>
              <span className="status-name">
                <span
                  className={`dot dot-${
                    instance.error ? 'error' : instance.active ? 'ok' : 'error'
                  }`}
                />
                {instance.user}
              </span>
              <span className="muted small">
                {instance.error ?? serviceStateText(instance.state)}
              </span>
            </li>
          ))}
        </ul>
      </Tile>

      <Tile title="YouTrack" status={data.sections.youtrack.status} error={data.sections.youtrack.error}>
        <p className="summary">{data.sections.youtrack.summary}</p>
      </Tile>

      <Tile title="Проблемы" status={problemTileStatus(data)} error={null}>
        {data.problems.items.length === 0 ? (
          <p className="muted">Проблем нет.</p>
        ) : (
          <ul className="problem-list">
            {data.problems.items.map((problem) => (
              <li key={problem.text} className={`problem problem-${problem.severity}`}>
                {problem.text}
              </li>
            ))}
          </ul>
        )}
      </Tile>
    </div>
  )
}

function deviceName(device: Device): string {
  return device.current ? `${device.name} · это устройство` : device.name
}

function DevicesPanel({
  devices,
  busy,
  onRequestRevoke,
}: {
  devices: Device[]
  busy: boolean
  onRequestRevoke: (device: Device) => void
}) {
  return (
    <section className="panel" aria-labelledby="devices-title">
      <div className="panel__head">
        <h2 className="panel__title" id="devices-title">
          Устройства
        </h2>
        <span className="panel__meta">
          {devices.length > 0 ? `активных: ${devices.length}` : 'активных нет'}
        </span>
      </div>
      {devices.length === 0 ? (
        <EmptyState
          title="Активных устройств нет"
          text="Вход в панель не привязан ни к одному устройству."
        />
      ) : (
        <ul className="data-list">
          {devices.map((device) => (
            <li key={device.id} className="data-row device-row">
              <div className="data-row__main device-row__main">
                <div className="device-row__text">
                  <span className="device-name">{device.name}</span>
                  <div className="data-row__meta device-meta">
                    <span className="badge badge--off">
                      {device.kind === 'web' ? 'Веб' : 'Android'}
                    </span>
                    {device.current && <span className="badge badge--accent">это устройство</span>}
                    <span>
                      Вход: {formatDeviceDate(device.created_at)} · Активность:{' '}
                      {formatDeviceDate(device.last_seen_at)}
                    </span>
                  </div>
                </div>
              </div>
              <div className="data-row__end">
                <button
                  type="button"
                  className="btn"
                  onClick={() => onRequestRevoke(device)}
                  disabled={busy}
                  aria-label={`Отозвать ${deviceName(device)}`}
                >
                  Отозвать
                </button>
              </div>
            </li>
          ))}
        </ul>
      )}
    </section>
  )
}

export function Dashboard({
  me,
  devices,
  busy,
  error,
  dashboard,
  dashboardLoading,
  dashboardError,
  wsState,
  page,
  theme,
  toast,
  onToggleTheme,
  onPageChange,
  onLogout,
  onRevoke,
  onRetry,
  onUnauthorized,
  onDismissToast,
}: {
  me: MeResponse
  devices: Device[]
  busy: boolean
  error: string
  dashboard: DashboardData | null
  dashboardLoading: boolean
  dashboardError: string
  wsState: 'connecting' | 'connected' | 'disconnected'
  page: PageId
  theme: Theme
  toast: ToastMessage | null
  onToggleTheme: () => void
  onPageChange: (page: PageId) => void
  onLogout: () => void
  onRevoke: (id: number) => void
  onRetry: () => void
  onUnauthorized: () => void
  onDismissToast: () => void
}) {
  const [revokeDevice, setRevokeDevice] = useState<Device | null>(null)
  const clock = usePageClock()
  const currentSection = NAV_ITEMS.find((item) => item.id === page) ?? NAV_ITEMS[0]
  const snapshotTime = dashboard ? formatSnapshotTime(dashboard.generated_at) : null
  const activeJobs = dashboard?.sections.dispatcher.active_jobs.length
  const userInitial = (me.user.username.trim()[0] ?? '?').toUpperCase()
  const deviceKind = me.device.kind === 'android' ? 'Android' : 'Веб'
  const liveText =
    wsState === 'connected'
      ? 'поток жив'
      : wsState === 'connecting'
        ? 'подключение…'
        : 'поток прерван'
  const serviceItems = dashboard?.services.items ?? []
  const activeServices = serviceItems.filter((item) => item.active === true).length
  const dockerSummary = dashboard?.docker.summary
  const liveClass =
    wsState === 'connected'
      ? 'live'
      : wsState === 'connecting'
        ? 'live live--warn'
        : 'live live--error'

  return (
    <div className="app">
      <a className="skip-link" href="#main">
        К содержанию
      </a>
      <aside className="rail">
        <span className="brand">WhisperRig</span>
        <p className="brand-sub">whisperrig-server</p>
        <nav className="rail-nav" aria-label="Разделы">
          <ul>
            {NAV_ITEMS.map((item) => (
              <li key={item.id}>
                <button
                  type="button"
                  className="rail-link"
                  aria-current={page === item.id ? 'page' : undefined}
                  onClick={() => onPageChange(item.id)}
                >
                  <span className="nav-idx">{item.index}</span>
                  {item.label}
                </button>
              </li>
            ))}
          </ul>
        </nav>
        <div className="me">
          <span className="avatar" aria-hidden="true">
            {userInitial}
          </span>
          <div className="me-text">
            <p className="me-name">{me.user.username}</p>
            <p className="me-role">{deviceKind} · сессия</p>
          </div>
        </div>
      </aside>

      <div className="frame">
        <header className="topbar">
          <p className="crumb">{currentSection.label.toLowerCase()} / нейроконтур смены</p>
          <div className="topbar__end">
            <span className={liveClass} role="status">
              <svg width="72" height="16" viewBox="0 0 72 16" aria-hidden="true">
                <path
                  d="M0 8 H18 L22 3 L26 13 L30 6 L34 10 H72"
                  fill="none"
                  stroke="currentColor"
                  strokeWidth="1.4"
                  strokeLinejoin="round"
                />
              </svg>
              {liveText}
            </span>
            <span>{clock.date}</span>
            <span className="topbar__time">{clock.time}</span>
            <span>UTC+7</span>
            <ThemeToggle theme={theme} onToggle={onToggleTheme} />
            <button
              type="button"
              className="btn btn--ghost theme-btn"
              onClick={onLogout}
              disabled={busy}
            >
              Выйти
            </button>
          </div>
        </header>

        {wsState === 'disconnected' && (
          <div className="shell-banner">
            <OfflineBanner
              staleText={
                snapshotTime
                  ? `Последний снимок получен в ${snapshotTime}; данные могли устареть.`
                  : undefined
              }
            />
          </div>
        )}
        {error && (
          <div className="shell-banner">
            <p className="banner banner--error" role="alert">
              <span className="banner__text">{error}</span>
            </p>
          </div>
        )}

        {page === 'opencode' ? (
          <div className="shell-embed">
            <OpenCodePage onUnauthorized={onUnauthorized} />
          </div>
        ) : page === 'jarvis' ? (
          <div className="shell-embed">
            <JarvisPage onUnauthorized={onUnauthorized} />
          </div>
        ) : page === 'youtrack' ? (
          <div className="shell-embed">
            <YouTrackPage onUnauthorized={onUnauthorized} />
          </div>
        ) : (
          <main className="page" id="main">
            {page === 'dashboard' ? (
              <>
                <header className="page-head">
                  <div className="page-head__text">
                    <h1>Дашборд смены</h1>
                    <p className="page-lede">
                      {snapshotTime
                        ? `Сводка whisperrig-server на ${snapshotTime} UTC+7: метрики, службы, контейнеры, диспетчер, OpenCode, Джарвис и YouTrack.`
                        : 'Снимок whisperrig-server ещё не получен: метрики, службы, контейнеры, диспетчер, OpenCode, Джарвис и YouTrack появятся после ответа сервера.'}{' '}
                      Данные обновляются по WebSocket.
                    </p>
                  </div>
                  {dashboard && activeJobs !== undefined && (
                    <div className="page-head__metric">
                      <p className="head-metric" aria-label={`Агентов в работе: ${activeJobs}`}>
                        {activeJobs}
                      </p>
                      <p className="head-metric__cap">агентов в работе</p>
                    </div>
                  )}
                </header>
                {dashboardLoading && !dashboard ? (
                  <section className="panel">
                    <LoadingState label="Загрузка снимка сервера и статусов служб…" />
                  </section>
                ) : dashboard ? (
                  <>
                    {dashboardError && (
                      <p className="banner banner--error" role="alert">
                        <span className="banner__text">{dashboardError}</span>
                      </p>
                    )}
                    <DashboardTiles data={dashboard} onPageChange={onPageChange} />
                  </>
                ) : (
                  <section className="panel">
                    <ErrorState
                      title="Не удалось получить снимок"
                      text={
                        dashboardError ||
                        'Сервер не ответил на запрос дашборда. Прежние значения не выдаются за свежие.'
                      }
                      actionLabel="Повторить"
                      onAction={onRetry}
                      busy={busy}
                    />
                  </section>
                )}
                <DevicesPanel
                  devices={devices}
                  busy={busy}
                  onRequestRevoke={setRevokeDevice}
                />
              </>
            ) : page === 'server' ? (
              <>
                <header className="page-head">
                  <div className="page-head__text">
                    <h1>Сервер</h1>
                    <p className="page-lede">{SECTION_LEDES.server}</p>
                  </div>
                  {serviceItems.length > 0 && (
                    <div className="page-head__metric">
                      <p
                        className="head-metric"
                        aria-label={`${activeServices} из ${serviceItems.length} служб активны`}
                      >
                        {activeServices}
                        <small>/{serviceItems.length}</small>
                      </p>
                      <p className="head-metric__cap">служб активно</p>
                    </div>
                  )}
                </header>
                <ServerPage
                  dashboard={dashboard}
                  dashboardLoading={dashboardLoading}
                  dashboardError={dashboardError}
                  onRefresh={onRetry}
                />
              </>
            ) : page === 'docker' ? (
              <>
                <header className="page-head">
                  <div className="page-head__text">
                    <h1>Docker</h1>
                    <p className="page-lede">{SECTION_LEDES.docker}</p>
                  </div>
                  {dockerSummary && (
                    <div className="page-head__metric">
                      <p
                        className="head-metric"
                        aria-label={`${dockerSummary.running} из ${dockerSummary.total} контейнеров запущены`}
                      >
                        {dockerSummary.running}
                        <small>/{dockerSummary.total}</small>
                      </p>
                      <p className="head-metric__cap">контейнеров запущено</p>
                    </div>
                  )}
                </header>
                <DockerPage />
              </>
            ) : page === 'dispatcher' ? (
              <>
                <header className="page-head">
                  <div className="page-head__text">
                    <h1>Диспетчер</h1>
                    <p className="page-lede">{SECTION_LEDES.dispatcher}</p>
                  </div>
                </header>
                <DispatcherPage />
              </>
            ) : page === 'agents' ? (
              <AgentsPage currentUser={me.user.username} onUnauthorized={onUnauthorized} />
            ) : (
              <>
                <header className="page-head">
                  <div className="page-head__text">
                    <h1>Настройки</h1>
                    <p className="page-lede">{SECTION_LEDES.settings}</p>
                  </div>
                </header>
                <section className="panel">
                  <EmptyState
                    title="Раздел в разработке"
                    text="Профиль, категории уведомлений и тихие часы появятся в следующих задачах. Список устройств с отзывом уже доступен на дашборде."
                  />
                </section>
              </>
            )}
          </main>
        )}

        <footer className="foot">
          <span>Источник: API WhisperRig и WebSocket /api/v1/ws</span>
          <span>Время сервера: Asia/Novosibirsk (UTC+7)</span>
        </footer>
      </div>

      <nav className="bottom-nav" aria-label="Разделы на телефоне">
        {NAV_ITEMS.map((item) => (
          <button
            key={item.id}
            type="button"
            className="bottom-nav__link"
            aria-current={page === item.id ? 'page' : undefined}
            onClick={() => onPageChange(item.id)}
          >
            {item.label}
          </button>
        ))}
      </nav>

      {revokeDevice && (
        <ConfirmDialog
          title="Отозвать устройство?"
          text={
            revokeDevice.current
              ? `Сессия «${revokeDevice.name}» — текущая. После отзыва браузер выйдет из панели и потребуется войти снова.`
              : `Сессия «${revokeDevice.name}» завершится, и на устройстве потребуется войти заново.`
          }
          context={
            <span>
              {revokeDevice.kind === 'web' ? 'Веб' : 'Android'} · Вход:{' '}
              {formatDeviceDate(revokeDevice.created_at)}
            </span>
          }
          confirmLabel="Отозвать"
          danger
          busy={busy}
          onCancel={() => setRevokeDevice(null)}
          onConfirm={() => {
            const target = revokeDevice
            setRevokeDevice(null)
            onRevoke(target.id)
          }}
        />
      )}
      {toast && <Toast toast={toast} onDismiss={onDismissToast} />}
    </div>
  )
}

function formatDeviceDate(value: string): string {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('ru-RU')
}
