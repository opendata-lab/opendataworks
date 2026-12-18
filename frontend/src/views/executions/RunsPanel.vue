<template>
  <div class="runs-panel">
    <div class="filter-bar">
      <template v-if="!isWorkflowMode">
        <el-select
          v-model="filters.scope"
          size="small"
          style="width: 136px"
          aria-label="空间范围"
          data-testid="runs-scope-select"
          @change="handleScopeChange"
        >
          <el-option value="current" label="当前空间" />
          <el-option value="all" label="我的全部空间" />
        </el-select>
        <el-select
          v-model="filters.workflowId"
          size="small"
          placeholder="全部工作流"
          clearable
          filterable
          style="width: 210px"
          aria-label="工作流"
          data-testid="runs-workflow-select"
          @change="applyFilters()"
        >
          <el-option
            v-for="wf in workflowOptions"
            :key="wf.id"
            :label="filters.scope === 'all' ? `${wf.name}（${wf.spaceName}）` : wf.name"
            :value="wf.id"
          />
        </el-select>
      </template>

      <el-select
        v-model="filters.status"
        size="small"
        style="width: 120px"
        aria-label="状态"
        data-testid="runs-status-select"
        @change="applyFilters()"
      >
        <el-option value="all" label="全部状态" />
        <el-option value="success" label="成功" />
        <el-option value="failed" label="失败" />
        <el-option value="running" label="运行中" />
        <el-option value="killed" label="已终止" />
      </el-select>

      <el-select
        v-model="filters.timeRange"
        size="small"
        style="width: 124px"
        aria-label="时间范围"
        data-testid="runs-time-select"
        @change="handleTimeRangeChange"
      >
        <el-option value="today" label="今日" />
        <el-option value="7d" label="近 7 天" />
        <el-option value="30d" label="近 30 天" />
        <el-option value="all" label="全部时间" />
        <el-option v-if="filters.timeRange === 'custom'" value="custom" label="指定时段" />
      </el-select>

      <el-select
        v-if="!isWorkflowMode"
        v-model="filters.ownerId"
        size="small"
        placeholder="全部负责人"
        clearable
        filterable
        style="width: 140px"
        aria-label="负责人"
        data-testid="runs-owner-select"
        @change="applyFilters()"
      >
        <el-option v-for="owner in ownerOptions" :key="owner.id" :label="owner.displayName" :value="owner.id" />
      </el-select>

      <el-button
        v-if="hasExtraFilter"
        link
        type="primary"
        size="small"
        data-testid="runs-clear-btn"
        @click="clearFilters"
      >
        清除筛选
      </el-button>

      <span v-if="coverageNote" class="coverage-note">{{ coverageNote }}</span>
    </div>

    <div class="status-pills" role="group" aria-label="状态计数筛选">
      <button
        type="button"
        class="status-pill"
        :class="{ active: filters.status === 'all' }"
        data-testid="status-pill-all"
        @click="selectStatus('all')"
      >
        全部 ({{ counts.all || 0 }})
      </button>
      <button
        type="button"
        class="status-pill pill-success"
        :class="{ active: filters.status === 'success' }"
        data-testid="status-pill-success"
        @click="selectStatus('success')"
      >
        <span class="pill-dot dot-success" />成功 ({{ counts.success || 0 }})
      </button>
      <button
        type="button"
        class="status-pill pill-failed"
        :class="{ active: filters.status === 'failed' }"
        data-testid="status-pill-failed"
        @click="selectStatus('failed')"
      >
        <span class="pill-dot dot-failed" />失败 ({{ counts.failed || 0 }})
      </button>
      <button
        type="button"
        class="status-pill pill-running"
        :class="{ active: filters.status === 'running' }"
        data-testid="status-pill-running"
        @click="selectStatus('running')"
      >
        <span class="pill-dot dot-running" />运行中 ({{ counts.running || 0 }})
      </button>
      <button
        v-if="(counts.killed || 0) > 0 || filters.status === 'killed'"
        type="button"
        class="status-pill pill-stopped"
        :class="{ active: filters.status === 'killed' }"
        data-testid="status-pill-killed"
        @click="selectStatus('killed')"
      >
        <span class="pill-dot dot-stopped" />已终止 ({{ counts.killed || 0 }})
      </button>
    </div>

    <el-alert
      v-if="filters.runId"
      type="warning"
      :closable="false"
      show-icon
      class="highlight-banner"
      data-testid="runs-highlight-banner"
    >
      <template #title>
        <span>已定位运行记录 #{{ filters.runId }}（已忽略默认时间范围）</span>
        <el-button link type="primary" size="small" @click="clearHighlight">取消高亮</el-button>
      </template>
    </el-alert>

    <el-alert v-if="loadError" type="error" :title="loadError" :closable="false" show-icon data-testid="runs-load-error">
      <el-button link type="primary" size="small" @click="loadRuns">重试</el-button>
    </el-alert>

    <WorkflowInstanceTable
      v-if="!loadError"
      :instances="hasValidResponse ? records : []"
      :loading="loading"
      empty-text="当前筛选下暂无运行记录"
      expandable
      :show-workflow-name="!isWorkflowMode"
      :show-space="!isWorkflowMode && filters.scope === 'all'"
      :show-owner="!isWorkflowMode"
      show-source
      show-error-message
      :highlight-run-id="filters.runId"
      :row-scoped-permissions="!isWorkflowMode"
      @refresh="loadRuns"
    />

    <el-pagination
      v-if="!loadError && hasValidResponse && total > 0"
      v-model:current-page="filters.page"
      v-model:page-size="filters.size"
      :total="total"
      :page-sizes="[10, 20, 50]"
      layout="total, sizes, prev, pager, next, jumper"
      class="pagination"
      @size-change="handlePageChange"
      @current-change="handlePageChange"
    />
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getPortalRuns } from '@/api/overview'
import { isDemoMode } from '@/demo/runtime'
import { useSpaceStore } from '@/stores/spaces'
import WorkflowInstanceTable from '@/components/WorkflowInstanceTable.vue'
import { buildPortalRunParams, parseRunsQuery, serializeRunsQuery } from './executionMonitorModel'

