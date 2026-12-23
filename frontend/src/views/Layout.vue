<template>
  <el-container class="layout-container" :style="widgetLayoutStyle">
    <el-header height="var(--odw-nav-height)">
      <div class="header-wrapper">
        <router-link class="logo" to="/home" aria-label="返回首页">
          <picture class="logo-icon">
            <source srcset="/opendataworks-icon-dark.svg" media="(prefers-color-scheme: dark)">
            <img src="/opendataworks-icon-light.svg" alt="OpenDataWorks 图标">
          </picture>
          <h2>数据门户</h2>
          <el-tag v-if="isDemoMode" size="small" effect="dark" class="demo-tag">演示环境</el-tag>
        </router-link>
        <el-menu
          :default-active="activeMenu"
          mode="horizontal"
          :ellipsis="false"
          @select="navigateModule"
          class="menu"
        >
          <el-menu-item
            v-for="item in menuItems"
            :key="item.key"
            :index="item.key"
            @mouseenter="preloadMenuRoute(item.target)"
            @focus="preloadMenuRoute(item.target)"
          >
            <el-icon><component :is="navigationIcons[item.icon]" /></el-icon>
            <span>{{ item.label }}</span>
          </el-menu-item>
        </el-menu>
        <div v-if="!isDemoMode" class="user-area">
          <el-select
            v-if="authStore.currentUser && showSpaceSwitcher"
            :model-value="switcherValue"
            size="small"
            class="space-switcher"
            data-testid="space-switcher"
            aria-label="切换空间"
            placeholder="选择空间"
            @change="handleSpaceSwitch"
          >
            <el-option
              v-for="item in switcherOptions"
              :key="item.value"
              :value="item.value"
              :label="item.label"
            />
            <template v-if="switcherMode === 'admin'" #footer>
              <span class="space-switcher-hint">只列出你能管理的空间</span>
            </template>
            <template v-else-if="authStore.isAdmin" #footer>
              <el-button link type="primary" size="small" class="space-switcher-manage" data-testid="manage-spaces-btn" @click="goManageSpaces">
                管理空间
              </el-button>
            </template>
          </el-select>
          <AiAssistantTrigger class="topbar-assistant" :prompts="assistantPrompts" />
          <GlobalSearch
            v-if="authStore.currentUser && showTopbarSearch"
            ref="topbarSearchRef"
            variant="topbar"
            :model-value="topbarSearchQuery"
            :current-space-id="currentSpaceId"
          />
          <NotificationBell v-if="authStore.currentUser" class="topbar-bell" />
          <el-dropdown v-if="authStore.currentUser" trigger="click" @command="handleUserCommand">
            <span class="user-trigger" aria-label="用户菜单">
              <el-icon><User /></el-icon>
              <span class="user-name">{{ authStore.currentUser.nickname || authStore.currentUser.username }}</span>
              <el-icon><ArrowDown /></el-icon>
            </span>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item command="myAccess">我的权限</el-dropdown-item>
                <el-dropdown-item v-if="isLocalAuth" command="changePassword">修改密码</el-dropdown-item>
                <el-dropdown-item command="logout" divided>退出登录</el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </div>
      </div>
    </el-header>

    <div class="portal-workspace">
      <aside v-if="sidebarItems.length" class="module-sidebar" :class="{ 'is-collapsed': sidebarCollapsed }">
        <el-button class="sidebar-toggle" text :aria-expanded="!sidebarCollapsed" :aria-label="sidebarCollapsed ? '展开导航' : '收起导航'" @click="sidebarCollapsed = !sidebarCollapsed">
          <el-icon><Expand v-if="sidebarCollapsed" /><Fold v-else /></el-icon>
          <span v-if="!sidebarCollapsed">{{ activeModuleLabel }}</span>
        </el-button>
        <el-menu :key="activeMenu" class="module-menu" :default-active="activeLeaf" :default-openeds="['map', 'scheduling']" :collapse="sidebarCollapsed" @select="navigateLeaf">
          <template v-for="item in sidebarItems" :key="item.key">
            <el-menu-item-group v-if="item.group" :title="sidebarCollapsed ? '' : item.label" :data-group="item.key">
              <el-menu-item v-for="child in item.children" :key="child.key" :index="child.key"><el-icon><component :is="navigationIcons[child.icon]" /></el-icon><span>{{ child.label }}</span></el-menu-item>
            </el-menu-item-group>
            <el-sub-menu v-else-if="item.children" :index="item.key">
              <template #title><el-icon><component :is="navigationIcons[item.icon]" /></el-icon><span>{{ item.label }}</span></template>
              <el-menu-item v-for="child in item.children" :key="child.key" :index="child.key"><el-icon><component :is="navigationIcons[child.icon]" /></el-icon><span>{{ child.label }}</span></el-menu-item>
            </el-sub-menu>
            <el-menu-item v-else :index="item.key"><el-icon><component :is="navigationIcons[item.icon]" /></el-icon><span>{{ item.label }}</span></el-menu-item>
          </template>
        </el-menu>
      </aside>
    <el-main>
      <div class="portal-page-content">
        <DevelopmentScope v-if="space" :key="scopeKey" :space="space"><router-view /></DevelopmentScope>
        <router-view v-else-if="isDemoMode || canRenderGlobalPage" :key="authStore.currentUser?.userId" />
        <el-empty v-else :description="spaces.items.length ? '当前空间不可用' : '你还没有加入任何空间，请联系空间管理员'">
          <el-button v-if="spaces.items.length" type="primary" @click="handleSpaceSwitch(spaces.items[0].id)">
            切换到「{{ spaces.items[0].name }}」
          </el-button>
        </el-empty>
      </div>
    </el-main>
    </div>

    <el-dialog v-model="passwordDialogVisible" title="修改密码" width="420px">
      <el-form
        ref="passwordFormRef"
        :model="passwordForm"
        :rules="passwordRules"
        label-width="80px"
      >
        <el-form-item label="原密码" prop="oldPassword">
          <el-input v-model="passwordForm.oldPassword" type="password" show-password />
        </el-form-item>
        <el-form-item label="新密码" prop="newPassword">
          <el-input v-model="passwordForm.newPassword" type="password" show-password />
        </el-form-item>
        <el-form-item label="确认密码" prop="confirmPassword">
          <el-input v-model="passwordForm.confirmPassword" type="password" show-password />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="passwordDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="passwordSubmitting" @click="submitChangePassword">确定</el-button>
      </template>
    </el-dialog>

  </el-container>
