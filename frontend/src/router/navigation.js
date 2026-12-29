// 模块仅组织现有路由；不存在的资产功能不生成入口。
export const navigationModules = [
  { key: 'home', label: '首页', icon: 'HomeFilled', target: '/home' },
  { key: 'development', label: '数据开发', icon: 'DataLine', target: '/datastudio' },
  { key: 'operations', label: '运维中心', icon: 'Monitor', target: '/ops-overview' },
  { key: 'governance', label: '数据治理', icon: 'Connection', target: '/data-overview' },
  { key: 'query', label: '智能问数', icon: 'ChatDotRound', target: '/intelligent-query' },
  { key: 'management', label: '管理中心', icon: 'Setting', target: '/settings?tab=members' }
]

export const moduleMenus = {
  development: [
    { key: 'studio', label: '数据开发', icon: 'DataLine', target: '/datastudio' },
    { key: 'integration', label: '数据集成', icon: 'Link', target: '/integration', demo: false },
    { key: 'workflows', label: '工作流', icon: 'Share', target: '/workflows' },
    { key: 'tasks', label: '任务', icon: 'List', target: '/tasks' },
    // 只给当前空间的管理员（库的可见性按当前空间算）
    { key: 'backup-records', label: '备份', icon: 'FolderChecked', target: '/backup', currentSpaceAdmin: true, demo: false },
    { key: 'recycle', label: '回收站', icon: 'Delete', target: '/recycle-bin', demo: false }
  ],
  operations: [
    { key: 'ops-overview', label: '运维概览', icon: 'DataBoard', target: '/ops-overview' },
    { key: 'runs', label: '运行记录', icon: 'Monitor', target: '/runs' }
  ],
  governance: [
    { key: 'data-overview', label: '数据总览', icon: 'DataBoard', target: '/data-overview' },
    { key: 'map', label: '数据地图', icon: 'Connection', children: [
      { key: 'catalog', label: '数据目录', icon: 'Collection', target: '/catalog' },
      { key: 'lineage', label: '数据血缘', icon: 'Connection', target: '/lineage' },
      { key: 'metadata', label: '元数据采集', icon: 'Download', target: '/metadata-sync', spaceAdmin: true, demo: false }
    ] },
    { key: 'quality', label: '数据质量', icon: 'Warning', target: '/quality', demo: false },
    { key: 'modeling', label: '数仓规划', icon: 'Collection', target: '/domains' }
  ],
  management: [
    { key: 'space-settings', label: '空间设置', group: true, spaceAdmin: true, children: [
      { key: 'members', label: '成员', icon: 'UserFilled', target: '/settings?tab=members' },
      { key: 'datasource', label: '数据源', icon: 'Coin', target: '/settings?tab=datasource' },
      { key: 'alert-rules', label: '告警规则', icon: 'Bell', target: '/settings?tab=alert-rules' },
      { key: 'space-audit', label: '操作审计', icon: 'List', target: '/settings?tab=space-audit' }
    ] },
    { key: 'platform-settings', label: '平台设置', group: true, admin: true, children: [
      { key: 'spaces', label: '空间', icon: 'Grid', target: '/settings?tab=spaces', admin: true },
      { key: 'compute', label: '计算源', icon: 'Monitor', target: '/settings?tab=compute', admin: true },
      { key: 'backup', label: '数据备份', icon: 'FolderChecked', target: '/settings?tab=backup', admin: true },
      { key: 'users', label: '账号管理', icon: 'User', target: '/settings?tab=users', admin: true },
      { key: 'dolphin', label: '调度引擎', icon: 'Cpu', target: '/settings?tab=dolphin', admin: true },
      { key: 'minio', label: 'MinIO', icon: 'FolderOpened', target: '/settings?tab=minio', admin: true },
      { key: 'retention', label: '回收站设置', icon: 'Delete', target: '/settings?tab=retention', admin: true },
      { key: 'agent', label: '智能助手', icon: 'MagicStick', target: '/settings?tab=agent', admin: true },
      { key: 'alert-channels', label: '告警通道', icon: 'Bell', target: '/settings?tab=alert-channels', admin: true },
      { key: 'audit', label: '操作审计', icon: 'List', target: '/settings?tab=audit', admin: true }
    ] }
  ]
}

