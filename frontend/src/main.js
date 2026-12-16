import { createApp } from 'vue'
import { createPinia } from 'pinia'
import router from './router'
import App from './App.vue'
import { isDemoMode } from '@/demo/runtime'
import { useSpaceStore } from './stores/spaces'
import { useAuthStore } from '@/stores/auth'
import {
  attachWindowReturnAuthRefresh,
  createIdentityRefresh,
  createUnauthorizedRedirect,
  setForbiddenHandler,
  setUnauthorizedHandler
} from '@/utils/authRedirect'
import './styles/variables.css'

const app = createApp(App)
const pinia = createPinia()

app.use(pinia)
app.use(router)

// 组合根接线：request.js 只依赖零依赖的 authRedirect，router / store 在这里注入
const authStore = useAuthStore(pinia)
setUnauthorizedHandler(createUnauthorizedRedirect({ router, authStore }))
const refreshAuth = createIdentityRefresh({ router, authStore })
const spaces = useSpaceStore(pinia)
const refreshIdentity = async () => {
  if (await refreshAuth()) await spaces.refresh()
}
setForbiddenHandler(refreshIdentity)
if (!isDemoMode) {
  attachWindowReturnAuthRefresh(refreshIdentity)
}

app.mount('#app')
