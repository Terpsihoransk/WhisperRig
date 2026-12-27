export type AgentPermission = {
  action: string
  resource: string
  effect: string
}

export type AgentSummary = {
  environment: string
  name: string
  description: string
  mode: string | null
  model: string | null
  color: string | null
  hidden: boolean
  role: string | null
  skills: string[]
  permissions: AgentPermission[]
  access: string
}

export type AgentDetail = AgentSummary & {
  prompt: string
}

export type SkillCategory = 'flow' | 'design' | 'project' | 'service' | 'other'

export type SkillSummary = {
  environment: string
  name: string
  description: string
  category: SkillCategory
  agents: string[]
  projects: string[]
  files_count: number
  text_files_count: number
  size_bytes: number
  usage_count: number
  last_used_at: number | null
}

export type SkillFileEntry = {
  path: string
  size_bytes: number
}

export type SkillDetail = SkillSummary & {
  content: string
  files: SkillFileEntry[]
}

export type AgentEnvironmentSummary = {
  id: string
  title: string
  port: number | null
  config_dir: string
  agent_count: number
  skill_count: number
  role_agents: Record<string, string>
}

export type AgentRole = {
  key: string
  label: string
  agents: string[]
  env_agents: Record<string, string>
  trigger_status: string | null
  in_progress_status: string | null
  success_status: string | null
  non_git_success_status: string | null
  failure_status: string | null
  ci_failed_status: string | null
  success_tag: string | null
  any_status: boolean
}

export type AgentProject = {
  name: string
  github_repo: string | null
  skills: string[]
}

export type AgentCommand = {
  environment: string
  name: string
  description: string
  agent: string | null
}

export type AgentJob = {
  project: string | null
  issue: string | null
  role: string | null
  user: string | null
  agent: string | null
  started_at: number | null
  finished_at: number | null
  outcome: string | null
  pid: number | null
  elapsed_seconds: number | null
  log_name: string | null
  log_size_kb: number | null
}

export type AgentRecentRun = {
  name: string
  issue: string | null
  role: string | null
  modified_at: string | null
  size_bytes: number | null
  outcome: string | null
  agent: string | null
}

export type AgentOverview = {
  generated_at: string
  environments: AgentEnvironmentSummary[]
  agents: AgentSummary[]
  skills: SkillSummary[]
  roles: AgentRole[]
  projects: AgentProject[]
  commands: AgentCommand[]
  active_jobs: AgentJob[]
  last_job: AgentJob | null
  recent_runs: AgentRecentRun[]
  usage: {
    runs_scanned: number
    skills: Record<string, { count: number; last_at: number | null }>
    skipped_logs?: number
  }
  warnings: string[]
}

export type AgentDetailResponse = {
  environment: string
  agent: AgentDetail
}

export type SkillDetailResponse = {
  environment: string
  skill: SkillDetail
}

export type SkillFileResponse = {
  environment: string
  skill: string
  file: {
    path: string
    size_bytes: number
    content: string
  }
}

export function agentApiPath(environment: string, name: string): string {
  return `/api/v1/agents/${encodeURIComponent(environment)}/agents/${encodeURIComponent(name)}`
}

export function skillApiPath(environment: string, name: string): string {
  return `/api/v1/agents/${encodeURIComponent(environment)}/skills/${encodeURIComponent(name)}`
}

export function skillFileApiPath(environment: string, skill: string, path: string): string {
  return `${skillApiPath(environment, skill)}/file?path=${encodeURIComponent(path)}`
}

export const SKILL_CATEGORY_ORDER: SkillCategory[] = ['flow', 'design', 'project', 'service', 'other']

export function skillCategoryLabel(category: SkillCategory): string {
  switch (category) {
    case 'flow':
      return 'Ролевые flow'
    case 'design':
      return 'Дизайн-набор'
    case 'project':
      return 'Проектные'
    case 'service':
      return 'Служебные'
    default:
      return 'Прочие'
  }
}