export const managementTabs = ['members', 'datasource', 'alert-rules', 'space-audit', 'spaces', 'compute', 'backup', 'users', 'dolphin', 'minio', 'retention', 'agent', 'alert-channels', 'audit']
export const platformManagementTabs = ['spaces', 'compute', 'backup', 'users', 'dolphin', 'minio', 'retention', 'agent', 'alert-channels', 'audit']

export function getNavigationModules({ isAdmin = false, isSpaceAdmin = false, demo = false } = {}) {
  return navigationModules.filter(item => item.key !== 'management' || (!demo && (isAdmin || isSpaceAdmin)))
}

export function getModuleMenus(moduleKey, { isAdmin = false, isSpaceAdmin = false, isCurrentSpaceAdmin = false, demo = false } = {}) {
  const canAccess = item => (!item.admin || isAdmin) && (!item.spaceAdmin || isAdmin || isSpaceAdmin)
    && (!item.currentSpaceAdmin || isCurrentSpaceAdmin)
  return (moduleMenus[moduleKey] || []).flatMap(item => {
    if (!canAccess(item) || (demo && (item.demo === false || moduleKey === 'management'))) return []
    if (!item.children) return [item]
    const children = item.children.filter(child => canAccess(child) && (!demo || child.demo !== false))
    return children.length ? [{ ...item, children }] : []
  })
}

export function resolveNavigation(route) {
  const path = route.path || ''
  let moduleKey = '', key = ''
  if (path === '/home' || path === '/') { moduleKey = 'home'; key = 'home' }
  else if (path === '/datastudio' || path === '/datastudio-new') { moduleKey = 'development'; key = 'studio' }
  else if (path === '/integration') { moduleKey = 'development'; key = 'integration' }
  else if (path === '/recycle-bin') { moduleKey = 'development'; key = 'recycle' }
  else if (path === '/backup') { moduleKey = 'development'; key = 'backup-records' }
  else if (path === '/domains') { moduleKey = 'governance'; key = 'modeling' }
  else if (path === '/ops-overview') { moduleKey = 'operations'; key = 'ops-overview' }
  else if (/^\/workflows(\/|$)/.test(path)) { moduleKey = 'development'; key = 'workflows' }
  else if (/^\/tasks(\/|$)/.test(path)) { moduleKey = 'development'; key = 'tasks' }
  else if (/^\/(runs|monitor)(\/|$)/.test(path)) { moduleKey = 'operations'; key = 'runs' }
  else if (path === '/catalog' || /^\/tables(\/|$)/.test(path)) { moduleKey = 'governance'; key = 'catalog' }
  else if (path === '/data-overview') { moduleKey = 'governance'; key = 'data-overview' }
  else if (path === '/metadata-sync') { moduleKey = 'governance'; key = 'metadata' }
  else if (path === '/lineage') { moduleKey = 'governance'; key = 'lineage' }
  else if (path === '/quality') { moduleKey = 'governance'; key = 'quality' }
  else if (/^\/(intelligent-query|nl2sql)(\/|$)/.test(path)) { moduleKey = 'query'; key = 'query' }
  else if (path === '/settings') {
    moduleKey = 'management'
    key = managementTabs.includes(route.query?.tab) ? route.query.tab : 'members'
  }
  const leaves = Object.values(moduleMenus).flatMap(items => items.flatMap(item => item.children || [item]))
  const title = path.startsWith('/workflows/')
    ? '工作流详情'
    : path.startsWith('/tables/')
      ? '表详情'
      : key === 'home'
        ? '首页'
        : key === 'query'
          ? '智能问数'
          : leaves.find(item => item.key === key)?.label
  return { moduleKey, key, title: title || route.meta?.title || '首页' }
}
