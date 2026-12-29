<template>
  <div class="operation-audit">
    <div class="audit-toolbar">
      <el-select v-model="timeRange" aria-label="时间范围" data-testid="audit-time-range" class="w-time" @change="onTimeRangeChange">
        <el-option v-for="[v, l] in TIME_RANGES" :key="v" :label="l" :value="v" />
      </el-select>
      <el-date-picker v-if="timeRange === 'custom'" v-model="customRange" type="datetimerange" value-format="YYYY-MM-DD HH:mm:ss" start-placeholder="开始时间" end-placeholder="结束时间" :disabled-date="isDisabledDate" data-testid="audit-custom-range" class="w-range" @change="applyFilters" />
      <el-input v-model="filters.actor" clearable placeholder="操作人（用户、服务账号、系统）" aria-label="操作人" data-testid="audit-actor" class="w-actor" @keyup.enter="applyFilters" @clear="applyFilters" @blur="applyFiltersIfDirty" />
      <el-select v-model="filters.category" aria-label="操作类别" placeholder="全部类别" data-testid="audit-category" class="w-cat" @change="applyFilters">
        <el-option v-for="[v, l] in CATEGORIES" :key="v" :label="l" :value="v" />
      </el-select>
      <el-select v-model="filters.result" aria-label="结果" placeholder="全部结果" data-testid="audit-result" class="w-res" @change="applyFilters">
        <el-option v-for="[v, l] in RESULTS" :key="v" :label="l" :value="v" />
      </el-select>
      <el-select v-if="isPlatform" v-model="filters.spaceId" aria-label="空间" data-testid="audit-space" placeholder="全部空间" class="w-space" @change="applyFilters">
        <el-option label="全部空间" value="" />
        <el-option label="平台" value="platform" />
        <el-option v-for="sp in allSpaces" :key="String(sp.id)" :label="sp.name" :value="String(sp.id)" />
      </el-select>
      <el-select v-model="filters.source" aria-label="来源" placeholder="全部来源" data-testid="audit-source" class="w-src" @change="applyFilters">
        <el-option v-for="[v, l] in SOURCES" :key="v" :label="l" :value="v" />
      </el-select>
      <el-input v-model="filters.q" clearable placeholder="对象名称、请求 ID" aria-label="关键字" data-testid="audit-q" class="w-keyword" @keyup.enter="applyFilters" @clear="applyFilters" @blur="applyFiltersIfDirty" />
      <el-button v-if="isPlatform" class="export-btn" data-testid="audit-export-btn" @click="openExportDialog">导出</el-button>
    </div>

    <div class="summary-chips" role="group" aria-label="快捷筛选">
      <button type="button" class="chip" :class="{ on: quick === 'all' }" data-testid="quick-all" @click="selectQuick('all')">全部 {{ counts.all }}</button>
      <button type="button" class="chip" :class="{ on: quick === 'bad' }" data-testid="quick-bad" @click="selectQuick('bad')">失败与被拒绝 {{ counts.bad }}</button>
      <button type="button" class="chip" :class="{ on: quick === 'mine' }" data-testid="quick-mine" @click="selectQuick('mine')">我的操作 {{ counts.mine }}</button>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon data-testid="audit-load-error">
      <el-button text type="primary" @click="loadList">重试</el-button>
    </el-alert>

    <el-table v-else v-loading="loading" :data="items" border empty-text="没有匹配的操作记录" row-class-name="audit-row" style="width: 100%" @row-click="openDetail">
      <el-table-column label="时间" width="168">
        <template #default="{ row }"><span class="mono">{{ formatTime(row.occurredAt) }}</span></template>
      </el-table-column>
      <el-table-column label="操作人" min-width="136">
        <template #default="{ row }">
          <div>{{ row.actorName || '—' }}</div>
          <div v-if="row.onBehalfName" class="sub-cell">代 {{ row.onBehalfName }}</div>
          <div v-else-if="row.actorType === 'SYSTEM'" class="sub-cell">自动任务</div>
          <div v-else-if="row.actorType === 'SERVICE'" class="sub-cell">服务账号</div>
        </template>
      </el-table-column>
      <el-table-column label="来源" min-width="130" show-overflow-tooltip>
        <template #default="{ row }"><span class="muted">{{ formatSource(row) }}</span></template>
      </el-table-column>
      <el-table-column v-if="isPlatform" label="空间" min-width="100" show-overflow-tooltip>
        <template #default="{ row }">{{ row.spaceName || '平台' }}</template>
      </el-table-column>
      <el-table-column label="操作" min-width="130" show-overflow-tooltip>
        <template #default="{ row }">{{ actionLabel(row.action) }}</template>
      </el-table-column>
      <el-table-column label="对象" min-width="200">
        <template #default="{ row }">
          <span class="obj-name" :title="row.objectName || row.objectId || ''">{{ truncateObject(row.objectName || row.objectId) }}</span>
          <el-tag v-if="isObjectGone(row)" size="small" type="info" class="gone-tag">已不存在</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="结果" width="90">
        <template #default="{ row }"><el-tag :type="resultMeta(row.result).type" size="small">{{ resultMeta(row.result).label }}</el-tag></template>
      </el-table-column>
    </el-table>

    <div class="audit-footer">
      <span class="muted">共 {{ total }} 条 · 每页 {{ PAGE_SIZE }} 条</span>
      <el-pagination v-if="total > PAGE_SIZE" background layout="prev, pager, next" :page-size="PAGE_SIZE" :total="total" :current-page="page" @current-change="onPageChange" />
    </div>

    <el-drawer v-model="drawerVisible" title="操作详情" size="min(640px, 100%)" data-testid="audit-detail-drawer">
      <div v-if="detailLoading" v-loading="true" class="drawer-loading" />
      <el-alert v-else-if="detailError" :title="detailError" type="error" :closable="false" show-icon />
      <div v-else-if="detail" class="drawer-body">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="事件 ID">
            <span class="mono">{{ detail.id }}</span>
            <el-button link type="primary" size="small" class="copy-btn" data-testid="copy-event-id" @click="copyField(detail.id, '事件 ID')">复制</el-button>
          </el-descriptions-item>
          <el-descriptions-item label="请求 ID">
            <span class="mono">{{ detail.requestId || '—' }}</span>
            <el-button v-if="detail.requestId" link type="primary" size="small" class="copy-btn" data-testid="copy-request-id" @click="copyField(detail.requestId, '请求 ID')">复制</el-button>
          </el-descriptions-item>
          <el-descriptions-item label="时间"><span class="mono">{{ formatTime(detail.occurredAt) }}</span></el-descriptions-item>
          <el-descriptions-item label="操作人">{{ formatActorDetail(detail) }}</el-descriptions-item>
          <el-descriptions-item label="来源">{{ formatSource(detail) }}</el-descriptions-item>
          <el-descriptions-item label="来源 IP"><span class="mono">{{ detail.ip || '—' }}</span></el-descriptions-item>
          <el-descriptions-item label="空间">{{ detail.spaceName || '平台' }}</el-descriptions-item>
          <el-descriptions-item label="操作">{{ actionLabel(detail.action) }}（{{ categoryLabel(detail.category) }}）</el-descriptions-item>
          <el-descriptions-item label="对象" :span="2">
            <span>{{ detail.objectName || detail.objectId || '—' }}</span>
            <el-tag v-if="isObjectGone(detail)" size="small" type="info" class="gone-tag">已不存在</el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="结果" :span="2">
            <el-tag :type="resultMeta(detail.result).type" size="small">{{ resultMeta(detail.result).label }}</el-tag>
          </el-descriptions-item>
        </el-descriptions>

        <div v-if="detail.result !== 'SUCCESS' && detail.reasonCode" class="audit-reason" data-testid="audit-detail-reason">
          {{ detail.result === 'DENIED' ? '拒绝原因' : '失败原因' }}：{{ reasonLabel(detail.reasonCode) }}
        </div>

        <template v-if="detail.changes?.length">
          <div class="section-title">变更内容</div>
          <el-table :data="detail.changes" border size="small">
            <el-table-column label="项" min-width="110"><template #default="{ row }">{{ fieldLabel(row.field) }}</template></el-table-column>
            <el-table-column label="之前" min-width="140">
              <template #default="{ row }"><span v-if="row.before != null && row.before !== ''" class="diff-old">{{ valueLabel(row.field, row.before) }}</span><span v-else class="muted">—</span></template>
            </el-table-column>
            <el-table-column label="之后" min-width="140">
              <template #default="{ row }"><span v-if="row.after != null && row.after !== ''" class="diff-new">{{ valueLabel(row.field, row.after) }}</span><span v-else class="muted">—</span></template>
            </el-table-column>
          </el-table>
        </template>

        <template v-if="summaryEntries.length">
          <div class="section-title">摘要</div>
          <el-descriptions :column="2" border size="small">
            <el-descriptions-item v-for="[k, v] in summaryEntries" :key="k" :label="fieldLabel(k)">{{ valueLabel(k, v) }}</el-descriptions-item>
          </el-descriptions>
        </template>

        <div class="section-title raw-header">
          <span>原始记录</span>
          <el-button link type="primary" size="small" data-testid="toggle-raw-json" @click="rawJsonOpen = !rawJsonOpen">{{ rawJsonOpen ? '收起' : '展开' }}</el-button>
        </div>
        <pre v-if="rawJsonOpen" class="audit-json" data-testid="audit-raw-json">{{ formattedRawJson }}</pre>
      </div>
    </el-drawer>

    <el-dialog v-if="isPlatform" v-model="exportDialogVisible" title="导出操作记录" width="460px" data-testid="audit-export-dialog">
      <div class="export-body">
        <div data-testid="export-scope-text">按当前筛选导出 <b>{{ total.toLocaleString() }}</b> 条（{{ exportScopeSummary }}）。</div>
        <el-alert v-if="total > MAX_EXPORT_ROWS" type="warning" :closable="false" show-icon title="当前结果超过 50,000 条上限，请缩小筛选范围后再导出。" data-testid="export-over-limit" />
        <div class="export-field">
          <label for="audit-export-format">格式</label>
          <el-select id="audit-export-format" v-model="exportFormat" aria-label="格式" data-testid="export-format-select">
            <el-option label="CSV" value="CSV" />
            <el-option label="JSON" value="JSON" />
          </el-select>
        </div>
        <div class="muted">单次最多 50,000 条。</div>
      </div>
      <template #footer>
        <el-button @click="exportDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="exporting" :disabled="total > MAX_EXPORT_ROWS || exporting" data-testid="confirm-export-btn" @click="confirmExport">导出</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { getActivePinia } from 'pinia'
