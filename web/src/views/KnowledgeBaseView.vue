<script setup lang="ts">
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { documentApi, kbApi } from '@/api/endpoints'
import { ApiError } from '@/api/http'
import { useAuthStore } from '@/stores/auth'
import { useToast } from '@/stores/toast'
import type { CreateKbRequest, DocumentResponse, KbResponse, KbVisibility } from '@/types/api'
import { formatBytes, formatDateTime, formatDeptName, formatShortTime } from '@/utils/format'
import DocumentPreviewDrawer from '@/components/DocumentPreviewDrawer.vue'
import {
  Database,
  Plus,
  Trash2,
  Upload,
  RefreshCw,
  RotateCcw,
  FileText,
  Globe,
  Building2,
  Lock,
  CheckCircle2,
  Clock,
  AlertCircle,
  Loader2,
  Eye,
  X,
} from 'lucide-vue-next'

const auth = useAuthStore()
const toast = useToast()

const kbs = ref<KbResponse[]>([])
const loadingKbs = ref(false)
const selectedKbId = ref<number | null>(null)

const documents = ref<DocumentResponse[]>([])
const loadingDocs = ref(false)
const uploading = ref(false)
const dragOver = ref(false)
const retryingDocId = ref<number | null>(null)
const deletingDocId = ref<number | null>(null)
const previewDoc = ref<DocumentResponse | null>(null)

// Create KB Modal
const showCreateModal = ref(false)
const creatingKb = ref(false)
const createForm = ref<{
  name: string
  description: string
  visibility: KbVisibility
  deptId: number | null
}>({
  name: '',
  description: '',
  visibility: 'PUBLIC',
  deptId: null,
})

// Delete confirmation modal
const confirmModal = ref<{
  open: boolean
  title: string
  description: string
  onConfirm: () => Promise<void>
} | null>(null)
const confirming = ref(false)

const fileInputRef = ref<HTMLInputElement | null>(null)
let pollTimer: number | null = null

const selectedKb = computed(() => kbs.value.find((k) => k.id === selectedKbId.value) ?? null)

const hasInProgressDocs = computed(() =>
  documents.value.some((d) => d.status === 'PENDING' || d.status === 'PARSING' || d.status === 'INDEXING'),
)

const visibilityMeta: Record<KbVisibility, { label: string; class: string; icon: typeof Globe }> = {
  PUBLIC: { label: '公开', class: 'bg-emerald-50 text-emerald-700 border-emerald-200', icon: Globe },
  DEPT: { label: '部门', class: 'bg-indigo-50 text-indigo-700 border-indigo-200', icon: Building2 },
  PRIVATE: { label: '私有', class: 'bg-slate-100 text-slate-600 border-slate-200', icon: Lock },
}

const docStatusMeta: Record<
  DocumentResponse['status'],
  { label: string; class: string; spinning?: boolean }
> = {
  PENDING: { label: '排队中', class: 'bg-slate-100 text-slate-600 border-slate-200' },
  PARSING: { label: '解析中', class: 'bg-sky-50 text-sky-700 border-sky-200', spinning: true },
  INDEXING: { label: '向量化', class: 'bg-indigo-50 text-indigo-700 border-indigo-200', spinning: true },
  READY: { label: '已就绪', class: 'bg-emerald-50 text-emerald-700 border-emerald-200' },
  FAILED: { label: '失败', class: 'bg-rose-50 text-rose-700 border-rose-200' },
}

function showError(err: unknown, fallback: string) {
  if (err instanceof ApiError) {
    toast.error(err.message, err.code > 0 ? err.code : undefined)
  } else {
    toast.error(fallback)
  }
}

async function fetchKbs(preserveSelection = true) {
  loadingKbs.value = true
  try {
    const list = await kbApi.list()
    kbs.value = list
    if (preserveSelection && selectedKbId.value && list.some((k) => k.id === selectedKbId.value)) {
      return
    }
    selectedKbId.value = list.length > 0 ? list[0].id : null
  } catch (err) {
    showError(err, '加载知识库列表失败')
  } finally {
    loadingKbs.value = false
  }
}

