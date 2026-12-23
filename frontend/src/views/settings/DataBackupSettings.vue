<template>
  <div class="backup-page" v-loading="loading">
    <!-- 1. 顶部只读设置 + 编辑设置 -->
    <div class="plain-settings-line" data-testid="backup-settings-line">
      <span class="tnum">{{ settingsLine }}</span>
      <el-button size="small" data-testid="edit-settings-btn" @click="openSettingsDrawer">编辑设置</el-button>
    </div>

    <!-- 2. 用量行（80% 线）+ 失败重试 -->
    <div class="plain-usage-band" data-testid="backup-usage-band">
      <div class="usage-left">
        <div class="usage-numbers">
          <span class="text-muted">备份空间</span>
          <strong class="tnum" :class="{ 'is-danger': settings.overWarning }">{{ fmtGb(settings.usedBytes) }} / {{ fmtGb(settings.capBytes) }} GB</strong>
          <span class="usage-pct tnum" :class="{ 'is-danger': settings.overWarning }">{{ settings.usagePct }}%</span>
        </div>
        <div class="cap-track-wrap">
          <div class="cap-track"><div class="cap-fill" :class="{ 'is-danger': settings.overWarning }" :style="{ width: Math.min(100, settings.usagePct || 0) + '%' }" /></div>
          <div class="cap-threshold" /><div class="cap-threshold-label tnum">80%</div>
        </div>
      </div>
      <div v-if="settings.failedScopeCount > 0" class="usage-status is-danger" data-testid="failed-banner">
        <span>● {{ settings.failedScopeCount }} 个库最近一次备份失败</span>
        <el-button size="small" :loading="retrying" data-testid="retry-failed-btn" @click="retryLatestFailed">重试</el-button>
      </div>
      <span v-else-if="settings.configured" class="usage-status is-ok">● 全部备份库最近一次执行正常</span>
    </div>

    <!-- 3. 双 Tab -->
    <div class="plain-tabs" role="tablist">
      <button type="button" class="plain-tab" :class="{ 'is-active': activeTab === 'objects' }" data-testid="tab-objects" @click="activeTab = 'objects'">备份对象</button>
      <button type="button" class="plain-tab" :class="{ 'is-active': activeTab === 'runs' }" data-testid="tab-runs" @click="switchToRuns">运行记录</button>
    </div>

    <!-- Tab 1: 备份对象 -->
    <template v-if="activeTab === 'objects'">
      <div class="filter-bar">
        <div class="filter-left">
          <span class="text-muted">计算源</span>
          <el-select v-model="selectedClusterId" size="small" style="width: 220px" placeholder="选择计算源" data-testid="cluster-select" @change="loadScopes">
            <el-option v-for="c in clusters" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </div>
        <el-button type="primary" size="small" :disabled="!settings.configured || !selectedClusterId" data-testid="add-db-btn" @click="openDbDrawer(null)">+ 添加库</el-button>
      </div>

      <el-table :data="scopes" border style="width: 100%" empty-text="当前计算源尚未添加备份库，可点击右上角「添加库」配置" data-testid="scopes-table">
        <el-table-column prop="dbName" label="库" width="130"><template #default="{ row }"><span class="mono cell-primary">{{ row.dbName }}</span></template></el-table-column>
        <el-table-column label="可见空间" min-width="150"><template #default="{ row }">{{ row.visibleSpaces?.length ? row.visibleSpaces.join('、') : '无' }}</template></el-table-column>
        <el-table-column label="范围" min-width="140">
          <template #default="{ row }">
            <div class="tnum">{{ scopeLabel(row) }}</div>
            <div v-if="(row.mode === 'EXCLUDE' || row.mode === 'ONLY') && row.tables?.length" class="cell-sub mono">{{ row.tables.join(', ') }}</div>
          </template>
        </el-table-column>
        <el-table-column label="最近全量" width="115"><template #default="{ row }"><span class="tnum text-muted">{{ fmtTime(row.lastFullAt, true) }}</span></template></el-table-column>
        <el-table-column label="最近增量" width="115"><template #default="{ row }"><span class="tnum text-muted">{{ fmtTime(row.lastDeltaAt, true) }}</span></template></el-table-column>
        <el-table-column label="已用" width="88"><template #default="{ row }"><span class="tnum">{{ fmtSize(row.usedBytes) }}</span></template></el-table-column>
        <el-table-column label="最近结果" min-width="190">
          <template #default="{ row }">
            <el-tag v-if="row.lastRunStatus === 'SUCCESS'" type="success" size="small">成功</el-tag>
            <template v-else-if="row.lastRunStatus === 'FAILED' || row.lastRunStatus === 'NEEDS_ATTENTION'">
              <el-tag type="danger" size="small" style="margin-right: 6px">失败</el-tag>
              <span class="error-inline">{{ row.lastRunError || '执行失败' }}</span>
            </template>
            <el-tag v-else-if="row.lastRunStatus === 'RUNNING' || row.lastRunStatus === 'PENDING'" type="warning" size="small">执行中</el-tag>
            <span v-else class="text-muted">尚未执行</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="108">
          <template #default="{ row }">
            <el-button link type="primary" size="small" @click="openDbDrawer(row)">编辑</el-button>
            <el-button link type="danger" size="small" @click="openRemoveModal(row)">移出</el-button>
          </template>
        </el-table-column>
      </el-table>
    </template>

    <!-- Tab 2: 运行记录 -->
    <template v-else>
      <div class="filter-bar">
        <div class="filter-left">
          <el-select v-model="runFilter.status" size="small" style="width: 120px" data-testid="run-status-filter" @change="reloadRuns(1)">
            <el-option label="全部结果" value="ALL" /><el-option label="仅看失败" value="FAILED" />
          </el-select>
          <el-input v-model="runFilter.keyword" size="small" clearable style="width: 230px" placeholder="搜索库名或表名..." data-testid="run-keyword-input" @keyup.enter="reloadRuns(1)" @clear="reloadRuns(1)" />
        </div>
      </div>

      <el-table :data="runs" border style="width: 100%" v-loading="runsLoading" empty-text="暂无符合条件的运行记录" data-testid="runs-table">
        <el-table-column label="执行时间" width="155"><template #default="{ row }"><span class="tnum text-muted">{{ fmtTime(row.startedAt || row.finishedAt) }}</span></template></el-table-column>
        <el-table-column prop="dbName" label="库" width="125"><template #default="{ row }"><span class="mono cell-primary">{{ row.dbName }}</span></template></el-table-column>
        <el-table-column label="类型" width="80"><template #default="{ row }"><el-tag size="small" :type="row.runType === 'FULL' ? 'primary' : 'info'">{{ row.runType === 'FULL' ? '全量' : '增量' }}</el-tag></template></el-table-column>
        <el-table-column label="覆盖对象" min-width="220">
          <template #default="{ row }">
            <span v-if="row.emptyRun" class="text-muted">无变化（空运行）</span>
            <template v-else>
              <button type="button" class="scope-expand-btn tnum" @click="toggleRunExpand(row)">{{ expandedRuns[row.id] ? '▾' : '▸' }} {{ row.tableCount }} 张表 · {{ row.partitionCount }} 个分区</button>
              <div v-if="expandedRuns[row.id]" class="run-detail-box">
                <div v-if="expandedRuns[row.id].loading" class="text-muted">加载明细...</div>
                <div v-for="item in expandedRuns[row.id].items" :key="item.tableName" class="run-detail-row">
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
              <el-button v-if="row.canRetry" link type="primary" size="small" style="margin-left: 6px" @click="retrySingleRun(row.id)">重试</el-button>
            </template>
            <el-tag v-else type="warning" size="small">{{ row.status }}</el-tag>
          </template>
        </el-table-column>
      </el-table>
      <div class="pagination-row"><el-pagination v-model:current-page="runFilter.page" :page-size="runFilter.size" :total="runsTotal" layout="total, prev, pager, next" @current-change="reloadRuns" /></div>
    </template>

    <!-- Drawer 1: 编辑备份设置 -->
    <el-drawer v-model="settingsDrawer.visible" size="460px" :close-on-click-modal="false" data-testid="settings-drawer">
      <template #header><div><div class="drawer-title">编辑备份设置</div><div class="drawer-sub">全局 MinIO 存储、全量周期、保留期、备份窗口与平台总容量上限</div></div></template>
      <el-form label-position="top">
        <div class="section-title">备份存储（MinIO）</div>
        <el-form-item label="选择已接入 MinIO（来自管理中心 → MinIO）" required>
          <el-select v-model="settingsDrawer.form.minioConfigId" :disabled="settings.storageLocked" style="width: 100%" placeholder="选择 MinIO 环境" data-testid="settings-minio-select">
            <el-option v-for="m in minioConfigs" :key="m.id" :label="`${m.configName}（${m.endpoint}）`" :value="m.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="bucket 名" required :error="settingsDrawer.bucketError">
          <el-input v-model="settingsDrawer.form.bucket" :disabled="settings.storageLocked" class="mono" placeholder="例如：odw-backup" data-testid="settings-bucket-input" @input="settingsDrawer.bucketError = ''" />
          <div v-if="settings.storageLocked" class="field-help" data-testid="storage-locked-hint">已创建备份仓库，存储环境与 bucket 已锁定不可修改</div>
          <div v-else class="field-help">请先在 MinIO 中手动创建该 bucket 并授权；保存时 ODW 会校验是否存在且可写</div>
        </el-form-item>
        <el-alert type="info" :closable="false" title="备份仓库由系统自动创建" style="margin-bottom: 16px" />

        <div class="section-title">全局备份计划与总容量上限</div>
        <el-form-item label="全量周期">
          <div class="inline-pair">
            <el-select v-model="settingsDrawer.form.fullWeekday" style="flex: 1"><el-option v-for="w in WEEKDAYS" :key="w.value" :label="w.label" :value="w.value" /></el-select>
            <el-select v-model="settingsDrawer.form.fullTime" style="width: 115px" class="mono"><el-option v-for="h in HOURS" :key="h" :label="h" :value="h" /></el-select>
          </div>
          <div class="field-help">全量之间每晚自动增量备份当日变化分区</div>
        </el-form-item>
        <el-form-item label="保留期">
          <el-select v-model="settingsDrawer.form.retentionWeeks" style="width: 100%"><el-option v-for="w in [1, 2, 3, 4]" :key="w" :label="`${w} 周`" :value="w" /></el-select>
          <div class="field-help">保留期内任意一天都可恢复</div>
        </el-form-item>
        <el-form-item label="备份窗口">
          <div class="inline-pair">
            <el-select v-model="settingsDrawer.form.windowStart" style="flex: 1" class="mono"><el-option v-for="h in HOURS" :key="h" :label="h" :value="h" /></el-select>
            <span class="text-muted">至</span>
            <el-select v-model="settingsDrawer.form.windowEnd" style="flex: 1" class="mono"><el-option v-for="h in HOURS" :key="h" :label="h" :value="h" /></el-select>
          </div>
        </el-form-item>
        <el-form-item label="平台总容量上限" required>
          <div class="inline-pair">
            <el-input-number v-model="settingsDrawer.form.capGb" :min="1" :step="100" controls-position="right" style="flex: 1" />
            <span class="text-muted">GB</span>
          </div>
          <div class="field-help tnum">已用达 80% 预警；达到上限后禁止新增备份库或扩大范围，已有备份继续运行</div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="settingsDrawer.visible = false">取消</el-button>
        <el-button type="primary" :loading="settingsDrawer.saving" data-testid="save-settings-btn" @click="saveSettings">保存</el-button>
      </template>
    </el-drawer>

    <!-- Drawer 2: 添加库 / 编辑库备份范围 -->
    <el-drawer v-model="dbDrawer.visible" size="460px" :close-on-click-modal="false" data-testid="db-drawer">
      <template #header><div><div class="drawer-title">{{ dbDrawer.isEdit ? `编辑备份范围 · ${dbDrawer.dbName}` : '添加备份库' }}</div><div class="drawer-sub">计算源：{{ selectedClusterName }}</div></div></template>
      <div v-loading="dbDrawer.loading">
        <el-form label-position="top">
          <el-form-item v-if="!dbDrawer.isEdit" label="选择数据库" required>
            <el-select v-model="dbDrawer.dbName" style="width: 100%" class="mono" placeholder="选择数据库" @change="onDbChange">
              <el-option v-for="db in unaddedDbs" :key="db" :label="db" :value="db" />
            </el-select>
          </el-form-item>
          <el-form-item v-else label="数据库"><el-input :model-value="dbDrawer.dbName" class="mono" disabled /></el-form-item>

          <el-form-item label="备份范围" required>
            <el-select v-model="dbDrawer.mode" style="width: 100%" data-testid="db-mode-select" @change="onDbModeChange">
              <el-option label="整库（含以后新建的表）" value="ALL" />
              <el-option label="整库但排除部分表" value="EXCLUDE" />
              <el-option label="只备份指定表" value="ONLY" />
            </el-select>
            <div class="field-help">{{ modeHelp }}</div>
          </el-form-item>

          <el-form-item v-if="dbDrawer.mode !== 'ALL'" :label="`${dbDrawer.mode === 'EXCLUDE' ? '选择要排除的表' : '选择要备份的表'}（${dbDrawer.tables.length} / ${dbDrawer.availableTables.length}）`">
            <div class="table-check-list">
              <label v-for="t in dbDrawer.availableTables" :key="t" class="table-check-item">
                <span class="table-check-left"><input type="checkbox" :checked="dbDrawer.tables.includes(t)" @change="toggleDbTable(t)" /><span class="mono">{{ t }}</span></span>
              </label>
              <div v-if="!dbDrawer.availableTables.length" class="table-check-empty">当前库暂无可选数据表</div>
            </div>
            <div v-if="dbDrawerNeedTables" class="field-error">请至少勾选 1 张要备份的表</div>
          </el-form-item>

          <el-alert :type="dbCapBlocked ? 'error' : 'info'" :closable="false" data-testid="db-usage-alert">
            <template #default>
              <div class="tnum">
                <template v-if="dbCapBlocked">
                  <strong>当前已用 {{ fmtGb(settings.usedBytes) }} / {{ fmtGb(settings.capBytes) }} GB（{{ settings.usagePct }}%），已达平台总上限：</strong>暂不允许新增库或扩大备份范围，请缩小范围、移出库或调高上限。
                </template>
                <template v-else>
                  当前平台已用 <strong>{{ fmtGb(settings.usedBytes) }} / {{ fmtGb(settings.capBytes) }} GB（{{ settings.usagePct }}%）</strong><span v-if="dbDrawer.usedBytes > 0">；本库当前已用 <strong>{{ fmtSize(dbDrawer.usedBytes) }}</strong></span>。
                </template>
              </div>
            </template>
          </el-alert>
        </el-form>
      </div>
      <template #footer>
        <el-button @click="dbDrawer.visible = false">取消</el-button>
        <el-button type="primary" :loading="dbDrawer.saving" :disabled="!dbDrawer.dbName || dbCapBlocked || dbDrawerNeedTables" data-testid="save-db-btn" @click="saveDbDrawer">保存</el-button>
      </template>
    </el-drawer>

    <!-- Modal: 移出备份范围 -->
    <el-dialog v-model="removeModal.visible" title="移出备份范围" width="460px" data-testid="remove-db-dialog">
      <el-alert type="warning" :closable="false">
        <template #default>确认将数据库 <code class="mono">{{ removeModal.scope?.dbName }}</code> 移出备份范围？移出后不再自动备份该库，<strong>已有备份将保留至保留期（{{ settings.retentionWeeks || 2 }} 周）到期后自动清理</strong>，期间仍可正常恢复。</template>
      </el-alert>
      <template #footer>
        <el-button @click="removeModal.visible = false">取消</el-button>
        <el-button type="danger" :loading="removeModal.submitting" data-testid="confirm-remove-btn" @click="confirmRemoveScope">确认移出</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { dataBackupApi } from '@/api/dataBackup'
