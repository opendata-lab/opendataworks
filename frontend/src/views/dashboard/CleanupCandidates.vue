<template>
  <section data-testid="cleanup-section">
    <div class="sec-head">
      <div class="sec-title">清理候选 <span class="freshness-note">截至本次查询</span></div>
    </div>
    <div class="tabs" role="tablist">
      <button type="button" class="tab" :class="{ on: tab === 'orphans' }" data-testid="cleanup-tab-orphans" @click="tab = 'orphans'">
        孤立表 {{ orphans.length }}
      </button>
      <button type="button" class="tab" :class="{ on: tab === 'deprecated' }" data-testid="cleanup-tab-deprecated" @click="tab = 'deprecated'">
        已废弃仍有下游 {{ deprecated.length }}
      </button>
    </div>
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
    <div v-else class="surface-box" v-loading="loading">
      <template v-if="tab === 'orphans'">
        <el-alert v-if="data?.orphanNote" :title="data.orphanNote" type="info" :closable="false" show-icon class="note" />
        <el-table :data="orphans" size="small" empty-text="没有孤立表" data-testid="orphan-table">
          <el-table-column label="表" min-width="200" show-overflow-tooltip>
            <template #default="{ row }"><span class="mono">{{ fullName(row) }}</span></template>
          </el-table-column>
          <el-table-column prop="layer" label="分层" width="80" />
          <el-table-column label="大小" width="100"><template #default="{ row }">{{ fmtBytes(row.storageSize) }}</template></el-table-column>
          <el-table-column label="最近访问" width="120"><template #default="{ row }">{{ fmtDate(row.lastAccessTime) }}</template></el-table-column>
          <el-table-column label="判定" min-width="220"><template #default>无上下游血缘、无产出任务、90 天无访问</template></el-table-column>
          <el-table-column label="" width="80">
            <template #default="{ row }"><router-link class="table-link" :to="tableLink(row)">去处理</router-link></template>
          </el-table-column>
        </el-table>
      </template>
      <el-table v-else :data="deprecated" size="small" empty-text="没有仍被读取的废弃表" data-testid="deprecated-table">
        <el-table-column label="表" min-width="200" show-overflow-tooltip>
          <template #default="{ row }"><span class="mono">{{ fullName(row) }}</span></template>
        </el-table-column>
        <el-table-column label="废弃时间" width="120"><template #default="{ row }">{{ fmtDate(row.deprecatedAt) }}</template></el-table-column>
        <el-table-column label="仍在读它的" min-width="260">
          <template #default="{ row }">{{ readerText(row) }}</template>
        </el-table-column>
        <el-table-column label="" width="80">
          <template #default="{ row }"><router-link class="table-link" :to="tableLink(row)">去处理</router-link></template>
        </el-table-column>
      </el-table>
    </div>
  </section>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { getCleanupCandidates } from '@/api/overview'

const tab = ref('orphans')
const loading = ref(false)
const error = ref('')
const data = ref(null)
let controller = null

const orphans = computed(() => data.value?.orphans || [])
const deprecated = computed(() => data.value?.deprecated || [])

const fullName = row => (row.tableName?.startsWith(`${row.dbName}.`) ? row.tableName : `${row.dbName}.${row.tableName}`)
const tableLink = row => ({ path: `/tables/${row.tableId}`, query: { spaceId: String(row.spaceId) } })
const fmtDate = v => (v ? String(v).slice(0, 10) : '无记录')
const fmtBytes = b => {
  const n = Number(b) || 0
  if (n >= 1024 ** 3) return `${(n / 1024 ** 3).toFixed(1)} GB`
  if (n >= 1024 ** 2) return `${(n / 1024 ** 2).toFixed(1)} MB`
  return n > 0 ? `${Math.max(1, Math.round(n / 1024))} KB` : '—'
}
// 别的空间的任务只给数量，不显示名字
const readerText = row => [
  ...(row.readers || []).map(r => (r.workflowName ? `${r.taskName}（${r.workflowName}）` : r.taskName)),
  ...(row.otherSpaceReaders ? [`其他空间 ${row.otherSpaceReaders} 个任务`] : [])
].join('、')

onMounted(async () => {
  controller = new AbortController()
  loading.value = true
  try {
    data.value = await getCleanupCandidates({ signal: controller.signal })
  } catch (e) {
    if (!controller.signal.aborted) error.value = e?.message || '清理候选加载失败'
  } finally {
    loading.value = false
  }
})
onBeforeUnmount(() => controller?.abort())
</script>

<style scoped>
.tabs { display: flex; gap: 4px; margin-bottom: 8px; }
.tab { background: none; border: none; border-bottom: 2px solid transparent; padding: 6px 10px; cursor: pointer; color: var(--el-text-color-regular); font-size: 13px; }
.tab.on { color: var(--el-color-primary); border-bottom-color: var(--el-color-primary); }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.note { margin-bottom: 8px; }
.table-link { color: var(--el-color-primary); text-decoration: none; }
</style>
