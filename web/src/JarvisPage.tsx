import { useCallback, useEffect, useRef, useState } from 'react'
import type { FormEvent, ReactNode } from 'react'
import { ApiError, apiFetch } from './api'
import { MAX_VOICE_SECONDS, base64ToBlob, recordingToWav } from './audio'
import { sendJarvisVoice } from './voice'
import type { JarvisVoiceResponse } from './voice'
import { createVoiceRecorder } from './voiceRecording'
import type { VoicePhase, VoiceRecorder } from './voiceRecording'
import {
  approveJarvisSocialPost,
  createJarvisReminder,
  deleteJarvisReminder,
  editJarvisSocialPost,
  fetchJarvisAudit,
  fetchJarvisSocial,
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
  JarvisSocialPost,
  JarvisStatusResponse,
} from './jarvis'
import type { ActionResult, Confirmation } from './server'
import './jarvis.css'

const SERVICE_UNIT = 'jarvis-voice'

type VoiceState = VoicePhase | 'processing'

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

function recordingErrorText(err: unknown): string {
  if (err instanceof DOMException) {
    if (err.name === 'NotAllowedError' || err.name === 'SecurityError') {
      return 'Нет доступа к микрофону. Разрешите запись в браузере.'
    }
    if (err.name === 'NotFoundError') {
      return 'Микрофон не найден.'
    }
    if (err.name === 'NotReadableError') {
      return 'Микрофон недоступен или занят другим приложением.'
    }
  }
  if (err instanceof Error && err.message) {
    return err.message
  }
  return 'Не удалось записать голосовую команду.'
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

// Вынесено из тела компонента: react-hooks/purity ругается на Date.now() внутри него.
function defaultReminderDue(): number {
  return Math.floor(Date.now() / 1000) + 3600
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

function formatDueTime(seconds: number): string {
  const date = new Date(seconds * 1000)
  if (Number.isNaN(date.getTime())) {
    return '—'
  }
  return `${pad2(date.getHours())}:${pad2(date.getMinutes())}`
}

function formatDueDate(seconds: number): string {
  const date = new Date(seconds * 1000)
  if (Number.isNaN(date.getTime())) {
    return ''
  }
  return date.toLocaleDateString('ru-RU', {
    day: '2-digit',
    month: '2-digit',
    year: 'numeric',
  })
}

function formatMicClock(seconds: number): string {
  return `${pad2(Math.floor(seconds / 60))}:${pad2(seconds % 60)}`
}

type MicMeter = { stop: () => void }

// Уровень микрофона для индикатора: analyser Web Audio обновляет scaleX полосы без ререндеров.
function startMicMeter(stream: MediaStream, fill: HTMLElement | null): MicMeter {
  const reset = () => {
    if (fill) {
      fill.style.removeProperty('width')
      fill.style.removeProperty('transform')
    }
  }
  const AudioCtor = window.AudioContext
  if (typeof AudioCtor !== 'function') {
    return { stop: reset }
  }
  let context: AudioContext
  try {
    context = new AudioCtor()
  } catch {
    return { stop: reset }
  }
  let raf = 0
  try {
    void context.resume().catch(() => {})
    const analyser = context.createAnalyser()
    analyser.fftSize = 256
    analyser.smoothingTimeConstant = 0.7
    context.createMediaStreamSource(stream).connect(analyser)
    const data = new Uint8Array(analyser.fftSize)
    let last = 0
    const tick = (now: number) => {
      raf = requestAnimationFrame(tick)
      if (now - last < 80) {
        return
      }
      last = now
      analyser.getByteTimeDomainData(data)
      let peak = 0
      for (let index = 0; index < data.length; index += 1) {
        const value = Math.abs(data[index] - 128) / 128
        if (value > peak) {
          peak = value
        }
      }
      if (fill) {
        fill.style.transform = `scaleX(${Math.min(1, peak * 2.2).toFixed(3)})`
      }
    }
    raf = requestAnimationFrame(tick)
  } catch {
    void context.close().catch(() => {})
    return { stop: reset }
  }
  return {
    stop: () => {
      cancelAnimationFrame(raf)
      void context.close().catch(() => {})
      reset()
    },
  }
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

function formatAgeShort(seconds?: number | null): string {
  if (seconds === null || seconds === undefined || Number.isNaN(seconds)) {
    return '—'
  }
  const value = Math.max(0, Math.round(seconds))
  if (value < 60) {
    return `${value} с назад`
  }
  if (value < 3600) {
    return `${Math.floor(value / 60)} мин назад`
  }
  if (value < 86400) {
    return `${Math.floor(value / 3600)} ч назад`
  }
  return `${Math.floor(value / 86400)} дн назад`
}

function formatSocialTime(seconds?: number | null): string {
  if (!seconds) {
    return '—'
  }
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

function socialNetworkLabel(network: string): string {
  if (network === 'vk') {
    return 'VK'
  }
  if (network === 'reddit') {
    return 'Reddit'
  }
  if (network === 'x') {
    return 'X'
  }
  return network
}

function socialStatusLabel(post: JarvisSocialPost): string {
  switch (post.status) {
    case 'pending':
      return 'Ждёт одобрения'
    case 'editing':
      return 'В очереди на редактирование'
    case 'approved':
      return 'Одобрен'
    case 'published':
      return 'Опубликован'
    case 'failed':
      return 'Ошибка публикации'
    default:
      return post.status_label || post.status
  }
}

function socialBadgeClass(status: string): string {
  if (status === 'published' || status === 'approved') {
    return 'jr-badge--ok'
  }
  if (status === 'editing' || status === 'failed') {
    return 'jr-badge--warn'
  }
  return 'jr-badge--off'
}

function isLongSocialText(text: string): boolean {
  const normalized = text.trim()
  const paragraphs = normalized.split(/\n\s*\n/).filter((part) => part.trim().length > 0)
  return normalized.length > 280 || paragraphs.length > 3
}

function SocialPostText({ text }: { text: string }) {
  const [expanded, setExpanded] = useState(false)
  const long = isLongSocialText(text)
  return (
    <div className="jr-social-text-wrap">
      <p className={`jr-social-text${long && !expanded ? ' jr-social-text--collapsed' : ''}`}>
        {text}
      </p>
      {long ? (
        <button
          type="button"
          className="jr-social-toggle"
          aria-expanded={expanded}
          onClick={() => setExpanded((value) => !value)}
        >
          {expanded ? 'Свернуть' : 'Развернуть'}
        </button>
      ) : null}
    </div>
  )
}

function safeExternalUrl(value?: string | null): string | undefined {
  if (!value) {
    return undefined
  }
  return /^https?:\/\//i.test(value) ? value : undefined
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

function JarvisModal({
  titleId,
  busy,
  onClose,
  returnFocusRef,
  children,
}: {
  titleId: string
  busy: boolean
  onClose: () => void
  returnFocusRef?: { current: HTMLElement | null }
  children: ReactNode
}) {
  const dialogRef = useRef<HTMLDivElement>(null)

  useEffect(() => {
    const previous =
      returnFocusRef?.current?.isConnected
        ? returnFocusRef.current
        : document.activeElement instanceof HTMLElement
          ? document.activeElement
          : null
    const dialog = dialogRef.current
    if (!dialog) {
      return
    }
    const focusable = Array.from(
      dialog.querySelectorAll<HTMLElement>(
        'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), a[href], [tabindex]:not([tabindex="-1"])',
      ),
    )
    if (focusable.length > 0) {
      focusable[0].focus()
    } else {
      dialog.focus()
    }
    return () => {
      if (previous?.isConnected) {
        previous.focus()
      }
    }
  }, [returnFocusRef])

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.key === 'Escape') {
        if (!busy) {
          event.preventDefault()
          onClose()
        }
        return
      }
      if (event.key !== 'Tab') {
        return
      }
      const dialog = dialogRef.current
      if (!dialog) {
        return
      }
      const focusable = Array.from(
        dialog.querySelectorAll<HTMLElement>(
          'button:not([disabled]), input:not([disabled]), select:not([disabled]), textarea:not([disabled]), a[href], [tabindex]:not([tabindex="-1"])',
        ),
      )
      if (focusable.length === 0) {
        event.preventDefault()
        dialog.focus()
        return
      }
      const first = focusable[0]
      const last = focusable[focusable.length - 1]
      const active = document.activeElement
      if (event.shiftKey) {
        if (active === first || !dialog.contains(active)) {
          event.preventDefault()
          last.focus()
        }
      } else if (active === last || !dialog.contains(active)) {
        event.preventDefault()
        first.focus()
      }
    }
    document.addEventListener('keydown', onKeyDown)
    return () => document.removeEventListener('keydown', onKeyDown)
  }, [busy, onClose])

  return (
    <div
      className="modal-backdrop"
      role="presentation"
      onMouseDown={(event) => {
        if (event.target === event.currentTarget && !busy) {
          onClose()
        }
      }}
    >
      <div
        ref={dialogRef}
        className="modal jr-modal"
        role="dialog"
        aria-modal="true"
        aria-labelledby={titleId}
        tabIndex={-1}
      >
        {children}
      </div>
    </div>
  )
}

export function JarvisPage({ onUnauthorized }: { onUnauthorized: () => void }) {
  const [status, setStatus] = useState<JarvisStatusResponse | null>(null)
  const [audit, setAudit] = useState<JarvisAuditItem[]>([])
  const [social, setSocial] = useState<JarvisSocialPost[]>([])
  const [socialError, setSocialError] = useState('')
  const [socialBusyId, setSocialBusyId] = useState<string | null>(null)
  const [socialEditTarget, setSocialEditTarget] = useState<JarvisSocialPost | null>(null)
  const [socialEditInstruction, setSocialEditInstruction] = useState('')
  const [socialFormError, setSocialFormError] = useState('')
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
  const [synthesize, setSynthesize] = useState(true)
  const [voiceState, setVoiceState] = useState<VoiceState>('idle')
  const [voiceError, setVoiceError] = useState('')
  const [voicePlayError, setVoicePlayError] = useState('')
  const [voiceResult, setVoiceResult] = useState<JarvisVoiceResponse | null>(null)
  const [voiceAudioUrl, setVoiceAudioUrl] = useState('')
  const [recordElapsed, setRecordElapsed] = useState(0)
  const [serviceDialog, setServiceDialog] = useState<ServiceDialog | null>(null)
  const [pending, setPending] = useState<Confirmation | null>(null)
  const voiceRecorderRef = useRef<VoiceRecorder | null>(null)
  const micButtonRef = useRef<HTMLButtonElement | null>(null)
  const micLevelFillRef = useRef<HTMLSpanElement | null>(null)
  const micMeterRef = useRef<MicMeter | null>(null)
  const micMeterStreamRef = useRef<MediaStream | null>(null)
  const recordStartedAtRef = useRef(0)
  const prevVoiceStateRef = useRef<VoiceState>('idle')
  const audioRef = useRef<HTMLAudioElement | null>(null)
  const audioUrlRef = useRef('')
  const modalTriggerRef = useRef<HTMLElement | null>(null)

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
          try {
            const socialData = await fetchJarvisSocial()
            setSocial(socialData.items)
            setSocialError('')
          } catch (err) {
            if (isUnauthorized(err)) {
              onUnauthorized()
              return
            }
            setSocial([])
            setSocialError(errorMessage(err, 'Не удалось загрузить посты соцсетей'))
          }
        } else {
          setAudit([])
          setSocial([])
          setSocialError('')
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

  useEffect(() => {
    let disposed = false
    const recorder = createVoiceRecorder({
      requestStream: async () => {
        const stream = await navigator.mediaDevices.getUserMedia({ audio: true })
        if (!disposed) {
          micMeterRef.current?.stop()
          micMeterStreamRef.current = stream
          micMeterRef.current = startMicMeter(stream, micLevelFillRef.current)
        }
        return stream
      },
      onStreamDiscarded: (stream) => {
        if (micMeterStreamRef.current === stream) {
          micMeterRef.current?.stop()
          micMeterRef.current = null
          micMeterStreamRef.current = null
        }
      },
      createRecorder: (stream) => {
        const candidates = ['audio/webm;codecs=opus', 'audio/webm', 'audio/ogg;codecs=opus', 'audio/mp4']
        const mimeType = candidates.find((type) => MediaRecorder.isTypeSupported(type))
        return mimeType ? new MediaRecorder(stream, { mimeType }) : new MediaRecorder(stream)
      },
      maxSeconds: MAX_VOICE_SECONDS,
    })
    voiceRecorderRef.current = recorder
    recorder.attach()
    return () => {
      disposed = true
      micMeterRef.current?.stop()
      micMeterRef.current = null
      micMeterStreamRef.current = null
      recorder.dispose()
      voiceRecorderRef.current = null
      audioRef.current?.pause()
      if (audioUrlRef.current) {
        URL.revokeObjectURL(audioUrlRef.current)
      }
    }
  }, [])

  useEffect(() => {
    if (busy || serviceDialog || pending) {
      return
    }
    const trigger = modalTriggerRef.current
    if (trigger?.isConnected && document.activeElement === document.body) {
      trigger.focus()
    }
  }, [busy, serviceDialog, pending])

  useEffect(() => {
    const previous = prevVoiceStateRef.current
    prevVoiceStateRef.current = voiceState
    const restored =
      (previous === 'starting' && (voiceState === 'recording' || voiceState === 'idle')) ||
      (previous === 'processing' && voiceState === 'idle')
    if (restored && (!document.activeElement || document.activeElement === document.body)) {
      micButtonRef.current?.focus()
    }
  }, [voiceState])

  useEffect(() => {
    if (voiceState !== 'recording') {
      return
    }
    const timer = window.setInterval(() => {
      const elapsed = Math.floor((Date.now() - recordStartedAtRef.current) / 1000)
      setRecordElapsed(Math.max(0, Math.min(MAX_VOICE_SECONDS, elapsed)))
    }, 250)
    return () => window.clearInterval(timer)
  }, [voiceState])

  const service = status?.service
  const available = Boolean(status?.available)
  const jarvis = status?.jarvis ?? null
  const worker = jarvis?.worker ?? null
  const workerRunning = Boolean(worker?.running)
  const workerStalled =
    workerRunning && !worker?.current_task && (worker?.last_tick_age_sec ?? 0) > 15
  const serviceActive = service?.active === true
  const serviceKnown = typeof service?.active === 'boolean'
  const reminders = jarvis?.reminders.items ?? []
  const sortedReminders = [...reminders].sort((a, b) => a.due - b.due)
  const voiceFailed = Boolean(voiceError)
  const voiceBadgeLabel =
    voiceState === 'recording'
      ? 'Запись'
      : voiceState === 'starting'
        ? 'Запрос доступа'
        : voiceState === 'processing'
          ? 'Распознаём'
          : voiceFailed
            ? 'Ошибка'
            : voiceResult
              ? 'Готово'
              : 'Ожидание записи'
  const voiceBadgeClass =
    voiceState === 'recording'
      ? 'jr-badge--ok'
      : voiceFailed
        ? 'jr-badge--error'
        : voiceState === 'starting' || voiceState === 'processing'
          ? 'jr-badge--muted'
          : 'jr-badge--off'
  const micStageState =
    voiceState === 'recording' || voiceState === 'starting' || voiceState === 'processing'
      ? voiceState
      : voiceFailed
        ? 'error'
        : voiceResult
          ? 'done'
          : 'idle'

  function startVoiceRecording() {
    if (!available || voiceState !== 'idle') {
      return
    }
    setVoiceError('')
    setVoicePlayError('')
    if (!navigator.mediaDevices?.getUserMedia || typeof MediaRecorder === 'undefined') {
      setVoiceError('Запись с микрофона не поддерживается этим браузером.')
      return
    }
    voiceRecorderRef.current?.start({
      onPhaseChange: (phase) => {
        if (phase === 'recording') {
          // Новая запись: прошлый ответ и его озвучка больше не нужны.
          recordStartedAtRef.current = Date.now()
          setRecordElapsed(0)
          setVoiceResult(null)
          if (audioUrlRef.current) {
            URL.revokeObjectURL(audioUrlRef.current)
            audioUrlRef.current = ''
          }
          audioRef.current?.pause()
          setVoiceAudioUrl('')
        }
        if (phase === 'idle') {
          micMeterRef.current?.stop()
          micMeterRef.current = null
        }
        setVoiceState(phase)
      },
      onRecorded: (blob) => void processVoiceRecording(blob),
      onError: (error, source) => {
        setVoiceError(
          source === 'recorder'
            ? 'Ошибка записи с микрофона. Попробуйте ещё раз.'
            : recordingErrorText(error),
        )
      },
    })
  }

  function stopVoiceRecording() {
    voiceRecorderRef.current?.stop()
  }

  async function processVoiceRecording(blob: Blob) {
    setVoiceState('processing')
    setVoiceError('')
    setVoicePlayError('')
    try {
      const wav = await recordingToWav(blob)
      const result = await sendJarvisVoice(wav, synthesize)
      setVoiceResult(result)
      if (audioUrlRef.current) {
        URL.revokeObjectURL(audioUrlRef.current)
        audioUrlRef.current = ''
      }
      audioRef.current?.pause()
      setVoiceAudioUrl('')
      if (result.audio?.base64) {
        const url = URL.createObjectURL(base64ToBlob(result.audio.base64, result.audio.mime))
        audioUrlRef.current = url
        setVoiceAudioUrl(url)
        if (synthesize) {
          const audio = new Audio(url)
          audioRef.current = audio
          try {
            await audio.play()
          } catch {
            setVoicePlayError('Браузер не запустил озвучку автоматически. Нажмите «Прослушать ответ».')
          }
        }
      }
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
        return
      }
      setVoiceError(recordingErrorText(err))
    } finally {
      setVoiceState('idle')
    }
  }

  async function playVoiceAnswer() {
    if (!voiceAudioUrl) {
      return
    }
    setVoicePlayError('')
    audioRef.current?.pause()
    const audio = new Audio(voiceAudioUrl)
    audioRef.current = audio
    try {
      await audio.play()
    } catch {
      setVoicePlayError('Не удалось воспроизвести ответ. Проверьте звук устройства.')
    }
  }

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

  function openCreateReminder(trigger?: HTMLElement | null) {
    modalTriggerRef.current = trigger ?? null
    setFormError('')
    setReminderDialog({
      mode: 'create',
      id: '',
      kind: 'reminder',
      text: '',
      dueLocal: toLocalInput(defaultReminderDue()),
    })
  }

  function openEditReminder(item: JarvisReminder, trigger?: HTMLElement | null) {
    modalTriggerRef.current = trigger ?? null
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

  async function approveSocialPost(post: JarvisSocialPost) {
    if (socialBusyId) {
      return
    }
    setSocialBusyId(post.id)
    setSocialError('')
    setActionError('')
    setActionResult(null)
    try {
      await approveJarvisSocialPost(post.id)
      setActionResult({
        ok: true,
        message: 'Пост одобрен и поставлен в очередь публикации',
      })
      await loadStatus()
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
        return
      }
      setActionError(errorMessage(err, 'Не удалось одобрить пост'))
    } finally {
      setSocialBusyId(null)
    }
  }

  function openSocialEdit(post: JarvisSocialPost, trigger?: HTMLElement | null) {
    modalTriggerRef.current = trigger ?? null
    setSocialFormError('')
    setSocialEditInstruction('')
    setSocialEditTarget(post)
  }

  async function submitSocialEdit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!socialEditTarget) {
      return
    }
    const instruction = socialEditInstruction.trim()
    if (!instruction) {
      setSocialFormError('Напиши, что поправить в посте')
      return
    }
    setBusy(true)
    setSocialFormError('')
    setActionError('')
    setActionResult(null)
    try {
      await editJarvisSocialPost(socialEditTarget.id, instruction)
      setSocialEditTarget(null)
      setActionResult({
        ok: true,
        message: 'Пост отправлен на редактирование',
      })
      await loadStatus()
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
        return
      }
      setSocialFormError(errorMessage(err, 'Не удалось отправить пост на редактирование'))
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

  function openServiceDialog(action: string, label: string, trigger?: HTMLElement | null) {
    modalTriggerRef.current = trigger ?? null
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
  if (!status && error) {
    lede = `Не удалось загрузить состояние Джарвиса: ${error}`
  }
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
    } else if (serviceKnown) {
      lede = `Служба ${SERVICE_UNIT} остановлена${service?.state ? ` (${service.state})` : ''}. Запустите её, чтобы управлять напоминаниями, будильником и OpenCode.`
    } else if (service) {
      lede = `Не удалось определить состояние службы ${SERVICE_UNIT}${service.error ? `: ${service.error}` : ''}.`
    } else {
      lede = `Состояние службы ${SERVICE_UNIT} неизвестно.`
    }
  }

  const auditLines = audit.map((item) => JSON.stringify(item)).join('\n')
  const socialDrafts = social
    .filter((post) => post.status !== 'published' && post.status !== 'approved')
    .sort((a, b) => a.scheduled_at - b.scheduled_at)
  const socialApproved = social
    .filter((post) => post.status === 'approved')
    .sort((a, b) => a.scheduled_at - b.scheduled_at)
  const socialPublished = social
    .filter((post) => post.status === 'published')
    .sort((a, b) => (b.published_at ?? 0) - (a.published_at ?? 0))

  return (
    <main className="jr-root" id="main">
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

      <details className="jr-service" open={serviceKnown && !serviceActive}>
        <summary className="jr-service__summary">
          <span
            className={`jr-lamp ${serviceActive ? 'jr-lamp--ok' : 'jr-lamp--off'}`}
            aria-hidden="true"
          />
          <span className="jr-service__name">Служба {SERVICE_UNIT}</span>
          <span className="jr-service__state">
            {serviceActive ? 'Активна' : serviceKnown ? 'Остановлена' : 'Нет данных'}
            {service?.state ? ` · ${service.state}` : ''}
            {!available && serviceActive ? ' · правки недоступны' : ''}
          </span>
          <span className="jr-service__toggle" aria-hidden="true">
            <span className="jr-service__toggle-open">Управление</span>
            <span className="jr-service__toggle-close">Свернуть</span>
          </span>
        </summary>
        <div className="jr-service__body">
          {serviceActive ? (
            <div className="jr-service__actions">
              <button
                type="button"
                className="jr-btn jr-btn--ghost"
                onClick={(event) =>
                  openServiceDialog('service.restart', 'Перезапустить', event.currentTarget)
                }
                disabled={busy}
              >
                Перезапустить службу
              </button>
              <button
                type="button"
                className="jr-btn jr-btn--ghost"
                onClick={(event) =>
                  openServiceDialog('service.stop', 'Остановить', event.currentTarget)
                }
                disabled={busy}
              >
                Остановить
              </button>
            </div>
          ) : serviceKnown ? (
            <div className="jr-service__actions">
              <button
                type="button"
                className="jr-btn jr-btn--primary"
                onClick={(event) =>
                  openServiceDialog('service.start', 'Запустить', event.currentTarget)
                }
                disabled={busy}
              >
                Запустить службу
              </button>
            </div>
          ) : null}
          <p className="jr-hint">
            Действия проходят подтверждение с TTL и записываются в журнал действий.
          </p>
        </div>
      </details>

      <section className="jr-panel" aria-labelledby="jr-worker-title">
        <div className="jr-panel-head">
          <h2 className="jr-title" id="jr-worker-title">
            Единый воркер
          </h2>
          <span className="jr-panel-meta">посты, комментарии, напоминания, мониторинг</span>
        </div>
        {worker ? (
          <ul className="jr-data-list">
            <li className="jr-row">
              <span className="jr-row-main">
                <span
                  className={`jr-lamp ${workerRunning && !workerStalled ? 'jr-lamp--ok' : 'jr-lamp--off'}`}
                />
                <span className="jr-row-text">
                  <strong>
                    {workerRunning
                      ? workerStalled
                        ? 'Воркер не отвечает'
                        : 'Воркер работает'
                      : 'Воркер остановлен'}
                  </strong>
                  <span className="jr-row-meta">
                    тик {formatAgeShort(worker.last_tick_age_sec)}
                    {worker.started_at ? ` · запущен ${formatAuditTime(worker.started_at)}` : ''}
                  </span>
                </span>
              </span>
              <span className="jr-row-end">
                <span className={`jr-badge ${workerRunning && !workerStalled ? 'jr-badge--ok' : 'jr-badge--off'}`}>
                  {workerStalled ? 'завис?' : workerRunning ? 'активен' : 'остановлен'}
                </span>
              </span>
            </li>
            <li className="jr-row">
              <span className="jr-row-main">
                <span className="jr-row-text">
                  <strong>Сейчас</strong>
                  <span className="jr-row-meta">
                    {worker.current_task
                      ? `${worker.current_task} · ${worker.current_task_duration_sec ?? 0} с`
                      : 'ожидает задач'}
                  </span>
                </span>
              </span>
              <span className="jr-row-end">
                <span className="jr-row-meta">очередь {worker.queue_depth ?? 0}</span>
              </span>
            </li>
            <li className="jr-row">
              <span className="jr-row-main">
                <span className="jr-row-text">
                  <strong>Выполнено задач</strong>
                  <span className="jr-row-meta">{worker.tasks_done ?? 0}</span>
                </span>
              </span>
              {worker.last_error && (
                <span className="jr-row-end">
                  <span className="jr-row-meta">ошибка: {worker.last_error}</span>
                </span>
              )}
            </li>
          </ul>
        ) : (
          <p className="jr-meta">Управляющий API не вернул состояние воркера.</p>
        )}
      </section>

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
              <ol className="jr-timeline" aria-label="Будильник, напоминания и таймеры">
                <li className="jr-tl-item jr-tl-item--alarm">
                  <span className="jr-tl-time jr-tl-time--alarm">
                    <strong>{jarvis.alarm.time}</strong>
                    <span>будни</span>
                  </span>
                  <div className="jr-tl-main">
                    <strong>
                      <span
                        className={`jr-lamp ${jarvis.alarm.enabled ? 'jr-lamp--ok' : 'jr-lamp--off'}`}
                        aria-hidden="true"
                      />
                      Будильник
                    </strong>
                    <span className="jr-row-meta">
                      рабочие дни по производственному календарю; последнее срабатывание{' '}
                      {jarvis.alarm.last_fired_date ?? '—'}
                    </span>
                  </div>
                  <div className="jr-tl-actions">
                    <button
                      type="button"
                      className="jr-btn jr-btn--ghost"
                      onClick={startAlarmTest}
                      disabled={!available || busy}
                    >
                      Тест будильника
                    </button>
                    <Switch
                      checked={jarvis.alarm.enabled}
                      onChange={toggleAlarm}
                      label="Будильник"
                      disabled={!available || busy}
                    />
                  </div>
                </li>
                {sortedReminders.map((item) => (
                  <li key={item.id} className="jr-tl-item">
                    <span className="jr-tl-time">
                      <strong>{formatDueTime(item.due)}</strong>
                      <span>{formatDueDate(item.due)}</span>
                    </span>
                    <div className="jr-tl-main">
                      <strong>{item.text || kindLabel(item.kind)}</strong>
                      <span className="jr-row-meta">
                        {kindLabel(item.kind)}
                        {item.person ? ` · ${item.person}` : ''}
                        {item.repeat_sec
                          ? ` · повтор каждые ${Math.round(item.repeat_sec / 60)} мин`
                          : ''}
                      </span>
                    </div>
                    <div className="jr-tl-actions">
                      <button
                        type="button"
                        className="jr-btn jr-btn--ghost"
                        onClick={(event) => openEditReminder(item, event.currentTarget)}
                        disabled={!available || busy}
                      >
                        Изменить
                      </button>
                      <button
                        type="button"
                        className="jr-btn jr-btn--ghost"
                        onClick={(event) => {
                          modalTriggerRef.current = event.currentTarget
                          setDeleteTarget(item)
                        }}
                        disabled={!available || busy}
                      >
                        Удалить
                      </button>
                    </div>
                  </li>
                ))}
                {sortedReminders.length === 0 && (
                  <li className="jr-tl-empty">
                    Напоминаний и таймеров нет. Создайте напоминание: оно сохранится в состоянии
                    Джарвиса и переживёт перезапуск службы.
                  </li>
                )}
              </ol>

              <div className="jr-option-row">
                <span className="jr-row-text">
                  <strong>Ходить в OpenCode</strong>
                  <span className="jr-row-meta">
                    вопросы сверх локальных команд уходят в OpenCode
                  </span>
                </span>
                <Switch
                  checked={jarvis.settings.opencode_enabled}
                  onChange={toggleOpenCode}
                  label="Ходить в OpenCode"
                  disabled={!available || busy}
                />
              </div>

              <div className="jr-timeline-foot">
                <span className="jr-meta">Напоминаний и таймеров: {reminders.length}</span>
                <button
                  type="button"
                  className="jr-btn jr-btn--primary"
                  onClick={(event) => openCreateReminder(event.currentTarget)}
                  disabled={!available || busy}
                >
                  Создать напоминание
                </button>
              </div>
            </>
          )}
        </section>

        <div className="jr-stack">
          <section className="jr-panel" aria-labelledby="jr-voice-title">
            <div className="jr-panel-head">
              <h2 className="jr-title" id="jr-voice-title">
                Голосовая команда
              </h2>
              <span className="jr-panel-meta">
                WAV PCM 16 бит, до {MAX_VOICE_SECONDS} с
              </span>
            </div>
            <div className="jr-mic-stage" data-state={micStageState}>
              <div className="jr-mic-orbit">
                <button
                  ref={micButtonRef}
                  type="button"
                  className="jr-mic-btn"
                  aria-label={
                    voiceState === 'recording'
                      ? 'Остановить запись'
                      : 'Записать голосовую команду'
                  }
                  aria-pressed={voiceState === 'recording'}
                  onClick={() => {
                    if (voiceState === 'recording') {
                      stopVoiceRecording()
                    } else if (voiceState === 'idle') {
                      startVoiceRecording()
                    }
                  }}
                  disabled={
                    voiceState === 'starting' ||
                    voiceState === 'processing' ||
                    (!available && voiceState === 'idle')
                  }
                >
                  {voiceState === 'recording' ? (
                    <svg width="32" height="32" viewBox="0 0 24 24" aria-hidden="true">
                      <rect x="6" y="6" width="12" height="12" rx="2" fill="currentColor" />
                    </svg>
                  ) : (
                    <svg
                      width="36"
                      height="36"
                      viewBox="0 0 24 24"
                      fill="none"
                      stroke="currentColor"
                      strokeWidth="1.7"
                      aria-hidden="true"
                    >
                      <rect x="9" y="3" width="6" height="11" rx="3" />
                      <path d="M5 11a7 7 0 0 0 14 0M12 18v3M8.5 21h7" />
                    </svg>
                  )}
                </button>
              </div>
              <p className="jr-state-title">
                {voiceState === 'recording'
                  ? 'Идёт запись…'
                  : voiceState === 'starting'
                    ? 'Запрашиваем доступ к микрофону…'
                    : voiceState === 'processing'
                      ? 'Обрабатываем запись…'
                      : voiceFailed
                        ? 'Ошибка'
                        : 'Скажите команду'}
              </p>
              <div className="jr-mic-meter" aria-hidden="true">
                <span ref={micLevelFillRef} className="jr-mic-meter__fill" />
              </div>
              <p className="jr-mic-timer" aria-hidden="true">
                {voiceState === 'recording'
                  ? `${formatMicClock(recordElapsed)} / ${formatMicClock(MAX_VOICE_SECONDS)}`
                  : voiceState === 'starting'
                    ? `${formatMicClock(0)} / ${formatMicClock(MAX_VOICE_SECONDS)}`
                    : `до ${formatMicClock(MAX_VOICE_SECONDS)}`}
              </p>
              <span className={`jr-badge ${voiceBadgeClass}`} role="status">
                {voiceBadgeLabel}
              </span>
              <p className="jr-state-text">
                {!available
                  ? 'Служба Джарвиса остановлена или управляющий API недоступен: голосовая команда недоступна до запуска.'
                  : voiceState === 'starting'
                    ? 'Разрешите доступ к микрофону в браузере. Если запрос не появился, нажмите «Отмена».'
                    : voiceState === 'recording'
                      ? `Идёт запись: она остановится сама через ${MAX_VOICE_SECONDS} с; нажмите микрофон, чтобы закончить раньше.`
                      : `Нажмите микрофон и произнесите фразу. Запись остановится сама через ${MAX_VOICE_SECONDS} с; нажмите ещё раз, чтобы закончить раньше.`}
              </p>
              <div className="jr-voice-controls">
                {voiceState === 'starting' && (
                  <button type="button" className="jr-btn" onClick={stopVoiceRecording}>
                    Отмена
                  </button>
                )}
                <span className="jr-voice-toggle">
                  <Switch
                    checked={synthesize}
                    onChange={() => setSynthesize((value) => !value)}
                    label="Озвучивать ответ"
                    disabled={!available || voiceState !== 'idle'}
                  />
                  <span>Озвучивать ответ</span>
                </span>
                <button
                  type="button"
                  className="jr-btn"
                  onClick={() => void playVoiceAnswer()}
                  disabled={!voiceAudioUrl}
                >
                  Прослушать ответ
                </button>
              </div>
              {jarvis && (
                <p className="jr-hint">
                  {jarvis.settings.opencode_enabled
                    ? 'Поход в OpenCode включён: вопросы сверх локальных команд уйдут в OpenCode.'
                    : 'Поход в OpenCode выключен: Джарвис ответит только на локальные команды.'}
                </p>
              )}
            </div>
            {voiceError && (
              <p className="jr-banner jr-banner--error" role="alert">
                {voiceError}
              </p>
            )}
            {voicePlayError && (
              <p className="jr-banner jr-banner--warn" role="status">
                {voicePlayError}
              </p>
            )}
            {voiceResult && (
              <div className="jr-command-result" role="status">
                <p className="jr-command-meta">
                  {voiceResult.person} · распознано: {voiceResult.text || '—'}
                </p>
                {voiceResult.handled ? (
                  <p className="jr-command-answer">{voiceResult.answer ?? '—'}</p>
                ) : (
                  <p className="jr-command-answer jr-command-answer--muted">
                    {voiceResult.message ?? 'Команда не распознана.'}
                  </p>
                )}
              </div>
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
              Пользователь kate озвучивается как Катя, stepan как Стёпа. Ответ приходит из
              конвейера Джарвиса без изменений.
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
      </div>

      <section className="jr-panel" aria-labelledby="jr-social-title">
        <div className="jr-panel-head">
          <h2 className="jr-title" id="jr-social-title">
            Соцсети
          </h2>
          <span className="jr-panel-meta">VK, X и Reddit · черновики, одобренное и опубликованное</span>
        </div>
        {!available ? (
          <p className="jr-hint">
            Соцсети читаются через управляющий API и недоступны, пока служба остановлена.
          </p>
        ) : (
          <>
            {socialError && (
              <p className="jr-banner jr-banner--warn" role="status">
                {socialError}
              </p>
            )}
            <div className="jr-social-grid">
              <div className="jr-social-col" aria-label="Посты, которые Джарвис хочет опубликовать">
                <h3 className="jr-social-col-title">Хочет опубликовать</h3>
                {socialDrafts.length === 0 ? (
                  <p className="jr-hint">Черновиков пока нет.</p>
                ) : (
                  <ul className="jr-social-list">
                    {socialDrafts.map((post) => (
                      <li key={post.id} className="jr-social-card">
                        <div className="jr-social-card-head">
                          <span className="jr-social-network">{socialNetworkLabel(post.network)}</span>
                          <span className={`jr-badge ${socialBadgeClass(post.status)}`}>
                            {socialStatusLabel(post)}
                          </span>
                        </div>
                        <p className="jr-social-date">
                          Публикация: {formatSocialTime(post.scheduled_at)}
                        </p>
                        {post.subreddit ? (
                          <p className="jr-social-subreddit">r/{post.subreddit}</p>
                        ) : null}
                        {post.title ? (
                          <p className="jr-social-post-title">{post.title}</p>
                        ) : null}
                        {post.image_data_url ? (
                          <img
                            className="jr-social-image"
                            src={post.image_data_url}
                            alt=""
                            loading="lazy"
                          />
                        ) : null}
                        <SocialPostText text={post.text} />
                        {post.status === 'editing' && post.edit_instruction ? (
                          <p className="jr-hint">Правка: {post.edit_instruction}</p>
                        ) : null}
                        {post.status === 'editing' ? (
                          <p className="jr-hint">Джарвис перерабатывает пост…</p>
                        ) : null}
                        {post.last_error ? (
                          <p className="jr-social-error">{post.last_error}</p>
                        ) : null}
                        {post.status === 'pending' ? (
                          <div className="jr-social-actions">
                            <button
                              type="button"
                              className="jr-btn jr-btn--primary"
                              onClick={() => approveSocialPost(post)}
                              disabled={!available || socialBusyId !== null}
                            >
                              {socialBusyId === post.id ? 'Одобряем…' : 'Одобрить'}
                            </button>
                            <button
                              type="button"
                              className="jr-btn jr-btn--ghost"
                              onClick={(event) => openSocialEdit(post, event.currentTarget)}
                              disabled={!available || socialBusyId !== null}
                            >
                              Редактировать
                            </button>
                          </div>
                        ) : null}
                      </li>
                    ))}
                  </ul>
                )}
              </div>
              <div className="jr-social-col" aria-label="Одобренные посты, ожидающие публикации">
                <h3 className="jr-social-col-title">Одобрено</h3>
                {socialApproved.length === 0 ? (
                  <p className="jr-hint">Одобренных постов пока нет.</p>
                ) : (
                  <ul className="jr-social-list">
                    {socialApproved.map((post) => (
                      <li key={post.id} className="jr-social-card">
                        <div className="jr-social-card-head">
                          <span className="jr-social-network">{socialNetworkLabel(post.network)}</span>
                          <span className="jr-badge jr-badge--ok">{socialStatusLabel(post)}</span>
                        </div>
                        <p className="jr-social-date">
                          Публикация: {formatSocialTime(post.scheduled_at)}
                        </p>
                        {post.subreddit ? (
                          <p className="jr-social-subreddit">r/{post.subreddit}</p>
                        ) : null}
                        {post.title ? (
                          <p className="jr-social-post-title">{post.title}</p>
                        ) : null}
                        {post.image_data_url ? (
                          <img
                            className="jr-social-image"
                            src={post.image_data_url}
                            alt=""
                            loading="lazy"
                          />
                        ) : null}
                        <SocialPostText text={post.text} />
                        {post.last_error ? (
                          <p className="jr-social-error">{post.last_error}</p>
                        ) : null}
                      </li>
                    ))}
                  </ul>
                )}
              </div>
              <div className="jr-social-col" aria-label="Опубликованные посты">
                <h3 className="jr-social-col-title">Опубликовано</h3>
                {socialPublished.length === 0 ? (
                  <p className="jr-hint">Опубликованных постов пока нет.</p>
                ) : (
                  <ul className="jr-social-list">
                    {socialPublished.map((post) => {
                      const href = safeExternalUrl(post.url)
                      return (
                        <li key={post.id} className="jr-social-card">
                          <div className="jr-social-card-head">
                            <span className="jr-social-network">
                              {socialNetworkLabel(post.network)}
                            </span>
                            <span className="jr-badge jr-badge--ok">Опубликован</span>
                          </div>
                          <p className="jr-social-date">
                            Опубликовано: {formatSocialTime(post.published_at)}
                          </p>
                          {post.title ? (
                            <p className="jr-social-post-title">{post.title}</p>
                          ) : null}
                          {post.image_data_url ? (
                            <img
                              className="jr-social-image"
                              src={post.image_data_url}
                              alt=""
                              loading="lazy"
                            />
                          ) : null}
                          <SocialPostText text={post.text} />
                          {href ? (
                            <a
                              className="jr-social-link"
                              href={href}
                              target="_blank"
                              rel="noopener noreferrer"
                            >
                              Открыть пост в {socialNetworkLabel(post.network)}
                            </a>
                          ) : (
                            <p className="jr-hint">Ссылка на пост недоступна.</p>
                          )}
                        </li>
                      )
                    })}
                  </ul>
                )}
              </div>
            </div>
          </>
        )}
      </section>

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

      {socialEditTarget && (
        <JarvisModal
          titleId="jr-social-edit-title"
          busy={busy}
          onClose={() => setSocialEditTarget(null)}
          returnFocusRef={modalTriggerRef}
        >
          <form onSubmit={submitSocialEdit}>
            <h2 id="jr-social-edit-title">Редактировать пост</h2>
            <p className="muted small">
              {socialNetworkLabel(socialEditTarget.network)} · напиши, что поправить, и
              Джарвис переработает пост. Он снова попадёт на одобрение.
            </p>
            {socialFormError && (
              <p className="jr-banner jr-banner--error" role="alert">
                {socialFormError}
              </p>
            )}
            <label>
              Что поправить
              <textarea
                value={socialEditInstruction}
                onChange={(event) => setSocialEditInstruction(event.target.value)}
                placeholder="Например: сократи до трёх предложений и добавь немного иронии"
                maxLength={1000}
                disabled={busy}
                required
              />
            </label>
            <div className="modal-actions">
              <button
                type="button"
                className="jr-btn jr-btn--ghost"
                onClick={() => setSocialEditTarget(null)}
                disabled={busy}
              >
                Отмена
              </button>
              <button type="submit" className="jr-btn jr-btn--primary" disabled={busy}>
                {busy ? 'Отправляем…' : 'Отправить на доработку'}
              </button>
            </div>
          </form>
        </JarvisModal>
      )}

      {reminderDialog && (
        <JarvisModal
          titleId="jr-reminder-title"
          busy={busy}
          onClose={() => setReminderDialog(null)}
          returnFocusRef={modalTriggerRef}
        >
          <form onSubmit={submitReminder}>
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
                className="jr-btn jr-btn--ghost"
                onClick={() => setReminderDialog(null)}
                disabled={busy}
              >
                Отмена
              </button>
              <button type="submit" className="jr-btn jr-btn--primary" disabled={busy}>
                {busy
                  ? 'Сохраняем…'
                  : reminderDialog.mode === 'create'
                    ? 'Создать'
                    : 'Сохранить'}
              </button>
            </div>
          </form>
        </JarvisModal>
      )}

      {deleteTarget && (
        <JarvisModal
          titleId="jr-delete-title"
          busy={busy}
          onClose={() => setDeleteTarget(null)}
          returnFocusRef={modalTriggerRef}
        >
            <h2 id="jr-delete-title">Удалить напоминание?</h2>
            <p>
              «{deleteTarget.text || kindLabel(deleteTarget.kind)}» на {formatDue(deleteTarget.due)}{' '}
              будет удалено из состояния Джарвиса.
            </p>
            <div className="modal-actions">
              <button
                type="button"
                className="jr-btn jr-btn--ghost"
                onClick={() => setDeleteTarget(null)}
                disabled={busy}
              >
                Отмена
              </button>
              <button
                type="button"
                className="jr-btn jr-btn--danger"
                onClick={confirmDeleteReminder}
                disabled={busy}
              >
                {busy ? 'Удаляем…' : 'Удалить'}
              </button>
            </div>
        </JarvisModal>
      )}

      {serviceDialog && (
        <JarvisModal
          titleId="jr-service-dialog-title"
          busy={busy}
          onClose={() => setServiceDialog(null)}
          returnFocusRef={modalTriggerRef}
        >
            <h2 id="jr-service-dialog-title">{serviceDialog.label}</h2>
            <p>{serviceDialog.description}</p>
            <div className="modal-actions">
              <button
                type="button"
                className="jr-btn jr-btn--ghost"
                onClick={() => setServiceDialog(null)}
                disabled={busy}
              >
                Отмена
              </button>
              <button
                type="button"
                className="jr-btn jr-btn--primary"
                onClick={requestServiceAction}
                disabled={busy}
              >
                {busy ? 'Запрос…' : 'Продолжить'}
              </button>
            </div>
        </JarvisModal>
      )}

      {pending && (
        <JarvisModal
          titleId="jr-confirm-title"
          busy={busy}
          onClose={() => setPending(null)}
          returnFocusRef={modalTriggerRef}
        >
            <h2 id="jr-confirm-title">Подтверждение: {pending.label}</h2>
            <p className="muted small">
              {SERVICE_UNIT} · подтверждение действует до {formatAuditTime(pending.expires_at)}
            </p>
            <div className="modal-actions">
              <button
                type="button"
                className="jr-btn jr-btn--ghost"
                onClick={() => setPending(null)}
                disabled={busy}
              >
                Отмена
              </button>
              <button
                type="button"
                className="jr-btn jr-btn--primary"
                onClick={confirmServiceAction}
                disabled={busy}
              >
                {busy ? 'Выполняем…' : 'Подтвердить'}
              </button>
            </div>
        </JarvisModal>
      )}

      <footer className="jr-foot">
        <span>
          источники: управляющий API Джарвиса (state/settings.json, alarm_state.json, reminders.json,
          control_audit.log)
        </span>
        <span>секреты и токены не показываются</span>
      </footer>
    </main>
  )
}