import { computeSourceApi } from '@/api/doris'
import { settingsApi } from '@/api/settings'

const GB = 1024 * 1024 * 1024
const WEEKDAYS = ['每周一', '每周二', '每周三', '每周四', '每周五', '每周六', '每周日'].map((label, i) => ({ value: i + 1, label }))
const HOURS = Array.from({ length: 24 }, (_, h) => `${String(h).padStart(2, '0')}:00`)

const loading = ref(false)
const retrying = ref(false)
const activeTab = ref('objects')
const settings = ref({
  configured: false, storageLocked: false, minioConfigId: null, minioConfigName: '', bucket: '',
  fullWeekday: 7, fullTime: '01:00', windowStart: '01:00', windowEnd: '06:00', retentionWeeks: 2,
  capBytes: 0, usedBytes: 0, usagePct: 0, overWarning: false, overCap: false, failedScopeCount: 0, failedRunIds: []
})
const clusters = ref([])
const selectedClusterId = ref(null)
const scopes = ref([])
const minioConfigs = ref([])
const runs = ref([])
const runsTotal = ref(0)
const runsLoading = ref(false)
const runFilter = reactive({ status: 'ALL', keyword: '', page: 1, size: 10 })
const expandedRuns = reactive({})

const settingsDrawer = reactive({
  visible: false, saving: false, bucketError: '',
  form: { minioConfigId: null, bucket: '', fullWeekday: 7, fullTime: '01:00', retentionWeeks: 2, windowStart: '01:00', windowEnd: '06:00', capGb: 2000 }
})
const dbDrawer = reactive({
  visible: false, isEdit: false, loading: false, saving: false, dbName: '', mode: 'ALL', tables: [],
  origMode: 'ALL', origTables: [], usedBytes: 0, availableDbs: [], availableTables: []
})
const removeModal = reactive({ visible: false, submitting: false, scope: null })