</template>

<script setup>
import { computed, onMounted, onBeforeUnmount, provide, readonly, reactive, ref, watch } from 'vue'
import { isNavigationFailure, NavigationFailureType, useRoute, useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { DataBoard, DataLine, Connection, Collection, Warning, Setting, Share, Link, List, ChatDotRound, User, UserFilled, Grid, Monitor, ArrowDown, Download, Coin, Cpu, FolderOpened, FolderChecked, MagicStick, Expand, Fold, Delete, HomeFilled } from '@element-plus/icons-vue'
import { isDemoMode } from '@/demo/runtime'
import { preloadRouteComponents, scheduleRouteWarmup } from '@/router/routeWarmup'
import { loadDataAgentWidgetScript, loadPortalWidgetConfig, portalWidgetIdentity } from '@/utils/dataagentWidgetLoader'
import AiAssistantTrigger from '@/components/AiAssistantTrigger.vue'
import GlobalSearch from '@/components/GlobalSearch.vue'
import NotificationBell from '@/components/NotificationBell.vue'
import { FLOATING_WIDGET_KEY } from '@/utils/floatingWidget'
import { PORTAL_SEARCH_FOCUS_KEY } from '@/utils/portalSearchFocus'
import { spaceRoles, useSpaceStore } from '@/stores/spaces'
import { registerSpaceIdGetter } from '@/utils/spaceScope'
import { isSpaceAdminRoute, selectedSummaryValue, summaryScopeFor } from '@/router/spaceScope'
import DevelopmentScope from './spaces/DevelopmentScope.vue'
import { useAuthStore } from '@/stores/auth'
import { authApi } from '@/api/auth'
import { notifyError } from '@/utils/errorNotification'
import { navigationModules, getNavigationModules, getModuleMenus, resolveNavigation } from '@/router/navigation'

const workflowPrompts = {
  workflows: ['帮我查看工作流发布趋势', '帮我分析工作流调度依赖', '帮我解释工作流发布流程'],
  tasks: ['帮我查询任务执行情况', '帮我分析任务之间的依赖', '帮我检查任务 SQL'],
  monitor: ['帮我分析工作流执行失败原因', '帮我查看工作流运行趋势', '帮我分析运行耗时较长的工作流']
}
const dataStudioPrompts = ['帮我编写数据查询 SQL', '帮我分析数据表结构', '帮我设计数仓分层模型']

const route = useRoute()
const router = useRouter()
const authStore = useAuthStore()
const spaces = useSpaceStore()
const space = computed(() => route.meta?.space && !isDemoMode &&
  typeof route.query?.spaceId === 'string' && spaces.find(route.query.spaceId))
const summaryScope = computed(() => (route.meta?.space ? null : summaryScopeFor(route.path)))
// single: one space per page; summary: cross-space lists with 「全部空间」; admin: space settings,
// limited to the spaces the user can manage (the settings page publishes that list).
const switcherMode = computed(() => {
  if (route.meta?.space) return 'single'
  if (summaryScope.value) return 'summary'
  if (isSpaceAdminRoute(route) && spaces.adminSpaces?.length) return 'admin'
  return ''
})
// A summary page also shows it when the only alternative is 「平台级消息」 (admin without spaces).
const showSpaceSwitcher = computed(() => switcherMode.value === 'admin' ||
  (switcherMode.value === 'summary' ? switcherOptions.value.length > 1
    : Boolean(switcherMode.value) && spaces.items.length > 0))
const switcherOptions = computed(() => {
  if (switcherMode.value === 'admin') {
    return spaces.adminSpaces.map(item => ({ value: String(item.id), label: item.name }))
  }
  const own = spaces.items.map(item => ({ value: String(item.id), label: formatSpaceOption(item) }))
  if (switcherMode.value !== 'summary') return own
  return [{ value: 'all', label: '全部空间' }, ...own, ...(summaryScope.value.extra?.(authStore) || [])]
})
const switcherValue = computed(() => {
  if (switcherMode.value === 'admin') return spaces.adminSelected == null ? '' : String(spaces.adminSelected)
  if (switcherMode.value === 'summary') return selectedSummaryValue(summaryScope.value, route.query, spaces.currentSpaceId)
  return currentSpaceId.value
})
const currentSpaceId = computed(() => route.meta?.space ? String(space.value?.id ?? '') : spaces.currentSpaceId)
const canRenderGlobalPage = computed(() => !route.meta?.space)
const showTopbarSearch = computed(() => route.path !== '/home' && route.path !== '/search')
const topbarSearchQuery = computed(() => (route.path === '/search' ? String(route.query?.q || '') : ''))
const topbarSearchRef = ref(null)
let pageSearchFocus = null
provide(PORTAL_SEARCH_FOCUS_KEY, {
  register(fn) { pageSearchFocus = fn },
  unregister() { pageSearchFocus = null }
})
const onGlobalKeydown = (e) => {
  if ((e.metaKey || e.ctrlKey) && !e.altKey && !e.shiftKey && String(e.key || '').toLowerCase() === 'k') {
    if (!authStore.currentUser && !isDemoMode) return
    e.preventDefault()
    e.stopPropagation()
    if (pageSearchFocus) pageSearchFocus()
    else topbarSearchRef.value?.focus?.()
  }
}
registerSpaceIdGetter(() => currentSpaceId.value)
onBeforeUnmount(() => registerSpaceIdGetter(null))
const scopeKey = computed(() => [authStore.currentUser?.userId, route.path, space.value.id, space.value.role,
  space.value.dolphinConfigId, space.value.projectCode].join('/'))
const formatSpaceOption = item => `${item.name} · ${spaceRoles[item.role] || item.role}`
const handleSpaceSwitch = (nextId) => {
  if (!nextId) return
  const id = String(nextId)
  if (switcherMode.value === 'admin') {
    if (spaces.find(id)) spaces.remember(id)
    if (String(route.query?.spaceId || '') !== id) router.push({ path: route.path, query: { ...route.query, spaceId: id } })
    return
  }
  if (switcherMode.value === 'summary') {
    if (spaces.find(id)) spaces.remember(id)
    router.push({ path: route.path, query: summaryScope.value.write(route.query || {}, id) })
    return
  }
  if (!spaces.find(id)) return
  spaces.remember(id)
  if (!route.meta?.space) return
  if (String(route.query?.spaceId || '') === id) return
  const nextQuery = { ...(route.query || {}), spaceId: id }
  if (route.path === '/datastudio') {
    delete nextQuery.clusterId
    delete nextQuery.database
    delete nextQuery.tableId
    delete nextQuery.tableName
    delete nextQuery.tab
  }
  router.push({ path: route.path, query: nextQuery })
}
const goManageSpaces = () => {
  router.push({ path: '/settings', query: { tab: 'spaces' } })
}
watch(() => authStore.currentUser?.userId, (userId) => {
  if (!isDemoMode && userId && !spaces.loaded) {
    void spaces.refresh()
  }
}, { immediate: true })
const isLocalAuth = computed(() => authStore.currentUser?.authSource === 'local')

const passwordDialogVisible = ref(false)
const passwordSubmitting = ref(false)
const passwordFormRef = ref(null)
const passwordForm = reactive({
  oldPassword: '',
  newPassword: '',
  confirmPassword: ''
})
const passwordRules = {
  oldPassword: [{ required: true, message: '请输入原密码', trigger: 'blur' }],
  newPassword: [
    { required: true, message: '请输入新密码', trigger: 'blur' },
    { min: 8, message: '新密码长度不能少于8位', trigger: 'blur' }
  ],
  confirmPassword: [
    { required: true, message: '请再次输入新密码', trigger: 'blur' },
    {
      validator: (rule, value, callback) => {
        if (value !== passwordForm.newPassword) {
          callback(new Error('两次输入的密码不一致'))
        } else {
          callback()
        }
      },
      trigger: 'blur'
    }
  ]
}

const handleUserCommand = async (command) => {
  if (command === 'myAccess') {
    router.push('/my-access')
    return
  }
  if (command === 'logout') {
    try {
      await authStore.logout()
    } catch (error) {
      notifyError(error, { fallback: '退出登录失败，请重试' })
      return
    }
    router.replace('/login')
    return
  }
  if (command === 'changePassword' && isLocalAuth.value) {
    passwordForm.oldPassword = ''
    passwordForm.newPassword = ''
    passwordForm.confirmPassword = ''
    passwordDialogVisible.value = true
  }
}

const submitChangePassword = async () => {
  if (!passwordFormRef.value) return
  const valid = await passwordFormRef.value.validate().catch(() => false)
  if (!valid) return

  passwordSubmitting.value = true
  try {
    await authApi.changePassword({
      oldPassword: passwordForm.oldPassword,
      newPassword: passwordForm.newPassword
    })
    passwordDialogVisible.value = false
    ElMessage.success('密码修改成功')
  } catch (error) {
    // 失败提示由 request.js 响应拦截器统一弹出
  } finally {
    passwordSubmitting.value = false
  }
}
const navigationIcons = { HomeFilled, DataBoard, DataLine, Connection, Collection, Warning, Setting, Share, Link, List, ChatDotRound, User, UserFilled, Grid, Monitor, Download, Coin, Cpu, FolderOpened, FolderChecked, MagicStick, Delete }
const navigation = computed(() => resolveNavigation(route))
const menuItems = computed(() => getNavigationModules({
  isAdmin: authStore.isAdmin,
  isSpaceAdmin: spaces.canAdmin,
  demo: isDemoMode
}))
const activeMenu = computed(() => navigation.value.moduleKey)
const activeLeaf = computed(() => navigation.value.key)
const activeModuleLabel = computed(() => navigationModules.find(item => item.key === activeMenu.value)?.label || '')
const sidebarItems = computed(() => getModuleMenus(activeMenu.value, {
  isAdmin: authStore.isAdmin,
  isSpaceAdmin: spaces.canAdmin,
  isCurrentSpaceAdmin: spaces.canWriteTables,
  demo: isDemoMode
}))
const sidebarCollapsed = ref(false)
const navigateModule = key => {
  const item = menuItems.value.find(item => item.key === key)
  if (item) router.push(item.target)
}
const navigateLeaf = key => {
  const item = sidebarItems.value.flatMap(item => item.children || [item]).find(item => item.key === key)
  if (item) router.push(item.target)
}
const pageTitle = computed(() => navigation.value.title)
const pagePrompts = {
  '/home': ['帮我汇总平台数据资产概况', '帮我查看工作流运行趋势', '帮我梳理数据质量问题'],
  '/catalog': ['帮我查找核心业务域的数据表', '帮我梳理数仓分层结构', '帮我检查表元数据完整度'],
  '/search': ['帮我查找相关数据表和工作流', '帮我解释表字段含义', '帮我定位异常任务'],
  '/data-overview': ['帮我汇总可见数据资产概况', '帮我分析存储增长和热点表', '帮我排查缺少表说明的资产'],
  '/ops-overview': ['帮我分析近期失败最多的工作流', '帮我查看今日运行完成趋势', '帮我排查耗时最慢的运行记录'],
  '/runs': workflowPrompts.monitor,
  '/tasks': workflowPrompts.tasks,
  '/domains': ['帮我设计业务域和数据域划分', '帮我解释数仓分层的设计方法', '帮我梳理数据建模流程'],
  '/lineage': ['帮我分析表的上下游依赖', '帮我评估表结构变更的影响范围', '帮我解释数据血缘关系'],
  '/inspection': ['帮我分析数据质量问题', '帮我设计数据巡检规则', '帮我排查数据异常的原因'],
  '/integration': ['帮我梳理数据同步任务配置', '帮我排查数据同步失败原因', '帮我检查数据源连接配置'],
  '/metadata-sync': ['帮我检查采集账号的可见范围', '帮我排查元数据采集失败原因', '帮我查看元数据采集历史'],
  '/settings': ['帮我了解平台配置项', '帮我检查调度环境配置', '帮我配置智能助手'],
  '/intelligent-query': ['帮我推荐数据分析方法', '帮我整理一个数据分析问题', '帮我解释查询结果']
}
const assistantPrompts = computed(() => {
  if (route.path.startsWith('/datastudio')) return dataStudioPrompts
  if (route.path === '/workflows') return workflowPrompts[route.query?.tab] || workflowPrompts.workflows
  if (route.path.startsWith('/workflows/')) {
    const name = route.params?.id ? `工作流 #${route.params.id}` : '当前工作流'
    return [`帮我分析${name}的调度依赖`, `帮我排查${name}的执行失败原因`, `帮我梳理${name}的发布流程`]
  }
  return pagePrompts[route.path] || [`帮我了解${pageTitle.value}的使用方法`, '帮我分析当前的数据问题']
})

const preloadMenuRoute = (path) => {
  if (!path || path === route.fullPath) {
    return
  }
  void preloadRouteComponents(router, path)
}

let _widgetCtrl = null
let _layoutUnmounted = false
let _widgetInstallPromise = null
const floatingWidgetOpen = ref(false)
const widgetPanelLayout = ref({ side: null, reservedWidth: 0 })
const widgetLayoutStyle = computed(() => {
  const { side, reservedWidth: width } = widgetPanelLayout.value
  return width ? { width: `calc(100% - ${width}px)`, marginLeft: side === 'left' ? `${width}px` : '0', marginRight: side === 'right' ? `${width}px` : '0' } : {}
})

const installFloatingWidget = () => {
  if (isDemoMode) return Promise.resolve(null)
  if (_widgetInstallPromise) return _widgetInstallPromise
  _widgetInstallPromise = (async () => {
    const [widget, { agentId, websiteId }] = await Promise.all([loadDataAgentWidgetScript(), loadPortalWidgetConfig()])
    if (_layoutUnmounted) throw new Error('页面已关闭')
    _widgetCtrl = widget.installWidget({
      displayMode: 'floating',
      position: 'bottom-right',
      projectName: '智能助手',
      projectColor: '#3B82F6',
      agentId,
      ...portalWidgetIdentity(websiteId),
      apiBaseUrl: '',
      onFullscreen: async ({ topicId }) => {
        const failure = await router.push({
          path: '/intelligent-query',
          query: topicId ? { topicId } : {}
        })
        if (!failure || isNavigationFailure(failure, NavigationFailureType.duplicated)) _widgetCtrl?.close()
      },
    })
    _widgetCtrl.on('open', () => { floatingWidgetOpen.value = true })
    _widgetCtrl.on('close', () => { floatingWidgetOpen.value = false })
    _widgetCtrl.on('panel-layout', (layout) => { widgetPanelLayout.value = layout })
    widgetPanelLayout.value = _widgetCtrl.getPanelLayout()
    return _widgetCtrl
  })().catch((error) => {
    _widgetInstallPromise = null
    throw error
  })
  return _widgetInstallPromise
}

provide(FLOATING_WIDGET_KEY, {
  isOpen: readonly(floatingWidgetOpen),
  open: async (draft) => {
    if (isDemoMode) return null
    const controller = await installFloatingWidget()
    if (_layoutUnmounted) throw new Error('页面已关闭')
    controller.open({ draft })
    return controller
  }
})

onMounted(() => {
  window.addEventListener('keydown', onGlobalKeydown, true)
  scheduleRouteWarmup(
    router,
    menuItems.value
      .map((item) => item.target)
      .filter((path) => path !== route.fullPath)
  )
  if (!isDemoMode) {
    void installFloatingWidget().catch((error) => {
      console.warn('[OpenDataWorks] failed to install DataAgent widget:', error)
    })
  }
})
onBeforeUnmount(() => {
  window.removeEventListener('keydown', onGlobalKeydown, true)
  _layoutUnmounted = true
  _widgetCtrl?.destroy()
})
</script>

<style scoped>
.portal-workspace { display: flex; flex: 1; min-height: 0; min-width: 0; }
.module-sidebar { flex: 0 0 188px; width: 188px; overflow-y: auto; overflow-x: hidden; background: var(--odw-bg-card); border-right: 1px solid var(--odw-border); }
.module-sidebar.is-collapsed { flex-basis: 64px; width: 64px; }
.sidebar-toggle { width: 100%; height: 40px; justify-content: flex-start; padding: 0 20px; color: var(--odw-text-secondary); }
.module-menu { border-right: none; background: transparent; }
.module-menu:not(.el-menu--collapse) { width: 188px; }
.module-menu :deep(.el-menu-item), .module-menu :deep(.el-sub-menu__title) { height: 42px; line-height: 42px; font-size: 13px; }
.module-menu :deep(.el-menu-item-group__title) { padding: 12px 16px 6px; font-size: 12px; font-weight: 600; color: var(--odw-text-secondary); }

.layout-container {
  height: 100vh;
  display: flex;
  flex-direction: column;
  width: 100%;
  min-width: 0;
  overflow: hidden;
}

.el-header {
  container-type: inline-size;
  background: var(--odw-nav-bg);
  padding: 0;
  box-shadow: var(--odw-shadow-nav);
  position: relative;
  z-index: 100;
}

.header-wrapper {
  display: grid;
  /* Logo and the right-hand tools keep their width; the menu takes what is left. */
  grid-template-columns: auto minmax(0, 1fr) auto;
  align-items: center;
  height: 100%;
  width: 100%;
  min-width: 0;
}

.logo {
  width: 200px;
  justify-self: start;
  text-decoration: none;
  height: var(--odw-nav-height);
  min-width: 200px;
  flex: 0 0 200px;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--odw-nav-logo-bg);
  backdrop-filter: blur(10px);
}

