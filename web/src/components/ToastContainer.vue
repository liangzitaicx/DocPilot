<script setup lang="ts">
import { useToast } from '@/stores/toast'
import { CheckCircle2, AlertCircle, Info, AlertTriangle, X } from 'lucide-vue-next'

const { toasts, dismiss } = useToast()

const styleMap = {
  success: 'bg-white border-emerald-200 text-slate-800',
  error: 'bg-white border-rose-200 text-slate-800',
  warning: 'bg-white border-amber-200 text-slate-800',
  info: 'bg-white border-indigo-200 text-slate-800',
}

const iconColorMap = {
  success: 'text-emerald-600',
  error: 'text-rose-600',
  warning: 'text-amber-600',
  info: 'text-indigo-600',
}
</script>

<template>
  <div
    class="pointer-events-none fixed right-5 top-5 z-50 flex w-full max-w-sm flex-col gap-2.5"
    aria-live="polite"
  >
    <TransitionGroup
      enter-active-class="transition duration-200 ease-out"
      enter-from-class="translate-x-4 opacity-0"
      enter-to-class="translate-x-0 opacity-100"
      leave-active-class="transition duration-150 ease-in"
      leave-from-class="translate-x-0 opacity-100"
      leave-to-class="translate-x-4 opacity-0"
    >
      <div
        v-for="item in toasts"
        :key="item.id"
        :class="[
          'pointer-events-auto flex items-start gap-3 rounded-xl border px-4 py-3 shadow-lg shadow-slate-900/5',
          styleMap[item.type],
        ]"
      >
        <CheckCircle2 v-if="item.type === 'success'" :class="['mt-0.5 h-4 w-4 shrink-0', iconColorMap.success]" />
        <AlertCircle v-else-if="item.type === 'error'" :class="['mt-0.5 h-4 w-4 shrink-0', iconColorMap.error]" />
        <AlertTriangle v-else-if="item.type === 'warning'" :class="['mt-0.5 h-4 w-4 shrink-0', iconColorMap.warning]" />
        <Info v-else :class="['mt-0.5 h-4 w-4 shrink-0', iconColorMap.info]" />

        <div class="min-w-0 flex-1 text-sm leading-5">
          <div class="font-medium text-slate-800">{{ item.message }}</div>
          <div v-if="item.code !== undefined" class="mt-0.5 font-mono text-xs text-slate-500">
            CODE {{ item.code }}
          </div>
        </div>

        <button
          type="button"
          class="rounded-md p-0.5 text-slate-400 transition hover:bg-slate-100 hover:text-slate-600"
          @click="dismiss(item.id)"
        >
          <X class="h-4 w-4" />
        </button>
      </div>
    </TransitionGroup>
  </div>
</template>