async function fetchDocuments(kbId: number, silent = false) {
  if (!silent) loadingDocs.value = true
  try {
    documents.value = await documentApi.list(kbId, 0, 100)
  } catch (err) {
    if (!silent) showError(err, '加载文档列表失败')
  } finally {
    if (!silent) loadingDocs.value = false
  }
}

function stopPolling() {
  if (pollTimer !== null) {
    window.clearInterval(pollTimer)
    pollTimer = null
  }
}

function syncPolling() {
  if (hasInProgressDocs.value && selectedKbId.value !== null) {
    if (pollTimer === null) {
      pollTimer = window.setInterval(() => {
        if (selectedKbId.value !== null) {
          fetchDocuments(selectedKbId.value, true)
          fetchKbs(true)
        }
      }, 2500)
    }
  } else {
    stopPolling()
  }
}

watch(selectedKbId, (id) => {
  stopPolling()
  if (id !== null) {
    fetchDocuments(id)
  } else {
    documents.value = []
  }
})

watch(hasInProgressDocs, () => {
  syncPolling()
})

function openCreateModal() {
  createForm.value = {
    name: '',
    description: '',
    visibility: 'PUBLIC',
    deptId: auth.user.value?.deptId ?? 1,
  }
  showCreateModal.value = true
}

async function handleCreateKb() {
  if (!createForm.value.name.trim()) {
    toast.warning('请输入知识库名称')
    return
  }
  creatingKb.value = true
  try {
    const payload: CreateKbRequest = {
      name: createForm.value.name.trim(),
      description: createForm.value.description.trim() || undefined,
      visibility: createForm.value.visibility,
      deptId:
        createForm.value.visibility === 'DEPT' && auth.isAdmin.value
          ? createForm.value.deptId
          : undefined,
    }
    const created = await kbApi.create(payload)
    toast.success(`知识库「${created.name}」创建成功`)
    showCreateModal.value = false
    await fetchKbs(false)
    selectedKbId.value = created.id
  } catch (err) {
    showError(err, '创建知识库失败')
  } finally {
    creatingKb.value = false
  }
}

function requestDeleteKb(kb: KbResponse) {
  confirmModal.value = {
    open: true,
    title: '删除知识库',
    description: `确定要删除知识库「${kb.name}」吗？该操作将级联清理其文档与向量切片且不可恢复。`,
    onConfirm: async () => {
      await kbApi.delete(kb.id)
      toast.success(`已删除知识库「${kb.name}」`)
      if (selectedKbId.value === kb.id) {
        selectedKbId.value = null
      }
      await fetchKbs(true)
    },
  }
}

async function uploadFiles(files: FileList | File[]) {
  if (!selectedKb.value) return
  const list = Array.from(files)
  if (list.length === 0) return

  uploading.value = true
  try {
    for (const file of list) {
      const ext = file.name.split('.').pop()?.toLowerCase() ?? ''
      if (!['md', 'txt', 'pdf'].includes(ext)) {
        toast.warning(`已跳过 ${file.name}：仅支持 .md / .txt / .pdf`)
        continue
      }
      const res = await documentApi.upload(selectedKb.value.id, file)
      if (res.deduplicated) {
        toast.info(`「${res.document.title}」内容已存在，命中哈希去重`)
      } else {
        toast.success(`「${res.document.title}」上传成功，已进入异步摄取队列`)
      }
    }
    await fetchDocuments(selectedKb.value.id)
    await fetchKbs(true)
  } catch (err) {
    showError(err, '上传文档失败')
  } finally {
    uploading.value = false
    if (fileInputRef.value) {
      fileInputRef.value.value = ''
    }
  }
}

