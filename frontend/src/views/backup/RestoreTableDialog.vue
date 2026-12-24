<template>
  <el-dialog :model-value="modelValue" width="620px" data-testid="restore-dialog" @update:model-value="v => emit('update:modelValue', v)">
    <template #header>
      <div class="title">恢复表</div>
      <div v-if="from" class="sub" data-testid="restore-from">把 {{ from.dbName }} 库中的一张表恢复到 {{ when(from.backupAt) }} 这次备份时的状态（原表存在时先重命名为 _bak 保留）</div>
      <div v-else class="sub">按原表名原地恢复（原表存在时先重命名为 _bak 保留，再回放全量与增量备份）</div>
    </template>

    <el-form label-position="top" v-loading="loading">
      <el-form-item label="选择要恢复的表" required>
        <el-select v-model="tableKey" filterable placeholder="选择表" style="width: 100%" data-testid="restore-table" @change="onTableChange">
          <el-option v-for="t in shownTables" :key="keyOf(t)" :value="keyOf(t)" :label="`${t.dbName}.${t.tableName}${t.exists ? '' : '（表已删除）'}`" />
        </el-select>
      </el-form-item>

      <el-form-item v-if="recycle?.available && !from" label="恢复方式">
        <el-radio-group v-model="mode" class="modes" data-testid="restore-mode" @change="refreshPreview">
          <el-radio value="RECOVER" border class="mode">
            <b>直接找回原表（数据完整，无需备份）</b> <el-tag size="small" type="success">推荐</el-tag>
            <div class="hint">该表仍在 Doris 回收站保留期内{{ recycleLeft }}，可直接无损找回删除前的全部数据。</div>
          </el-radio>
          <el-radio value="RESTORE" border class="mode">
            <b>从历史备份恢复原表</b>
            <div class="hint">选择保留期内的某一次备份，按原表名回放到那次备份时的状态。</div>
          </el-radio>
        </el-radio-group>
      </el-form-item>

      <el-form-item v-if="selected && mode === 'RESTORE' && from" label="恢复到">
        <div data-testid="restore-from-point"><b>{{ when(from.backupAt) }}</b> 这次备份<span v-if="pointId" class="muted">　{{ size(points.find(p => p.runId === pointId)?.restoreBytes) }}</span></div>
        <div v-if="!selected.exists && recycle?.available" class="muted" data-testid="restore-from-recycle">这张表还在 Doris 回收站{{ recycleLeft }}。想要删除前的全部数据（含这次备份之后写入的），请关闭后用右上角「恢复表」直接找回。</div>
        <div v-if="!pointId" class="muted" data-testid="restore-from-missing">这张表不能恢复到这次备份：已过保留期，或这张表到这次备份为止没有完整的备份链</div>
      </el-form-item>

      <el-form-item v-if="selected && mode === 'RESTORE' && !from" required>
        <template #label>选择要恢复到的那次备份 <span class="muted">（保留期内共 {{ points.length }} 次）</span></template>
        <el-radio-group v-model="pointId" class="dates" data-testid="restore-points" @change="refreshPreview">
          <el-radio v-for="p in points" :key="p.runId" :value="p.runId" border class="date">
            {{ when(p.backupAt) }} 的备份 <span class="muted">{{ p.runType === 'FULL' ? '全量' : '增量' }}</span> <span class="muted size">{{ size(p.restoreBytes) }}</span>
          </el-radio>
        </el-radio-group>
        <div v-if="!points.length" class="muted">这张表在保留期内没有可恢复的备份</div>
      </el-form-item>

      <template v-if="preview">
        <el-alert v-for="b in preview.blockers" :key="b" type="error" :title="b" :closable="false" show-icon class="gap" data-testid="restore-blocker" />
        <div v-if="mode === 'RESTORE' && preview.availableAfterPct != null && !capacityBlocked" class="box ok" data-testid="restore-capacity">
          集群空间检查通过：预计占用 <b>{{ size(preview.restoreBytes) }}</b>，恢复后剩余约 {{ preview.availableAfterPct }}%，高于 20% 阈值。
        </div>
        <div v-if="preview.workflows.length" class="box" data-testid="restore-workflows">
          <div v-for="(w, i) in preview.workflows" :key="i">
            <b>{{ w.workflowName }}</b>
            <span v-if="w.writers.length">　写入：{{ w.writers.join('、') }}</span>
            <span v-if="w.readers.length">　读取：{{ w.readers.join('、') }}</span>
            <span v-if="!w.scheduleOnline" class="muted">　（定时调度未启用，保持不变）</span>
          </div>
          <div class="muted">恢复期间将自动暂停以上工作流的定时调度，完成后自动恢复；期间不能手动运行、补数或重跑。</div>
        </div>
        <div v-if="mode === 'RESTORE'" class="box warn" data-testid="restore-warning">
          恢复期间该表不可用，预计约 {{ preview.estimatedMinutes }} 分钟<template v-if="preview.backupTableName">；原表将保留为 <code>{{ preview.backupTableName }}</code>，核对后请及时删除</template>。
          <div class="muted">恢复失败时自动回滚到恢复前状态；原表已删除时保持调度暂停并通知管理员。</div>
        </div>
        <el-checkbox v-if="mode === 'RESTORE'" v-model="confirmed" data-testid="restore-confirm">我已知晓恢复期间该表不可用</el-checkbox>
        <div v-if="mode === 'RESTORE'"><el-button link type="primary" data-testid="restore-manual-link" @click="manual.visible = true">不能接受停用？查看手动恢复命令</el-button></div>
      </template>
    </el-form>

    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :disabled="!canSubmit" :loading="submitting" data-testid="restore-submit" @click="submit">
        {{ mode === 'RECOVER' ? '直接找回原表' : '开始恢复' }}
      </el-button>
    </template>

    <el-dialog v-model="manual.visible" title="手动恢复命令" width="640px" append-to-body data-testid="restore-manual">
      <p class="muted">平台不执行这些语句。请 DBA 用 Doris ADMIN 账号恢复到自选的库，逐条执行并等每步完成。</p>
      <el-input v-model="manual.targetDb" placeholder="目标库名，例如 sales_restore" data-testid="restore-manual-db">
        <template #append><el-button :loading="manual.loading" data-testid="restore-manual-generate" @click="generateManual">生成</el-button></template>
      </el-input>
      <el-input v-if="manual.sql" v-model="manual.sql" type="textarea" :rows="10" readonly class="gap" data-testid="restore-manual-sql" />
    </el-dialog>
  </el-dialog>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { spaceBackupApi } from '@/api/dataBackup'
