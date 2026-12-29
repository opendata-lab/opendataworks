<template>
  <div class="batch-wizard">
    <div class="steps" role="tablist">
      <span v-for="(label, idx) in STEP_LABELS" :key="label" class="step" :class="{ on: s.step === idx + 1, done: s.step > idx + 1 }">
        {{ idx + 1 }}. {{ label }}
      </span>
    </div>

    <template v-if="s.step === 1">
      <div class="row">
        <el-select v-model="s.sourceId" size="small" placeholder="源数据源" aria-label="源数据源" style="width: 220px" @change="onSourceChange">
          <el-option v-for="c in mysqlSources" :key="c.id" :label="sourceOptionLabel(c)" :value="c.id" />
        </el-select>
        <el-select v-model="s.sourceDb" size="small" placeholder="源库" aria-label="源库" :loading="s.sourceDbLoading" style="width: 160px" @change="onSourceDbChange">
          <el-option v-for="db in s.sourceDbs" :key="db" :label="db" :value="db" />
        </el-select>
        <el-input v-model.trim="s.sourceSearch" size="small" placeholder="筛选表名" aria-label="筛选表名" clearable style="width: 160px" />
        <el-button size="small" :disabled="!s.candidates.length" @click="s.pasteText = ''; s.pasteOpen = true">批量粘贴表名</el-button>
        <label class="chk muted"><input v-model="s.hideSynced" type="checkbox"> 隐藏已有同步节点的表</label>
        <span class="grow" />
        <span>已选 <b>{{ s.pickedIds.length }}</b> 张</span>
      </div>
      <div v-if="s.pasteNotice" class="note">{{ s.pasteNotice }}</div>
      <div v-loading="s.candidatesLoading" class="tbl">
        <table>
          <thead>
            <tr>
              <th style="width: 36px">
                <input type="checkbox" aria-label="全选" :checked="allVisibleSelected" :indeterminate.prop="someVisibleSelected" :disabled="!filteredCandidates.length" @change="toggleAllVisible($event.target.checked)">
              </th>
              <th>源表</th><th class="num">字段数</th><th>主键</th><th class="num">行数（估）</th><th>状态</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="c in filteredCandidates" :key="c.sourceTableId">
              <td><input type="checkbox" :aria-label="`选择 ${c.tableName}`" :checked="pickedSet.has(c.sourceTableId)" @change="toggleCandidate(c.sourceTableId, $event.target.checked)"></td>
              <td>{{ c.tableName }}<span v-if="c.tableComment" class="sub">{{ c.tableComment }}</span></td>
              <td class="num">{{ c.fieldCount }}</td>
              <td><template v-if="c.primaryKeys?.length">{{ c.primaryKeys.join(', ') }}</template><span v-else class="pill warn">无主键</span></td>
              <td class="num">{{ formatRows(c.rowCount) }}</td>
              <td>
                <span v-if="c.existingTasks?.length" class="pill dim">已有节点 {{ c.existingTasks[0].taskName }}{{ c.existingTasks.length > 1 ? ` 等 ${c.existingTasks.length} 个` : '' }}</span>
                <span v-else class="muted">未接入</span>
              </td>
            </tr>
            <tr v-if="!s.candidatesLoading && !filteredCandidates.length"><td colspan="6" class="empty muted">暂无可选源表</td></tr>
          </tbody>
        </table>
      </div>
    </template>

    <template v-if="s.step === 2">
      <div class="panel">
        <div class="field">
          <label class="req">目标数据源</label>
          <el-select v-model="s.targetSourceId" size="small" placeholder="目标数据源" aria-label="目标数据源" @change="onTargetSourceChange">
            <el-option v-for="t in dorisSources" :key="t.id" :label="`${t.clusterName}（Doris）`" :value="t.id" />
          </el-select>
        </div>
        <div class="field">
          <label class="req">目标库</label>
          <el-select v-model="s.targetDb" size="small" placeholder="目标库" aria-label="目标库" :loading="s.targetDbLoading" @change="clearTargetOverrides">
            <el-option v-for="db in s.targetDbs" :key="db" :label="db" :value="db" />
          </el-select>
        </div>
        <div class="field">
          <label class="req">目标表名</label>
          <el-input v-model="s.template" size="small" aria-label="目标表名模板" />
          <span class="hint">示例：{{ s.sourceDb }}.{{ sampleSourceName }} → <b>{{ sampleTargetName }}</b> · 目标表须已建并采集元数据</span>
        </div>
        <div class="field">
          <label class="req">默认写入方式</label>
          <el-select v-model="s.defaultMode" size="small" aria-label="默认写入方式">
            <el-option v-for="opt in writeModeOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
          </el-select>
          <span v-if="s.defaultMode === 'overwrite'" class="hint">
            按业务日期覆盖：目标分区列
            <el-input v-model.trim="s.partitionColumn" size="small" aria-label="分区列" style="width: 90px; margin-left: 6px" />
          </span>
        </div>
        <div class="field">
          <label>默认并行度</label>
          <el-select v-model="s.parallelism" size="small" aria-label="并行度" style="width: 120px">
            <el-option v-for="p in [1, 2, 4]" :key="p" :label="String(p)" :value="p" />
          </el-select>
        </div>
      </div>
    </template>

    <template v-if="s.step === 3">
      <div class="row">
        <div class="summary-chips">
          <button v-for="chip in STATUS_CHIPS" :key="chip.key" type="button" class="chip" :class="{ on: s.mapFilter === chip.key }" @click="s.mapFilter = chip.key">
            {{ chip.label }} {{ statusCounts[chip.key] }}
          </button>
        </div>
        <span class="grow" />
        <el-input v-model.trim="s.mapSearch" size="small" placeholder="搜索表名" aria-label="搜索表名" clearable style="width: 160px" />
        <el-button size="small" :loading="s.previewLoading" @click="runPreview()">重新检查</el-button>
      </div>
      <div v-loading="s.previewLoading" class="tbl">
        <table>
          <thead><tr><th style="width: 36px" /><th>源表</th><th>目标表</th><th>写入方式</th><th>节点名称</th><th>检查</th><th>操作</th></tr></thead>
          <tbody>
            <tr v-for="row in filteredPreviewRows" :key="row.sourceTableId">
              <td><input type="checkbox" :aria-label="`生成 ${row.sourceTable}`" :checked="row.selected" :disabled="row.status === 'block' || s.previewLoading" @change="onRowOverride(row.sourceTableId, 'selected', $event.target.checked, row.status === 'block')"></td>
              <td>{{ s.sourceDb }}.{{ row.sourceTable }}</td>
              <td>
                <el-select size="small" :model-value="row.targetTableId" :placeholder="row.targetTable || '选择目标表'" aria-label="目标表" style="width: 190px" @update:model-value="v => onRowOverride(row.sourceTableId, 'targetTableId', v)">
                  <el-option v-for="t in s.preview?.targets || []" :key="t.targetTableId" :label="t.tableName" :value="t.targetTableId" />
                </el-select>
              </td>
              <td>
                <el-select size="small" :model-value="row.mode" aria-label="写入方式" style="width: 150px" @update:model-value="v => onRowOverride(row.sourceTableId, 'mode', v)">
                  <el-option v-for="opt in writeModeOptions" :key="opt.value" :label="opt.label" :value="opt.value" />
                </el-select>
              </td>
              <td class="mono">{{ row.taskName || '—' }}</td>
              <td class="reason-cell"><span class="pill" :class="row.status === 'ok' ? 'ok' : row.status === 'warn' ? 'warn' : 'bad'">{{ row.reason }}</span></td>
              <td><button type="button" class="link" @click="s.fieldDrawerRow = row">字段对比</button></td>
            </tr>
            <tr v-if="!s.previewLoading && !filteredPreviewRows.length"><td colspan="7" class="empty muted">无匹配映射行</td></tr>
          </tbody>
        </table>
      </div>
    </template>

    <template v-if="s.step === 4">
      <div class="panel">
        <div class="field">
          <label class="req">放进工作流</label>
          <el-select v-model="s.workflowChoice" size="small" aria-label="放进工作流" :loading="s.step4OptionsLoading" @change="onWorkflowChoiceChange">
            <el-option v-for="wf in s.workflowOptions" :key="wf.id" :label="`${wf.workflowName}（已有）`" :value="`existing:${wf.id}`" />
            <el-option label="新建工作流…" value="new" />
            <el-option label="先不放进工作流" value="none" />
          </el-select>
          <el-input v-if="s.workflowChoice === 'new'" v-model.trim="s.newWorkflowName" size="small" class="hint-input" placeholder="输入新工作流名称" aria-label="新工作流名称" maxlength="100" @change="runPreview()" />
        </div>
        <div class="field">
          <label>负责人</label>
          <el-select v-model="s.ownerUserId" size="small" aria-label="负责人" :loading="s.step4OptionsLoading" @change="runPreview()">
            <el-option v-for="o in s.ownerOptions" :key="o.id" :label="o.displayName" :value="o.id" />
          </el-select>
        </div>
      </div>
      <div v-if="s.previewError" class="note">{{ s.previewError }}</div>
      <div v-else-if="s.preview" class="okbox">{{ step4Summary }}</div>
    </template>

    <template v-if="s.step === 5 && s.result">
      <div class="okbox">已生成 {{ s.result.created.length }} 个同步节点{{ s.result.workflowId ? `，放进工作流 ${resultWorkflowLabel}` : '' }}。</div>
      <div class="tbl">
        <table>
          <thead><tr><th>源表</th><th>节点</th><th>结果</th></tr></thead>
          <tbody>
            <tr v-for="item in s.resultRows" :key="`${item.sourceTableId}-${item.taskId || 'skip'}`">
              <td>{{ s.sourceDb }}.{{ item.sourceTable }}</td>
              <td>
                <button v-if="item.taskId" type="button" class="link" @click="navigate('TASK', item.taskId)">{{ item.taskName }}</button>
                <span v-else class="muted">—</span>
              </td>
              <td>
                <span v-if="item.taskId" class="pill ok">{{ item.reason || '已生成' }}</span>
                <span v-else class="pill dim">跳过：{{ item.reason }}</span>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
    </template>

    <div class="row">
      <span class="grow" />
      <template v-if="s.step === 5">
        <el-button size="small" @click="emit('close', true)">返回列表</el-button>
        <el-button size="small" @click="startAgain">继续批量接入</el-button>
        <el-button v-if="s.result?.workflowId" type="primary" size="small" @click="navigate('WORKFLOW', s.result.workflowId)">去工作流发布</el-button>
      </template>
      <template v-else>
        <el-button v-if="s.step === 1" size="small" @click="emit('close', false)">取消</el-button>
        <el-button v-else size="small" :disabled="s.submitting" @click="s.step -= 1">上一步</el-button>
        <el-button v-if="s.step === 1" type="primary" size="small" :disabled="!s.pickedIds.length" @click="enterStep2">下一步</el-button>
        <el-button v-else-if="s.step === 2" type="primary" size="small" :loading="s.previewLoading" :disabled="!canPreview" @click="enterStep3">下一步</el-button>
        <el-button v-else-if="s.step === 3" type="primary" size="small" :disabled="!selectedCount || s.previewLoading" @click="enterStep4">下一步</el-button>
        <el-button v-else-if="s.step === 4" type="primary" size="small" :loading="s.submitting" :disabled="s.submitting || s.previewLoading || !canGenerate" @click="submitGenerate">
          生成 {{ s.preview?.selectedCount || 0 }} 个节点
        </el-button>
      </template>
    </div>

    <el-dialog v-model="s.pasteOpen" title="批量粘贴表名" width="460px">
      <el-input v-model="s.pasteText" type="textarea" :rows="6" placeholder="每行一个或用逗号分隔" />
      <div class="muted" style="margin-top: 6px; font-size: 12px">每行一个或用逗号分隔。</div>
      <template #footer>
        <el-button @click="s.pasteOpen = false">取消</el-button>
        <el-button type="primary" @click="applyPaste">勾选</el-button>
      </template>
    </el-dialog>

    <BatchSyncFieldDrawer :row="s.fieldDrawerRow" :source-db="s.sourceDb" @close="s.fieldDrawerRow = null" />
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { dorisClusterApi } from '@/api/doris'
import { getAvailableWriteModes, isAllowedSyncDirection } from '@/components/batchSyncDefinition'
import { objectLocation } from '@/utils/objectLocation'
import { useDevelopment } from '@/views/spaces/development'
import BatchSyncFieldDrawer from './BatchSyncFieldDrawer.vue'

