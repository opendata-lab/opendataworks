import { describe, it, expect } from 'vitest'
import { navigationModules, getNavigationModules, getModuleMenus, resolveNavigation } from '../navigation'

describe('门户导航', () => {
  it('顶部按首页、数据开发、数据治理、智能问数、管理中心顺序排列，治理默认数据目录，首页与智能问数无侧栏', () => {
    expect(navigationModules.map(m => m.label)).toEqual(['首页', '数据开发', '数据治理', '智能问数', '管理中心'])
    expect(navigationModules.find(m => m.key === 'home').target).toBe('/home')
    expect(navigationModules.find(m => m.key === 'development').target).toBe('/datastudio')
    expect(navigationModules.find(m => m.key === 'governance').target).toBe('/catalog')
    expect(navigationModules.find(m => m.key === 'management').target).toBe('/settings?tab=members')
    expect(getModuleMenus('home')).toEqual([])
    expect(getModuleMenus('query')).toEqual([])
    expect(resolveNavigation({ path: '/home' })).toMatchObject({ moduleKey: 'home', key: 'home', title: '首页' })
    expect(resolveNavigation({ path: '/catalog' })).toMatchObject({ moduleKey: 'governance', key: 'catalog', title: '数据目录' })
    expect(resolveNavigation({ path: '/tables/42' })).toMatchObject({ moduleKey: 'governance', key: 'catalog', title: '表详情' })
    expect(resolveNavigation({ path: '/intelligent-query' }).moduleKey).toBe('query')
  })

  it('顶部管理中心按角色显示：普通成员不可见，空间管理员和平台管理员可见', () => {
    expect(getNavigationModules({ isAdmin: false, isSpaceAdmin: false }).map(m => m.key)).toEqual(['home', 'development', 'governance', 'query'])
    expect(getNavigationModules({ isAdmin: false, isSpaceAdmin: true }).map(m => m.key)).toEqual(['home', 'development', 'governance', 'query', 'management'])
    expect(getNavigationModules({ isAdmin: true, isSpaceAdmin: false }).map(m => m.key)).toEqual(['home', 'development', 'governance', 'query', 'management'])
    expect(getNavigationModules({ isAdmin: true, isSpaceAdmin: true, demo: true }).map(m => m.key)).toEqual(['home', 'development', 'governance', 'query'])
  })

  it('任务调度拆为可展开四子项，工作流详情归工作流，管理子页由 query 高亮', () => {
    const devMenus = getModuleMenus('development')
    const scheduling = devMenus.find(m => m.key === 'scheduling')
    expect(scheduling.children.map(c => c.key)).toEqual(['ops-overview', 'workflows', 'tasks', 'runs'])
    expect(resolveNavigation({ path: '/ops-overview' })).toMatchObject({ moduleKey: 'development', key: 'ops-overview', title: '运维概览' })
    expect(resolveNavigation({ path: '/workflows' })).toMatchObject({ moduleKey: 'development', key: 'workflows', title: '工作流' })
    expect(resolveNavigation({ path: '/workflows/42' })).toMatchObject({ moduleKey: 'development', key: 'workflows', title: '工作流详情' })
    expect(resolveNavigation({ path: '/tasks' })).toMatchObject({ moduleKey: 'development', key: 'tasks', title: '任务' })
    expect(resolveNavigation({ path: '/runs' })).toMatchObject({ moduleKey: 'development', key: 'runs', title: '运行记录' })
    expect(resolveNavigation({ path: '/data-overview' })).toMatchObject({ moduleKey: 'governance', key: 'data-overview', title: '数据总览' })
    expect(resolveNavigation({ path: '/settings' })).toMatchObject({ moduleKey: 'management', key: 'members', title: '成员' })
    expect(resolveNavigation({ path: '/settings', query: { tab: 'spaces' } })).toMatchObject({ moduleKey: 'management', key: 'spaces', title: '空间' })
    expect(resolveNavigation({ path: '/settings', query: { tab: 'compute' } })).toMatchObject({ moduleKey: 'management', key: 'compute', title: '计算源' })
    expect(resolveNavigation({ path: '/settings', query: { tab: 'minio' } })).toMatchObject({ moduleKey: 'management', key: 'minio', title: 'MinIO' })
  })

  it('采集只对管理员显示，数据地图依次包含数据目录、数据总览、元数据采集与数据血缘', () => {
    expect(getModuleMenus('governance')[0].children.map(n => n.key)).toEqual(['catalog', 'data-overview', 'lineage'])
    expect(getModuleMenus('governance', { isAdmin: true })[0].children.map(n => n.key)).toEqual(['catalog', 'data-overview', 'metadata', 'lineage'])
  })

  it('管理中心左侧按空间设置与平台设置分组并控制可见性', () => {
    expect(getModuleMenus('management', { isAdmin: false, isSpaceAdmin: false })).toEqual([])

    const spaceAdminMenus = getModuleMenus('management', { isAdmin: false, isSpaceAdmin: true })
    expect(spaceAdminMenus.map(g => g.label)).toEqual(['空间设置'])
    expect(spaceAdminMenus[0].children.map(n => n.key)).toEqual(['members', 'datasource'])

    const platformAdminMenus = getModuleMenus('management', { isAdmin: true, isSpaceAdmin: false })
    expect(platformAdminMenus.map(g => g.label)).toEqual(['空间设置', '平台设置'])
    expect(platformAdminMenus[0].children.map(n => n.key)).toEqual(['members', 'datasource'])
    expect(platformAdminMenus[1].children.map(n => n.key)).toEqual(['spaces', 'compute', 'backup', 'users', 'dolphin', 'minio', 'retention', 'agent'])
    expect(resolveNavigation({ path: '/settings', query: { tab: 'backup' } })).toMatchObject({
      moduleKey: 'management',
      key: 'backup',
      title: '数据备份'
    })

    expect(resolveNavigation({ path: '/settings', query: { tab: 'users' } })).toMatchObject({
      moduleKey: 'management',
      key: 'users',
      title: '账号管理'
    })
  })

  it('演示模式不显示管理和采集', () => {
    expect(getModuleMenus('management', { demo: true, isAdmin: true, isSpaceAdmin: true })).toEqual([])
    expect(getModuleMenus('governance', { demo: true, isAdmin: true })[0].children.map(n => n.key)).toEqual(['catalog', 'data-overview', 'lineage'])
  })
  it('备份记录只给当前空间的管理员，其他空间的管理员身份不算', () => {
    const keys = opts => getModuleMenus('development', opts).map(item => item.key)
    expect(keys({ isCurrentSpaceAdmin: true })).toContain('backup-records')
    expect(keys({ isSpaceAdmin: true, isCurrentSpaceAdmin: false })).not.toContain('backup-records')
    expect(keys({ isAdmin: true, isCurrentSpaceAdmin: false })).not.toContain('backup-records')
    expect(resolveNavigation({ path: '/backup', query: {} })).toMatchObject({ moduleKey: 'development', key: 'backup-records', title: '备份' })
  })
})
