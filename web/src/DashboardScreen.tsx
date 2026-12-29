import { useCallback, useEffect, useRef, useState } from 'react'
import { apiFetch } from './api'
import {
  DISPATCHER_SLOTS,
  ORBIT_ROLES,
  buildRoleViews,
  dashboardAttention,
  entitySummaries,
  formatElapsedCompact,
  formatMsTime,
  formatOutcome,
  formatSnapshotTime,
  formatTime,
  jobText,
  jobTimeValue,
  isProblemNotification,
  localizeOutcomeWords,
  mergeNotifications,
  plural,
  problemNotifications,
  roleContext,
  sectionStatusText,
  serviceStateText,
  shiftState,
} from './dashboard'
import type {
  DashboardData,
  DashboardExtras,
  DispatcherJob,
  EntitySummary,
  NotificationItem,
  RoleView,
  StatusTone,
} from './dashboard'
import type { PageId } from './nav'
import type { OcProject, OcSession } from './opencode'
import type { Confirmation, ActionResult, ServerCatalog } from './server'
import { ConfirmDialog, ErrorState, LoadingState } from './ui'
import type { YtBoard, YtIssue } from './youtrack'

type ExtrasState = {
  sessions: OcSession[] | null
  sessionsError: string
  projects: OcProject[] | null
  boards: YtBoard[] | null
  myIssues: YtIssue[] | null
  youtrackError: string
  notifications: NotificationItem[] | null
  notificationsError: string
  catalog: ServerCatalog | null
  catalogError: string
}

const INITIAL_EXTRAS: ExtrasState = {
  sessions: null,
  sessionsError: '',
  projects: null,
  boards: null,
  myIssues: null,
  youtrackError: '',
  notifications: null,
  notificationsError: '',
  catalog: null,
  catalogError: '',
}

function errorMessage(err: unknown, fallback: string): string {
  return err instanceof Error && err.message ? err.message : fallback
}

function useDashboardExtras(): ExtrasState {
  const [extras, setExtras] = useState<ExtrasState>(INITIAL_EXTRAS)
  const alive = useRef(true)
  const requestSeq = useRef(0)

  const load = useCallback(async () => {
    const seq = ++requestSeq.current
    const results = await Promise.allSettled([
      apiFetch<{ sessions: OcSession[] }>('/api/v1/opencode/sessions'),
      apiFetch<{ projects: OcProject[] }>('/api/v1/opencode/projects'),
      apiFetch<{ boards: YtBoard[] }>('/api/v1/youtrack/boards'),
      apiFetch<{ issues: YtIssue[] }>('/api/v1/youtrack/my'),
      apiFetch<{ items: NotificationItem[] }>('/api/v1/notifications?limit=20'),
      apiFetch<ServerCatalog>('/api/v1/server/actions'),
    ])
    if (!alive.current || seq !== requestSeq.current) {
      return
    }
    const [sessionsResult, projectsResult, boardsResult, myResult, notificationsResult, catalogResult] =
      results

    setExtras((current) => {
      const next: ExtrasState = { ...current }
      if (sessionsResult.status === 'fulfilled') {
        next.sessions = sessionsResult.value.sessions
        next.sessionsError = ''
      } else {
        next.sessions = null
        next.sessionsError = errorMessage(sessionsResult.reason, 'Не удалось загрузить сессии OpenCode')
      }
      if (projectsResult.status === 'fulfilled') {
        next.projects = projectsResult.value.projects
      } else {
        next.projects = null
      }
      if (boardsResult.status === 'fulfilled' && myResult.status === 'fulfilled') {
        next.boards = boardsResult.value.boards
        next.myIssues = myResult.value.issues
        next.youtrackError = ''
      } else {
        next.boards = null
        next.myIssues = null
        const reason =
          boardsResult.status === 'rejected'
            ? boardsResult.reason
            : myResult.status === 'rejected'
              ? myResult.reason
              : null
        next.youtrackError = errorMessage(reason, 'Не удалось загрузить данные YouTrack')
      }
      if (notificationsResult.status === 'fulfilled') {
        next.notifications = notificationsResult.value.items
        next.notificationsError = ''
      } else {
        next.notifications = null
        next.notificationsError = errorMessage(
          notificationsResult.reason,
          'Не удалось загрузить уведомления',
        )
      }
      if (catalogResult.status === 'fulfilled') {
        next.catalog = catalogResult.value
        next.catalogError = ''
      } else {
        next.catalog = null
        next.catalogError = errorMessage(catalogResult.reason, 'Не удалось загрузить действия сервера')
      }
      return next
    })
  }, [])

  useEffect(() => {
    alive.current = true
    // Начальная загрузка дополнительных источников дашборда и обновление раз в 15 секунд.
    void load()
    const timer = window.setInterval(() => {
      void load()
    }, 15000)
    return () => {
      alive.current = false
      window.clearInterval(timer)
    }
  }, [load])

  return extras
}