const emit = defineEmits(['close'])
const router = useRouter()
const dev = useDevelopment()

const STEP_LABELS = ['选源表', '目标与默认规则', '预览映射', '生成']
const STATUS_CHIPS = [{ key: 'all', label: '全部' }, { key: 'ok', label: '可以生成' }, { key: 'warn', label: '有警告' }, { key: 'block', label: '有问题' }]
const MODE_LABELS = { overwrite: '按业务日期覆盖', append: '按主键更新' }
const writeModeOptions = ['overwrite', 'append'].filter(m => getAvailableWriteModes('DORIS').includes(m)).map(value => ({ value, label: MODE_LABELS[value] }))

const createState = () => ({
  step: 1, datasources: [], sourceDbStatus: {}, sourceId: null, sourceDbs: [], sourceDbLoading: false, sourceDb: '',
  candidates: [], candidatesLoading: false, sourceSearch: '', hideSynced: false, pickedIds: [], pasteOpen: false, pasteText: '', pasteNotice: '',
  targetSourceId: null, targetDbs: [], targetDbLoading: false, targetDb: '', template: 'ods_{源库}_{源表}', defaultMode: 'overwrite', partitionColumn: 'dt', parallelism: 1,
  overrides: {}, preview: null, previewLoading: false, previewError: '', mapFilter: 'all', mapSearch: '', fieldDrawerRow: null,
  workflowOptions: [], ownerOptions: [], step4OptionsLoaded: false, step4OptionsLoading: false, workflowChoice: 'none', newWorkflowName: '', ownerUserId: null,
  submitting: false, result: null, resultRows: []
})
const s = reactive(createState())
let seq = { srcDb: 0, cand: 0, tgtDb: 0, prev: 0 }

