<template>
  <div class="backup-page" v-loading="loading">
    <!-- 1. 顶部只读全局设置行 + 编辑设置 -->
    <div class="plain-settings-line" data-testid="backup-settings-line">
      <span class="settings-summary tnum">{{ settingsLine }}</span>
      <el-button size="small" data-testid="edit-settings-btn" @click="openSettingsDrawer">编辑设置</el-button>
    </div>

    <!-- 2. 用量行（含 80% 预警线）+ 失败提示与重试 -->
    <div class="plain-usage-band" data-testid="backup-usage-band">
      <div class="usage-left">
        <div class="usage-numbers">
          <span class="usage-label">备份空间</span>
          <strong class="tnum" :class="{ 'is-danger': settings.overWarning }">
            {{ formatGb(settings.usedBytes) }} / {{ formatGb(settings.capBytes) }} GB
          </strong>
          <span class="usage-pct tnum" :class="{ 'is-danger': settings.overWarning }">{{ settings.usagePct }}%</span>
        </div>
        <div class="cap-track-wrap">
          <div class="cap-track">
            <div
              class="cap-fill"
              :class="{ 'is-danger': settings.overWarning }"
              :style="{ width: Math.min(100, settings.usagePct || 0) + '%' }"
            />
          </div>
          <div class="cap-threshold" />
          <div class="cap-threshold-label tnum">80%</div>
        </div>
      </div>
      <div v-if="settings.failedScopeCount > 0" class="usage-status is-danger" data-testid="failed-banner">
        <span>● {{ settings.failedScopeCount }} 个库最近一次备份失败</span>
        <el-button size="small" :loading="retrying" data-testid="retry-failed-btn" @click="retryLatestFailed">重试</el-button>
      </div>
      <span v-else-if="settings.configured" class="usage-status is-ok">● 全部备份库最近一次执行正常</span>
    </div>

    <!-- 3. 朴素双 Tab：备份对象 / 运行记录 -->
    <div class="plain-tabs" role="tablist">
      <button
        type="button"
        class="plain-tab"
        :class="{ 'is-active': activeTab === 'objects' }"
        data-testid="tab-objects"
        @click="activeTab = 'objects'"
      >备份对象</button>
      <button
        type="button"
        class="plain-tab"
        :class="{ 'is-active': activeTab === 'runs' }"
        data-testid="tab-runs"
        @click="switchToRuns"
      >运行记录</button>
    </div>

    <!-- Tab 1: 备份对象 -->
    <template v-if="activeTab === 'objects'">
      <div class="filter-bar">
        <div class="filter-left">
          <span class="picker-label">计算源</span>
          <el-select
            v-model="selectedClusterId"
            size="small"
            style="width: 220px"
            placeholder="选择计算源"
            data-testid="cluster-select"
            @change="loadScopes"
          >
            <el-option v-for="c in clusters" :key="c.id" :label="c.name" :value="c.id" />
          </el-select>
        </div>
        <el-button
          type="primary"
          size="small"
          :disabled="!settings.configured || !selectedClusterId"
          data-testid="add-db-btn"
          @click="openDbDrawer(null)"
        >+ 添加库</el-button>
      </div>

      <el-table :data="scopes" border style="width: 100%" empty-text="当前计算源尚未添加备份库，可点击右上角「添加库」配置" data-testid="scopes-table">
        <el-table-column prop="dbName" label="库" width="130">
          <template #default="{ row }"><span class="mono cell-primary">{{ row.dbName }}</span></template>
        </el-table-column>
        <el-table-column label="可见空间" min-width="160">
          <template #default="{ row }">
            <span v-if="row.visibleSpaces?.length">{{ row.visibleSpaces.join('、') }}</span>
            <span v-else class="text-muted">无</span>
          </template>
        </el-table-column>
        <el-table-column label="范围" min-width="140">
          <template #default="{ row }">
            <div class="tnum">{{ formatScopeLabel(row) }}</div>
            <div v-if="(row.mode === 'EXCLUDE' || row.mode === 'ONLY') && row.tables?.length" class="cell-sub mono">
              {{ row.tables.join(', ') }}
            </div>
          </template>
        </el-table-column>
        <el-table-column label="最近全量" width="120">
          <template #default="{ row }"><span class="tnum text-muted">{{ formatShortTime(row.lastFullAt) }}</span></template>
        </el-table-column>
        <el-table-column label="最近增量" width="120">
          <template #default="{ row }"><span class="tnum text-muted">{{ formatShortTime(row.lastDeltaAt) }}</span></template>
        </el-table-column>
        <el-table-column label="已用" width="90">
          <template #default="{ row }"><span class="tnum">{{ formatSizeCell(row.usedBytes) }}</span></template>
        </el-table-column>
        <el-table-column label="最近结果" min-width="200">
          <template #default="{ row }">
            <template v-if="row.lastRunStatus === 'SUCCESS'">
              <el-tag type="success" size="small">成功</el-tag>
            </template>
            <template v-else-if="row.lastRunStatus === 'FAILED' || row.lastRunStatus === 'NEEDS_ATTENTION'">
              <el-tag type="danger" size="small" style="margin-right: 6px">失败</el-tag>
              <span class="error-inline">{{ row.lastRunError || '执行失败' }}</span>
            </template>
            <template v-else-if="row.lastRunStatus === 'RUNNING' || row.lastRunStatus === 'PENDING'">
              <el-tag type="warning" size="small">执行中</el-tag>
            </template>
            <span v-else class="text-muted">尚未执行</span>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="110">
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
            <el-option label="全部结果" value="ALL" />
            <el-option label="仅看失败" value="FAILED" />
          </el-select>
          <el-input
            v-model="runFilter.keyword"
            size="small"
            clearable
            style="width: 230px"
            placeholder="搜索库名或表名..."
            data-testid="run-keyword-input"
            @keyup.enter="reloadRuns(1)"
            @clear="reloadRuns(1)"
          />
        </div>
      </div>

      <el-table :data="runs" border style="width: 100%" v-loading="runsLoading" empty-text="暂无符合条件的运行记录" data-testid="runs-table">
        <el-table-column label="执行时间" width="160">
          <template #default="{ row }"><span class="tnum text-muted">{{ formatDateTime(row.startedAt || row.finishedAt) }}</span></template>
        </el-table-column>
        <el-table-column prop="dbName" label="库" width="130">
          <template #default="{ row }"><span class="mono cell-primary">{{ row.dbName }}</span></template>
        </el-table-column>
        <el-table-column label="类型" width="84">
          <template #default="{ row }">
            <el-tag size="small" :type="row.runType === 'FULL' ? 'primary' : 'info'">
              {{ row.runType === 'FULL' ? '全量' : '增量' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="覆盖对象" min-width="220">
          <template #default="{ row }">
            <span v-if="row.emptyRun" class="text-muted">无变化（空运行）</span>
            <template v-else>
              <button type="button" class="scope-expand-btn tnum" @click="toggleRunExpand(row)">
                <span>{{ expandedRuns[row.id] ? '▾' : '▸' }} {{ row.tableCount }} 张表 · {{ row.partitionCount }} 个分区</span>
              </button>
              <div v-if="expandedRuns[row.id]" class="run-detail-box">
                <div v-if="expandedRuns[row.id].loading" class="text-muted">加载明细...</div>
                <div v-else-if="!expandedRuns[row.id].items?.length" class="text-muted">无表级明细</div>
                <div v-for="item in expandedRuns[row.id].items" :key="item.tableName" class="run-detail-row">
                  <span class="mono">{{ row.dbName }}.{{ item.tableName }}</span>
                  <span class="text-muted">{{ formatItemPartitions(item) }}</span>
                  <span class="tnum">{{ formatSizeCell(item.includedBytes) }}</span>
                  <el-tag size="small" :type="item.status === 'SUCCESS' ? 'success' : 'danger'">
                    {{ item.status === 'SUCCESS' ? '成功' : '失败' }}
                  </el-tag>
                </div>
              </div>
            </template>
          </template>
        </el-table-column>
        <el-table-column label="大小" width="96">
          <template #default="{ row }"><span class="tnum">{{ row.emptyRun ? '—' : formatSizeCell(row.actualBytes) }}</span></template>
        </el-table-column>
        <el-table-column label="结果" min-width="220">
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

      <div class="pagination-row">
        <el-pagination
          v-model:current-page="runFilter.page"
          :page-size="runFilter.size"
          :total="runsTotal"
          layout="total, prev, pager, next"
          @current-change="reloadRuns"
        />
      </div>
    </template>

    <!-- Drawer 1: 编辑备份设置 -->
    <el-drawer v-model="settingsDrawer.visible" size="480px" :close-on-click-modal="false" data-testid="settings-drawer">
      <template #header>
        <div>
          <div class="drawer-title">编辑备份设置</div>
          <div class="drawer-sub">全局 MinIO 存储、全量周期、保留期、备份窗口与平台总容量上限</div>
        </div>
      </template>
      <div class="drawer-body">
        <div class="section-title">备份存储（MinIO）</div>
        <el-form label-position="top">
          <el-form-item label="选择已接入 MinIO（来自管理中心 → MinIO）" required>
            <el-select v-model="settingsDrawer.form.minioConfigId" style="width: 100%" placeholder="选择 MinIO 环境">
              <el-option
                v-for="m in minioConfigs"
                :key="m.id"
                :label="`${m.configName}（${m.endpoint}）`"
                :value="m.id"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="bucket 名" required :error="settingsDrawer.bucketError">
            <el-input v-model="settingsDrawer.form.bucket" class="mono" placeholder="例如：odw-backup" @input="settingsDrawer.bucketError = ''" />
            <div class="field-help">请先在 MinIO 中手动创建该 bucket 并授权；保存时 ODW 会校验是否存在且可写</div>
          </el-form-item>
          <el-alert type="info" :closable="false" title="备份仓库由系统自动创建" style="margin-bottom: 18px" />

          <div class="section-title">全局备份计划与总容量上限</div>
          <el-form-item label="全量周期">
            <div class="inline-pair">
              <el-select v-model="settingsDrawer.form.fullWeekday" style="flex: 1">
                <el-option v-for="w in WEEKDAYS" :key="w.value" :label="w.label" :value="w.value" />
              </el-select>
              <el-select v-model="settingsDrawer.form.fullTime" style="width: 120px" class="mono">
                <el-option v-for="h in HOURS" :key="h" :label="h" :value="h" />
              </el-select>
            </div>
            <div class="field-help">全量之间每晚自动增量备份当日变化分区</div>
          </el-form-item>
          <el-form-item label="保留期">
            <el-select v-model="settingsDrawer.form.retentionWeeks" style="width: 100%" @change="refreshSettingsEstimate">
              <el-option v-for="w in [1, 2, 3, 4]" :key="w" :label="`${w} 周`" :value="w" />
            </el-select>
            <div class="field-help">保留期内任意一天都可恢复</div>
          </el-form-item>
          <el-form-item label="备份窗口">
            <div class="inline-pair">
              <el-select v-model="settingsDrawer.form.windowStart" style="flex: 1" class="mono">
                <el-option v-for="h in HOURS" :key="h" :label="h" :value="h" />
              </el-select>
              <span class="text-muted">至</span>
              <el-select v-model="settingsDrawer.form.windowEnd" style="flex: 1" class="mono">
                <el-option v-for="h in HOURS" :key="h" :label="h" :value="h" />
              </el-select>
            </div>
          </el-form-item>
          <el-form-item label="平台总容量上限" required>
            <div class="inline-pair">
              <el-input-number
                v-model="settingsDrawer.form.capGb"
                :min="1"
                :step="100"
                controls-position="right"
                style="flex: 1"
                @change="refreshSettingsEstimate"
              />
              <span class="text-muted">GB</span>
            </div>
            <div v-if="settingsOverCap" class="field-error tnum" data-testid="settings-overcap-error">
              按当前备份范围与 {{ settingsDrawer.form.retentionWeeks }} 周保留期估算，预计总占用
              {{ formatGb(settingsDrawer.estimatedTotalBytes) }} GB，超出所设上限 {{ settingsDrawer.form.capGb }} GB，无法保存
            </div>
            <div v-else class="field-help tnum">
              当前纳入备份的库预计总占用 {{ formatGb(settingsDrawer.estimatedTotalBytes) }} / {{ settingsDrawer.form.capGb }} GB
            </div>
          </el-form-item>
        </el-form>
      </div>
      <template #footer>
        <el-button @click="settingsDrawer.visible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="settingsDrawer.saving"
          :disabled="settingsOverCap"
          data-testid="save-settings-btn"
          @click="saveSettings"
        >保存</el-button>
      </template>
    </el-drawer>

    <!-- Drawer 2: 添加库 / 编辑库备份范围 -->
    <el-drawer v-model="dbDrawer.visible" size="480px" :close-on-click-modal="false" data-testid="db-drawer">
      <template #header>
        <div>
          <div class="drawer-title">{{ dbDrawer.isEdit ? `编辑备份范围 · ${dbDrawer.dbName}` : '添加备份库' }}</div>
          <div class="drawer-sub">计算源：{{ selectedClusterName }}</div>
        </div>
      </template>
      <div class="drawer-body" v-loading="dbDrawer.loading">
        <el-form label-position="top">
          <el-form-item v-if="!dbDrawer.isEdit" label="选择数据库" required>
            <el-select v-model="dbDrawer.dbName" style="width: 100%" class="mono" placeholder="选择数据库" @change="onDbSelectChange">
              <el-option v-for="db in unaddedDbs" :key="db" :label="db" :value="db" />
            </el-select>
          </el-form-item>
          <el-form-item v-else label="数据库">
            <el-input :model-value="dbDrawer.dbName" class="mono" disabled />
          </el-form-item>

          <el-form-item label="备份范围" required>
            <el-select v-model="dbDrawer.mode" style="width: 100%" data-testid="db-mode-select" @change="onDbModeChange">
              <el-option label="整库（含以后新建的表）" value="ALL" />
              <el-option label="整库但排除部分表" value="EXCLUDE" />
              <el-option label="只备份指定表" value="ONLY" />
            </el-select>
            <div class="field-help">
              <template v-if="dbDrawer.mode === 'ALL'">当前共 {{ dbDrawer.availableTables.length }} 张表，后续在该库新建的表将首次整表自动纳入备份</template>
              <template v-else-if="dbDrawer.mode === 'EXCLUDE'">勾选要排除的表；未勾选的表及后续新建表均纳入自动备份</template>
              <template v-else>仅勾选的表纳入自动备份，新建表不会自动纳入</template>
            </div>
          </el-form-item>

          <el-form-item
            v-if="dbDrawer.mode === 'EXCLUDE' || dbDrawer.mode === 'ONLY'"
            :label="`${dbDrawer.mode === 'EXCLUDE' ? '选择要排除的表' : '选择要备份的表'}（${dbDrawer.tables.length} / ${dbDrawer.availableTables.length}）`"
          >
            <div class="table-check-list">
              <label v-for="t in dbDrawer.availableTables" :key="t.tableName" class="table-check-item">
                <span class="table-check-left">
                  <input
                    type="checkbox"
                    :checked="dbDrawer.tables.includes(t.tableName)"
                    @change="toggleDbTable(t.tableName)"
                  />
                  <span class="mono">{{ t.tableName }}</span>
                </span>
                <span class="tnum text-muted">{{ formatSizeCell(t.sizeBytes) }}</span>
              </label>
              <div v-if="!dbDrawer.availableTables.length" class="table-check-empty">当前库暂无可选数据表</div>
            </div>
            <div v-if="dbDrawerNeedTables" class="field-error">请至少勾选 1 张要备份的表</div>
          </el-form-item>

          <el-alert
            :type="dbDrawer.estimate.overCap ? 'error' : 'info'"
            :closable="false"
            data-testid="db-estimate-alert"
          >
            <template #default>
              <div class="tnum" v-if="dbDrawer.estimate.overCap">
                <strong>超出平台总容量上限，无法保存：</strong>本库预计占用
                <strong>{{ formatGb(dbDrawer.estimate.scopeEstimatedBytes) }} GB</strong>，保存后平台预计总占用
                <strong>{{ formatGb(dbDrawer.estimate.totalEstimatedBytes) }} GB</strong>，超出平台上限
                {{ formatGb(dbDrawer.estimate.capBytes) }} GB。请改为排除部分大表、仅备份指定表，或先调高平台总上限。
              </div>
              <div class="tnum" v-else>
                本库预计占用 <strong>{{ formatGb(dbDrawer.estimate.scopeEstimatedBytes) }} GB</strong>（按
                {{ settings.retentionWeeks || 2 }} 周保留期估算<span v-if="dbDrawer.estimate.coldStart">，冷启动按近期变化估算</span>）；保存后平台预计总占用
                <strong>{{ formatGb(dbDrawer.estimate.totalEstimatedBytes) }} / {{ formatGb(dbDrawer.estimate.capBytes) }} GB</strong>。
              </div>
            </template>
          </el-alert>
        </el-form>
      </div>
      <template #footer>
        <el-button @click="dbDrawer.visible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="dbDrawer.saving"
          :disabled="!dbDrawer.dbName || dbDrawer.estimate.overCap || dbDrawerNeedTables"
          data-testid="save-db-btn"
          @click="saveDbDrawer"
        >保存</el-button>
      </template>
    </el-drawer>

    <!-- Modal: 移出备份范围确认 -->
    <el-dialog v-model="removeModal.visible" title="移出备份范围" width="460px" data-testid="remove-db-dialog">
      <el-alert type="warning" :closable="false">
        <template #default>
          确认将数据库 <code class="mono">{{ removeModal.scope?.dbName }}</code> 移出备份范围？移出后不再自动备份该库，
          <strong>已有备份将保留至保留期（{{ settings.retentionWeeks || 2 }} 周）到期后自动清理</strong>，期间仍可正常恢复。
        </template>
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
const WEEKDAYS = [
  { value: 7, label: '每周日' },
  { value: 1, label: '每周一' },
  { value: 2, label: '每周二' },
  { value: 3, label: '每周三' },
  { value: 4, label: '每周四' },
  { value: 5, label: '每周五' },
  { value: 6, label: '每周六' }
]
const HOURS = Array.from({ length: 24 }, (_, h) => `${String(h).padStart(2, '0')}:00`)

const loading = ref(false)
const retrying = ref(false)
const activeTab = ref('objects')
const settings = ref({
  configured: false,
  minioConfigId: null,
  minioConfigName: '',
  bucket: '',
  fullWeekday: 7,
  fullTime: '01:00',
  windowStart: '01:00',
  windowEnd: '06:00',
  retentionWeeks: 2,
  capBytes: 0,
  usedBytes: 0,
  usagePct: 0,
  overWarning: false,
  failedScopeCount: 0,
  failedRunIds: [],
  estimatedTotalBytes: 0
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
  visible: false,
  saving: false,
  bucketError: '',
  estimatedTotalBytes: 0,
  form: {
    minioConfigId: null,
    bucket: '',
    fullWeekday: 7,
    fullTime: '01:00',
    retentionWeeks: 2,
    windowStart: '01:00',
    windowEnd: '06:00',
    capGb: 2000
  }
})

const dbDrawer = reactive({
  visible: false,
  isEdit: false,
  loading: false,
  saving: false,
  dbName: '',
  mode: 'ALL',
  tables: [],
  availableDbs: [],
  availableTables: [],
  estimate: { scopeEstimatedBytes: 0, totalEstimatedBytes: 0, capBytes: 0, overCap: false, coldStart: false }
})

const removeModal = reactive({ visible: false, submitting: false, scope: null })

const selectedClusterName = computed(() => clusters.value.find(c => c.id === selectedClusterId.value)?.name || '')
const unaddedDbs = computed(() => {
  const existing = new Set(scopes.value.map(s => s.dbName))
  return dbDrawer.availableDbs.filter(db => !existing.has(db))
})
const settingsOverCap = computed(() => {
  const capBytes = (Number(settingsDrawer.form.capGb) || 0) * GB
  return capBytes > 0 && settingsDrawer.estimatedTotalBytes > capBytes
})
const dbDrawerNeedTables = computed(() => dbDrawer.mode === 'ONLY' && dbDrawer.tables.length === 0)

const settingsLine = computed(() => {
  const s = settings.value
  if (!s.configured) {
    return '尚未配置全局备份设置，请先点击右侧「编辑设置」配置 MinIO 存储、全量周期与容量上限'
  }
  const day = WEEKDAYS.find(w => w.value === s.fullWeekday)?.label || '每周日'
  return `MinIO ${s.minioConfigName || '-'} / ${s.bucket} · ${day} ${s.fullTime} 全量 · 保留 ${s.retentionWeeks} 周 · 窗口 ${s.windowStart}–${s.windowEnd} · 上限 ${formatGb(s.capBytes)} GB`
})

function formatGb(bytes) {
  const val = (Number(bytes) || 0) / GB
  if (val === 0) return '0'
  return Number.isInteger(val) ? val.toLocaleString() : (Math.round(val * 10) / 10).toLocaleString()
}

function formatSizeCell(bytes) {
  const b = Number(bytes) || 0
  if (b <= 0) return '—'
  if (b >= GB) return `${(Math.round((b / GB) * 10) / 10).toLocaleString()} GB`
  const mb = b / (1024 * 1024)
  if (mb >= 1) return `${Math.round(mb * 10) / 10} MB`
  return `${Math.max(1, Math.round(b / 1024))} KB`
}

function formatShortTime(ts) {
  if (!ts) return '—'
  const str = String(ts).replace('T', ' ')
  return str.length >= 16 ? str.slice(5, 16) : str
}

function formatDateTime(ts) {
  if (!ts) return '—'
  const str = String(ts).replace('T', ' ')
  return str.length >= 16 ? str.slice(0, 16) : str
}

function formatScopeLabel(row) {
  if (row.mode === 'ALL') return '整库'
  if (row.mode === 'EXCLUDE') return `排除 ${(row.tables || []).length} 张表`
  if (row.mode === 'ONLY') return `指定 ${(row.tables || []).length} 张表`
  return row.mode || '—'
}

function formatItemPartitions(item) {
  if (item.itemKind === 'WHOLE') return '整表'
  if (item.itemKind === 'ABSENT') return '已移出/删除'
  const included = (item.partitions || []).filter(p => p.included).map(p => p.name)
  if (included.length <= 3) return included.join(', ')
  return `${included.slice(0, 2).join(', ')} 等 ${included.length} 个变化分区`
}

async function loadInitial() {
  loading.value = true
  try {
    const [s, opts] = await Promise.all([
      dataBackupApi.getSettings(),
      computeSourceApi.options().catch(() => [])
    ])
    settings.value = s || settings.value
    clusters.value = Array.isArray(opts) ? opts : []
    if (!selectedClusterId.value && clusters.value.length) {
      selectedClusterId.value = clusters.value[0].id
    }
    if (selectedClusterId.value) {
      await loadScopes()
    }
  } finally {
    loading.value = false
  }
}

async function loadScopes() {
  if (!selectedClusterId.value) {
    scopes.value = []
    return
  }
  const list = await dataBackupApi.listScopes({ clusterId: selectedClusterId.value })
  scopes.value = Array.isArray(list) ? list : []
}

async function reloadRuns(page = runFilter.page) {
  runFilter.page = page
  runsLoading.value = true
  try {
    const res = await dataBackupApi.listRuns({
      status: runFilter.status === 'ALL' ? undefined : runFilter.status,
      keyword: runFilter.keyword?.trim() || undefined,
      page: runFilter.page,
      size: runFilter.size
    })
    runs.value = res?.records || []
    runsTotal.value = res?.total || 0
  } finally {
    runsLoading.value = false
  }
}

function switchToRuns() {
  activeTab.value = 'runs'
  void reloadRuns(1)
}

async function toggleRunExpand(row) {
  if (expandedRuns[row.id]) {
    delete expandedRuns[row.id]
    return
  }
  expandedRuns[row.id] = { loading: true, items: [] }
  try {
    const detail = await dataBackupApi.getRunDetail(row.id)
    expandedRuns[row.id] = { loading: false, items: detail?.items || [] }
  } catch {
    expandedRuns[row.id] = { loading: false, items: [] }
  }
}

async function retryLatestFailed() {
  const ids = settings.value.failedRunIds || []
  if (!ids.length) return
  retrying.value = true
  try {
    for (const id of ids) {
      await dataBackupApi.retryRun(id)
    }
    ElMessage.success('已重新提交失败的备份任务')
    await loadInitial()
    if (activeTab.value === 'runs') await reloadRuns(1)
  } finally {
    retrying.value = false
  }
}

async function retrySingleRun(runId) {
  await dataBackupApi.retryRun(runId)
  ElMessage.success('已提交重试')
  await Promise.all([loadInitial(), reloadRuns(runFilter.page)])
}

async function openSettingsDrawer() {
  settingsDrawer.bucketError = ''
  const s = settings.value
  settingsDrawer.form.minioConfigId = s.minioConfigId || null
  settingsDrawer.form.bucket = s.bucket || ''
  settingsDrawer.form.fullWeekday = s.fullWeekday || 7
  settingsDrawer.form.fullTime = s.fullTime || '01:00'
  settingsDrawer.form.retentionWeeks = s.retentionWeeks || 2
  settingsDrawer.form.windowStart = s.windowStart || '01:00'
  settingsDrawer.form.windowEnd = s.windowEnd || '06:00'
  settingsDrawer.form.capGb = s.capBytes > 0 ? Math.max(1, Math.round(s.capBytes / GB)) : 2000
  settingsDrawer.estimatedTotalBytes = s.estimatedTotalBytes || 0
  settingsDrawer.visible = true

  const list = await settingsApi.listMinioConfigs({ status: 'active' }).catch(() => [])
  minioConfigs.value = Array.isArray(list) ? list : []
  if (!settingsDrawer.form.minioConfigId && minioConfigs.value.length) {
    settingsDrawer.form.minioConfigId = minioConfigs.value[0].id
  }
  await refreshSettingsEstimate()
}

async function refreshSettingsEstimate() {
  try {
    const res = await dataBackupApi.estimate({
      retentionWeeks: settingsDrawer.form.retentionWeeks,
      capBytes: Math.round((Number(settingsDrawer.form.capGb) || 0) * GB)
    })
    settingsDrawer.estimatedTotalBytes = res?.totalEstimatedBytes || 0
  } catch {
    // Keep previous estimate on transient failure
  }
}

async function saveSettings() {
  settingsDrawer.saving = true
  settingsDrawer.bucketError = ''
  try {
    const updated = await dataBackupApi.updateSettings({
      minioConfigId: settingsDrawer.form.minioConfigId,
      bucket: settingsDrawer.form.bucket?.trim(),
      fullWeekday: settingsDrawer.form.fullWeekday,
      fullTime: settingsDrawer.form.fullTime,
      windowStart: settingsDrawer.form.windowStart,
      windowEnd: settingsDrawer.form.windowEnd,
      retentionWeeks: settingsDrawer.form.retentionWeeks,
      capBytes: Math.round((Number(settingsDrawer.form.capGb) || 0) * GB)
    })
    settings.value = updated || settings.value
    settingsDrawer.visible = false
    ElMessage.success('全局备份设置已保存')
  } catch (err) {
    const msg = err?.message || ''
    if (msg.includes('bucket') || msg.includes('MinIO')) {
      settingsDrawer.bucketError = msg
    }
  } finally {
    settingsDrawer.saving = false
  }
}

async function openDbDrawer(scope) {
  dbDrawer.isEdit = !!scope
  dbDrawer.visible = true
  dbDrawer.loading = true
  dbDrawer.availableTables = []
  try {
    if (scope) {
      dbDrawer.dbName = scope.dbName
      dbDrawer.mode = scope.mode
      dbDrawer.tables = [...(scope.tables || [])]
    } else {
      const meta = await computeSourceApi.metadataScope(selectedClusterId.value).catch(() => ({ databases: [] }))
      dbDrawer.availableDbs = Array.isArray(meta?.databases) ? meta.databases : []
      const candidates = unaddedDbs.value
      dbDrawer.dbName = candidates[0] || ''
      dbDrawer.mode = 'ALL'
      dbDrawer.tables = []
    }
    if (dbDrawer.dbName) {
      await refreshDbEstimate()
    }
  } finally {
    dbDrawer.loading = false
  }
}

async function onDbSelectChange() {
  dbDrawer.tables = []
  await refreshDbEstimate()
}

async function onDbModeChange() {
  if (dbDrawer.mode === 'ALL') {
    dbDrawer.tables = []
  } else if (dbDrawer.mode === 'ONLY' && !dbDrawer.tables.length && dbDrawer.availableTables.length) {
    dbDrawer.tables = [dbDrawer.availableTables[0].tableName]
  }
  await refreshDbEstimate()
}

async function toggleDbTable(tableName) {
  if (dbDrawer.tables.includes(tableName)) {
    dbDrawer.tables = dbDrawer.tables.filter(t => t !== tableName)
  } else {
    dbDrawer.tables = [...dbDrawer.tables, tableName]
  }
  await refreshDbEstimate()
}

async function refreshDbEstimate() {
  if (!selectedClusterId.value || !dbDrawer.dbName) return
  try {
    const res = await dataBackupApi.estimate({
      clusterId: selectedClusterId.value,
      dbName: dbDrawer.dbName,
      mode: dbDrawer.mode,
      tables: dbDrawer.tables
    })
    dbDrawer.estimate = res || dbDrawer.estimate
    if (Array.isArray(res?.tables)) {
      dbDrawer.availableTables = res.tables
    }
  } catch {
    // Keep current state
  }
}

async function saveDbDrawer() {
  dbDrawer.saving = true
  try {
    await dataBackupApi.saveScope({
      clusterId: selectedClusterId.value,
      dbName: dbDrawer.dbName,
      mode: dbDrawer.mode,
      tables: dbDrawer.tables
    })
    ElMessage.success(dbDrawer.isEdit ? `已更新 ${dbDrawer.dbName} 的备份范围` : `已将 ${dbDrawer.dbName} 加入自动备份范围`)
    dbDrawer.visible = false
    await Promise.all([loadScopes(), dataBackupApi.getSettings().then(s => { if (s) settings.value = s })])
  } finally {
    dbDrawer.saving = false
  }
}

function openRemoveModal(scope) {
  removeModal.scope = scope
  removeModal.visible = true
}

async function confirmRemoveScope() {
  if (!removeModal.scope) return
  removeModal.submitting = true
  try {
    await dataBackupApi.removeScope(removeModal.scope.id)
    ElMessage.success(`已将 ${removeModal.scope.dbName} 移出备份范围`)
    removeModal.visible = false
    await Promise.all([loadScopes(), dataBackupApi.getSettings().then(s => { if (s) settings.value = s })])
  } finally {
    removeModal.submitting = false
  }
}

onMounted(loadInitial)
</script>

<style scoped>
.backup-page { max-width: 1160px; }
.plain-settings-line {
  display: flex; align-items: center; justify-content: space-between; gap: 12px;
  padding-bottom: 12px; border-bottom: 1px solid var(--el-border-color-lighter);
  font-size: 13px; color: var(--el-text-color-primary);
}
.plain-usage-band {
  display: flex; align-items: center; justify-content: space-between; gap: 20px;
  padding: 14px 0; border-bottom: 1px solid var(--el-border-color-lighter);
}
.usage-left { display: flex; align-items: center; gap: 16px; flex: 1; min-width: 0; }
.usage-numbers { white-space: nowrap; font-size: 13px; }
.usage-label { color: var(--el-text-color-secondary); margin-right: 6px; }
.usage-pct { margin-left: 6px; font-weight: 600; }
.is-danger { color: #cf1322; }
.cap-track-wrap { position: relative; flex: 1; max-width: 320px; padding-bottom: 14px; }
.cap-track { height: 8px; background: var(--el-fill-color-light); border-radius: 4px; overflow: hidden; }
.cap-fill { height: 100%; background: var(--el-color-primary); transition: width 0.2s; }
.cap-fill.is-danger { background: var(--el-color-danger); }
.cap-threshold { position: absolute; left: 80%; top: -2px; width: 2px; height: 12px; background: #e6a23c; }
.cap-threshold-label { position: absolute; left: 80%; top: 12px; transform: translateX(-50%); font-size: 11px; color: #b88230; }
.usage-status { display: flex; align-items: center; gap: 10px; font-size: 13px; white-space: nowrap; }
.usage-status.is-ok { color: var(--el-color-success); }
.plain-tabs { display: flex; gap: 20px; border-bottom: 1px solid var(--el-border-color-lighter); margin: 8px 0 14px; }
.plain-tab {
  background: none; border: none; border-bottom: 2px solid transparent; padding: 8px 2px;
  cursor: pointer; font-size: 14px; color: var(--el-text-color-regular);
}
.plain-tab.is-active { color: var(--el-color-primary); border-bottom-color: var(--el-color-primary); font-weight: 600; }
.filter-bar { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 12px; }
.filter-left { display: flex; align-items: center; gap: 10px; }
.picker-label { font-size: 13px; color: var(--el-text-color-secondary); }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
.tnum { font-variant-numeric: tabular-nums; }
.cell-primary { font-weight: 500; }
.cell-sub { font-size: 12px; color: var(--el-text-color-secondary); margin-top: 2px; }
.text-muted { color: var(--el-text-color-secondary); }
.error-inline { font-size: 12px; color: #cf1322; }
.scope-expand-btn { background: none; border: none; color: var(--el-color-primary); cursor: pointer; padding: 0; font-size: 13px; }
.run-detail-box { margin-top: 8px; padding-top: 6px; border-top: 1px dashed var(--el-border-color-lighter); display: flex; flex-direction: column; gap: 4px; }
.run-detail-row { display: grid; grid-template-columns: 1.4fr 1.2fr 70px 56px; gap: 8px; font-size: 12px; align-items: center; }
.pagination-row { display: flex; justify-content: flex-end; margin-top: 12px; }
.drawer-title { font-size: 16px; font-weight: 600; color: var(--el-text-color-primary); }
.drawer-sub { font-size: 12px; color: var(--el-text-color-secondary); margin-top: 2px; }
.section-title { font-size: 13px; font-weight: 600; color: var(--el-text-color-primary); margin: 4px 0 12px; }
.inline-pair { display: flex; align-items: center; gap: 8px; width: 100%; }
.field-help { font-size: 12px; color: var(--el-text-color-secondary); line-height: 1.4; margin-top: 4px; }
.field-error { font-size: 12px; color: var(--el-color-danger); line-height: 1.4; margin-top: 4px; }
.table-check-list {
  width: 100%; max-height: 220px; overflow-y: auto; border: 1px solid var(--el-border-color);
  border-radius: 4px; padding: 4px 0;
}
.table-check-item {
  display: flex; align-items: center; justify-content: space-between;
  padding: 6px 12px; cursor: pointer; font-size: 13px;
}
.table-check-item:hover { background: var(--el-fill-color-light); }
.table-check-left { display: inline-flex; align-items: center; gap: 8px; }
.table-check-empty { padding: 14px; text-align: center; font-size: 12px; color: var(--el-text-color-secondary); }
</style>