function slotIndexFor(data: DashboardData, role: string): number {
  const index = data.sections.dispatcher.active_jobs.findIndex(
    (job) => jobText(job, 'role') === role,
  )
  return index >= 0 ? index + 1 : 1
}

function OrbitPanel({
  data,
  onPageChange,
}: {
  data: DashboardData
  onPageChange: (page: PageId) => void
}) {
  const views = buildRoleViews(data)
  const [selectedRole, setSelectedRole] = useState<string | null>(null)
  const selected =
    views.find((view) => view.role === selectedRole) ??
    views.find((view) => view.state === 'active') ??
    views.find((view) => view.state !== 'idle') ??
    views[0]
  const activeViews = views.filter((view) => view.state === 'active')
  const activeSummary = activeViews.length
    ? activeViews
        .map((view) => {
          const issue = jobText(view.job, 'issue')
          return `${view.role}${issue ? ` на задаче ${issue}` : ''}`
        })
        .join(', ')
    : 'активных ролей нет'
  const orbitLabel = `Орбитальная схема ролей диспетчера: в центре диспетчер; ${activeSummary}; занято ${activeViews.length} из ${DISPATCHER_SLOTS} слотов`
  const snapshotTime = formatSnapshotTime(data.generated_at)

  return (
    <section className="orbit-panel" aria-labelledby="orbit-title">
      <div className="section-head">
        <h2 id="orbit-title">Агенты на орбитах</h2>
        <p>Кто из ролей активен и над какой задачей; нажмите на роль, чтобы открыть описание</p>
      </div>
      <div className="orbit-layout">
        <div className="orbit-stage">
          <svg
            className="orbit-art diagram"
            viewBox="0 0 1100 560"
            role="img"
            aria-label={orbitLabel}
          >
            <title>Орбита ролей и активных агентов</title>
            <desc>
              Лаймовая точка показывает активный запуск, зелёная — успешный последний запуск в
              срезе, жёлтая — предупреждение (блокировка или неопределённый итог), коралл —
              ошибку, серая — роль без запусков. Занято слотов: {activeViews.length} из{' '}
              {DISPATCHER_SLOTS}.
            </desc>
            <defs>
              <radialGradient id="orbCore" cx="36%" cy="32%" r="74%">
                <stop offset="0" stopColor="var(--ink)" />
                <stop offset="0.34" stopColor="var(--accent)" />
                <stop offset="0.78" stopColor="var(--cyan)" />
                <stop offset="1" stopColor="var(--cyan-soft)" />
              </radialGradient>
              <radialGradient id="hubHalo" cx="50%" cy="50%" r="50%">
                <stop offset="0" stopColor="var(--accent)" stopOpacity="0.22" />
                <stop offset="1" stopColor="var(--accent)" stopOpacity="0" />
              </radialGradient>
              <radialGradient id="cyanHalo" cx="50%" cy="50%" r="50%">
                <stop offset="0" stopColor="var(--cyan)" stopOpacity="0.16" />
                <stop offset="1" stopColor="var(--cyan)" stopOpacity="0" />
              </radialGradient>
              <filter id="orbBlur" x="-60%" y="-60%" width="220%" height="220%">
                <feGaussianBlur stdDeviation="16" />
              </filter>
            </defs>
            <ellipse cx="360" cy="340" rx="430" ry="270" fill="url(#hubHalo)" />
            <ellipse cx="880" cy="200" rx="300" ry="200" fill="url(#cyanHalo)" />
            <g>
              <circle className="star" cx="92" cy="120" r="1.2" opacity="0.35" />
              <circle className="star" cx="168" cy="420" r="1" opacity="0.3" />
              <circle className="star" cx="224" cy="96" r="0.9" opacity="0.32" />
              <circle className="star" cx="318" cy="470" r="1.1" opacity="0.3" />
              <circle className="star" cx="404" cy="70" r="0.9" opacity="0.3" />
              <circle className="star" cx="488" cy="520" r="1.2" opacity="0.35" />
              <circle className="star" cx="612" cy="120" r="0.8" opacity="0.3" />
              <circle className="star" cx="704" cy="46" r="1" opacity="0.35" />
              <circle className="star" cx="752" cy="500" r="1" opacity="0.3" />
              <circle className="star" cx="820" cy="86" r="1.1" opacity="0.35" />
              <circle className="star" cx="934" cy="150" r="1" opacity="0.3" />
              <circle className="star" cx="1014" cy="420" r="1.2" opacity="0.32" />
              <circle className="star" cx="968" cy="488" r="0.9" opacity="0.28" />
              <circle className="star" cx="880" cy="320" r="0.8" opacity="0.28" />
              <circle className="star" cx="124" cy="240" r="0.9" opacity="0.3" />
              <circle className="star" cx="250" cy="270" r="0.8" opacity="0.25" />
              <circle className="star" cx="654" cy="330" r="0.8" opacity="0.25" />
              <circle className="star" cx="760" cy="210" r="0.9" opacity="0.28" />
              <circle className="star" cx="330" cy="390" r="0.8" opacity="0.25" />
              <circle className="star" cx="470" cy="390" r="0.8" opacity="0.25" />
            </g>
            <g className="orbit-rings">
              <ellipse
                className="orbit-ring"
                cx="550"
                cy="280"
                rx="470"
                ry="200"
                transform="rotate(-10 550 280)"
              />
              <ellipse
                className="orbit-ring"
                cx="550"
                cy="280"
                rx="360"
                ry="150"
                transform="rotate(14 550 280)"
              />
              <ellipse
                className="orbit-ring orbit-ring--dash"
                cx="550"
                cy="280"
                rx="230"
                ry="92"
                transform="rotate(-22 550 280)"
              />
              <ellipse
                className="orbit-ring orbit-ring--dash"
                cx="550"
                cy="280"
                rx="150"
                ry="60"
                transform="rotate(22 550 280)"
              />
            </g>
            <path className="beam beam--active" d="M550 280 C 535 205 538 135 550 82" />
            <path className="beam beam--cyan" d="M550 280 C 650 305 760 362 862 398" />
            <path className="beam" d="M550 280 C 480 320 430 400 448 464" />
            <circle cx="550" cy="280" r="102" fill="var(--accent)" opacity="0.3" filter="url(#orbBlur)" />
            <circle cx="550" cy="280" r="84" fill="url(#orbCore)" />
            <ellipse
              className="orbit-ring orbit-ring--near"
              cx="550"
              cy="280"
              rx="148"
              ry="58"
              transform="rotate(24 550 280)"
            />
          </svg>
          <div className="orbit-nodes" role="group" aria-label="Роли агентов">
            {views.map((view) => {
              const known = ORBIT_ROLES.some((item) => item.role === view.role)
              const issue = jobText(view.job, 'issue')
              const project = jobText(view.job, 'project')
              const task = [issue, project].filter(Boolean).join(', ')
              return (
                <button
                  key={view.role}
                  type="button"
                  className={`role-node ${known ? `rn-${view.role}` : 'rn-other'} role-node--${view.state}`}
                  aria-pressed={selected?.role === view.role}
                  aria-label={`${view.role}: ${view.statusLabel}${task ? `, ${task}` : ''}`}
                  onClick={() => setSelectedRole(view.role)}
                >
                  <span className="role-dot" aria-hidden="true" />
                  <span className="role-label">{view.role}</span>
                  {view.state === 'active' && task && (
                    <span className="role-node__task">{task}</span>
                  )}
                </button>
              )
            })}
          </div>
        </div>

        {selected && (
          <aside className="orbit-detail" aria-live="polite" aria-label="Описание выбранной роли">
            <div className="between">
              <div>
                <p className="orbit-detail__role">{selected.role}</p>
                <p className="panel__meta">Описание роли и её запуск</p>
              </div>
              <span className={`badge badge--${selected.statusTone}`}>{selected.statusLabel}</span>
            </div>
            <p className="orbit-detail__text">{roleContext(selected)}</p>
            <RoleDetailFields data={data} view={selected} />
            <button
              type="button"
              className="btn"
              onClick={() => onPageChange('dispatcher')}
            >
              Открыть в Диспетчере
            </button>
          </aside>
        )}
      </div>
      <p className="field__hint">
        Данные: снимок диспетчера и status.json на {snapshotTime} UTC+7. Лаймовая точка означает
        активный запуск, зелёная — успешный последний запуск в срезе, жёлтая — предупреждение
        вроде блокировки или неполного запуска, коралл — ошибку, серая —
        роль без запусков сегодня. Время сервера UTC+7.
      </p>
    </section>
  )
}

