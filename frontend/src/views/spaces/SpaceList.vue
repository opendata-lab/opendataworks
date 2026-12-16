<template>
  <section>
    <div class="toolbar">
      <span>{{ route.query.createTask ? '选择开发空间继续创建任务' : route.query.integration ? '选择空间进入数据集成' : '选择空间进入任务调度' }}</span>
      <el-button v-if="auth.isAdmin" type="primary" @click="manage(null)">新建空间</el-button>
    </div>
    <el-result v-if="spaces.failed" icon="error" title="空间加载失败">
      <template #extra><el-button @click="spaces.refresh()">重试</el-button></template>
    </el-result>
    <el-table v-else :data="spaces.items" empty-text="尚未加入空间，可联系管理员加入。仍可浏览目录和查询数据。">
      <el-table-column label="空间名称" min-width="180">
        <template #default="{ row }">
          <el-button link type="primary" :disabled="!!route.query.createTask && !canWriteSpace(row)"
                     @click="router.push(destination(row, route.query))">{{ row.name }}</el-button>
          <el-tag v-if="String(row.id) === spaces.lastId" type="info" size="small">上次进入</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="我的角色">
        <template #default="{ row }">{{ spaceRoles[row.role] }}</template>
      </el-table-column>
      <el-table-column label="工作流数" prop="workflowCount" />
      <el-table-column v-if="spaces.items.some(canManage)" label="成员">
        <template #default="{ row }"><el-button v-if="canManage(row)" link type="primary" @click="manage(row)">成员管理</el-button></template>
      </el-table-column>
    </el-table>
    <SpaceAdmin v-if="editing" :space="editing" @close="editing = null" />
  </section>
</template>

<script setup>
import { ref, watchEffect } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { canWriteSpace, destination, spaceRoles, useSpaceStore } from '@/stores/spaces'
import SpaceAdmin from './SpaceAdmin.vue'

const route = useRoute()
const router = useRouter()
const auth = useAuthStore()
const spaces = useSpaceStore()
const editing = ref(null)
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