const selectedClusterName = computed(() => clusters.value.find(c => c.id === selectedClusterId.value)?.name || '')
const unaddedDbs = computed(() => dbDrawer.availableDbs.filter(db => !scopes.value.some(s => s.dbName === db)))
const dbDrawerNeedTables = computed(() => dbDrawer.mode === 'ONLY' && dbDrawer.tables.length === 0)
const modeHelp = computed(() => dbDrawer.mode === 'ALL'
  ? `当前共 ${dbDrawer.availableTables.length} 张表，后续在该库新建的表将首次整表自动纳入备份`
  : dbDrawer.mode === 'EXCLUDE' ? '勾选要排除的表；未勾选的表及后续新建表均纳入自动备份' : '仅勾选的表纳入自动备份，新建表不会自动纳入')

function isWideningDraft() {
  if (!dbDrawer.isEdit) return true
  const oldSet = new Set(dbDrawer.origTables), newSet = new Set(dbDrawer.tables)
  if (dbDrawer.origMode === 'ALL') return false
  if (dbDrawer.mode === 'ALL') return true
  if (dbDrawer.origMode === 'ONLY' && dbDrawer.mode === 'EXCLUDE') return true
  if (dbDrawer.origMode === 'ONLY' && dbDrawer.mode === 'ONLY') return [...newSet].some(t => !oldSet.has(t))
  if (dbDrawer.origMode === 'EXCLUDE' && dbDrawer.mode === 'EXCLUDE') return [...oldSet].some(t => !newSet.has(t))
  return [...newSet].some(t => oldSet.has(t))
}
const dbCapBlocked = computed(() => Boolean(settings.value.overCap) && isWideningDraft())