import dayjs from 'dayjs'
import { operationAuditApi } from '@/api/operationAudit'
import { useSpaceStore } from '@/stores/spaces'
import { copyText } from '@/utils/clipboard'
import { notifyError } from '@/utils/errorNotification'

const PAGE_SIZE = 20
const MAX_EXPORT_ROWS = 50000
const TIME_RANGES = [['7d', '近 7 天'], ['24h', '近 24 小时'], ['30d', '近 30 天'], ['180d', '近 180 天'], ['custom', '自定义…']]
const CATEGORIES = [
  ['', '全部操作'], ['EXPORT', '导出'], ['TABLE', '删表与恢复'], ['MEMBER', '成员与角色'], ['SPACE', '空间管理'],
  ['DATASOURCE', '数据源与计算源'], ['WORKFLOW', '工作流发布与上下线'], ['ACCOUNT', '账号、令牌与工具权限'], ['SETTINGS', '平台设置']
]
const RESULTS = [['', '全部结果'], ['SUCCESS', '成功'], ['FAILED', '失败'], ['DENIED', '被拒绝']]
const SOURCES = [['', '全部来源'], ['PORTAL', '门户'], ['MCP', 'MCP'], ['SYSTEM', '系统']]
const ACTION_LABELS = {
  AUDIT_EXPORT: '导出操作记录', DATA_EXPORT: '导出查询结果',
  MEMBER_ADD: '添加成员', MEMBER_UPDATE_ROLE: '修改成员角色', MEMBER_REMOVE: '移除成员',
  SPACE_CREATE: '新建空间', SPACE_RENAME: '修改空间名称', SPACE_DELETE: '删除空间', SPACE_RESTORE: '恢复空间',
  DATASOURCE_CREATE: '新增数据源', DATASOURCE_UPDATE: '修改数据源', DATASOURCE_DELETE: '删除数据源',
  COMPUTE_SOURCE_CREATE: '新增计算源', COMPUTE_SOURCE_UPDATE: '修改计算源', COMPUTE_SOURCE_DELETE: '删除计算源',
  TABLE_DELETE: '删除表', TABLE_SOFT_DELETE: '删除表', TABLE_RESTORE: '恢复表',
  TABLE_PURGE: '清理回收站的表', TABLE_PURGE_NOW: '立即清理表', TABLE_AUTO_PURGE: '到期清理表', BACKUP_RESTORE: '提交备份恢复',
  WORKFLOW_DEPLOY: '发布工作流', BACKUP_RESTORE_SUBMIT: '提交备份恢复',
  TABLE_CREATE: '新建表', TABLE_UPDATE_METADATA: '修改表信息', TASK_CREATE: '新建任务', TASK_UPDATE: '修改任务',
  WORKFLOW_CREATE: '新建工作流', WORKFLOW_UPDATE: '修改工作流', WORKFLOW_SCHEDULE_UPSERT: '设置定时调度',
  WORKFLOW_SCHEDULE_ONLINE: '开启定时调度', WORKFLOW_SCHEDULE_OFFLINE: '关闭定时调度',
  WORKFLOW_PUBLISH: '发布工作流', WORKFLOW_ONLINE: '上线工作流', WORKFLOW_OFFLINE: '下线工作流', WORKFLOW_DELETE: '删除工作流',
  USER_CREATE: '新增账号', USER_UPDATE: '修改账号', USER_DELETE: '删除账号', USER_RESET_PASSWORD: '重置密码',
  DOLPHIN_CREATE: '新增调度引擎配置', DOLPHIN_UPDATE: '修改调度引擎配置', DOLPHIN_DELETE: '删除调度引擎配置', DOLPHIN_DEFAULT: '设为默认调度引擎',
  MINIO_CREATE: '新增 MinIO 配置', MINIO_UPDATE: '修改 MinIO 配置', MINIO_DELETE: '删除 MinIO 配置', MINIO_DEFAULT: '设为默认 MinIO',
  COMPUTE_SOURCE_DEFAULT: '设为默认计算源', COMPUTE_SOURCE_SYNC_CONFIG: '修改计算源采集设置', DATASOURCE_DEFAULT: '设为默认数据源',
  SPACE_BIND_DEFAULT: '设置空间默认配置', BACKUP_RUN: '立即备份', BACKUP_RETRY: '重试备份', BACKUP_RESOLVE: '标记恢复已处理',
  BACKUP_SCOPE_SAVE: '修改备份范围', BACKUP_SCOPE_DELETE: '移出备份范围',
  ALERT_CHANNEL_CREATE: '新增告警通道', ALERT_CHANNEL_UPDATE: '修改告警通道', ALERT_CHANNEL_DELETE: '删除告警通道',
  BATCH_SYNC_GENERATE: '批量生成同步节点', TOKEN_ISSUE: '签发令牌', TOKEN_REVOKE: '撤销令牌', MCP_TOOLS_UPDATE: '修改 MCP 工具权限', SETTINGS_UPDATE: '修改平台设置'
}
const REASON_LABELS = {
  FORBIDDEN: '无权执行该操作', UNAUTHORIZED: '未登录或会话已失效', INVALID_ARGUMENT: '参数无效',
  EXPORT_LIMIT_EXCEEDED: '超过 50,000 条导出上限', STREAM_WRITE_FAILED: '文件写出中断', TIMEOUT: '操作超时',
  DUPLICATE: '对象已存在', PAYLOAD_TOO_LARGE: '请求体过大', UPSTREAM_ERROR: '上游服务异常', BUSINESS_ERROR: '业务校验未通过',
  ILLEGAL_STATE: '当前状态不允许此操作', TOOL_NOT_GRANTED: '服务账号未开通该工具', NAME_CONFLICT: '目标表名已被占用',
  PUBLISH_FAILED: '发布未成功', EXPORT_READ_FAILED: '导出请求无法读取', QUERY_TIMEOUT: '查询超时', TX_ROLLED_BACK: '事务已回滚', RESULT_FAILED: '操作未成功', OPERATION_FAILED: '操作失败', INTERNAL_ERROR: '系统内部错误'
}
const FIELD_LABELS = {
  role: '角色', name: '名称', format: '格式', rowCount: '导出行数', truncated: '是否截断', cellTruncatedCount: '单元格截断数',
  mode: '导出模式', quick: '快捷筛选',
  status: '状态', tableName: '表名', dbName: '库', originTableName: '原表名', recycleTableName: '回收站表名', restoredTableName: '恢复后表名',
  purgeMode: '清理方式', retentionDays: '保留天数', retentionWeeks: '保留周数', destination: '去向', purgeAt: '计划清理时间',
  operation: '操作', versionId: '版本 ID', versionNo: '版本号', publishStatus: '发布状态', publishRecordId: '发布记录 ID', engineWorkflowCode: '调度引擎工作流编号',
  cascadeDeleteTasks: '同时删除任务', taskCount: '任务数', credentials: '凭据', host: '主机', port: '端口', engine: '引擎', type: '类型',
  clusterName: '数据源名称', computeSource: '计算源', enabled: '启用', comment: '说明', accountType: '账号类型', tokenId: '令牌 ID', expiresInDays: '有效天数',
  selectedCount: '已选表数', taskIds: '生成任务 ID', workflowId: '工作流 ID', toolScope: '工具范围', toolCount: '工具数', accepted: '已受理', runId: '运行 ID', runStatus: '运行状态', restoreMode: '恢复方式', targetRunId: '目标备份记录',
  targetDate: '目标日期', backupTableName: '备份表名', backupMode: '备份方式', scheduleCron: '调度表达式', scheduleState: '调度状态', nodeType: '节点类型',
  appliedCount: '已应用数', failedCount: '失败数', skippedCount: '跳过数', isDefault: '默认', autoSync: '自动同步', dolphinConfig: '调度配置', minioConfigName: 'MinIO 配置', spaceFilter: '空间范围', category: '操作类别', result: '结果筛选', source: '来源筛选', noChange: '无变化'
}
const ROLE_LABELS = { ADMIN: '空间管理员', DEVELOPER: '开发', VIEWER: '只读' }
const VALUE_LABELS = {
  active: '正常', deprecated: '已删除（回收站）', purged: '已清理', AUTO_EXPIRED: '到期自动清理', IMMEDIATE: '立即清理',
  success: '成功', failed: '失败', ONLINE: '已上线', OFFLINE: '已下线', deploy: '发布', online: '上线', offline: '下线'
}

