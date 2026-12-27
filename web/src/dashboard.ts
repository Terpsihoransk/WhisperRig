export type SectionStatus = 'ok' | 'warning' | 'error' | 'unknown'

export type BackupInfo = {
  error: string | null
  status: SectionStatus
  latest_file: string | null
  age_seconds: number | null
  checked_path: string
  detail: string | null
}

export type BackupsInfo = {
  postgresql: BackupInfo
  youtrack: BackupInfo
  whisperrig: BackupInfo
}

export type MetricTemperature = {
  label: string
  celsius: number | null
}

export type DispatcherJob = Record<string, string | number | null>

export type DashboardData = {
  generated_at: string
  metrics: {
    errors: string[]
    uptime_seconds: number | null
    cpu_percent: number | null
    load_average: number[] | null
    cpu_freq_ghz: number | null
    gpu_busy_percent: number | null
    memory: {
      used_bytes: number
      total_bytes: number
      percent: number
    } | null
    swap: {
      used_bytes: number
      total_bytes: number
      percent: number
    } | null
    disk: {
      mount: string
      used_bytes: number
      free_bytes: number
      total_bytes: number
      percent: number
    } | null
    temperatures: {
      cpu: MetricTemperature
      gpu: MetricTemperature
      nvme: MetricTemperature
    }
    network: Array<{
      interface: string
      rx_kib_per_s: number | null
      tx_kib_per_s: number | null
    }>
  }
  services: {
    error: string | null
    items: Array<{
      unit: string
      label: string
      state: string | null
      active: boolean | null
      error: string | null
    }>
  }
  checks: {
    error: string | null
    items: Array<{
      key: string
      label: string
      ok: boolean
      detail: string
      error: string | null
    }>
  }
  docker: {
    error: string | null
    containers: Array<{
      name: string
      state: string
      status: string
      health: 'healthy' | 'unhealthy' | 'starting' | null
    }>
    summary: {
      total: number
      running: number
      healthy: number
      unhealthy: number
      stopped: number
    }
  }
  backup: BackupInfo
  backups?: Partial<BackupsInfo>
  opencode_go: {
    error: string | null
    plan: string | null
    meters: Array<{
      key: string
      label: string
      used_percent: number
      remaining_percent: number
      exhausted: boolean
    }>
    note: string | null
    checked_at: string
  }
  sections: {
    docker: {
      status: SectionStatus
      summary: string
      error: string | null
    }
    dispatcher: {
      status: SectionStatus
      summary: string
      error: string | null
      service_state: string | null
      active_jobs: DispatcherJob[]
      last_job: DispatcherJob | null
      error_count: number
      last_error: { text?: string; at?: number } | null
      last_poll_at: number | null
      last_poll_ok_at: number | null
      last_poll_duration_ms: number | null
      poll_interval_seconds: number | null
      last_project: string | null
      recent_errors: Array<{ text?: string; at?: number }>
      network_error_count: number
      last_network_error: { text?: string; at?: number } | null
      recent_network_errors: Array<{ text?: string; at?: number }>
      consecutive_poll_failures: number
      last_action: { at?: number; text?: string; project?: string } | null
      recent_actions: Array<{ at?: number; text?: string; project?: string }>
    }
    jarvis: {
      status: SectionStatus
      summary: string
      error: string | null
      reminders_count: number | null
      alarm_enabled: boolean | null
      opencode_enabled: boolean | null
    }
    opencode: {
      status: SectionStatus
      summary: string
      error: string | null
      instances: Array<{
        user: string
        unit: string
        state: string | null
        active: boolean | null
        error: string | null
      }>
    }
    youtrack: {
      status: SectionStatus
      summary: string
      error: string | null
    }
  }
  problems: {
    count: number
    items: Array<{
      source: string
      severity: 'warning' | 'error'
      text: string
    }>
  }
}

const SERVICE_STATES: Record<string, string> = {
  active: 'активен',
  inactive: 'остановлен',
  failed: 'ошибка',
  activating: 'запускается',
  deactivating: 'останавливается',
  unknown: 'неизвестно',
}

