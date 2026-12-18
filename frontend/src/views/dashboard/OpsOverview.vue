<template>
  <div class="page-flow" v-loading="loading">
    <el-empty
      v-if="!isDemoMode && spaces.loaded && !spaces.items.length"
      description="你还没有加入任何空间，请联系空间管理员"
    />

    <template v-else>
      <div class="control-row">
        <div class="seg-switch" role="group" aria-label="空间范围">
          <button
            type="button"
            class="seg-btn"
            :class="{ active: scope === 'current' }"
            data-testid="ops-scope-current"
            @click="switchScope('current')"
          >
            当前空间
          </button>
          <button
            type="button"
            class="seg-btn"
            :class="{ active: scope === 'all' }"
            data-testid="ops-scope-all"
            @click="switchScope('all')"
          >
            我的全部空间
          </button>
        </div>

        <span v-if="data" class="freshness-note" data-testid="ops-freshness">
          <template v-if="data.hasRunData">
            <template v-if="data.lastSyncedAt">最近同步 {{ formatDateTime(data.lastSyncedAt) }} · </template>
            查询于 {{ formatDateTime(data.updatedAt) }}
            <template v-if="data.coverageStart"> · 运行统计起自 {{ formatDate(data.coverageStart) }}</template>
          </template>
          <template v-else>
            查询于 {{ formatDateTime(data.updatedAt) }} · 尚无已同步运行记录
          </template>
          <template v-if="data.unlinkedLocalLogCount > 0"> · 另有 {{ data.unlinkedLocalLogCount }} 条未关联历史日志</template>
        </span>
      </div>

      <el-alert v-if="loadError" type="error" :title="loadError" :closable="false" show-icon>
        <el-button link type="primary" size="small" @click="loadOps">重试</el-button>
      </el-alert>

      <template v-else-if="data">
        <el-alert
          v-if="!data.hasRunData"
          type="info"
          :closable="false"
          show-icon
          data-testid="ops-runs-unavailable"
          title="尚无已同步的运行数据，执行类统计暂不可用；数据任务与巡检统计仍可查看。"
        />

        <div class="kpi-grid-6">
          <div class="stat-card stat-card--link" data-testid="ops-kpi-tasks" @click="openTasksTarget">
            <div class="stat-val">{{ data.totalTasks }}</div>
            <div class="stat-lbl">数据任务</div>
          </div>
          <div
            class="stat-card"
            :class="{ 'stat-card--link': data.hasRunData, 'stat-card--muted': !data.hasRunData }"
            data-testid="ops-kpi-today-total"
            @click="data.hasRunData && goRuns('', 'today')"
          >
            <div class="stat-val">{{ data.hasRunData ? data.todayExecutions : '不可用' }}</div>
            <div class="stat-lbl">今日执行</div>
          </div>
          <div
            class="stat-card"
            :class="{ 'stat-card--link': data.hasRunData, 'stat-card--muted': !data.hasRunData }"
            data-testid="ops-kpi-today-success"
            @click="data.hasRunData && goRuns('success', 'today')"
          >
            <div class="stat-val" :class="{ 'val-success': data.hasRunData }">{{ data.hasRunData ? data.todaySuccessExecutions : '不可用' }}</div>
            <div class="stat-lbl">今日成功</div>
            <div v-if="data.hasRunData" class="stat-sub val-success">成功率 {{ data.todaySuccessRate }}%</div>
          </div>
          <div
            class="stat-card"
            :class="{ 'stat-card--link': data.hasRunData, 'stat-card--muted': !data.hasRunData }"
            data-testid="ops-kpi-today-failed"
            @click="data.hasRunData && goRuns('failed', 'today')"
          >
            <div class="stat-val" :class="{ 'val-danger': data.hasRunData && data.todayFailedExecutions > 0 }">
              {{ data.hasRunData ? data.todayFailedExecutions : '不可用' }}
            </div>
            <div class="stat-lbl">今日失败</div>
          </div>
          <div
            class="stat-card"
            :class="{ 'stat-card--link': data.hasRunData, 'stat-card--muted': !data.hasRunData }"
            data-testid="ops-kpi-running"
            @click="data.hasRunData && goRuns('running', 'all')"
          >
            <div class="stat-val" :class="{ 'val-primary': data.hasRunData }">{{ data.hasRunData ? data.runningExecutions : '不可用' }}</div>
            <div class="stat-lbl">运行中</div>
          </div>
          <div class="stat-card stat-card--link" data-testid="ops-kpi-issues" @click="openIssuesTarget(false)">
            <div class="stat-val" :class="{ 'val-warning': data.openIssues > 0 }">{{ data.openIssues }}</div>
            <div class="stat-lbl">待解决问题</div>
            <div
              v-if="data.criticalIssues > 0"
              class="stat-sub val-danger"
              data-testid="ops-kpi-critical"
              @click.stop="openIssuesTarget(true)"
            >
              严重 {{ data.criticalIssues }}
            </div>
          </div>
        </div>

        <template v-if="data.hasRunData">
        <div class="cumulative-strip" data-testid="ops-cumulative-strip">
          <button type="button" class="cum-link" @click="goRuns('', 'all')">
            总执行次数 <b>{{ data.totalExecutions }}</b>
          </button>
          <button type="button" class="cum-link" @click="goRuns('success', 'all')">
            累计成功 <b class="val-success">{{ data.successExecutions }}</b>
          </button>
          <button type="button" class="cum-link" @click="goRuns('failed', 'all')">
            累计失败 <b :class="{ 'val-danger': data.failedExecutions > 0 }">{{ data.failedExecutions }}</b>
          </button>
          <button type="button" class="cum-link" @click="goRuns('success', 'all')">
            累计成功率 <b>{{ data.executionSuccessRate }}%</b>
          </button>
        </div>

        <div class="two-col">
          <section>
            <div class="sec-head">
              <div class="sec-title">运行状态分布</div>
              <el-select v-model="distRange" size="small" style="width: 100px" aria-label="状态分布时间范围">
                <el-option value="today" label="今日" />
                <el-option value="7d" label="近 7 天" />
                <el-option value="all" label="累计" />
              </el-select>
            </div>
            <div class="surface-box surface-box--pad dist-box">
              <svg width="132" height="132" viewBox="0 0 120 120" aria-label="运行状态环形图">
                <circle cx="60" cy="60" r="46" fill="none" stroke="#edf2f7" stroke-width="14" />
                <circle cx="60" cy="60" r="46" fill="none" stroke="#52c41a" stroke-width="14" :stroke-dasharray="`${donut.segSuccess} ${donut.circ}`" transform="rotate(-90 60 60)" />
                <circle cx="60" cy="60" r="46" fill="none" stroke="#f5222d" stroke-width="14" :stroke-dasharray="`${donut.segFail} ${donut.circ}`" :stroke-dashoffset="-donut.segSuccess" transform="rotate(-90 60 60)" />
                <circle cx="60" cy="60" r="46" fill="none" stroke="#1890ff" stroke-width="14" :stroke-dasharray="`${donut.segRun} ${donut.circ}`" :stroke-dashoffset="-(donut.segSuccess + donut.segFail)" transform="rotate(-90 60 60)" />
                <text x="60" y="57" text-anchor="middle" font-size="16" font-weight="700" fill="#1a202c">{{ dist.rate }}%</text>
                <text x="60" y="73" text-anchor="middle" font-size="11" fill="#718096">成功率</text>
              </svg>
              <div class="legend-col">
                <button type="button" class="legend-link" @click="goRuns('success', distRange)">
                  <span class="swatch sw-success" />成功：<b>{{ dist.success }}</b>
                </button>
                <button type="button" class="legend-link" @click="goRuns('failed', distRange)">
                  <span class="swatch sw-failed" />失败：<b :class="{ 'val-danger': dist.failed > 0 }">{{ dist.failed }}</b>
                </button>
                <button type="button" class="legend-link" @click="goRuns('running', distRange)">
                  <span class="swatch sw-running" />运行中：<b>{{ dist.running }}</b>
                </button>
                <button type="button" class="legend-link" @click="goRuns('killed', distRange)">
                  <span class="swatch sw-killed" />已终止：<b>{{ dist.killed }}</b>
                </button>
              </div>
            </div>
          </section>

          <section data-testid="completion-trend-section">
            <div class="sec-head">
              <div class="sec-title">今日完成趋势 vs 近 7 日均值</div>
              <div class="trend-legend">
                <span><b class="val-primary">━</b> 今日累计</span>
                <span><b style="color: #94a3b8">╌</b> 近 7 日均值</span>
              </div>
            </div>
            <div class="surface-box surface-box--pad trend-box">
              <svg viewBox="0 0 420 144" class="trend-svg" aria-label="今日完成趋势">
                <line x1="34" y1="20" x2="404" y2="20" stroke="#f1f5f9" />
                <line x1="34" y1="65" x2="404" y2="65" stroke="#f1f5f9" />
                <line x1="34" y1="110" x2="404" y2="110" stroke="#e2e8f0" />
                <text x="6" y="24" font-size="10" fill="#94a3b8">{{ trendMaxY }}</text>
                <text x="10" y="69" font-size="10" fill="#94a3b8">{{ Math.round(trendMaxY / 2) }}</text>
                <text x="16" y="114" font-size="10" fill="#94a3b8">0</text>
                <text x="34" y="130" font-size="10" fill="#94a3b8">00:00</text>
                <text x="125" y="130" font-size="10" fill="#94a3b8">06:00</text>
                <text x="218" y="130" font-size="10" fill="#94a3b8">12:00</text>
                <text x="310" y="130" font-size="10" fill="#94a3b8">18:00</text>
                <text x="380" y="130" font-size="10" fill="#94a3b8">23:00</text>
                <polyline v-if="avgLinePoints" fill="none" stroke="#94a3b8" stroke-width="2" stroke-dasharray="4 4" :points="avgLinePoints" />
                <polyline v-if="todayLinePoints" fill="none" stroke="#409eff" stroke-width="2.5" :points="todayLinePoints" />
              </svg>
            </div>
          </section>
        </div>

        <div class="two-col">
          <section data-testid="slowest-runs-section">
            <div class="sec-head">
              <div class="sec-title">近 7 天耗时最长运行 <span class="freshness-note">Top 10</span></div>
            </div>
            <div class="surface-box">
              <el-table :data="data.slowestRuns || []" size="small" empty-text="近 7 天暂无运行耗时记录">
                <el-table-column label="工作流" min-width="150" show-overflow-tooltip>
                  <template #default="{ row }">
                    <el-button link type="primary" size="small" @click="goRunHighlight(row)">
                      {{ row.workflowName }}
                    </el-button>
                  </template>
                </el-table-column>
                <el-table-column v-if="scope === 'all'" prop="spaceName" label="空间" width="100" show-overflow-tooltip />
                <el-table-column label="耗时" width="100">
                  <template #default="{ row }">{{ formatDurationSeconds(row.durationSeconds) }}</template>
                </el-table-column>
                <el-table-column label="开始时间" min-width="135">
                  <template #default="{ row }">{{ formatDateTime(row.startTime) }}</template>
                </el-table-column>
              </el-table>
            </div>
          </section>

          <section data-testid="top-failed-section">
            <div class="sec-head">
              <div class="sec-title">近 7 天失败最多工作流 <span class="freshness-note">Top 5</span></div>
            </div>
            <div class="surface-box">
              <el-table :data="data.topFailedWorkflows || []" size="small" empty-text="近 7 天无失败工作流">
                <el-table-column label="工作流" min-width="150" show-overflow-tooltip>
                  <template #default="{ row }">
                    <router-link class="wf-link" :to="{ path: `/workflows/${row.workflowId}`, query: { spaceId: String(row.spaceId) } }">
                      {{ row.workflowName }}
                    </router-link>
                  </template>
                </el-table-column>
                <el-table-column v-if="scope === 'all'" prop="spaceName" label="空间" width="100" show-overflow-tooltip />
                <el-table-column label="失败次数" width="90">
                  <template #default="{ row }">
                    <el-tag type="danger" size="small">{{ row.failedCount }} 次</el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="操作" width="110">
                  <template #default="{ row }">
                    <el-button link type="danger" size="small" @click="goWorkflowFailedRuns(row)">查看失败</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </section>
        </div>
        </template>
      </template>
    </template>

    <el-dialog v-model="spacePicker.visible" :title="spacePicker.title" width="420px">
      <div class="picker-list">
        <button
          v-for="item in spacePicker.items"
          :key="item.spaceId"
          type="button"
          class="picker-item"
          @click="selectPickedSpace(item)"
        >
          <span>{{ item.spaceName }}</span>
          <span class="picker-count">{{ item.label }}</span>
        </button>
      </div>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getOpsOverview } from '@/api/overview'