const settingsLine = computed(() => {
  const s = settings.value
  if (!s.configured) return '尚未配置全局备份设置，请先点击右侧「编辑设置」配置 MinIO 存储、全量周期与容量上限'
  const day = WEEKDAYS.find(w => w.value === s.fullWeekday)?.label || '每周日'
  return `MinIO ${s.minioConfigName || '-'} / ${s.bucket} · ${day} ${s.fullTime} 全量 · 保留 ${s.retentionWeeks} 周 · 窗口 ${s.windowStart}–${s.windowEnd} · 上限 ${fmtGb(s.capBytes)} GB`
})

const fmtGb = b => { const v = (Number(b) || 0) / GB; return v === 0 ? '0' : (Number.isInteger(v) ? v : Math.round(v * 10) / 10).toLocaleString() }
const fmtSize = b => { const n = Number(b) || 0; return n <= 0 ? '—' : n >= GB ? `${fmtGb(n)} GB` : n >= 1048576 ? `${Math.round(n / 104857.6) / 10} MB` : `${Math.max(1, Math.round(n / 1024))} KB` }
const fmtTime = (ts, short = false) => { if (!ts) return '—'; const s = String(ts).replace('T', ' '); return s.length >= 16 ? s.slice(short ? 5 : 0, 16) : s }
const scopeLabel = r => r.mode === 'ALL' ? '整库' : `${r.mode === 'EXCLUDE' ? '排除' : '指定'} ${(r.tables || []).length} 张表`
const itemPartitions = item => {
  if (item.itemKind === 'WHOLE') return '整表'
  if (item.itemKind === 'ABSENT') return '已移出/删除'
  const inc = (item.partitions || []).filter(p => p.included).map(p => p.name)
  return inc.length <= 3 ? inc.join(', ') : `${inc.slice(0, 2).join(', ')} 等 ${inc.length} 个变化分区`
}

