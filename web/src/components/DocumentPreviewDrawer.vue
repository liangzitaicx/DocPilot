<script setup lang="ts">
import { computed, nextTick, ref, watch } from 'vue'
import { documentApi } from '@/api/endpoints'
import { ApiError } from '@/api/http'
import { useToast } from '@/stores/toast'
import type {
  DocumentChunkResponse,
  DocumentContentResponse,
} from '@/types/api'
import { formatBytes, renderPlainMarkdown } from '@/utils/format'
import {
  X,
  FileText,
  Layers,
  Loader2,
  Code2,
  Eye,
  Copy,
  Check,
  AlertCircle,
} from 'lucide-vue-next'

export interface PreviewDocTarget {
  id: number
  title: string
  fileType: 'MD' | 'TXT' | 'PDF'
  fileSize?: number
  chunkCount?: number
  /** 从聊天引用卡片打开时传入，用于自动定位并高亮命中切片与原文段落。 */
  targetChunkId?: number
  targetSectionPath?: string | null
  targetSnippet?: string
  targetStartLine?: number | null
  targetEndLine?: number | null
}

const props = defineProps<{
  doc: PreviewDocTarget | null
}>()

const emit = defineEmits<{
  close: []
}>()

const toast = useToast()

const activeTab = ref<'content' | 'chunks'>('content')
const viewMode = ref<'rendered' | 'raw'>('rendered')

const loadingContent = ref(false)
const contentData = ref<DocumentContentResponse | null>(null)
const contentError = ref<string | null>(null)

const loadingChunks = ref(false)
const chunks = ref<DocumentChunkResponse[]>([])
const chunksError = ref<string | null>(null)

const contentLines = computed(() => {
  if (!contentData.value?.content) return []
  return contentData.value.content.replace(/\r\n/g, '\n').replace(/\r/g, '\n').split('\n')
})

function isLineHighlighted(lineNo: number): boolean {
  const start = props.doc?.targetStartLine
  const end = props.doc?.targetEndLine
  return Boolean(start != null && end != null && lineNo >= start && lineNo <= end)
}

async function scrollToTargetRawLine() {
  const start = props.doc?.targetStartLine
  if (!start || activeTab.value !== 'content' || viewMode.value !== 'raw') return
  await nextTick()
  const el = document.getElementById(`preview-line-${start}`)
  el?.scrollIntoView({ behavior: 'smooth', block: 'center' })
}

const copied = ref(false)
const contentContainerRef = ref<HTMLElement | null>(null)
const hasHighlightedMatch = ref(false)
// 递增请求序号，防止快速切换文档时先发起的慢响应覆盖新文档的预览状态。
let contentRequestSeq = 0
let chunksRequestSeq = 0

const renderedHtml = computed(() => {
  if (!contentData.value || !contentData.value.previewable) return ''
  if (contentData.value.fileType === 'MD') {
    return renderPlainMarkdown(contentData.value.content)
  }
  return ''
})

/**
 * 从引用摘要中剥离 `[文档名 > 章节]` 前缀和常见 Markdown 符号，提取用于原文定位的候选短语。
 */
