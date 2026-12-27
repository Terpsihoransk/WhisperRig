import { useCallback, useEffect, useId, useMemo, useRef, useState } from 'react'
import type { KeyboardEvent as ReactKeyboardEvent } from 'react'
import { ApiError, apiFetch } from './api'
import { MarkdownView } from './Markdown'
import {
  SKILL_CATEGORY_ORDER,
  activityLabel,
  agentActivity,
  agentApiPath,
  formatBytes,
  formatDateTime,
  formatSnapshot,
  outcomeLabel,
  outcomeTone,
  permissionEffectLabel,
  roleLabel,
  shortAgentName,
  skillApiPath,
  skillCategoryLabel,
  skillFileApiPath,
} from './agents'
import type {
  AgentActivity,
  AgentDetail,
  AgentDetailResponse,
  AgentEnvironmentSummary,
  AgentOverview,
  AgentRecentRun,
  AgentRole,
  AgentSummary,
  SkillDetail,
  SkillDetailResponse,
  SkillFileResponse,
  SkillSummary,
} from './agents'

const POLL_MS = 15000

type AgentRef = { environment: string; name: string }

type SkillBack = AgentRef | null

type DrawerState =
  | ({ kind: 'agent' } & AgentRef)
  | ({ kind: 'skill'; backAgent: SkillBack } & AgentRef)
  | { kind: 'file'; environment: string; skill: string; path: string; back: Extract<DrawerState, { kind: 'skill' }> }

type DrawerData =
  | { kind: 'agent'; agent: AgentDetail }
  | { kind: 'skill'; skill: SkillDetail }
  | { kind: 'file'; path: string; sizeBytes: number; content: string }

function errorMessage(err: unknown, fallback: string): string {
  if (err instanceof ApiError || err instanceof Error) {
    return err.message || fallback
  }
  return fallback
}

function keyOfAgent(environment: string, name: string): string {
  return `${environment}:${name}`
}

function findEnvironment(overview: AgentOverview, id: string): AgentEnvironmentSummary | undefined {
  return overview.environments.find((env) => env.id === id)
}

function classifyRunAgent(overview: AgentOverview, run: AgentRecentRun): AgentRef | null {
  if (!run.agent) {
    return null
  }
  const direct = overview.agents.find((agent) => agent.name === run.agent)
  if (direct) {
    return { environment: direct.environment, name: direct.name }
  }
  return null
}

function activityToneClass(activity: AgentActivity): string {
  switch (activity) {
    case 'active':
      return 'ag-state--active'
    case 'error':
      return 'ag-state--error'
    case 'ok':
      return 'ag-state--ok'
    default:
      return 'ag-state--idle'
  }
}

function StatusDot({ activity }: { activity: AgentActivity }) {
  return (
    <span
      className={`ag-state ${activityToneClass(activity)}`}
      title={activityLabel(activity)}
      aria-hidden="true"
    />
  )
}