import { isDemoMode } from '@/demo/runtime'
import { useSpaceStore } from '@/stores/spaces'
import { formatDurationSeconds } from '@/components/workflowInstanceDisplay'

const route = useRoute()
const router = useRouter()
const spaces = useSpaceStore()

const loading = ref(false)
const loadError = ref('')
const data = ref(null)
const distRange = ref('today')
const scope = ref('current')
const spaceId = ref('')
const spacePicker = reactive({ visible: false, title: '', kind: 'tasks', criticalOnly: false, items: [] })

let controller = null
let seq = 0

const syncFromRoute = () => {
  const qScope = String(route.query?.scope || '').toLowerCase()
  scope.value = qScope === 'all' ? 'all' : 'current'
  spaceId.value = scope.value === 'all' ? '' : String(route.query?.spaceId || spaces.currentSpaceId || '')
  if (scope.value === 'current' && spaceId.value && spaces.find(spaceId.value)) {
    spaces.remember(spaceId.value)
  }
}

const loadOps = async () => {
  if (scope.value === 'current' && !spaceId.value && !isDemoMode) {
    data.value = null
    return
  }
  controller?.abort()
  controller = new AbortController()
  const mine = ++seq
  loading.value = true
  loadError.value = ''
  try {
    const params = scope.value === 'all' ? { scope: 'all' } : { scope: 'current', spaceId: Number(spaceId.value) }
    const res = await getOpsOverview(params, { signal: controller.signal })
    if (mine !== seq) return
    data.value = res
  } catch (error) {
    if (mine !== seq || controller.signal.aborted) return
    loadError.value = error?.message || '运维概览加载失败'
  } finally {
    if (mine === seq) loading.value = false
  }
}

