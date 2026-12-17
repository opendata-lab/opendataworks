<template>
  <section class="settings-content">
    <template v-if="activeTab === 'datasource'">
      <el-select v-if="managed.length" v-model="selected" @change="unavailable = false" aria-label="管理空间" style="width: 280px; margin-bottom: 16px">
        <el-option v-for="space in managed" :key="space.id" :value="space.id" :label="space.name" />
        <el-option label="平台数据源" :value="0" />
      </el-select>
      <el-empty v-if="unavailable" description="没有该空间的数据源管理权限" />
      <DataSourceManagement v-else-if="selected != null" :key="selected" :space-id="selected" />
    </template>
    <UserManagement v-else-if="activeTab === 'users'" />
    <DolphinConfig v-else-if="activeTab === 'dolphin'" />
    <MinioConfigManagement v-else-if="activeTab === 'minio'" />
    <AgentSettings v-else-if="activeTab === 'agent'" :readonly="!canManage" />
  </section>
</template>
<script setup>
import { computed, ref, watch } from 'vue'
import { useSpaceStore } from '@/stores/spaces'
import { getActivePinia } from 'pinia'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import DataSourceManagement from './DataSourceManagement.vue'
import UserManagement from './UserManagement.vue'
import DolphinConfig from './DolphinConfig.vue'
import MinioConfigManagement from './MinioConfigManagement.vue'
import AgentSettings from './AgentSettings.vue'
const route = useRoute()
const router = useRouter()
const authStore = getActivePinia() ? useAuthStore() : null
const canManage = computed(() => !authStore || !authStore.initialized || authStore.isAdmin)
const activeTab = computed(() => {
  const tab = route?.query?.tab
  if (['users', 'minio', 'dolphin'].includes(tab)) return canManage.value ? tab : 'datasource'
  return tab === 'agent' ? tab : 'datasource'
})
const spaces = authStore && useSpaceStore()
const managed = ref([])
const selected = ref(0)
const unavailable = ref(false)
watch([activeTab, () => route?.query?.spaceId, () => route?.query?.sourceId], async ([tab, id, sourceId], _, onCleanup) => {
  if (tab !== 'datasource' || !authStore?.currentUser?.userId) return
  let stale = false
  onCleanup(() => { stale = true })
  selected.value = null
  managed.value = []
  unavailable.value = false
  try {
    const rows = await spaces.manageable()
    if (stale) return
    managed.value = rows
    const target = id ? rows.find(row => String(row.id) === String(id)) : rows[0]
    unavailable.value = !!id && !target
    if (!unavailable.value) selected.value = sourceId || !target ? 0 : target.id
  } catch {
    if (!stale) unavailable.value = true
  }
}, { immediate: true })
watch(() => route?.query?.tab, tab => {
  if (['dataagent', 'skills'].includes(tab)) router.replace('/intelligent-query')
}, { immediate: true })
</script>
<style scoped>
.settings-content { padding: 16px 20px; min-width: 0; height: 100%; overflow: auto; box-sizing: border-box; }
.settings-content :deep(.dolphin-config), .settings-content :deep(.minio-config) { max-width: none; margin: 0; }
</style>
