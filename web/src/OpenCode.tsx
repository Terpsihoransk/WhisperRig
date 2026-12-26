import { useCallback, useEffect, useRef, useState } from 'react'
import type { FormEvent } from 'react'
import { ApiError } from './api'
import {
  OPENCODE_EVENT_TYPES,
  createOpenCodeSession,
  fetchOpenCodeAgents,
  fetchOpenCodeMessages,
  fetchOpenCodeModels,
  fetchOpenCodeProjects,
  fetchOpenCodeSessions,
  interruptOpenCode,
  sendOpenCodePrompt,
  subscribeOpenCodeSession,
  unsubscribeOpenCodeSession,
  updateOpenCodeSession,
} from './opencode'
import type {
  OcAgent,
  OcEvent,
  OcMessage,
  OcModel,
  OcModelRef,
  OcProject,
  OcSession,
} from './opencode'
import './opencode.css'

type ConnectionState = 'connecting' | 'live' | 'reconnecting'

function displayName(username: string): string {
  if (username === 'alice') return 'Алиса'
  if (username === 'bob') return 'Борис'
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

export function OpenCodePage({ onUnauthorized }: { onUnauthorized: () => void }) {
  const [username, setUsername] = useState('')
  const [port, setPort] = useState<number | null>(null)
  const [projects, setProjects] = useState<OcProject[]>([])
  const [projectId, setProjectId] = useState('')
  const [sessions, setSessions] = useState<OcSession[]>([])
  const [sessionId, setSessionId] = useState('')
  const [messages, setMessages] = useState<OcMessage[]>([])
  const [agents, setAgents] = useState<OcAgent[]>([])
  const [models, setModels] = useState<OcModel[]>([])
  const [createAgent, setCreateAgent] = useState('')
  const [createModel, setCreateModel] = useState('')
  const [input, setInput] = useState('')
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [actionError, setActionError] = useState('')
  const [streamError, setStreamError] = useState('')
  const [creating, setCreating] = useState(false)
  const [sending, setSending] = useState(false)
  const [interrupting, setInterrupting] = useState(false)
  const [subscribing, setSubscribing] = useState(false)
  const [connection, setConnection] = useState<ConnectionState>('connecting')

  const projectIdRef = useRef('')
  const sessionIdRef = useRef('')
  const agentRef = useRef<string | null>(null)
  const messagesRequestRef = useRef(0)
  const reconnectRef = useRef(false)
  const onEventRef = useRef<(event: OcEvent) => void>(() => {})
  const refreshAfterReconnectRef = useRef<() => void>(() => {})

  const currentSession = sessions.find((session) => session.id === sessionId) ?? null
  const currentProject = projects.find((project) => project.id === projectId) ?? null
  const busy = currentSession?.busy ?? false
  const currentSessionAgent = currentSession?.agent ?? null
  const currentSubscribed = currentSession?.subscribed ?? false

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

  const refreshAfterReconnect = useCallback(async () => {
    await refreshSessionsQuiet()
    const id = sessionIdRef.current
    if (id) await reconcileMessages(id)
  }, [reconcileMessages, refreshSessionsQuiet])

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
          void reconcileMessages(eventSession).then(() => refreshSessionsQuiet())
        }
        return
      }
      if (event.type === 'session.deleted') {
        if (eventSession && eventSession === sessionIdRef.current) {
          sessionIdRef.current = ''
          setSessionId('')
          setMessages([])
        }
        void refreshSessionsQuiet()
        return
      }
      if (event.type === 'session.created' || event.type === 'session.renamed') {
        void refreshSessionsQuiet()
      }
    },
    [reconcileMessages, refreshSessionsQuiet],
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
        const first = projectsData.projects[0]?.id ?? ''
        projectIdRef.current = first
        setProjectId(first)
        if (first) await loadProjectSessions(first, true)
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
  }, [onUnauthorized, loadProjectSessions])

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
    setActionError('')
    void loadProjectSessions(value, true)
  }

  function handleSelectSession(session: OcSession) {
    if (session.id === sessionIdRef.current) return
    messagesRequestRef.current += 1
    setActionError('')
    setMessages([])
    sessionIdRef.current = session.id
    setSessionId(session.id)
  }

  async function handleCreateSession() {
    if (!projectId || creating) return
    setCreating(true)
    setActionError('')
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
    } catch (err) {
      if (isUnauthorized(err)) {
        onUnauthorized()
      } else {
        setActionError(err instanceof Error ? err.message : 'Не удалось создать сессию')
      }
    } finally {
      setCreating(false)
    }
  }

  async function handleSend(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const text = input.trim()
    if (!sessionId || !text || sending) return
    setSending(true)
    setActionError('')
    const targetSession = sessionId
    try {
      await sendOpenCodePrompt(targetSession, text)
      setInput('')
      setMessages((prev) => [
        ...prev,
        { id: `local-${Date.now()}`, role: 'user', text, created: Date.now() },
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
              Экземпляр {username || 'пользователя'} слушает 127.0.0.1:{port ?? '—'}. Каждый пользователь
              видит только свои проекты и сессии.
            </p>
          </div>
          <div className="oc-page-head__metric">
            <p className="oc-head-metric" aria-label={`Порт экземпляра ${username}`}>
              {port ?? '—'}
            </p>
            <p className="oc-head-metric__cap">порт экземпляра {username || 'пользователя'}</p>
          </div>
        </header>

        {error && (
          <p className="oc-alert" role="alert">
            {error}
          </p>
        )}

        {loading ? (
          <p className="oc-empty">Загрузка проектов и сессий…</p>
        ) : (
          <div className="oc-layout">
            <aside className="oc-stack" aria-label="Проекты и сессии">
              <section className="oc-panel" aria-labelledby="oc-proj-title">
                <div className="oc-panel__head">
                  <h2 className="oc-panel__title" id="oc-proj-title">
                    Проект
                  </h2>
                  <span className="oc-panel__meta">экземпляр {username || '—'}</span>
                </div>
                <label className="oc-field" htmlFor="oc-project-select">
                  <span className="oc-field__label">Проект экземпляра</span>
                  <select
                    id="oc-project-select"
                    value={projectId}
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
                <label className="oc-field" htmlFor="oc-create-agent">
                  <span className="oc-field__label">Агент новой сессии</span>
                  <select
                    id="oc-create-agent"
                    value={createAgent}
                    onChange={(event) => setCreateAgent(event.target.value)}
                    disabled={creating}
                  >
                    <option value="">Агент по умолчанию экземпляра</option>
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
                    onChange={(event) => setCreateModel(event.target.value)}
                    disabled={creating}
                  >
                    <option value="">Модель по умолчанию экземпляра</option>
                    {models.map((model) => (
                      <option key={`${model.provider_id}:${model.id}`} value={modelOptionValue(model.provider_id, model.id)}>
                        {model.name}
                      </option>
                    ))}
                  </select>
                </label>
                <button
                  className="oc-btn oc-btn--primary oc-btn--block"
                  type="button"
                  onClick={() => void handleCreateSession()}
                  disabled={!projectId || creating}
                >
                  {creating ? 'Создаём…' : 'Новая сессия'}
                </button>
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

            <section className="oc-panel oc-stack" id="chat" aria-labelledby="oc-chat-title">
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
                    <p className="oc-alert" role="alert">
                      {actionError}
                    </p>
                  )}
                  {streamError && (
                    <p className="oc-alert" role="alert">
                      {streamError}
                    </p>
                  )}

                  <div className="oc-chat" role="log" aria-label="Переписка в сессии">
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
                            <div className="oc-msg__body">{message.text}</div>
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
                    <div className="oc-composer__bar">
                      <div className="oc-composer__tools">
                        <label className="oc-field oc-field--inline" htmlFor="oc-agent-select">
                          <span className="oc-sr-only">Агент</span>
                          <select
                            id="oc-agent-select"
                            value={currentAgentValue}
                            onChange={(event) => void handleAgentChange(event.target.value)}
                            disabled={sending}
                          >
                            {!currentAgentValue && (
                              <option value="">Агент по умолчанию экземпляра</option>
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
                            onChange={(event) => void handleModelChange(event.target.value)}
                            disabled={sending}
                          >
                            {!currentSession.model && (
                              <option value="">Модель по умолчанию экземпляра</option>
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
                        disabled={sending || !input.trim()}
                      >
                        {sending ? 'Отправляем…' : 'Отправить'}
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
