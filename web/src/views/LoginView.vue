<script setup lang="ts">
import { ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useToast } from '@/stores/toast'
import { ApiError } from '@/api/http'
import { Sparkles, ArrowRight, KeyRound, User } from 'lucide-vue-next'

const router = useRouter()
const route = useRoute()
const auth = useAuthStore()
const toast = useToast()

const username = ref('')
const password = ref('')
const submitting = ref(false)
const errorMessage = ref('')
const errorCode = ref<number | null>(null)

async function handleSubmit() {
  if (!username.value.trim() || !password.value) {
    errorMessage.value = '请输入用户名和密码'
    return
  }
  submitting.value = true
  errorMessage.value = ''
  errorCode.value = null
  try {
    const user = await auth.login(username.value.trim(), password.value)
    toast.success(`欢迎回来，${user.username}`)
    const redirect = typeof route.query.redirect === 'string' ? route.query.redirect : '/chat'
    await router.replace(redirect)
  } catch (err) {
    if (err instanceof ApiError) {
      errorMessage.value = err.message
      errorCode.value = err.code > 0 ? err.code : null
    } else {
      errorMessage.value = '登录失败，请稍后重试'
    }
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div class="flex min-h-screen items-center justify-center bg-[#F7F8FA] px-4 py-10">
    <div class="w-full max-w-[440px]">
      <!-- Brand Header -->
      <div class="mb-7 text-center">
        <div
          class="mx-auto mb-3.5 inline-flex h-11 w-11 items-center justify-center rounded-xl bg-[#4F46E5] text-white shadow-sm shadow-indigo-500/20"
        >
          <Sparkles class="h-5 w-5" />
        </div>
        <h1 class="text-2xl font-semibold tracking-tight text-slate-900">DocPilot</h1>
        <p class="mt-1 text-sm text-slate-500">企业级 RAG 知识库问答平台</p>
      </div>

      <!-- Main Card -->
      <div class="rounded-2xl border border-[#E5E7EB] bg-white p-6 shadow-sm shadow-slate-900/[0.03]">
        <form class="space-y-4" @submit.prevent="handleSubmit">
          <div>
            <label for="username" class="mb-1.5 block text-xs font-medium text-slate-700">
              用户名
            </label>
            <div class="relative">
              <User class="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-slate-400" />
              <input
                id="username"
                v-model="username"
                type="text"
                autocomplete="username"
                placeholder="输入用户名"
                class="w-full rounded-lg border border-[#E5E7EB] bg-white py-2.5 pl-9 pr-3 text-sm text-slate-900 outline-none transition placeholder:text-slate-400 focus:border-[#4F46E5] focus:ring-2 focus:ring-indigo-500/15"
              />
            </div>
          </div>

          <div>
            <label for="password" class="mb-1.5 block text-xs font-medium text-slate-700">
              密码
            </label>
            <div class="relative">
              <KeyRound class="pointer-events-none absolute left-3 top-1/2 h-4 w-4 -translate-y-1/2 text-slate-400" />
              <input
                id="password"
                v-model="password"
                type="password"
                autocomplete="current-password"
                placeholder="输入密码"
                class="w-full rounded-lg border border-[#E5E7EB] bg-white py-2.5 pl-9 pr-3 text-sm text-slate-900 outline-none transition placeholder:text-slate-400 focus:border-[#4F46E5] focus:ring-2 focus:ring-indigo-500/15"
              />
            </div>
          </div>

          <div
            v-if="errorMessage"
            class="flex items-center justify-between gap-2 rounded-lg border border-rose-200 bg-rose-50/70 px-3 py-2 text-xs text-rose-700"
          >
            <span>{{ errorMessage }}</span>
            <span v-if="errorCode" class="shrink-0 font-mono text-[11px] text-rose-500">
              {{ errorCode }}
            </span>
          </div>

          <button
            type="submit"
            :disabled="submitting"
            class="flex w-full items-center justify-center gap-2 rounded-lg bg-[#4F46E5] px-4 py-2.5 text-sm font-medium text-white transition hover:bg-[#4338CA] disabled:cursor-not-allowed disabled:opacity-60"
          >
            <span
              v-if="submitting"
              class="h-4 w-4 animate-spin rounded-full border-2 border-white/30 border-t-white"
            />
            <span>{{ submitting ? '登录中...' : '登录工作台' }}</span>
            <ArrowRight v-if="!submitting" class="h-4 w-4" />
          </button>
        </form>
      </div>
    </div>
  </div>
</template>
