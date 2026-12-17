<template>
  <section class="space-list-page">
    <div class="toolbar">
      <span class="sub-title">管理平台项目空间，新建空间后可在「空间设置」配置成员与数据源。</span>
      <el-button v-if="auth.isAdmin" type="primary" @click="creating = true">新建空间</el-button>
    </div>
    <el-result v-if="spaces.failed" icon="error" title="空间加载失败">
      <template #extra><el-button @click="reload">重试</el-button></template>
    </el-result>
    <el-table v-else :data="rows" border empty-text="暂无空间">
      <el-table-column label="空间名称" min-width="180">
        <template #default="{ row }">
          <span v-if="!row.role">{{ row.name }}</span>
          <el-button v-else link type="primary" @click="router.push({ path: '/datastudio', query: { spaceId: String(row.id) } })">{{ row.name }}</el-button>
          <el-tag v-if="String(row.id) === spaces.lastId" type="info" size="small">上次进入</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="我的角色" min-width="120">
        <template #default="{ row }">{{ spaceRoles[row.role] || '未加入' }}</template>
      </el-table-column>
      <el-table-column label="工作流数" min-width="100">
        <template #default="{ row }">{{ row.workflowCount ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="操作" width="160">
        <template #default="{ row }">
          <el-button link type="primary" @click="router.push({ path: '/settings', query: { tab: 'members', spaceId: String(row.id) } })">成员</el-button>
          <el-button link type="primary" @click="router.push({ path: '/settings', query: { tab: 'datasource', spaceId: String(row.id) } })">数据源</el-button>
        </template>
      </el-table-column>
    </el-table>
    <SpaceAdmin v-if="creating" :space="{}" @created="reload" @close="creating = false" />
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { spaceRoles, useSpaceStore } from '@/stores/spaces'
import SpaceAdmin from './SpaceAdmin.vue'

const router = useRouter()
const auth = useAuthStore()
const spaces = useSpaceStore()
const creating = ref(false)
const managed = ref([])

async function reload() {
  await spaces.refresh()
  managed.value = auth.isAdmin ? await spaces.manageable().catch(() => []) : []
}

watch(() => auth.isAdmin, async admin => {
  managed.value = admin ? await spaces.manageable().catch(() => []) : []
}, { immediate: true })

const rows = computed(() => auth.isAdmin
  ? [...spaces.items, ...managed.value.filter(s => !spaces.find(s.id))]
  : spaces.items)
</script>

<style scoped>
.space-list-page { min-width: 0; }
.toolbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; gap: 12px; }
.sub-title { color: #6b7280; font-size: 13px; }
.el-tag { margin-left: 10px; }
</style>