function AgentMap({
  overview,
  currentUser,
  onOpenAgent,
  selectedKey,
}: {
  overview: AgentOverview
  currentUser: string
  onOpenAgent: (agent: AgentRef) => void
  selectedKey: string | null
}) {
  const rawId = useId()
  const uid = rawId.replace(/[^a-zA-Z0-9_-]/g, '')
  const envs = overview.environments.slice(0, 2)
  const positions = envs.length === 1 ? [{ x: 600, y: 236 }] : [{ x: 315, y: 232 }, { x: 885, y: 232 }]
  const agentsByEnv = new Map<string, Map<string, AgentSummary>>()
  for (const agent of overview.agents) {
    const bucket = agentsByEnv.get(agent.environment) ?? new Map<string, AgentSummary>()
    bucket.set(agent.name, agent)
    agentsByEnv.set(agent.environment, bucket)
  }
  const activeAgents = new Set(
    overview.active_jobs.map((job) => job.agent).filter((name): name is string => Boolean(name)),
  )
  const dispatcher = { x: 600, y: 456 }

  const handleKey = (event: ReactKeyboardEvent<SVGGElement>, ref: AgentRef) => {
    if (event.key === 'Enter' || event.key === ' ') {
      event.preventDefault()
      onOpenAgent(ref)
    }
  }

  return (
    <div className="ag-map">
      <svg
        className="ag-map__svg"
        viewBox="0 0 1200 520"
        role="group"
        aria-label="Карта агентской системы: два контура, роли и активные запуски"
      >
        <defs>
          <radialGradient id={`ag-cell-${uid}`} cx="50%" cy="50%" r="60%">
            <stop offset="0%" stopColor="var(--accent)" stopOpacity="0.22" />
            <stop offset="55%" stopColor="var(--accent)" stopOpacity="0.06" />
            <stop offset="100%" stopColor="var(--accent)" stopOpacity="0" />
          </radialGradient>
          <linearGradient id={`ag-fade-${uid}`} x1="0" y1="0" x2="1" y2="0">
            <stop offset="0%" stopColor="var(--accent)" stopOpacity="0" />
            <stop offset="50%" stopColor="var(--accent)" stopOpacity="0.28" />
            <stop offset="100%" stopColor="var(--accent)" stopOpacity="0" />
          </linearGradient>
          <radialGradient id={`ag-cell-stepan-${uid}`} cx="50%" cy="50%" r="60%">
            <stop offset="0%" stopColor="var(--cyan)" stopOpacity="0.2" />
            <stop offset="55%" stopColor="var(--cyan)" stopOpacity="0.05" />
            <stop offset="100%" stopColor="var(--cyan)" stopOpacity="0" />
          </radialGradient>
        </defs>

        <g className="ag-map__fibers" aria-hidden="true">
          <path d="M 20 120 C 220 60, 470 120, 600 250" />
          <path d="M 1180 110 C 980 55, 730 120, 600 250" />
          <path d="M 20 400 C 240 470, 430 420, 600 456" />
          <path d="M 1180 400 C 960 470, 770 420, 600 456" />
          <path d="M 600 20 C 560 150, 640 330, 600 430" />
          <rect x="80" y="22" width="380" height="1" fill={`url(#ag-fade-${uid})`} />
          <rect x="740" y="22" width="380" height="1" fill={`url(#ag-fade-${uid})`} />
        </g>

        {envs.map((env, envIndex) => {
          const pos = positions[envIndex] ?? { x: 600, y: 232 }
          const isOwn = env.id === currentUser
          const roleEntries = Object.entries(env.role_agents).filter(([, name]) =>
            agentsByEnv.get(env.id)?.has(name),
          )
          const roleAgentNames = new Set(roleEntries.map(([, name]) => name))
          const extraAgents = [...(agentsByEnv.get(env.id)?.values() ?? [])]
            .filter((agent) => !roleAgentNames.has(agent.name))
            .sort((a, b) => a.name.localeCompare(b.name))
          const envActive = [...activeAgents].some((name) => agentsByEnv.get(env.id)?.has(name))
          const innerRx = 196
          const innerRy = 132
          const outerRx = 270
          const outerRy = 186
          const count = Math.max(roleEntries.length, 1)
          return (
            <g key={env.id}>
              <ellipse
                cx={pos.x}
                cy={pos.y}
                rx={outerRx}
                ry={outerRy}
                className="ag-orbit ag-orbit--outer"
              />
              <ellipse
                cx={pos.x}
                cy={pos.y}
                rx={innerRx}
                ry={innerRy}
                className="ag-orbit"
              />

              <path
                d={`M ${dispatcher.x} ${dispatcher.y - 24} Q ${(dispatcher.x + pos.x) / 2} ${pos.y + 180} ${pos.x} ${pos.y + 74}`}
                className={envActive ? 'ag-trunk ag-trunk--active' : 'ag-trunk'}
              />

              <g className="ag-cell" aria-hidden="true">
                <ellipse
                  cx={pos.x}
                  cy={pos.y}
                  rx={124}
                  ry={82}
                  fill={`url(#ag-cell-${uid})`}
                />
                <ellipse
                  cx={pos.x}
                  cy={pos.y}
                  rx={104}
                  ry={66}
                  className={isOwn ? 'ag-cell__ring ag-cell__ring--own' : 'ag-cell__ring'}
                />
                <ellipse cx={pos.x} cy={pos.y} rx={88} ry={54} className="ag-cell__inner" />
              </g>
              <text x={pos.x} y={pos.y - 8} textAnchor="middle" className="ag-cell__title">
                {env.title}
              </text>
              <text x={pos.x} y={pos.y + 12} textAnchor="middle" className="ag-cell__count">
                {env.agent_count} агентов · {env.skill_count} скиллов
              </text>
              <text x={pos.x} y={pos.y + 30} textAnchor="middle" className="ag-cell__meta">
                {isOwn ? 'ваш экран' : `порт ${env.port ?? '—'}`}
              </text>

              {roleEntries.map(([roleKey, agentName], index) => {
                const angle = -Math.PI / 2 + (index / count) * Math.PI * 2
                const x = pos.x + innerRx * Math.cos(angle)
                const y = pos.y + innerRy * Math.sin(angle)
                const agent = agentsByEnv.get(env.id)?.get(agentName)
                if (!agent) {
                  return null
                }
                const activity = agentActivity(agent.name, overview.active_jobs, overview.last_job)
                const ref: AgentRef = { environment: env.id, name: agent.name }
                const isSelected = selectedKey === keyOfAgent(env.id, agent.name)
                const labelY = Math.sin(angle) >= 0.2 ? y + 20 : Math.sin(angle) <= -0.2 ? y - 13 : y + 4
                const edgeX = pos.x + 108 * Math.cos(angle)
                const edgeY = pos.y + 68 * Math.sin(angle)
                return (
                  <g key={`${env.id}-${roleKey}`}>
                    <line
                      x1={edgeX}
                      y1={edgeY}
                      x2={x}
                      y2={y}
                      className={activity === 'active' ? 'ag-ray ag-ray--active' : 'ag-ray'}
                    />
                    <g
                      className={[
                        'ag-node',
                        `ag-node--${activity}`,
                        isSelected ? 'ag-node--selected' : '',
                      ]
                        .filter(Boolean)
                        .join(' ')}
                      role="button"
                      tabIndex={0}
                      aria-label={`${agent.name}: ${roleLabel(overview.roles, roleKey) ?? roleKey}, ${activityLabel(activity)}`}
                      aria-pressed={isSelected}
                      onClick={() => onOpenAgent(ref)}
                      onKeyDown={(event) => handleKey(event, ref)}
                    >
                      <title>{`${agent.name} — ${agent.description}`}</title>
                      <circle cx={x} cy={y} r={14} className="ag-node__hit" />
                      <circle
                        cx={x}
                        cy={y}
                        r={activity === 'active' ? 9 : 7}
                        className="ag-node__ring"
                      />
                      <circle cx={x} cy={y} r={3.6} className="ag-node__dot" />
                      <text x={x} y={labelY} textAnchor="middle" className="ag-node__label">
                        {agent.name}
                      </text>
                    </g>
                  </g>
                )
              })}

              {extraAgents.map((agent, index) => {
                const n = Math.max(extraAgents.length, 1)
                const angle = -Math.PI / 2 + ((index + 0.5) / n) * Math.PI * 2
                const x = pos.x + outerRx * Math.cos(angle)
                const y = pos.y + outerRy * Math.sin(angle)
                const activity = agentActivity(agent.name, overview.active_jobs, overview.last_job)
                const ref: AgentRef = { environment: env.id, name: agent.name }
                const isSelected = selectedKey === keyOfAgent(env.id, agent.name)
                return (
                  <g
                    key={`${env.id}-extra-${agent.name}`}
                    className={[
                      'ag-satellite',
                      `ag-satellite--${activity}`,
                      isSelected ? 'ag-satellite--selected' : '',
                    ]
                      .filter(Boolean)
                      .join(' ')}
                    role="button"
                    tabIndex={0}
                    aria-label={`${agent.name}: вне конвейера, ${activityLabel(activity)}`}
                    aria-pressed={isSelected}
                    onClick={() => onOpenAgent(ref)}
                    onKeyDown={(event) => handleKey(event, ref)}
                  >
                    <title>{`${agent.name} — ${agent.description}`}</title>
                    <circle cx={x} cy={y} r={11} className="ag-satellite__hit" />
                    <circle cx={x} cy={y} r={3.4} className="ag-satellite__dot" />
                  </g>
                )
              })}
            </g>
          )
        })}

        <g
          className={overview.active_jobs.length > 0 ? 'ag-dispatcher ag-dispatcher--active' : 'ag-dispatcher'}
          role="img"
          aria-label={`Диспетчер YouTrack, активных задач: ${overview.active_jobs.length}`}
        >
          <circle cx={dispatcher.x} cy={dispatcher.y} r={34} className="ag-dispatcher__halo" />
          <circle cx={dispatcher.x} cy={dispatcher.y} r={24} className="ag-dispatcher__ring" />
          <circle cx={dispatcher.x} cy={dispatcher.y} r={15} className="ag-dispatcher__core" />
          <text x={dispatcher.x} y={dispatcher.y + 4} textAnchor="middle" className="ag-dispatcher__count">
            {overview.active_jobs.length}
          </text>
          <text x={dispatcher.x} y={dispatcher.y + 56} textAnchor="middle" className="ag-lbl">
            диспетчер YouTrack
          </text>
        </g>
        <text x={28} y={506} className="ag-map__note">
          внешняя орбита — сервисные и общие агенты; нажмите на узел, чтобы открыть карточку
        </text>
      </svg>
    </div>
  )
}