export function formatBytes(bytes: number): string {
  if (!Number.isFinite(bytes) || bytes < 0) {
    return '—'
  }
  if (bytes < 1024) {
    return `${Math.round(bytes)} Б`
  }
  if (bytes < 1024 * 1024) {
    return `${(bytes / 1024).toFixed(bytes < 10 * 1024 ? 1 : 0)} КБ`
  }
  return `${(bytes / (1024 * 1024)).toFixed(1)} МБ`
}

const TIME_FORMAT = new Intl.DateTimeFormat('ru-RU', {
  timeZone: 'Asia/Novosibirsk',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

const DATE_TIME_FORMAT = new Intl.DateTimeFormat('ru-RU', {
  timeZone: 'Asia/Novosibirsk',
  day: 'numeric',
  month: 'short',
  hour: '2-digit',
  minute: '2-digit',
  hour12: false,
})

function safeDate(value: string | number | null | undefined): Date | null {
  if (value === null || value === undefined || value === '') {
    return null
  }
  const date = new Date(value)
  return Number.isNaN(date.getTime()) ? null : date
}

export function formatShortTime(value: string | number | null | undefined): string {
  const date = safeDate(value)
  return date ? TIME_FORMAT.format(date) : '—'
}

export function formatDateTime(value: string | number | null | undefined): string {
  const date = safeDate(value)
  return date ? DATE_TIME_FORMAT.format(date) : '—'
}

export function formatSnapshot(value: string): string {
  const date = safeDate(value)
  return date ? DATE_TIME_FORMAT.format(date) : value
}

export function outcomeLabel(outcome: string | null): string {
  if (!outcome) {
    return 'исход не записан'
  }
  const value = outcome.toLowerCase()
  if (value === 'success' || value === 'ok' || value === 'succeeded') {
    return 'успех'
  }
  if (value === 'error' || value === 'failure' || value === 'failed' || value === 'timeout') {
    return 'ошибка'
  }
  return outcome
}

export function outcomeTone(outcome: string | null): 'ok' | 'error' | 'off' | 'warn' {
  if (!outcome) {
    return 'off'
  }
  const value = outcome.toLowerCase()
  if (value === 'success' || value === 'ok' || value === 'succeeded') {
    return 'ok'
  }
  if (value === 'error' || value === 'failure' || value === 'failed' || value === 'timeout') {
    return 'error'
  }
  return 'warn'
}

export type AgentActivity = 'active' | 'error' | 'ok' | 'idle'

export function roleLabel(roles: AgentRole[], key: string | null): string | null {
  if (!key) {
    return null
  }
  const role = roles.find((item) => item.key === key)
  return role ? role.label : key
}

export function agentActivity(
  name: string,
  activeJobs: AgentJob[],
  lastJob: AgentJob | null,
): AgentActivity {
  if (activeJobs.some((job) => job.agent === name)) {
    return 'active'
  }
  if (lastJob && lastJob.agent === name) {
    return outcomeTone(lastJob.outcome) === 'error' ? 'error' : 'ok'
  }
  return 'idle'
}

export function activityLabel(activity: AgentActivity): string {
  switch (activity) {
    case 'active':
      return 'работает сейчас'
    case 'error':
      return 'последний запуск с ошибкой'
    case 'ok':
      return 'последний запуск успешен'
    default:
      return 'нет активного запуска'
  }
}

export function permissionEffectLabel(effect: string): string {
  switch (effect.toLowerCase()) {
    case 'deny':
      return 'запрет'
    case 'allow':
      return 'разрешено'
    case 'ask':
      return 'спросить'
    default:
      return effect || '—'
  }
}

export function environmentLabel(overview: AgentOverview | null, id: string): string {
  return overview?.environments.find((env) => env.id === id)?.title ?? id
}

export function shortAgentName(name: string, environmentId: string): string {
  const prefix = `${environmentId}-`
  return name.startsWith(prefix) && name.length > prefix.length ? name.slice(prefix.length) : name
}
