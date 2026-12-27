import { useCallback, useEffect, useState } from 'react'
import { ApiError, apiFetch } from './api'
import type { Device, MeResponse } from './api'
import { EmptyState, ErrorState, LoadingState, SectionHero } from './ui'

type NotificationCategorySetting = {
  key: string
  label: string
  enabled: boolean
  source: string
}

type QuietHoursSetting = {
  enabled: boolean
  start: string
  end: string
  source: string
}

type NotificationSettings = {
  device_id: number
  categories: Record<string, boolean>
  items: NotificationCategorySetting[]
  quiet_hours: QuietHoursSetting
  defaults?: {
    categories_enabled: boolean
    quiet_hours: { enabled: boolean; start: string; end: string }
  }
}

type SettingsUpdateBody = {
  scope: 'device' | 'user'
  categories?: Record<string, boolean>
  quiet_hours?: { enabled: boolean; start: string; end: string }
}

const TIME_RE = /^([01]\d|2[0-3]):[0-5]\d$/

export function formatDeviceDate(value: string): string {
  const date = new Date(value)
  return Number.isNaN(date.getTime())
    ? value
    : date.toLocaleString('ru-RU', { timeZone: 'Asia/Novosibirsk' })
}

function deviceName(device: Device): string {
  return device.current ? `${device.name} · это устройство` : device.name
}

function sourceText(source: string): string {
  if (source === 'device') {
    return 'для этого устройства'
  }
  if (source === 'user') {
    return 'для пользователя'
  }
  return 'по умолчанию'
}

function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof ApiError || err instanceof Error) {
    return err.message || fallback
  }
  return fallback
}

