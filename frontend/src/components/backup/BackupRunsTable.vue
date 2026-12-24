<template>
  <div class="backup-runs">
    <div class="filter-bar">
      <div class="filter-left">
        <el-select v-model="filter.status" size="small" style="width: 120px" data-testid="run-status-filter" @change="reload(1)">
          <el-option label="全部结果" value="ALL" /><el-option label="仅看失败" value="FAILED" />
        </el-select>
        <el-input v-model="filter.keyword" size="small" clearable style="width: 230px" placeholder="搜索库名或表名..." data-testid="run-keyword-input" @keyup.enter="reload(1)" @clear="reload(1)" />
      </div>
      <slot name="actions" />
    </div>

    <el-table :data="runs" border style="width: 100%" v-loading="loading" empty-text="暂无符合条件的运行记录" data-testid="runs-table">
      <el-table-column label="开始时间" width="150"><template #default="{ row }"><span class="tnum text-muted">{{ fmtTime(row.startedAt || row.finishedAt) }}</span></template></el-table-column>
      <el-table-column label="结束时间" width="150"><template #default="{ row }"><span class="tnum text-muted">{{ row.finishedAt ? fmtTime(row.finishedAt) : '—' }}</span></template></el-table-column>
      <el-table-column label="耗时" width="100"><template #default="{ row }"><span class="tnum text-muted" :data-testid="`duration-${row.id}`">{{ fmtDuration(row) }}</span></template></el-table-column>
      <el-table-column label="库 / 表" min-width="170">
        <template #default="{ row }">
          <template v-if="isRestore(row)">
            <div class="mono cell-primary">{{ row.dbName }}.{{ row.targetTable }} → {{ restoreState(row) }}</div>
            <div v-if="row.backupTableName && row.status === 'SUCCESS'" class="text-muted small">原表保留为 <span class="mono">{{ row.backupTableName }}</span></div>
          </template>
          <span v-else class="mono cell-primary">{{ row.dbName }}</span>
        </template>
      </el-table-column>
      <el-table-column label="类型" width="80">
        <template #default="{ row }">
          <el-tag size="small" :type="isRestore(row) ? 'warning' : row.runType === 'FULL' ? 'primary' : 'info'">{{ typeLabel(row) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="覆盖对象" min-width="220">
        <template #default="{ row }">
          <span v-if="row.runType === 'RECOVER'" class="text-muted">从 Doris 回收站找回</span>
          <span v-else-if="row.runType === 'RESTORE'" class="text-muted">恢复到 {{ fmtTime(row.targetBackupAt) }} 的备份（整表）</span>
          <span v-else-if="row.emptyRun" class="text-muted">无变化（空运行）</span>
          <template v-else>
            <button type="button" class="scope-expand-btn tnum" :data-testid="`expand-${row.id}`" @click="toggle(row)">{{ expanded[row.id] ? '▾' : '▸' }} {{ row.tableCount }} 张表 · {{ row.partitionCount }} 个分区</button>
            <div v-if="expanded[row.id]" class="run-detail-box">
              <div v-if="expanded[row.id].loading" class="text-muted">加载明细...</div>
              <div v-for="item in expanded[row.id].items" :key="item.tableName" class="run-detail-row">
                <span class="mono">{{ row.dbName }}.{{ item.tableName }}</span>
                <span class="text-muted">{{ itemPartitions(item) }}</span>
                <span class="tnum">{{ fmtSize(item.includedBytes) }}</span>
                <el-tag size="small" :type="item.status === 'SUCCESS' ? 'success' : 'danger'">{{ item.status === 'SUCCESS' ? '成功' : '失败' }}</el-tag>
              </div>
            </div>
          </template>
        </template>
      </el-table-column>
      <el-table-column label="大小" width="90"><template #default="{ row }"><span class="tnum">{{ row.emptyRun ? '—' : fmtSize(row.actualBytes) }}</span></template></el-table-column>
      <el-table-column label="结果" min-width="210">
        <template #default="{ row }">
          <el-tag v-if="row.status === 'SUCCESS'" type="success" size="small">成功</el-tag>
          <template v-else-if="row.status === 'FAILED' || row.status === 'NEEDS_ATTENTION'">
            <el-tag type="danger" size="small" style="margin-right: 6px">失败</el-tag>
            <span class="error-inline">{{ row.errorMessage }}</span>
            <el-button v-if="retry && row.canRetry" link type="primary" size="small" style="margin-left: 6px" @click="onRetry(row.id)">重试</el-button>
          </template>
          <template v-if="row.status === 'NEEDS_ATTENTION' && resolve">
            <el-button link type="primary" size="small" style="margin-left: 6px" :data-testid="`resolve-${row.id}`" @click="onResolve(row.id)">核实后解除保护</el-button>
          </template>
          <el-tag v-else-if="row.status === 'SKIPPED'" type="info" size="small">{{ row.errorMessage || '已跳过' }}</el-tag>
          <el-tag v-else-if="row.status === 'RUNNING' || row.status === 'PENDING'" type="primary" size="small">{{ isRestore(row) ? '恢复中' : '进行中' }}</el-tag>
          <el-tag v-else-if="row.status === 'DELETING'" type="info" size="small">已过保留期，清理中</el-tag>
          <el-tag v-else-if="row.status === 'EXPIRED'" type="info" size="small">已过保留期，已清理</el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="restoreFrom" label="操作" width="80" fixed="right">
        <template #default="{ row }">
          <el-button v-if="row.status === 'SUCCESS' && !isRestore(row)" link type="primary" size="small" :data-testid="`restore-from-${row.id}`" @click="restoreFrom(row)">恢复</el-button>
        </template>
      </el-table-column>
    </el-table>
    <div class="pagination-row"><el-pagination v-model:current-page="filter.page" :page-size="filter.size" :total="total" layout="total, prev, pager, next" @current-change="reload" /></div>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { fmtDuration, fmtSize, fmtTime } from './format'

// 平台「运行记录」和空间「备份记录」共用：load / detail 决定查哪边的接口；没有 retry 就不显示重试
const props = defineProps({
  load: { type: Function, required: true },
  detail: { type: Function, required: true },
  retry: { type: Function, default: null },
  // 空间「备份记录」：成功的备份行可以直接恢复到那一天
  restoreFrom: { type: Function, default: null },
  // 平台管理员：解除需要人工处理的恢复
  resolve: { type: Function, default: null },
  initialStatus: { type: String, default: 'ALL' }
})
const emit = defineEmits(['retried'])

const runs = ref([])
const total = ref(0)
const loading = ref(false)
const filter = reactive({ status: props.initialStatus === 'FAILED' ? 'FAILED' : 'ALL', keyword: '', page: 1, size: 10 })
const expanded = reactive({})
let seq = 0

const itemPartitions = item => {
  if (item.itemKind === 'WHOLE') return '整表'
  if (item.itemKind === 'ABSENT') return '已移出/删除'
  const inc = (item.partitions || []).filter(p => p.included).map(p => p.name)
  return inc.length <= 3 ? inc.join(', ') : `${inc.slice(0, 2).join(', ')} 等 ${inc.length} 个变化分区`
}

async function reload(page = filter.page) {
  filter.page = page
  const mine = ++seq
  loading.value = true
  try {
    const res = await props.load({
      status: filter.status === 'ALL' ? undefined : filter.status,
      keyword: filter.keyword?.trim() || undefined, page: filter.page, size: filter.size
    })
    if (mine !== seq) return
    runs.value = res?.records || []
    total.value = res?.total || 0
  } finally {
    if (mine === seq) loading.value = false
  }
}

async function toggle(row) {
  if (expanded[row.id]) { delete expanded[row.id]; return }
  expanded[row.id] = { loading: true, items: [] }
  try { expanded[row.id] = { loading: false, items: (await props.detail(row.id))?.items || [] } }
  catch { expanded[row.id] = { loading: false, items: [] } }
}

const isRestore = row => row.runType === 'RESTORE' || row.runType === 'RECOVER'
const typeLabel = row => (isRestore(row) ? (row.runType === 'RECOVER' ? '找回' : '恢复') : row.runType === 'FULL' ? '全量' : '增量')
const restoreState = row => ({ SUCCESS: row.runType === 'RECOVER' ? '已找回' : '已恢复', FAILED: '恢复失败', NEEDS_ATTENTION: '需要人工处理' })[row.status] || '恢复中'

async function onResolve(id) {
  await props.resolve(id)
  ElMessage.success('已解除保护，调度已恢复')
  emit('retried')
  await reload(filter.page)
}

async function onRetry(id) {
  await props.retry(id)
  ElMessage.success('已提交重试')
  emit('retried')
  await reload(filter.page)
}

onMounted(() => reload(1))
defineExpose({ reload })
</script>

<style scoped>
.filter-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }
.filter-left { display: flex; align-items: center; gap: 10px; }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.tnum { font-variant-numeric: tabular-nums; }
.cell-primary { font-weight: 500; }
.text-muted { color: var(--el-text-color-secondary); }
.error-inline { color: #cf1322; font-size: 12px; }
.scope-expand-btn { background: none; border: none; color: var(--el-color-primary); cursor: pointer; padding: 0; font-size: 13px; }
.run-detail-box { margin-top: 8px; padding-top: 6px; border-top: 1px dashed var(--el-border-color-lighter); display: flex; flex-direction: column; gap: 4px; }
.run-detail-row { display: grid; grid-template-columns: 1.4fr 1.2fr 70px 56px; gap: 8px; font-size: 12px; align-items: center; }
.pagination-row { display: flex; justify-content: flex-end; margin-top: 12px; }
.small { font-size: 12px; }
</style>
