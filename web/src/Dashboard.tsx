import { useEffect, useState } from 'react'
import type { Device, MeResponse } from './api'
import { formatSnapshotTime } from './dashboard'
import type { DashboardData } from './dashboard'
import { AgentsPage } from './AgentsPage'
import { DashboardScreen } from './DashboardScreen'
import { DispatcherPage } from './DispatcherPage'
import { JarvisPage } from './JarvisPage'
import { NAV_ITEMS } from './nav'
import type { PageId } from './nav'
import { OpenCodePage } from './OpenCode'
import { DockerPage } from './DockerPage'
import { ProjectPage } from './ProjectPage'
import { ServerPage } from './ServerPage'
import type { Theme } from './theme'
import { ConfirmDialog, EmptyState, OfflineBanner, ThemeToggle, Toast } from './ui'
import type { ToastMessage } from './ui'
import { YouTrackPage } from './YouTrack'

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
  const [projectName, setProjectName] = useState('')
  const [dispatcherLog, setDispatcherLog] = useState<string | null>(null)
  const [openCodeSession, setOpenCodeSession] = useState<string | null>(null)
  const [youTrackIssue, setYouTrackIssue] = useState<string | null>(null)
  const clock = usePageClock()
  const activeNavPage: PageId = page === 'project' ? 'dispatcher' : page
  const currentSection = NAV_ITEMS.find((item) => item.id === activeNavPage) ?? NAV_ITEMS[0]
  const snapshotTime = dashboard ? formatSnapshotTime(dashboard.generated_at) : null
  const userInitial = (me.user.username.trim()[0] ?? '?').toUpperCase()
  const deviceKind = me.device.kind === 'android' ? 'Android' : 'Веб'
  const liveText =
    wsState === 'connected'
      ? 'поток жив'
      : wsState === 'connecting'
        ? 'подключение…'
        : 'поток прерван'
  const liveClass =
    wsState === 'connected'
      ? 'live'
      : wsState === 'connecting'
        ? 'live live--warn'
        : 'live live--error'

  function changePage(next: PageId) {
    if (next !== 'dispatcher') {
      setDispatcherLog(null)
    }
    if (next !== 'opencode') {
      setOpenCodeSession(null)
    }
    if (next !== 'youtrack') {
      setYouTrackIssue(null)
    }
    onPageChange(next)
  }

  function openProject(name: string) {
    if (!name) {
      return
    }
    setProjectName(name)
    setDispatcherLog(null)
    setOpenCodeSession(null)
    setYouTrackIssue(null)
    onPageChange('project')
  }

  function openDispatcherLog(name: string) {
    setDispatcherLog(name)
    onPageChange('dispatcher')
  }

  function openOpenCodeSession(sessionId: string) {
    setOpenCodeSession(sessionId)
    onPageChange('opencode')
  }

  function openYouTrackIssue(issue: string) {
    setYouTrackIssue(issue)
    onPageChange('youtrack')
  }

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
                  aria-current={activeNavPage === item.id ? 'page' : undefined}
                  onClick={() => changePage(item.id)}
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
          <p className="crumb">
            {page === 'project'
              ? `диспетчер / проекты / ${projectName} / следы мышления`
              : `${currentSection.label.toLowerCase()} / нейроконтур смены`}
          </p>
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
            <OpenCodePage
              initialSessionId={openCodeSession ?? undefined}
              onUnauthorized={onUnauthorized}
            />
          </div>
        ) : page === 'jarvis' ? (
          <div className="shell-embed">
            <JarvisPage onUnauthorized={onUnauthorized} />
          </div>
        ) : page === 'youtrack' ? (
          <div className="shell-embed">
            <YouTrackPage
              initialIssueId={youTrackIssue ?? undefined}
              onUnauthorized={onUnauthorized}
            />
          </div>
        ) : page === 'project' && projectName ? (
          <main className="page" id="main">
            <ProjectPage
              project={projectName}
              onBack={() => changePage('dispatcher')}
              onOpenLog={openDispatcherLog}
              onOpenSession={openOpenCodeSession}
              onOpenIssue={openYouTrackIssue}
              onUnauthorized={onUnauthorized}
            />
          </main>
        ) : (
          <main className={page === 'dashboard' ? 'page dashboard-page' : 'page'} id="main">
            {page === 'dashboard' ? (
              <>
                <DashboardScreen
                  dashboard={dashboard}
                  dashboardLoading={dashboardLoading}
                  dashboardError={dashboardError}
                  busy={busy}
                  onPageChange={changePage}
                  onOpenProject={openProject}
                  onRetry={onRetry}
                />
                <DevicesPanel
                  devices={devices}
                  busy={busy}
                  onRequestRevoke={setRevokeDevice}
                />
              </>
            ) : page === 'server' ? (
              <ServerPage
                dashboard={dashboard}
                dashboardLoading={dashboardLoading}
                dashboardError={dashboardError}
                onRefresh={onRetry}
                lede={SECTION_LEDES.server}
              />
            ) : page === 'docker' ? (
              <>
                <header className="page-head">
                  <div className="page-head__text">
                    <h1>Docker</h1>
                    <p className="page-lede">{SECTION_LEDES.docker}</p>
                  </div>
                  {dashboard?.docker.summary && (
                    <div className="page-head__metric">
                      <p
                        className="head-metric"
                        aria-label={`${dashboard.docker.summary.running} из ${dashboard.docker.summary.total} контейнеров запущены`}
                      >
                        {dashboard.docker.summary.running}
                        <small>/{dashboard.docker.summary.total}</small>
                      </p>
                      <p className="head-metric__cap">контейнеров запущено</p>
                    </div>
                  )}
                </header>
                <DockerPage />
              </>
            ) : page === 'dispatcher' ? (
              <DispatcherPage
                lede={SECTION_LEDES.dispatcher}
                initialLog={dispatcherLog}
                onOpenProject={openProject}
              />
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
            aria-current={activeNavPage === item.id ? 'page' : undefined}
            onClick={() => changePage(item.id)}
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
  return Number.isNaN(date.getTime())
    ? value
    : date.toLocaleString('ru-RU', { timeZone: 'Asia/Novosibirsk' })
}
