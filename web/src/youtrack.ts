import { apiFetch } from './api'

export type YtUser = {
  id: string
  login: string
  full_name: string
}

export type YtProject = {
  id: string
  short_name: string
  name: string
}

export type YtColumn = {
  id: string
  name: string
  ordinal: number | null
  is_resolved: boolean
}

export type YtBoard = {
  id: string
  name: string
  projects: YtProject[]
  columns: YtColumn[]
}

export type YtTag = {
  id: string
  name: string
}

export type YtComment = {
  id: string
  text: string
  created: number | null
  author: YtUser | null
}

export type YtIssue = {
  id: string
  id_readable: string
  summary: string
  state: string
  assignee: YtUser | null
  reporter: YtUser | null
  project: YtProject
  resolved: number | null
  created: number | null
  updated: number | null
  description?: string
  comments?: YtComment[]
  tags?: YtTag[]
}

export type YtIssueUpdate = {
  summary?: string
  description?: string
  state?: string
  assignee_id?: string | null
}

export type YtIssueCreate = {
  project_id: string
  summary: string
  description: string
  state?: string
  assignee_id?: string
}

async function request<T>(path: string, init?: RequestInit): Promise<T> {
  return apiFetch<T>(path, init)
}

export async function fetchBoards(): Promise<YtBoard[]> {
  const data = await request<{ boards: YtBoard[] }>('/api/v1/youtrack/boards')
  return data.boards
}

export async function fetchBoardIssues(boardId: string): Promise<{ board: YtBoard; issues: YtIssue[] }> {
  return request<{ board: YtBoard; issues: YtIssue[] }>(
    `/api/v1/youtrack/boards/${encodeURIComponent(boardId)}/issues`,
  )
}

export async function fetchIssue(issueId: string): Promise<YtIssue> {
  const data = await request<{ issue: YtIssue }>(
    `/api/v1/youtrack/issues/${encodeURIComponent(issueId)}`,
  )
  return data.issue
}

export async function updateIssue(issueId: string, changes: YtIssueUpdate): Promise<YtIssue> {
  const data = await request<{ issue: YtIssue }>(
    `/api/v1/youtrack/issues/${encodeURIComponent(issueId)}`,
    { method: 'PATCH', body: JSON.stringify(changes) },
  )
  return data.issue
}

export async function addIssueComment(issueId: string, text: string): Promise<YtComment> {
  const data = await request<{ comment: YtComment }>(
    `/api/v1/youtrack/issues/${encodeURIComponent(issueId)}/comments`,
    { method: 'POST', body: JSON.stringify({ text }) },
  )
  return data.comment
}

export async function fetchYtTags(): Promise<YtTag[]> {
  const data = await request<{ tags: YtTag[] }>('/api/v1/youtrack/tags')
  return data.tags
}

export async function addIssueTag(issueId: string, tagId: string): Promise<YtIssue> {
  const data = await request<{ issue: YtIssue }>(
    `/api/v1/youtrack/issues/${encodeURIComponent(issueId)}/tags`,
    { method: 'POST', body: JSON.stringify({ tag_id: tagId }) },
  )
  return data.issue
}

export async function removeIssueTag(issueId: string, tagId: string): Promise<YtIssue> {
  const data = await request<{ issue: YtIssue }>(
    `/api/v1/youtrack/issues/${encodeURIComponent(issueId)}/tags/${encodeURIComponent(tagId)}`,
    { method: 'DELETE' },
  )
  return data.issue
}

export async function createIssue(payload: YtIssueCreate): Promise<YtIssue> {
  const data = await request<{ issue: YtIssue }>('/api/v1/youtrack/issues', {
    method: 'POST',
    body: JSON.stringify(payload),
  })
  return data.issue
}

export async function fetchMyIssues(): Promise<YtIssue[]> {
  const data = await request<{ issues: YtIssue[] }>('/api/v1/youtrack/my')
  return data.issues
}

export async function searchIssues(query: string): Promise<YtIssue[]> {
  const params = new URLSearchParams({ q: query })
  const data = await request<{ issues: YtIssue[] }>(`/api/v1/youtrack/search?${params.toString()}`)
  return data.issues
}

export async function fetchYtUsers(): Promise<YtUser[]> {
  const data = await request<{ users: YtUser[] }>('/api/v1/youtrack/users')
  return data.users
}

export async function fetchProjectUsers(projectId: string): Promise<YtUser[]> {
  const data = await request<{ users: YtUser[] }>(
    `/api/v1/youtrack/projects/${encodeURIComponent(projectId)}/users`,
  )
  return data.users
}

export async function fetchYtMe(): Promise<YtUser> {
  const data = await request<{ user: YtUser }>('/api/v1/youtrack/me')
  return data.user
}