const spaceId = computed(() => dev.space?.id)
const batchCap = c => c?.typeDefinition?.capabilities?.batchSync?.supported !== false
const mysqlSources = computed(() => s.datasources.filter(c => String(c.sourceType || '').toUpperCase() === 'MYSQL' && isAllowedSyncDirection(c.sourceType, 'DORIS') && batchCap(c)))
const dorisSources = computed(() => s.datasources.filter(c => String(c.sourceType || '').toUpperCase() === 'DORIS' && isAllowedSyncDirection('MYSQL', c.sourceType) && batchCap(c)))
const sourceOptionLabel = c => `${c.clusterName}（MySQL）${s.sourceDbStatus[c.id] === 'ok' ? ' · 连接正常' : s.sourceDbStatus[c.id] === 'error' ? ' · 连接失败' : ''}`

const pickedSet = computed(() => new Set(s.pickedIds))
const filteredCandidates = computed(() => {
  const kw = s.sourceSearch.toLowerCase()
  return s.candidates.filter(c => (!s.hideSynced || !c.existingTasks?.length) && (!kw || c.tableName.toLowerCase().includes(kw) || String(c.tableComment || '').toLowerCase().includes(kw)))
})
const allVisibleSelected = computed(() => filteredCandidates.value.length > 0 && filteredCandidates.value.every(c => pickedSet.value.has(c.sourceTableId)))
const someVisibleSelected = computed(() => filteredCandidates.value.some(c => pickedSet.value.has(c.sourceTableId)) && !allVisibleSelected.value)
const sampleSourceName = computed(() => (s.candidates.find(c => pickedSet.value.has(c.sourceTableId)) || s.candidates[0])?.tableName || 'orders')
const sampleTargetName = computed(() => (s.template || '').replaceAll('{源库}', s.sourceDb || '').replaceAll('{源表}', sampleSourceName.value))
const canPreview = computed(() => Boolean(s.sourceId && s.sourceDb && s.targetSourceId && s.targetDb && s.template.trim() && s.pickedIds.length))