.logo-icon {
  width: 32px;
  height: 32px;
  margin-right: 8px;
  display: inline-flex;
}

.logo-icon img {
  width: 100%;
  height: 100%;
}

.logo h2 {
  white-space: nowrap;
  color: var(--odw-text-on-dark);
  font-size: 18px;
  font-weight: 600;
  margin: 0;
  letter-spacing: 0;
}

.demo-tag {
  margin-left: 12px;
  border: none;
  background: rgba(255, 255, 255, 0.18);
  color: var(--odw-text-on-dark);
}

.menu {
  --el-menu-horizontal-height: var(--odw-nav-height);
  width: max-content;
  max-width: 100%;
  justify-self: center;
  justify-content: safe center;
  min-width: 0;
  border: none;
  background: transparent;
  overflow-x: auto;
  overflow-y: hidden;
  scrollbar-width: none;
  white-space: nowrap;
}

.menu::-webkit-scrollbar {
  display: none;
}

.menu :deep(.el-menu-item) {
  flex: 0 0 auto;
}

.user-area {
  display: flex;
  align-items: center;
  gap: 12px;
  justify-self: end;
  flex: 0 0 auto;
  padding: 0 16px;
}

.space-switcher {
  width: 160px;
}

.space-switcher :deep(.el-select__wrapper) {
  background: rgba(255, 255, 255, 0.12);
  box-shadow: 0 0 0 1px rgba(255, 255, 255, 0.2) inset;
  color: var(--odw-text-on-dark);
}