function onFileChange(e: Event) {
  const input = e.target as HTMLInputElement
  if (input.files) {
    uploadFiles(input.files)
  }
}

function onDrop(e: DragEvent) {
  dragOver.value = false
  if (!auth.canManage.value || !selectedKb.value) return
  if (e.dataTransfer?.files) {
    uploadFiles(e.dataTransfer.files)
  }
}

async function handleRetry(doc: DocumentResponse) {
  retryingDocId.value = doc.id
  try {
    await documentApi.retry(doc.id)
    toast.success(`已重新提交「${doc.title}」摄取任务`)
    if (selectedKbId.value !== null) {
      await fetchDocuments(selectedKbId.value)
    }
  } catch (err) {
    showError(err, '重试失败')
  } finally {
    retryingDocId.value = null
  }
}

function requestDeleteDoc(doc: DocumentResponse) {
  confirmModal.value = {
    open: true,
    title: '删除文档',
    description: `确定要删除文档「${doc.title}」吗？其向量切片将被移除，知识库缓存版本将自动递增。`,
    onConfirm: async () => {
      deletingDocId.value = doc.id
      try {
        await documentApi.delete(doc.id)
        toast.success(`已删除文档「${doc.title}」`)
        if (selectedKbId.value !== null) {
          await fetchDocuments(selectedKbId.value)
          await fetchKbs(true)
        }
      } finally {
        deletingDocId.value = null
      }
    },
  }
}

async function executeConfirm() {
  if (!confirmModal.value) return
  confirming.value = true
  try {
    await confirmModal.value.onConfirm()
    confirmModal.value = null
  } catch (err) {
    showError(err, '操作失败')
  } finally {
    confirming.value = false
  }
}

onMounted(() => {
  fetchKbs(false)
})

onBeforeUnmount(() => {
  stopPolling()
})
</script>