const switchScope = (nextScope) => {
  if (scope.value === nextScope) return
  const query = nextScope === 'all'
    ? { scope: 'all' }
    : { scope: 'current', ...(spaces.currentSpaceId ? { spaceId: spaces.currentSpaceId } : {}) }
  router.push({ path: '/ops-overview', query })
}

const goRuns = (status, range) => {
  const query = { scope: scope.value }
  if (scope.value === 'current' && spaceId.value) query.spaceId = spaceId.value
  if (status) query.status = status
  if (range === 'today' && data.value?.todayFrom && data.value?.todayTo) {
    query.timeRange = 'today'
    query.from = data.value.todayFrom
    query.to = data.value.todayTo
  } else if (range === '7d' && data.value?.recent7dFrom && data.value?.recent7dTo) {
    query.timeRange = '7d'
    query.from = data.value.recent7dFrom
    query.to = data.value.recent7dTo
  } else {
    query.timeRange = range || 'all'
  }
  router.push({ path: '/runs', query })
}

const goRunHighlight = (row) => {
  router.push({
    path: '/runs',
    query: { scope: 'current', spaceId: String(row.spaceId), runId: String(row.runId) }
  })
}

const goWorkflowFailedRuns = (row) => {
  const query = {
    scope: scope.value,
    ...(scope.value === 'current' && spaceId.value ? { spaceId: spaceId.value } : {}),
    workflowId: String(row.workflowId),
    status: 'failed',
    timeRange: '7d'
  }
  if (data.value?.recent7dFrom && data.value?.recent7dTo) {
    query.from = data.value.recent7dFrom
    query.to = data.value.recent7dTo
  }
  router.push({ path: '/runs', query })
}