const props = defineProps({
  mode: { type: String, default: 'platform' },
  spaceId: { type: [Number, String], default: null },
  spaceName: { type: String, default: '' }
})

const isPlatform = computed(() => props.mode !== 'space')
const spaceStore = getActivePinia() ? useSpaceStore() : null
const timeRange = ref('7d'), customRange = ref([]), quick = ref('all'), page = ref(1)
const filters = reactive({ actor: '', category: '', result: '', spaceId: '', source: '', q: '' })
const loading = ref(false), loadError = ref(''), items = ref([]), total = ref(0), allSpaces = ref([])
const counts = reactive({ all: 0, bad: 0, mine: 0 })
const drawerVisible = ref(false), detailLoading = ref(false), detailError = ref(''), detail = ref(null), rawJsonOpen = ref(false)
const exportDialogVisible = ref(false), exportFormat = ref('CSV'), exporting = ref(false)
let listSeq = 0, detailSeq = 0, lastAppliedText = ''

const currentTextKey = () => `${filters.actor.trim()}\u0000${filters.q.trim()}`
const isDisabledDate = date => date.getTime() < dayjs().subtract(180, 'day').startOf('day').valueOf()
const findLabel = (list, code) => list.find(([v]) => v === code)?.[1]
const categoryLabel = code => findLabel(CATEGORIES, code) || code || '—'
const actionLabel = code => ACTION_LABELS[code] || code || '—'
const reasonLabel = code => REASON_LABELS[code] || code || '操作失败'
const fieldLabel = key => FIELD_LABELS[key] || key
const resultMeta = res => ({ SUCCESS: { label: '成功', type: 'success' }, FAILED: { label: '失败', type: 'danger' }, DENIED: { label: '被拒绝', type: 'warning' } }[res] || { label: res || '—', type: 'info' })
const valueLabel = (k, v) => v === true ? '是' : v === false ? '否' : k === 'role' && ROLE_LABELS[v] ? ROLE_LABELS[v] : k === 'category' ? categoryLabel(v) : k === 'result' ? resultMeta(v).label : k === 'source' ? (findLabel(SOURCES, v) || String(v)) : (VALUE_LABELS[v] || String(v))
const formatTime = val => (val ? String(val).replace('T', ' ').slice(0, 19) : '—')
const formatSource = row => { const b = findLabel(SOURCES, row?.source) || row?.source || '—'; return row?.toolName ? `${b} · ${row.toolName}` : b }
const formatActorDetail = d => !d ? '—' : d.onBehalfName ? `${d.actorName}（服务账号，代 ${d.onBehalfName} 调用）` : d.actorType === 'SERVICE' ? `${d.actorName}（服务账号）` : d.actorType === 'SYSTEM' ? `${d.actorName || '系统'}（系统自动任务）` : (d.actorName || '—')
const truncateObject = val => { if (!val) return '—'; const s = String(val); return s.length > 40 ? `${s.slice(0, 40)}…` : s }
const isObjectGone = row => Boolean(row?.objectGone || row?.summary?.objectGone || row?.summary?.gone || (row?.result === 'SUCCESS' && /PURGE/i.test(row?.action || '')))
const summaryEntries = computed(() => detail.value?.summary && typeof detail.value.summary === 'object' ? Object.entries(detail.value.summary).filter(([, v]) => v !== undefined && v !== null && v !== '') : [])
const formattedRawJson = computed(() => (detail.value ? JSON.stringify(detail.value, null, 2) : ''))
const exportScopeSummary = computed(() => `${timeRange.value === 'custom' && customRange.value?.length === 2 ? `${customRange.value[0]} ~ ${customRange.value[1]}` : (findLabel(TIME_RANGES, timeRange.value) || '近 7 天')}，${categoryLabel(filters.category)}`)