function AgentCompactList({
  overview,
  currentUser,
  onOpenAgent,
  selectedKey,
}: {
  overview: AgentOverview
  currentUser: string
  onOpenAgent: (agent: AgentRef) => void
  selectedKey: string | null
}) {
  return (
    <div className="ag-compact">
      {overview.environments.map((env) => {
        const agents = overview.agents
          .filter((agent) => agent.environment === env.id)
          .sort((a, b) => a.name.localeCompare(b.name))
        const roles = Object.values(env.role_agents)
        return (
          <section key={env.id} className="ag-compact__env" aria-labelledby={`ag-compact-${env.id}`}>
            <header className="ag-compact__head">
              <h2 id={`ag-compact-${env.id}`}>{env.title}</h2>
              <span className="ag-meta">
                {env.agent_count} агентов · {env.skill_count} скиллов
                {env.id === currentUser ? ' · ваш экран' : ''}
              </span>
            </header>
            <div className="ag-role-chips" aria-label="Роли конвейера">
              {Object.entries(env.role_agents).map(([roleKey, agentName]) => {
                const activity = agentActivity(agentName, overview.active_jobs, overview.last_job)
                return (
                  <button
                    key={roleKey}
                    type="button"
                    className={[
                      'ag-chip ag-chip--agent',
                      `ag-chip--${activity}`,
                      selectedKey === keyOfAgent(env.id, agentName) ? 'ag-chip--selected' : '',
                    ]
                      .filter(Boolean)
                      .join(' ')}
                    onClick={() => onOpenAgent({ environment: env.id, name: agentName })}
                  >
                    <StatusDot activity={activity} />
                    {shortAgentName(agentName, env.id)}
                  </button>
                )
              })}
            </div>
            <ul className="ag-compact__list">
              {agents.map((agent) => {
                const activity = agentActivity(agent.name, overview.active_jobs, overview.last_job)
                const isRole = roles.includes(agent.name)
                return (
                  <li key={agent.name}>
                    <button
                      type="button"
                      className="ag-agent-row"
                      aria-pressed={selectedKey === keyOfAgent(env.id, agent.name)}
                      onClick={() => onOpenAgent({ environment: env.id, name: agent.name })}
                    >
                      <span className="ag-agent-row__top">
                        <StatusDot activity={activity} />
                        <span className="ag-agent-row__name">{agent.name}</span>
                        {agent.hidden && <span className="ag-badge ag-badge--off">скрыт</span>}
                        {!isRole && <span className="ag-badge ag-badge--muted">вне конвейера</span>}
                      </span>
                      <span className="ag-agent-row__desc">{agent.description || 'Без описания'}</span>
                    </button>
                  </li>
                )
              })}
            </ul>
          </section>
        )
      })}
    </div>
  )
}

function PipelineColumn({
  overview,
  onOpenAgent,
}: {
  overview: AgentOverview
  onOpenAgent: (agent: AgentRef) => void
}) {
  const activeRoles = new Set(
    overview.active_jobs.map((job) => job.role).filter((role): role is string => Boolean(role)),
  )
  const hasActive = overview.active_jobs.length > 0
  return (
    <section className="ag-col" aria-labelledby="ag-pipe-title">
      <header className="ag-col__head">
        <h2 id="ag-pipe-title">Конвейер смены</h2>
        <span className="ag-meta">
          {hasActive ? `активно ${overview.active_jobs.length}` : 'активных задач нет'}
        </span>
      </header>
      {overview.roles.length === 0 ? (
        <p className="ag-muted">Роли диспетчера не прочитаны из config.json.</p>
      ) : (
        <ol className="ag-pipe">
          {overview.roles.map((role) => (
            <PipelineRole
              key={role.key}
              role={role}
              active={activeRoles.has(role.key)}
              overview={overview}
              onOpenAgent={onOpenAgent}
            />
          ))}
        </ol>
      )}
    </section>
  )
}

function PipelineRole({
  role,
  active,
  overview,
  onOpenAgent,
}: {
  role: AgentRole
  active: boolean
  overview: AgentOverview
  onOpenAgent: (agent: AgentRef) => void
}) {
  const knownAgents = overview.agents.filter((agent) => role.agents.includes(agent.name))
  const flow = role.trigger_status
    ? `${role.trigger_status} → ${role.success_status ?? 'решение роли'}`
    : role.any_status
      ? 'по тегу · статус не меняет'
      : 'роль диспетчера'
  return (
    <li className={active ? 'ag-pipe__item ag-pipe__item--active' : 'ag-pipe__item'}>
      <span className="ag-pipe__dot" aria-hidden="true" />
      <div className="ag-pipe__body">
        <span className="ag-pipe__label">
          {role.label}
          {active && <span className="ag-pipe__live"> · идёт</span>}
        </span>
        <span className="ag-pipe__flow">{flow}</span>
        <span className="ag-pipe__agents">
          {knownAgents.map((agent) => (
            <button
              key={`${agent.environment}:${agent.name}`}
              type="button"
              className="ag-link ag-mono"
              onClick={() => onOpenAgent({ environment: agent.environment, name: agent.name })}
            >
              {agent.name}
            </button>
          ))}
        </span>
      </div>
    </li>
  )
}

