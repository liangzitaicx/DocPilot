import { ref } from 'vue'

export type ToastType = 'success' | 'error' | 'info' | 'warning'

export interface ToastItem {
  id: number
  type: ToastType
  message: string
  code?: number | string
}

const toasts = ref<ToastItem[]>([])
let nextId = 1

export function useToast() {
  function push(type: ToastType, message: string, code?: number | string, durationMs = 3600) {
    const id = nextId++
    toasts.value.push({ id, type, message, code })
    window.setTimeout(() => {
      dismiss(id)
    }, durationMs)
  }

  function dismiss(id: number) {
    const idx = toasts.value.findIndex((t) => t.id === id)
    if (idx !== -1) {
      toasts.value.splice(idx, 1)
    }
  }

  return {
    toasts,
    dismiss,
    success: (message: string) => push('success', message),
    error: (message: string, code?: number | string) => push('error', message, code, 4800),
    info: (message: string) => push('info', message),
    warning: (message: string) => push('warning', message, undefined, 4200),
  }
}