<template>
  <div class="flex h-full overflow-hidden">
    <!-- Left Column: Knowledge Base List -->
    <section class="flex w-80 shrink-0 flex-col border-r border-[#E5E7EB] bg-white">
      <div class="flex h-14 items-center justify-between border-b border-[#E5E7EB] px-4">
        <div class="flex items-center gap-2">
          <h2 class="text-sm font-semibold text-slate-900">知识库</h2>
          <span class="rounded-full bg-slate-100 px-2 py-0.5 font-mono text-[11px] text-slate-600">
            {{ kbs.length }}
          </span>
        </div>
        <div class="flex items-center gap-1.5">
          <button
            type="button"
            class="rounded-lg p-1.5 text-slate-500 transition hover:bg-slate-100 hover:text-slate-800"
            title="刷新列表"
            @click="fetchKbs(true)"
          >
            <RefreshCw :class="['h-4 w-4', loadingKbs && 'animate-spin']" />
          </button>
          <button
            v-if="auth.canManage.value"
            type="button"
            class="inline-flex items-center gap-1 rounded-lg bg-[#4F46E5] px-2.5 py-1.5 text-xs font-medium text-white transition hover:bg-[#4338CA]"
            @click="openCreateModal"
          >
            <Plus class="h-3.5 w-3.5" />
            <span>新建</span>
          </button>
        </div>
      </div>

      <div class="flex-1 overflow-y-auto p-3">
        <!-- Loading Skeleton -->
        <div v-if="loadingKbs && kbs.length === 0" class="space-y-2.5">
          <div v-for="n in 4" :key="n" class="h-20 animate-pulse rounded-xl bg-slate-100" />
        </div>

        <!-- Empty -->
        <div
          v-else-if="kbs.length === 0"
          class="flex flex-col items-center justify-center rounded-xl border border-dashed border-[#E5E7EB] px-4 py-12 text-center"
        >
          <Database class="mb-2.5 h-8 w-8 text-slate-300" />
          <p class="text-sm font-medium text-slate-700">暂无可见知识库</p>
          <p class="mt-1 text-xs text-slate-400">
            {{ auth.canManage.value ? '点击右上角「新建」创建第一个知识库' : '请联系管理员或部门编辑添加知识库' }}
          </p>
        </div>

        <!-- List -->
        <div v-else class="space-y-2">
          <button
            v-for="kb in kbs"
            :key="kb.id"
            type="button"
            :class="[
              'group w-full rounded-xl border p-3 text-left transition',
              selectedKbId === kb.id
                ? 'border-[#4F46E5] bg-indigo-50/40 ring-1 ring-indigo-500/15'
                : 'border-[#E5E7EB] bg-white hover:border-slate-300 hover:bg-[#F7F8FA]/60',
            ]"
            @click="selectedKbId = kb.id"
          >
            <div class="flex items-start justify-between gap-2">
              <div class="min-w-0 flex-1">
                <div class="truncate text-sm font-medium text-slate-900">{{ kb.name }}</div>
                <p v-if="kb.description" class="mt-0.5 line-clamp-2 text-xs text-slate-500">
                  {{ kb.description }}
                </p>
              </div>
              <span
                :class="[
                  'inline-flex shrink-0 items-center gap-1 rounded border px-1.5 py-0.5 text-[10px] font-medium',
                  visibilityMeta[kb.visibility].class,
                ]"
              >
                <component :is="visibilityMeta[kb.visibility].icon" class="h-2.5 w-2.5" />
                {{ visibilityMeta[kb.visibility].label }}
              </span>
            </div>

            <div class="mt-2.5 flex items-center justify-between font-mono text-[11px] text-slate-400">
              <span>#{{ kb.id }} · {{ formatDeptName(kb.deptId) }}</span>
              <span class="rounded bg-slate-100 px-1.5 py-0.5 text-[10px] text-slate-600">
                v{{ kb.cacheVer }}
              </span>
            </div>
          </button>
        </div>
      </div>
    </section>

    <!-- Right Column: Document Workspace -->
    <section class="flex min-w-0 flex-1 flex-col overflow-hidden bg-[#F7F8FA]">
      <template v-if="selectedKb">
        <!-- Header -->
        <div class="flex items-center justify-between gap-4 border-b border-[#E5E7EB] bg-white px-6 py-4">
          <div class="min-w-0">
            <div class="flex items-center gap-2.5">
              <h1 class="truncate text-base font-semibold text-slate-900">{{ selectedKb.name }}</h1>
              <span
                :class="[
                  'inline-flex items-center gap-1 rounded border px-2 py-0.5 text-[11px] font-medium',
                  visibilityMeta[selectedKb.visibility].class,
                ]"
              >
                <component :is="visibilityMeta[selectedKb.visibility].icon" class="h-3 w-3" />
                {{ visibilityMeta[selectedKb.visibility].label }}
              </span>
              <span
                class="rounded border border-[#E5E7EB] bg-[#F7F8FA] px-2 py-0.5 font-mono text-[11px] text-slate-600"
                title="知识库缓存版本号（文档变更后自动递增，使旧问答缓存逻辑失效）"
              >
                cache_ver v{{ selectedKb.cacheVer }}
              </span>
            </div>
            <p class="mt-1 text-xs text-slate-500">
              {{ selectedKb.description || '暂无描述' }} · 更新于 {{ formatDateTime(selectedKb.updatedAt) }}
            </p>
          </div>

          <div class="flex shrink-0 items-center gap-2">
            <button
              type="button"
              class="inline-flex items-center gap-1.5 rounded-lg border border-[#E5E7EB] bg-white px-3 py-1.5 text-xs font-medium text-slate-600 transition hover:bg-slate-50"
              @click="fetchDocuments(selectedKb.id)"
            >
              <RefreshCw :class="['h-3.5 w-3.5', loadingDocs && 'animate-spin']" />
              <span>刷新</span>
            </button>
            <button
              v-if="auth.canDeleteKb(selectedKb)"
              type="button"
              class="inline-flex items-center gap-1.5 rounded-lg border border-rose-200 bg-white px-3 py-1.5 text-xs font-medium text-rose-600 transition hover:bg-rose-50"
              @click="requestDeleteKb(selectedKb)"
            >
              <Trash2 class="h-3.5 w-3.5" />
              <span>删除知识库</span>
            </button>
          </div>
        </div>

        <!-- Body -->
        <div class="flex-1 overflow-y-auto p-6">
          <!-- Upload Dropzone (ADMIN / EDITOR) -->
          <div
            v-if="auth.canManage.value"
            :class="[
              'mb-5 rounded-2xl border-2 border-dashed bg-white px-6 py-5 transition',
              dragOver ? 'border-[#4F46E5] bg-indigo-50/40' : 'border-[#E5E7EB] hover:border-indigo-300',
            ]"
            @dragover.prevent="dragOver = true"
            @dragleave.prevent="dragOver = false"
            @drop.prevent="onDrop"
          >
            <div class="flex flex-wrap items-center justify-between gap-4">
              <div class="flex items-center gap-3.5">
                <div
                  class="flex h-10 w-10 items-center justify-center rounded-xl bg-indigo-50 text-[#4F46E5]"
                >
                  <Loader2 v-if="uploading" class="h-5 w-5 animate-spin" />
                  <Upload v-else class="h-5 w-5" />
                </div>
                <div>
                  <div class="text-sm font-medium text-slate-800">
                    {{ uploading ? '正在上传并计算内容哈希...' : '拖拽文件到此处，或点击上传文档' }}
                  </div>
                  <div class="mt-0.5 text-xs text-slate-500">
                    支持 <span class="font-mono">.md</span>、<span class="font-mono">.txt</span>、<span class="font-mono">.pdf</span>，自动 SHA-256 去重与 RabbitMQ 异步切片向量化
                  </div>
                </div>
              </div>

              <div>
                <input
                  ref="fileInputRef"
                  type="file"
                  accept=".md,.txt,.pdf"
                  multiple
                  class="hidden"
                  @change="onFileChange"
                />
                <button
                  type="button"
                  :disabled="uploading"
                  class="inline-flex items-center gap-1.5 rounded-lg bg-[#4F46E5] px-4 py-2 text-xs font-medium text-white transition hover:bg-[#4338CA] disabled:opacity-60"
                  @click="fileInputRef?.click()"
                >
                  <Upload class="h-3.5 w-3.5" />
                  <span>选择文件</span>
                </button>
              </div>
            </div>
          </div>

          <!-- Polling Notice -->
          <div
            v-if="hasInProgressDocs"
            class="mb-4 flex items-center gap-2 rounded-xl border border-indigo-200 bg-indigo-50/70 px-4 py-2.5 text-xs text-indigo-700"
          >
            <Loader2 class="h-3.5 w-3.5 animate-spin" />
            <span>存在正在异步摄取中的文档，系统每 2.5 秒自动刷新解析与向量化进度...</span>
          </div>

          <!-- Documents Table Card -->
          <div class="overflow-hidden rounded-2xl border border-[#E5E7EB] bg-white">
            <div class="flex items-center justify-between border-b border-[#E5E7EB] px-5 py-3.5">
              <div class="text-xs font-semibold uppercase tracking-wider text-slate-500">
                文档列表（{{ documents.length }}）
              </div>
              <div class="font-mono text-[11px] text-slate-400">
                READY: {{ documents.filter((d) => d.status === 'READY').length }} /
                TOTAL: {{ documents.length }}
              </div>
            </div>

            <!-- Loading -->
            <div v-if="loadingDocs && documents.length === 0" class="space-y-3 p-5">
              <div v-for="n in 3" :key="n" class="h-12 animate-pulse rounded-lg bg-slate-100" />
            </div>

            <!-- Empty -->
            <div v-else-if="documents.length === 0" class="px-6 py-14 text-center">
              <FileText class="mx-auto mb-2.5 h-9 w-9 text-slate-300" />
              <p class="text-sm font-medium text-slate-700">当前知识库还没有文档</p>
              <p class="mt-1 text-xs text-slate-400">
                {{ auth.canManage.value ? '上传 Markdown、TXT 或 PDF 文件即可开始构建向量索引' : '等待管理员或编辑上传文档' }}
              </p>
            </div>

            <!-- Table -->
            <div v-else class="overflow-x-auto">
              <table class="w-full border-collapse text-left text-sm">
                <thead>
                  <tr class="border-b border-[#E5E7EB] bg-[#F7F8FA]/80 text-xs font-medium text-slate-500">
                    <th class="px-5 py-3">文档标题</th>
                    <th class="px-4 py-3">类型 / 大小</th>
                    <th class="px-4 py-3">摄取状态</th>
                    <th class="px-4 py-3">切片数</th>
                    <th class="px-4 py-3">上传时间</th>
                    <th class="px-5 py-3 text-right">操作</th>
                  </tr>
                </thead>
                <tbody class="divide-y divide-[#E5E7EB]">
                  <tr
                    v-for="doc in documents"
                    :key="doc.id"
                    class="transition hover:bg-slate-50/70"
                  >
                    <td class="max-w-xs px-5 py-3.5">
                      <div class="flex items-start gap-2.5">
                        <FileText class="mt-0.5 h-4 w-4 shrink-0 text-slate-400" />
                        <div class="min-w-0">
                          <div class="truncate font-medium text-slate-800" :title="doc.title">
                            {{ doc.title }}
                          </div>
                          <div class="mt-0.5 font-mono text-[11px] text-slate-400">
                            #{{ doc.id }} · {{ doc.contentHash.slice(0, 10) }}
                          </div>
                          <div
                            v-if="doc.errorMsg"
                            class="mt-1.5 flex items-start gap-1 rounded-md bg-rose-50 px-2 py-1 text-[11px] text-rose-700"
                          >
                            <AlertCircle class="mt-0.5 h-3 w-3 shrink-0" />
                            <span class="break-all">{{ doc.errorMsg }}</span>
                          </div>
                        </div>
                      </div>
                    </td>

                    <td class="whitespace-nowrap px-4 py-3.5">
                      <span
                        class="rounded border border-[#E5E7EB] bg-[#F7F8FA] px-1.5 py-0.5 font-mono text-[11px] font-medium text-slate-600"
                      >
                        {{ doc.fileType }}
                      </span>
                      <span class="ml-2 font-mono text-xs text-slate-500">
                        {{ formatBytes(doc.fileSize) }}
                      </span>
                    </td>

                    <td class="whitespace-nowrap px-4 py-3.5">
                      <span
                        :class="[
                          'inline-flex items-center gap-1.5 rounded-full border px-2.5 py-0.5 text-xs font-medium',
                          docStatusMeta[doc.status].class,
                        ]"
                      >
                        <Loader2
                          v-if="docStatusMeta[doc.status].spinning"
                          class="h-3 w-3 animate-spin"
                        />
                        <CheckCircle2 v-else-if="doc.status === 'READY'" class="h-3 w-3" />
                        <AlertCircle v-else-if="doc.status === 'FAILED'" class="h-3 w-3" />
                        <Clock v-else class="h-3 w-3" />
                        {{ docStatusMeta[doc.status].label }}
                      </span>
                      <span
                        v-if="doc.retryCount > 0"
                        class="ml-1.5 font-mono text-[11px] text-slate-400"
                      >
                        retry:{{ doc.retryCount }}
                      </span>
                    </td>

                    <td class="whitespace-nowrap px-4 py-3.5 font-mono text-xs text-slate-700">
                      {{ doc.chunkCount }}
                    </td>

                    <td class="whitespace-nowrap px-4 py-3.5 font-mono text-xs text-slate-500">
                      {{ formatShortTime(doc.createdAt) }}
                    </td>

                    <td class="whitespace-nowrap px-5 py-3.5 text-right">
                      <div class="inline-flex items-center gap-1.5">
                        <button
                          type="button"
                          class="inline-flex items-center gap-1 rounded-lg border border-[#E5E7EB] bg-white px-2.5 py-1 text-xs font-medium text-slate-600 transition hover:border-indigo-200 hover:bg-indigo-50 hover:text-[#4F46E5]"
                          @click="previewDoc = doc"
                        >
                          <Eye class="h-3 w-3" />
                          <span>预览</span>
                        </button>
                        <button
                          v-if="auth.canManage.value && doc.status === 'FAILED'"
                          type="button"
                          :disabled="retryingDocId === doc.id"
                          class="inline-flex items-center gap-1 rounded-lg border border-amber-200 bg-amber-50 px-2.5 py-1 text-xs font-medium text-amber-700 transition hover:bg-amber-100 disabled:opacity-50"
                          @click="handleRetry(doc)"
                        >
                          <RotateCcw
                            :class="['h-3 w-3', retryingDocId === doc.id && 'animate-spin']"
                          />
                          <span>重试</span>
                        </button>
                        <button
                          v-if="auth.canManage.value"
                          type="button"
                          :disabled="deletingDocId === doc.id"
                          class="inline-flex items-center gap-1 rounded-lg border border-[#E5E7EB] bg-white px-2.5 py-1 text-xs font-medium text-slate-600 transition hover:border-rose-200 hover:bg-rose-50 hover:text-rose-600 disabled:opacity-50"
                          @click="requestDeleteDoc(doc)"
                        >
                          <Trash2 class="h-3 w-3" />
                          <span>删除</span>
                        </button>
                      </div>
                    </td>
                  </tr>
                </tbody>
              </table>
            </div>
          </div>
        </div>
      </template>

      <!-- No KB Selected -->
      <div v-else class="flex flex-1 flex-col items-center justify-center p-8 text-center">
        <Database class="mb-3 h-10 w-10 text-slate-300" />
        <p class="text-sm font-medium text-slate-700">请选择左侧知识库查看文档</p>
        <p class="mt-1 text-xs text-slate-400">支持按可见性（公开 / 部门 / 私有）隔离知识资产</p>
      </div>
    </section>

    <!-- Create KB Modal -->
    <div
      v-if="showCreateModal"
      class="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/35 p-4 backdrop-blur-[1px]"
      @click.self="showCreateModal = false"
    >
      <div class="w-full max-w-md rounded-2xl border border-[#E5E7EB] bg-white p-6 shadow-xl">
        <div class="mb-4 flex items-center justify-between">
          <h3 class="text-base font-semibold text-slate-900">新建知识库</h3>
          <button
            type="button"
            class="rounded-lg p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-600"
            @click="showCreateModal = false"
          >
            <X class="h-4 w-4" />
          </button>
        </div>

        <form class="space-y-4" @submit.prevent="handleCreateKb">
          <div>
            <label class="mb-1.5 block text-xs font-medium text-slate-700">知识库名称 *</label>
            <input
              v-model="createForm.name"
              type="text"
              maxlength="128"
              placeholder="例如：研发架构规范库"
              class="w-full rounded-lg border border-[#E5E7EB] px-3 py-2 text-sm outline-none focus:border-[#4F46E5] focus:ring-2 focus:ring-indigo-500/15"
            />
          </div>

          <div>
            <label class="mb-1.5 block text-xs font-medium text-slate-700">描述</label>
            <textarea
              v-model="createForm.description"
              rows="3"
              maxlength="1000"
              placeholder="简要说明该知识库的文档范围与用途"
              class="w-full resize-none rounded-lg border border-[#E5E7EB] px-3 py-2 text-sm outline-none focus:border-[#4F46E5] focus:ring-2 focus:ring-indigo-500/15"
            />
          </div>

          <div>
            <label class="mb-1.5 block text-xs font-medium text-slate-700">可见范围 *</label>
            <div class="grid grid-cols-3 gap-2">
              <button
                v-for="vis in (['PUBLIC', 'DEPT', 'PRIVATE'] as KbVisibility[])"
                :key="vis"
                type="button"
                :class="[
                  'flex items-center justify-center gap-1.5 rounded-lg border py-2 text-xs font-medium transition',
                  createForm.visibility === vis
                    ? 'border-[#4F46E5] bg-indigo-50 text-[#4F46E5]'
                    : 'border-[#E5E7EB] bg-white text-slate-600 hover:bg-slate-50',
                ]"
                @click="createForm.visibility = vis"
              >
                <component :is="visibilityMeta[vis].icon" class="h-3.5 w-3.5" />
                <span>{{ visibilityMeta[vis].label }}</span>
              </button>
            </div>
          </div>

          <div v-if="createForm.visibility === 'DEPT' && auth.isAdmin.value">
            <label class="mb-1.5 block text-xs font-medium text-slate-700">所属部门</label>
            <select
              v-model="createForm.deptId"
              class="w-full rounded-lg border border-[#E5E7EB] bg-white px-3 py-2 text-sm outline-none focus:border-[#4F46E5]"
            >
              <option :value="1">研发部</option>
              <option :value="2">产品部</option>
            </select>
          </div>

          <div class="flex justify-end gap-2 pt-2">
            <button
              type="button"
              class="rounded-lg border border-[#E5E7EB] bg-white px-4 py-2 text-xs font-medium text-slate-600 hover:bg-slate-50"
              @click="showCreateModal = false"
            >
              取消
            </button>
            <button
              type="submit"
              :disabled="creatingKb"
              class="inline-flex items-center gap-1.5 rounded-lg bg-[#4F46E5] px-4 py-2 text-xs font-medium text-white hover:bg-[#4338CA] disabled:opacity-60"
            >
              <Loader2 v-if="creatingKb" class="h-3.5 w-3.5 animate-spin" />
              <span>创建知识库</span>
            </button>
          </div>
        </form>
      </div>
    </div>

    <!-- Confirm Delete Modal -->
    <div
      v-if="confirmModal?.open"
      class="fixed inset-0 z-40 flex items-center justify-center bg-slate-900/35 p-4 backdrop-blur-[1px]"
      @click.self="confirmModal = null"
    >
      <div class="w-full max-w-sm rounded-2xl border border-[#E5E7EB] bg-white p-6 shadow-xl">
        <h3 class="text-base font-semibold text-slate-900">{{ confirmModal.title }}</h3>
        <p class="mt-2 text-sm leading-6 text-slate-600">{{ confirmModal.description }}</p>
        <div class="mt-5 flex justify-end gap-2">
          <button
            type="button"
            :disabled="confirming"
            class="rounded-lg border border-[#E5E7EB] bg-white px-4 py-2 text-xs font-medium text-slate-600 hover:bg-slate-50"
            @click="confirmModal = null"
          >
            取消
          </button>
          <button
            type="button"
            :disabled="confirming"
            class="inline-flex items-center gap-1.5 rounded-lg bg-rose-600 px-4 py-2 text-xs font-medium text-white hover:bg-rose-700 disabled:opacity-60"
            @click="executeConfirm"
          >
            <Loader2 v-if="confirming" class="h-3.5 w-3.5 animate-spin" />
            <span>确认删除</span>
          </button>
        </div>
      </div>
    </div>
    <!-- Document Preview & Chunks Drawer -->
    <DocumentPreviewDrawer :doc="previewDoc" @close="previewDoc = null" />
  </div>
</template>
