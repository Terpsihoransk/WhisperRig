import { apiFetch } from './api'

export type ProjectStep = {
  duration_ms: number
  tools: string[]
  tool_count: number
  output_tokens: number
  reasoning_tokens: number
}

export type ProjectRun = {
  id: string
  log_name: string
  issue: string
  role: string
  summary: string
  user: string | null
  agent: string | null
  started_at: number | null
  finished_at: number | null
  duration_ms: number | null
  elapsed_ms: number | null
  outcome: string | null
  active: boolean
  session_id: string | null
  steps: ProjectStep[]
  steps_total: number
  tools_total: number
  output_tokens: number
  reasoning_tokens: number
  total_tokens: number
  truncated: boolean
  flower: boolean
}

export type ProjectBranch = {
  issue: string
  summary: string
  runs: string[]
  runs_total: number
  active: boolean
  last_started_at: number
}

export type ProjectSummary = {
  runs: number
  runs_all_time: number
  issues: number
  steps: number
  tools: number
  output_tokens: number
  reasoning_tokens: number
  tokens: number
  active_runs: number
  roles: string[]
}

export type ProjectResponse = {
  project: string
  period_days: number
  flower_limit: number | null
  generated_at: string
  warnings: string[]
  error: string | null
  summary: ProjectSummary
  branches: ProjectBranch[]
  runs: ProjectRun[]
  flowers: ProjectRun[]
}

export type ProjectQuery = {
  days: number
  limit?: number
  fresh?: boolean
}

export async function fetchProject(project: string, query: ProjectQuery): Promise<ProjectResponse> {
  const params = new URLSearchParams({ days: String(query.days) })
  if (query.limit !== undefined) {
    params.set('limit', String(query.limit))
  }
  if (query.fresh) {
    params.set('fresh', 'true')
  }
  return apiFetch<ProjectResponse>(
    `/api/v1/projects/${encodeURIComponent(project)}?${params.toString()}`,
  )
}

export const ROLE_TITLES: Record<string, string> = {
  analyst: 'Аналитика',
  developer: 'Разработка',
  reviewer: 'Код-ревью',
  tester: 'Тестирование',
  acceptance: 'Приёмка',
  docs: 'Документация',
  git: 'Коммит и пуш',
}

export const FLOWER_TOOLS = ['shell', 'read', 'edit', 'write', 'grep', 'skill'] as const

export type OutcomeTone = 'ok' | 'warn' | 'error' | 'off'

export type OutcomeInfo = {
  text: string
  tone: OutcomeTone
  failure: boolean
}

export function roleTitle(role: string): string {
  return ROLE_TITLES[role] ?? role
}

export function formatCount(value: number): string {
  return String(Math.max(0, Math.round(value))).replace(/\B(?=(\d{3})+(?!\d))/g, ' ')
}

export function plural(count: number, one: string, few: string, many: string): string {
  const mod10 = count % 10
  const mod100 = count % 100
  if (mod10 === 1 && mod100 !== 11) {
    return `${count} ${one}`
  }
  if (mod10 >= 2 && mod10 <= 4 && (mod100 < 12 || mod100 > 14)) {
    return `${count} ${few}`
  }
  return `${count} ${many}`
}

export function formatClock(ms: number | null): string {
  if (ms === null) {
    return '—'
  }
  const date = new Date(ms)
  if (Number.isNaN(date.getTime())) {
    return '—'
  }
  return date.toLocaleTimeString('ru-RU', {
    hour: '2-digit',
    minute: '2-digit',
    second: '2-digit',
  })
}

export function formatDuration(ms: number | null): string {
  if (ms === null || !Number.isFinite(ms) || ms < 0) {
    return '—'
  }
  if (ms < 1000) {
    return `${Math.round(ms)} мс`
  }
  const totalSeconds = Math.round(ms / 1000)
  if (totalSeconds < 60) {
    return `${totalSeconds} с`
  }
  const minutes = Math.floor(totalSeconds / 60)
  const seconds = totalSeconds % 60
  if (minutes < 60) {
    return seconds > 0 ? `${minutes} мин ${seconds} с` : `${minutes} мин`
  }
  const hours = Math.floor(minutes / 60)
  return `${hours} ч ${minutes % 60} мин`
}

export function outcomeInfo(outcome: string | null, active: boolean): OutcomeInfo {
  if (active) {
    return { text: 'идёт', tone: 'warn', failure: false }
  }
  const value = (outcome ?? '').trim()
  const normalized = value.toLowerCase()
  if (normalized === 'success' || normalized === 'ok') {
    return { text: 'Успех', tone: 'ok', failure: false }
  }
  if (normalized === 'failure' || normalized === 'failed' || normalized === 'error') {
    return { text: 'Ошибка (failure)', tone: 'error', failure: true }
  }
  if (normalized === 'timeout') {
    return { text: 'Тайм-аут (failure)', tone: 'error', failure: true }
  }
  if (!value) {
    return { text: 'Исход не указан', tone: 'off', failure: false }
  }
  return { text: value, tone: 'warn', failure: false }
}

export function pad2(value: number): string {
  return String(value).padStart(2, '0')
}
