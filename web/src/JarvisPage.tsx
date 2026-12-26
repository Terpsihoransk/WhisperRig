import { useCallback, useEffect, useState } from 'react'
import type { FormEvent } from 'react'
import { ApiError, apiFetch } from './api'
import {
  createJarvisReminder,
  deleteJarvisReminder,
  fetchJarvisAudit,
  fetchJarvisStatus,
  runJarvisCommand,
  setJarvisAlarm,
  setJarvisOpenCode,
  testJarvisAlarm,
  updateJarvisReminder,
} from './jarvis'
import type {
  JarvisAuditItem,
  JarvisCommandResponse,
  JarvisReminder,
  JarvisStatusResponse,
} from './jarvis'
import type { ActionResult, Confirmation } from './server'
import './jarvis.css'

const SERVICE_UNIT = 'jarvis-voice'

type ReminderForm = {
  mode: 'create' | 'edit'
  id: string
  kind: 'timer' | 'reminder'
  text: string
  dueLocal: string
}

type ServiceDialog = {
  action: string
  label: string
  description: string
}

function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof ApiError || err instanceof Error) {
    return err.message || fallback
  }
  return fallback
}

function isUnauthorized(err: unknown): boolean {
  return err instanceof ApiError && err.status === 401
}

function pad2(value: number): string {
  return String(value).padStart(2, '0')
}

function toLocalInput(seconds: number): string {
  const date = new Date(seconds * 1000)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  return `${date.getFullYear()}-${pad2(date.getMonth() + 1)}-${pad2(date.getDate())}T${pad2(date.getHours())}:${pad2(date.getMinutes())}`
}

function fromLocalInput(value: string): number | null {
  const ms = new Date(value).getTime()
  if (Number.isNaN(ms)) {
    return null
  }
  const seconds = Math.floor(ms / 1000)
  return seconds > 0 ? seconds : null
}

function formatDue(seconds: number): string {
  const date = new Date(seconds * 1000)
  if (Number.isNaN(date.getTime())) {
    return '—'
  }
  return date.toLocaleString('ru-RU', {
    day: '2-digit',
    month: '2-digit',
    year: 'numeric',
    hour: '2-digit',
    minute: '2-digit',
  })
}

function formatAuditTime(value?: string): string {
  if (!value) {
    return '—'
  }
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) {
    return value
  }
  return date.toLocaleString('ru-RU')
}

function kindLabel(kind: JarvisReminder['kind']): string {
  return kind === 'timer' ? 'Таймер' : 'Напоминание'
}

function Switch({
  checked,
  onChange,
  label,
  disabled,
}: {
  checked: boolean
  onChange: () => void
  label: string
  disabled?: boolean
}) {
  return (
    <button
      type="button"
      role="switch"
      aria-checked={checked}
      aria-label={label}
      className="jr-switch"
      onClick={onChange}
      disabled={disabled}
    >
      <span className="jr-switch-track">
        <span className="jr-switch-thumb" />
      </span>
    </button>
  )
}