function RoleDetailFields({ data, view }: { data: DashboardData; view: RoleView }) {
  const job = view.job
  const lastJob = view.lastJob
  if (!job && !lastJob) {
    return null
  }
  const source = job ?? lastJob
  const isActive = Boolean(job)
  const started = jobTimeValue(job, 'started_at')
  const finished = jobTimeValue(lastJob, 'finished_at')
  const elapsed = isActive
    ? jobTimeValue(job, 'elapsed_seconds')
    : jobTimeValue(lastJob, 'elapsed_seconds')
  const logName = jobText(source, 'log_name')
  const logSize = jobText(source, 'log_size_kb')
  const timeValue = isActive
    ? started
      ? `с ${formatMsTime(started)}${elapsed !== null ? `, идёт ${formatElapsedCompact(elapsed)}` : ''}`
      : '—'
    : finished
      ? `финиш ${formatMsTime(finished)}${elapsed !== null ? `, длительность ${formatElapsedCompact(elapsed)}` : ''}`
      : elapsed !== null
        ? `длительность ${formatElapsedCompact(elapsed)}`
        : '—'
  const slotIndex = isActive && job ? slotIndexFor(data, view.role) : null
  const statsParts: string[] = []
  if (slotIndex !== null) {
    statsParts.push(`слот ${slotIndex} из ${DISPATCHER_SLOTS}`)
  }
  if (logName) {
    statsParts.push(`лог ${logName}${logSize ? ` (${logSize} КБ)` : ''}`)
  } else {
    statsParts.push('лог не указан')
  }
  const outcomeValue = isActive
    ? 'В работе'
    : formatOutcome(jobText(lastJob, 'outcome'))

  return (
    <dl className="orbit-fields">
      <div className="orbit-field">
        <dt>Проект</dt>
        <dd>{jobText(source, 'project') ?? '—'}</dd>
      </div>
      <div className="orbit-field">
        <dt>Задача</dt>
        <dd>{jobText(source, 'issue') ?? '—'}</dd>
      </div>
      <div className="orbit-field">
        <dt>Агент</dt>
        <dd>{jobText(source, 'agent') ?? '—'}</dd>
      </div>
      <div className="orbit-field">
        <dt>Пользователь</dt>
        <dd>{jobText(source, 'user') ?? '—'}</dd>
      </div>
      <div className="orbit-field">
        <dt>Время</dt>
        <dd>{timeValue}</dd>
      </div>
      <div className="orbit-field">
        <dt>Итог</dt>
        <dd>{outcomeValue}</dd>
      </div>
      <div className="orbit-field">
        <dt>Статистика</dt>
        <dd>{statsParts.join('; ')}</dd>
      </div>
    </dl>
  )
}

