<script setup lang="ts">
import { computed, nextTick, onBeforeUnmount, onMounted, ref } from 'vue'
import { kbApi } from '@/api/endpoints'
import { streamChat } from '@/api/sse'
import { ApiError } from '@/api/http'
import { useToast } from '@/stores/toast'
import { useChatStore, type ChatMessage } from '@/stores/chat'
import type { CitationCard, KbResponse } from '@/types/api'
import { renderMarkdownWithCitations } from '@/utils/format'
import DocumentPreviewDrawer, { type PreviewDocTarget } from '@/components/DocumentPreviewDrawer.vue'
import {
  Sparkles,
  Send,
  Square,
  Plus,
  BookOpen,
  Zap,
  ShieldAlert,
  Clock,
  AlertTriangle,
  Database,
  Check,
  ChevronDown,
  Search,
  FileText,
} from 'lucide-vue-next'

const toast = useToast()
const chatStore = useChatStore()

const kbs = ref<KbResponse[]>([])
const loadingKbs = ref(false)
const {
  sessionId,
  messages,
  selectedKbIds,
  activeMessageId,
  highlightedCitationIndex,
  inputText,
  isStreaming,
} = chatStore
const kbMenuOpen = ref(false)
const kbSearchQuery = ref('')
const kbSelectorRef = ref<HTMLDivElement | null>(null)
const previewDoc = ref<PreviewDocTarget | null>(null)

const filteredKbs = computed(() => {
  const q = kbSearchQuery.value.trim().toLowerCase()
  if (!q) return kbs.value
  return kbs.value.filter((kb) => kb.name.toLowerCase().includes(q))
})

const selectedSingleKb = computed(() => {
  if (selectedKbIds.value.length !== 1) return null
  return kbs.value.find((kb) => kb.id === selectedKbIds.value[0]) ?? null
})

function visibilityLabel(visibility: KbResponse['visibility']): string {
  return visibility === 'PUBLIC' ? '公开' : visibility === 'DEPT' ? '部门' : '私有'
}

function handleDocumentClick(event: MouseEvent) {
  if (!kbMenuOpen.value) return
  const el = kbSelectorRef.value
  if (el && !el.contains(event.target as Node)) {
    kbMenuOpen.value = false
  }
}

function handleDocumentKeydown(event: KeyboardEvent) {
  if (event.key === 'Escape' && kbMenuOpen.value) {
    kbMenuOpen.value = false
  }
}

const scrollContainerRef = ref<HTMLDivElement | null>(null)

function openCitationPreview(card: CitationCard) {
  if (!card.documentId) {
    toast.info('旧缓存记录暂不含文档 ID，请重新提问以启用原文预览')
    return
  }
  const lower = card.docTitle.toLowerCase()
  const fileType = lower.endsWith('.pdf') ? 'PDF' : lower.endsWith('.txt') ? 'TXT' : 'MD'
  previewDoc.value = {
    id: card.documentId,
    title: card.docTitle,
    fileType,
    targetChunkId: card.chunkId,
    targetSectionPath: card.sectionPath,
    targetSnippet: card.snippet,
    targetStartLine: card.startLine ?? null,
    targetEndLine: card.endLine ?? null,
  }
}

const starterPrompts = [
  {
    title: '了解核心功能',
    question: '这些文档主要介绍了哪些核心功能或模块？',
  },
  {
    title: '查找流程规范',
    question: '文档中有哪些异常处理、重试或操作规范？',
  },
  {
    title: '提取关键参数',
    question: '列出文档中提到的关键配置参数、限制或阈值',
  },
]

const activeCitations = computed<CitationCard[]>(() => {
  if (activeMessageId.value) {
    const found = messages.value.find((m) => m.id === activeMessageId.value)
    if (found) return found.citations
  }
  for (let i = messages.value.length - 1; i >= 0; i--) {
    if (messages.value[i].role === 'assistant') {
      return messages.value[i].citations
    }
  }
  return []
})