const props = defineProps({
  mode: { type: String, default: 'global' },
  fixedWorkflowId: { type: [Number, String], default: null },
  fixedSpaceId: { type: [Number, String], default: null }
})

const isWorkflowMode = computed(() => props.mode === 'workflow')
const route = useRoute()
const router = useRouter()
const spaces = useSpaceStore()

const zeroCounts = () => ({ all: 0, success: 0, failed: 0, running: 0, killed: 0, paused: 0, pending: 0 })

const loading = ref(false)
const loadError = ref('')
const hasValidResponse = ref(false)
const records = ref([])
const total = ref(0)
const counts = ref(zeroCounts())
const workflowOptions = ref([])
const ownerOptions = ref([])
const coverageStart = ref(null)
const unlinkedLocalLogCount = ref(0)
let lastScopeKey = ''

const clearScopeState = () => {
  records.value = []
  total.value = 0
  counts.value = zeroCounts()
  workflowOptions.value = []
  ownerOptions.value = []
  coverageStart.value = null
  unlinkedLocalLogCount.value = 0
  hasValidResponse.value = false
}

const currentFilterKey = () =>
  JSON.stringify([
    filters.scope, filters.spaceId, filters.workflowId, filters.ownerId,
    filters.status, filters.timeRange, filters.from, filters.to,
    filters.runId, filters.page, filters.size
  ])

const defaultSpaceId = () => (props.fixedSpaceId ? String(props.fixedSpaceId) : spaces.currentSpaceId)

const filters = reactive({
  scope: 'current',
  spaceId: defaultSpaceId(),
  workflowId: props.fixedWorkflowId ? String(props.fixedWorkflowId) : '',
  ownerId: '',
  status: 'all',
  timeRange: '7d',
  from: '',
  to: '',
  runId: '',
  page: 1,
  size: 20
})

const hasExtraFilter = computed(() =>
  Boolean((!isWorkflowMode.value && (filters.workflowId || filters.ownerId)) || filters.status !== 'all' || filters.runId || filters.from || filters.to)
)

const coverageNote = computed(() => {
  const parts = []
  if (coverageStart.value) parts.push(`统计起自 ${String(coverageStart.value).slice(0, 10)}`)
  if (unlinkedLocalLogCount.value > 0) parts.push(`另有 ${unlinkedLocalLogCount.value} 条未关联历史日志`)
  return parts.join(' · ')
})

let controller = null
let requestSeq = 0

const syncFromRoute = () => {
  const prevScopeKey = lastScopeKey
  if (isWorkflowMode.value) {
    filters.scope = 'current'
    filters.spaceId = props.fixedSpaceId ? String(props.fixedSpaceId) : spaces.currentSpaceId
    filters.workflowId = props.fixedWorkflowId ? String(props.fixedWorkflowId) : ''
    filters.ownerId = ''
  } else {
    const parsed = parseRunsQuery(route.query, spaces.currentSpaceId)
    Object.assign(filters, parsed)
    if (filters.scope === 'current' && filters.spaceId && spaces.find(filters.spaceId)) {
      spaces.remember(filters.spaceId)
    }
  }
  const nextScopeKey = `${filters.scope}:${filters.spaceId}`
  if (prevScopeKey && nextScopeKey !== prevScopeKey) {
    clearScopeState()
  }
  lastScopeKey = nextScopeKey
}

const pushRouteQuery = () => {
  if (isWorkflowMode.value) return
  const next = serializeRunsQuery(filters)
  const curr = route.query || {}
  const same = Object.keys(next).length === Object.keys(curr).length
    && Object.entries(next).every(([k, v]) => String(curr[k] ?? '') === String(v))
  if (!same) router.push({ path: route.path, query: next })
}