const openTasksTarget = () => {
  if (scope.value === 'current') {
    router.push({ path: '/tasks', query: spaceId.value ? { spaceId: spaceId.value } : {} })
    return
  }
  const items = (data.value?.tasksBySpace || []).map((s) => ({
    spaceId: s.spaceId,
    spaceName: s.spaceName,
    label: `${s.count} 个任务`
  }))
  if (items.length === 1) {
    router.push({ path: '/tasks', query: { spaceId: String(items[0].spaceId) } })
    return
  }
  spacePicker.title = '选择空间查看数据任务'
  spacePicker.kind = 'tasks'
  spacePicker.items = items
  spacePicker.visible = true
}

const openIssuesTarget = (criticalOnly) => {
  if (scope.value === 'current') {
    router.push({
      path: '/inspection',
      query: {
        ...(spaceId.value ? { spaceId: spaceId.value } : {}),
        status: 'open',
        ...(criticalOnly ? { severity: 'critical' } : {})
      }
    })
    return
  }
  const items = (data.value?.issuesBySpace || []).map((s) => ({
    spaceId: s.spaceId,
    spaceName: s.spaceName,
    label: criticalOnly ? `严重 ${s.criticalCount} 项` : `待处理 ${s.openCount} 项`
  }))
  if (items.length === 1) {
    router.push({
      path: '/inspection',
      query: { spaceId: String(items[0].spaceId), status: 'open', ...(criticalOnly ? { severity: 'critical' } : {}) }
    })
    return
  }
  spacePicker.title = criticalOnly ? '选择空间查看严重巡检问题' : '选择空间查看待解决巡检问题'
  spacePicker.kind = 'issues'
  spacePicker.criticalOnly = criticalOnly
  spacePicker.items = items
  spacePicker.visible = true
}

