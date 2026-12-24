<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { auditApi } from '@/api/endpoints'
import { ApiError } from '@/api/http'
import { useToast } from '@/stores/toast'
import type { AuditLogRow } from '@/types/api'
import { formatDateTime, formatShortTime } from '@/utils/format'
import {
  ScrollText,
  RefreshCw,
  ChevronLeft,
  ChevronRight,
  Zap,
  ShieldAlert,
  CheckCircle2,
  X,
} from 'lucide-vue-next'

const toast = useToast()

const logs = ref<AuditLogRow[]>([])
const loading = ref(false)
const page = ref(0)
const size = ref(20)
const selectedLog = ref<AuditLogRow | null>(null)

const stats = computed(() => {
  const total = logs.value.length
  const cacheHits = logs.value.filter((r) => r.cacheHit).length
  const refused = logs.value.filter((r) => r.refused).length
  const avgLatency =
    total > 0 ? Math.round(logs.value.reduce((acc, r) => acc + r.latencyMs, 0) / total) : 0
  return { total, cacheHits, refused, avgLatency }
})

async function fetchLogs() {
  loading.value = true
  try {
    logs.value = await auditApi.list(page.value, size.value)
  } catch (err) {
    if (err instanceof ApiError) {
      toast.error(err.message, err.code > 0 ? err.code : undefined)
    } else {
      toast.error('加载审计日志失败')
    }
  } finally {
    loading.value = false
  }
}

function prevPage() {
  if (page.value <= 0) return
  page.value--
  fetchLogs()
}

function nextPage() {
  if (logs.value.length < size.value) return
  page.value++
  fetchLogs()
}

function onSizeChange() {
  page.value = 0
  fetchLogs()
}

onMounted(() => {
  fetchLogs()
})
</script>

