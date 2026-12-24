<script setup lang="ts">
import { computed } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useToast } from '@/stores/toast'
import { formatDeptName } from '@/utils/format'
import {
  Sparkles,
  MessageSquareText,
  Database,
  ScrollText,
  Users,
  LogOut,
} from 'lucide-vue-next'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const toast = useToast()

const navItems = computed(() => {
  const items = [
    { name: 'chat', label: '智能问答', path: '/chat', icon: MessageSquareText },
    { name: 'kbs', label: '知识库管理', path: '/kbs', icon: Database },
  ]
  if (auth.isAdmin.value) {
    items.push({ name: 'audit', label: '审计日志', path: '/audit', icon: ScrollText })
    items.push({ name: 'admin', label: '组织与账号', path: '/admin', icon: Users })
  }
  return items
})

const roleBadgeClass = computed(() => {
  switch (auth.user.value?.role) {
    case 'ADMIN':
      return 'bg-indigo-50 text-indigo-700 border-indigo-200'
    case 'EDITOR':
      return 'bg-emerald-50 text-emerald-700 border-emerald-200'
    default:
      return 'bg-slate-100 text-slate-600 border-slate-200'
  }
})

function handleLogout() {
  auth.logout()
  toast.info('已退出登录')
  router.replace({ name: 'login' })
}
</script>

<template>
  <div class="flex h-screen overflow-hidden bg-[#F7F8FA]">
    <!-- Sidebar -->
    <aside class="flex w-60 shrink-0 flex-col border-r border-[#E5E7EB] bg-white">
      <!-- Logo -->
      <div class="flex h-14 items-center gap-2.5 border-b border-[#E5E7EB] px-4">
        <div
          class="flex h-8 w-8 items-center justify-center rounded-lg bg-[#4F46E5] text-white shadow-sm shadow-indigo-500/20"
        >
          <Sparkles class="h-4 w-4" />
        </div>
        <div class="min-w-0">
          <div class="text-sm font-semibold tracking-tight text-slate-900">DocPilot</div>
          <div class="font-mono text-[10px] text-slate-400">Enterprise RAG</div>
        </div>
      </div>

      <!-- Nav -->
      <nav class="flex-1 space-y-1 p-3">
        <router-link
          v-for="item in navItems"
          :key="item.name"
          :to="item.path"
          :class="[
            'flex items-center gap-2.5 rounded-lg px-3 py-2 text-sm font-medium transition',
            route.name === item.name
              ? 'bg-indigo-50 text-[#4F46E5]'
              : 'text-slate-600 hover:bg-slate-100/80 hover:text-slate-900',
          ]"
        >
          <component :is="item.icon" class="h-4 w-4 shrink-0" />
          <span>{{ item.label }}</span>
        </router-link>
      </nav>

      <!-- Current User -->
      <div class="border-t border-[#E5E7EB] p-3">
        <div class="rounded-xl border border-[#E5E7EB] bg-[#F7F8FA]/80 p-3">
          <div class="flex items-center justify-between gap-2">
            <div class="flex min-w-0 items-center gap-2">
              <div
                class="flex h-7 w-7 shrink-0 items-center justify-center rounded-full bg-indigo-100 font-mono text-xs font-semibold text-[#4F46E5]"
              >
                {{ auth.user.value?.username?.slice(0, 1).toUpperCase() }}
              </div>
              <div class="min-w-0">
                <div class="truncate text-xs font-semibold text-slate-800">
                  {{ auth.user.value?.username }}
                </div>
                <div class="truncate text-[11px] text-slate-400">
                  {{ formatDeptName(auth.user.value?.deptId) }}
                </div>
              </div>
            </div>
            <span
              :class="[
                'shrink-0 rounded border px-1.5 py-0.5 font-mono text-[10px] font-medium',
                roleBadgeClass,
              ]"
            >
              {{ auth.user.value?.role }}
            </span>
          </div>

          <button
            type="button"
            class="mt-2.5 flex w-full items-center justify-center gap-1.5 rounded-lg border border-[#E5E7EB] bg-white px-2.5 py-1.5 text-xs font-medium text-slate-600 transition hover:border-rose-200 hover:bg-rose-50 hover:text-rose-600"
            @click="handleLogout"
          >
            <LogOut class="h-3.5 w-3.5" />
            <span>退出登录</span>
          </button>
        </div>
      </div>
    </aside>

    <!-- Main Workspace -->
    <main class="min-w-0 flex-1 overflow-hidden">
      <router-view />
    </main>
  </div>
</template>
