<template>
  <div class="recycle-bin">
    <div class="heading">
      <div>
        <h2>回收站</h2>
        <p v-if="days" class="hint">新删除的 Doris 表保留 {{ days }} 天，期间可恢复表结构和数据。已有表以剩余天数为准，到期后自动物理删除。MySQL / PostgreSQL 表删除时只移除平台记录，不进入回收站。</p>
      </div>
      <el-button :loading="loading" @click="load">刷新</el-button>
    </div>
    <el-alert v-if="failed" title="回收站加载失败" type="error" :closable="false" show-icon>
      <el-button text @click="load">重试</el-button>
    </el-alert>
    <el-table v-else v-loading="loading" :data="rows" border empty-text="回收站为空" data-testid="recycle-table">
      <el-table-column label="表" min-width="240">
        <template #default="{ row }">
          <div class="name">{{ row.dbName }}.{{ originalName(row) }}</div>
          <div class="sub">当前名称：{{ row.tableName }}</div>
        </template>
      </el-table-column>
      <el-table-column prop="tableComment" label="说明" min-width="160" show-overflow-tooltip />
      <el-table-column label="删除时间" width="170">
        <template #default="{ row }">{{ formatTime(row.deprecatedAt) }}</template>
      </el-table-column>
      <el-table-column label="剩余天数" width="100">
        <template #default="{ row }">
          <el-tag :type="row.remainingDays != null && row.remainingDays <= 3 ? 'danger' : 'info'" size="small">{{ row.remainingDays ?? '-' }} 天</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="170" fixed="right">
        <template #default="{ row }">
          <template v-if="canManage">
            <el-button link type="primary" :loading="busyId === row.id" @click="restore(row)">恢复</el-button>
            <el-button link type="danger" :disabled="busyId === row.id" @click="purge(row)">立即清理</el-button>
          </template>
          <span v-else class="sub">仅空间管理员可操作</span>
        </template>
      </el-table-column>
    </el-table>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import dayjs from 'dayjs'
import { tableApi } from '@/api/table'
import { restoreTable } from './restoreTable'
import { useSpaceStore } from '@/stores/spaces'

const route = useRoute()
const spaces = useSpaceStore()
const rows = ref([])
const days = ref()
const loading = ref(false)
const failed = ref(false)
const busyId = ref(null)
const canManage = computed(() => spaces.canWriteTables)

const originalName = row => row.originTableName || String(row.tableName || '').replace(/_deprecated_\d{14}$/, '')
const formatTime = value => value ? dayjs(value).format('YYYY-MM-DD HH:mm') : '-'

let seq = 0
async function load() {
  const mine = ++seq
  loading.value = true
  failed.value = false
  try {
    const [data, retention] = await Promise.all([tableApi.listPendingDeletion(), tableApi.retentionDays()])
    if (mine !== seq) return
    rows.value = Array.isArray(data) ? data : []
    days.value = retention
  } catch {
    if (mine === seq) { rows.value = []; failed.value = true }
  } finally {
    if (mine === seq) loading.value = false
  }
}

async function restore(row) {
  busyId.value = row.id
  try {
    const name = await restoreTable(row, row.clusterId)
    if (!name) return
    ElMessage.success(`已恢复 ${row.dbName}.${name}`)
    await load()
  } finally {
    busyId.value = null
  }
}

async function purge(row) {
  const expected = row.tableName
  try {
    await ElMessageBox.prompt(
      `立即物理删除 ${row.dbName}.${expected}，表结构和数据都无法再恢复。请输入当前表名确认：${expected}`,
      '立即清理',
      {
        type: 'warning',
        confirmButtonText: '立即清理',
        cancelButtonText: '取消',
        inputPlaceholder: expected,
        inputValidator: input => String(input || '').trim() === expected || `请输入：${expected}`
      }
    )
  } catch {
    return
  }
  busyId.value = row.id
  try {
    await tableApi.purgeNow(row.id, row.clusterId, expected)
    ElMessage.success('已清理')
    await load()
  } finally {
    busyId.value = null
  }
}

watch(() => route.query.spaceId, load, { immediate: true })
defineExpose({ load, restore, purge, rows })
</script>

<style scoped>
.recycle-bin { padding: 20px 24px; display: flex; flex-direction: column; gap: 16px; }
.heading { display: flex; justify-content: space-between; align-items: flex-start; gap: 16px; }
.heading h2 { margin: 0 0 4px; font-size: 18px; }
.hint { margin: 0; color: var(--el-text-color-secondary); font-size: 13px; }
.name { font-weight: 500; }
.sub { color: var(--el-text-color-secondary); font-size: 12px; }
</style>