async function loadInitial() {
  loading.value = true
  try {
    const [s, opts] = await Promise.all([dataBackupApi.getSettings(), computeSourceApi.options().catch(() => [])])
    if (s) settings.value = s
    clusters.value = Array.isArray(opts) ? opts : []
    if (!selectedClusterId.value && clusters.value.length) selectedClusterId.value = clusters.value[0].id
    if (selectedClusterId.value) await loadScopes()
  } finally { loading.value = false }
}

async function loadScopes() {
  scopes.value = selectedClusterId.value ? (await dataBackupApi.listScopes({ clusterId: selectedClusterId.value }) || []) : []
}

async function reloadRuns(page = runFilter.page) {
  runFilter.page = page; runsLoading.value = true
  try {
    const res = await dataBackupApi.listRuns({
      status: runFilter.status === 'ALL' ? undefined : runFilter.status,
      keyword: runFilter.keyword?.trim() || undefined, page: runFilter.page, size: runFilter.size
    })
    runs.value = res?.records || []; runsTotal.value = res?.total || 0
  } finally { runsLoading.value = false }
}

function switchToRuns() { activeTab.value = 'runs'; void reloadRuns(1) }

async function toggleRunExpand(row) {
  if (expandedRuns[row.id]) { delete expandedRuns[row.id]; return }
  expandedRuns[row.id] = { loading: true, items: [] }
  try { expandedRuns[row.id] = { loading: false, items: (await dataBackupApi.getRunDetail(row.id))?.items || [] } }
  catch { expandedRuns[row.id] = { loading: false, items: [] } }
}