export function SettingsPage({
  me,
  devices,
  busy,
  lede,
  onRequestRevoke,
  onLogout,
  onUnauthorized,
}: {
  me: MeResponse
  devices: Device[]
  busy: boolean
  lede: string
  onRequestRevoke: (device: Device) => void
  onLogout: () => void
  onUnauthorized: () => void
}) {
  const [settings, setSettings] = useState<NotificationSettings | null>(null)
  const [settingsLoading, setSettingsLoading] = useState(true)
  const [settingsError, setSettingsError] = useState('')
  const [saving, setSaving] = useState(false)
  const [actionError, setActionError] = useState('')
  const [notice, setNotice] = useState('')
  const [quietEnabled, setQuietEnabled] = useState(false)
  const [quietStart, setQuietStart] = useState('23:00')
  const [quietEnd, setQuietEnd] = useState('08:00')
  const [quietError, setQuietError] = useState('')

  const loadSettings = useCallback(async () => {
    setSettingsLoading(true)
    setSettingsError('')
    try {
      const data = await apiFetch<NotificationSettings>('/api/v1/settings/notifications')
      setSettings(data)
      setQuietEnabled(data.quiet_hours.enabled)
      setQuietStart(data.quiet_hours.start)
      setQuietEnd(data.quiet_hours.end)
      setQuietError('')
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        onUnauthorized()
        return
      }
      setSettingsError(errorMessage(err, 'Не удалось загрузить настройки уведомлений'))
    } finally {
      setSettingsLoading(false)
    }
  }, [onUnauthorized])

  useEffect(() => {
    // Настройки уведомлений загружаются один раз при открытии раздела.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadSettings()
  }, [loadSettings])

  async function updateNotificationSettings(body: SettingsUpdateBody): Promise<NotificationSettings | null> {
    setSaving(true)
    setActionError('')
    setNotice('')
    try {
      const data = await apiFetch<NotificationSettings>('/api/v1/settings/notifications', {
        method: 'PUT',
        body: JSON.stringify(body),
      })
      setSettings(data)
      return data
    } catch (err) {
      if (err instanceof ApiError && err.status === 401) {
        onUnauthorized()
        return null
      }
      setActionError(errorMessage(err, 'Не удалось сохранить настройки уведомлений'))
      return null
    } finally {
      setSaving(false)
    }
  }

  async function toggleCategory(item: NotificationCategorySetting, enabled: boolean) {
    if (saving) {
      return
    }
    setQuietError('')
    const updated = await updateNotificationSettings({
      scope: 'device',
      categories: { [item.key]: enabled },
    })
    if (updated) {
      setNotice(`Категория «${item.label}» ${enabled ? 'включена' : 'выключена'}.`)
    }
  }

  async function saveQuietHours() {
    if (saving) {
      return
    }
    setQuietError('')
    const start = quietStart.trim()
    const end = quietEnd.trim()
    if (!TIME_RE.test(start) || !TIME_RE.test(end)) {
      setQuietError('Время должно быть в формате ЧЧ:ММ, например 23:00.')
      return
    }
    if (start === end) {
      setQuietError('Начало и конец тихих часов не должны совпадать.')
      return
    }
    const updated = await updateNotificationSettings({
      scope: 'device',
      quiet_hours: { enabled: quietEnabled, start, end },
    })
    if (updated) {
      setQuietEnabled(updated.quiet_hours.enabled)
      setQuietStart(updated.quiet_hours.start)
      setQuietEnd(updated.quiet_hours.end)
      setNotice('Тихие часы сохранены.')
    }
  }

  const categories =
    settings?.items && settings.items.length > 0
      ? settings.items
      : Object.entries(settings?.categories ?? {}).map(([key, enabled]) => ({
          key,
          label: key,
          enabled,
          source: 'default',
        }))
  const deviceKind = me.device.kind === 'android' ? 'Android' : 'Веб'

  return (
    <div className="server-page settings-page">
      <SectionHero
        title="Настройки"
        lede={lede}
        metric={{
          value: devices.length,
          label: 'активных устройств',
          ariaLabel: `Активных устройств: ${devices.length}`,
        }}
      />

      <section className="panel" aria-labelledby="settings-profile-title">
        <div className="panel__head">
          <h2 className="panel__title" id="settings-profile-title">
            Профиль
          </h2>
          <span className="panel__meta">только чтение</span>
        </div>
        <dl className="settings-list">
          <div className="settings-row">
            <dt>Пользователь</dt>
            <dd>{me.user.username}</dd>
          </div>
          <div className="settings-row">
            <dt>Текущее устройство</dt>
            <dd>
              {me.device.name} · {deviceKind}
            </dd>
          </div>
          <div className="settings-row">
            <dt>Вход в панель</dt>
            <dd>{formatDeviceDate(me.device.created_at)}</dd>
          </div>
        </dl>
        <div className="cluster">
          <button type="button" className="btn" onClick={onLogout} disabled={busy}>
            Выйти из аккаунта
          </button>
        </div>
      </section>

      <section className="panel" aria-labelledby="settings-devices-title">
        <div className="panel__head">
          <h2 className="panel__title" id="settings-devices-title">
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

      <section className="panel" aria-labelledby="settings-notifications-title">
        <div className="panel__head">
          <h2 className="panel__title" id="settings-notifications-title">
            Категории уведомлений
          </h2>
          <span className="panel__meta">для этого устройства</span>
        </div>
        {(actionError || notice) && (
          <p
            className={actionError ? 'banner banner--error' : 'banner banner--ok'}
            role={actionError ? 'alert' : 'status'}
          >
            <span className="banner__text">{actionError || notice}</span>
          </p>
        )}
        {settingsLoading && !settings ? (
          <LoadingState label="Загрузка настроек уведомлений…" />
        ) : settingsError ? (
          <ErrorState
            title="Настройки недоступны"
            text={settingsError}
            actionLabel="Повторить"
            onAction={() => void loadSettings()}
            busy={settingsLoading}
          />
        ) : (
          <ul className="settings-toggle-list">
            {categories.map((item) => {
              const checked = settings?.categories[item.key] ?? item.enabled
              return (
                <li key={item.key} className="settings-toggle-row">
                  <div className="settings-toggle-row__text">
                    <span className="settings-toggle-row__label">{item.label}</span>
                    <span className="muted small">{sourceText(item.source)}</span>
                  </div>
                  <button
                    type="button"
                    className="switch"
                    role="switch"
                    aria-checked={checked}
                    aria-label={`${item.label}: ${checked ? 'включено' : 'выключено'}`}
                    disabled={saving || busy}
                    onClick={() => void toggleCategory(item, !checked)}
                  >
                    <span className="switch__track">
                      <span className="switch__thumb" />
                    </span>
                  </button>
                </li>
              )
            })}
          </ul>
        )}
      </section>

      <section className="panel" aria-labelledby="settings-quiet-title">
        <div className="panel__head">
          <h2 className="panel__title" id="settings-quiet-title">
            Тихие часы
          </h2>
          <span className="panel__meta">уведомления не приходят в этот интервал</span>
        </div>
        <p className="muted small">
          Например, 23:00–08:00: уведомления накапливаются и не будят ночью. Настройка действует на
          это устройство.
        </p>
        <div className="settings-quiet-row">
          <button
            type="button"
            className="switch"
            role="switch"
            aria-checked={quietEnabled}
            aria-label="Тихие часы"
            disabled={settingsLoading || saving || busy}
            onClick={() => {
              setQuietEnabled((value) => !value)
              setQuietError('')
              setNotice('')
            }}
          >
            <span className="switch__track">
              <span className="switch__thumb" />
            </span>
            <span>{quietEnabled ? 'Включены' : 'Выключены'}</span>
          </button>
          <label className="field settings-time-field" htmlFor="settings-quiet-start">
            <span className="field__label">Начало</span>
            <input
              id="settings-quiet-start"
              type="text"
              inputMode="numeric"
              placeholder="23:00"
              value={quietStart}
              onChange={(event) => {
                setQuietStart(event.target.value)
                setQuietError('')
                setNotice('')
              }}
              disabled={settingsLoading || saving || busy}
              aria-invalid={Boolean(quietError)}
              aria-describedby={quietError ? 'settings-quiet-error' : undefined}
            />
          </label>
          <label className="field settings-time-field" htmlFor="settings-quiet-end">
            <span className="field__label">Конец</span>
            <input
              id="settings-quiet-end"
              type="text"
              inputMode="numeric"
              placeholder="08:00"
              value={quietEnd}
              onChange={(event) => {
                setQuietEnd(event.target.value)
                setQuietError('')
                setNotice('')
              }}
              disabled={settingsLoading || saving || busy}
              aria-invalid={Boolean(quietError)}
              aria-describedby={quietError ? 'settings-quiet-error' : undefined}
            />
          </label>
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => void saveQuietHours()}
            disabled={settingsLoading || saving || busy || !settings}
          >
            {saving ? 'Сохраняем…' : 'Сохранить тихие часы'}
          </button>
        </div>
        {quietError && (
          <p className="field__error" id="settings-quiet-error" role="alert">
            {quietError}
          </p>
        )}
      </section>
    </div>
  )
}
