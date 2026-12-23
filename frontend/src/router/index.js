import { createRouter, createWebHistory } from 'vue-router'
import { isDemoMode } from '@/demo/runtime'
import { lazyView } from '@/router/lazyView'
import { discoveryRoutes } from '@/router/discovery'
import { notificationRoutes } from '@/router/notifications'
import { resolveNavigation } from '@/router/navigation'
import { checkSpaces } from '@/stores/spaces'
import { useAuthStore } from '@/stores/auth'

const demoHomePath = '/home'
const defaultHomePath = isDemoMode ? demoHomePath : '/home'
const wrappedNotificationRoutes = notificationRoutes.map((record) =>
  typeof record.component === 'function' ? { ...record, component: lazyView(record.component) } : record
)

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
        path: '/home',
        name: 'Home',
        component: lazyView(() => import('@/views/home/HomeView.vue')),
        meta: { title: '首页' }
      },
      {
        path: '/me/recent',
        name: 'PersonalRecent',
        component: lazyView(() => import('@/views/home/PersonalList.vue')),
        meta: { title: '全部最近访问', personalKind: 'recent' }
      },
      {
        path: '/me/favorites',
        name: 'PersonalFavorites',
        component: lazyView(() => import('@/views/home/PersonalList.vue')),
        meta: { title: '我的全部收藏', personalKind: 'favorite' }
      },
      {
        path: '/dashboard',
        redirect: '/home'
      },
      ...discoveryRoutes,
      ...wrappedNotificationRoutes,
      {
        path: '/data-overview',
        name: 'DataOverview',
        component: lazyView(() => import('@/views/dashboard/DataOverview.vue')),
        meta: { title: '数据总览' }
      },
      {
        path: '/ops-overview',
        name: 'OpsOverview',
        component: lazyView(() => import('@/views/dashboard/OpsOverview.vue')),
        meta: { title: '运维概览' }
      },
      {
        path: '/runs',
        name: 'Runs',
        component: lazyView(() => import('@/views/executions/ExecutionMonitor.vue')),
        meta: { title: '运行记录' }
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
          if (to.query?.createTask) return { path: '/tasks', query: { createTask: '1' } }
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
        component: lazyView(() => import('@/views/workflows/WorkflowList.vue')),
        meta: { title: '工作流', space: true },
        beforeEnter: (to) => {
          const { tab, ...rest } = to.query || {}
          if (tab === 'tasks') return { path: '/tasks', query: rest, replace: true }
          if (tab === 'monitor') return { path: '/runs', query: rest, replace: true }
          if (tab === 'workflows') return { path: '/workflows', query: rest, replace: true }
          return true
        }
      },
      {
        path: '/workflows/:id(\\d+)',
        name: 'WorkflowDetail',
        component: lazyView(() => import('@/views/workflows/WorkflowDetail.vue')),
        meta: { title: '工作流详情', space: true }
      },
      {
        path: '/tasks',
        name: 'Tasks',
        component: lazyView(() => import('@/views/tasks/TaskList.vue')),
        meta: { title: '任务', space: true }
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
        redirect: (to) => ({ path: '/runs', query: to.query, hash: to.hash })
      },
      {
        path: '/quality',
        name: 'Quality',
        component: lazyView(() => import('@/views/quality/QualityView.vue')),
        meta: { title: '数据质量', space: true }
      },
      {
        path: '/inspection',
        name: 'Inspection',
        component: lazyView(() => import('@/views/inspection/InspectionView.vue')),
        meta: { title: '数据质量', space: true }
      },
      {
        path: '/backup',
        name: 'BackupRecords',
        component: lazyView(() => import('@/views/backup/BackupRecords.vue')),
        meta: { title: '备份', space: true }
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
    '/home',
    '/me/recent',
    '/me/favorites',
    '/dashboard',
    '/search',
    '/catalog',
    '/tables',
    '/notifications',
    '/me/pending',
    '/data-overview',
    '/ops-overview',
    '/runs',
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

router.afterEach((to) => {
  if (typeof document !== 'undefined') {
    const title = resolveNavigation(to).title || to.meta?.title || '数据门户'
    document.title = `${title} - 数据门户`
  }
})

export default router