const activeAssistantMessage = computed<ChatMessage | null>(() => {
  if (activeMessageId.value) {
    return messages.value.find((m) => m.id === activeMessageId.value) ?? null
  }
  for (let i = messages.value.length - 1; i >= 0; i--) {
    if (messages.value[i].role === 'assistant') return messages.value[i]
  }
  return null
})

async function loadKbs() {
  loadingKbs.value = true
  try {
    const list = await kbApi.list()
    kbs.value = list
    const validIds = new Set(list.map((k) => k.id))
    // 过滤掉已被删除或当前账号无权访问的历史选中项
    selectedKbIds.value = selectedKbIds.value.filter((id) => validIds.has(id))
    if (selectedKbIds.value.length === 0 && list.length > 0) {
      selectedKbIds.value = list.map((k) => k.id)
    }
  } catch (err) {
    if (err instanceof ApiError) {
      toast.error(err.message, err.code > 0 ? err.code : undefined)
    } else {
      toast.error('加载知识库列表失败')
    }
  } finally {
    loadingKbs.value = false
  }
}

function toggleKb(id: number) {
  const idx = selectedKbIds.value.indexOf(id)
  if (idx === -1) {
    selectedKbIds.value.push(id)
  } else {
    selectedKbIds.value.splice(idx, 1)
  }
}

function selectAllKbs() {
  selectedKbIds.value = kbs.value.map((k) => k.id)
}

function clearKbSelection() {
  selectedKbIds.value = []
}

function startNewSession() {
  chatStore.startNewSession()
}

function stopStreaming() {
  chatStore.stopStreaming()
}

async function scrollToBottom() {
  await nextTick()
  const el = scrollContainerRef.value
  if (el) {
    el.scrollTop = el.scrollHeight
  }
}

async function sendQuestion(preset?: string) {
  const question = (preset ?? inputText.value).trim()
  if (!question || isStreaming.value) return
  if (selectedKbIds.value.length === 0) {
    toast.warning('请至少选择一个知识库作为检索范围')
    return
  }

  if (!preset) {
    inputText.value = ''
  }

  const chosenNames = kbs.value
    .filter((k) => selectedKbIds.value.includes(k.id))
    .map((k) => k.name)

  const userMsg: ChatMessage = {
    id: `u-${Date.now()}`,
    role: 'user',
    content: question,
    citations: [],
    kbNames: chosenNames,
  }

  const assistantMsg: ChatMessage = {
    id: `a-${Date.now() + 1}`,
    role: 'assistant',
    content: '',
    streaming: true,
    citations: [],
  }

  messages.value.push(userMsg, assistantMsg)
  // 取回数组里的响应式 Proxy 引用；直接改原始 assistantMsg 不会触发 computed/视图更新。
  const reactiveAssistant = messages.value[messages.value.length - 1]
  activeMessageId.value = reactiveAssistant.id
  highlightedCitationIndex.value = null
  isStreaming.value = true
  const controller = new AbortController()
  chatStore.setAbortController(controller)
  await scrollToBottom()

  try {
    await streamChat(
      {
        question,
        kbIds: [...selectedKbIds.value],
        sessionId: sessionId.value,
      },
      {
        onMeta(meta) {
          sessionId.value = meta.sessionId
          reactiveAssistant.meta = meta
        },
        onDelta(delta) {
          reactiveAssistant.content += delta.text
          scrollToBottom()
        },
        onCitations(cards) {
          reactiveAssistant.citations = cards
        },
        onDone(done) {
          reactiveAssistant.done = done
          reactiveAssistant.streaming = false
          scrollToBottom()
        },
        onError(err) {
          reactiveAssistant.error = err.message
          reactiveAssistant.streaming = false
          toast.error(err.message)
        },
      },
      controller.signal,
    )
  } catch (err) {
    if (err instanceof ApiError) {
      reactiveAssistant.error = err.message
      toast.error(err.message, err.code > 0 ? err.code : undefined)
    } else if (!(err instanceof DOMException && err.name === 'AbortError')) {
      reactiveAssistant.error = '流式问答中断，请稍后重试'
      toast.error('流式问答中断，请稍后重试')
    }
  } finally {
    reactiveAssistant.streaming = false
    isStreaming.value = false
    chatStore.setAbortController(null)
  }
}