function EntityStrip({
  entities,
  onPageChange,
}: {
  entities: EntitySummary[]
  onPageChange: (page: PageId) => void
}) {
  function handleClick(entity: EntitySummary) {
    if (entity.key === 'problems') {
      const target = document.getElementById('attention-title')
      target?.scrollIntoView({ block: 'start' })
      return
    }
    onPageChange(entity.key)
  }

  return (
    <section className="entity-strip" aria-label="Инфраструктура и очереди">
      {entities.map((entity) => {
        const meta =
          entity.error && !entity.meta.includes(entity.error)
            ? `${entity.meta} · ошибка: ${entity.error}`
            : entity.meta
        return (
          <button
            key={entity.key}
            type="button"
            className="entity-link"
            onClick={() => handleClick(entity)}
            aria-label={`${entity.name}: ${sectionStatusText(entity.status)}, ${entity.value}. ${meta}`}
          >
            <span className={`lamp lamp--${entity.tone}`} aria-hidden="true" />
            <span className="entity-link__body">
              <span className="entity-link__name">{entity.name}</span>
              <span className="entity-link__value">{entity.value}</span>
              <span className="entity-link__meta">{meta}</span>
            </span>
            <span className={`badge badge--${entity.tone}`}>{sectionStatusText(entity.status)}</span>
          </button>
        )
      })}
    </section>
  )
}

function JobProjectLink({
  project,
  onOpenProject,
}: {
  project: string | null
  onOpenProject?: (project: string) => void
}) {
  if (!project) {
    return null
  }
  if (!onOpenProject) {
    return <span>{project}</span>
  }
  return (
    <button type="button" className="link-button" onClick={() => onOpenProject(project)}>
      {project}
    </button>
  )
}

function jobProject(job: DispatcherJob, fallback?: string | null): string | null {
  const value = jobText(job, 'project') ?? fallback?.trim()
  return value ? value : null
}

function RunRow({
  job,
  onOpenProject,
}: {
  job: DispatcherJob
  onOpenProject?: (project: string) => void
}) {
  const issue = jobText(job, 'issue') ?? '—'
  const role = jobText(job, 'role') ?? '—'
  const started = jobTimeValue(job, 'started_at')
  return (
    <li className="run-row">
      <span className="run-row__main">
        <span className="run-row__id">{issue}</span>
        <span className="run-row__role">{role}</span>
        <JobProjectLink project={jobProject(job)} onOpenProject={onOpenProject} />
        <span className={`badge badge--accent`}>в работе</span>
      </span>
      <span className="run-row__time">{started ? formatMsTime(started).slice(0, 5) : '—'}</span>
    </li>
  )
}

