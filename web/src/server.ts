export type ServerUnit = {
  unit: string
  label: string
}

export type ServerActionOption = {
  action: string
  label: string
}

export type ServerCatalog = {
  units: ServerUnit[]
  restart_only_units?: ServerUnit[]
  service_actions: ServerActionOption[]
  docker_actions: ServerActionOption[]
  action_labels: Record<string, string>
  cleanup: { action: string; label: string }
  reboot: { action: string; label: string; word: string; delay_seconds: number }
  pc?: {
    reboot: { action: string; label: string; word: string; delay_seconds?: number }
    shutdown: { action: string; label: string; word: string; delay_seconds?: number }
  }
  log_units: ServerUnit[]
  ttl_seconds: number
}

export type Confirmation = {
  confirmation_id: string
  action: string
  label: string
  unit: string | null
  container: string | null
  expires_at: string
  ttl_seconds: number
  requires_word: boolean
}

export type ActionResult = {
  action: string
  label: string
  unit: string | null
  container: string | null
  status: 'ok' | 'error'
  message: string
  details?: Record<string, unknown>
}

export type LogsResponse = {
  unit: string
  label: string
  lines: string[]
  error: string | null
}

export type AuditItem = {
  id: number
  at: string
  user_id: number | null
  username: string | null
  event: string
  details: Record<string, unknown>
  action: string | null
  unit: string | null
  container: string | null
  result: string | null
  message: string | null
}

export type AuditResponse = {
  items: AuditItem[]
}