const statusCounts = computed(() => {
  const rows = s.preview?.rows || []
  return { all: rows.length, ok: rows.filter(r => r.status === 'ok').length, warn: rows.filter(r => r.status === 'warn').length, block: rows.filter(r => r.status === 'block').length }
})
const filteredPreviewRows = computed(() => {
  const kw = s.mapSearch.toLowerCase()
  return (s.preview?.rows || []).filter(r => (s.mapFilter === 'all' || r.status === s.mapFilter) && (!kw || [r.sourceTable, r.targetTable, r.taskName].some(v => String(v || '').toLowerCase().includes(kw))))
})
const selectedCount = computed(() => (s.preview?.rows || []).filter(r => r.selected).length)
const resolvedWorkflowId = computed(() => (s.workflowChoice.startsWith('existing:') ? Number(s.workflowChoice.slice(9)) : null))
const resolvedNewWorkflowName = computed(() => (s.workflowChoice === 'new' && s.newWorkflowName.trim() ? s.newWorkflowName.trim() : null))
const canGenerate = computed(() => Boolean(s.preview && !s.previewError && s.preview.selectedCount > 0 && (s.workflowChoice !== 'new' || s.newWorkflowName.trim())))
const step4Summary = computed(() => {
  if (!s.preview) return ''
  const skip = s.preview.skippedCount || 0
  const allBlocked = skip > 0 && (s.preview.rows || []).filter(r => !r.selected).every(r => r.status === 'block')
  return `将生成 ${s.preview.selectedCount} 个同步节点${skip ? `，跳过 ${skip} 张${allBlocked ? '有问题的' : ''}表` : ''}。每个节点写一条血缘。${s.preview.publishHint || ''}`
})
const resultWorkflowLabel = computed(() => {
  if (!s.result?.workflowId) return ''
  if (s.workflowChoice === 'new' && s.newWorkflowName.trim()) return s.newWorkflowName.trim()
  return s.workflowOptions.find(w => Number(w.id) === Number(s.result.workflowId))?.workflowName || `#${s.result.workflowId}`
})

