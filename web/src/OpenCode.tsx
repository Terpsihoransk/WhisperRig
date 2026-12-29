import { useCallback, useEffect, useRef, useState } from 'react'
import type { ChangeEvent, FormEvent } from 'react'
import { ApiError } from './api'
import {
  OPENCODE_EVENT_TYPES,
  createOpenCodeSession,
  fetchOpenCodeAgents,
  fetchOpenCodeMessages,
  fetchOpenCodeModels,
  fetchOpenCodePermissions,
  fetchOpenCodeProjects,
  fetchOpenCodeSession,
  fetchOpenCodeSessions,
  interruptOpenCode,
  replyOpenCodePermission,
  sendOpenCodePrompt,
  subscribeOpenCodeSession,
  unsubscribeOpenCodeSession,
  updateOpenCodeSession,
} from './opencode'
import type {
  OcAgent,
  OcAttachment,
  OcEvent,
  OcMessage,
  OcModel,
  OcModelRef,
  OcPermission,
  OcProject,
  OcSession,
} from './opencode'
import './opencode.css'

type ConnectionState = 'connecting' | 'live' | 'reconnecting'

type PendingAttachment = OcAttachment & { data: string; localId: string }

type ReadingFile = { id: string; name: string }

const ATTACHMENT_MIME_TYPES = [
  'image/png',
  'image/jpeg',
  'image/webp',
  'image/gif',
  'application/pdf',
  'text/plain',
  'text/markdown',
  'text/csv',
  'application/json',
] as const
const MAX_ATTACHMENTS = 5
const MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024
const MAX_TOTAL_ATTACHMENT_BYTES = 20 * 1024 * 1024
const MIME_BY_EXTENSION: Record<string, string> = {
  png: 'image/png',
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
  webp: 'image/webp',
  gif: 'image/gif',
  pdf: 'application/pdf',
  txt: 'text/plain',
  md: 'text/markdown',
  csv: 'text/csv',
  json: 'application/json',
}

function formatBytes(bytes: number): string {
  if (bytes < 1024) return `${bytes} Б`
  if (bytes < 1024 * 1024) return `${Math.round(bytes / 1024)} КБ`
  return `${(bytes / (1024 * 1024)).toLocaleString('ru-RU', { maximumFractionDigits: 1 })} МБ`
}

function attachmentMime(file: File): string {
  if (file.type) return file.type.split(';', 1)[0].trim().toLowerCase()
  const extension = file.name.split('.').pop()?.toLowerCase() ?? ''
  return MIME_BY_EXTENSION[extension] ?? ''
}

function attachmentLimitError(items: readonly OcAttachment[], size: number): string {
  if (items.length >= MAX_ATTACHMENTS) return `Нельзя прикрепить больше ${MAX_ATTACHMENTS} файлов`
  const total = items.reduce((sum, item) => sum + item.size, 0)
  if (total + size > MAX_TOTAL_ATTACHMENT_BYTES) return 'Суммарный размер вложений больше 20 МБ'
  return ''
}

function createLocalId(): string {
  return `${Date.now()}-${Math.random().toString(36).slice(2)}`
}

function readFileBase64(file: File): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => {
      const result = String(reader.result ?? '')
      const comma = result.indexOf(',')
      resolve(comma === -1 ? '' : result.slice(comma + 1))
    }
    reader.onerror = () => reject(new Error(`Не удалось прочитать файл ${file.name}`))
    reader.readAsDataURL(file)
  })
}

function PaperclipIcon() {
  return (
    <svg
      width="14"
      height="14"
      viewBox="0 0 24 24"
      fill="none"
      stroke="currentColor"
      strokeWidth="1.8"
      aria-hidden="true"
    >
      <path d="M21 12.5 12.5 21a5 5 0 0 1-7-7l9-9a3.5 3.5 0 0 1 5 5l-9 9a2 2 0 0 1-3-3l8-8" />
    </svg>
  )
}

function displayName(username: string): string {
  if (username === 'kate') return 'Катя'
  if (username === 'stepan') return 'Стёпа'
  return username || 'Вы'
}

function formatClock(value: number | null | undefined): string {
  if (value === null || value === undefined) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit' })
}

function formatTimestamp(value: number | null | undefined): string {
  if (value === null || value === undefined) return ''
  const date = new Date(value)
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleString('ru-RU', {
    day: '2-digit',
    month: '2-digit',
    hour: '2-digit',
    minute: '2-digit',
  })
}

function sessionTitle(session: OcSession | null | undefined): string {
  if (!session) return ''
  return session.title.trim() || 'Новая сессия'
}

function sessionWord(count: number): string {
  const mod10 = count % 10
  const mod100 = count % 100
  if (mod10 === 1 && mod100 !== 11) return 'сессия'
  if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) return 'сессии'
  return 'сессий'
}

function modelOptionValue(providerId: string, modelId: string): string {
  return JSON.stringify([providerId, modelId])
}

function modelRefValue(model: OcModelRef | null | undefined): string {
  return model ? modelOptionValue(model.provider_id, model.id) : ''
}

function parseModelValue(value: string): OcModelRef | null {
  if (!value) return null
  try {
    const parsed: unknown = JSON.parse(value)
    if (
      Array.isArray(parsed) &&
      parsed.length === 2 &&
      typeof parsed[0] === 'string' &&
      typeof parsed[1] === 'string'
    ) {
      return { provider_id: parsed[0], id: parsed[1] }
    }
  } catch {
    return null
  }
  return null
}

function isUnauthorized(err: unknown): boolean {
  return err instanceof ApiError && err.status === 401
}

function isNotFound(err: unknown): boolean {
  return err instanceof ApiError && err.status === 404
}

