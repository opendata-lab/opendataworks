<template>
  <section class="settings-content">
    <template v-if="isSpaceTab">
      <div v-if="managed.length" class="space-picker">
        <span class="space-picker-label">当前管理空间</span>
        <el-select v-model="selected" @change="handleSpaceChange" aria-label="管理空间" data-testid="settings-space-select" style="width: 280px">
          <el-option v-for="space in managed" :key="space.id" :value="space.id" :label="space.name" />
        </el-select>
      </div>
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
      <SpaceAdmin v-else-if="activeTab === 'members' && selectedSpace" inline :key="selectedSpace.id" :space="selectedSpace" @revoked="loadManagedSpaces" />
      <DataSourceManagement v-else-if="activeTab === 'datasource' && selected != null" :key="selected" :space-id="selected" :space-name="selectedSpace?.name || ''" />
    </template>
    <SpaceList v-else-if="activeTab === 'spaces'" />
    <DataSourceManagement v-else-if="activeTab === 'compute'" key="compute" :space-id="0" />
    <DataBackupSettings v-else-if="activeTab === 'backup'" />
    <UserManagement v-else-if="activeTab === 'users'" />
    <DolphinConfig v-else-if="activeTab === 'dolphin'" />
    <MinioConfigManagement v-else-if="activeTab === 'minio'" />
    <RecycleBinSettings v-else-if="activeTab === 'retention'" />
    <AgentSettings v-else-if="activeTab === 'agent'" :readonly="!isPlatformAdmin" />
  </section>
</template>
<script setup>
import { computed, ref, watch } from 'vue'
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
import SpaceList from '@/views/spaces/SpaceList.vue'
import SpaceAdmin from '@/views/spaces/SpaceAdmin.vue'

const route = useRoute()
const router = useRouter()
const authStore = getActivePinia() ? useAuthStore() : null
const isPlatformAdmin = computed(() => !authStore || !authStore.initialized || authStore.isAdmin)
const activeTab = computed(() => {
  const tab = route?.query?.tab
  if (platformManagementTabs.includes(tab)) return isPlatformAdmin.value ? tab : 'members'
  if (tab === 'datasource' || tab === 'members') return tab
  return 'members'
})
const isSpaceTab = computed(() => activeTab.value === 'members' || activeTab.value === 'datasource')
const spaces = authStore && useSpaceStore()
const managed = ref([])
const selected = ref(null)
const unavailable = ref(false)
const spacesLoadError = ref(false)
const loadingSpaces = ref(false)
const selectedSpace = computed(() => managed.value.find(row => String(row.id) === String(selected.value)) || null)

let loadSeq = 0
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
      const preferred = (selected.value != null && rows.find(row => String(row.id) === String(selected.value)))
        || (spaces.currentSpaceId && rows.find(row => String(row.id) === String(spaces.currentSpaceId)))
        || rows[0]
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

function handleSpaceChange(nextId) {
  unavailable.value = false
  if (route?.query?.spaceId) {
    router?.replace({ path: '/settings', query: { ...route.query, spaceId: String(nextId) } })
  }
}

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
.space-picker { display: flex; align-items: center; gap: 12px; margin-bottom: 16px; }
.space-picker-label { font-size: 13px; color: var(--el-text-color-regular); white-space: nowrap; }
.spaces-load-error { margin-bottom: 16px; }
</style>
