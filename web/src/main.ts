import { createApp } from 'vue'
import App from './App.vue'
import router from './router'
import { setUnauthorizedHandler } from './api/http'
import { useAuthStore } from './stores/auth'
import { useToast } from './stores/toast'
import './style.css'

const auth = useAuthStore()
const toast = useToast()

setUnauthorizedHandler(() => {
  auth.logout()
  if (router.currentRoute.value.name !== 'login') {
    toast.warning('登录状态已失效，请重新登录')
    router.replace({ name: 'login' })
  }
})

createApp(App).use(router).mount('#app')