async function retryLatestFailed() {
  const ids = settings.value.failedRunIds || []
  if (!ids.length) return
  retrying.value = true
  try {
    for (const id of ids) await dataBackupApi.retryRun(id)
    ElMessage.success('已重新提交失败的备份任务')
    await loadInitial()
    if (activeTab.value === 'runs') await reloadRuns(1)
  } finally { retrying.value = false }
}

async function retrySingleRun(id) {
  await dataBackupApi.retryRun(id); ElMessage.success('已提交重试')
  await Promise.all([loadInitial(), reloadRuns(runFilter.page)])
}

async function openSettingsDrawer() {
  settingsDrawer.bucketError = ''
  const s = settings.value
  Object.assign(settingsDrawer.form, {
    minioConfigId: s.minioConfigId || null, bucket: s.bucket || '', fullWeekday: s.fullWeekday || 7,
    fullTime: s.fullTime || '01:00', retentionWeeks: s.retentionWeeks || 2,
    windowStart: s.windowStart || '01:00', windowEnd: s.windowEnd || '06:00',
    capGb: s.capBytes > 0 ? Math.max(1, Math.round(s.capBytes / GB)) : 2000
  })
  settingsDrawer.visible = true
  minioConfigs.value = await settingsApi.listMinioConfigs({ status: 'active' }).catch(() => [])
  if (!settingsDrawer.form.minioConfigId && minioConfigs.value.length) settingsDrawer.form.minioConfigId = minioConfigs.value[0].id
}

