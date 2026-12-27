import { apiFetch } from './api'

export const OPENCODE_EVENT_TYPES = [
  'session.created',
  'session.deleted',
  'session.renamed',
  'session.execution.started',
  'session.execution.succeeded',
  'session.execution.failed',
  'session.execution.interrupted',
  'session.text.started',
  'session.text.delta',
  'session.text.ended',
  'session.inbox.enqueued',
  'session.inbox.delivered',
  'permission.asked',
  'permission.replied',
] as const

export type OcProject = {
  id: string
  name: string
  canonical: string
}

export type OcModelRef = {
  id: string
  provider_id: string
}

export type OcSession = {
  id: string
  project_id: string
  title: string
  agent: string | null
  model: OcModelRef | null
  created: number | null
  updated: number | null
  busy: boolean
  outcome: string | null
  subscribed?: boolean
}

export type OcAttachment = {
  name: string
  mime: string
  size: number
}

export type OcAttachmentUpload = {
  name: string
  mime: string
  data: string
}

export type OcPermission = {
  id: string
  session_id: string
  action: string
  resources: string[]
  message: string | null
}

export type OcMessage = {
  id: string
  role: 'user' | 'assistant' | 'idle'
  text?: string
  created: number | null
  agent?: string | null
  model?: string | null
  finish?: string | null
  tools?: string[]
  attachments?: OcAttachment[]
  outcome?: string
  error?: string | null
}

export type OcAgent = {
  id: string
  name: string
  mode: string
  description: string
}

export type OcModel = {
  id: string
  provider_id: string
  name: string
}

export type OcEvent = {
  type: string
  data?: Record<string, unknown>
}

export type OcProjectsResponse = {
  username: string
  port: number | null
  projects: OcProject[]
}

export type OcSessionCreate = {
  project_id: string
  agent?: string
  model?: OcModelRef
}

export type OcSessionSettings = {
  agent?: string
  model?: OcModelRef
}

export async function fetchOpenCodeProjects(): Promise<OcProjectsResponse> {
  return apiFetch<OcProjectsResponse>('/api/v1/opencode/projects')
}

export async function fetchOpenCodeSessions(projectId: string): Promise<OcSession[]> {
  const params = new URLSearchParams({ project_id: projectId })
  const data = await apiFetch<{ sessions: OcSession[] }>(
    `/api/v1/opencode/sessions?${params.toString()}`,
  )
  return data.sessions
}

export async function fetchOpenCodeSession(sessionId: string): Promise<OcSession> {
  const data = await apiFetch<{ session: OcSession }>(
    `/api/v1/opencode/sessions/${encodeURIComponent(sessionId)}`,
  )
  return data.session
}

export async function createOpenCodeSession(payload: OcSessionCreate): Promise<OcSession> {
  const data = await apiFetch<{ session: OcSession }>('/api/v1/opencode/sessions', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
  return data.session
}

export async function fetchOpenCodeMessages(sessionId: string): Promise<OcMessage[]> {
  const data = await apiFetch<{ messages: OcMessage[] }>(
    `/api/v1/opencode/sessions/${encodeURIComponent(sessionId)}/messages`,
  )
  return data.messages
}

export async function sendOpenCodePrompt(
  sessionId: string,
  text: string,
  attachments: OcAttachmentUpload[] = [],
): Promise<void> {
  const payload: { text: string; attachments?: OcAttachmentUpload[] } = { text }
  if (attachments.length > 0) payload.attachments = attachments
  await apiFetch<{ sent: boolean }>(
    `/api/v1/opencode/sessions/${encodeURIComponent(sessionId)}/prompt`,
    { method: 'POST', body: JSON.stringify(payload) },
  )
}

export async function fetchOpenCodePermissions(sessionId: string): Promise<OcPermission[]> {
  const data = await apiFetch<{ permissions: OcPermission[] }>(
    `/api/v1/opencode/sessions/${encodeURIComponent(sessionId)}/permissions`,
  )
  return data.permissions
}

export async function replyOpenCodePermission(
  sessionId: string,
  requestId: string,
  decision: 'allow' | 'reject',
): Promise<void> {
  await apiFetch<{ ok: boolean; decision: string }>(
    `/api/v1/opencode/sessions/${encodeURIComponent(sessionId)}/permissions/${encodeURIComponent(requestId)}/reply`,
    { method: 'POST', body: JSON.stringify({ decision }) },
  )
}

export async function interruptOpenCode(sessionId: string): Promise<boolean> {
  const data = await apiFetch<{ interrupted: boolean }>(
    `/api/v1/opencode/sessions/${encodeURIComponent(sessionId)}/interrupt`,
    { method: 'POST' },
  )
  return data.interrupted
}

export async function updateOpenCodeSession(
  sessionId: string,
  settings: OcSessionSettings,
): Promise<void> {
  await apiFetch<{ ok: boolean }>(
    `/api/v1/opencode/sessions/${encodeURIComponent(sessionId)}/settings`,
    { method: 'POST', body: JSON.stringify(settings) },
  )
}

export async function subscribeOpenCodeSession(sessionId: string): Promise<void> {
  await apiFetch<{ subscribed: boolean }>(
    `/api/v1/opencode/sessions/${encodeURIComponent(sessionId)}/subscription`,
    { method: 'PUT' },
  )
}

export async function unsubscribeOpenCodeSession(sessionId: string): Promise<void> {
  await apiFetch<{ subscribed: boolean }>(
    `/api/v1/opencode/sessions/${encodeURIComponent(sessionId)}/subscription`,
    { method: 'DELETE' },
  )
}

export async function fetchOpenCodeAgents(): Promise<OcAgent[]> {
  const data = await apiFetch<{ agents: OcAgent[] }>('/api/v1/opencode/agents')
  return data.agents
}

export async function fetchOpenCodeModels(): Promise<OcModel[]> {
  const data = await apiFetch<{ models: OcModel[] }>('/api/v1/opencode/models')
  return data.models
}