function handleComposerKeydown(e: KeyboardEvent) {
  if (e.key === 'Enter' && !e.shiftKey) {
    e.preventDefault()
    sendQuestion()
  }
}

function handleAnswerClick(msgId: string, event: MouseEvent) {
  const target = event.target as HTMLElement | null
  const chip = target?.closest<HTMLElement>('.citation-chip')
  if (!chip) return
  const index = Number(chip.dataset.citationIndex)
  if (!Number.isNaN(index)) {
    activeMessageId.value = msgId
    highlightedCitationIndex.value = index
    nextTick(() => {
      const cardEl = document.getElementById(`citation-card-${index}`)
      cardEl?.scrollIntoView({ behavior: 'smooth', block: 'nearest' })
    })
  }
}

onMounted(() => {
  loadKbs()
  if (messages.value.length > 0) {
    scrollToBottom()
  }
  document.addEventListener('click', handleDocumentClick)
  document.addEventListener('keydown', handleDocumentKeydown)
})

onBeforeUnmount(() => {
  // 切换路由不中断流式问答，回到对话页可继续查看完整输出。
  document.removeEventListener('click', handleDocumentClick)
  document.removeEventListener('keydown', handleDocumentKeydown)
})
</script>

<template>
  <div class="flex h-full overflow-hidden">
    <!-- Main Chat Column -->
    <div class="flex min-w-0 flex-1 flex-col overflow-hidden bg-[#F7F8FA]">
      <!-- Top Bar: KB Selector + Session Info -->
      <header class="border-b border-[#E5E7EB] bg-white px-5 py-3">
        <div class="flex flex-wrap items-center justify-between gap-3">
          <div class="flex min-w-0 flex-1 items-center gap-2">
            <span class="shrink-0 text-xs font-medium text-slate-500">检索范围</span>
            <div v-if="loadingKbs" class="h-6 w-48 animate-pulse rounded-md bg-slate-100" />
            <div v-else-if="kbs.length === 0" class="flex items-center gap-2 text-xs text-slate-500">
              <span>暂无可用知识库</span>
              <router-link to="/kbs" class="font-medium text-[#4F46E5] hover:underline">
                去创建 →
              </router-link>
            </div>
            <div v-else ref="kbSelectorRef" class="relative">
              <button
                type="button"
                class="inline-flex h-8 items-center gap-2 rounded-lg border border-[#E5E7EB] bg-white px-3 text-xs font-medium text-slate-700 shadow-sm transition hover:border-indigo-300 hover:bg-indigo-50/30"
                :class="kbMenuOpen && 'border-[#4F46E5] ring-2 ring-indigo-500/15'"
                @click="kbMenuOpen = !kbMenuOpen"
              >
                <Database class="h-3.5 w-3.5 text-[#4F46E5]" />
                <template v-if="selectedKbIds.length === 0">
                  <span class="text-slate-400">请选择知识库</span>
                </template>
                <template v-else-if="selectedSingleKb">
                  <span class="max-w-[180px] truncate">{{ selectedSingleKb.name }}</span>
                  <span class="rounded bg-slate-100 px-1.5 py-0.5 text-[10px] text-slate-500">
                    {{ visibilityLabel(selectedSingleKb.visibility) }}
                  </span>
                </template>
                <template v-else>
                  <span>已选 {{ selectedKbIds.length }} / {{ kbs.length }} 个知识库</span>
                </template>
                <ChevronDown
                  :class="['h-3.5 w-3.5 text-slate-400 transition', kbMenuOpen && 'rotate-180']"
                />
              </button>

              <!-- Multi-select KB Popover -->
              <div
                v-if="kbMenuOpen"
                class="absolute left-0 top-full z-30 mt-2 w-80 overflow-hidden rounded-xl border border-[#E5E7EB] bg-white shadow-xl"
              >
                <div class="border-b border-[#E5E7EB] p-2.5">
                  <div class="relative">
                    <Search class="pointer-events-none absolute left-2.5 top-1/2 h-3.5 w-3.5 -translate-y-1/2 text-slate-400" />
                    <input
                      v-model="kbSearchQuery"
                      type="text"
                      placeholder="搜索知识库名称..."
                      class="w-full rounded-lg border border-[#E5E7EB] bg-[#F7F8FA] py-1.5 pl-8 pr-2.5 text-xs outline-none transition focus:border-[#4F46E5] focus:bg-white"
                    />
                  </div>
                  <div class="mt-2 flex items-center justify-between px-0.5 text-[11px]">
                    <span class="text-slate-400">已选 {{ selectedKbIds.length }} / {{ kbs.length }}</span>
                    <div class="flex items-center gap-2.5">
                      <button
                        type="button"
                        class="font-medium text-[#4F46E5] hover:underline"
                        @click="selectAllKbs"
                      >
                        全选
                      </button>
                      <button
                        type="button"
                        class="text-slate-500 hover:text-slate-700 hover:underline"
                        @click="clearKbSelection"
                      >
                        清空
                      </button>
                    </div>
                  </div>
                </div>

                <div class="max-h-64 overflow-y-auto p-1.5">
                  <div
                    v-if="filteredKbs.length === 0"
                    class="py-6 text-center text-xs text-slate-400"
                  >
                    未找到匹配的知识库
                  </div>
                  <button
                    v-for="kb in filteredKbs"
                    :key="kb.id"
                    type="button"
                    class="flex w-full items-center gap-2.5 rounded-lg px-2.5 py-2 text-left text-xs transition hover:bg-slate-50"
                    :title="`cache_ver v${kb.cacheVer}`"
                    @click="toggleKb(kb.id)"
                  >
                    <span
                      :class="[
                        'flex h-4 w-4 shrink-0 items-center justify-center rounded border transition',
                        selectedKbIds.includes(kb.id)
                          ? 'border-[#4F46E5] bg-[#4F46E5] text-white'
                          : 'border-slate-300 bg-white',
                      ]"
                    >
                      <Check v-if="selectedKbIds.includes(kb.id)" class="h-3 w-3" />
                    </span>
                    <span class="min-w-0 flex-1 truncate font-medium text-slate-700">
                      {{ kb.name }}
                    </span>
                    <span class="shrink-0 rounded bg-slate-100 px-1.5 py-0.5 text-[10px] text-slate-500">
                      {{ visibilityLabel(kb.visibility) }}
                    </span>
                  </button>
                </div>
              </div>
            </div>
          </div>

          <div class="flex shrink-0 items-center gap-2">
            <span
              v-if="sessionId"
              class="hidden rounded-md border border-[#E5E7EB] bg-[#F7F8FA] px-2 py-1 font-mono text-[11px] text-slate-500 lg:inline-block"
              :title="sessionId"
            >
              {{ sessionId.slice(0, 14) }}
            </span>
            <button
              type="button"
              class="inline-flex items-center gap-1 rounded-lg border border-[#E5E7EB] bg-white px-2.5 py-1.5 text-xs font-medium text-slate-700 transition hover:bg-slate-50"
              @click="startNewSession"
            >
              <Plus class="h-3.5 w-3.5" />
              <span>新会话</span>
            </button>
          </div>
        </div>
      </header>

      <!-- Message Stream -->
      <div ref="scrollContainerRef" class="flex-1 overflow-y-auto px-5 py-6">
        <div class="mx-auto max-w-3xl">
          <!-- Empty State -->
          <div v-if="messages.length === 0" class="flex flex-col items-center py-14 text-center">
            <div
              class="mb-4 flex h-12 w-12 items-center justify-center rounded-2xl bg-indigo-50 text-[#4F46E5]"
            >
              <Sparkles class="h-6 w-6" />
            </div>
            <h2 class="text-xl font-semibold tracking-tight text-slate-900">基于你的知识库提问</h2>
            <p class="mt-2 max-w-lg text-sm leading-6 text-slate-500">
              所有回答均基于所选文档生成并标注来源，未找到依据时不会编造。
            </p>

            <div class="mt-8 grid w-full gap-3 sm:grid-cols-3">
              <button
                v-for="item in starterPrompts"
                :key="item.title"
                type="button"
                class="group rounded-xl border border-[#E5E7EB] bg-white p-4 text-left transition hover:border-indigo-300 hover:bg-indigo-50/20 hover:shadow-sm"
                @click="sendQuestion(item.question)"
              >
                <div class="text-xs font-semibold text-slate-800 group-hover:text-[#4F46E5]">
                  {{ item.title }}
                </div>
                <div class="mt-1.5 text-xs leading-5 text-slate-500">
                  {{ item.question }}
                </div>
              </button>
            </div>
          </div>

          <!-- Messages -->
          <div v-else class="space-y-6">
            <template v-for="msg in messages" :key="msg.id">
              <!-- User Message -->
              <div v-if="msg.role === 'user'" class="flex justify-end">
                <div class="max-w-[82%] rounded-2xl rounded-tr-sm bg-[#4F46E5] px-4 py-3 text-sm leading-6 text-white shadow-sm">
                  <div class="whitespace-pre-wrap">{{ msg.content }}</div>
                  <div v-if="msg.kbNames?.length" class="mt-1.5 flex flex-wrap gap-1 opacity-80">
                    <span
                      v-for="name in msg.kbNames"
                      :key="name"
                      class="rounded bg-white/15 px-1.5 py-0.5 text-[10px]"
                    >
                      {{ name }}
                    </span>
                  </div>
                </div>
              </div>

              <!-- Assistant Message -->
              <div
                v-else
                :class="[
                  'rounded-2xl border bg-white p-5 shadow-sm shadow-slate-900/[0.02] transition',
                  activeMessageId === msg.id ? 'border-indigo-200' : 'border-[#E5E7EB]',
                ]"
                @click="activeMessageId = msg.id"
              >
                <!-- Header Telemetry -->
                <div class="mb-3 flex flex-wrap items-center justify-between gap-2 border-b border-[#E5E7EB]/80 pb-2.5">
                  <div class="flex items-center gap-2">
                    <span class="flex h-6 w-6 items-center justify-center rounded-md bg-indigo-50 text-[#4F46E5]">
                      <Sparkles class="h-3.5 w-3.5" />
                    </span>
                    <span class="text-xs font-semibold text-slate-800">DocPilot</span>

                    <span
                      v-if="msg.streaming"
                      class="inline-flex items-center gap-1.5 rounded-full bg-indigo-50 px-2 py-0.5 text-[11px] font-medium text-[#4F46E5]"
                    >
                      <span class="h-1.5 w-1.5 animate-pulse rounded-full bg-[#4F46E5]" />
                      生成中
                    </span>

                    <span
                      v-if="msg.meta?.cacheHit"
                      class="inline-flex items-center gap-1 rounded-full border border-emerald-200 bg-emerald-50 px-2 py-0.5 font-mono text-[10px] font-medium text-emerald-700"
                    >
                      <Zap class="h-3 w-3" />
                      CACHE HIT
                    </span>

                    <span
                      v-if="msg.meta?.refused"
                      class="inline-flex items-center gap-1 rounded-full border border-amber-200 bg-amber-50 px-2 py-0.5 text-[11px] font-medium text-amber-700"
                    >
                      <ShieldAlert class="h-3 w-3" />
                      依据不足·短路拒答
                    </span>
                  </div>

                  <div class="flex flex-wrap items-center gap-2 font-mono text-[11px] text-slate-400">
                    <span
                      v-if="msg.done"
                      class="inline-flex items-center gap-1 rounded bg-[#F7F8FA] px-1.5 py-0.5 text-slate-600"
                    >
                      <Clock class="h-3 w-3 text-slate-400" />
                      {{ msg.done.latencyMs }} ms
                    </span>
                    <span
                      v-if="msg.citations.length > 0"
                      class="inline-flex items-center gap-1 rounded bg-indigo-50 px-1.5 py-0.5 text-[#4F46E5]"
                    >
                      <BookOpen class="h-3 w-3" />
                      {{ msg.citations.length }} 条引用
                    </span>
                  </div>
                </div>

                <!-- Answer Content -->
                <div
                  v-if="msg.content"
                  class="prose-chat"
                  v-html="renderMarkdownWithCitations(msg.content)"
                  @click="handleAnswerClick(msg.id, $event)"
                />
                <div v-else-if="msg.streaming" class="flex items-center gap-2 py-2 text-xs text-slate-400">
                  <span class="h-2 w-2 animate-bounce rounded-full bg-indigo-400" />
                  <span>正在检索相关切片并生成回答...</span>
                </div>

                <!-- Error -->
                <div
                  v-if="msg.error"
                  class="mt-3 rounded-lg border border-rose-200 bg-rose-50 px-3 py-2 text-xs text-rose-700"
                >
                  {{ msg.error }}
                </div>

                <!-- Verification Warnings -->
                <div
                  v-if="
                    msg.done &&
                    (msg.done.invalidCitationsRemoved > 0 || msg.done.unverifiedTokens.length > 0)
                  "
                  class="mt-4 flex flex-wrap items-center gap-2 border-t border-[#E5E7EB]/80 pt-3 text-xs"
                >
                  <span
                    v-if="msg.done.invalidCitationsRemoved > 0"
                    class="inline-flex items-center gap-1 rounded-md border border-amber-200 bg-amber-50 px-2 py-1 font-mono text-[11px] text-amber-800"
                  >
                    <AlertTriangle class="h-3 w-3" />
                    已过滤 {{ msg.done.invalidCitationsRemoved }} 个非法引用
                  </span>
                  <span
                    v-if="msg.done.unverifiedTokens.length > 0"
                    class="inline-flex items-center gap-1 rounded-md border border-amber-200 bg-amber-50 px-2 py-1 text-[11px] text-amber-800"
                  >
                    <AlertTriangle class="h-3 w-3 shrink-0" />
                    <span>未核实数值/标识：</span>
                    <span class="font-mono font-medium">
                      {{ msg.done.unverifiedTokens.join(', ') }}
                    </span>
                  </span>
                </div>
              </div>
            </template>
          </div>
        </div>
      </div>

      <!-- Bottom Composer -->
      <div class="border-t border-[#E5E7EB] bg-white px-5 py-4">
        <div class="mx-auto max-w-3xl">
          <div
            class="flex items-end gap-2 rounded-2xl border border-[#E5E7EB] bg-[#F7F8FA]/70 p-2 transition focus-within:border-[#4F46E5] focus-within:bg-white focus-within:ring-2 focus-within:ring-indigo-500/15"
          >
            <textarea
              v-model="inputText"
              rows="2"
              :disabled="isStreaming"
              placeholder="输入问题，按 Enter 发送，Shift + Enter 换行..."
              class="max-h-36 min-h-[44px] flex-1 resize-none bg-transparent px-2.5 py-1.5 text-sm text-slate-900 outline-none placeholder:text-slate-400"
              @keydown="handleComposerKeydown"
            />
            <button
              v-if="isStreaming"
              type="button"
              class="inline-flex h-9 items-center gap-1.5 rounded-xl bg-rose-600 px-3.5 text-xs font-medium text-white transition hover:bg-rose-700"
              @click="stopStreaming"
            >
              <Square class="h-3.5 w-3.5 fill-current" />
              <span>停止</span>
            </button>
            <button
              v-else
              type="button"
              :disabled="!inputText.trim() || selectedKbIds.length === 0"
              class="inline-flex h-9 items-center gap-1.5 rounded-xl bg-[#4F46E5] px-4 text-xs font-medium text-white transition hover:bg-[#4338CA] disabled:cursor-not-allowed disabled:opacity-45"
              @click="sendQuestion()"
            >
              <Send class="h-3.5 w-3.5" />
              <span>发送</span>
            </button>
          </div>
          <div class="mt-2 flex items-center justify-between text-[11px] text-slate-400">
            <span>已选 {{ selectedKbIds.length }} 个知识库 · 仅检索当前角色与部门有权访问的文档</span>
            <span class="font-mono">POST /api/chat/stream (SSE)</span>
          </div>
        </div>
      </div>
    </div>

    <!-- Right Panel: Citations / Sources -->
    <aside class="hidden w-80 shrink-0 flex-col border-l border-[#E5E7EB] bg-white xl:flex">
      <div class="flex h-14 items-center justify-between border-b border-[#E5E7EB] px-4">
        <div class="flex items-center gap-2">
          <BookOpen class="h-4 w-4 text-[#4F46E5]" />
          <h3 class="text-sm font-semibold text-slate-900">引用来源</h3>
        </div>
        <span class="rounded-full bg-slate-100 px-2 py-0.5 font-mono text-[11px] text-slate-600">
          {{ activeCitations.length }}
        </span>
      </div>

      <div class="flex-1 overflow-y-auto p-3.5">
        <div v-if="activeCitations.length === 0" class="flex flex-col items-center py-16 text-center">
          <Database class="mb-2.5 h-8 w-8 text-slate-300" />
          <p class="text-xs font-medium text-slate-600">
            {{ activeAssistantMessage?.meta?.refused ? '本次回答已拒答，无引用来源' : '暂无引用来源' }}
          </p>
          <p class="mt-1 px-4 text-[11px] text-slate-400">
            发送问题后，经白名单核验通过的切片证据将展示在此处，点击正文中的 [n] 可快速定位。
          </p>
        </div>

        <div v-else class="space-y-3">
          <div
            v-for="card in activeCitations"
            :id="`citation-card-${card.index}`"
            :key="`${card.index}-${card.chunkId}`"
            :class="[
              'rounded-xl border p-3.5 transition',
              highlightedCitationIndex === card.index
                ? 'border-[#4F46E5] bg-indigo-50/40 ring-2 ring-indigo-500/15'
                : 'border-[#E5E7EB] bg-[#F7F8FA]/50 hover:border-slate-300',
            ]"
            @click="highlightedCitationIndex = card.index"
          >
            <div class="flex items-start justify-between gap-2">
              <div class="flex min-w-0 items-center gap-2">
                <span
                  class="inline-flex h-5 min-w-[20px] shrink-0 items-center justify-center rounded bg-[#4F46E5] px-1 font-mono text-[11px] font-semibold text-white"
                >
                  {{ card.index }}
                </span>
                <div class="truncate text-xs font-semibold text-slate-800" :title="card.docTitle">
                  {{ card.docTitle }}
                </div>
              </div>
              <span class="shrink-0 font-mono text-[10px] text-slate-400">#{{ card.chunkId }}</span>
            </div>

            <div
              v-if="card.sectionPath"
              class="mt-1.5 flex items-center gap-1 truncate text-[11px] text-indigo-600"
              :title="card.sectionPath"
            >
              <FileText class="h-3 w-3 shrink-0" />
              <span class="truncate">{{ card.sectionPath }}</span>
            </div>

            <p class="mt-2 whitespace-pre-wrap text-xs leading-5 text-slate-600">
              {{ card.snippet }}
            </p>
            <div v-if="card.documentId" class="mt-2.5 flex justify-end border-t border-[#E5E7EB]/70 pt-2">
              <button
                type="button"
                class="inline-flex items-center gap-1 text-[11px] font-medium text-[#4F46E5] transition hover:text-[#4338CA] hover:underline"
                @click.stop="openCitationPreview(card)"
              >
                <span>查看原文与切片 →</span>
              </button>
            </div>
          </div>
        </div>
      </div>
    </aside>

    <DocumentPreviewDrawer :doc="previewDoc" @close="previewDoc = null" />
  </div>
</template>
