import { useCallback, useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { ApiError, apiFetch } from './api'
import type { Device, MeResponse } from './api'
import { Dashboard } from './Dashboard'
import type { DashboardData } from './dashboard'

function deviceName(): string {
  const platform = navigator.platform?.trim()
  return platform ? `Браузер (${platform})`.slice(0, 80) : 'Веб-браузер'
}

function LoginForm({
  busy,
  error,
  onLogin,
}: {
  busy: boolean
  error: string
  onLogin: (username: string, password: string) => void
}) {
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')

  function handleSubmit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    onLogin(username.trim(), password)
  }

  return (
    <main className="page">
      <form className="card" onSubmit={handleSubmit}>
        <h1>WhisperRig</h1>
        <p className="muted">Вход в панель управления сервером</p>
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <label>
          Логин
          <input
            value={username}
            onChange={(event) => setUsername(event.target.value)}
            autoComplete="username"
            autoCapitalize="none"
            required
            disabled={busy}
          />
        </label>
        <label>
          Пароль
          <input
            type="password"
            value={password}
            onChange={(event) => setPassword(event.target.value)}
            autoComplete="current-password"
            required
            disabled={busy}
          />
        </label>
        <button type="submit" disabled={busy}>
          {busy ? 'Входим…' : 'Войти'}
        </button>
      </form>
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
  const [page, setPage] = useState<
    'dashboard' | 'server' | 'docker' | 'dispatcher' | 'opencode' | 'jarvis' | 'youtrack'
  >('dashboard')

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
          const message = JSON.parse(raw) as { type?: string; data?: DashboardData }
          if (message.type === 'dashboard' && message.data) {
            setDashboard(message.data)
            setDashboardError('')
            setDashboardLoading(false)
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
    setWsState('connecting')
    setPage('dashboard')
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
        setError(err instanceof Error ? err.message : 'Не удалось выйти')
      }
    } finally {
      setMe(null)
      setDevices([])
      setDashboard(null)
      setDashboardLoading(true)
      setDashboardError('')
      setWsState('connecting')
      setPage('dashboard')
      setStage('unauth')
      setBusy(false)
    }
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
        setWsState('connecting')
        setStage('unauth')
      } else {
        await loadDevices()
      }
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        setMe(null)
        setDevices([])
        setStage('unauth')
      } else {
        setError(err instanceof Error ? err.message : 'Не удалось отозвать устройство')
      }
    } finally {
      setBusy(false)
    }
  }

  if (stage === 'loading') {
    return (
      <main className="page">
        <p className="muted">Загрузка…</p>
      </main>
    )
  }

  if (stage === 'unauth' || !me) {
    return <LoginForm busy={busy} error={error} onLogin={handleLogin} />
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
      page={page}
      onPageChange={setPage}
      onLogout={handleLogout}
      onRevoke={handleRevoke}
      onRetry={handleRetry}
      onUnauthorized={handleUnauthorized}
    />
  )
}