function extractLocateCandidates(snippet?: string): string[] {
  if (!snippet) return []
  const withoutHeader = snippet.replace(/^\[[^\]]+\]\s*\n?/, '')
  const lines = withoutHeader
    .split('\n')
    .map((line) =>
      line
        .replace(/^#{1,6}\s+/, '')
        .replace(/^[-*+]\s+/, '')
        .replace(/[*_`~>|]/g, '')
        .replace(/\s+/g, ' ')
        .trim(),
    )
    .filter((line) => line.length >= 6)

  const candidates: string[] = []
  for (const line of lines) {
    if (line.length >= 16) candidates.push(line.slice(0, 28))
    if (line.length >= 8) candidates.push(line.slice(0, 14))
    candidates.push(line.slice(0, 10))
  }
  return [...new Set(candidates)]
}

/**
 * 清除上一次定位留下的高亮标记。
 */
function clearContentHighlights(container: HTMLElement) {
  container.querySelectorAll('mark[data-docpilot-hl]').forEach((mark) => {
    const parent = mark.parentNode
    if (parent) {
      parent.replaceChild(document.createTextNode(mark.textContent || ''), mark)
      parent.normalize()
    }
  })
  container.querySelectorAll('[data-docpilot-heading-hl]').forEach((el) => {
    el.classList.remove(
      'bg-amber-100/80',
      'bg-amber-50/80',
      'border-l-4',
      'border-amber-400',
      'pl-3',
      'py-1',
      'rounded-r-md',
      'rounded-md',
      'px-1.5',
      '-mx-1.5',
    )
    el.removeAttribute('data-docpilot-heading-hl')
  })
  hasHighlightedMatch.value = false
}

/**
 * 在已渲染的原文 DOM 中定位引用所属的章节块，并施加整块琥珀黄左竖条高亮与平滑滚动。
 *
 * <p>优先按 {@code sectionPath} 精确锁定章节范围，避免使用过短的公共前缀
 * （如 {@code src/main/java/com/...}）在全文搜索时误命中其他章节。
 */
async function highlightAndScrollContent() {
  const doc = props.doc
  if (!doc || activeTab.value !== 'content') return
  await nextTick()
  const container = contentContainerRef.value
  if (!container) return
  clearContentHighlights(container)

  if (!doc.targetChunkId && !doc.targetSnippet && !doc.targetSectionPath) return

  // 1. 优先按 sectionPath 末尾章节标题锁定整段内容（从该标题直到下一个同级或更高级标题）
  if (doc.targetSectionPath) {
    const normalizeHeading = (s: string) => s.replace(/[`*_~]/g, '').replace(/\s+/g, ' ').trim().toLowerCase()
    const segments = doc.targetSectionPath.split('>').map((s) => s.trim()).filter(Boolean)
    const leaf = normalizeHeading(segments[segments.length - 1] ?? '')
    if (leaf) {
      const headings = Array.from(container.querySelectorAll('h1, h2, h3, h4, h5, h6'))
      const matched = headings.find((h) => normalizeHeading(h.textContent || '').includes(leaf))
      if (matched) {
        const level = Number(matched.tagName.slice(1))
        matched.setAttribute('data-docpilot-heading-hl', 'true')
        matched.classList.add('bg-amber-100/80', 'border-l-4', 'border-amber-400', 'pl-3', 'py-1', 'rounded-r-md')

        let sibling = matched.nextElementSibling
        while (sibling) {
          if (/^H[1-6]$/.test(sibling.tagName) && Number(sibling.tagName.slice(1)) <= level) {
            break
          }
          sibling.setAttribute('data-docpilot-heading-hl', 'true')
          sibling.classList.add('bg-amber-50/80', 'border-l-4', 'border-amber-400', 'pl-3', 'py-1', 'rounded-r-md')
          sibling = sibling.nextElementSibling
        }

        hasHighlightedMatch.value = true
        matched.scrollIntoView({ behavior: 'smooth', block: 'center' })
        return
      }
    }
  }

  // 2. 仅在无章节标题（如纯 TXT / 无标题文档）时，用清洗后的完整短语回退高亮所在段落块
  const candidates = extractLocateCandidates(doc.targetSnippet)
  for (const phrase of candidates) {
    const needle = phrase.toLowerCase()
    const walker = document.createTreeWalker(container, NodeFilter.SHOW_TEXT)
    let node: Node | null = walker.nextNode()
    while (node) {
      const text = node.textContent || ''
      if (text.toLowerCase().includes(needle) && node.parentElement) {
        const block =
          node.parentElement.closest('p, li, pre, blockquote') ?? node.parentElement
        block.setAttribute('data-docpilot-heading-hl', 'true')
        block.classList.add('bg-amber-50/80', 'border-l-4', 'border-amber-400', 'pl-3', 'py-1', 'rounded-r-md')
        hasHighlightedMatch.value = true
        block.scrollIntoView({ behavior: 'smooth', block: 'center' })
        return
      }
      node = walker.nextNode()
    }
  }
}

/**
 * 滚动并高亮切片列表中命中的目标切片卡片。
 */
