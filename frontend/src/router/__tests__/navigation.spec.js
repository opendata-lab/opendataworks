import { describe, it, expect } from 'vitest'
import { navigationModules, getNavigationModules, getModuleMenus, resolveNavigation } from '../navigation'

describe('门户导航', () => {
  it('数据开发入口指向 /datastudio，保留顶部智能问数独立入口且没有空侧栏', () => {
    expect(navigationModules.map(m => m.label)).toEqual(['数据开发', '数据治理', '智能问数', '管理中心'])
    expect(navigationModules.find(m => m.key === 'development').target).toBe('/datastudio')
    expect(navigationModules.find(m => m.key === 'management').target).toBe('/settings?tab=members')
    expect(getModuleMenus('query')).toEqual([])
    expect(resolveNavigation({ path: '/intelligent-query' }).moduleKey).toBe('query')
  })

  it('顶部管理中心按角色显示：普通成员不可见，空间管理员和平台管理员可见', () => {
    expect(getNavigationModules({ isAdmin: false, isSpaceAdmin: false }).map(m => m.key)).toEqual(['development', 'governance', 'query'])
    expect(getNavigationModules({ isAdmin: false, isSpaceAdmin: true }).map(m => m.key)).toEqual(['development', 'governance', 'query', 'management'])
    expect(getNavigationModules({ isAdmin: true, isSpaceAdmin: false }).map(m => m.key)).toEqual(['development', 'governance', 'query', 'management'])
    expect(getNavigationModules({ isAdmin: true, isSpaceAdmin: true, demo: true }).map(m => m.key)).toEqual(['development', 'governance', 'query'])
  })

  it('工作流详情仍属于任务调度，管理子页由 query 高亮', () => {
    expect(resolveNavigation({ path: '/workflows/42' })).toMatchObject({ moduleKey: 'development', key: 'scheduling' })
    expect(resolveNavigation({ path: '/settings' })).toMatchObject({ moduleKey: 'management', key: 'members', title: '成员' })
    expect(resolveNavigation({ path: '/settings', query: { tab: 'spaces' } })).toMatchObject({ moduleKey: 'management', key: 'spaces', title: '空间' })
    expect(resolveNavigation({ path: '/settings', query: { tab: 'compute' } })).toMatchObject({ moduleKey: 'management', key: 'compute', title: '计算源' })
    expect(resolveNavigation({ path: '/settings', query: { tab: 'minio' } })).toMatchObject({ moduleKey: 'management', key: 'minio', title: 'MinIO' })
  })

  it('采集只对平台管理员显示，不显示未实现功能', () => {
    expect(getModuleMenus('governance')[0].children.map(n => n.key)).toEqual(['lineage'])
    expect(getModuleMenus('governance', { isAdmin: true })[0].children.map(n => n.key)).toEqual(['metadata', 'lineage'])
  })

  it('管理中心左侧按空间设置与平台设置分组并控制可见性', () => {
    expect(getModuleMenus('management', { isAdmin: false, isSpaceAdmin: false })).toEqual([])

    const spaceAdminMenus = getModuleMenus('management', { isAdmin: false, isSpaceAdmin: true })
    expect(spaceAdminMenus.map(g => g.label)).toEqual(['空间设置'])
    expect(spaceAdminMenus[0].children.map(n => n.key)).toEqual(['members', 'datasource'])

    const platformAdminMenus = getModuleMenus('management', { isAdmin: true, isSpaceAdmin: false })
    expect(platformAdminMenus.map(g => g.label)).toEqual(['空间设置', '平台设置'])
    expect(platformAdminMenus[0].children.map(n => n.key)).toEqual(['members', 'datasource'])
    expect(platformAdminMenus[1].children.map(n => n.key)).toEqual(['spaces', 'compute', 'users', 'dolphin', 'minio', 'retention', 'agent'])

    expect(resolveNavigation({ path: '/settings', query: { tab: 'users' } })).toMatchObject({
      moduleKey: 'management',
      key: 'users',
      title: '账号管理'
    })
  })

  it('演示模式不显示管理和采集', () => {
    expect(getModuleMenus('management', { demo: true, isAdmin: true, isSpaceAdmin: true })).toEqual([])
    expect(getModuleMenus('governance', { demo: true, isAdmin: true })[0].children.map(n => n.key)).toEqual(['lineage'])
  })
})