const formatRows = n => (n == null || !Number.isFinite(Number(n)) ? '—' : Number(n) >= 10000 ? `${Math.round(Number(n) / 10000)} 万` : Number(n).toLocaleString())
const syncPickedOrder = next => { s.pickedIds = s.candidates.map(c => c.sourceTableId).filter(id => next.has(id)) }
const toggleCandidate = (id, checked) => { const next = new Set(s.pickedIds); checked ? next.add(id) : next.delete(id); syncPickedOrder(next) }
const toggleAllVisible = checked => { const next = new Set(s.pickedIds); filteredCandidates.value.forEach(c => (checked ? next.add(c.sourceTableId) : next.delete(c.sourceTableId))); syncPickedOrder(next) }
const clearTargetOverrides = () => { Object.values(s.overrides).forEach(ov => { delete ov.targetTableId }) }

const applyPaste = () => {
  const tokens = [...new Set(s.pasteText.split(/[\r\n,，]+/).map(v => v.trim()).filter(Boolean))]
  const byName = new Map()
  s.candidates.forEach(c => { byName.set(c.tableName.toLowerCase(), c.sourceTableId); if (s.sourceDb) byName.set(`${s.sourceDb}.${c.tableName}`.toLowerCase(), c.sourceTableId) })
  const next = new Set(s.pickedIds), missed = []
  let matched = 0
  tokens.forEach(tok => { const id = byName.get(tok.toLowerCase()); if (id !== undefined) { next.add(id); matched += 1 } else missed.push(tok) })
  syncPickedOrder(next)
  s.pasteOpen = false
  s.pasteNotice = missed.length ? `已勾选 ${matched} 张；未找到：${missed.join('、')}` : ''
  missed.length ? ElMessage.warning(s.pasteNotice) : ElMessage.success(`已勾选 ${matched} 张`)
}

const loadDatasources = async () => {
  try {
    const list = await dorisClusterApi.list()
    s.datasources = Array.isArray(list) ? list : []
    if (!s.sourceId && mysqlSources.value.length) { s.sourceId = mysqlSources.value[0].id; await onSourceChange() }
  } catch { s.datasources = [] }
}
const onSourceChange = async () => {
  const cur = ++seq.srcDb
  Object.assign(s, { sourceDb: '', sourceDbs: [], candidates: [], pickedIds: [], pasteNotice: '', overrides: {}, preview: null })
  if (!s.sourceId) return
  s.sourceDbLoading = true
  try {
    const dbs = await dorisClusterApi.getDatabases(s.sourceId)
    if (cur !== seq.srcDb) return
    s.sourceDbStatus[s.sourceId] = 'ok'
    s.sourceDbs = Array.isArray(dbs) ? dbs : []
    if (s.sourceDbs.length) { s.sourceDb = s.sourceDbs[0]; await onSourceDbChange() }
  } catch { if (cur === seq.srcDb) s.sourceDbStatus[s.sourceId] = 'error' }
  finally { if (cur === seq.srcDb) s.sourceDbLoading = false }
}
const onSourceDbChange = async () => {
  const cur = ++seq.cand
  Object.assign(s, { candidates: [], pickedIds: [], pasteNotice: '', overrides: {}, preview: null })
  if (!s.sourceId || !s.sourceDb) return
  s.candidatesLoading = true
  try {
    const res = await dev.taskApi.batchSyncCandidates({ sourceId: s.sourceId, db: s.sourceDb })
    if (cur === seq.cand) s.candidates = Array.isArray(res) ? res : []
  } finally { if (cur === seq.cand) s.candidatesLoading = false }
}
const onTargetSourceChange = async () => {
  const cur = ++seq.tgtDb
  clearTargetOverrides()
  Object.assign(s, { targetDb: '', targetDbs: [] })
  if (!s.targetSourceId) return
  s.targetDbLoading = true
  try {
    const dbs = await dorisClusterApi.getDatabases(s.targetSourceId)
    if (cur !== seq.tgtDb) return
    s.targetDbs = Array.isArray(dbs) ? dbs : []
    if (s.targetDbs.length) s.targetDb = s.targetDbs[0]
  } finally { if (cur === seq.tgtDb) s.targetDbLoading = false }
}