export function JarvisPage({ onUnauthorized }: { onUnauthorized: () => void }) {
  const [status, setStatus] = useState<JarvisStatusResponse | null>(null)
  const [audit, setAudit] = useState<JarvisAuditItem[]>([])
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [actionError, setActionError] = useState('')
  const [actionResult, setActionResult] = useState<{ ok: boolean; message: string } | null>(null)
  const [busy, setBusy] = useState(false)
  const [reminderDialog, setReminderDialog] = useState<ReminderForm | null>(null)
  const [formError, setFormError] = useState('')
  const [deleteTarget, setDeleteTarget] = useState<JarvisReminder | null>(null)
  const [commandText, setCommandText] = useState('')
  const [commandBusy, setCommandBusy] = useState(false)
  const [commandResult, setCommandResult] = useState<JarvisCommandResponse | null>(null)
  const [commandError, setCommandError] = useState('')
  const [serviceDialog, setServiceDialog] = useState<ServiceDialog | null>(null)
  const [pending, setPending] = useState<Confirmation | null>(null)

  const loadStatus = useCallback(
    async (showSpinner = false) => {
      if (showSpinner) {
        setLoading(true)
      }
      try {
        const data = await fetchJarvisStatus()
        setStatus(data)
        setError('')
        if (data.available) {
          try {
            const auditData = await fetchJarvisAudit(50, 'all')
            setAudit(auditData.items)
          } catch (err) {
            if (isUnauthorized(err)) {
              onUnauthorized()
              return
            }
            setAudit([])
          }
        } else {
          setAudit([])
        }
      } catch (err) {
        if (isUnauthorized(err)) {
          onUnauthorized()
          return
        }
        setError(errorMessage(err, 'Не удалось загрузить состояние Джарвиса'))
      } finally {
        if (showSpinner) {
          setLoading(false)
        }
      }
    },
    [onUnauthorized],
  )

  useEffect(() => {
    // Начальная загрузка и опрос каждые 5 секунд, пока открыт раздел.
    // eslint-disable-next-line react-hooks/set-state-in-effect
    void loadStatus(true)
    const timer = window.setInterval(() => {
      void loadStatus()
    }, 5000)
    return () => window.clearInterval(timer)
  }, [loadStatus])

  const service = status?.service
  const available = Boolean(status?.available)
  const jarvis = status?.jarvis ?? null
  const serviceActive = service?.active === true
  const reminders = jarvis?.reminders.items ?? []

  async function perform(fn: () => Promise<string | void>) {
    setBusy(true)
    setActionError('')
    setActionResult(null)
    try {
      const message = await fn()
      if (message) {
        setActionResult({ ok: true, message })
      }
      await loadStatus()
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
        return
      }
      setActionError(errorMessage(err, 'Не удалось выполнить действие'))
    } finally {
      setBusy(false)
    }
  }

  function toggleAlarm() {
    if (!jarvis || !available) {
      return
    }
    const next = !jarvis.alarm.enabled
    void perform(async () => {
      await setJarvisAlarm(next)
      return next ? 'Будильник включён' : 'Будильник выключен'
    })
  }

  function toggleOpenCode() {
    if (!jarvis || !available) {
      return
    }
    const next = !jarvis.settings.opencode_enabled
    void perform(async () => {
      await setJarvisOpenCode(next)
      return next ? 'Поход в OpenCode включён' : 'Поход в OpenCode выключен'
    })
  }

  function startAlarmTest() {
    void perform(async () => {
      const result = await testJarvisAlarm()
      return result.scheduled ? 'Тест будильника запущен' : 'Тест будильника уже запланирован'
    })
  }

  function openCreateReminder() {
    setFormError('')
    setReminderDialog({
      mode: 'create',
      id: '',
      kind: 'reminder',
      text: '',
      dueLocal: toLocalInput(Math.floor(Date.now() / 1000) + 3600),
    })
  }

  function openEditReminder(item: JarvisReminder) {
    setFormError('')
    setReminderDialog({
      mode: 'edit',
      id: item.id,
      kind: item.kind,
      text: item.text,
      dueLocal: toLocalInput(item.due),
    })
  }

  async function submitReminder(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!reminderDialog) {
      return
    }
    const text = reminderDialog.text.trim()
    const due = fromLocalInput(reminderDialog.dueLocal)
    if (!text) {
      setFormError('Укажите текст напоминания')
      return
    }
    if (due === null) {
      setFormError('Укажите корректное время')
      return
    }
    setFormError('')
    setActionError('')
    setActionResult(null)
    setBusy(true)
    try {
      if (reminderDialog.mode === 'create') {
        await createJarvisReminder({ kind: reminderDialog.kind, due, text })
      } else {
        await updateJarvisReminder(reminderDialog.id, {
          kind: reminderDialog.kind,
          due,
          text,
        })
      }
      setReminderDialog(null)
      setActionResult({
        ok: true,
        message: reminderDialog.mode === 'create' ? 'Напоминание создано' : 'Напоминание сохранено',
      })
      await loadStatus()
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
        return
      }
      setFormError(errorMessage(err, 'Не удалось сохранить напоминание'))
    } finally {
      setBusy(false)
    }
  }

  async function confirmDeleteReminder() {
    if (!deleteTarget) {
      return
    }
    setActionError('')
    setActionResult(null)
    setBusy(true)
    try {
      const result = await deleteJarvisReminder(deleteTarget.id)
      setDeleteTarget(null)
      setActionResult({
        ok: true,
        message: result.deleted ? 'Напоминание удалено' : 'Напоминание уже удалено',
      })
      await loadStatus()
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
        return
      }
      setActionError(errorMessage(err, 'Не удалось удалить напоминание'))
      setDeleteTarget(null)
    } finally {
      setBusy(false)
    }
  }

  async function submitCommand(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const text = commandText.trim()
    if (!text) {
      return
    }
    setCommandBusy(true)
    setCommandError('')
    setCommandResult(null)
    try {
      const result = await runJarvisCommand(text)
      setCommandResult(result)
      setCommandText('')
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
        return
      }
      setCommandError(errorMessage(err, 'Не удалось выполнить команду'))
    } finally {
      setCommandBusy(false)
    }
  }

  function openServiceDialog(action: string, label: string) {
    setActionError('')
    setActionResult(null)
    setServiceDialog({
      action,
      label,
      description: `${label} службу «Джарвис» (${SERVICE_UNIT}.service)? Действие входит в белый список и попадёт в журнал действий.`,
    })
  }

  async function requestServiceAction() {
    if (!serviceDialog) {
      return
    }
    setBusy(true)
    setActionError('')
    setActionResult(null)
    try {
      const data = await apiFetch<Confirmation>('/api/v1/server/actions/request', {
        method: 'POST',
        body: JSON.stringify({ action: serviceDialog.action, unit: SERVICE_UNIT }),
      })
      setPending(data)
      setServiceDialog(null)
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
        return
      }
      setActionError(errorMessage(err, 'Не удалось запросить подтверждение'))
      setServiceDialog(null)
    } finally {
      setBusy(false)
    }
  }

  async function confirmServiceAction() {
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
      await loadStatus()
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
        return
      }
      setActionError(errorMessage(err, 'Не удалось выполнить действие'))
      setPending(null)
    } finally {
      setBusy(false)
    }
  }

  let lede = 'Состояние Джарвиса загружается.'
  if (status) {
    if (serviceActive && available && jarvis) {
      const alarmText = jarvis.alarm.enabled
        ? `Будильник на ${jarvis.alarm.time} включён`
        : `Будильник на ${jarvis.alarm.time} выключен`
      const lastFired = jarvis.alarm.last_fired_date
        ? `, последнее срабатывание ${jarvis.alarm.last_fired_date}`
        : ''
      lede = `Служба ${SERVICE_UNIT} активна. ${alarmText}${lastFired}. Напоминаний и таймеров ${jarvis.reminders.count}, поход в OpenCode ${jarvis.settings.opencode_enabled ? 'включён' : 'выключен'}.`
    } else if (serviceActive) {
      lede = `Служба ${SERVICE_UNIT} активна, но управляющий API недоступен: ${status.error ?? 'нет ответа'}.`
    } else {
      lede = `Служба ${SERVICE_UNIT} остановлена${service?.state ? ` (${service.state})` : ''}. Запустите её, чтобы управлять напоминаниями, будильником и OpenCode.`
    }
  }

  const auditLines = audit.map((item) => JSON.stringify(item)).join('\n')

  return (
    <div className="jr-root">
      <header className="jr-page-head">
        <div className="jr-page-head__text">
          <h1>Джарвис</h1>
          <p className="jr-lede">{lede}</p>
        </div>
        <div className="jr-page-head__metric">
          <p className="jr-head-metric" aria-label="Время будильника">
            {jarvis?.alarm.time ?? '—'}
          </p>
          <p className="jr-head-metric__cap">будильник по рабочим дням</p>
        </div>
      </header>

      {actionError && (
        <p className="jr-banner jr-banner--error" role="alert">
          {actionError}
        </p>
      )}
      {actionResult && (
        <p
          className={actionResult.ok ? 'jr-banner jr-banner--ok' : 'jr-banner jr-banner--error'}
          role="status"
        >
          {actionResult.message}
        </p>
      )}
      {error && (
        <p className="jr-banner jr-banner--error" role="alert">
          {error}
        </p>
      )}
      {status?.error && serviceActive && (
        <p className="jr-banner jr-banner--warn" role="alert">
          Управляющий API: {status.error}
        </p>
      )}
      {status && !serviceActive && service?.error && (
        <p className="jr-banner jr-banner--warn" role="status">
          Сервис: {service.error}
        </p>
      )}

      <div className="jr-cluster">
        <span
          className={`jr-badge ${
            serviceActive ? 'jr-badge--ok' : service ? 'jr-badge--off' : 'jr-badge--off'
          }`}
        >
          {serviceActive ? 'Активна' : service ? 'Остановлена' : 'Нет данных'}
        </span>
        <span className="jr-meta">
          {SERVICE_UNIT}
          {service?.state ? ` · ${service.state}` : ''}
          {!available && serviceActive ? ' · правки недоступны' : ''}
        </span>
        {serviceActive ? (
          <>
            <button
              type="button"
              className="jr-btn jr-btn--ghost"
              onClick={() => openServiceDialog('service.restart', 'Перезапустить')}
              disabled={busy}
            >
              Перезапустить службу
            </button>
            <button
              type="button"
              className="jr-btn jr-btn--ghost"
              onClick={() => openServiceDialog('service.stop', 'Остановить')}
              disabled={busy}
            >
              Остановить
            </button>
          </>
        ) : (
          <button
            type="button"
            className="jr-btn jr-btn--primary"
            onClick={() => openServiceDialog('service.start', 'Запустить')}
            disabled={busy}
          >
            Запустить службу
          </button>
        )}
      </div>

      <div className="jr-grid-2">
        <section className="jr-panel" aria-labelledby="jr-alarm-title">
          <div className="jr-panel-head">
            <h2 className="jr-title" id="jr-alarm-title">
              Будильник и напоминания
            </h2>
            <span className="jr-panel-meta">управляющий API, только loopback</span>
          </div>

          {!jarvis ? (
            <div className="jr-state">
              <p className="jr-state-title">
                {loading && !status ? 'Загрузка состояния…' : 'Данные Джарвиса недоступны'}
              </p>
              <p className="jr-state-text">
                {serviceActive
                  ? 'Проверьте токен и доступность управляющего API на 127.0.0.1:8788.'
                  : 'Служба остановлена: напоминания, будильник и переключатель OpenCode недоступны для правок до запуска.'}
              </p>
            </div>
          ) : (
            <>
              <ul className="jr-data-list">
                <li className="jr-row">
                  <span className="jr-row-main">
                    <span className={`jr-lamp ${jarvis.alarm.enabled ? 'jr-lamp--ok' : 'jr-lamp--off'}`} />
                    <span>
                      <strong>Будильник {jarvis.alarm.time}</strong>
                      <br />
                      <span className="jr-row-meta">
                        рабочие дни по производственному календарю; последнее срабатывание{' '}
                        {jarvis.alarm.last_fired_date ?? '—'}
                      </span>
                    </span>
                  </span>
                  <span className="jr-row-end">
                    <Switch
                      checked={jarvis.alarm.enabled}
                      onChange={toggleAlarm}
                      label={jarvis.alarm.enabled ? 'Будильник включён' : 'Будильник выключен'}
                      disabled={!available || busy}
                    />
                  </span>
                </li>
                <li className="jr-row">
                  <span className="jr-row-main">
                    <span>Тест будильника</span>
                    <span className="jr-row-meta">запускает сценарий из четырёх циклов</span>
                  </span>
                  <span className="jr-row-end">
                    <button
                      type="button"
                      className="jr-btn jr-btn--ghost"
                      onClick={startAlarmTest}
                      disabled={!available || busy}
                    >
                      Тест будильника
                    </button>
                  </span>
                </li>
                <li className="jr-row">
                  <span className="jr-row-main">
                    <span>Ходить в OpenCode</span>
                    <span className="jr-row-meta">
                      вопросы сверх локальных команд уходят в OpenCode
                    </span>
                  </span>
                  <span className="jr-row-end">
                    <Switch
                      checked={jarvis.settings.opencode_enabled}
                      onChange={toggleOpenCode}
                      label={
                        jarvis.settings.opencode_enabled
                          ? 'Поход в OpenCode включён'
                          : 'Поход в OpenCode выключен'
                      }
                      disabled={!available || busy}
                    />
                  </span>
                </li>
              </ul>

              <div className="jr-section-head">
                <h3 className="jr-title">Напоминания и таймеры</h3>
                <span className="jr-panel-meta">{reminders.length} записей</span>
              </div>

              {reminders.length === 0 ? (
                <div className="jr-state jr-state--compact">
                  <p className="jr-state-title">Напоминаний и таймеров нет</p>
                  <p className="jr-state-text">
                    Создайте напоминание: оно сохранится в состоянии Джарвиса и переживёт
                    перезапуск службы.
                  </p>
                  <div className="jr-state-actions">
                    <button
                      type="button"
                      className="jr-btn jr-btn--primary"
                      onClick={openCreateReminder}
                      disabled={!available || busy}
                    >
                      Создать напоминание
                    </button>
                  </div>
                </div>
              ) : (
                <>
                  <ul className="jr-reminder-list">
                    {reminders.map((item) => (
                      <li key={item.id} className="jr-reminder">
                        <div className="jr-reminder-main">
                          <span className="jr-badge jr-badge--muted">{kindLabel(item.kind)}</span>
                          <strong>{item.text || kindLabel(item.kind)}</strong>
                          <span className="jr-row-meta">
                            {formatDue(item.due)}
                            {item.person ? ` · ${item.person}` : ''}
                            {item.repeat_sec
                              ? ` · повтор каждые ${Math.round(item.repeat_sec / 60)} мин`
                              : ''}
                          </span>
                        </div>
                        <div className="jr-reminder-actions">
                          <button
                            type="button"
                            className="jr-btn jr-btn--ghost"
                            onClick={() => openEditReminder(item)}
                            disabled={!available || busy}
                          >
                            Изменить
                          </button>
                          <button
                            type="button"
                            className="jr-btn jr-btn--ghost"
                            onClick={() => setDeleteTarget(item)}
                            disabled={!available || busy}
                          >
                            Удалить
                          </button>
                        </div>
                      </li>
                    ))}
                  </ul>
                  <div className="jr-state-actions">
                    <button
                      type="button"
                      className="jr-btn jr-btn--primary"
                      onClick={openCreateReminder}
                      disabled={!available || busy}
                    >
                      Создать напоминание
                    </button>
                  </div>
                </>
              )}
            </>
          )}
        </section>

        <section className="jr-panel" aria-labelledby="jr-command-title">
          <div className="jr-panel-head">
            <h2 className="jr-title" id="jr-command-title">
              Локальная команда
            </h2>
            <span className="jr-panel-meta">конвейер Джарвиса без микрофона</span>
          </div>

          <form className="jr-command-row" onSubmit={submitCommand}>
            <label className="jr-field" htmlFor="jr-local-cmd">
              <span className="jr-field-label">Локальная команда текстом</span>
              <input
                id="jr-local-cmd"
                className="jr-input"
                type="text"
                value={commandText}
                onChange={(event) => setCommandText(event.target.value)}
                placeholder="который час"
                disabled={!available || commandBusy}
                maxLength={2000}
              />
            </label>
            <button
              type="submit"
              className="jr-btn jr-btn--primary"
              disabled={!available || commandBusy || !commandText.trim()}
            >
              {commandBusy ? 'Выполняем…' : 'Выполнить'}
            </button>
          </form>
          <p className="jr-hint">
            Пользователь alice озвучивается как Алиса, bob как Борис. Ответ приходит из конвейера
            Джарвиса без изменений.
          </p>

          {commandError && (
            <p className="jr-banner jr-banner--error" role="alert">
              {commandError}
            </p>
          )}
          {commandResult && (
            <div className="jr-command-result" role="status">
              <p className="jr-command-meta">
                {commandResult.person} · команда: {commandResult.text}
              </p>
              {commandResult.handled ? (
                <p className="jr-command-answer">{commandResult.answer ?? '—'}</p>
              ) : (
                <p className="jr-command-answer jr-command-answer--muted">
                  {commandResult.message ?? 'Команда не распознана локально.'}
                </p>
              )}
            </div>
          )}
        </section>
      </div>

      <section className="jr-panel" aria-labelledby="jr-audit-title">
        <div className="jr-panel-head">
          <h2 className="jr-title" id="jr-audit-title">
            Журнал действий
          </h2>
          <span className="jr-panel-meta">control_audit.log и action_audit.log, последние записи</span>
        </div>
        {!available ? (
          <p className="jr-hint">
            Журнал действий читается через управляющий API и недоступен, пока служба остановлена.
          </p>
        ) : audit.length === 0 ? (
          <p className="jr-hint">Записей пока нет.</p>
        ) : (
          <pre className="jr-log" tabIndex={0} aria-label="Последние записи журнала действий Джарвиса">
            {auditLines}
          </pre>
        )}
      </section>

      {reminderDialog && (
        <div className="modal-backdrop" role="presentation">
          <form
            className="modal card jr-modal"
            onSubmit={submitReminder}
            role="dialog"
            aria-modal="true"
            aria-labelledby="jr-reminder-title"
          >
            <h2 id="jr-reminder-title">
              {reminderDialog.mode === 'create' ? 'Создать напоминание' : 'Изменить напоминание'}
            </h2>
            <p className="muted small">
              Напоминание сохранится в состоянии Джарвиса и сработает в указанное время.
            </p>
            {formError && (
              <p className="jr-banner jr-banner--error" role="alert">
                {formError}
              </p>
            )}
            <label>
              Тип
              <select
                value={reminderDialog.kind}
                onChange={(event) =>
                  setReminderDialog({
                    ...reminderDialog,
                    kind: event.target.value === 'timer' ? 'timer' : 'reminder',
                  })
                }
                disabled={busy}
              >
                <option value="reminder">Напоминание</option>
                <option value="timer">Таймер</option>
              </select>
            </label>
            <label>
              Текст напоминания
              <input
                type="text"
                value={reminderDialog.text}
                onChange={(event) =>
                  setReminderDialog({ ...reminderDialog, text: event.target.value })
                }
                placeholder="Например, проверить бэкап"
                maxLength={500}
                disabled={busy}
                required
              />
            </label>
            <label>
              Когда
              <input
                type="datetime-local"
                value={reminderDialog.dueLocal}
                onChange={(event) =>
                  setReminderDialog({ ...reminderDialog, dueLocal: event.target.value })
                }
                disabled={busy}
                required
              />
            </label>
            <div className="modal-actions">
              <button
                type="button"
                className="secondary"
                onClick={() => setReminderDialog(null)}
                disabled={busy}
              >
                Отмена
              </button>
              <button type="submit" disabled={busy}>
                {busy
                  ? 'Сохраняем…'
                  : reminderDialog.mode === 'create'
                    ? 'Создать'
                    : 'Сохранить'}
              </button>
            </div>
          </form>
        </div>
      )}

      {deleteTarget && (
        <div className="modal-backdrop" role="presentation">
          <div
            className="modal card jr-modal"
            role="dialog"
            aria-modal="true"
            aria-labelledby="jr-delete-title"
          >
            <h2 id="jr-delete-title">Удалить напоминание?</h2>
            <p>
              «{deleteTarget.text || kindLabel(deleteTarget.kind)}» на {formatDue(deleteTarget.due)}{' '}
              будет удалено из состояния Джарвиса.
            </p>
            <div className="modal-actions">
              <button
                type="button"
                className="secondary"
                onClick={() => setDeleteTarget(null)}
                disabled={busy}
              >
                Отмена
              </button>
              <button type="button" onClick={confirmDeleteReminder} disabled={busy}>
                {busy ? 'Удаляем…' : 'Удалить'}
              </button>
            </div>
          </div>
        </div>
      )}

      {serviceDialog && (
        <div className="modal-backdrop" role="presentation">
          <div
            className="modal card jr-modal"
            role="dialog"
            aria-modal="true"
            aria-labelledby="jr-service-dialog-title"
          >
            <h2 id="jr-service-dialog-title">{serviceDialog.label}</h2>
            <p>{serviceDialog.description}</p>
            <div className="modal-actions">
              <button
                type="button"
                className="secondary"
                onClick={() => setServiceDialog(null)}
                disabled={busy}
              >
                Отмена
              </button>
              <button type="button" onClick={requestServiceAction} disabled={busy}>
                {busy ? 'Запрос…' : 'Продолжить'}
              </button>
            </div>
          </div>
        </div>
      )}

      {pending && (
        <div className="modal-backdrop" role="presentation">
          <div
            className="modal card jr-modal"
            role="dialog"
            aria-modal="true"
            aria-labelledby="jr-confirm-title"
          >
            <h2 id="jr-confirm-title">Подтверждение: {pending.label}</h2>
            <p className="muted small">
              {SERVICE_UNIT} · подтверждение действует до {formatAuditTime(pending.expires_at)}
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
              <button type="button" onClick={confirmServiceAction} disabled={busy}>
                {busy ? 'Выполняем…' : 'Подтвердить'}
              </button>
            </div>
          </div>
        </div>
      )}

      <footer className="jr-foot">
        <span>
          источники: управляющий API Джарвиса (state/settings.json, alarm_state.json, reminders.json,
          control_audit.log)
        </span>
        <span>секреты и токены не показываются</span>
      </footer>
    </div>
  )
}
