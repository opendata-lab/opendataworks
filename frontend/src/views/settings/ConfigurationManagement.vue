<template>
  <section class="settings-content">
    <template v-if="isSpaceTab">
      <el-alert
        v-if="spacesLoadError"
        type="error"
        :closable="false"
        show-icon
        title="加载失败，请重试。"
        class="spaces-load-error"
        data-testid="spaces-load-error"
      >
        <el-button text type="primary" @click="loadManagedSpaces">重试</el-button>
      </el-alert>
      <el-empty v-else-if="unavailable" description="你没有该空间的管理权限。" />
      <el-empty v-else-if="!loadingSpaces && !managed.length" :description="isPlatformAdmin ? '暂无可管理的空间' : '没有管理中心访问权限'" />
      <SpaceAdmin v-else-if="activeTab === 'members' && selectedSpace" inline :key="selectedSpace.id" :space="selectedSpace" @revoked="onRevoked" />
      <DataSourceManagement v-else-if="activeTab === 'datasource' && selected != null" :key="selected" :space-id="selected" :space-name="selectedSpace?.name || ''" />
      <AlertRules v-else-if="activeTab === 'alert-rules' && selected != null" :space-id="selected" :space-name="selectedSpace?.name || ''" />
      <OperationAudit v-else-if="activeTab === 'space-audit' && selected != null" mode="space" :space-id="selected" :space-name="selectedSpace?.name || ''" />
    </template>
    <SpaceList v-else-if="activeTab === 'spaces'" />
    <DataSourceManagement v-else-if="activeTab === 'compute'" key="compute" :space-id="0" />
    <DataBackupSettings v-else-if="activeTab === 'backup'" />
    <UserManagement v-else-if="activeTab === 'users'" />
    <DolphinConfig v-else-if="activeTab === 'dolphin'" />
    <MinioConfigManagement v-else-if="activeTab === 'minio'" />
    <RecycleBinSettings v-else-if="activeTab === 'retention'" />
    <AgentSettings v-else-if="activeTab === 'agent'" :readonly="!isPlatformAdmin" />
    <AlertChannels v-else-if="activeTab === 'alert-channels'" />
    <OperationAudit v-else-if="activeTab === 'audit'" mode="platform" />
  </section>
</template>
<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { useSpaceStore } from '@/stores/spaces'
import { getActivePinia } from 'pinia'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { platformManagementTabs } from '@/router/navigation'
import DataSourceManagement from './DataSourceManagement.vue'
import DataBackupSettings from './DataBackupSettings.vue'
import UserManagement from './UserManagement.vue'
import DolphinConfig from './DolphinConfig.vue'
import MinioConfigManagement from './MinioConfigManagement.vue'
import RecycleBinSettings from './RecycleBinSettings.vue'
import AgentSettings from './AgentSettings.vue'
import AlertChannels from './AlertChannels.vue'
import AlertRules from './AlertRules.vue'
import OperationAudit from './OperationAudit.vue'
import SpaceList from '@/views/spaces/SpaceList.vue'
import SpaceAdmin from '@/views/spaces/SpaceAdmin.vue'

const spaceManagementTabs = ['members', 'datasource', 'alert-rules', 'space-audit']
const route = useRoute()
const router = useRouter()
const authStore = getActivePinia() ? useAuthStore() : null
const isPlatformAdmin = computed(() => !authStore || !authStore.initialized || authStore.isAdmin)
const activeTab = computed(() => {
  const tab = route?.query?.tab
  if (platformManagementTabs.includes(tab)) return isPlatformAdmin.value ? tab : 'members'
  if (spaceManagementTabs.includes(tab)) return tab
  return 'members'
})
const isSpaceTab = computed(() => spaceManagementTabs.includes(activeTab.value))
const spaces = authStore && useSpaceStore()
const managed = ref([])
const selected = ref(null)
const unavailable = ref(false)
const spacesLoadError = ref(false)
const loadingSpaces = ref(false)
const selectedSpace = computed(() => managed.value.find(row => String(row.id) === String(selected.value)) || null)

let loadSeq = 0
let revokedName = ''
// The user just gave up managing the selected space: move to another manageable one, as when the
// settings page opens on a space the user cannot manage (an explicit spaceId would show 无权管理).
async function onRevoked() {
  revokedName = selectedSpace.value?.name || ''
  selected.value = null
  const { spaceId, ...rest } = route.query || {}
  if (spaceId) await router.replace({ path: route.path, query: rest })
  else await loadManagedSpaces()
}
async function loadManagedSpaces() {
  if (!isSpaceTab.value || !authStore?.currentUser?.userId || !spaces) return
  const seq = ++loadSeq
  loadingSpaces.value = true
  unavailable.value = false
  spacesLoadError.value = false
  try {
    const rows = authStore.isAdmin
      ? await spaces.manageable()
      : (spaces.loaded
          ? spaces.items.filter(s => s.role === 'ADMIN').map(({ id, name }) => ({ id, name }))
          : await spaces.manageable())
    if (seq !== loadSeq) return
    managed.value = rows
    const querySpaceId = route?.query?.spaceId
    if (querySpaceId) {
      const target = rows.find(row => String(row.id) === String(querySpaceId))
      unavailable.value = !target
      selected.value = target ? target.id : null
    } else {
      const current = spaces.currentSpaceId && rows.find(row => String(row.id) === String(spaces.currentSpaceId))
      const preferred = (selected.value != null && rows.find(row => String(row.id) === String(selected.value)))
        || current
        || rows[0]
      if (revokedName && preferred) {
        ElMessage.info(`你已不能管理「${revokedName}」，已切换到「${preferred.name}」`)
      } else if (selected.value == null && !current && preferred && spaces.current) {
        ElMessage.info(`你不能管理「${spaces.current.name}」，已切换到「${preferred.name}」`)
      }
      revokedName = ''
      selected.value = preferred ? preferred.id : null
    }
  } catch {
    if (seq === loadSeq) {
      managed.value = []
      selected.value = null
      spacesLoadError.value = true
    }
  } finally {
    if (seq === loadSeq) loadingSpaces.value = false
  }
}

// The top-bar selector shows these spaces while a space tab is open.
watch([isSpaceTab, managed, selected], () => {
  if (!spaces) return
  spaces.adminSpaces = isSpaceTab.value ? managed.value : null
  spaces.adminSelected = isSpaceTab.value ? selected.value : null
}, { immediate: true })
onBeforeUnmount(() => {
  if (!spaces) return
  spaces.adminSpaces = null
  spaces.adminSelected = null
})

watch(() => authStore?.currentUser?.userId, () => {
  selected.value = null
  managed.value = []
})

watch([isSpaceTab, () => route?.query?.spaceId, () => authStore?.currentUser?.userId, () => authStore?.isAdmin], () => {
  if (isSpaceTab.value) void loadManagedSpaces()
}, { immediate: true })

watch(() => route?.query?.tab, tab => {
  if (['dataagent', 'skills'].includes(tab)) router?.replace('/intelligent-query')
}, { immediate: true })
</script>
<style scoped>
.settings-content { padding: 16px 20px; min-width: 0; height: 100%; overflow: auto; box-sizing: border-box; }
.settings-content :deep(.dolphin-config), .settings-content :deep(.minio-config) { max-width: none; margin: 0; }
.spaces-load-error { margin-bottom: 16px; }
</style>