const selectPickedSpace = (item) => {
  spacePicker.visible = false
  if (spacePicker.kind === 'tasks') {
    router.push({ path: '/tasks', query: { spaceId: String(item.spaceId) } })
  } else {
    router.push({
      path: '/inspection',
      query: { spaceId: String(item.spaceId), status: 'open', ...(spacePicker.criticalOnly ? { severity: 'critical' } : {}) }
    })
  }
}

const dist = computed(() => {
  const d = data.value
  if (!d) return { total: 0, success: 0, failed: 0, running: 0, killed: 0, rate: 0 }
  if (distRange.value === '7d') {
    return {
      total: d.recent7dExecutions || 0,
      success: d.recent7dSuccessExecutions || 0,
      failed: d.recent7dFailedExecutions || 0,
      running: d.recent7dRunningExecutions || 0,
      killed: d.recent7dKilledExecutions || 0,
      rate: d.recent7dSuccessRate || 0
    }
  }
  if (distRange.value === 'all') {
    return {
      total: d.totalExecutions || 0,
      success: d.successExecutions || 0,
      failed: d.failedExecutions || 0,
      running: d.runningExecutions || 0,
      killed: d.killedExecutions || 0,
      rate: d.executionSuccessRate || 0
    }
  }
  return {
    total: d.todayExecutions || 0,
    success: d.todaySuccessExecutions || 0,
    failed: d.todayFailedExecutions || 0,
    running: d.todayRunningExecutions || 0,
    killed: d.todayKilledExecutions || 0,
    rate: d.todaySuccessRate || 0
  }
})

const donut = computed(() => {
  const circ = 2 * Math.PI * 46
  const denom = Math.max(dist.value.total, 1)
  return {
    circ,
    segSuccess: (dist.value.success / denom) * circ,
    segFail: (dist.value.failed / denom) * circ,
    segRun: (dist.value.running / denom) * circ
  }
})

const trendMaxY = computed(() => {
  const pts = data.value?.completionTrend || []
  const max = Math.max(
    ...pts.map((p) => Math.max(Number(p.todayCompleted || 0), Number(p.avg7dCompleted || 0))),
    1
  )
  return Math.ceil(max)
})

const avgLinePoints = computed(() => {
  const pts = data.value?.completionTrend || []
  if (!pts.length) return ''
  return pts.map((p, idx) => {
    const x = 34 + (idx * 370) / Math.max(pts.length - 1, 1)
    const y = 110 - (Number(p.avg7dCompleted || 0) / trendMaxY.value) * 90
    return `${Math.round(x * 10) / 10},${Math.round(y * 10) / 10}`
  }).join(' ')
})

const todayLinePoints = computed(() => {
  const pts = (data.value?.completionTrend || []).filter((p) => p.todayCompleted != null)
  if (!pts.length) return ''
  const totalHrs = Math.max((data.value?.completionTrend || []).length - 1, 1)
  return pts.map((p) => {
    const x = 34 + (p.hour * 370) / totalHrs
    const y = 110 - (Number(p.todayCompleted || 0) / trendMaxY.value) * 90
    return `${Math.round(x * 10) / 10},${Math.round(y * 10) / 10}`
  }).join(' ')
})

const formatDateTime = (v) => (v ? String(v).replace('T', ' ').split('.')[0] : '-')
const formatDate = (v) => (v ? String(v).slice(0, 10) : '-')

watch(() => route.query, () => {
  syncFromRoute()
  void loadOps()
})

watch(() => spaces.currentSpaceId, () => {
  if (scope.value === 'current' && !route.query?.spaceId) {
    syncFromRoute()
    void loadOps()
  }
})

