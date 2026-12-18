/**
 * PR2 independent notification & pending routes array (registered by PR4).
 */
export const notificationRoutes = [
  {
    path: '/notifications',
    name: 'MessageCenter',
    component: () => import('@/views/notifications/MessageCenter.vue'),
    meta: { title: '消息中心' }
  },
  {
    path: '/notifications/settings',
    name: 'NotificationSettings',
    component: () => import('@/views/notifications/NotificationSettings.vue'),
    meta: { title: '通知设置' }
  },
  {
    path: '/me/pending',
    name: 'PendingList',
    component: () => import('@/views/notifications/PendingList.vue'),
    meta: { title: '全部待处理' }
  }
]

export default notificationRoutes
