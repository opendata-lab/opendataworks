<template>
  <section>
    <div class="toolbar">
      <span>{{ route.query.createTask ? '选择开发空间继续创建任务' : route.query.integration ? '选择空间进入数据集成' : route.query.redirect ? '选择空间继续访问' : '选择空间进入任务调度' }}</span>
      <el-button v-if="auth.isAdmin" type="primary" @click="manage(null)">新建空间</el-button>
    </div>
    <el-result v-if="spaces.failed" icon="error" title="空间加载失败">
      <template #extra><el-button @click="spaces.refresh()">重试</el-button></template>
    </el-result>
    <el-table v-else :data="rows" empty-text="你还没有加入任何空间，请联系空间管理员">
      <el-table-column label="空间名称" min-width="180">
        <template #default="{ row }">
          <span v-if="!row.role">{{ row.name }}</span>
          <el-button v-else link type="primary" :disabled="!!route.query.createTask && !canWriteSpace(row)"
                     @click="router.push(destination(row, route.query))">{{ row.name }}</el-button>
          <el-tag v-if="String(row.id) === spaces.lastId" type="info" size="small">上次进入</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="我的角色">
        <template #default="{ row }">{{ spaceRoles[row.role] || '未加入' }}</template>
      </el-table-column>
      <el-table-column label="工作流数" prop="workflowCount" />
      <el-table-column v-if="rows.some(canManage)" label="管理">
        <template #default="{ row }">
          <el-button v-if="canManage(row)" link type="primary" @click="manage(row)">成员管理</el-button>
          <el-button v-if="canManage(row)" link type="primary" @click="router.push({ path: '/settings', query: { tab: 'datasource', spaceId: row.id } })">数据源</el-button>
        </template>
      </el-table-column>
    </el-table>
    <SpaceAdmin v-if="editing" :space="editing" @close="editing = null" />
  </section>
</template>

<script setup>
import { computed, ref, watch, watchEffect } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { canWriteSpace, destination, spaceRoles, useSpaceStore } from '@/stores/spaces'
import SpaceAdmin from './SpaceAdmin.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const spaces = useSpaceStore()
const editing = ref(null)
const managed = ref([])
watch(() => auth.isAdmin, async admin => {
  managed.value = admin ? await spaces.manageable() : []
}, { immediate: true })
const rows = computed(() => auth.isAdmin && !route.query.createTask
  ? [...spaces.items, ...managed.value.filter(s => !spaces.find(s.id))]
  : spaces.items)
const canManage = row => auth.isAdmin || row?.role === 'ADMIN'
watchEffect(() => {
  if (editing.value && !canManage(spaces.find(editing.value.id))) editing.value = null
})
const manage = row => { editing.value = row || {} }
</script>

<style scoped>
section { padding: 16px; }
.toolbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; }
.el-tag { margin-left: 10px; }
</style>