import { fmtSize, fmtTime } from '@/components/backup/format'

const props = defineProps({
  modelValue: Boolean,
  spaceId: { type: String, required: true },
  // 从备份记录进入：{ clusterId, dbName, runId, backupAt }，只列这个库的表，固定恢复到这次备份
  from: { type: Object, default: null }
})
const emit = defineEmits(['update:modelValue', 'submitted'])

const loading = ref(false)
const submitting = ref(false)
const tables = ref([])
const tableKey = ref('')
const mode = ref('RESTORE')
const points = ref([])
const pointId = ref(null)
const preview = ref(null)
const recycle = ref(null)
const confirmed = ref(false)
const manual = reactive({ visible: false, targetDb: '', sql: '', loading: false })
// 选表和预检各用各的序号：选表里会调预检，共用一个会让选表的 loading 永远关不掉
let tableSeq = 0
let previewSeq = 0

const keyOf = t => `${t.clusterId}|${t.dbName}|${t.tableName}`
const shownTables = computed(() => props.from
  ? tables.value.filter(t => t.clusterId === props.from.clusterId && t.dbName === props.from.dbName)
  : tables.value)
const selected = computed(() => tables.value.find(t => keyOf(t) === tableKey.value) || null)
const size = b => fmtSize(b)
const when = t => (t ? fmtTime(t) : '')
const capacityBlocked = computed(() => (preview.value?.blockers || []).some(b => b.includes('剩余空间') || b.includes('磁盘')))
const recycleLeft = computed(() => {
  const s = recycle.value?.remainingSeconds
  return s == null ? '' : `（剩余约 ${Math.max(1, Math.round(s / 3600))} 小时）`
})
const request = () => selected.value && ({
  clusterId: selected.value.clusterId, dbName: selected.value.dbName, tableName: selected.value.tableName,
  targetRunId: mode.value === 'RESTORE' ? pointId.value || null : null, mode: mode.value, confirmed: confirmed.value
})
const canSubmit = computed(() => preview.value && !preview.value.blockers.length
  && (mode.value === 'RECOVER' || (pointId.value && confirmed.value)))

