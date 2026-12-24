import { ApiError, getStoredToken, handleUnauthorized } from './http'
import type {
  ApiResponse,
  ChatRequest,
  CitationCard,
  SseDeltaPayload,
  SseDonePayload,
  SseErrorPayload,
  SseMetaPayload,
} from '@/types/api'

export interface ChatStreamHandlers {
  onMeta?: (meta: SseMetaPayload) => void
  onDelta?: (delta: SseDeltaPayload) => void
  onCitations?: (citations: CitationCard[]) => void
  onDone?: (done: SseDonePayload) => void
  onError?: (err: SseErrorPayload) => void
}

function dispatchSseBlock(rawBlock: string, handlers: ChatStreamHandlers) {
  const lines = rawBlock.split(/\r?\n/)
  let eventName = 'message'
  const dataLines: string[] = []

  for (const line of lines) {
    if (!line || line.startsWith(':')) continue
    const colonIdx = line.indexOf(':')
    const field = colonIdx === -1 ? line : line.slice(0, colonIdx)
    let value = colonIdx === -1 ? '' : line.slice(colonIdx + 1)
    if (value.startsWith(' ')) {
      value = value.slice(1)
    }
    if (field === 'event') {
      eventName = value.trim()
    } else if (field === 'data') {
      dataLines.push(value)
    }
  }

  if (dataLines.length === 0) return
  const dataStr = dataLines.join('\n')

  try {
    const parsed = JSON.parse(dataStr)
    switch (eventName) {
      case 'meta':
        handlers.onMeta?.(parsed as SseMetaPayload)
        break
      case 'delta':
        handlers.onDelta?.(parsed as SseDeltaPayload)
        break
      case 'citations':
        handlers.onCitations?.(parsed as CitationCard[])
        break
      case 'done':
        handlers.onDone?.(parsed as SseDonePayload)
        break
      case 'error':
        handlers.onError?.(parsed as SseErrorPayload)
        break
    }
  } catch {
    // Ignore malformed event payloads gracefully
  }
}

export async function streamChat(
  req: ChatRequest,
  handlers: ChatStreamHandlers,
  signal?: AbortSignal,
): Promise<void> {
  const token = getStoredToken()
  const headers: Record<string, string> = {
    'Content-Type': 'application/json',
    Accept: 'text/event-stream',
  }
  if (token) {
    headers['Authorization'] = `Bearer ${token}`
  }

  let response: Response
  try {
    response = await fetch('/api/chat/stream', {
      method: 'POST',
      headers,
      body: JSON.stringify(req),
      signal,
    })
  } catch (err) {
    if (err instanceof DOMException && err.name === 'AbortError') {
      return
    }
    throw new ApiError('无法连接到流式问答服务，请确认后端运行正常', -1, 0)
  }

  if (response.status === 401) {
    handleUnauthorized()
    throw new ApiError('登录已过期，请重新登录', 40100, 401)
  }

  if (!response.ok) {
    let message = `流式请求失败 (HTTP ${response.status})`
    let code = response.status
    try {
      const payload = (await response.json()) as ApiResponse<unknown>
      if (payload?.message) message = payload.message
      if (payload?.code) code = payload.code
    } catch {
      // ignore non-json error body
    }
    throw new ApiError(message, code, response.status)
  }

  if (!response.body) {
    throw new ApiError('浏览器不支持流式响应读取', -1, response.status)
  }

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break

      buffer += decoder.decode(value, { stream: true })
      const blocks = buffer.split(/\r?\n\r?\n/)
      buffer = blocks.pop() ?? ''

      for (const block of blocks) {
        if (block.trim()) {
          dispatchSseBlock(block, handlers)
        }
      }
    }

    buffer += decoder.decode()
    if (buffer.trim()) {
      dispatchSseBlock(buffer, handlers)
    }
  } finally {
    reader.releaseLock()
  }
}