function SkillsColumn({
  overview,
  primaryEnv,
  onOpenSkill,
}: {
  overview: AgentOverview
  primaryEnv: string
  onOpenSkill: (environment: string, name: string) => void
}) {
  const unique = useMemo(() => {
    const byName = new Map<string, SkillSummary>()
    for (const skill of overview.skills) {
      const existing = byName.get(skill.name)
      if (
        !existing ||
        (skill.environment === primaryEnv && existing.environment !== primaryEnv)
      ) {
        byName.set(skill.name, skill)
      }
    }
    return [...byName.values()]
  }, [overview.skills, primaryEnv])

  return (
    <section className="ag-col" aria-labelledby="ag-skills-title">
      <header className="ag-col__head">
        <h2 id="ag-skills-title">Скиллы</h2>
        <span className="ag-meta">
          {unique.length} · загрузки из {overview.usage.runs_scanned} лог{pluralLogs(overview.usage.runs_scanned)}
        </span>
      </header>
      {SKILL_CATEGORY_ORDER.map((category) => {
        const items = unique
          .filter((skill) => skill.category === category)
          .sort((a, b) => a.name.localeCompare(b.name))
        if (items.length === 0) {
          return null
        }
        return (
          <div key={category} className="ag-skill-group">
            <h3 className="ag-skill-group__title">{skillCategoryLabel(category)}</h3>
            <div className="ag-chips">
              {items.map((skill) => (
                <button
                  key={`${skill.environment}:${skill.name}`}
                  type="button"
                  className={`ag-chip ag-chip--skill ag-chip--cat-${skill.category}`}
                  title={`${skill.description}. Загружался в последних запусках: ${skill.usage_count}`}
                  onClick={() => onOpenSkill(skill.environment, skill.name)}
                >
                  {skill.name}
                  {skill.usage_count > 0 && (
                    <span className="ag-chip__count">×{skill.usage_count}</span>
                  )}
                </button>
              ))}
            </div>
          </div>
        )
      })}
      {unique.length === 0 && <p className="ag-muted">Скиллы не найдены.</p>}
    </section>
  )
}

function pluralLogs(count: number): string {
  const mod10 = count % 10
  const mod100 = count % 100
  if (mod10 === 1 && mod100 !== 11) {
    return 'а'
  }
  return 'ов'
}

function taskWord(count: number): string {
  const mod10 = count % 10
  const mod100 = count % 100
  if (mod10 === 1 && mod100 !== 11) {
    return 'задача'
  }
  if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
    return 'задачи'
  }
  return 'задач'
}

function RunsColumn({
  overview,
  onOpenAgent,
}: {
  overview: AgentOverview
  onOpenAgent: (agent: AgentRef) => void
}) {
  return (
    <section className="ag-col" aria-labelledby="ag-runs-title">
      <header className="ag-col__head">
        <h2 id="ag-runs-title">Последние запуски</h2>
        <span className="ag-meta">{overview.recent_runs.length}</span>
      </header>
      {overview.active_jobs.length > 0 && (
        <ul className="ag-active-list">
          {overview.active_jobs.map((job, index) => (
            <li key={`${job.issue ?? 'job'}-${job.agent ?? index}`} className="ag-active-job">
              <span className="ag-live-dot" aria-hidden="true" />
              <span className="ag-mono">{job.issue ?? '—'}</span>
              <span className="ag-muted">{job.role ?? '—'}</span>
              {job.agent &&
                (() => {
                  const owner = overview.agents.find((agent) => agent.name === job.agent)
                  return owner ? (
                    <button
                      type="button"
                      className="ag-link ag-mono"
                      onClick={() => onOpenAgent({ environment: owner.environment, name: owner.name })}
                    >
                      {job.agent}
                    </button>
                  ) : (
                    <span className="ag-mono">{job.agent}</span>
                  )
                })()}
              <span className="ag-muted">сейчас</span>
            </li>
          ))}
        </ul>
      )}
      {overview.recent_runs.length === 0 ? (
        <p className="ag-muted">Логи запусков не найдены.</p>
      ) : (
        <ul className="ag-runs">
          {overview.recent_runs.map((run) => {
            const ref = classifyRunAgent(overview, run)
            const tone = outcomeTone(run.outcome)
            return (
              <li key={run.name} className="ag-run">
                <span className="ag-run__main">
                  <span className="ag-mono">{run.issue ?? '—'}</span>
                  <span className="ag-muted">{run.role ?? '—'}</span>
                  {run.agent &&
                    (ref ? (
                      <button
                        type="button"
                        className="ag-link ag-mono"
                        onClick={() => onOpenAgent(ref)}
                      >
                        {run.agent}
                      </button>
                    ) : (
                      <span className="ag-mono">{run.agent}</span>
                    ))}
                </span>
                <span className="ag-run__meta">
                  {run.outcome ? (
                    <span className={`ag-outcome ag-outcome--${tone}`}>{outcomeLabel(run.outcome)}</span>
                  ) : (
                    <span className="ag-outcome ag-outcome--off">без исхода</span>
                  )}
                  <span>{formatDateTime(run.modified_at ?? null)}</span>
                </span>
              </li>
            )
          })}
        </ul>
      )}
    </section>
  )
}

function DrawerBackButton({ label, onClick }: { label: string; onClick: () => void }) {
  return (
    <button type="button" className="ag-back" onClick={onClick}>
      <span aria-hidden="true">←</span> {label}
    </button>
  )
}

