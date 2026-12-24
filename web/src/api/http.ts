import type { ApiResponse } from '@/types/api'

export const TOKEN_STORAGE_KEY = 'docpilot_token'

export class ApiError extends Error {
  readonly code: number
  readonly status: number

  constructor(message: string, code = -1, status = 0) {
    super(message)
    this.name = 'ApiError'
    this.code = code
    this.status = status
  }
}

let unauthorizedHandler: (() => void) | null = null

export function setUnauthorizedHandler(handler: () => void) {
  unauthorizedHandler = handler
}

export function getStoredToken(): string | null {
  return localStorage.getItem(TOKEN_STORAGE_KEY)
}

export function setStoredToken(token: string) {
  localStorage.setItem(TOKEN_STORAGE_KEY, token)
}

export function clearStoredToken() {
  localStorage.removeItem(TOKEN_STORAGE_KEY)
}

export function handleUnauthorized() {
  clearStoredToken()
  if (unauthorizedHandler) {
    unauthorizedHandler()
  }
}

export interface RequestOptions {
  method?: 'GET' | 'POST' | 'PUT' | 'DELETE' | 'PATCH'
  body?: unknown
  isFormData?: boolean
  signal?: AbortSignal
  skipAuthRedirect?: boolean
}

export async function apiRequest<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const { method = 'GET', body, isFormData = false, signal, skipAuthRedirect = false } = options
  const headers: Record<string, string> = {}

  const token = getStoredToken()
  if (token) {
    headers['Authorization'] = `Bearer ${token}`
  }

  let fetchBody: BodyInit | undefined
  if (body !== undefined) {
    if (isFormData && body instanceof FormData) {
      fetchBody = body
    } else {
      headers['Content-Type'] = 'application/json'
      fetchBody = JSON.stringify(body)
    }
  }

  let response: Response
  try {
    response = await fetch(path, {
      method,
      headers,
      body: fetchBody,
      signal,
    })
  } catch (err) {
    if (err instanceof DOMException && err.name === 'AbortError') {
      throw err
    }
    throw new ApiError('无法连接到后端服务，请确认 http://localhost:8080 已启动', -1, 0)
  }

  let payload: ApiResponse<T> | null = null
  const contentType = response.headers.get('content-type') || ''
  if (contentType.includes('application/json')) {
    try {
      payload = (await response.json()) as ApiResponse<T>
    } catch {
      payload = null
    }
  }

  if (response.status === 401 || payload?.code === 40100) {
    if (!skipAuthRedirect) {
      handleUnauthorized()
    }
    throw new ApiError(
      payload?.message || '登录已过期，请重新登录',
      payload?.code ?? 40100,
      response.status,
    )
  }

  if (!response.ok || !payload || payload.code !== 0) {
    throw new ApiError(
      payload?.message || `请求失败 (HTTP ${response.status})`,
      payload?.code ?? response.status,
      response.status,
    )
  }

  return payload.data
}