function buildQueryParams(includePage = true) {
  let from, to
  if (timeRange.value === '24h') from = dayjs().subtract(24, 'hour').format('YYYY-MM-DD HH:mm:ss')
  else if (timeRange.value === '30d') from = dayjs().subtract(30, 'day').format('YYYY-MM-DD HH:mm:ss')
  else if (timeRange.value === '180d') from = dayjs().subtract(180, 'day').format('YYYY-MM-DD HH:mm:ss')
  else if (timeRange.value === 'custom' && customRange.value?.length === 2) [from, to] = customRange.value
  const params = { from, to, actor: filters.actor.trim() || undefined, category: filters.category || undefined, result: filters.result || undefined, source: filters.source || undefined, q: filters.q.trim() || undefined, quick: quick.value }
  if (isPlatform.value && filters.spaceId) params.spaceId = filters.spaceId
  if (includePage) params.page = page.value
  return params
}

async function loadSpaces() {
  if (!isPlatform.value || !spaceStore) return
  try { const rows = await spaceStore.manageable(); allSpaces.value = Array.isArray(rows) ? rows : [] } catch { allSpaces.value = [] }
}

async function loadList() {
  if (!isPlatform.value && !props.spaceId) return
  const seq = ++listSeq
  loading.value = true; loadError.value = ''; lastAppliedText = currentTextKey()
  try {
    const params = buildQueryParams(true)
    const data = isPlatform.value ? await operationAuditApi.listPlatform(params) : await operationAuditApi.listSpace(props.spaceId, params)
    if (seq !== listSeq) return
    items.value = Array.isArray(data?.items) ? data.items : []
    total.value = Number(data?.total || 0)
    counts.all = Number(data?.counts?.all || 0); counts.bad = Number(data?.counts?.bad || 0); counts.mine = Number(data?.counts?.mine || 0)
  } catch (err) {
    if (seq !== listSeq) return
    items.value = []; total.value = 0; loadError.value = err?.message || '加载失败，请重试。'
  } finally { if (seq === listSeq) loading.value = false }
}

