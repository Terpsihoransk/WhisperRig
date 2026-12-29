export type DispatcherJobDetail = {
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

export type DispatcherErrorEntry = {
  text?: string
  at?: number
}

export type DispatcherActionEntry = {
  at?: number
  text?: string
  project?: string
}

export type DispatcherErrors = {
  error_count: number
  last_error: DispatcherErrorEntry | null
  recent_errors: DispatcherErrorEntry[]
  network_error_count: number
  last_network_error: DispatcherErrorEntry | null
  recent_network_errors: DispatcherErrorEntry[]
  consecutive_poll_failures: number
}

export type DispatcherProject = {
  name: string
  counts: Record<string, number>
  total: number
  enabled: boolean
}

export type DispatcherProjectActivityResponse = {
  project: string
  enabled: boolean
  project_activity: Record<string, boolean>
}

export type DispatcherLog = {
  name: string
  size_bytes: number
  size_kb: number
  modified_at: string
  issue: string | null
  role: string | null
}

export type DispatcherServiceInfo = {
  unit: string
  label: string
  state: string | null
  active: boolean
  main_pid: string | null
  remaining_processes: number | null
}

export type DispatcherStatus = {
  generated_at: string
  service: DispatcherServiceInfo
  started_at: number | null
  last_poll_at: number | null
  last_poll_ok_at: number | null
  last_poll_duration_ms: number | null
  poll_interval_seconds: number | null
  active_jobs: DispatcherJobDetail[]
  last_job: DispatcherJobDetail | null
  recent_jobs: DispatcherJobDetail[]
  dispatcher_errors: DispatcherErrors
  last_action: DispatcherActionEntry | null
  recent_actions: DispatcherActionEntry[]
  last_project: string | null
  projects: DispatcherProject[]
  logs: DispatcherLog[]
  warnings: string[]
}

export type DispatcherLogsResponse = {
  items: DispatcherLog[]
  total: number
  limit: number
  error: string | null
}

export type DispatcherLogResponse = {
  name: string
  lines: string[]
  error: string | null
  size_bytes: number | null
}

export function formatElapsed(seconds: number | null): string {
  if (seconds === null) {
    return '—'
  }
  const value = Math.max(0, Math.round(seconds))
  if (value < 60) {
    return `${value} с`
  }
  if (value < 3600) {
    return `${Math.floor(value / 60)} мин ${value % 60} с`
  }
  return `${Math.floor(value / 3600)} ч ${Math.floor((value % 3600) / 60)} мин`
}

export function outcomeTone(outcome: string | null): string {
  if (!outcome) {
    return 'unknown'
  }
  const value = outcome.toLowerCase()
  if (value === 'success' || value === 'ok') {
    return 'ok'
  }
  if (value === 'error' || value === 'failure' || value === 'failed' || value === 'timeout') {
    return 'error'
  }
  return 'warning'
}
