import { apiFetch } from './api'

export type JarvisServiceInfo = {
  unit: string
  label: string
  state: string | null
  active: boolean | null
  error: string | null
}

export type JarvisAlarm = {
  enabled: boolean
  time: string
  last_fired_date: string | null
}

export type JarvisReminder = {
  id: string
  kind: 'timer' | 'reminder'
  due: number
  text: string
  person?: string
  label?: string
  repeat_sec?: number
  repeat_label?: string
}

export type JarvisActivity = {
  state: string
  pending_action: string | null
  last_command_at: string | null
  last_answer: string | null
}

export type JarvisSettings = {
  opencode_enabled: boolean
  weather_city?: string | null
  weather_city_in?: string | null
}

export type JarvisWorker = {
  running: boolean
  started_at?: string | null
  current_task?: string | null
  current_task_started_at?: string | null
  current_task_duration_sec?: number | null
  last_tick_at?: string | null
  last_tick_age_sec?: number | null
  queue_depth?: number
  tasks_done?: number
  last_error?: string | null
}

export type JarvisStatusPayload = {
  service: {
    name?: string
    host?: string
    port?: number
    pid?: number
    started_at?: string
    uptime_sec?: number
  }
  activity: JarvisActivity
  alarm: JarvisAlarm
  reminders: { count: number; items: JarvisReminder[] }
  settings: JarvisSettings
  worker?: JarvisWorker | null
}

export type JarvisStatusResponse = {
  service: JarvisServiceInfo
  available: boolean
  jarvis: JarvisStatusPayload | null
  error: string | null
  error_code: string | null
}

export type JarvisAuditItem = {
  source?: string
  ts?: string
  actor?: string
  remote?: string
  method?: string
  path?: string
  status?: number
  action?: string
  [key: string]: unknown
}

export type JarvisAuditResponse = {
  items: JarvisAuditItem[]
}

export type JarvisCommandResponse = {
  handled: boolean
  answer: string | null
  person: string
  text: string
  message?: string
}

export type JarvisSocialPost = {
  id: string
  network: 'vk' | 'reddit' | string
  title?: string
  text: string
  subreddit?: string
  image?: string
  image_data_url?: string | null
  status: 'pending' | 'editing' | 'approved' | 'published' | 'failed' | string
  status_label?: string
  scheduled_at: number
  created_at?: number
  updated_at?: number
  published_at?: number | null
  url?: string | null
  edit_instruction?: string
  last_error?: string
}

export type JarvisSocialResponse = {
  items: JarvisSocialPost[]
}

export type JarvisReminderCreate = {
  id?: string
  kind: 'timer' | 'reminder'
  due: number
  text?: string
  person?: string
  label?: string
  repeat_sec?: number
  repeat_label?: string
}

export type JarvisReminderUpdate = {
  kind?: 'timer' | 'reminder'
  due?: number
  text?: string
  person?: string
  label?: string
  repeat_sec?: number
  repeat_label?: string
}

export function fetchJarvisStatus(): Promise<JarvisStatusResponse> {
  return apiFetch<JarvisStatusResponse>('/api/v1/jarvis/status')
}

export function fetchJarvisAudit(limit = 50, kind = 'all'): Promise<JarvisAuditResponse> {
  const params = new URLSearchParams({ limit: String(limit), kind })
  return apiFetch<JarvisAuditResponse>(`/api/v1/jarvis/audit?${params.toString()}`)
}

export function fetchJarvisSocial(): Promise<JarvisSocialResponse> {
  return apiFetch<JarvisSocialResponse>('/api/v1/jarvis/social')
}

export function approveJarvisSocialPost(
  id: string,
): Promise<{ item: JarvisSocialPost }> {
  return apiFetch<{ item: JarvisSocialPost }>(
    `/api/v1/jarvis/social/${encodeURIComponent(id)}/approve`,
    { method: 'POST' },
  )
}

export function editJarvisSocialPost(
  id: string,
  instruction: string,
): Promise<{ item: JarvisSocialPost }> {
  return apiFetch<{ item: JarvisSocialPost }>(
    `/api/v1/jarvis/social/${encodeURIComponent(id)}/edit`,
    {
      method: 'POST',
      body: JSON.stringify({ instruction }),
    },
  )
}

export function createJarvisReminder(
  input: JarvisReminderCreate,
): Promise<{ item: JarvisReminder; created: boolean }> {
  return apiFetch<{ item: JarvisReminder; created: boolean }>('/api/v1/jarvis/reminders', {
    method: 'POST',
    body: JSON.stringify(input),
  })
}

export function updateJarvisReminder(
  id: string,
  input: JarvisReminderUpdate,
): Promise<{ item: JarvisReminder }> {
  return apiFetch<{ item: JarvisReminder }>(
    `/api/v1/jarvis/reminders/${encodeURIComponent(id)}`,
    {
      method: 'PUT',
      body: JSON.stringify(input),
    },
  )
}

export function deleteJarvisReminder(id: string): Promise<{ id: string; deleted: boolean }> {
  return apiFetch<{ id: string; deleted: boolean }>(
    `/api/v1/jarvis/reminders/${encodeURIComponent(id)}`,
    { method: 'DELETE' },
  )
}

export function setJarvisAlarm(enabled: boolean): Promise<{ alarm: JarvisAlarm }> {
  return apiFetch<{ alarm: JarvisAlarm }>('/api/v1/jarvis/alarm', {
    method: 'PUT',
    body: JSON.stringify({ enabled }),
  })
}

export function testJarvisAlarm(): Promise<{ scheduled: boolean; already_scheduled: boolean }> {
  return apiFetch<{ scheduled: boolean; already_scheduled: boolean }>(
    '/api/v1/jarvis/alarm/test',
    { method: 'POST' },
  )
}

export function setJarvisOpenCode(enabled: boolean): Promise<{ settings: JarvisSettings }> {
  return apiFetch<{ settings: JarvisSettings }>('/api/v1/jarvis/settings/opencode', {
    method: 'PUT',
    body: JSON.stringify({ enabled }),
  })
}

export function runJarvisCommand(text: string, person?: string): Promise<JarvisCommandResponse> {
  const body = person ? { text, person } : { text }
  return apiFetch<JarvisCommandResponse>('/api/v1/jarvis/command', {
    method: 'POST',
    body: JSON.stringify(body),
  })
}