function onTimeRangeChange(val) {
  if (val === 'custom' && !customRange.value?.length) {
    customRange.value = [dayjs().subtract(7, 'day').format('YYYY-MM-DD HH:mm:ss'), dayjs().format('YYYY-MM-DD HH:mm:ss')]
  }
  applyFilters()
}
function applyFilters() { page.value = 1; void loadList() }
function applyFiltersIfDirty() { if (currentTextKey() !== lastAppliedText) applyFilters() }
function selectQuick(next) { if (quick.value !== next) { quick.value = next; page.value = 1; void loadList() } }
function onPageChange(nextPage) { page.value = nextPage; void loadList() }
function clearDetail() { detailSeq++; drawerVisible.value = false; detailLoading.value = false; detailError.value = ''; detail.value = null; rawJsonOpen.value = false }

async function openDetail(row) {
  if (!row?.id) return
  const seq = ++detailSeq
  drawerVisible.value = true; detailLoading.value = true; detailError.value = ''; detail.value = null; rawJsonOpen.value = false
  try {
    const data = isPlatform.value ? await operationAuditApi.detailPlatform(row.id) : await operationAuditApi.detailSpace(props.spaceId, row.id)
    if (seq === detailSeq) detail.value = data
  } catch (err) {
    if (seq === detailSeq) detailError.value = err?.message || '审计记录不存在或无权查看'
  } finally { if (seq === detailSeq) detailLoading.value = false }
}