const enterStep2 = async () => {
  s.step = 2
  if (!s.targetSourceId && dorisSources.value.length) { s.targetSourceId = dorisSources.value[0].id; await onTargetSourceChange() }
}
const buildRequestPayload = (forGenerate = false) => {
  const rows = forGenerate && s.preview?.rows
    ? s.preview.rows.map(r => ({ sourceTableId: r.sourceTableId, targetTableId: s.overrides[r.sourceTableId]?.targetTableId ?? null, mode: s.overrides[r.sourceTableId]?.mode ?? null, selected: Boolean(r.selected) }))
    : s.pickedIds.map(id => {
        const ov = s.overrides[id] || {}, row = { sourceTableId: id }
        if (ov.targetTableId !== undefined) row.targetTableId = ov.targetTableId
        if (ov.mode !== undefined) row.mode = ov.mode
        if (ov.selected !== undefined) row.selected = ov.selected
        return row
      })
  const payload = {
    sourceId: s.sourceId, db: s.sourceDb, targetSourceId: s.targetSourceId, targetDb: s.targetDb,
    template: s.template.trim(), mode: s.defaultMode, partitionColumn: s.defaultMode === 'overwrite' ? s.partitionColumn.trim() : null,
    parallelism: s.parallelism, rows, workflowId: resolvedWorkflowId.value, newWorkflowName: resolvedNewWorkflowName.value, ownerUserId: s.ownerUserId
  }
  if (forGenerate) payload.confirmed = s.preview
  return payload
}
const runPreview = async () => {
  const cur = ++seq.prev
  s.previewLoading = true; s.previewError = ''
  try {
    const res = await dev.taskApi.batchSyncPreview(buildRequestPayload(false))
    if (cur !== seq.prev) return false
    s.preview = res
    if (s.ownerUserId == null && res?.ownerUserId != null) s.ownerUserId = res.ownerUserId
    return true
  } catch (err) {
    if (cur === seq.prev) s.previewError = err?.message || '预览失败'
    return false
  } finally { if (cur === seq.prev) s.previewLoading = false }
}
const enterStep3 = async () => { if (await runPreview()) s.step = 3 }
const onRowOverride = async (id, key, val, blocked = false) => {
  if (blocked) return
  s.overrides[id] = { ...(s.overrides[id] || {}), [key]: val }
  await runPreview()
}
const enterStep4 = async () => {
  s.step = 4
  if (!s.step4OptionsLoaded) {
    s.step4OptionsLoading = true
    try {
      const [wfRes, owners] = await Promise.all([dev.workflowApi.list({ pageNum: 1, pageSize: 200 }), dev.workflowApi.ownerOptions()])
      s.workflowOptions = wfRes?.records || []
      s.ownerOptions = Array.isArray(owners) ? owners : []
      s.step4OptionsLoaded = true
    } finally { s.step4OptionsLoading = false }
  }
  await runPreview()
}
const onWorkflowChoiceChange = async () => {
  if (s.workflowChoice !== 'new') s.newWorkflowName = ''
  if (s.workflowChoice !== 'new' || s.newWorkflowName.trim()) await runPreview()
}
const submitGenerate = async () => {
  if (s.submitting || s.previewLoading || !canGenerate.value) return
  s.submitting = true
  try {
    if (s.workflowChoice === 'new' && s.preview?.newWorkflowName !== resolvedNewWorkflowName.value) {
      if (!(await runPreview()) || !canGenerate.value) return
    }
    const res = await dev.taskApi.batchSyncGenerate(buildRequestPayload(true))
    const byId = new Map([...(res.created || []), ...(res.skipped || [])].map(item => [item.sourceTableId, item]))
    const ordered = []
    ;(s.preview?.rows || []).forEach(r => { if (byId.has(r.sourceTableId)) { ordered.push(byId.get(r.sourceTableId)); byId.delete(r.sourceTableId) } })
    byId.forEach(item => ordered.push(item))
    Object.assign(s, { result: res, resultRows: ordered, step: 5 })
  } catch (err) {
    const msg = String(err?.message || '')
    if (msg.includes('重新预览') || msg.includes('重新检查')) { s.step = 3; await runPreview() }
  } finally { s.submitting = false }
}
const navigate = (type, id) => { const loc = objectLocation({ type, id, spaceId: spaceId.value }); if (loc) router.push(loc) }
const startAgain = async () => {
  Object.assign(s, { step: 1, pickedIds: [], pasteNotice: '', overrides: {}, preview: null, previewError: '', mapFilter: 'all', mapSearch: '', result: null, resultRows: [] })
  await onSourceDbChange()
}