export function OpenCodePage({
  onUnauthorized,
  initialSessionId,
}: {
  onUnauthorized: () => void
  initialSessionId?: string
}) {
  const [username, setUsername] = useState('')
  const [port, setPort] = useState<number | null>(null)
  const [projects, setProjects] = useState<OcProject[]>([])
  const [projectId, setProjectId] = useState('')
  const [sessions, setSessions] = useState<OcSession[]>([])
  const [sessionId, setSessionId] = useState('')
  const [messages, setMessages] = useState<OcMessage[]>([])
  const [permissions, setPermissions] = useState<OcPermission[]>([])
  const [attachments, setAttachments] = useState<PendingAttachment[]>([])
  const [readingFiles, setReadingFiles] = useState<ReadingFile[]>([])
  const [agents, setAgents] = useState<OcAgent[]>([])
  const [models, setModels] = useState<OcModel[]>([])
  const [createAgent, setCreateAgent] = useState('')
  const [createModel, setCreateModel] = useState('')
  const [input, setInput] = useState('')
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [actionError, setActionError] = useState('')
  const [createError, setCreateError] = useState('')
  const [reloadKey, setReloadKey] = useState(0)
  const [streamError, setStreamError] = useState('')
  const [creating, setCreating] = useState(false)
  const [sending, setSending] = useState(false)
  const [interrupting, setInterrupting] = useState(false)
  const [subscribing, setSubscribing] = useState(false)
  const [replyingPermission, setReplyingPermission] = useState('')
  const [connection, setConnection] = useState<ConnectionState>('connecting')

  const projectIdRef = useRef('')
  const sessionIdRef = useRef('')
  const attachmentsRef = useRef<PendingAttachment[]>([])
  const agentRef = useRef<string | null>(null)
  const messagesRequestRef = useRef(0)
  const fileInputRef = useRef<HTMLInputElement | null>(null)
  const chatRef = useRef<HTMLDivElement | null>(null)
  const stickToBottomRef = useRef(true)
  const reconnectRef = useRef(false)
  const onEventRef = useRef<(event: OcEvent) => void>(() => {})
  const refreshAfterReconnectRef = useRef<() => void>(() => {})

  const currentSession = sessions.find((session) => session.id === sessionId) ?? null
  const currentProject = projects.find((project) => project.id === projectId) ?? null
  const busy = currentSession?.busy ?? false
  const currentSessionAgent = currentSession?.agent ?? null
  const currentSubscribed = currentSession?.subscribed ?? false
  const liveAnnouncement =
    readingFiles.length > 0
      ? `Читаем файл: ${readingFiles.map((item) => item.name).join(', ')}`
      : permissions.length > 0
        ? `Запрос разрешения: инструмент ${permissions[0].action || 'неизвестный'}`
        : ''

  const loadProjectSessions = useCallback(
    async (targetProject: string, selectFirst: boolean) => {
      if (!targetProject) {
        setSessions([])
        return
      }
      try {
        const list = await fetchOpenCodeSessions(targetProject)
        if (targetProject !== projectIdRef.current) return
        setSessions(list)
        if (selectFirst) {
          const first = list[0]?.id ?? ''
          sessionIdRef.current = first
          setSessionId(first)
          setMessages([])
        } else if (sessionIdRef.current && !list.some((item) => item.id === sessionIdRef.current)) {
          sessionIdRef.current = ''
          setSessionId('')
          setMessages([])
          setPermissions([])
        }
      } catch (err) {
        if (isUnauthorized(err)) {
          onUnauthorized()
        } else {
          setError(err instanceof Error ? err.message : 'Не удалось загрузить сессии')
        }
      }
    },
    [onUnauthorized],
  )

  const refreshSessionsQuiet = useCallback(async () => {
    const project = projectIdRef.current
    if (!project) return
    try {
      const list = await fetchOpenCodeSessions(project)
      if (project !== projectIdRef.current) return
      setSessions(list)
    } catch (err) {
      if (isUnauthorized(err)) onUnauthorized()
    }
  }, [onUnauthorized])

  const reconcileMessages = useCallback(
    async (id: string) => {
      const requestId = ++messagesRequestRef.current
      try {
        const list = await fetchOpenCodeMessages(id)
        if (requestId === messagesRequestRef.current && id === sessionIdRef.current) {
          setMessages(list)
        }
      } catch (err) {
        if (isUnauthorized(err)) onUnauthorized()
      }
    },
    [onUnauthorized],
  )

  const refreshPermissions = useCallback(
    async (id: string) => {
      try {
        const list = await fetchOpenCodePermissions(id)
        if (id === sessionIdRef.current) setPermissions(list)
      } catch (err) {
        if (isUnauthorized(err)) onUnauthorized()
      }
    },
    [onUnauthorized],
  )

  const refreshAfterReconnect = useCallback(async () => {
    await refreshSessionsQuiet()
    const id = sessionIdRef.current
    if (id) {
      await reconcileMessages(id)
      await refreshPermissions(id)
    }
  }, [reconcileMessages, refreshPermissions, refreshSessionsQuiet])

  const onEvent = useCallback(
    (event: OcEvent) => {
      const data = event.data ?? {}
      const eventSession = typeof data.sessionID === 'string' ? data.sessionID : ''
      if (event.type === 'session.text.delta') {
        if (!eventSession || eventSession !== sessionIdRef.current) return
        const messageId = typeof data.assistantMessageID === 'string' ? data.assistantMessageID : ''
        const delta = typeof data.delta === 'string' ? data.delta : ''
        if (!messageId || !delta) return
        setMessages((prev) => {
          const index = prev.findIndex((item) => item.id === messageId)
          if (index === -1) {
            const assistant: OcMessage = {
              id: messageId,
              role: 'assistant',
              text: delta,
              created: Date.now(),
              agent: agentRef.current,
              tools: [],
            }
            return [...prev, assistant]
          }
          const updated = prev.slice()
          const current = updated[index]
          updated[index] = { ...current, text: `${current.text ?? ''}${delta}` }
          return updated
        })
        return
      }
      if (event.type === 'session.execution.started') {
        if (!eventSession) return
        setSessions((prev) =>
          prev.map((item) => (item.id === eventSession ? { ...item, busy: true } : item)),
        )
        return
      }
      if (
        event.type === 'session.execution.succeeded' ||
        event.type === 'session.execution.failed' ||
        event.type === 'session.execution.interrupted'
      ) {
        if (!eventSession) return
        setSessions((prev) =>
          prev.map((item) => (item.id === eventSession ? { ...item, busy: false } : item)),
        )
        if (eventSession === sessionIdRef.current) {
          void reconcileMessages(eventSession).then(() => {
            refreshSessionsQuiet()
            refreshPermissions(eventSession)
          })
        }
        return
      }
      if (event.type === 'permission.asked') {
        const permissionId = typeof data.id === 'string' ? data.id : ''
        if (!permissionId || !eventSession || eventSession !== sessionIdRef.current) return
        const resources = Array.isArray(data.resources)
          ? data.resources.filter((item): item is string => typeof item === 'string')
          : []
        const permission: OcPermission = {
          id: permissionId,
          session_id: eventSession,
          action: typeof data.action === 'string' ? data.action : '',
          resources,
          message: typeof data.message === 'string' && data.message ? data.message : null,
        }
        setPermissions((prev) =>
          prev.some((item) => item.id === permissionId) ? prev : [...prev, permission],
        )
        return
      }
      if (event.type === 'permission.replied') {
        const requestId = typeof data.requestID === 'string' ? data.requestID : ''
        if (!requestId || !eventSession || eventSession !== sessionIdRef.current) return
        setPermissions((prev) => prev.filter((item) => item.id !== requestId))
        return
      }
      if (event.type === 'session.deleted') {
        if (eventSession && eventSession === sessionIdRef.current) {
          sessionIdRef.current = ''
          setSessionId('')
          setMessages([])
          setPermissions([])
        }
        void refreshSessionsQuiet()
        return
      }
      if (event.type === 'session.created' || event.type === 'session.renamed') {
        void refreshSessionsQuiet()
      }
    },
    [reconcileMessages, refreshPermissions, refreshSessionsQuiet],
  )

  useEffect(() => {
    projectIdRef.current = projectId
  }, [projectId])

  useEffect(() => {
    sessionIdRef.current = sessionId
  }, [sessionId])

  useEffect(() => {
    agentRef.current = currentSessionAgent
  }, [currentSessionAgent])

  useEffect(() => {
    onEventRef.current = onEvent
  }, [onEvent])

  useEffect(() => {
    refreshAfterReconnectRef.current = () => {
      void refreshAfterReconnect()
    }
  }, [refreshAfterReconnect])

  useEffect(() => {
    let cancelled = false
    async function load() {
      try {
        const [projectsData, agentsData, modelsData] = await Promise.all([
          fetchOpenCodeProjects(),
          fetchOpenCodeAgents(),
          fetchOpenCodeModels(),
        ])
        if (cancelled) return
        setUsername(projectsData.username)
        setPort(projectsData.port)
        setProjects(projectsData.projects)
        setAgents(agentsData)
        setModels(modelsData)
        setError('')
        let targetProjectId = projectsData.projects[0]?.id ?? ''
        let targetSession: OcSession | null = null
        let targetError = ''
        if (initialSessionId) {
          try {
            // Сессия могла быть старше 50 последних, поэтому запрашиваем её по id.
            const fetched = await fetchOpenCodeSession(initialSessionId)
            targetSession = fetched
            if (projectsData.projects.some((project) => project.id === fetched.project_id)) {
              targetProjectId = fetched.project_id
            }
            if (!projectsData.projects.some((project) => project.id === targetProjectId)) {
              targetProjectId = ''
            }
          } catch (err) {
            if (cancelled) return
            if (isUnauthorized(err)) {
              onUnauthorized()
              return
            }
            targetError =
              err instanceof Error && err.message ? err.message : 'Сессия OpenCode не найдена'
          }
        }
        projectIdRef.current = targetProjectId
        setProjectId(targetProjectId)
        if (targetError) {
          setError(`Не удалось открыть сессию ${initialSessionId}: ${targetError}`)
          return
        }
        if (initialSessionId && !targetProjectId) {
          setError(`Сессия ${initialSessionId} не найдена в проектах пользователя`)
          return
        }
        if (!targetProjectId) {
          return
        }
        const openedSession = targetSession
        await loadProjectSessions(targetProjectId, !openedSession)
        if (openedSession) {
          sessionIdRef.current = openedSession.id
          setSessionId(openedSession.id)
          setSessions((current) =>
            current.some((item) => item.id === openedSession.id)
              ? current
              : [openedSession, ...current],
          )
        }
      } catch (err) {
        if (cancelled) return
        if (isUnauthorized(err)) {
          onUnauthorized()
        } else {
          setError(err instanceof Error ? err.message : 'Не удалось загрузить OpenCode')
        }
      } finally {
        if (!cancelled) setLoading(false)
      }
    }
    void load()
    return () => {
      cancelled = true
    }
  }, [onUnauthorized, loadProjectSessions, initialSessionId, reloadKey])

  useEffect(() => {
    if (!sessionId) return
    const requestId = ++messagesRequestRef.current
    fetchOpenCodeMessages(sessionId)
      .then((list) => {
        if (requestId !== messagesRequestRef.current || sessionId !== sessionIdRef.current) return
        setMessages(list)
      })
      .catch((err: unknown) => {
        if (requestId !== messagesRequestRef.current || sessionId !== sessionIdRef.current) return
        if (isUnauthorized(err)) {
          onUnauthorized()
        } else {
          setActionError(err instanceof Error ? err.message : 'Не удалось загрузить сообщения')
        }
      })
  }, [sessionId, onUnauthorized])

  useEffect(() => {
    if (!sessionId) return
    let active = true
    fetchOpenCodePermissions(sessionId)
      .then((list) => {
        if (active && sessionId === sessionIdRef.current) setPermissions(list)
      })
      .catch((err: unknown) => {
        if (!active) return
        if (isUnauthorized(err)) {
          onUnauthorized()
        } else {
          setActionError(err instanceof Error ? err.message : 'Не удалось загрузить разрешения')
        }
      })
    return () => {
      active = false
    }
  }, [sessionId, onUnauthorized])

  useEffect(() => {
    const source = new EventSource('/api/v1/opencode/events')
    const handleOpen = () => {
      setConnection('live')
      setStreamError('')
      if (reconnectRef.current) {
        reconnectRef.current = false
        refreshAfterReconnectRef.current()
      }
    }
    const handleError = () => {
      reconnectRef.current = true
      setConnection('reconnecting')
    }
    const dispatch = (event: Event) => {
      const message = event as MessageEvent
      try {
        const parsed = JSON.parse(String(message.data)) as OcEvent
        if (parsed && typeof parsed.type === 'string') {
          onEventRef.current(parsed)
        }
      } catch {
        // Битый кадр потока пропускаем; историю всё равно сверим при завершении ответа.
      }
    }
    const handleStreamError = (event: Event) => {
      const message = event as MessageEvent
      try {
        const parsed = JSON.parse(String(message.data)) as { error?: { message?: string } }
        setStreamError(parsed.error?.message ?? 'Поток событий OpenCode сообщил об ошибке')
      } catch {
        setStreamError('Поток событий OpenCode сообщил об ошибке')
      }
    }
    source.onopen = handleOpen
    source.onerror = handleError
    for (const type of OPENCODE_EVENT_TYPES) source.addEventListener(type, dispatch)
    source.addEventListener('stream_error', handleStreamError)
    return () => {
      for (const type of OPENCODE_EVENT_TYPES) source.removeEventListener(type, dispatch)
      source.removeEventListener('stream_error', handleStreamError)
      source.close()
    }
  }, [])

  function handleProjectChange(value: string) {
    if (value === projectIdRef.current) return
    projectIdRef.current = value
    setProjectId(value)
    sessionIdRef.current = ''
    setSessionId('')
    setMessages([])
    setPermissions([])
    setActionError('')
    setCreateError('')
    void loadProjectSessions(value, true)
  }

  function handleSelectSession(session: OcSession) {
    if (session.id === sessionIdRef.current) return
    messagesRequestRef.current += 1
    setActionError('')
    setMessages([])
    setPermissions([])
    sessionIdRef.current = session.id
    setSessionId(session.id)
  }

  async function handleCreateSession() {
    if (!projectId || creating) return
    setCreating(true)
    setActionError('')
    setCreateError('')
    const targetProject = projectId
    try {
      const model = parseModelValue(createModel)
      const created = await createOpenCodeSession({
        project_id: targetProject,
        agent: createAgent || undefined,
        model: model ?? undefined,
      })
      const list = await fetchOpenCodeSessions(targetProject)
      if (projectIdRef.current !== targetProject) return
      setSessions(list)
      sessionIdRef.current = created.id
      setSessionId(created.id)
      setMessages([])
      setPermissions([])
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
      } else {
        setCreateError(err instanceof Error ? err.message : 'Не удалось создать сессию')
      }
    } finally {
      setCreating(false)
    }
  }

  // Все изменения вложений идут через ref: параллельные чтения файлов не перезаписывают друг друга.
  function replaceAttachments(updater: (prev: PendingAttachment[]) => PendingAttachment[]) {
    const next = updater(attachmentsRef.current)
    attachmentsRef.current = next
    setAttachments(next)
  }

  async function handleFileSelect(event: ChangeEvent<HTMLInputElement>) {
    const files = Array.from(event.target.files ?? [])
    event.target.value = ''
    if (files.length === 0) return
    setActionError('')
    for (const file of files) {
      const mime = attachmentMime(file)
      if (!(ATTACHMENT_MIME_TYPES as readonly string[]).includes(mime)) {
        setActionError(`Файл «${file.name}»: этот тип не поддерживается`)
        continue
      }
      if (file.size > MAX_ATTACHMENT_BYTES) {
        setActionError(`Файл «${file.name}» больше 10 МБ`)
        continue
      }
      const earlyLimitError = attachmentLimitError(attachmentsRef.current, file.size)
      if (earlyLimitError) {
        setActionError(earlyLimitError)
        break
      }
      const readId = createLocalId()
      setReadingFiles((prev) => [...prev, { id: readId, name: file.name }])
      try {
        const data = await readFileBase64(file)
        if (!data) {
          setActionError(`Не удалось прочитать файл «${file.name}»`)
          continue
        }
        const limitError = attachmentLimitError(attachmentsRef.current, file.size)
        if (limitError) {
          setActionError(limitError)
          continue
        }
        replaceAttachments((prev) => [
          ...prev,
          { localId: readId, name: file.name, mime, size: file.size, data },
        ])
      } catch (err) {
        setActionError(err instanceof Error ? err.message : 'Не удалось прочитать файл')
      } finally {
        setReadingFiles((prev) => prev.filter((item) => item.id !== readId))
      }
    }
  }

  function handleRemoveAttachment(localId: string) {
    replaceAttachments((prev) => prev.filter((item) => item.localId !== localId))
  }

  async function handleSend(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const text = input.trim()
    if (!sessionId || readingFiles.length > 0 || (!text && attachments.length === 0) || sending) {
      return
    }
    setSending(true)
    setActionError('')
    const targetSession = sessionId
    const pendingAttachments = attachmentsRef.current
    const sentAttachments = pendingAttachments.map((item) => ({
      name: item.name,
      mime: item.mime,
      data: item.data,
    }))
    try {
      await sendOpenCodePrompt(targetSession, text, sentAttachments)
      setInput('')
      replaceAttachments(() => [])
      const messageAttachments: OcAttachment[] = pendingAttachments.map((item) => ({
        name: item.name,
        mime: item.mime,
        size: item.size,
      }))
      setMessages((prev) => [
        ...prev,
        {
          id: `local-${Date.now()}`,
          role: 'user',
          text,
          created: Date.now(),
          attachments: messageAttachments,
        },
      ])
      setSessions((prev) =>
        prev.map((item) => (item.id === targetSession ? { ...item, busy: true } : item)),
      )
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
      } else {
        setActionError(err instanceof Error ? err.message : 'Не удалось отправить сообщение')
      }
    } finally {
      setSending(false)
    }
  }

  async function handleReplyPermission(permission: OcPermission, decision: 'allow' | 'reject') {
    if (!sessionId || replyingPermission) return
    setReplyingPermission(permission.id)
    setActionError('')
    try {
      await replyOpenCodePermission(sessionId, permission.id, decision)
      setPermissions((prev) => prev.filter((item) => item.id !== permission.id))
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
      } else if (isNotFound(err)) {
        // Запрос уже обработан в OpenCode — убираем блок, чтобы не предлагать повторные клики.
        setPermissions((prev) => prev.filter((item) => item.id !== permission.id))
        setActionError(err instanceof Error ? err.message : 'Запрос разрешения не найден или уже обработан')
      } else {
        setActionError(err instanceof Error ? err.message : 'Не удалось ответить на запрос разрешения')
      }
    } finally {
      setReplyingPermission('')
    }
  }

  async function handleInterrupt() {
    if (!sessionId || !busy || interrupting) return
    setInterrupting(true)
    setActionError('')
    const targetSession = sessionId
    try {
      const stopped = await interruptOpenCode(targetSession)
      if (stopped) {
        setSessions((prev) =>
          prev.map((item) => (item.id === targetSession ? { ...item, busy: false } : item)),
        )
        await reconcileMessages(targetSession)
        await refreshSessionsQuiet()
      }
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
      } else {
        setActionError(err instanceof Error ? err.message : 'Не удалось остановить ответ')
      }
    } finally {
      setInterrupting(false)
    }
  }

  async function handleToggleSubscription() {
    if (!sessionId || !currentSession || subscribing) return
    const targetSession = sessionId
    const next = !currentSubscribed
    setSubscribing(true)
    setActionError('')
    try {
      if (next) {
        await subscribeOpenCodeSession(targetSession)
      } else {
        await unsubscribeOpenCodeSession(targetSession)
      }
      setSessions((prev) =>
        prev.map((item) =>
          item.id === targetSession ? { ...item, subscribed: next } : item,
        ),
      )
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
      } else {
        setActionError(
          err instanceof Error ? err.message : 'Не удалось изменить отслеживание сессии',
        )
      }
    } finally {
      setSubscribing(false)
    }
  }

  async function handleAgentChange(value: string) {
    if (!sessionId || !currentSession || !value) return
    if (value === (currentSession.agent ?? '')) return
    const targetSession = sessionId
    const previous = currentSession.agent
    setActionError('')
    setSessions((prev) =>
      prev.map((item) => (item.id === targetSession ? { ...item, agent: value } : item)),
    )
    try {
      await updateOpenCodeSession(targetSession, { agent: value })
    } catch (err) {
      setSessions((prev) =>
        prev.map((item) => (item.id === targetSession ? { ...item, agent: previous } : item)),
      )
      if (isUnauthorized(err)) {
        onUnauthorized()
      } else {
        setActionError(err instanceof Error ? err.message : 'Не удалось сменить агента')
      }
    }
  }

  async function handleModelChange(value: string) {
    const model = parseModelValue(value)
    if (!sessionId || !currentSession || !model) return
    const previous = currentSession.model
    if (previous && previous.id === model.id && previous.provider_id === model.provider_id) return
    const targetSession = sessionId
    setActionError('')
    setSessions((prev) =>
      prev.map((item) => (item.id === targetSession ? { ...item, model } : item)),
    )
    try {
      await updateOpenCodeSession(targetSession, { model })
    } catch (err) {
      setSessions((prev) =>
        prev.map((item) => (item.id === targetSession ? { ...item, model: previous } : item)),
      )
      if (isUnauthorized(err)) {
        onUnauthorized()
      } else {
        setActionError(err instanceof Error ? err.message : 'Не удалось сменить модель')
      }
    }
  }

  const visibleMessages = messages.filter((message) => {
    if (message.role === 'idle') return message.outcome !== 'succeeded'
    if (message.role === 'assistant') {
      return (message.text?.trim() ?? '') !== '' || (message.tools?.length ?? 0) > 0
    }
    return true
  })
  const lastVisible = visibleMessages[visibleMessages.length - 1]
  const awaitingAssistant = busy && (!lastVisible || lastVisible.role !== 'assistant')
  const lastVisibleText = lastVisible?.text ?? ''
  const visibleMessagesCount = visibleMessages.length

  useEffect(() => {
    stickToBottomRef.current = true
  }, [sessionId])

  useEffect(() => {
    const element = chatRef.current
    if (!element || !stickToBottomRef.current) {
      return
    }
    element.scrollTop = element.scrollHeight
  }, [sessionId, visibleMessagesCount, lastVisibleText, awaitingAssistant])

  const currentAgentValue = currentSession?.agent ?? ''
  const currentModelValue = modelRefValue(currentSession?.model)
  const currentModelInList =
    currentSession?.model !== null &&
    currentSession?.model !== undefined &&
    models.some(
      (model) =>
        model.id === currentSession.model?.id &&
        model.provider_id === currentSession.model?.provider_id,
    )
  const currentAgentInList = agents.some((agent) => agent.id === currentAgentValue)

  return (
    <div className="oc-root">
      <main className="oc-page" id="main">
        <header className="oc-page-head">
          <div className="oc-page-head__text">
            <h1>OpenCode</h1>
            <p className="oc-lede">
              {port !== null
                ? `Экземпляр ${username || 'пользователя'} слушает 127.0.0.1:${port}.`
                : `Экземпляр ${username || 'пользователя'} запущен.`}{' '}
              Каждый пользователь видит только свои проекты и сессии.
            </p>
          </div>
          {port !== null && (
            <div className="oc-page-head__metric">
              <p className="oc-head-metric" aria-label={`Порт экземпляра ${username}`}>
                {port}
              </p>
              <p className="oc-head-metric__cap">порт экземпляра {username || 'пользователя'}</p>
            </div>
          )}
        </header>

        {loading ? (
          <p className="oc-empty">Загрузка проектов и сессий…</p>
        ) : (
          <div className="oc-layout">
            <aside className="oc-stack oc-sidebar" aria-label="Проекты и сессии">
              <section className="oc-panel" aria-labelledby="oc-proj-title">
                <div className="oc-panel__head">
                  <h2 className="oc-panel__title" id="oc-proj-title">
                    Проект
                  </h2>
                  <span className="oc-panel__meta">экземпляр {username || '—'}</span>
                </div>
                {error && (
                  <div className="oc-alert oc-alert--local" role="alert">
                    <span>{error}</span>
                    <button
                      className="oc-btn oc-btn--ghost"
                      type="button"
                      onClick={() => {
                        setLoading(true)
                        setReloadKey((key) => key + 1)
                      }}
                    >
                      Повторить
                    </button>
                  </div>
                )}
                <label className="oc-field" htmlFor="oc-project-select">
                  <span className="oc-field__label">Проект экземпляра</span>
                  <select
                    id="oc-project-select"
                    value={projectId}
                    title={projects.find((project) => project.id === projectId)?.name ?? 'Проект'}
                    onChange={(event) => handleProjectChange(event.target.value)}
                    disabled={creating}
                  >
                    {projects.length === 0 && <option value="">Проектов нет</option>}
                    {projects.map((project) => (
                      <option key={project.id} value={project.id}>
                        {project.name}
                      </option>
                    ))}
                  </select>
                </label>
                <details className="oc-create">
                  <summary>Новая сессия</summary>
                  <div className="oc-create__body">
                    <label className="oc-field" htmlFor="oc-create-agent">
                      <span className="oc-field__label">Агент новой сессии</span>
                      <select
                        id="oc-create-agent"
                        value={createAgent}
                        title={agents.find((agent) => agent.id === createAgent)?.name ?? 'Агент по умолчанию'}
                        onChange={(event) => setCreateAgent(event.target.value)}
                        disabled={creating}
                      >
                        <option value="">Агент по умолчанию</option>
                        {agents.map((agent) => (
                          <option key={agent.id} value={agent.id}>
                            {agent.name}
                          </option>
                        ))}
                      </select>
                    </label>
                    <label className="oc-field" htmlFor="oc-create-model">
                      <span className="oc-field__label">Модель новой сессии</span>
                      <select
                        id="oc-create-model"
                        value={createModel}
                        title={
                          models.find(
                            (model) => modelOptionValue(model.provider_id, model.id) === createModel,
                          )?.name ?? 'Модель по умолчанию'
                        }
                        onChange={(event) => setCreateModel(event.target.value)}
                        disabled={creating}
                      >
                        <option value="">Модель по умолчанию</option>
                        {models.map((model) => (
                          <option key={`${model.provider_id}:${model.id}`} value={modelOptionValue(model.provider_id, model.id)}>
                            {model.name}
                          </option>
                        ))}
                      </select>
                    </label>
                    {createError && (
                      <div className="oc-alert oc-alert--local" role="alert">
                        <span>{createError}</span>
                        <button
                          className="oc-btn oc-btn--ghost"
                          type="button"
                          onClick={() => void handleCreateSession()}
                          disabled={creating}
                        >
                          Повторить
                        </button>
                      </div>
                    )}
                    <button
                      className="oc-btn oc-btn--primary oc-btn--block"
                      type="button"
                      onClick={() => void handleCreateSession()}
                      disabled={!projectId || creating}
                    >
                      {creating ? 'Создаём…' : 'Новая сессия'}
                    </button>
                  </div>
                </details>
                {currentProject && <p className="oc-field__hint">Путь: {currentProject.canonical}</p>}
              </section>

              <section className="oc-panel" aria-labelledby="oc-sess-title">
                <div className="oc-panel__head">
                  <h2 className="oc-panel__title" id="oc-sess-title">
                    Сессии{currentProject ? ` ${currentProject.name}` : ''}
                  </h2>
                  <span className="oc-panel__meta">
                    {sessions.length} {sessionWord(sessions.length)}
                  </span>
                </div>
                {sessions.length === 0 ? (
                  <p className="oc-empty">В этом проекте сессий пока нет.</p>
                ) : (
                  <ul className="oc-session-list">
                    {sessions.map((session) => (
                      <li key={session.id}>
                        <button
                          type="button"
                          className="oc-session-link"
                          aria-current={session.id === sessionId ? 'true' : undefined}
                          onClick={() => handleSelectSession(session)}
                        >
                          <span>{sessionTitle(session)}</span>
                          <small>
                            {session.id}
                            {session.subscribed ? ' · слежу' : ''}
                            {session.busy ? ' · идёт ответ' : ''}
                            {session.updated ? ` · ${formatTimestamp(session.updated)}` : ''}
                          </small>
                        </button>
                      </li>
                    ))}
                  </ul>
                )}
              </section>
            </aside>

            <section
              className="oc-panel oc-stack oc-chat-panel"
              id="chat"
              aria-labelledby="oc-chat-title"
            >
              <div
                className="oc-sr-only"
                role="status"
                aria-live="polite"
                aria-atomic="true"
              >
                {liveAnnouncement}
              </div>
              {!currentSession ? (
                <div className="oc-empty-state">
                  <h2 className="oc-panel__title" id="oc-chat-title">
                    Чат OpenCode
                  </h2>
                  <p className="oc-empty">
                    Выберите сессию слева или создайте новую в выбранном проекте.
                  </p>
                </div>
              ) : (
                <>
                  <div className="oc-between">
                    <div className="oc-stack oc-stack--tight">
                      <h2 className="oc-panel__title" id="oc-chat-title">
                        {sessionTitle(currentSession)}
                      </h2>
                      <p className="oc-panel__meta">
                        {currentProject?.name ?? 'Проект'}, {currentSession.id}; агент{' '}
                        {currentSession.agent ?? 'по умолчанию'};{' '}
                        {busy ? 'ответ идёт потоком' : 'сессия свободна'}
                      </p>
                    </div>
                    <div className="oc-cluster">
                      <span
                        className={`oc-live${connection === 'reconnecting' ? ' oc-live--warn' : ''}`}
                      >
                        <span
                          className={`oc-lamp ${
                            connection === 'live'
                              ? 'oc-lamp--ok'
                              : connection === 'reconnecting'
                                ? 'oc-lamp--warn'
                                : 'oc-lamp--off'
                          }`}
                        />
                        {connection === 'live'
                          ? 'поток жив'
                          : connection === 'reconnecting'
                            ? 'переподключение…'
                            : 'подключение…'}
                      </span>
                      <button
                        type="button"
                        role="switch"
                        aria-checked={currentSubscribed}
                        className={`oc-watch${currentSubscribed ? ' oc-watch--on' : ''}`}
                        onClick={() => void handleToggleSubscription()}
                        disabled={subscribing}
                      >
                        <span className="oc-watch__track" aria-hidden="true">
                          <span className="oc-watch__thumb" />
                        </span>
                        <span>Следить за сессией</span>
                      </button>
                      <span className={`oc-badge ${busy ? 'oc-badge--accent' : 'oc-badge--off'}`}>
                        {busy ? 'Идёт ответ' : 'Свободна'}
                      </span>
                      <button
                        className="oc-btn oc-btn--danger"
                        type="button"
                        onClick={() => void handleInterrupt()}
                        disabled={!busy || interrupting}
                      >
                        {interrupting ? 'Останавливаем…' : 'Остановить ответ'}
                      </button>
                    </div>
                  </div>

                  {actionError && (
                    <div className="oc-alert oc-alert--local" role="alert">
                      <span>{actionError}</span>
                      <button
                        className="oc-btn oc-btn--ghost"
                        type="button"
                        onClick={() => refreshAfterReconnectRef.current()}
                      >
                        Повторить
                      </button>
                    </div>
                  )}
                  {streamError && (
                    <div className="oc-alert oc-alert--local" role="alert">
                      <span>{streamError}</span>
                      <button
                        className="oc-btn oc-btn--ghost"
                        type="button"
                        onClick={() => refreshAfterReconnectRef.current()}
                      >
                        Повторить
                      </button>
                    </div>
                  )}

                  <div
                    ref={chatRef}
                    className="oc-chat"
                    role="log"
                    aria-label="Переписка в сессии"
                    onScroll={(event) => {
                      const element = event.currentTarget
                      stickToBottomRef.current =
                        element.scrollHeight - element.scrollTop - element.clientHeight < 80
                    }}
                  >
                    {visibleMessages.length === 0 && !busy && (
                      <p className="oc-empty">Сообщений пока нет — напишите первый запрос.</p>
                    )}
                    {visibleMessages.map((message, index) => {
                      if (message.role === 'idle') {
                        const text =
                          message.outcome === 'interrupted'
                            ? 'Ответ прерван'
                            : message.error
                              ? `Ошибка ответа: ${message.error}`
                              : 'Ответ завершился с ошибкой'
                        return (
                          <p key={message.id} className="oc-chat-status">
                            {text}
                          </p>
                        )
                      }
                      if (message.role === 'user') {
                        return (
                          <article key={message.id} className="oc-msg oc-msg--user">
                            <span className="oc-msg__role">
                              {displayName(username)}
                              {message.created ? `, ${formatClock(message.created)}` : ''}
                            </span>
                            {message.text && <div className="oc-msg__body">{message.text}</div>}
                            {message.attachments && message.attachments.length > 0 && (
                              <div className="oc-msg__foot">
                                {message.attachments.map((attachment, attachmentIndex) => (
                                  <span
                                    key={`${attachment.name}-${attachmentIndex}`}
                                    className="oc-attach"
                                  >
                                    <PaperclipIcon />
                                    {attachment.name}, {formatBytes(attachment.size)}
                                  </span>
                                ))}
                              </div>
                            )}
                          </article>
                        )
                      }
                      const streaming = busy && index === visibleMessages.length - 1
                      return (
                        <article key={message.id} className="oc-msg oc-msg--assistant">
                          <span className="oc-msg__role">
                            Ассистент{message.agent ? ` ${message.agent}` : ''}
                            {message.created ? `, ${formatClock(message.created)}` : ''}
                          </span>
                          <div className="oc-msg__body">{message.text || '…'}</div>
                          {message.tools && message.tools.length > 0 && (
                            <div className="oc-msg__foot">
                              <span>Инструменты: {message.tools.join(', ')}</span>
                            </div>
                          )}
                          {streaming && (
                            <div className="oc-msg__foot">
                              <span className="oc-badge oc-badge--accent">Ответ идёт</span>
                              <span>потоковое обновление сообщения</span>
                            </div>
                          )}
                        </article>
                      )
                    })}
                    {awaitingAssistant && (
                      <article className="oc-msg oc-msg--assistant">
                        <span className="oc-msg__role">Ассистент</span>
                        <div className="oc-msg__body">…</div>
                        <div className="oc-msg__foot">
                          <span className="oc-badge oc-badge--accent">Ответ идёт</span>
                          <span>потоковое обновление сообщения</span>
                        </div>
                      </article>
                    )}
                  </div>

                  {permissions.map((permission) => (
                    <div
                      key={permission.id}
                      className="oc-perm"
                      role="group"
                      aria-labelledby={`oc-perm-${permission.id}`}
                    >
                      <p className="oc-perm__title" id={`oc-perm-${permission.id}`}>
                        Запрос разрешения: инструмент {permission.action || 'неизвестный'}
                      </p>
                      <p className="oc-perm__text">
                        Ассистент просит подтвердить действие:{' '}
                        {permission.resources.length === 0
                          ? 'без дополнительных параметров'
                          : permission.resources.map((resource, resourceIndex) => (
                              <span key={`${permission.id}-${resourceIndex}`}>
                                {resourceIndex > 0 ? ', ' : ''}
                                <code>{resource}</code>
                              </span>
                            ))}
                      </p>
                      {permission.message && (
                        <p className="oc-perm__text">{permission.message}</p>
                      )}
                      <div className="oc-perm__actions">
                        <button
                          className="oc-btn oc-btn--primary"
                          type="button"
                          onClick={() => void handleReplyPermission(permission, 'allow')}
                          disabled={replyingPermission === permission.id}
                        >
                          Разрешить
                        </button>
                        <button
                          className="oc-btn"
                          type="button"
                          onClick={() => void handleReplyPermission(permission, 'reject')}
                          disabled={replyingPermission === permission.id}
                        >
                          Отклонить
                        </button>
                      </div>
                    </div>
                  ))}

                  <form className="oc-composer" onSubmit={handleSend}>
                    <label className="oc-sr-only" htmlFor="oc-input">
                      Сообщение в сессию
                    </label>
                    <textarea
                      id="oc-input"
                      placeholder="Написать в сессию"
                      value={input}
                      onChange={(event) => setInput(event.target.value)}
                      disabled={sending}
                    />
                    {(attachments.length > 0 || readingFiles.length > 0) && (
                      <ul className="oc-attach-list" aria-label="Прикреплённые файлы">
                        {attachments.map((attachment) => (
                          <li key={attachment.localId} className="oc-attach">
                            <PaperclipIcon />
                            <span>
                              {attachment.name}, {formatBytes(attachment.size)}
                            </span>
                            <button
                              className="oc-attach__remove"
                              type="button"
                              aria-label={`Убрать ${attachment.name}`}
                              onClick={() => handleRemoveAttachment(attachment.localId)}
                              disabled={sending}
                            >
                              ×
                            </button>
                          </li>
                        ))}
                        {readingFiles.map((item) => (
                          <li key={item.id} className="oc-attach oc-attach--reading">
                            <PaperclipIcon />
                            <span role="status">{item.name}, читаем…</span>
                          </li>
                        ))}
                      </ul>
                    )}
                    <div className="oc-composer__bar">
                      <div className="oc-composer__tools">
                        <input
                          ref={fileInputRef}
                          id="oc-file-input"
                          className="oc-sr-only"
                          type="file"
                          multiple
                          accept={ATTACHMENT_MIME_TYPES.join(',')}
                          aria-label="Выбрать файлы для вложения"
                          tabIndex={-1}
                          onChange={(event) => void handleFileSelect(event)}
                          disabled={sending}
                        />
                        <button
                          className="oc-btn oc-btn--ghost"
                          type="button"
                          onClick={() => fileInputRef.current?.click()}
                          disabled={sending}
                        >
                          <PaperclipIcon />
                          Прикрепить файл
                        </button>
                        <label className="oc-field oc-field--inline" htmlFor="oc-agent-select">
                          <span className="oc-sr-only">Агент</span>
                          <select
                            id="oc-agent-select"
                            value={currentAgentValue}
                            title={agents.find((agent) => agent.id === currentAgentValue)?.name ?? 'Агент по умолчанию'}
                            onChange={(event) => void handleAgentChange(event.target.value)}
                            disabled={sending}
                          >
                            {!currentAgentValue && (
                              <option value="">Агент по умолчанию</option>
                            )}
                            {currentAgentValue && !currentAgentInList && (
                              <option value={currentAgentValue}>{currentAgentValue}</option>
                            )}
                            {agents.map((agent) => (
                              <option key={agent.id} value={agent.id}>
                                {agent.name}
                              </option>
                            ))}
                          </select>
                        </label>
                        <label className="oc-field oc-field--inline" htmlFor="oc-model-select">
                          <span className="oc-sr-only">Модель</span>
                          <select
                            id="oc-model-select"
                            value={currentModelValue}
                            title={models.find((model) => modelOptionValue(model.provider_id, model.id) === currentModelValue)?.name ?? 'Модель по умолчанию'}
                            onChange={(event) => void handleModelChange(event.target.value)}
                            disabled={sending}
                          >
                            {!currentSession.model && (
                              <option value="">Модель по умолчанию</option>
                            )}
                            {currentSession.model && !currentModelInList && (
                              <option value={currentModelValue}>{currentSession.model.id}</option>
                            )}
                            {models.map((model) => (
                              <option
                                key={`${model.provider_id}:${model.id}`}
                                value={modelOptionValue(model.provider_id, model.id)}
                              >
                                {model.name}
                              </option>
                            ))}
                          </select>
                        </label>
                      </div>
                      <button
                        className="oc-btn oc-btn--primary"
                        type="submit"
                        disabled={
                          sending ||
                          readingFiles.length > 0 ||
                          (!input.trim() && attachments.length === 0)
                        }
                      >
                        {sending
                          ? 'Отправляем…'
                          : readingFiles.length > 0
                            ? 'Читаем файл…'
                            : 'Отправить'}
                      </button>
                    </div>
                  </form>
                  <p className="oc-field__hint">
                    Ответ приходит потоком по SSE; при обрыве соединения история и поток восстанавливаются
                    автоматически.
                  </p>
                </>
              )}
            </section>
          </div>
        )}
      </main>
    </div>
  )
}