async function copyField(value, label) {
  try { await copyText(value); ElMessage.success(`已复制${label}`) } catch (err) { notifyError(err, { message: `复制${label}失败` }) }
}
function openExportDialog() { exportFormat.value = 'CSV'; exportDialogVisible.value = true }

function parseFileName(headers, format) {
  const disp = headers?.['content-disposition'] || headers?.['Content-Disposition'] || ''
  const utf8 = /filename\*=UTF-8''([^;]+)/i.exec(disp)
  if (utf8) { try { return decodeURIComponent(utf8[1]) } catch { /* ignore */ } }
  const plain = /filename="?([^";]+)"?/i.exec(disp)
  return plain ? plain[1] : `operation_audits_${dayjs().format('YYYYMMDD_HHmmss')}.${format.toLowerCase()}`
}

async function readExportError(error) {
  const data = error?.response?.data
  if (data instanceof Blob) {
    try { const parsed = JSON.parse(await data.text()); if (parsed?.message) return parsed.message } catch { /* ignore */ }
  }
  return error?.message || '导出失败，请重试'
}

async function confirmExport() {
  if (total.value > MAX_EXPORT_ROWS || exporting.value) return
  exporting.value = true
  try {
    const response = await operationAuditApi.exportPlatform({ ...buildQueryParams(false), format: exportFormat.value })
    const url = URL.createObjectURL(response.data)
    const link = document.createElement('a')
    link.href = url; link.download = parseFileName(response.headers, exportFormat.value)
    document.body.appendChild(link); link.click(); link.remove()
    setTimeout(() => URL.revokeObjectURL(url), 0)
    exportDialogVisible.value = false
    ElMessage.success('导出完成，本次导出已记入审计')
    void loadList()
  } catch (error) {
    notifyError(error, { message: await readExportError(error) })
  } finally { exporting.value = false }
}