watch(spaceId, (next, prev) => {
  if (next !== prev) {
    seq = { srcDb: seq.srcDb + 1, cand: seq.cand + 1, tgtDb: seq.tgtDb + 1, prev: seq.prev + 1 }
    Object.assign(s, createState())
    loadDatasources()
  }
})
onMounted(loadDatasources)
</script>

<style scoped>
.batch-wizard { display: grid; gap: 12px; font-size: 13px; color: #1f2a37; }
.steps { display: flex; flex-wrap: wrap; }
.step { padding: 7px 16px; border: 1px solid #e2e8f0; background: #fff; color: #64748b; }
.step:first-child { border-radius: 6px 0 0 6px; }
.step:last-child { border-radius: 0 6px 6px 0; }
.step.on { background: #2c5282; color: #fff; border-color: #2c5282; }
.step.done { color: #15803d; }
.row { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.row .grow { flex: 1; }
.chk { display: inline-flex; align-items: center; gap: 4px; cursor: pointer; }
.panel { max-width: 680px; background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 14px; display: grid; gap: 10px; }
.field { display: grid; grid-template-columns: 104px 1fr; gap: 6px 10px; align-items: center; }
.field > label { color: #64748b; }
.field .req::before { content: '* '; color: #b91c1c; }
.field .hint, .field .hint-input { grid-column: 2; font-size: 12px; color: #64748b; }
.summary-chips { display: flex; gap: 6px; flex-wrap: wrap; }
.chip { border: 1px solid #e2e8f0; background: #fff; color: #1f2a37; border-radius: 14px; padding: 3px 11px; font-size: 12px; cursor: pointer; }
.chip.on { border-color: #2c5282; color: #2c5282; background: #e8eff8; }
.tbl { overflow-x: auto; background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; }
table { width: 100%; border-collapse: collapse; font-size: 13px; }
th, td { text-align: left; padding: 8px 11px; border-bottom: 1px solid #e2e8f0; white-space: nowrap; vertical-align: middle; }
th { color: #64748b; font-weight: 500; font-size: 12px; background: #f1f5f9; }
tr:last-child td { border-bottom: 0; }
.sub { display: block; font-size: 12px; color: #64748b; margin-top: 2px; }
.reason-cell { white-space: normal; min-width: 180px; max-width: 280px; }
.num { font-variant-numeric: tabular-nums; text-align: right; }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; }
.muted { color: #64748b; }
.empty { text-align: center; padding: 20px; }
.link { color: #2c5282; cursor: pointer; background: none; border: 0; font: inherit; padding: 0; }
.pill { display: inline-block; font-size: 11px; padding: 1px 7px; border-radius: 10px; line-height: 17px; }
.pill.ok { color: #15803d; background: #e7f5ec; }
.pill.warn { color: #9a5b00; background: #fdf3e1; }
.pill.bad { color: #b91c1c; background: #fdecec; }
.pill.dim { color: #64748b; background: #f1f5f9; }
.okbox { background: #e7f5ec; color: #15803d; border-radius: 6px; padding: 8px 12px; }
.note { background: #fdf3e1; color: #9a5b00; border-radius: 6px; padding: 8px 12px; }
</style>