watch(() => props.modelValue, async open => {
  if (!open) return
  Object.assign(manual, { visible: false, targetDb: '', sql: '' })
  tableKey.value = ''; preview.value = null; recycle.value = null; points.value = []; pointId.value = null; confirmed.value = false
  loading.value = true
  try { tables.value = await spaceBackupApi.restoreTables(props.spaceId) || [] } finally { loading.value = false }
}, { immediate: true })

async function onTableChange() {
  const t = selected.value
  preview.value = null; pointId.value = null; confirmed.value = false; recycle.value = null
  if (!t) return
  const mine = ++tableSeq
  loading.value = true
  try {
    // 刚删、从没备份过的表没有可选的备份，只能直接找回
    const res = await spaceBackupApi.restorePoints(props.spaceId, { clusterId: t.clusterId, dbName: t.dbName, tableName: t.tableName },
      { errorNotification: 'silent' }).catch(() => null)
    if (mine !== tableSeq) return
    points.value = res?.points || []
    // 已删的表先看回收站：能找回就默认直接找回
    if (!t.exists) {
      const p = await spaceBackupApi.restorePreview(props.spaceId, { ...request(), mode: 'RECOVER', targetRunId: null })
      if (mine !== tableSeq) return
      recycle.value = p.recycle
    }
    // 从备份记录进来就是恢复到那次备份；回收站找回只在右上角「恢复表」里提供
    mode.value = recycle.value?.available && !props.from ? 'RECOVER' : 'RESTORE'
    if (mode.value === 'RESTORE' && points.value.length) {
      pointId.value = props.from ? (points.value.find(p => p.runId === props.from.runId)?.runId || null) : points.value[0].runId
    }
    await refreshPreview()
  } finally {
    if (mine === tableSeq) loading.value = false
  }
}

async function refreshPreview() {
  confirmed.value = false
  if (!selected.value || (mode.value === 'RESTORE' && !pointId.value)) { preview.value = null; return }
  const mine = ++previewSeq
  const res = await spaceBackupApi.restorePreview(props.spaceId, request())
  if (mine === previewSeq) preview.value = res
}

// 换了表、方式或备份点，之前生成的手动命令就不对了：清掉，正在生成的结果也丢弃
let manualSeq = 0
watch([tableKey, pointId, mode], () => { manual.sql = ''; manualSeq++ })

async function generateManual() {
  const mine = ++manualSeq
  manual.loading = true
  try {
    const sql = (await spaceBackupApi.manualSql(props.spaceId, request(), manual.targetDb.trim()))?.sql || ''
    if (mine === manualSeq) manual.sql = sql
  } finally { manual.loading = false }
}

async function submit() {
  submitting.value = true
  try {
    await spaceBackupApi.restore(props.spaceId, request())
    ElMessage.success(mode.value === 'RECOVER' ? '已开始找回，可在备份记录里查看进度' : '已开始恢复，可在备份记录里查看进度')
    emit('submitted')
    emit('update:modelValue', false)
  } finally {
    submitting.value = false
  }
}
</script>

<style scoped>
.title { font-size: 16px; font-weight: 600; }
.sub, .muted, .hint { color: var(--el-text-color-secondary); font-size: 12px; }
.dates, .modes { display: flex; flex-direction: column; align-items: stretch; gap: 8px; width: 100%; }
.date, .mode { margin: 0 !important; width: 100%; height: auto; padding: 10px 12px; white-space: normal; }
.size { float: right; }
.box { border: 1px solid var(--el-border-color-lighter); border-radius: 6px; padding: 10px 12px; margin: 8px 0; font-size: 13px; line-height: 1.7; }
.box.ok { background: var(--el-fill-color-light); }
.box.warn { background: var(--el-color-warning-light-9); border-color: var(--el-color-warning-light-7); }
.gap { margin-top: 8px; }
code { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; }
</style>