async function scrollToTargetChunk() {
  const targetId = props.doc?.targetChunkId
  if (!targetId || activeTab.value !== 'chunks') return
  await nextTick()
  const el = document.getElementById(`preview-chunk-${targetId}`)
  el?.scrollIntoView({ behavior: 'smooth', block: 'center' })
}

/**
 * 加载文档原文内容；切换文档时同步重置视图与错误状态。
 */
async function loadContent(docId: number) {
  const seq = ++contentRequestSeq
  loadingContent.value = true
  contentError.value = null
  contentData.value = null
  try {
    const res = await documentApi.content(docId)
    if (seq !== contentRequestSeq) return
    contentData.value = res
  } catch (err) {
    if (seq !== contentRequestSeq) return
    contentError.value = err instanceof ApiError ? err.message : '加载文档原文失败'
  } finally {
    if (seq === contentRequestSeq) {
      loadingContent.value = false
    }
  }
  if (seq === contentRequestSeq && contentData.value?.previewable) {
    if (viewMode.value === 'raw' && props.doc?.targetStartLine) {
      await scrollToTargetRawLine()
    } else {
      await highlightAndScrollContent()
    }
  }
}

/**
 * 加载文档切分后的全部切片（不包含 1024 维向量数组）。
 */
async function loadChunks(docId: number) {
  const seq = ++chunksRequestSeq
  loadingChunks.value = true
  chunksError.value = null
  chunks.value = []
  try {
    const res = await documentApi.chunks(docId)
    if (seq !== chunksRequestSeq) return
    chunks.value = res
  } catch (err) {
    if (seq !== chunksRequestSeq) return
    chunksError.value = err instanceof ApiError ? err.message : '加载切片列表失败'
  } finally {
    if (seq === chunksRequestSeq) {
      loadingChunks.value = false
    }
  }
  if (seq === chunksRequestSeq && chunks.value.length > 0) {
    await scrollToTargetChunk()
  }
}

async function copyContent() {
  if (!contentData.value?.content) return
  try {
    await navigator.clipboard.writeText(contentData.value.content)
    copied.value = true
    toast.success('已复制原文内容')
    setTimeout(() => {
      copied.value = false
    }, 1500)
  } catch {
    toast.error('复制失败，请手动选择文本')
  }
}

watch(
  () => props.doc,
  (nextDoc) => {
    if (!nextDoc) return
    hasHighlightedMatch.value = false
    // 默认打开「原文预览」排版界面，PDF 因无排版预览仍默认显示切片
    activeTab.value = nextDoc.fileType === 'PDF' ? 'chunks' : 'content'
    viewMode.value = 'rendered'
    loadContent(nextDoc.id)
    loadChunks(nextDoc.id)
  },
  { immediate: true },
)

watch([activeTab, viewMode], () => {
  if (activeTab.value === 'content' && contentData.value?.previewable) {
    if (viewMode.value === 'raw' && props.doc?.targetStartLine) {
      scrollToTargetRawLine()
    } else {
      highlightAndScrollContent()
    }
  } else if (activeTab.value === 'chunks' && chunks.value.length > 0) {
    scrollToTargetChunk()
  }
})
</script>