async function saveSettings() {
  settingsDrawer.saving = true; settingsDrawer.bucketError = ''
  try {
    const f = settingsDrawer.form
    settings.value = await dataBackupApi.updateSettings({
      minioConfigId: f.minioConfigId, bucket: f.bucket?.trim(), fullWeekday: f.fullWeekday, fullTime: f.fullTime,
      windowStart: f.windowStart, windowEnd: f.windowEnd, retentionWeeks: f.retentionWeeks,
      capBytes: Math.round((Number(f.capGb) || 0) * GB)
    }) || settings.value
    settingsDrawer.visible = false; ElMessage.success('全局备份设置已保存')
  } catch (err) {
    if (err?.message && (err.message.includes('bucket') || err.message.includes('MinIO'))) settingsDrawer.bucketError = err.message
  } finally { settingsDrawer.saving = false }
}

async function loadDbTables() {
  dbDrawer.availableTables = []
  const dbName = dbDrawer.dbName
  if (!selectedClusterId.value || !dbName) return
  const meta = await computeSourceApi.metadataScope(selectedClusterId.value, dbName).catch(() => ({ tables: [] }))
  if (dbDrawer.dbName !== dbName) return
  dbDrawer.availableTables = (meta?.tables || []).map(t => typeof t === 'string' ? t : t.tableName).filter(Boolean)
}

async function onDbChange() {
  dbDrawer.tables = []
  await loadDbTables()
  if (dbDrawer.mode === 'ONLY' && dbDrawer.availableTables.length) dbDrawer.tables = [dbDrawer.availableTables[0]]
}

async function openDbDrawer(scope) {
  dbDrawer.isEdit = !!scope; dbDrawer.visible = true; dbDrawer.loading = true; dbDrawer.availableTables = []
  try {
    if (scope) {
      Object.assign(dbDrawer, {
        dbName: scope.dbName, mode: scope.mode, tables: [...(scope.tables || [])],
        origMode: scope.mode, origTables: [...(scope.tables || [])], usedBytes: scope.usedBytes || 0
      })
    } else {
      const meta = await computeSourceApi.metadataScope(selectedClusterId.value).catch(() => ({ databases: [] }))
      dbDrawer.availableDbs = Array.isArray(meta?.databases) ? meta.databases : []
      Object.assign(dbDrawer, { dbName: unaddedDbs.value[0] || '', mode: 'ALL', tables: [], origMode: 'ALL', origTables: [], usedBytes: 0 })
    }
    await loadDbTables()
  } finally { dbDrawer.loading = false }
}

function onDbModeChange() {
  if (dbDrawer.mode === 'ALL') dbDrawer.tables = []
  else if (dbDrawer.mode === 'ONLY' && !dbDrawer.tables.length && dbDrawer.availableTables.length) dbDrawer.tables = [dbDrawer.availableTables[0]]
}

function toggleDbTable(t) {
  dbDrawer.tables = dbDrawer.tables.includes(t) ? dbDrawer.tables.filter(x => x !== t) : [...dbDrawer.tables, t]
}

async function saveDbDrawer() {
  dbDrawer.saving = true
  try {
    await dataBackupApi.saveScope({ clusterId: selectedClusterId.value, dbName: dbDrawer.dbName, mode: dbDrawer.mode, tables: dbDrawer.tables })
    ElMessage.success(dbDrawer.isEdit ? `已更新 ${dbDrawer.dbName} 的备份范围` : `已将 ${dbDrawer.dbName} 加入自动备份范围`)
    dbDrawer.visible = false
    await Promise.all([loadScopes(), dataBackupApi.getSettings().then(s => { if (s) settings.value = s })])
  } finally { dbDrawer.saving = false }
}

function openRemoveModal(scope) { removeModal.scope = scope; removeModal.visible = true }

