import { useCallback, useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { ApiError, apiFetch } from './api'
import type { Device, MeResponse } from './api'
import { Dashboard } from './Dashboard'
import { mergeNotifications } from './dashboard'
import type { DashboardData, NotificationItem } from './dashboard'
import type { PageId } from './nav'
import { useTheme } from './theme'
import type { Theme } from './theme'
import { LoadingState, ThemeToggle } from './ui'
import type { ToastMessage } from './ui'

function deviceName(): string {
  const platform = navigator.platform?.trim()
  return platform ? `Браузер (${platform})`.slice(0, 80) : 'Веб-браузер'
}

function LoginForm({
  busy,
  error,
  onLogin,
  theme,
  onThemeChange,
}: {
  busy: boolean
  error: string
  onLogin: (username: string, password: string) => void
  theme: Theme
  onThemeChange: (theme: Theme) => void
}) {
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    onLogin(username.trim(), password)
  }

  return (
    <main className="login-page">
      <section className="login-brand" aria-labelledby="login-h1">
        <div className="login-brand__top">
          <span className="brand">WhisperRig</span>
          <h1 id="login-h1">Пульт смены домашнего сервера</h1>
          <p>
            Вход в панель управления сервером whisperrig-server: дашборд служб, контейнеров и
            диспетчера, а также разделы YouTrack, OpenCode и Джарвиса.
          </p>
        </div>
        <div className="login-art">
          <svg width="180" height="48" viewBox="0 0 180 48" aria-hidden="true">
            <ellipse
              cx="90"
              cy="24"
              rx="82"
              ry="18"
              fill="none"
              stroke="var(--line-strong)"
              strokeWidth="1"
            />
            <ellipse
              cx="90"
              cy="24"
              rx="56"
              ry="12"
              fill="none"
              stroke="var(--line)"
              strokeWidth="1"
              transform="rotate(-12 90 24)"
            />
            <circle cx="90" cy="24" r="9" fill="var(--accent-soft)" stroke="var(--accent)" strokeWidth="1.5" />
            <circle cx="150" cy="18" r="3" fill="var(--cyan)" />
            <circle cx="34" cy="30" r="3" fill="var(--accent)" />
          </svg>
          <span>whisperrig-server, время сервера UTC+7 (Asia/Novosibirsk)</span>
        </div>
      </section>

      <section className="login-form-wrap" aria-labelledby="form-title">
        <form className="login-form" onSubmit={handleSubmit}>
          <div className="between">
            <h2 id="form-title">Вход в панель</h2>
            <ThemeToggle theme={theme} onChange={onThemeChange} />
          </div>
          {error && (
            <p className="banner banner--error" role="alert">
              <span className="banner__text">{error}</span>
            </p>
          )}
          <label className="field" htmlFor="login-user">
            <span className="field__label">Логин</span>
            <input
              id="login-user"
              name="username"
              type="text"
              value={username}
              onChange={(event) => setUsername(event.target.value)}
              autoComplete="username"
              autoCapitalize="none"
              required
              disabled={busy}
            />
          </label>
          <label className="field" htmlFor="login-pass">
            <span className="field__label">Пароль</span>
            <input
              id="login-pass"
              name="password"
              type="password"
              value={password}
              onChange={(event) => setPassword(event.target.value)}
              autoComplete="current-password"
              required
              disabled={busy}
            />
          </label>
          <button className="btn btn--primary btn--block" type="submit" disabled={busy}>
            {busy ? 'Входим…' : 'Войти'}
          </button>
          <p className="field__hint">
            Сессия браузера привязана к устройству и отзывается в списке устройств на дашборде.
          </p>
        </form>
      </section>
    </main>
  )
}

