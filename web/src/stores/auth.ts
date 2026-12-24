import { computed, ref } from 'vue'
import { authApi } from '@/api/endpoints'
import { clearStoredToken, getStoredToken, setStoredToken } from '@/api/http'
import { clearChatState } from '@/stores/chat'
import type { AuthUser, KbResponse } from '@/types/api'

const user = ref<AuthUser | null>(null)
const token = ref<string | null>(getStoredToken())
const initialized = ref(false)
const loading = ref(false)

export function useAuthStore() {
  const isAuthenticated = computed(() => Boolean(token.value && user.value))
  const isAdmin = computed(() => user.value?.role === 'ADMIN')
  const canManage = computed(() => user.value?.role === 'ADMIN' || user.value?.role === 'EDITOR')

  function canDeleteKb(kb: KbResponse): boolean {
    if (!user.value) return false
    return user.value.role === 'ADMIN' || kb.ownerId === user.value.userId
  }

  async function init() {
    if (initialized.value) return
    const saved = getStoredToken()
    token.value = saved
    if (!saved) {
      initialized.value = true
      return
    }
    loading.value = true
    try {
      user.value = await authApi.me()
    } catch {
      clearStoredToken()
      token.value = null
      user.value = null
    } finally {
      loading.value = false
      initialized.value = true
    }
  }

  async function login(username: string, password: string) {
    const res = await authApi.login(username, password)
    // 切换账号时清空上一位用户的本地对话缓存，防止跨账号看到他人会话内容。
    if (user.value?.userId !== res.user.userId) {
      clearChatState()
    }
    setStoredToken(res.token)
    token.value = res.token
    user.value = res.user
    initialized.value = true
    return res.user
  }

  function logout() {
    clearStoredToken()
    clearChatState()
    token.value = null
    user.value = null
  }

  return {
    user,
    token,
    initialized,
    loading,
    isAuthenticated,
    isAdmin,
    canManage,
    canDeleteKb,
    init,
    login,
    logout,
  }
}