onMounted(() => {
  syncFromRoute()
  void loadOps()
})

onBeforeUnmount(() => controller?.abort())
</script>

<style scoped>
.page-flow { max-width: 1240px; margin: 0 auto; display: flex; flex-direction: column; gap: 16px; }
.control-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; flex-wrap: wrap; }
.freshness-note { font-size: 12px; color: #94a3b8; font-weight: 400; }
.seg-switch { display: inline-flex; align-items: center; background: #edf2f7; padding: 2px; border-radius: 6px; border: 1px solid var(--odw-border, #e2e8f0); }
.seg-btn { border: none; background: transparent; padding: 4px 12px; font-size: 12.5px; border-radius: 4px; cursor: pointer; color: #606266; transition: all 0.15s; white-space: nowrap; }
.seg-btn.active { background: #fff; color: var(--odw-primary, #2c5282); font-weight: 600; box-shadow: 0 1px 2px rgba(15, 23, 42, 0.08); }
.kpi-grid-6 { display: grid; grid-template-columns: repeat(6, minmax(0, 1fr)); gap: 12px; }
.stat-card { padding: 13px 14px; background: #fff; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; }
.stat-card--link { cursor: pointer; transition: border-color 0.15s, background 0.15s; }
.stat-card--link:hover { border-color: #b3d8ff; background: #f8fbff; }
.stat-card--muted .stat-val { font-size: 16px; color: #94a3b8; font-weight: 500; }
.stat-val { font-size: 24px; font-weight: 700; color: #303133; line-height: 1.1; }
.stat-lbl { font-size: 12.5px; color: #606266; margin-top: 4px; }
.stat-sub { font-size: 11.5px; margin-top: 3px; }
.val-success { color: #52c41a; }
.val-danger { color: #f5222d; }
.val-primary { color: #1890ff; }
.val-warning { color: #fa8c16; }
.cumulative-strip { display: flex; align-items: center; gap: 16px; flex-wrap: wrap; padding: 8px 14px; background: #fff; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; font-size: 12.5px; color: #606266; }
.cum-link { border: none; background: transparent; cursor: pointer; color: inherit; font-size: inherit; padding: 2px 4px; border-radius: 4px; }
.cum-link:hover { background: #f1f5f9; }
.two-col { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.sec-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-bottom: 8px; flex-wrap: wrap; }
.sec-title { font-size: 13.5px; font-weight: 600; color: var(--odw-text-primary, #1a202c); display: inline-flex; align-items: center; gap: 8px; }
.surface-box { background: #fff; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; overflow: hidden; }
.surface-box--pad { padding: 14px 16px; }
.dist-box { display: flex; align-items: center; justify-content: center; gap: 28px; min-height: 166px; }
.legend-col { display: flex; flex-direction: column; gap: 4px; }
.legend-link { display: inline-flex; align-items: center; gap: 6px; padding: 3px 8px; border-radius: 4px; border: none; background: transparent; cursor: pointer; font-size: 13px; color: #1a202c; text-align: left; }
.legend-link:hover { background: #f1f5f9; }
.swatch { display: inline-block; width: 10px; height: 10px; border-radius: 2px; }
.sw-success { background: #52c41a; }
.sw-failed { background: #f5222d; }
.sw-running { background: #1890ff; }
.sw-killed { background: #cbd5e1; }
.trend-legend { font-size: 11.5px; display: flex; gap: 10px; color: #606266; }
.trend-box { min-height: 166px; display: flex; align-items: center; }
.trend-svg { width: 100%; height: 140px; }
.wf-link { color: var(--el-color-primary); text-decoration: none; font-weight: 500; }
.wf-link:hover { text-decoration: underline; }
.picker-list { display: flex; flex-direction: column; gap: 8px; }
.picker-item { display: flex; align-items: center; justify-content: space-between; padding: 10px 12px; border-radius: 6px; border: 1px solid var(--odw-border, #e2e8f0); background: #fff; cursor: pointer; font-size: 13px; }
.picker-item:hover { border-color: #b3d8ff; background: #f8fbff; }
.picker-count { color: #606266; font-size: 12px; }
@media (max-width: 1000px) { .kpi-grid-6 { grid-template-columns: repeat(3, minmax(0, 1fr)); } }
@media (max-width: 800px) { .kpi-grid-6, .two-col { grid-template-columns: 1fr; } }
</style>