<template>
  <div class="flex h-full flex-col overflow-hidden bg-[#F7F8FA]">
    <!-- Top Header -->
    <header class="flex items-center justify-between border-b border-[#E5E7EB] bg-white px-6 py-4">
      <div>
        <div class="flex items-center gap-2">
          <ScrollText class="h-4 w-4 text-[#4F46E5]" />
          <h1 class="text-base font-semibold text-slate-900">问答审计日志</h1>
          <span class="rounded border border-indigo-200 bg-indigo-50 px-1.5 py-0.5 font-mono text-[10px] font-medium text-indigo-700">
            ADMIN ONLY
          </span>
        </div>
        <p class="mt-0.5 text-xs text-slate-500">
          全链路记录问答调用、权限知识库交集、缓存命中、拒答状态、最高相似度与端到端耗时
        </p>
      </div>

      <div class="flex items-center gap-2">
        <select
          v-model.number="size"
          class="rounded-lg border border-[#E5E7EB] bg-white px-2.5 py-1.5 font-mono text-xs text-slate-600 outline-none focus:border-[#4F46E5]"
          @change="onSizeChange"
        >
          <option :value="10">10 / 页</option>
          <option :value="20">20 / 页</option>
          <option :value="50">50 / 页</option>
        </select>
        <button
          type="button"
          class="inline-flex items-center gap-1.5 rounded-lg border border-[#E5E7EB] bg-white px-3 py-1.5 text-xs font-medium text-slate-700 transition hover:bg-slate-50"
          @click="fetchLogs"
        >
          <RefreshCw :class="['h-3.5 w-3.5', loading && 'animate-spin']" />
          <span>刷新</span>
        </button>
      </div>
    </header>

    <!-- Content -->
    <div class="flex-1 overflow-y-auto p-6">
      <!-- Summary KPI Strip -->
      <div class="mb-5 grid grid-cols-2 gap-3.5 lg:grid-cols-4">
        <div class="rounded-xl border border-[#E5E7EB] bg-white px-4 py-3.5">
          <div class="text-xs text-slate-500">当前页记录</div>
          <div class="mt-1 font-mono text-xl font-semibold text-slate-900">{{ stats.total }}</div>
        </div>
        <div class="rounded-xl border border-[#E5E7EB] bg-white px-4 py-3.5">
          <div class="text-xs text-slate-500">缓存命中</div>
          <div class="mt-1 font-mono text-xl font-semibold text-emerald-600">{{ stats.cacheHits }}</div>
        </div>
        <div class="rounded-xl border border-[#E5E7EB] bg-white px-4 py-3.5">
          <div class="text-xs text-slate-500">短路拒答</div>
          <div class="mt-1 font-mono text-xl font-semibold text-amber-600">{{ stats.refused }}</div>
        </div>
        <div class="rounded-xl border border-[#E5E7EB] bg-white px-4 py-3.5">
          <div class="text-xs text-slate-500">平均耗时</div>
          <div class="mt-1 font-mono text-xl font-semibold text-indigo-600">
            {{ stats.avgLatency }} <span class="text-xs font-normal text-slate-400">ms</span>
          </div>
        </div>
      </div>

      <!-- Table Card -->
      <div class="overflow-hidden rounded-2xl border border-[#E5E7EB] bg-white">
        <div v-if="loading && logs.length === 0" class="space-y-3 p-5">
          <div v-for="n in 5" :key="n" class="h-11 animate-pulse rounded-lg bg-slate-100" />
        </div>

        <div v-else-if="logs.length === 0" class="px-6 py-14 text-center">
          <ScrollText class="mx-auto mb-2.5 h-9 w-9 text-slate-300" />
          <p class="text-sm font-medium text-slate-700">暂无审计日志记录</p>
          <p class="mt-1 text-xs text-slate-400">发起一次智能问答后，审计记录会自动写入此处</p>
        </div>

        <div v-else class="overflow-x-auto">
          <table class="w-full border-collapse text-left text-sm">
            <thead>
              <tr class="border-b border-[#E5E7EB] bg-[#F7F8FA]/80 text-xs font-medium text-slate-500">
                <th class="px-5 py-3">时间 / ID</th>
                <th class="px-4 py-3">用户</th>
                <th class="px-4 py-3">问题</th>
                <th class="px-4 py-3">结果状态</th>
                <th class="px-4 py-3">引用 / 过滤</th>
                <th class="px-4 py-3">最高相似度</th>
                <th class="px-5 py-3 text-right">耗时</th>
              </tr>
            </thead>
            <tbody class="divide-y divide-[#E5E7EB]">
              <tr
                v-for="row in logs"
                :key="row.id"
                class="cursor-pointer transition hover:bg-indigo-50/30"
                @click="selectedLog = row"
              >
                <td class="whitespace-nowrap px-5 py-3 font-mono text-xs text-slate-500">
                  <div>{{ formatShortTime(row.createdAt) }}</div>
                  <div class="text-[10px] text-slate-400">#{{ row.id }}</div>
                </td>

                <td class="whitespace-nowrap px-4 py-3 font-mono text-xs text-slate-700">
                  UID:{{ row.userId ?? '—' }}
                </td>

                <td class="max-w-md px-4 py-3">
                  <div class="truncate font-medium text-slate-800" :title="row.question">
                    {{ row.question }}
                  </div>
                  <div class="mt-0.5 truncate text-xs text-slate-400">
                    {{ row.answer }}
                  </div>
                </td>

                <td class="whitespace-nowrap px-4 py-3">
                  <span
                    v-if="row.cacheHit"
                    class="inline-flex items-center gap-1 rounded-full border border-emerald-200 bg-emerald-50 px-2 py-0.5 font-mono text-[11px] font-medium text-emerald-700"
                  >
                    <Zap class="h-3 w-3" />
                    CACHE
                  </span>
                  <span
                    v-else-if="row.refused"
                    class="inline-flex items-center gap-1 rounded-full border border-amber-200 bg-amber-50 px-2 py-0.5 text-[11px] font-medium text-amber-700"
                  >
                    <ShieldAlert class="h-3 w-3" />
                    拒答
                  </span>
                  <span
                    v-else
                    class="inline-flex items-center gap-1 rounded-full border border-indigo-200 bg-indigo-50 px-2 py-0.5 text-[11px] font-medium text-indigo-700"
                  >
                    <CheckCircle2 class="h-3 w-3" />
                    正常生成
                  </span>
                </td>

                <td class="whitespace-nowrap px-4 py-3 font-mono text-xs text-slate-600">
                  <span>{{ row.citedChunkIds?.length ?? 0 }}</span>
                  <span
                    v-if="row.invalidCitationsRemoved > 0"
                    class="ml-1.5 rounded bg-rose-50 px-1.5 py-0.5 text-[10px] text-rose-600"
                  >
                    -{{ row.invalidCitationsRemoved }}
                  </span>
                </td>

                <td class="whitespace-nowrap px-4 py-3 font-mono text-xs text-slate-600">
                  {{ row.topSimilarity != null ? row.topSimilarity.toFixed(4) : '—' }}
                </td>

                <td class="whitespace-nowrap px-5 py-3 text-right font-mono text-xs font-medium text-slate-700">
                  {{ row.latencyMs }} ms
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <!-- Pagination -->
        <div class="flex items-center justify-between border-t border-[#E5E7EB] bg-[#F7F8FA]/50 px-5 py-3">
          <div class="font-mono text-xs text-slate-500">Page {{ page + 1 }}</div>
          <div class="flex items-center gap-2">
            <button
              type="button"
              :disabled="page === 0 || loading"
              class="inline-flex items-center gap-1 rounded-lg border border-[#E5E7EB] bg-white px-3 py-1.5 text-xs font-medium text-slate-600 transition hover:bg-slate-50 disabled:opacity-45"
              @click="prevPage"
            >
              <ChevronLeft class="h-3.5 w-3.5" />
              <span>上一页</span>
            </button>
            <button
              type="button"
              :disabled="logs.length < size || loading"
              class="inline-flex items-center gap-1 rounded-lg border border-[#E5E7EB] bg-white px-3 py-1.5 text-xs font-medium text-slate-600 transition hover:bg-slate-50 disabled:opacity-45"
              @click="nextPage"
            >
              <span>下一页</span>
              <ChevronRight class="h-3.5 w-3.5" />
            </button>
          </div>
        </div>
      </div>
    </div>

    <!-- Detail Drawer -->
    <div
      v-if="selectedLog"
      class="fixed inset-0 z-40 flex justify-end bg-slate-900/25 backdrop-blur-[1px]"
      @click.self="selectedLog = null"
    >
      <div class="flex h-full w-full max-w-lg flex-col border-l border-[#E5E7EB] bg-white shadow-2xl">
        <div class="flex items-center justify-between border-b border-[#E5E7EB] px-5 py-4">
          <div>
            <h3 class="text-sm font-semibold text-slate-900">审计记录详情</h3>
            <p class="font-mono text-[11px] text-slate-400">
              #{{ selectedLog.id }} · {{ formatDateTime(selectedLog.createdAt) }}
            </p>
          </div>
          <button
            type="button"
            class="rounded-lg p-1 text-slate-400 hover:bg-slate-100 hover:text-slate-600"
            @click="selectedLog = null"
          >
            <X class="h-4 w-4" />
          </button>
        </div>

        <div class="flex-1 space-y-4 overflow-y-auto p-5 text-xs">
          <div class="grid grid-cols-2 gap-3 rounded-xl border border-[#E5E7EB] bg-[#F7F8FA] p-3.5 font-mono">
            <div>
              <div class="text-[10px] text-slate-400">SESSION ID</div>
              <div class="mt-0.5 truncate text-slate-800" :title="selectedLog.sessionId">
                {{ selectedLog.sessionId }}
              </div>
            </div>
            <div>
              <div class="text-[10px] text-slate-400">USER ID</div>
              <div class="mt-0.5 text-slate-800">{{ selectedLog.userId ?? '—' }}</div>
            </div>
            <div>
              <div class="text-[10px] text-slate-400">ALLOWED KB IDS</div>
              <div class="mt-0.5 text-slate-800">
                [{{ (selectedLog.kbIds ?? []).join(', ') }}]
              </div>
            </div>
            <div>
              <div class="text-[10px] text-slate-400">CITED CHUNK IDS</div>
              <div class="mt-0.5 text-slate-800">
                [{{ (selectedLog.citedChunkIds ?? []).join(', ') }}]
              </div>
            </div>
            <div>
              <div class="text-[10px] text-slate-400">TOP SIMILARITY</div>
              <div class="mt-0.5 text-slate-800">
                {{ selectedLog.topSimilarity != null ? selectedLog.topSimilarity.toFixed(4) : '—' }}
              </div>
            </div>
            <div>
              <div class="text-[10px] text-slate-400">LATENCY / INVALID REMOVED</div>
              <div class="mt-0.5 text-slate-800">
                {{ selectedLog.latencyMs }} ms / {{ selectedLog.invalidCitationsRemoved }}
              </div>
            </div>
          </div>

          <div>
            <div class="mb-1.5 font-semibold text-slate-700">用户问题</div>
            <div class="whitespace-pre-wrap rounded-xl border border-[#E5E7EB] bg-[#F7F8FA]/60 p-3.5 text-sm leading-6 text-slate-800">
              {{ selectedLog.question }}
            </div>
          </div>

          <div>
            <div class="mb-1.5 font-semibold text-slate-700">最终回答</div>
            <div class="whitespace-pre-wrap rounded-xl border border-[#E5E7EB] bg-white p-3.5 text-sm leading-6 text-slate-700">
              {{ selectedLog.answer }}
            </div>
          </div>
        </div>
      </div>
    </div>
  </div>
</template>
