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
  formatTime,
  formatUptime,
  problemTileStatus,
  serverTileStatus,
  serviceStateText,
} from './dashboard'
import type { DashboardData, DispatcherJob, SectionStatus } from './dashboard'
import { DispatcherPage } from './DispatcherPage'
import { JarvisPage } from './JarvisPage'
import { OpenCodePage } from './OpenCode'
import { DockerPage } from './DockerPage'
import { ServerPage } from './ServerPage'
import { YouTrackPage } from './YouTrack'

const TEMPERATURE_KEYS = ['cpu', 'gpu', 'nvme'] as const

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
    <section className={`tile${className ? ` ${className}` : ''}`}>
      <header className="tile-header">
        <h2>{title}</h2>
        <span className={`badge badge-${status}`}>{statusText(status)}</span>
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
  onPageChange: (page: 'dashboard' | 'server' | 'docker' | 'dispatcher' | 'jarvis') => void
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
                      <span className={`badge badge-${backup.status}`}>
                        {statusText(backup.status)}
                      </span>{' '}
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
          <ul className="status-list">
            {data.sections.dispatcher.active_jobs.map((job, index) => (
              <li key={`${jobValue(job, 'issue')}-${index}`}>
                <span className="status-name">
                  {jobValue(job, 'issue')} · {jobValue(job, 'role')}
                </span>
                <span className="muted small">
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
          className="secondary small-button"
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
          className="secondary small-button"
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

      <Tile
        title="Проблемы"
        status={problemTileStatus(data)}
        error={null}
      >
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
  onPageChange,
  onLogout,
  onRevoke,
  onRetry,
  onUnauthorized,
}: {
  me: MeResponse
  devices: Device[]
  busy: boolean
  error: string
  dashboard: DashboardData | null
  dashboardLoading: boolean
  dashboardError: string
  wsState: 'connecting' | 'connected' | 'disconnected'
  page: 'dashboard' | 'server' | 'docker' | 'dispatcher' | 'opencode' | 'jarvis' | 'youtrack'
  onPageChange: (
    page: 'dashboard' | 'server' | 'docker' | 'dispatcher' | 'opencode' | 'jarvis' | 'youtrack',
  ) => void
  onLogout: () => void
  onRevoke: (id: number) => void
  onRetry: () => void
  onUnauthorized: () => void
}) {
  return (
    <main className="dashboard-page">
      <header className="card topbar">
        <div>
          <h1>WhisperRig</h1>
          <p className="muted">Пользователь: {me.user.username}</p>
        </div>
        <div className="topbar-actions">
          <span className={`connection connection-${wsState}`}>
            {wsState === 'connected'
              ? 'Онлайн'
              : wsState === 'connecting'
                ? 'Подключение…'
                : 'Нет соединения'}
          </span>
          {dashboard && <span className="muted small">Данные: {formatTime(dashboard.generated_at)}</span>}
          <button type="button" className="secondary" onClick={onLogout} disabled={busy}>
            Выйти
          </button>
        </div>
      </header>

      <nav className="nav-tabs" aria-label="Разделы">
        <button
          type="button"
          className={page === 'dashboard' ? 'tab tab-active' : 'tab'}
          onClick={() => onPageChange('dashboard')}
          aria-current={page === 'dashboard' ? 'page' : undefined}
        >
          Дашборд
        </button>
        <button
          type="button"
          className={page === 'server' ? 'tab tab-active' : 'tab'}
          onClick={() => onPageChange('server')}
          aria-current={page === 'server' ? 'page' : undefined}
        >
          Сервер
        </button>
        <button
          type="button"
          className={page === 'docker' ? 'tab tab-active' : 'tab'}
          onClick={() => onPageChange('docker')}
          aria-current={page === 'docker' ? 'page' : undefined}
        >
          Docker
        </button>
        <button
          type="button"
          className={page === 'dispatcher' ? 'tab tab-active' : 'tab'}
          onClick={() => onPageChange('dispatcher')}
          aria-current={page === 'dispatcher' ? 'page' : undefined}
        >
          Диспетчер
        </button>
        <button
          type="button"
          className={page === 'opencode' ? 'tab tab-active' : 'tab'}
          onClick={() => onPageChange('opencode')}
          aria-current={page === 'opencode' ? 'page' : undefined}
        >
          OpenCode
        </button>
        <button
          type="button"
          className={page === 'jarvis' ? 'tab tab-active' : 'tab'}
          onClick={() => onPageChange('jarvis')}
          aria-current={page === 'jarvis' ? 'page' : undefined}
        >
          Джарвис
        </button>
        <button
          type="button"
          className={page === 'youtrack' ? 'tab tab-active' : 'tab'}
          onClick={() => onPageChange('youtrack')}
          aria-current={page === 'youtrack' ? 'page' : undefined}
        >
          YouTrack
        </button>
      </nav>

      {wsState === 'disconnected' && (
        <p className="banner banner-warning" role="status">
          Соединение потеряно — данные могли устареть. Идёт переподключение…
        </p>
      )}
      {error && (
        <p className="error" role="alert">
          {error}
        </p>
      )}

      {page === 'opencode' ? (
        <OpenCodePage onUnauthorized={onUnauthorized} />
      ) : page === 'jarvis' ? (
        <JarvisPage onUnauthorized={onUnauthorized} />
      ) : page === 'youtrack' ? (
        <YouTrackPage onUnauthorized={onUnauthorized} />
      ) : page === 'server' ? (
        <ServerPage
          dashboard={dashboard}
          dashboardLoading={dashboardLoading}
          dashboardError={dashboardError}
          onRefresh={onRetry}
        />
      ) : page === 'docker' ? (
        <DockerPage />
      ) : page === 'dispatcher' ? (
        <DispatcherPage />
      ) : dashboardLoading && !dashboard ? (
        <p className="muted">Загрузка данных дашборда…</p>
      ) : dashboard ? (
        <>
          {dashboardError && (
            <p className="banner banner-error" role="alert">
              {dashboardError}
            </p>
          )}
          <DashboardTiles data={dashboard} onPageChange={onPageChange} />
        </>
      ) : (
        <section className="card">
          <p className="error" role="alert">
            {dashboardError || 'Не удалось загрузить данные дашборда'}
          </p>
          <button type="button" onClick={onRetry} disabled={busy}>
            Повторить
          </button>
        </section>
      )}

      {page === 'dashboard' && (
      <section className="card">
        <h2>Устройства</h2>
        {devices.length === 0 ? (
          <p className="muted">Активных устройств нет.</p>
        ) : (
          <ul className="devices">
            {devices.map((device) => (
              <li key={device.id}>
                <div>
                  <strong>{device.name}</strong>{' '}
                  <span className="muted">
                    {device.kind === 'web' ? 'Веб' : 'Android'}
                    {device.current ? ' · это устройство' : ''}
                  </span>
                  <div className="muted small">
                    Вход: {formatDeviceDate(device.created_at)} · Активность:{' '}
                    {formatDeviceDate(device.last_seen_at)}
                  </div>
                </div>
                <button
                  type="button"
                  className="secondary"
                  onClick={() => onRevoke(device.id)}
                  disabled={busy}
                  aria-label={`Отозвать ${deviceName(device)}`}
                >
                  Отозвать
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>
      )}
    </main>
  )
}

function formatDeviceDate(value: string): string {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('ru-RU')
}