watch(() => [props.mode, props.spaceId], () => {
  clearDetail(); exportDialogVisible.value = false; page.value = 1; quick.value = 'all'; filters.spaceId = ''
  if (isPlatform.value) void loadSpaces()
  void loadList()
}, { immediate: true })
</script>

<style scoped>
.operation-audit { display: grid; gap: 12px; align-content: start; min-width: 0; }
.audit-toolbar { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.w-time { width: 120px; } .w-range { width: 320px; } .w-actor { width: 210px; } .w-cat { width: 160px; }
.w-res, .w-src { width: 112px; } .w-space { width: 132px; } .w-keyword { width: 170px; }
.export-btn { margin-left: auto; }
.summary-chips { display: flex; flex-wrap: wrap; gap: 6px; align-items: center; }
.chip { border: 1px solid var(--el-border-color); background: var(--el-bg-color); color: var(--el-text-color-primary); border-radius: 14px; padding: 4px 12px; font-size: 12px; cursor: pointer; line-height: 18px; }
.chip.on { border-color: var(--el-color-primary); color: var(--el-color-primary); background: var(--el-color-primary-light-9); font-weight: 500; }
.mono { font-family: ui-monospace, "SF Mono", Menlo, monospace; font-size: 12px; }
.sub-cell { font-size: 12px; color: var(--el-text-color-secondary); margin-top: 2px; }
.muted { color: var(--el-text-color-secondary); font-size: 13px; }
.obj-name, .gone-tag { vertical-align: middle; } .gone-tag, .copy-btn { margin-left: 6px; }
.operation-audit :deep(.audit-row) { cursor: pointer; }
.audit-footer { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.drawer-loading { min-height: 160px; } .drawer-body { display: grid; gap: 14px; align-content: start; }
.audit-reason { background: var(--el-color-warning-light-9); color: var(--el-color-warning-dark-2); border-radius: 6px; padding: 8px 12px; font-size: 13px; }
.section-title { font-weight: 600; font-size: 13px; color: var(--el-text-color-primary); margin-top: 2px; }
.raw-header { display: flex; align-items: center; justify-content: space-between; }
.diff-old { color: var(--el-color-danger); text-decoration: line-through; } .diff-new { color: var(--el-color-success); }
.audit-json { margin: 0; padding: 10px 12px; background: var(--el-fill-color-light); border-radius: 6px; font-family: ui-monospace, "SF Mono", Menlo, monospace; font-size: 12px; overflow: auto; max-height: 320px; }
.export-body { display: grid; gap: 12px; font-size: 13px; }
.export-field { display: grid; grid-template-columns: 56px 1fr; gap: 8px; align-items: center; }
.export-field label { color: var(--el-text-color-secondary); }
</style>
