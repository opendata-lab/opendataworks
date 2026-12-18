import { lazyView } from '@/router/lazyView'

export const discoveryRoutes = [
  {
    path: '/search',
    name: 'SearchResults',
    component: lazyView(() => import('@/views/discovery/SearchResults.vue')),
    meta: { title: '全局搜索' }
  },
  {
    path: '/catalog',
    name: 'DataCatalog',
    component: lazyView(() => import('@/views/discovery/DataCatalog.vue')),
    meta: { title: '数据目录' }
  }
]

export default discoveryRoutes