function serviceBadge(item: DashboardData['services']['items'][number]): {
  tone: StatusTone
  label: string
} {
  if (item.error) {
    return { tone: 'error', label: serviceStateText(item.state) }
  }
  if (item.active === true) {
    return { tone: 'ok', label: serviceStateText(item.state) }
  }
  if (item.active === false) {
    if (item.state === 'deactivating' && item.remaining_processes) {
      return { tone: 'warn', label: 'Остановлен' }
    }
    return { tone: 'error', label: serviceStateText(item.state) }
  }
  return { tone: 'off', label: serviceStateText(item.state) }
}

export function DashboardScreen({
  dashboard,
  dashboardLoading,
  dashboardError,
  wsState,
  liveNotifications,
  busy,
  onPageChange,
  onOpenProject,
  onRetry,
}: {
  dashboard: DashboardData | null
  dashboardLoading: boolean
  dashboardError: string
  wsState: 'connecting' | 'connected' | 'disconnected'
  liveNotifications: NotificationItem[]
  busy: boolean
  onPageChange: (page: PageId) => void
  onOpenProject?: (project: string) => void
  onRetry: () => void
}) {
  const extras = useDashboardExtras()
  const [startDialog, setStartDialog] = useState<{ unit: string; label: string } | null>(null)
  const [pendingConfirm, setPendingConfirm] = useState<Confirmation | null>(null)
  const [actionBusy, setActionBusy] = useState(false)
  const [actionError, setActionError] = useState('')
  const [actionMessage, setActionMessage] = useState<{ tone: 'ok' | 'error'; text: string } | null>(
    null,
  )

  if (dashboardLoading && !dashboard) {
    return (
      <>
        <header className="page-head">
          <div className="page-head__text">
            <h1>Загрузка смены</h1>
            <p className="page-lede">
              Получаем снимок сервера, служб, контейнеров и диспетчера. Значения появятся после
              ответа API.
            </p>
          </div>
        </header>
        <section className="panel">
          <LoadingState label="Загрузка снимка сервера и статусов служб…" />
        </section>
      </>
    )
  }

  if (!dashboard) {
    return (
      <section className="panel">
        <ErrorState
          title="Не удалось получить снимок"
          text={
            dashboardError ||
            'Сервер не ответил на запрос дашборда. Прежние значения не выдаются за свежие.'
          }
          actionLabel="Повторить"
          onAction={onRetry}
          busy={busy}
        />
      </section>
    )
  }

  const notificationsLoading =
    extras.notifications === null && liveNotifications.length === 0 && !extras.notificationsError
  const notificationItems =
    extras.notifications !== null || liveNotifications.length > 0
      ? mergeNotifications(extras.notifications ?? [], liveNotifications, 20)
      : null
  const visibleNotifications = problemNotifications(notificationItems ?? [], 3)
  const extrasSummary: DashboardExtras = {
    opencodeSessionsTotal: extras.sessions ? extras.sessions.length : null,
    opencodeSessionsBusy: extras.sessions ? extras.sessions.filter((session) => session.busy).length : null,
    opencodeSessionsError: extras.sessionsError || null,
    youtrackBoards: extras.boards ? extras.boards.length : null,
    youtrackMyIssues: extras.myIssues ? extras.myIssues.length : null,
    youtrackError: extras.youtrackError || null,
    notificationsCount: notificationItems
      ? notificationItems.filter(isProblemNotification).length
      : null,
    notificationsError: extras.notificationsError || null,
  }
  const shift = shiftState(dashboard, extrasSummary)
  const entities = entitySummaries(dashboard, extrasSummary)
  const dispatcher = dashboard.sections.dispatcher
  const activeJobs = dispatcher.active_jobs
  const lastJob = dispatcher.last_job
  const lastProject = lastJob ? jobProject(lastJob, dispatcher.last_project) : null
  const recentActions = [...dispatcher.recent_actions].reverse().slice(0, 6)
  const catalog = extras.catalog
  const canStart = (unit: string) =>
    Boolean(
      catalog?.units.some((item) => item.unit === unit) &&
        catalog?.service_actions.some((item) => item.action === 'service.start'),
    )
  const attention = dashboardAttention(dashboard, extrasSummary)
  const stoppedServices = attention.stoppedServices
  const problems = attention.problems
  const snapshotShort = formatSnapshotTime(dashboard.generated_at).slice(0, 5)
  const sessions = extras.sessions ?? []
  const busySessions = sessions.filter((session) => session.busy)
  const projectNames = new Map((extras.projects ?? []).map((project) => [project.id, project.name]))
  const activeServices = dashboard.services.items.filter((item) => item.active === true).length
  const totalServices = dashboard.services.items.length
  const activeInstances = dashboard.sections.opencode.instances.filter(
    (item) => item.active === true,
  ).length
  const totalInstances = dashboard.sections.opencode.instances.length
  const attentionCount = attention.count

  async function requestStartConfirmation() {
    if (!startDialog) {
      return
    }
    setActionBusy(true)
    setActionError('')
    setActionMessage(null)
    try {
      const data = await apiFetch<Confirmation>('/api/v1/server/actions/request', {
        method: 'POST',
        body: JSON.stringify({ action: 'service.start', unit: startDialog.unit }),
      })
      setPendingConfirm(data)
      setStartDialog(null)
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось запросить подтверждение'))
      setStartDialog(null)
    } finally {
      setActionBusy(false)
    }
  }

  async function confirmStart() {
    if (!pendingConfirm) {
      return
    }
    setActionBusy(true)
    setActionError('')
    try {
      const result = await apiFetch<ActionResult>('/api/v1/server/actions/confirm', {
        method: 'POST',
        body: JSON.stringify({ confirmation_id: pendingConfirm.confirmation_id }),
      })
      setActionMessage({
        tone: result.status === 'ok' ? 'ok' : 'error',
        text: result.message,
      })
      setPendingConfirm(null)
      onRetry()
    } catch (err) {
      setActionError(errorMessage(err, 'Не удалось выполнить действие'))
      setPendingConfirm(null)
    } finally {
      setActionBusy(false)
    }
  }

  return (
    <>
      {dashboardError && (
        <p className="banner banner--error" role="alert">
          <span className="banner__text">
            {dashboardError}. Показан последний снимок на{' '}
            {formatSnapshotTime(dashboard.generated_at)} UTC+7 — данные могли устареть.
          </span>
        </p>
      )}
      {actionError && (
        <p className="banner banner--error" role="alert">
          <span className="banner__text">{actionError}</span>
        </p>
      )}
      {actionMessage && (
        <p
          className={actionMessage.tone === 'ok' ? 'banner banner--ok' : 'banner banner--error'}
          role="status"
        >
          <span className="banner__text">{actionMessage.text}</span>
        </p>
      )}

      <header className="page-head">
        <div className="page-head__text">
          <h1>{shift.title}</h1>
          <p className="page-lede">{shift.lede}</p>
        </div>
        <div className="page-head__metric">
          <p
            className="head-metric"
            aria-label={`Занято слотов: ${shift.slotsUsed} из ${DISPATCHER_SLOTS}`}
          >
            {shift.slotsUsed}
            <small>/{DISPATCHER_SLOTS}</small>
          </p>
          <p className="head-metric__cap">{shift.slotsCaption}</p>
        </div>
      </header>

      <OrbitPanel data={dashboard} onPageChange={onPageChange} />

      <EntityStrip entities={entities} onPageChange={onPageChange} />

      <section className="strip" aria-label="Внимание, диспетчер и сводка">
        <div>
          <div className="col-head">
            <h2 id="attention-title">Требует внимания</h2>
            <span>
              {attentionCount > 0
                ? plural(attentionCount, 'пункт', 'пункта', 'пунктов')
                : snapshotShort}
            </span>
          </div>
          {attentionCount === 0 ? (
            <div className="state state--start state--compact">
              <p className="state__title">Проблем нет</p>
              <p className="state__text">
                Службы, контейнеры, проверки, бэкапы и лимит подписки без замечаний. Активных
                проблем нет.
              </p>
            </div>
          ) : (
            <>
              {problems.length > 0 && (
                <ul className="data-list">
                  {problems.map((problem, index) => (
                    <li className="data-row" key={`${problem.source}-${problem.severity}-${index}`}>
                      <span className="data-row__main">
                        <span
                          className={`badge badge--${
                            problem.severity === 'error' ? 'error' : 'warn'
                          }`}
                        >
                          {problem.severity === 'error' ? 'ошибка' : 'внимание'}
                        </span>
                        <span className="attention-text">
                          {localizeOutcomeWords(problem.text)}
                        </span>
                      </span>
                    </li>
                  ))}
                </ul>
              )}

              {stoppedServices.length > 0 && (
                <div>
                  <h3 className="strip-subhead">Остановленные службы</h3>
                  <ul className="data-list">
                    {stoppedServices.map((service) => {
                      const badge = serviceBadge(service)
                      const allowed = canStart(service.unit)
                      return (
                        <li className="data-row" key={service.unit}>
                          <span className="data-row__main">
                            <span className={`badge badge--${badge.tone}`}>{badge.label}</span>
                            <span>
                              <span className="entity-link__name">{service.label}</span>
                              <span className="data-row__meta">
                                {' '}
                                ·{' '}
                                {service.error ??
                                  `состояние: ${serviceStateText(service.state, service.remaining_processes)}`}
                              </span>
                            </span>
                          </span>
                          <span className="data-row__end">
                            {allowed ? (
                              <button
                                type="button"
                                className="btn"
                                disabled={actionBusy}
                                onClick={() =>
                                  setStartDialog({ unit: service.unit, label: service.label })
                                }
                              >
                                Запустить
                              </button>
                            ) : (
                              <span className="muted small">
                                {extras.catalog ? 'вне белого списка' : 'список действий недоступен'}
                              </span>
                            )}
                          </span>
                        </li>
                      )
                    })}
                  </ul>
                  {extras.catalogError && (
                    <p className="tile-error" role="alert">
                      Список действий недоступен: {extras.catalogError}
                    </p>
                  )}
                </div>
              )}
            </>
          )}
          <div
            className="dashboard-notifications"
            aria-live="polite"
            aria-busy={notificationsLoading}
          >
            <div className="strip-line-head">
              <h3 className="strip-subhead">Последние уведомления</h3>
              <span className="muted small">3 последних</span>
            </div>
            {wsState === 'disconnected' && (
              <p className="muted small" role="status">
                Поток обновлений прерван — список обновляется опросом.
              </p>
            )}
            {notificationsLoading ? (
              <p className="muted">Загрузка последних уведомлений…</p>
            ) : extras.notificationsError && notificationItems === null ? (
              <p className="tile-error" role="alert">
                Не удалось загрузить уведомления: {extras.notificationsError}
              </p>
            ) : notificationItems === null ? (
              <p className="tile-error" role="alert">
                Не удалось загрузить уведомления.
              </p>
            ) : visibleNotifications.length === 0 ? (
              <p className="muted">
                Проблем нет — уведомлений о сбоях и восстановлениях не было.
              </p>
            ) : (
              <ul className="data-list">
                {visibleNotifications.map((item) => {
                  const recovery = item.kind === 'recovery'
                  const tone = recovery
                    ? 'recovery'
                    : item.severity === 'critical'
                      ? 'critical'
                      : 'alert'
                  const badgeTone = recovery ? 'ok' : item.severity === 'critical' ? 'error' : 'warn'
                  const badgeLabel = recovery
                    ? 'восстановление'
                    : item.severity === 'critical'
                      ? 'ошибка'
                      : 'внимание'
                  return (
                    <li
                      className={`data-row notification-row notification-row--${tone}`}
                      key={item.id}
                    >
                      <span className="data-row__main">
                        <span className={`badge badge--${badgeTone}`}>{badgeLabel}</span>
                        <span className="attention-text">
                          {item.title}
                          {item.body ? ` — ${item.body}` : ''}
                        </span>
                      </span>
                      <span className="data-row__end data-row__meta">
                        {formatTime(item.created_at)}
                      </span>
                    </li>
                  )
                })}
              </ul>
            )}
          </div>
        </div>

        <div>
          <div className="col-head">
            <h2>Сейчас у диспетчера</h2>
            <span>
              {shift.slotsUsed} из {DISPATCHER_SLOTS} слотов
            </span>
          </div>
          {activeJobs.length === 0 ? (
            <div className="state state--start state--compact">
              <p className="state__title">Агентов нет</p>
              <p className="state__text">
                Свободно {shift.slotsFree} из {DISPATCHER_SLOTS} слотов. Последний опрос:{' '}
                {dispatcher.last_poll_at ? formatMsTime(dispatcher.last_poll_at) : '—'}.
              </p>
            </div>
          ) : (
            <ul className="data-list">
              {activeJobs.map((job, index) => (
                <RunRow
                  key={`${jobText(job, 'issue') ?? 'job'}-${index}`}
                  job={job}
                  onOpenProject={onOpenProject}
                />
              ))}
            </ul>
          )}
          {lastJob && (
            <p className="small muted">
              Последний запуск: {jobText(lastJob, 'issue') ?? '—'} ·{' '}
              {jobText(lastJob, 'role') ?? '—'} · {jobText(lastJob, 'agent') ?? '—'} ·{' '}
              {jobText(lastJob, 'user') ?? '—'}
              {lastProject && (
                <>
                  {' · '}
                  <JobProjectLink project={lastProject} onOpenProject={onOpenProject} />
                </>
              )}{' '}
              · {formatOutcome(jobText(lastJob, 'outcome'))}
              {jobTimeValue(lastJob, 'finished_at')
                ? ` · ${formatMsTime(jobTimeValue(lastJob, 'finished_at'))}`
                : ''}
            </p>
          )}
          <p className="small muted">
            Ошибок: {dispatcher.error_count} · сетевых сбоев:{' '}
            {dispatcher.network_error_count ?? 0} · неудачных опросов подряд:{' '}
            {dispatcher.consecutive_poll_failures ?? 0}
            {dispatcher.poll_interval_seconds !== null
              ? ` · интервал опроса: ${dispatcher.poll_interval_seconds} с`
              : ''}
          </p>
          <h3 className="strip-subhead">Хроника смены</h3>
          {recentActions.length === 0 ? (
            <p className="small muted">Событий смены нет.</p>
          ) : (
            <ul className="data-list">
              {recentActions.map((action, index) => (
                <li className="run-row" key={`${action.at ?? 'action'}-${index}`}>
                  <span className="run-row__main">
                    <span className="attention-text">
                      {localizeOutcomeWords(action.text ?? '—')}
                    </span>
                  </span>
                  <span className="run-row__time">
                    {action.at ? formatMsTime(action.at).slice(0, 5) : '—'}
                  </span>
                </li>
              ))}
            </ul>
          )}
        </div>

        <div>
          <div className="col-head">
            <h2>Сводка</h2>
            <span>срез {snapshotShort}</span>
          </div>
          <dl className="summary-list">
            <div className="summary-row">
              <dt>Службы</dt>
              <dd>
                {totalServices > 0 ? `${activeServices} из ${totalServices}` : 'нет данных'}
              </dd>
            </div>
            <div className="summary-row">
              <dt>Контейнеры</dt>
              <dd>
                {dashboard.docker.error
                  ? 'нет данных'
                  : `${dashboard.docker.summary.running} из ${dashboard.docker.summary.total}`}
              </dd>
            </div>
            <div className="summary-row">
              <dt>YouTrack</dt>
              <dd>
                {extras.boards === null && extras.myIssues === null
                  ? 'нет данных'
                  : `досок: ${extras.boards?.length ?? '—'} · моих задач: ${
                      extras.myIssues?.length ?? '—'
                    }`}
              </dd>
            </div>
            <div className="summary-row">
              <dt>OpenCode</dt>
              <dd>
                экземпляров: {totalInstances > 0 ? `${activeInstances} из ${totalInstances}` : 'нет данных'}
                {extras.sessions ? ` · сессий в работе: ${busySessions.length} из ${sessions.length}` : ''}
              </dd>
            </div>
            <div className="summary-row">
              <dt>Джарвис</dt>
              <dd>
                будильник: {dashboard.sections.jarvis.alarm_enabled === null
                  ? 'нет данных'
                  : dashboard.sections.jarvis.alarm_enabled
                    ? 'вкл'
                    : 'выкл'}
                {' · '}напоминаний: {dashboard.sections.jarvis.reminders_count ?? 'нет данных'}
              </dd>
            </div>
          </dl>

          <h3 className="strip-subhead">Активные сессии OpenCode</h3>
          {extras.sessionsError ? (
            <p className="tile-error" role="alert">
              Сессии OpenCode: {extras.sessionsError}
            </p>
          ) : extras.sessions === null ? (
            <p className="small muted">Загрузка сессий…</p>
          ) : busySessions.length === 0 ? (
            <p className="small muted">
              Активных сессий нет
              {sessions.length > 0 ? ` · всего сессий: ${sessions.length}` : ''}.
            </p>
          ) : (
            <ul className="data-list">
              {busySessions.slice(0, 5).map((session) => (
                <li className="run-row" key={session.id}>
                  <span className="run-row__main">
                    <span className="attention-text">
                      {session.title.trim() || 'Сессия без названия'}
                    </span>
                    <span className="badge badge--accent">идёт ответ</span>
                  </span>
                  <span className="run-row__time">
                    {projectNames.get(session.project_id) ?? session.project_id}
                    {session.updated ? ` · ${formatMsTime(session.updated).slice(0, 5)}` : ''}
                  </span>
                </li>
              ))}
            </ul>
          )}
          {busySessions.length > 5 && (
            <p className="small muted">Показаны первые 5 из {busySessions.length}.</p>
          )}
        </div>
      </section>

      {startDialog && (
        <ConfirmDialog
          title={`Запустить службу «${startDialog.label}»?`}
          text={`Запустить ${startDialog.unit}.service? Служба начнёт работу и станет доступна остальным разделам; действие входит в белый список и записывается в журнал.`}
          context={<span>Юнит: {startDialog.unit}</span>}
          confirmLabel={actionBusy ? 'Запрос…' : 'Продолжить'}
          busy={actionBusy}
          onCancel={() => setStartDialog(null)}
          onConfirm={() => {
            void requestStartConfirmation()
          }}
        />
      )}

      {pendingConfirm && (
        <ConfirmDialog
          title={`Подтверждение: ${pendingConfirm.label}`}
          text={`Одноразовое подтверждение действует до ${formatTime(pendingConfirm.expires_at)}`}
          context={
            <span>Служба: {pendingConfirm.unit ?? '—'} · действие записывается в журнал.</span>
          }
          confirmLabel={actionBusy ? 'Запускаем…' : 'Подтвердить'}
          busy={actionBusy}
          onCancel={() => setPendingConfirm(null)}
          onConfirm={() => {
            void confirmStart()
          }}
        />
      )}
    </>
  )
}
