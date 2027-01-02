export type User = {
  id: number
  username: string
}

export type DeviceKind = 'web' | 'android'

export type Device = {
  id: number
  name: string
  kind: DeviceKind
  created_at: string
  last_seen_at: string
  current?: boolean
}

export type MeResponse = {
  user: User
  device: Device
  auth_method: 'cookie' | 'bearer'
  labels?: {
    server?: string
    pc?: string
  }
  features?: {
    leads?: boolean
  }
}

type ErrorBody = {
  error?: {
    code?: string
    message?: string
  }
}

export class ApiError extends Error {
  status: number
  body: unknown

  constructor(status: number, message: string, body: unknown = null) {
    super(message)
    this.name = 'ApiError'
    this.status = status
    this.body = body
  }
}

function getCookie(name: string): string | null {
  const prefix = `${name}=`
  for (const part of document.cookie.split('; ')) {
    if (part.startsWith(prefix)) {
      return decodeURIComponent(part.slice(prefix.length))
    }
  }
  return null
}

export async function apiFetch<T>(path: string, init: RequestInit = {}): Promise<T> {
  const method = (init.method ?? 'GET').toUpperCase()
  const headers = new Headers(init.headers)
  if (init.body && !(init.body instanceof FormData) && !headers.has('Content-Type')) {
    headers.set('Content-Type', 'application/json')
  }
  if (method !== 'GET' && method !== 'HEAD') {
    const csrfToken = getCookie('whisperrig_csrf')
    if (csrfToken) {
      headers.set('X-CSRF-Token', csrfToken)
    }
  }

  let response: Response
  try {
    response = await fetch(path, { ...init, headers, credentials: 'same-origin' })
  } catch {
    throw new ApiError(0, 'Сервер недоступен. Проверьте соединение.')
  }
  if (response.status === 204) {
    return undefined as T
  }
  const body = (await response.json().catch(() => null)) as (T & ErrorBody) | null
  if (!response.ok) {
    throw new ApiError(
      response.status,
      body?.error?.message ?? `Ошибка запроса (${response.status})`,
      body,
    )
  }
  return body as T
}
