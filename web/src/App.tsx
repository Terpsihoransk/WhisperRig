import { useCallback, useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { ApiError, apiFetch } from './api'
import type { Device, MeResponse } from './api'
import { OpenCodePage } from './OpenCode'

function deviceName(): string {
  const platform = navigator.platform?.trim()
  return platform ? `Браузер (${platform})`.slice(0, 80) : 'Веб-браузер'
}

function formatDate(value: string): string {
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? value : date.toLocaleString('ru-RU')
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

function Dashboard({
  me,
  devices,
  busy,
  error,
  onLogout,
  onRevoke,
}: {
  me: MeResponse
  devices: Device[]
  busy: boolean
  error: string
  onLogout: () => void
  onRevoke: (id: number) => void
}) {
  return (
    <main className="page">
      <section className="card wide">
        <header className="row">
          <div>
            <h1>WhisperRig</h1>
            <p className="muted">Вы вошли как {me.user.username}</p>
          </div>
          <button type="button" className="secondary" onClick={onLogout} disabled={busy}>
            Выйти
          </button>
        </header>
        {error && (
          <p className="error" role="alert">
            {error}
          </p>
        )}
        <p>
          Каркас панели готов. Разделы дашборда, сервера, Docker, диспетчера, YouTrack, OpenCode и
          Джарвиса появятся в следующих задачах.
        </p>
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
                    Вход: {formatDate(device.created_at)} · Активность: {formatDate(device.last_seen_at)}
                  </div>
                </div>
                <button
                  type="button"
                  className="secondary"
                  onClick={() => onRevoke(device.id)}
                  disabled={busy}
                >
                  Отозвать
                </button>
              </li>
            ))}
          </ul>
        )}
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
  const [page, setPage] = useState<'dashboard' | 'opencode'>('dashboard')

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
      setPage('dashboard')
      setStage('unauth')
      setBusy(false)
    }
  }

  const handleUnauthorized = useCallback(() => {
    setMe(null)
    setDevices([])
    setError('')
    setPage('dashboard')
    setStage('unauth')
  }, [])

  async function handleRevoke(id: number) {
    setBusy(true)
    setError('')
    try {
      await apiFetch(`/api/v1/devices/${id}`, { method: 'DELETE' })
      if (me?.device.id === id) {
        setMe(null)
        setDevices([])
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
    <div className="authed-shell">
      <nav className="app-nav" aria-label="Разделы">
        <span className="app-nav__brand">WhisperRig</span>
        <button
          type="button"
          className={`app-nav__item${page === 'dashboard' ? ' app-nav__item--active' : ''}`}
          aria-current={page === 'dashboard' ? 'page' : undefined}
          onClick={() => setPage('dashboard')}
        >
          Панель
        </button>
        <button
          type="button"
          className={`app-nav__item${page === 'opencode' ? ' app-nav__item--active' : ''}`}
          aria-current={page === 'opencode' ? 'page' : undefined}
          onClick={() => setPage('opencode')}
        >
          OpenCode
        </button>
        <span className="app-nav__user">{me.user.username}</span>
      </nav>
      {page === 'opencode' ? (
        <OpenCodePage onUnauthorized={handleUnauthorized} />
      ) : (
        <Dashboard
          me={me}
          devices={devices}
          busy={busy}
          error={error}
          onLogout={handleLogout}
          onRevoke={handleRevoke}
        />
      )}
    </div>
  )
}