.space-switcher :deep(.el-select__selected-item),
.space-switcher :deep(.el-select__placeholder),
.space-switcher :deep(.el-select__caret) {
  color: var(--odw-text-on-dark);
}

.space-switcher-hint { font-size: 12px; color: var(--el-text-color-secondary); }
.space-switcher-manage {
  width: 100%;
  justify-content: flex-start;
}

.user-trigger {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  color: var(--odw-text-on-dark-secondary);
  cursor: pointer;
  outline: none;
  white-space: nowrap;
}

.user-trigger:hover {
  color: var(--odw-text-on-dark);
}

.user-name {
  max-width: 120px;
  overflow: hidden;
  text-overflow: ellipsis;
}

.menu.el-menu--horizontal {
  border-bottom: none;
}

.menu :deep(.el-menu-item) {
  color: var(--odw-text-on-dark-secondary);
  border-bottom: none;
  transition: all var(--odw-transition);
  font-weight: 500;
}

.menu :deep(.el-menu-item:hover) {
  background-color: var(--odw-nav-item-hover) !important;
  color: var(--odw-text-on-dark) !important;
  border-bottom: none;
}

.menu :deep(.el-menu-item.is-active) {
  background-color: var(--odw-nav-item-active) !important;
  color: var(--odw-text-on-dark) !important;
  border-bottom: 2px solid var(--odw-nav-active-border);
  font-weight: 600;
}