async function confirmRemoveScope() {
  if (!removeModal.scope) return
  removeModal.submitting = true
  try {
    await dataBackupApi.removeScope(removeModal.scope.id)
    ElMessage.success(`已将 ${removeModal.scope.dbName} 移出备份范围`)
    removeModal.visible = false
    await Promise.all([loadScopes(), dataBackupApi.getSettings().then(s => { if (s) settings.value = s })])
  } finally { removeModal.submitting = false }
}

onMounted(loadInitial)
</script>

<style scoped>
.backup-page { max-width: 1160px; }
.plain-settings-line, .plain-usage-band { display: flex; align-items: center; justify-content: space-between; gap: 16px; border-bottom: 1px solid var(--el-border-color-lighter); font-size: 13px; }
.plain-settings-line { padding-bottom: 12px; }
.plain-usage-band { padding: 14px 0; }
.usage-left, .usage-status, .filter-left, .inline-pair { display: flex; align-items: center; gap: 10px; }
.usage-left { flex: 1; gap: 16px; min-width: 0; }
.usage-numbers { white-space: nowrap; display: flex; gap: 6px; }
.usage-pct { font-weight: 600; }
.is-danger, .error-inline { color: #cf1322; }
.error-inline { font-size: 12px; }
.cap-track-wrap { position: relative; flex: 1; max-width: 320px; padding-bottom: 14px; }
.cap-track { height: 8px; background: var(--el-fill-color-light); border-radius: 4px; overflow: hidden; }
.cap-fill { height: 100%; background: var(--el-color-primary); transition: width 0.2s; }
.cap-fill.is-danger { background: var(--el-color-danger); }
.cap-threshold { position: absolute; left: 80%; top: -2px; width: 2px; height: 12px; background: #e6a23c; }
.cap-threshold-label { position: absolute; left: 80%; top: 12px; transform: translateX(-50%); font-size: 11px; color: #b88230; }
.usage-status { white-space: nowrap; }
.usage-status.is-ok { color: var(--el-color-success); }
.plain-tabs { display: flex; gap: 20px; border-bottom: 1px solid var(--el-border-color-lighter); margin: 8px 0 14px; }
.plain-tab { background: none; border: none; border-bottom: 2px solid transparent; padding: 8px 2px; cursor: pointer; font-size: 14px; color: var(--el-text-color-regular); }
.plain-tab.is-active { color: var(--el-color-primary); border-bottom-color: var(--el-color-primary); font-weight: 600; }
.filter-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.tnum { font-variant-numeric: tabular-nums; }
.cell-primary { font-weight: 500; }
.cell-sub, .field-help, .field-error { font-size: 12px; line-height: 1.4; margin-top: 3px; }
.cell-sub, .text-muted, .field-help { color: var(--el-text-color-secondary); }
.field-error { color: var(--el-color-danger); }
.scope-expand-btn { background: none; border: none; color: var(--el-color-primary); cursor: pointer; padding: 0; font-size: 13px; }
.run-detail-box { margin-top: 8px; padding-top: 6px; border-top: 1px dashed var(--el-border-color-lighter); display: flex; flex-direction: column; gap: 4px; }
.run-detail-row { display: grid; grid-template-columns: 1.4fr 1.2fr 70px 56px; gap: 8px; font-size: 12px; align-items: center; }
.pagination-row { display: flex; justify-content: flex-end; margin-top: 12px; }
.drawer-title { font-size: 16px; font-weight: 600; }
.drawer-sub { font-size: 12px; color: var(--el-text-color-secondary); margin-top: 2px; }
.section-title { font-size: 13px; font-weight: 600; margin: 4px 0 12px; }
.table-check-list { width: 100%; max-height: 220px; overflow-y: auto; border: 1px solid var(--el-border-color); border-radius: 4px; padding: 4px 0; }
.table-check-item { display: flex; align-items: center; padding: 6px 12px; cursor: pointer; font-size: 13px; }
.table-check-item:hover { background: var(--el-fill-color-light); }
.table-check-left { display: inline-flex; align-items: center; gap: 8px; }
.table-check-empty { padding: 14px; text-align: center; font-size: 12px; color: var(--el-text-color-secondary); }
</style>