<template>
  <Teleport to="body">
    <div
      v-if="doc"
      class="fixed inset-0 z-50 flex justify-end bg-slate-900/30 backdrop-blur-[1px]"
      @click.self="emit('close')"
    >
      <aside
        class="flex h-full w-full max-w-2xl flex-col border-l border-[#E5E7EB] bg-white shadow-2xl"
      >
        <!-- Header -->
        <div class="flex items-start justify-between gap-4 border-b border-[#E5E7EB] px-6 py-4">
          <div class="min-w-0">
            <div class="flex items-center gap-2">
              <span
                class="rounded border border-[#E5E7EB] bg-[#F7F8FA] px-1.5 py-0.5 font-mono text-[10px] font-semibold text-slate-600"
              >
                {{ doc.fileType }}
              </span>
              <h2 class="truncate text-sm font-semibold text-slate-900">{{ doc.title }}</h2>
            </div>
            <p class="mt-1 flex flex-wrap items-center gap-1.5 font-mono text-[11px] text-slate-400">
              <span>#{{ doc.id }}</span>
              <template v-if="doc.fileSize != null"><span>· {{ formatBytes(doc.fileSize) }}</span></template>
              <span>· {{ chunks.length || doc.chunkCount || 0 }} 个切片</span>
              <span
                v-if="doc.targetStartLine != null && doc.targetEndLine != null"
                class="rounded bg-amber-100 px-1.5 py-0.5 text-[10px] font-semibold text-amber-800"
              >
                L{{ doc.targetStartLine }}–L{{ doc.targetEndLine }}
              </span>
            </p>
          </div>
          <button
            type="button"
            class="rounded-lg p-1.5 text-slate-400 transition hover:bg-slate-100 hover:text-slate-600"
            title="关闭预览"
            @click="emit('close')"
          >
            <X class="h-4 w-4" />
          </button>
        </div>

        <!-- Tabs -->
        <div class="flex items-center justify-between border-b border-[#E5E7EB] bg-[#F7F8FA] px-6">
          <div class="flex items-center gap-1">
            <button
              type="button"
              :class="[
                'inline-flex items-center gap-1.5 border-b-2 px-3 py-2.5 text-xs font-medium transition',
                activeTab === 'content'
                  ? 'border-[#4F46E5] text-[#4F46E5]'
                  : 'border-transparent text-slate-500 hover:text-slate-700',
              ]"
              @click="activeTab = 'content'"
            >
              <FileText class="h-3.5 w-3.5" />
              <span>原文预览</span>
            </button>
            <button
              type="button"
              :class="[
                'inline-flex items-center gap-1.5 border-b-2 px-3 py-2.5 text-xs font-medium transition',
                activeTab === 'chunks'
                  ? 'border-[#4F46E5] text-[#4F46E5]'
                  : 'border-transparent text-slate-500 hover:text-slate-700',
              ]"
              @click="activeTab = 'chunks'"
            >
              <Layers class="h-3.5 w-3.5" />
              <span>切片列表</span>
              <span class="rounded-full bg-slate-200/80 px-1.5 py-0.5 font-mono text-[10px] text-slate-600">
                {{ chunks.length || doc.chunkCount || 0 }}
              </span>
            </button>
          </div>

          <div v-if="activeTab === 'content' && contentData?.previewable" class="flex items-center gap-1.5">
            <button
              v-if="contentData.fileType === 'MD'"
              type="button"
              class="inline-flex items-center gap-1 rounded-md border border-[#E5E7EB] bg-white px-2 py-1 text-[11px] font-medium text-slate-600 transition hover:bg-slate-50"
              @click="viewMode = viewMode === 'rendered' ? 'raw' : 'rendered'"
            >
              <component :is="viewMode === 'rendered' ? Code2 : Eye" class="h-3 w-3" />
              <span>{{ viewMode === 'rendered' ? '源码' : '排版' }}</span>
            </button>
            <button
              type="button"
              class="inline-flex items-center gap-1 rounded-md border border-[#E5E7EB] bg-white px-2 py-1 text-[11px] font-medium text-slate-600 transition hover:bg-slate-50"
              @click="copyContent"
            >
              <component :is="copied ? Check : Copy" class="h-3 w-3" />
              <span>{{ copied ? '已复制' : '复制' }}</span>
            </button>
          </div>
        </div>

        <!-- Body -->
        <div class="flex-1 overflow-y-auto px-6 py-5">
          <!-- Tab 1: Content -->
          <template v-if="activeTab === 'content'">
            <div v-if="loadingContent" class="flex items-center justify-center py-20 text-xs text-slate-400">
              <Loader2 class="mr-2 h-4 w-4 animate-spin" />
              <span>正在加载文档原文...</span>
            </div>
            <div
              v-else-if="contentError"
              class="flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-xs text-rose-700"
            >
              <AlertCircle class="h-4 w-4 shrink-0" />
              <span>{{ contentError }}</span>
            </div>
            <div
              v-else-if="contentData && !contentData.previewable"
              class="rounded-xl border border-amber-200 bg-amber-50 px-4 py-3 text-xs leading-6 text-amber-800"
            >
              {{ contentData.content }}
            </div>
            <div
              v-else-if="contentData && contentData.fileType === 'MD' && viewMode === 'rendered'"
              ref="contentContainerRef"
              class="markdown-body text-sm leading-7 text-slate-700"
              v-html="renderedHtml"
            />
            <div
              v-else-if="contentData"
              ref="contentContainerRef"
              class="overflow-x-auto rounded-xl border border-[#E5E7EB] bg-[#F7F8FA] py-2 font-mono text-xs leading-6"
            >
              <div
                v-for="(line, idx) in contentLines"
                :id="`preview-line-${idx + 1}`"
                :key="idx"
                :class="[
                  'flex px-3',
                  isLineHighlighted(idx + 1)
                    ? 'border-l-4 border-amber-400 bg-amber-100/80 text-slate-900'
                    : 'border-l-4 border-transparent text-slate-700',
                ]"
              >
                <span class="mr-4 w-9 shrink-0 select-none text-right text-[11px] text-slate-400">
                  {{ idx + 1 }}
                </span>
                <span class="whitespace-pre-wrap break-words">{{ line || ' ' }}</span>
              </div>
            </div>
          </template>

          <!-- Tab 2: Chunks -->
          <template v-else>
            <div v-if="loadingChunks" class="flex items-center justify-center py-20 text-xs text-slate-400">
              <Loader2 class="mr-2 h-4 w-4 animate-spin" />
              <span>正在加载切片列表...</span>
            </div>
            <div
              v-else-if="chunksError"
              class="flex items-center gap-2 rounded-xl border border-rose-200 bg-rose-50 px-4 py-3 text-xs text-rose-700"
            >
              <AlertCircle class="h-4 w-4 shrink-0" />
              <span>{{ chunksError }}</span>
            </div>
            <div
              v-else-if="chunks.length === 0"
              class="rounded-xl border border-dashed border-[#E5E7EB] py-16 text-center text-xs text-slate-400"
            >
              暂无已入库切片（文档可能仍在解析或处理失败）
            </div>
            <div v-else class="space-y-3">
              <div
                v-for="chunk in chunks"
                :id="`preview-chunk-${chunk.id}`"
                :key="chunk.id"
                :class="[
                  'rounded-xl border p-4 transition',
                  doc.targetChunkId === chunk.id
                    ? 'border-amber-400 bg-amber-50/70 ring-2 ring-amber-300/40'
                    : 'border-[#E5E7EB] bg-[#F7F8FA] hover:border-indigo-200',
                ]"
              >
                <div class="mb-2 flex flex-wrap items-center justify-between gap-2">
                  <div class="flex items-center gap-2">
                    <span
                      :class="[
                        'rounded px-1.5 py-0.5 font-mono text-[11px] font-semibold',
                        doc.targetChunkId === chunk.id
                          ? 'bg-amber-200/80 text-amber-900'
                          : 'bg-indigo-50 text-[#4F46E5]',
                      ]"
                    >
                      #{{ chunk.chunkIndex }}
                    </span>
                    <span
                      v-if="doc.targetChunkId === chunk.id"
                      class="rounded-full bg-amber-200/70 px-2 py-0.5 text-[10px] font-semibold text-amber-900"
                    >
                      命中引用
                    </span>
                    <span class="truncate text-xs font-medium text-slate-700">
                      {{ chunk.sectionPath || '正文' }}
                    </span>
                  </div>
                  <span class="font-mono text-[11px] text-slate-400">
                    <template v-if="chunk.startLine != null && chunk.endLine != null">
                      L{{ chunk.startLine }}–L{{ chunk.endLine }} ·
                    </template>
                    ~{{ chunk.tokenCount }} tokens · {{ chunk.content.length }} chars
                  </span>
                </div>
                <pre
                  class="whitespace-pre-wrap break-words font-mono text-xs leading-6 text-slate-600"
                >{{ chunk.content }}</pre>
              </div>
            </div>
          </template>
        </div>
      </aside>
    </div>
  </Teleport>
</template>