export default function App() {
  const [stage, setStage] = useState<'loading' | 'unauth' | 'authed'>('loading')
  const [me, setMe] = useState<MeResponse | null>(null)
  const [devices, setDevices] = useState<Device[]>([])
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const [dashboard, setDashboard] = useState<DashboardData | null>(null)
  const [dashboardLoading, setDashboardLoading] = useState(true)
  const [dashboardError, setDashboardError] = useState('')
  const [wsState, setWsState] = useState<'connecting' | 'connected' | 'disconnected'>('connecting')
  const [liveNotifications, setLiveNotifications] = useState<NotificationItem[]>([])
  const [page, setPage] = useState<PageId>('dashboard')
  const [toast, setToast] = useState<ToastMessage | null>(null)
  const { theme, setTheme } = useTheme()

  useEffect(() => {
    if (!toast) {
      return
    }
    const timer = window.setTimeout(() => setToast(null), 4500)
    return () => window.clearTimeout(timer)
  }, [toast])

  const loadDevices = useCallback(async () => {
    const data = await apiFetch<{ devices: Device[] }>('/api/v1/devices')
    setDevices(data.devices)
  }, [])

  const loadSession = useCallback(async () => {
    try {
      const data = await apiFetch<MeResponse>('/api/v1/me')
      setMe(data)
      await loadDevices()
      setError('')
      setStage('authed')
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setMe(null)
        setDevices([])
        setError('')
        setStage('unauth')
      } else {
        setError(err instanceof Error ? err.message : 'Ошибка загрузки')
        setStage('unauth')
      }
    }
  }, [loadDevices])

  useEffect(() => {
    // Начальная проверка cookie-сессии при загрузке страницы асинхронная.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadSession()
  }, [loadSession])

  const loadDashboard = useCallback(async () => {
    try {
      const data = await apiFetch<DashboardData>('/api/v1/dashboard')
      setDashboard(data)
      setDashboardError('')
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setMe(null)
        setDevices([])
        setDashboard(null)
        setDashboardLoading(true)
        setLiveNotifications([])
        setStage('unauth')
        return
      }
      setDashboardError(err instanceof Error ? err.message : 'Не удалось загрузить данные дашборда')
    } finally {
      setDashboardLoading(false)
    }
  }, [])

  useEffect(() => {
    if (stage !== 'authed') {
      return
    }
    let cancelled = false
    let socket: WebSocket | null = null
    let reconnectTimer: number | null = null

    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadDashboard()

    const connect = () => {
      const proto = window.location.protocol === 'https:' ? 'wss' : 'ws'
      socket = new WebSocket(`${proto}://${window.location.host}/api/v1/ws`)
      socket.onopen = () => {
        if (!cancelled) {
          setWsState('connected')
        }
      }
      socket.onmessage = (event) => {
        if (cancelled) {
          return
        }
        try {
          const raw = typeof event.data === 'string' ? event.data : ''
          const message = JSON.parse(raw) as {
            type?: string
            data?: DashboardData
            id?: number
            category?: string
            kind?: string
            severity?: string
            title?: string
            body?: string
            created_at?: string
          }
          if (message.type === 'dashboard' && message.data) {
            setDashboard(message.data)
            setDashboardError('')
            setDashboardLoading(false)
          } else if (
            message.type === 'notification' &&
            typeof message.id === 'number' &&
            typeof message.created_at === 'string'
          ) {
            const item: NotificationItem = {
              id: message.id,
              category: message.category ?? '',
              kind: message.kind ?? 'alert',
              severity: message.severity ?? 'warning',
              title: message.title ?? '',
              body: message.body ?? '',
              created_at: message.created_at,
            }
            setLiveNotifications((prev) => mergeNotifications(prev, [item], 20))
          } else if (message.type === 'ping') {
            socket?.send(JSON.stringify({ type: 'pong' }))
          }
        } catch {
          // Некорректное сообщение сервера пропускаем — следующее обновление придёт по таймеру.
        }
      }
      socket.onerror = () => {
        socket?.close()
      }
      socket.onclose = (event) => {
        if (cancelled) {
          return
        }
        if (event.code === 4401) {
          setMe(null)
          setDevices([])
          setDashboard(null)
          setDashboardLoading(true)
          setLiveNotifications([])
          setStage('unauth')
          return
        }
        setWsState('disconnected')
        reconnectTimer = window.setTimeout(connect, 3000)
      }
    }
    connect()

    return () => {
      cancelled = true
      if (reconnectTimer !== null) {
        window.clearTimeout(reconnectTimer)
      }
      if (socket) {
        socket.onclose = null
        socket.close()
      }
    }
  }, [stage, loadDashboard])

  const handleRetry = useCallback(() => {
    setDashboardLoading(true)
    void loadDashboard()
  }, [loadDashboard])

  const handleUnauthorized = useCallback(() => {
    setMe(null)
    setDevices([])
    setError('')
    setDashboard(null)
    setDashboardLoading(true)
    setDashboardError('')
    setLiveNotifications([])
    setWsState('connecting')
    setPage('dashboard')
    setToast(null)
    setStage('unauth')
  }, [])

  async function handleLogin(username: string, password: string) {
    setBusy(true)
    setError('')
    try {
      await apiFetch('/api/v1/auth/login', {
        method: 'POST',
        body: JSON.stringify({
          username,
          password,
          client: 'web',
          device_name: deviceName(),
        }),
      })
      await loadSession()
    } catch (err) {
      setError(err instanceof Error ? err.message : 'Не удалось войти')
    } finally {
      setBusy(false)
    }
  }

  async function handleLogout() {
    setBusy(true)
    setError('')
    try {
      await apiFetch('/api/v1/auth/logout', { method: 'POST' })
    } catch (err) {
      if (!(err instanceof ApiError) || err.status !== 401) {
        setError('Выход не подтверждён сервером. Проверьте соединение и повторите попытку.')
        return
      }
    } finally {
      setBusy(false)
    }
    setMe(null)
    setDevices([])
    setDashboard(null)
    setDashboardLoading(true)
    setDashboardError('')
    setLiveNotifications([])
    setWsState('connecting')
    setPage('dashboard')
    setToast(null)
    setStage('unauth')
  }

  async function handleRevoke(id: number) {
    setBusy(true)
    setError('')
    try {
      await apiFetch(`/api/v1/devices/${id}`, { method: 'DELETE' })
      if (me?.device.id === id) {
        setMe(null)
        setDevices([])
        setDashboard(null)
        setDashboardLoading(true)
        setDashboardError('')
        setLiveNotifications([])
        setWsState('connecting')
        setToast(null)
        setStage('unauth')
      } else {
        await loadDevices()
        setToast({ id: Date.now(), tone: 'ok', text: 'Устройство отозвано.' })
      }
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setMe(null)
        setDevices([])
        setLiveNotifications([])
        setToast(null)
        setStage('unauth')
      } else {
        setToast({
          id: Date.now(),
          tone: 'error',
          text: err instanceof Error ? err.message : 'Не удалось отозвать устройство',
        })
      }
    } finally {
      setBusy(false)
    }
  }

  if (stage === 'loading') {
    return (
      <main className="login-page login-page--loading">
        <LoadingState label="Проверка сессии…" />
      </main>
    )
  }

  if (stage === 'unauth' || !me) {
    return (
      <LoginForm
        busy={busy}
        error={error}
        onLogin={handleLogin}
        theme={theme}
        onThemeChange={setTheme}
      />
    )
  }

  return (
    <Dashboard
      me={me}
      devices={devices}
      busy={busy}
      error={error}
      dashboard={dashboard}
      dashboardLoading={dashboardLoading}
      dashboardError={dashboardError}
      wsState={wsState}
      liveNotifications={liveNotifications}
      page={page}
      theme={theme}
      toast={toast}
      onThemeChange={setTheme}
      onPageChange={setPage}
      onLogout={handleLogout}
      onRevoke={handleRevoke}
      onRetry={handleRetry}
      onUnauthorized={handleUnauthorized}
      onDismissToast={() => setToast(null)}
    />
  )
}