const DOCKER_STATES: Record<string, string> = {
  running: 'запущен',
  healthy: 'здоров',
  unhealthy: 'нездоров',
  starting: 'проверка',
  exited: 'остановлен',
  created: 'создан',
  paused: 'приостановлен',
  restarting: 'перезапускается',
  dead: 'остановлен',
}

export function serviceStateText(state: string | null | undefined): string {
  if (!state) {
    return '—'
  }
  return SERVICE_STATES[state] ?? 'неизвестно'
}

export function dockerStateText(state: string | null | undefined): string {
  if (!state) {
    return '—'
  }
  return DOCKER_STATES[state] ?? 'неизвестно'
}

export function formatBytes(bytes: number): string {
  if (bytes >= 1024 ** 3) {
    return `${(bytes / 1024 ** 3).toFixed(2)} ГиБ`
  }
  if (bytes >= 1024 ** 2) {
    return `${(bytes / 1024 ** 2).toFixed(1)} МиБ`
  }
  const kib = bytes / 1024
  return `${Number.isInteger(kib) ? kib : kib.toFixed(1)} КиБ`
}

export function formatPercent(value: number | null): string {
  return value === null ? '—' : `${value.toFixed(1)}%`
}

export function formatNumber(value: number | null, digits = 1): string {
  return value === null ? '—' : value.toFixed(digits)
}

export function formatUptime(seconds: number | null): string {
  if (seconds === null) {
    return '—'
  }
  const days = Math.floor(seconds / 86400)
  const hours = Math.floor((seconds % 86400) / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  if (days > 0) {
    return `${days} д ${hours} ч ${minutes} м`
  }
  if (hours > 0) {
    return `${hours} ч ${minutes} м`
  }
  return `${minutes} м`
}

export function formatTime(iso: string): string {
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) {
    return iso
  }
  return date.toLocaleTimeString('ru-RU', { hour: '2-digit', minute: '2-digit', second: '2-digit' })
}

export function formatMsTime(ms: number | null): string {
  if (ms === null) {
    return '—'
  }
  return formatTime(new Date(ms).toISOString())
}

export function flagText(value: boolean | null): string {
  if (value === null) {
    return '—'
  }
  return value ? 'вкл' : 'выкл'
}

export function problemTileStatus(data: DashboardData): SectionStatus {
  if (data.problems.items.some((item) => item.severity === 'error')) {
    return 'error'
  }
  if (data.problems.items.length > 0) {
    return 'warning'
  }
  return 'ok'
}

export function backupItems(data: DashboardData): Array<{ key: string; label: string; backup: BackupInfo }> {
  const labels: Array<[keyof BackupsInfo, string]> = [
    ['postgresql', 'PostgreSQL'],
    ['youtrack', 'YouTrack'],
    ['whisperrig', 'WhisperRig'],
  ]
  const items: Array<{ key: string; label: string; backup: BackupInfo }> = []
  for (const [key, label] of labels) {
    const backup = data.backups?.[key] ?? (key === 'postgresql' ? data.backup : undefined)
    if (backup) {
      items.push({ key, label, backup })
    }
  }
  return items
}

export function serverTileStatus(data: DashboardData): SectionStatus {
  const metrics = data.metrics
  const services = data.services
  const checks = data.checks
  const usage = data.opencode_go
  const backups = backupItems(data).map((item) => item.backup)
  if (
    services.error ||
    services.items.some((item) => !item.active || item.error) ||
    checks.items.some((item) => !item.ok)
  ) {
    return 'error'
  }
  if (
    backups.some((backup) => backup.error || backup.status === 'error') ||
    usage.meters.some((m) => m.exhausted)
  ) {
    return 'error'
  }
  if (metrics.errors.length > 0 || backups.some((backup) => backup.status === 'warning') || usage.error) {
    return 'warning'
  }
  return 'ok'
}
