import { ref, watch } from 'vue'
import type { CitationCard, SseDonePayload, SseMetaPayload } from '@/types/api'

const STORAGE_KEY = 'docpilot_chat_state'

export interface ChatMessage {
  id: string
  role: 'user' | 'assistant'
  content: string
  streaming?: boolean
  error?: string
  meta?: SseMetaPayload
  citations: CitationCard[]
  done?: SseDonePayload
  kbNames?: string[]
}

interface PersistedChatState {
  sessionId?: string
  messages: ChatMessage[]
  selectedKbIds: number[]
  activeMessageId: string | null
  highlightedCitationIndex: number | null
}

function loadPersistedState(): PersistedChatState {
  try {
    const raw = sessionStorage.getItem(STORAGE_KEY)
    if (!raw) {
      return {
        sessionId: undefined,
        messages: [],
        selectedKbIds: [],
        activeMessageId: null,
        highlightedCitationIndex: null,
      }
    }
    const parsed = JSON.parse(raw) as Partial<PersistedChatState>
    const restoredMessages = Array.isArray(parsed.messages)
      ? parsed.messages.map((m) => ({ ...m, streaming: false }))
      : []
    return {
      sessionId: typeof parsed.sessionId === 'string' ? parsed.sessionId : undefined,
      messages: restoredMessages,
      selectedKbIds: Array.isArray(parsed.selectedKbIds) ? parsed.selectedKbIds : [],
      activeMessageId: typeof parsed.activeMessageId === 'string' ? parsed.activeMessageId : null,
      highlightedCitationIndex:
        typeof parsed.highlightedCitationIndex === 'number'
          ? parsed.highlightedCitationIndex
          : null,
    }
  } catch {
    return {
      sessionId: undefined,
      messages: [],
      selectedKbIds: [],
      activeMessageId: null,
      highlightedCitationIndex: null,
    }
  }
}

const initial = loadPersistedState()

const sessionId = ref<string | undefined>(initial.sessionId)
const messages = ref<ChatMessage[]>(initial.messages)
const selectedKbIds = ref<number[]>(initial.selectedKbIds)
const activeMessageId = ref<string | null>(initial.activeMessageId)
const highlightedCitationIndex = ref<number | null>(initial.highlightedCitationIndex)
const inputText = ref('')
const isStreaming = ref(false)
let abortController: AbortController | null = null

function persistState() {
  try {
    const payload: PersistedChatState = {
      sessionId: sessionId.value,
      messages: messages.value.map((m) => ({ ...m, streaming: false })),
      selectedKbIds: selectedKbIds.value,
      activeMessageId: activeMessageId.value,
      highlightedCitationIndex: highlightedCitationIndex.value,
    }
    sessionStorage.setItem(STORAGE_KEY, JSON.stringify(payload))
  } catch {
    // 忽略浏览器禁用存储或配额已满导致的写入失败，不影响内存态会话
  }
}

watch(
  [sessionId, messages, selectedKbIds, activeMessageId, highlightedCitationIndex],
  persistState,
  { deep: true },
)

/**
 * 停止当前流式问答请求，同时清理消息上的 streaming 标记。
 */
export function stopChatStreaming() {
  if (abortController) {
    abortController.abort()
    abortController = null
  }
  isStreaming.value = false
  for (const m of messages.value) {
    if (m.streaming) m.streaming = false
  }
}

/**
 * 清空对话历史与本地缓存（用于新会话、退出登录或切换账号，防止跨账号看到他人对话）。
 */
export function clearChatState() {
  stopChatStreaming()
  sessionId.value = undefined
  messages.value = []
  selectedKbIds.value = []
  activeMessageId.value = null
  highlightedCitationIndex.value = null
  inputText.value = ''
  try {
    sessionStorage.removeItem(STORAGE_KEY)
  } catch {
    // 忽略存储清理异常
  }
}

/**
 * 仅开启新会话，保留用户当前已勾选的知识库范围。
 */
export function startNewChatSession() {
  stopChatStreaming()
  sessionId.value = undefined
  messages.value = []
  activeMessageId.value = null
  highlightedCitationIndex.value = null
}

/**
 * 返回全局共享的问答状态（切路由或刷新页面均不丢失，登出自动清空）。
 */
export function useChatStore() {
  return {
    sessionId,
    messages,
    selectedKbIds,
    activeMessageId,
    highlightedCitationIndex,
    inputText,
    isStreaming,
    setAbortController(controller: AbortController | null) {
      abortController = controller
    },
    stopStreaming: stopChatStreaming,
    startNewSession: startNewChatSession,
    clearAll: clearChatState,
  }
}