function AgentDrawerView({
  overview,
  agent,
  onOpenSkill,
}: {
  overview: AgentOverview
  agent: AgentDetail
  onOpenSkill: (skillName: string) => void
}) {
  const env = findEnvironment(overview, agent.environment)
  const skills = agent.skills
    .map((name) =>
      overview.skills.find((skill) => skill.environment === agent.environment && skill.name === name),
    )
    .filter((skill): skill is SkillSummary => Boolean(skill))
  const activity = agentActivity(agent.name, overview.active_jobs, overview.last_job)
  return (
    <div className="ag-drawer__body">
      <div className="ag-badges">
        <span className="ag-badge ag-badge--cyan">{env?.title ?? agent.environment}</span>
        {agent.role && (
          <span className="ag-badge ag-badge--lime">
            {roleLabel(overview.roles, agent.role) ?? agent.role}
          </span>
        )}
        {agent.hidden && <span className="ag-badge ag-badge--off">скрыт в UI</span>}
        <span className={`ag-badge ${activityToneClass(activity).replace('ag-state', 'ag-badge')}`}>
          {activityLabel(activity)}
        </span>
      </div>
      <h2 id="ag-drawer-title" className="ag-drawer__title">
        {agent.name}
      </h2>
      <p className="ag-drawer__desc">{agent.description || 'Описание агента не задано.'}</p>
      <dl className="ag-facts">
        <div>
          <dt>Модель</dt>
          <dd className="ag-mono">{agent.model ?? '—'}</dd>
        </div>
        <div>
          <dt>Режим</dt>
          <dd className="ag-mono">{agent.mode ?? '—'}</dd>
        </div>
        <div>
          <dt>Окружение</dt>
          <dd>
            {env?.title ?? agent.environment}
            {env?.port ? ` · порт ${env.port}` : ''}
          </dd>
        </div>
        <div>
          <dt>Источник</dt>
          <dd className="ag-mono">
            agents/{agent.name}.md
          </dd>
        </div>
      </dl>

      <section className="ag-section" aria-labelledby="ag-agent-permissions">
        <h3 id="ag-agent-permissions" className="ag-section__title">
          Права из файла агента
        </h3>
        {agent.permissions.length === 0 ? (
          <p className="ag-muted">
            В файле агента права не переопределены — действуют общие правила opencode.json.
          </p>
        ) : (
          <ul className="ag-permissions">
            {agent.permissions.map((permission, index) => (
              <li key={`${permission.action}:${permission.resource}:${index}`}>
                <span className="ag-mono">{permission.action}</span>{' '}
                <span className="ag-muted">для</span>{' '}
                <code>{permission.resource || '*'}</code>{' '}
                <span className={`ag-effect ag-effect--${permission.effect.toLowerCase()}`}>
                  {permissionEffectLabel(permission.effect)}
                </span>
              </li>
            ))}
          </ul>
        )}
      </section>

      <section className="ag-section" aria-labelledby="ag-agent-skills">
        <h3 id="ag-agent-skills" className="ag-section__title">
          Скиллы агента
        </h3>
        {skills.length === 0 ? (
          <p className="ag-muted">В промпте агента нет явных ссылок на скиллы.</p>
        ) : (
          <ul className="ag-skill-links">
            {skills.map((skill) => (
              <li key={skill.name}>
                <button type="button" className="ag-skill-link" onClick={() => onOpenSkill(skill.name)}>
                  <span className="ag-skill-link__head">
                    <span className="ag-mono ag-skill-link__name">{skill.name}</span>
                    <span className="ag-badge ag-badge--muted">{skillCategoryLabel(skill.category)}</span>
                  </span>
                  <span className="ag-skill-link__desc">{skill.description}</span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>

      <section className="ag-section" aria-labelledby="ag-agent-prompt">
        <h3 id="ag-agent-prompt" className="ag-section__title">
          Промпт агента
        </h3>
        <MarkdownView text={agent.prompt || 'Пустой промпт.'} className="ag-doc" />
      </section>
    </div>
  )
}

function SkillDrawerView({
  overview,
  skill,
  onOpenAgent,
  onOpenFile,
}: {
  overview: AgentOverview
  skill: SkillDetail
  onOpenAgent: (agent: AgentRef) => void
  onOpenFile: (path: string) => void
}) {
  const env = findEnvironment(overview, skill.environment)
  const agents = skill.agents
    .map((name) => overview.agents.find((agent) => agent.environment === skill.environment && agent.name === name))
    .filter((agent): agent is AgentSummary => Boolean(agent))
  const runsScanned = overview.usage.runs_scanned
  return (
    <div className="ag-drawer__body">
      <div className="ag-badges">
        <span className="ag-badge ag-badge--cyan">{env?.title ?? skill.environment}</span>
        <span className={`ag-badge ag-chip--cat-${skill.category}`}>{skillCategoryLabel(skill.category)}</span>
        {skill.usage_count > 0 && (
          <span className="ag-badge ag-badge--lime">загружался ×{skill.usage_count}</span>
        )}
      </div>
      <h2 id="ag-drawer-title" className="ag-drawer__title">
        {skill.name}
      </h2>
      <p className="ag-drawer__desc">{skill.description || 'Описание скилла не задано.'}</p>
      <dl className="ag-facts">
        <div>
          <dt>Файлы</dt>
          <dd>
            {skill.files_count} · {formatBytes(skill.size_bytes)}
          </dd>
        </div>
        <div>
          <dt>Загрузки</dt>
          <dd>
            {skill.usage_count > 0
              ? `${skill.usage_count} в последних ${runsScanned} запусках`
              : `в последних ${runsScanned} запусках не встречался`}
          </dd>
        </div>
        <div>
          <dt>Последняя загрузка</dt>
          <dd>{formatDateTime(skill.last_used_at)}</dd>
        </div>
      </dl>

      <section className="ag-section" aria-labelledby="ag-skill-agents">
        <h3 id="ag-skill-agents" className="ag-section__title">
          Агенты, которые его загружают
        </h3>
        {agents.length === 0 ? (
          <p className="ag-muted">Явно не привязан ни к одному агенту этого окружения.</p>
        ) : (
          <div className="ag-chips">
            {agents.map((agent) => (
              <button
                key={agent.name}
                type="button"
                className="ag-chip ag-chip--agent"
                onClick={() => onOpenAgent({ environment: skill.environment, name: agent.name })}
              >
                {agent.name}
              </button>
            ))}
          </div>
        )}
      </section>

      {skill.projects.length > 0 && (
        <section className="ag-section" aria-labelledby="ag-skill-projects">
          <h3 id="ag-skill-projects" className="ag-section__title">
            Проекты
          </h3>
          <div className="ag-chips">
            {skill.projects.map((project) => (
              <span key={project} className="ag-badge ag-badge--muted">
                {project}
              </span>
            ))}
          </div>
        </section>
      )}

      <section className="ag-section" aria-labelledby="ag-skill-files">
        <h3 id="ag-skill-files" className="ag-section__title">
          Текстовые файлы · {skill.files.length}
        </h3>
        {skill.files.length === 0 ? (
          <p className="ag-muted">В каталоге скилла нет текстовых файлов.</p>
        ) : (
          <ul className="ag-files">
            {skill.files.map((file) => (
              <li key={file.path}>
                <button type="button" className="ag-file-link" onClick={() => onOpenFile(file.path)}>
                  <span className="ag-mono">{file.path}</span>
                  <span className="ag-meta">{formatBytes(file.size_bytes)}</span>
                </button>
              </li>
            ))}
          </ul>
        )}
      </section>

      <section className="ag-section" aria-labelledby="ag-skill-content">
        <h3 id="ag-skill-content" className="ag-section__title">
          Содержимое SKILL.md
        </h3>
        <MarkdownView text={skill.content || 'Файл SKILL.md пуст.'} className="ag-doc" />
      </section>
    </div>
  )
}

function FileDrawerView({
  environment,
  skill,
  path,
  sizeBytes,
  content,
}: {
  environment: string
  skill: string
  path: string
  sizeBytes: number
  content: string
}) {
  const isMarkdown = path.toLowerCase().endsWith('.md')
  return (
    <div className="ag-drawer__body">
      <div className="ag-badges">
        <span className="ag-badge ag-badge--cyan">{environment}</span>
        <span className="ag-badge ag-badge--muted ag-mono">{skill}</span>
      </div>
      <h2 id="ag-drawer-title" className="ag-drawer__title ag-drawer__title--file">
        <span className="ag-mono">{path}</span>
      </h2>
      <p className="ag-meta">{formatBytes(sizeBytes)} · только чтение</p>
      {isMarkdown ? (
        <MarkdownView text={content} className="ag-doc" />
      ) : (
        <pre className="ag-file-content">
          <code>{content}</code>
        </pre>
      )}
    </div>
  )
}

function AgentsCatalog({
  overview,
  activeEnv,
  onSelectEnv,
  onOpenAgent,
  onOpenSkill,
}: {
  overview: AgentOverview
  activeEnv: string
  onSelectEnv: (environment: string) => void
  onOpenAgent: (agent: AgentRef) => void
  onOpenSkill: (environment: string, name: string) => void
}) {
  const envById = new Map(overview.environments.map((env) => [env.id, env]))
  const envIds = overview.environments.map((env) => env.id)
  const roleOrder = new Map(overview.roles.map((role, index) => [role.key, index]))
  const envAgents = overview.agents.filter((agent) => agent.environment === activeEnv)
  const sortAgents = (items: AgentSummary[]) =>
    [...items].sort((a, b) => {
      const orderA = a.role !== null ? (roleOrder.get(a.role) ?? 99) : 999
      const orderB = b.role !== null ? (roleOrder.get(b.role) ?? 99) : 999
      return orderA - orderB || a.name.localeCompare(b.name)
    })
  const groups: { key: string; title: string; tone: 'own' | 'other' | 'service'; agents: AgentSummary[] }[] = []
  const primary = envAgents.filter((agent) => agent.name.startsWith(`${activeEnv}-`))
  if (primary.length > 0) {
    groups.push({
      key: `own-${activeEnv}`,
      title: `Конвейер ${envById.get(activeEnv)?.title ?? activeEnv}`,
      tone: 'own',
      agents: sortAgents(primary),
    })
  }
  for (const envId of envIds) {
    if (envId === activeEnv) {
      continue
    }
    const other = envAgents.filter((agent) => agent.name.startsWith(`${envId}-`))
    if (other.length > 0) {
      groups.push({
        key: `other-${envId}`,
        title: `Конвейер ${envById.get(envId)?.title ?? envId}`,
        tone: 'other',
        agents: sortAgents(other),
      })
    }
  }
  const service = envAgents.filter(
    (agent) => !envIds.some((envId) => agent.name.startsWith(`${envId}-`)),
  )
  if (service.length > 0) {
    groups.push({
      key: 'service',
      title: 'Сервисные и общие',
      tone: 'service',
      agents: sortAgents(service),
    })
  }

  return (
    <section className="ag-catalog" aria-labelledby="ag-catalog-title">
      <div className="ag-catalog__head">
        <div>
          <p className="ag-kicker">02 · агенты</p>
          <h2 id="ag-catalog-title">Агенты и их скиллы</h2>
          <p className="ag-catalog__lede">
            Скиллы делятся на ролевые flow, проектные (диспетчер передаёт их в блоке «Проект») и
            служебные. Нажмите на имя агента или на тег скилла, чтобы прочитать промпт, права и
            инструкцию; «+ project» — проектный скилл из настроек диспетчера.
          </p>
        </div>
        <div className="ag-env-tabs" role="group" aria-label="Окружение каталога">
          {overview.environments.map((env) => (
            <button
              key={env.id}
              type="button"
              className="ag-env-tab"
              aria-pressed={env.id === activeEnv}
              onClick={() => onSelectEnv(env.id)}
            >
              {env.title}
              <span className="ag-env-tab__count">{env.agent_count}</span>
            </button>
          ))}
        </div>
      </div>

      {groups.length === 0 ? (
        <p className="ag-muted">В этом окружении агенты не найдены.</p>
      ) : (
        groups.map((group) => (
          <section
            key={group.key}
            className={`ag-catalog__group ag-catalog__group--${group.tone}`}
            aria-labelledby={`ag-group-${group.key}`}
          >
            <h3 id={`ag-group-${group.key}`} className="ag-catalog__group-title">
              {group.title}
              <span className="ag-catalog__group-count">{group.agents.length}</span>
            </h3>
            <table className="ag-table">
              <thead>
                <tr>
                  <th scope="col">Агент</th>
                  <th scope="col">Скиллы</th>
                  <th scope="col">Права</th>
                </tr>
              </thead>
              <tbody>
                {group.agents.map((agent) => (
                  <tr key={`${agent.environment}:${agent.name}`}>
                    <td data-label="Агент">
                      <div className="ag-table__cell">
                        <button
                          type="button"
                          className="ag-table__agent"
                          onClick={() => onOpenAgent({ environment: agent.environment, name: agent.name })}
                        >
                          {agent.name}
                        </button>
                      </div>
                    </td>
                    <td data-label="Скиллы">
                      <div className="ag-table__cell ag-chips">
                        {agent.skills.map((skillName) => {
                          const summary = overview.skills.find(
                            (skill) =>
                              skill.environment === agent.environment && skill.name === skillName,
                          )
                          const category = summary?.category ?? 'other'
                          return (
                            <button
                              key={skillName}
                              type="button"
                              className={`ag-chip ag-chip--skill ag-chip--cat-${category}`}
                              title={summary?.description || skillName}
                              onClick={() => onOpenSkill(agent.environment, skillName)}
                            >
                              {skillName}
                            </button>
                          )
                        })}
                        {agent.role !== null && (
                          <span
                            className="ag-chip ag-chip--note"
                            title="Проектный скилл передаётся диспетчером в блоке «Проект»"
                          >
                            + project
                          </span>
                        )}
                        {agent.skills.length === 0 && agent.role === null && (
                          <span className="ag-muted">—</span>
                        )}
                      </div>
                    </td>
                    <td data-label="Права">
                      <div className="ag-table__cell">
                        <span className="ag-access">{agent.access}</span>
                      </div>
                    </td>
                  </tr>
                ))}
              </tbody>
            </table>
          </section>
        ))
      )}
    </section>
  )
}

export function AgentsPage({
  currentUser,
  onUnauthorized,
}: {
  currentUser: string
  onUnauthorized: () => void
}) {
  const [overview, setOverview] = useState<AgentOverview | null>(null)
  const [loading, setLoading] = useState(true)
  const [refreshing, setRefreshing] = useState(false)
  const [error, setError] = useState('')
  const [reloadToken, setReloadToken] = useState(0)

  const [catalogEnv, setCatalogEnv] = useState<string | null>(null)
  const [drawer, setDrawer] = useState<DrawerState | null>(null)
  const [drawerData, setDrawerData] = useState<DrawerData | null>(null)
  const [drawerLoading, setDrawerLoading] = useState(false)
  const [drawerError, setDrawerError] = useState('')
  const [drawerReloadToken, setDrawerReloadToken] = useState(0)
  const drawerPanelRef = useRef<HTMLElement>(null)
  const drawerCloseRef = useRef<HTMLButtonElement>(null)
  const drawerOpen = drawer !== null

  useEffect(() => {
    let cancelled = false
    const run = async (initial: boolean) => {
      if (initial) {
        setLoading(true)
      } else {
        setRefreshing(true)
      }
      try {
        const data = await apiFetch<AgentOverview>('/api/v1/agents/overview')
        if (cancelled) {
          return
        }
        setOverview(data)
        setError('')
      } catch (err) {
        if (cancelled) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          onUnauthorized()
          return
        }
        setError(errorMessage(err, 'Не удалось загрузить карту агентской системы'))
      } finally {
        if (!cancelled) {
          setLoading(false)
          setRefreshing(false)
        }
      }
    }
    void run(true)
    const timer = window.setInterval(() => {
      void run(false)
    }, POLL_MS)
    return () => {
      cancelled = true
      window.clearInterval(timer)
    }
  }, [reloadToken, onUnauthorized])

  const closeDrawer = useCallback(() => {
    setDrawer(null)
  }, [])

  useEffect(() => {
    if (!drawer) {
      return
    }
    let cancelled = false
    const load = async () => {
      setDrawerLoading(true)
      setDrawerError('')
      setDrawerData(null)
      try {
        if (drawer.kind === 'agent') {
          const response = await apiFetch<AgentDetailResponse>(
            agentApiPath(drawer.environment, drawer.name),
          )
          if (!cancelled) {
            setDrawerData({ kind: 'agent', agent: response.agent })
          }
        } else if (drawer.kind === 'skill') {
          const response = await apiFetch<SkillDetailResponse>(
            skillApiPath(drawer.environment, drawer.name),
          )
          if (!cancelled) {
            setDrawerData({ kind: 'skill', skill: response.skill })
          }
        } else {
          const response = await apiFetch<SkillFileResponse>(
            skillFileApiPath(drawer.environment, drawer.skill, drawer.path),
          )
          if (!cancelled) {
            setDrawerData({
              kind: 'file',
              path: response.file.path,
              sizeBytes: response.file.size_bytes,
              content: response.file.content,
            })
          }
        }
      } catch (err) {
        if (cancelled) {
          return
        }
        if (err instanceof ApiError && err.status === 401) {
          onUnauthorized()
          return
        }
        setDrawerError(errorMessage(err, 'Не удалось загрузить данные'))
      } finally {
        if (!cancelled) {
          setDrawerLoading(false)
        }
      }
    }
    void load()
    return () => {
      cancelled = true
    }
  }, [drawer, drawerReloadToken, onUnauthorized])

  useEffect(() => {
    if (!drawerOpen) {
      return
    }
    const previous = document.activeElement instanceof HTMLElement ? document.activeElement : null
    const previousOverflow = document.body.style.overflow
    document.body.style.overflow = 'hidden'
    drawerCloseRef.current?.focus()

    const onKeyDown = (event: KeyboardEvent) => {
      if (event.key === 'Escape') {
        event.preventDefault()
        closeDrawer()
        return
      }
      if (event.key !== 'Tab') {
        return
      }
      const panel = drawerPanelRef.current
      if (!panel) {
        return
      }
      const focusable = [
        ...panel.querySelectorAll<HTMLElement>(
          'a[href], button:not([disabled]), [tabindex]:not([tabindex="-1"])',
        ),
      ].filter((element) => !element.hasAttribute('hidden'))
      if (focusable.length === 0) {
        return
      }
      const first = focusable[0]
      const last = focusable[focusable.length - 1]
      if (event.shiftKey && document.activeElement === first) {
        event.preventDefault()
        last.focus()
      } else if (!event.shiftKey && document.activeElement === last) {
        event.preventDefault()
        first.focus()
      }
    }
    document.addEventListener('keydown', onKeyDown)
    return () => {
      document.removeEventListener('keydown', onKeyDown)
      document.body.style.overflow = previousOverflow
      if (previous?.isConnected) {
        previous.focus()
      }
    }
  }, [drawerOpen, closeDrawer])

  const primaryEnv = useMemo(() => {
    if (!overview) {
      return 'kate'
    }
    const own = overview.environments.find((env) => env.id === currentUser)
    return own?.id ?? overview.environments[0]?.id ?? 'kate'
  }, [overview, currentUser])

  const openAgent = useCallback((agent: AgentRef) => {
    setDrawerData(null)
    setDrawer({ kind: 'agent', environment: agent.environment, name: agent.name })
  }, [])

  const openSkill = useCallback((environment: string, name: string, backAgent: SkillBack = null) => {
    setDrawerData(null)
    setDrawer({ kind: 'skill', environment, name, backAgent })
  }, [])

  const openFile = useCallback(
    (currentSkill: Extract<DrawerState, { kind: 'skill' }>, path: string) => {
      setDrawerData(null)
      setDrawer({
        kind: 'file',
        environment: currentSkill.environment,
        skill: currentSkill.name,
        path,
        back: currentSkill,
      })
    },
    [],
  )

  const selectedKey =
    drawer?.kind === 'agent' ? keyOfAgent(drawer.environment, drawer.name) : null
  const activeCatalogEnv =
    overview && catalogEnv && overview.environments.some((env) => env.id === catalogEnv)
      ? catalogEnv
      : primaryEnv
  const primaryEnvInfo = overview ? findEnvironment(overview, primaryEnv) : undefined
  const activeCount = overview?.active_jobs.length ?? 0

  const goBackFromDrawer = () => {
    if (!drawer) {
      return
    }
    if (drawer.kind === 'file') {
      setDrawer(drawer.back)
      return
    }
    if (drawer.kind === 'skill' && drawer.backAgent) {
      setDrawer({ kind: 'agent', ...drawer.backAgent })
      return
    }
    closeDrawer()
  }

  const backLabel = (() => {
    if (!drawer) {
      return ''
    }
    if (drawer.kind === 'file') {
      return drawer.skill
    }
    if (drawer.kind === 'skill' && drawer.backAgent) {
      return drawer.backAgent.name
    }
    return ''
  })()

  return (
    <>
      <header className="ag-hero">
        <div className="ag-hero__text">
          <p className="ag-kicker">агентская система · OpenCode · только чтение</p>
          <h1>Два контура, один диспетчер</h1>
          <p className="ag-lede">
            Состав агентов и скиллов обоих окружений OpenCode и их работа:{' '}
            {activeCount > 0
              ? `сейчас в работе ${activeCount} ${taskWord(activeCount)} диспетчера.`
              : 'активных задач диспетчера сейчас нет.'}{' '}
            Нажмите на узел, карточку роли или скилл, чтобы прочитать промпт и инструкции.
          </p>
        </div>
        <div className="ag-hero__metric">
          <p className="ag-head-metric" aria-label={`Активных задач: ${activeCount}`}>
            {activeCount}
          </p>
          <p className="ag-head-metric__cap">задач в работе</p>
        </div>
      </header>

      {error && (
        <p className="banner banner--error ag-banner" role="alert">
          <span className="banner__text">{error}</span>
        </p>
      )}

      {loading && !overview ? (
        <section className="panel ag-state-panel">
          <p className="ag-loading" role="status">
            Загрузка карты агентской системы…
          </p>
        </section>
      ) : !overview ? (
        <section className="panel ag-state-panel">
          <p className="ag-state__title">Не удалось получить карту агентской системы</p>
          <p className="ag-muted">
            {error || 'Сервер не ответил на запрос каталога агентов. Данные не подменяются заглушками.'}
          </p>
          <button
            type="button"
            className="btn btn--primary"
            onClick={() => setReloadToken((value) => value + 1)}
          >
            Повторить
          </button>
        </section>
      ) : (
        <>
          <div className="ag-subhead">
            <span className="ag-meta">
              Срез {formatSnapshot(overview.generated_at)} UTC+7 · обновление каждые 15 с
              {refreshing ? ' · обновляем…' : ''}
            </span>
            <button
              type="button"
              className="ag-refresh"
              onClick={() => setReloadToken((value) => value + 1)}
              disabled={refreshing}
            >
              Обновить
            </button>
          </div>

          {overview.warnings.length > 0 && (
            <ul className="ag-warnings" role="status">
              {overview.warnings.map((warning, index) => (
                <li key={`${warning}-${index}`}>{warning}</li>
              ))}
            </ul>
          )}

          <AgentMap
            overview={overview}
            currentUser={currentUser}
            onOpenAgent={openAgent}
            selectedKey={selectedKey}
          />
          <AgentCompactList
            overview={overview}
            currentUser={currentUser}
            onOpenAgent={openAgent}
            selectedKey={selectedKey}
          />

          <div className="ag-strip">
            <PipelineColumn overview={overview} onOpenAgent={openAgent} />
            <SkillsColumn
              overview={overview}
              primaryEnv={primaryEnv}
              onOpenSkill={(environment, name) => openSkill(environment, name)}
            />
            <RunsColumn overview={overview} onOpenAgent={openAgent} />
          </div>

          <AgentsCatalog
            overview={overview}
            activeEnv={activeCatalogEnv}
            onSelectEnv={setCatalogEnv}
            onOpenAgent={openAgent}
            onOpenSkill={(environment, name) => openSkill(environment, name)}
          />

          <footer className="ag-footnote">
            <span>
              Источник: {overview.environments.map((env) => `${env.title}: ${env.config_dir}`).join(' · ')}
              {' · '}
              {overview.projects.length} проектов
              {primaryEnvInfo ? ` · скиллы показаны для ${primaryEnvInfo.title}` : ''}
            </span>
            <span>
              Орбиты показывают состав и привязки к ролям; импульсы и подсветка — активные задачи
              диспетчера; загрузки скиллов — из последних {overview.usage.runs_scanned} логов запусков.
            </span>
            <span>Редактирование и запуск агентов с этого экрана недоступны.</span>
          </footer>
        </>
      )}

      {drawer && (
        <>
          <div
            className="ag-backdrop"
            role="presentation"
            onClick={closeDrawer}
            aria-hidden="true"
          />
          <aside
            className="ag-drawer"
            role="dialog"
            aria-modal="true"
            aria-labelledby="ag-drawer-title"
            ref={drawerPanelRef}
            tabIndex={-1}
          >
            <div className="ag-drawer__bar">
              <div className="ag-drawer__nav">
                {backLabel && <DrawerBackButton label={backLabel} onClick={goBackFromDrawer} />}
                <span className="ag-meta ag-drawer__crumb">
                  {drawer.kind === 'agent'
                    ? 'Агент'
                    : drawer.kind === 'skill'
                      ? 'Скилл'
                      : 'Файл скилла'}
                </span>
              </div>
              <button
                type="button"
                className="ag-drawer__close"
                onClick={closeDrawer}
                ref={drawerCloseRef}
                aria-label="Закрыть панель"
              >
                <svg viewBox="0 0 20 20" width="16" height="16" aria-hidden="true">
                  <path
                    d="M5 5l10 10M15 5L5 15"
                    fill="none"
                    stroke="currentColor"
                    strokeWidth="1.8"
                    strokeLinecap="round"
                  />
                </svg>
                Закрыть
              </button>
            </div>

            {drawerLoading && !drawerData && !drawerError && (
              <p className="ag-drawer__loading" role="status">
                Загрузка…
              </p>
            )}
            {drawerError && !drawerLoading && (
              <div className="ag-drawer__body">
                <p className="banner banner--error" role="alert">
                  <span className="banner__text">{drawerError}</span>
                </p>
                <button
                  type="button"
                  className="btn btn--primary"
                  onClick={() => setDrawerReloadToken((value) => value + 1)}
                >
                  Повторить
                </button>
              </div>
            )}
            {drawerData?.kind === 'agent' && overview && (
              <AgentDrawerView
                overview={overview}
                agent={drawerData.agent}
                onOpenSkill={(skillName) => {
                  if (drawer.kind === 'agent') {
                    openSkill(drawer.environment, skillName, {
                      environment: drawer.environment,
                      name: drawer.name,
                    })
                  }
                }}
              />
            )}
            {drawerData?.kind === 'skill' && overview && (
              <SkillDrawerView
                overview={overview}
                skill={drawerData.skill}
                onOpenAgent={(agent) => openAgent(agent)}
                onOpenFile={(path) => {
                  if (drawer.kind === 'skill') {
                    openFile(drawer, path)
                  }
                }}
              />
            )}
            {drawerData?.kind === 'file' && (
              <FileDrawerView
                environment={drawer.environment}
                skill={drawer.kind === 'file' ? drawer.skill : ''}
                path={drawerData.path}
                sizeBytes={drawerData.sizeBytes}
                content={drawerData.content}
              />
            )}
          </aside>
        </>
      )}
    </>
  )
}