.el-main {
  background-color: var(--odw-bg-page);
  padding: 0;
  display: flex;
  flex-direction: column;
  flex: 1;
  overflow: hidden;
  overflow-x: hidden;
  min-height: 0;
  min-width: 0;
}

.topbar-bell {
  color: var(--odw-text-on-dark-secondary);
}

.topbar-assistant {
  --ai-paper: rgba(255, 255, 255, 0.14);
  --ai-ink: var(--odw-text-on-dark);
  --ai-border: rgba(255, 255, 255, 0.24);
  --ai-accent: #e0f2fe;
  --ai-hover: rgba(255, 255, 255, 0.22);
  --ai-active: rgba(255, 255, 255, 0.28);
}
.portal-page-content { flex: 1; min-height: 0; min-width: 0; overflow-y: auto; overflow-x: hidden; padding: 12px 16px; }

/* The top bar is crowded; show only the 「AI助手」 label there, without rotating prompts. */
.topbar-assistant :deep(.ai-assistant-prompt-window) { display: none; }

@container (max-width: 1300px) {
  .header-wrapper { display: flex; }
  .menu { width: 0; flex: 1 1 auto; }
}

@container (max-width: 1400px) {
  .topbar-assistant :deep(.ai-assistant-label) { display: none; }
  .user-name { display: none; }
  .user-area :deep(.odw-search--topbar) { width: 160px; }
  .space-switcher { width: 128px; }
  .user-area { gap: 10px; }
}

@container (max-width: 650px) {
  .user-name, .user-trigger > :last-child { display: none; }
}

@container (max-width: 768px) {
  .logo {
    width: 148px;
    min-width: 148px;
    flex-basis: 148px;
    justify-content: flex-start;
    padding-left: 8px;
  }

  .logo-icon {
    width: 24px;
    height: 24px;
    margin-right: 4px;
  }

  .user-area { padding: 0 8px; }

  .logo h2 {
    white-space: nowrap;
    font-size: 14px;
    letter-spacing: 0;
  }
  .demo-tag { margin-left: 6px; padding: 0 4px; height: 18px; font-size: 10px; }
}
@container (max-width: 460px) {
  .logo { width: auto; min-width: 40px; flex-basis: auto; }
  .logo h2 { display: none; }
}
</style>
