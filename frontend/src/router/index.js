import { createRouter, createWebHistory } from 'vue-router'
import { isDemoMode } from '@/demo/runtime'
import { lazyView } from '@/router/lazyView'
import { checkSpaces } from '@/stores/spaces'
import { useAuthStore } from '@/stores/auth'

const demoHomePath = '/dashboard'
const defaultHomePath = isDemoMode ? demoHomePath : '/dashboard'

const routes = [
  {
    path: '/login',
    name: 'Login',
    component: lazyView(() => import('@/views/LoginView.vue')),
    meta: { title: '登录', public: true }
  },
  {
    path: '/',
    component: lazyView(() => import('@/views/Layout.vue')),
    redirect: defaultHomePath,
    children: [
      {
        path: '/dashboard',
        name: 'Dashboard',
        component: lazyView(() => import('@/views/dashboard/Dashboard.vue')),
        meta: { title: '控制台' }
      },
      {
        path: '/datastudio',
        name: 'DataStudio',
        component: lazyView(() => import('@/views/datastudio/DataStudioNew.vue')),
        meta: { title: '数据开发', space: true }
      },
      {
        path: '/datastudio-new',
        redirect: (to) => ({ path: '/datastudio', query: to.query, hash: to.hash })
      },
      {
        path: '/domains',
        name: 'Domains',
        component: lazyView(() => import('@/views/domains/DomainManagement.vue')),
        meta: { title: '数据建模' }
      },
      {
        path: '/spaces',
        redirect: (to) => {
          if (to.query?.createTask) return { path: '/workflows', query: { tab: 'tasks', createTask: '1' } }
          if (to.query?.integration) return { path: '/integration' }
          if (typeof to.query?.redirect === 'string' && to.query.redirect.startsWith('/') && !to.query.redirect.startsWith('//')) {
            return to.query.redirect
          }
          return { path: '/datastudio' }
        }
      },
      {
        path: '/workflows',
        name: 'Workflows',
        component: lazyView(() => import('@/views/workflows/WorkflowManagement.vue')),
        meta: { title: '工作流', space: true }
      },
      {
        path: '/workflows/:id(\\d+)',
        name: 'WorkflowDetail',
        component: lazyView(() => import('@/views/workflows/WorkflowDetail.vue')),
        meta: { title: '工作流详情', space: true }
      },
      {
        path: '/tasks',
        redirect: { path: '/workflows', query: { tab: 'tasks' } }
      },

      {
        path: '/metadata-sync',
        name: 'MetadataSync',
        component: lazyView(() => import('@/views/settings/MetadataSync.vue')),
        meta: { title: '元数据采集', refreshAuth: true }
      },
      {
        path: '/tables/:id(\\d+)',
        name: 'TableDetail',
        component: lazyView(() => import('@/views/TableDetail.vue')),
        meta: { title: '表详情', space: true }
      },
      {
        path: '/my-access',
        name: 'MyAccess',
        component: lazyView(() => import('@/views/MyAccessView.vue')),
        meta: { title: '我的权限', refreshAuth: true }
      },
      {
        path: '/lineage',
        name: 'Lineage',
        component: lazyView(() => import('@/views/lineage/LineageView.vue')),
        meta: { title: '数据血缘', space: true }
      },
      {
        path: '/monitor',
        redirect: { path: '/workflows', query: { tab: 'monitor' } }
      },
      {
        path: '/inspection',
        name: 'Inspection',
        component: lazyView(() => import('@/views/inspection/InspectionView.vue')),
        meta: { title: '数据质量', space: true }
      },
      {
        path: '/recycle-bin',
        name: 'RecycleBin',
        component: lazyView(() => import('@/views/recycle/RecycleBin.vue')),
        meta: { title: '回收站', space: true }
      },
      {
        path: '/integration',
        name: 'Integration',
        component: lazyView(() => import('@/views/integration/DataIntegration.vue')),
        meta: { title: '数据集成', space: true }
      },
      {
        path: '/intelligent-query',
        name: 'IntelligentQuery',
        component: lazyView(() => import('@/views/IntelligentQueryRemoteEmbed.vue')),
        meta: { title: '智能问数' }
      },
      {
        path: '/intelligent-query/skills/:folder',
        redirect: (to) => ({ path: '/intelligent-query', query: to.query, hash: to.hash })
      },
      {
        path: '/intelligent-query/agents/:agentId',
        redirect: (to) => ({ path: '/intelligent-query', query: to.query, hash: to.hash })
      },
      {
        path: '/nl2sql',
        redirect: (to) => ({ path: '/intelligent-query', query: to.query, hash: to.hash })
      },
      {
        path: '/settings',
        name: 'Settings',
        component: lazyView(() => import('@/views/settings/ConfigurationManagement.vue')),
        meta: { title: '管理中心', refreshAuth: true }
      },
      {
        path: '/settings/skills',
        redirect: (to) => ({ path: '/intelligent-query', query: to.query, hash: to.hash })
      },
      {
        path: '/settings/skills/:folder',
        redirect: (to) => ({ path: '/intelligent-query', query: to.query, hash: to.hash })
      },
      {
        path: '/playground',
        redirect: '/playground/tabs'
      },
      {
        path: '/playground/tabs',
        name: 'TabPlayground',
        component: lazyView(() => import('@/views/playground/TabPlayground.vue')),
        meta: { title: 'Tab Playground' }
      }
    ]
  }
]

const router = createRouter({
  history: createWebHistory(),
  routes
})

export const shouldRefreshAuthOnRoute = (to) =>
  Boolean(to?.meta?.admin || to?.meta?.refreshAuth)

export const createAuthGuard = (getAuthStore = useAuthStore) => async (to) => {
  if (to.meta?.public) {
    return true
  }
  const authStore = getAuthStore()
  if (!authStore.initialized) {
    await authStore.fetchMe()
  } else if (shouldRefreshAuthOnRoute(to)) {
    await authStore.refreshMe()
  }
  if (!authStore.isLoggedIn) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }
  if (to.meta?.admin && !authStore.isAdmin) return '/lineage'
  return true
}

if (!isDemoMode) {
  router.beforeEach(createAuthGuard())
  router.beforeResolve(checkSpaces)
}

if (isDemoMode) {
  const allowedPrefixes = [
    '/dashboard',
    '/domains',
    '/workflows',
    '/tasks',
    '/monitor',
    '/lineage',
    '/datastudio',
    '/datastudio-new',
    '/intelligent-query',
    '/nl2sql'
  ]

  router.beforeEach((to) => {
    if (to.path === '/') {
      return true
    }
    if (allowedPrefixes.some((prefix) => to.path.startsWith(prefix))) {
      return true
    }
    return { path: demoHomePath }
  })
}

export default router