const loadRuns = async () => {
  if (filters.scope === 'current' && !filters.spaceId && !isDemoMode) {
    clearScopeState()
    return
  }
  controller?.abort()
  controller = new AbortController()
  const seq = ++requestSeq
  const expectedKey = currentFilterKey()
  loading.value = true
  loadError.value = ''
  hasValidResponse.value = false
  try {
    const params = buildPortalRunParams(filters)
    const res = await getPortalRuns(params, { signal: controller.signal })
    if (seq !== requestSeq || currentFilterKey() !== expectedKey) return
    records.value = res?.records || []
    total.value = Number(res?.total || 0)
    counts.value = res?.counts || zeroCounts()
    workflowOptions.value = res?.workflowOptions || []
    ownerOptions.value = res?.ownerOptions || []
    if (res?.coverageStart != null) coverageStart.value = res.coverageStart
    if (res?.unlinkedLocalLogCount != null) unlinkedLocalLogCount.value = Number(res.unlinkedLocalLogCount)
    hasValidResponse.value = true
  } catch (error) {
    if (seq !== requestSeq || controller.signal.aborted) return
    records.value = []
    total.value = 0
    hasValidResponse.value = false
    loadError.value = error?.message || '运行记录加载失败'
  } finally {
    if (seq === requestSeq) loading.value = false
  }
}

const applyFilters = () => {
  filters.page = 1
  if (isWorkflowMode.value) {
    void loadRuns()
  } else {
    pushRouteQuery()
  }
}

const handleScopeChange = (nextScope) => {
  clearScopeState()
  filters.scope = nextScope
  filters.spaceId = nextScope === 'all' ? '' : spaces.currentSpaceId
  lastScopeKey = `${filters.scope}:${filters.spaceId}`
  filters.workflowId = ''
  filters.ownerId = ''
  filters.runId = ''
  applyFilters()
}

const handleTimeRangeChange = () => {
  filters.from = ''
  filters.to = ''
  filters.runId = ''
  applyFilters()
}

const selectStatus = (status) => {
  filters.status = status
  applyFilters()
}

const clearHighlight = () => {
  filters.runId = ''
  filters.timeRange = '7d'
  filters.from = ''
  filters.to = ''
  applyFilters()
}

const clearFilters = () => {
  if (!isWorkflowMode.value) {
    filters.workflowId = ''
    filters.ownerId = ''
  }
  filters.status = 'all'
  filters.runId = ''
  filters.from = ''
  filters.to = ''
  filters.timeRange = '7d'
  applyFilters()
}

const handlePageChange = () => {
  if (isWorkflowMode.value) void loadRuns()
  else pushRouteQuery()
}

watch(
  () => route.query,
  () => {
    if (isWorkflowMode.value) return
    syncFromRoute()
    void loadRuns()
  }
)

watch(
  () => [props.fixedWorkflowId, props.fixedSpaceId],
  () => {
    if (!isWorkflowMode.value) return
    syncFromRoute()
    void loadRuns()
  }
)

onMounted(() => {
  syncFromRoute()
  void loadRuns()
})

onBeforeUnmount(() => controller?.abort())
</script>

<style scoped>
.runs-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.filter-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.coverage-note {
  margin-left: auto;
  font-size: 12px;
  color: var(--odw-text-secondary, #718096);
}

.status-pills {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.status-pill {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  height: 28px;
  padding: 0 11px;
  border-radius: 14px;
  border: 1px solid var(--odw-border, #e2e8f0);
  background: #fff;
  color: #606266;
  font-size: 12.5px;
  font-weight: 500;
  cursor: pointer;
  transition: all 0.15s;
}

.status-pill:hover {
  border-color: #b3d8ff;
  color: #409eff;
  background: #f8fbff;
}

.status-pill.active {
  background: var(--odw-primary, #2c5282);
  border-color: var(--odw-primary, #2c5282);
  color: #fff;
  font-weight: 600;
}

.status-pill.pill-success.active { background: #52c41a; border-color: #52c41a; }
.status-pill.pill-failed.active { background: #f5222d; border-color: #f5222d; }
.status-pill.pill-running.active { background: #409eff; border-color: #409eff; }
.status-pill.pill-stopped.active { background: #64748b; border-color: #64748b; }

.pill-dot { width: 7px; height: 7px; border-radius: 50%; flex: none; }
.dot-success { background: #52c41a; }
.dot-failed { background: #f5222d; }
.dot-running { background: #1890ff; }
.dot-stopped { background: #94a3b8; }
.status-pill.active .pill-dot { background: #fff; }

.highlight-banner :deep(.el-alert__title) {
  display: flex;
  align-items: center;
  gap: 10px;
}

.pagination {
  justify-content: flex-end;
  margin-top: 4px;
}
</style>
