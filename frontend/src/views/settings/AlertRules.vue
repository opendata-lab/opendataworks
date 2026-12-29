<template>
  <div class="alert-rules">
    <div class="subtabs" role="tablist">
      <button v-for="[k, l] in SUBTABS" :key="k" type="button" role="tab" :aria-selected="tab === k" :class="['subtab', { on: tab === k }]" :data-testid="`subtab-${k}`" @click="tab = k">{{ l }}</button>
    </div>

    <template v-if="tab === 'rules'">
      <el-alert v-if="channelsLoaded && !channels.length" type="warning" :closable="false" show-icon title="当前空间暂无可用告警通道，请联系平台管理员授权。" data-testid="no-channels-alert" />
      <div class="toolbar"><span class="grow" /><el-button type="primary" data-testid="add-rule-btn" @click="openRuleDrawer(null)">新建规则</el-button></div>

      <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon>
        <el-button text type="primary" @click="loadAll">重试</el-button>
      </el-alert>

      <el-table v-else v-loading="loading" :data="rules" border empty-text="暂无告警规则" style="width: 100%">
        <el-table-column label="规则" min-width="210">
          <template #default="{ row }">
            <div><span>{{ row.name }}</span><el-tag v-if="row.defaultKey" type="info" size="small" class="ml-6">默认</el-tag></div>
            <div class="sub">{{ formatCategories(row) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="范围" min-width="150"><template #default="{ row }">{{ formatRange(row) }}</template></el-table-column>
        <el-table-column label="发送到" min-width="220">
          <template #default="{ row }">
            <div class="tags">
              <el-tag type="info" size="small">{{ row.recipient || recipientFor(row.categories?.[0]) }}（站内）</el-tag>
              <el-tag v-for="cid in row.channelIds || []" :key="cid" type="success" size="small">{{ channelName(cid) }}</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="防刷屏" min-width="170"><template #default="{ row }"><span class="muted">{{ intervalLabel(row.intervalType) }}</span></template></el-table-column>
        <el-table-column label="近 7 天 触发 / 抑制" width="146" align="right"><template #default="{ row }"><span class="num">{{ row.triggered7d || 0 }} / {{ row.suppressed7d || 0 }}</span></template></el-table-column>
        <el-table-column label="启用" width="76"><template #default="{ row }"><el-switch :model-value="row.enabled" :loading="togglingKey === ruleKey(row)" @change="val => toggleRule(row, val)" /></template></el-table-column>
        <el-table-column label="操作" width="124">
          <template #default="{ row }">
            <el-button link type="primary" data-testid="edit-rule-btn" @click="openRuleDrawer(row)">编辑</el-button>
            <el-button v-if="!row.defaultKey" link type="danger" data-testid="delete-rule-btn" @click="removeRule(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </template>

    <AlertDeliveryList v-else mode="space" :space-id="spaceId" />

    <el-drawer v-model="drawerVisible" :title="form.key ? '编辑告警规则' : '新建告警规则'" size="min(640px, 100%)" data-testid="rule-drawer">
      <el-form label-width="96px" @submit.prevent="saveRule">
        <div class="group-title">1. 基本信息</div>
        <el-form-item label="规则名称" required><el-input v-model.trim="form.name" maxlength="128" data-testid="rule-name" /></el-form-item>

        <div class="group-title">2. 监控什么</div>
        <el-form-item label="消息类别" required>
          <el-select v-model="form.category" :disabled="Boolean(form.defaultKey)" data-testid="rule-category" style="width: 100%" @change="onCategoryChange">
            <el-option v-if="form.defaultKey === 'SOURCE'" value="SOURCE" label="元数据采集失败、数据源调度同步失败" />
            <el-option v-for="[k, l] in SPACE_CATEGORIES" :key="k" :value="k" :label="l" />
          </el-select>
        </el-form-item>
        <el-form-item label="范围">
          <el-select v-model="form.rangeType" data-testid="rule-range" style="width: 100%" @change="onRangeChange">
            <el-option value="ALL" label="本空间全部" />
            <el-option value="OBJECT" :label="objectRangeLabel" />
            <el-option v-if="supportsOwner" value="OWNER" label="指定负责人的" />
          </el-select>
          <el-select v-if="form.rangeType === 'OBJECT'" v-model="form.objectIds" multiple filterable placeholder="选择对象" data-testid="rule-objects" style="width: 100%; margin-top: 8px">
            <el-option v-for="opt in objectOptions" :key="opt.id" :value="opt.id" :label="opt.name" />
          </el-select>
          <el-select v-if="form.rangeType === 'OWNER'" v-model="form.ownerIds" multiple filterable placeholder="选择负责人" data-testid="rule-owners" style="width: 100%; margin-top: 8px">
            <el-option v-for="opt in ownerOptions" :key="opt.id" :value="opt.id" :label="opt.displayName" />
          </el-select>
        </el-form-item>
        <el-form-item label="质量规则">
          <el-select v-model="form.severity" :disabled="primaryCategory !== 'QUALITY'" data-testid="rule-severity" style="width: 100%">
            <el-option value="ALL" label="强规则和弱规则" /><el-option value="STRONG" label="仅强规则" /><el-option value="WEAK" label="仅弱规则" />
          </el-select>
        </el-form-item>

        <div class="group-title">3. 发给谁</div>
        <el-form-item label="站内消息"><el-checkbox :model-value="true" disabled>{{ recipientFor(primaryCategory) }}（始终发送）</el-checkbox></el-form-item>
        <el-form-item label="群通道">
          <el-checkbox-group v-if="drawerChannels.length" v-model="form.channelIds" data-testid="rule-channels">
            <el-checkbox v-for="c in drawerChannels" :key="c.id" :label="c.id">{{ c.name }}</el-checkbox>
          </el-checkbox-group>
          <span v-else class="muted">暂无可用通道，请联系平台管理员授权</span>
        </el-form-item>
        <el-form-item label="下游负责人"><el-checkbox :model-value="primaryCategory === 'SCHEMA_CHANGED'" disabled data-testid="rule-downstream">同时通知下游表的负责人</el-checkbox></el-form-item>

        <div class="group-title">4. 防刷屏</div>
        <el-form-item label="最小间隔">
          <el-select v-model="form.intervalType" data-testid="rule-interval" style="width: 100%">
            <el-option v-for="[k, l] in intervalOptions" :key="k" :value="k" :label="l" />
          </el-select>
        </el-form-item>

        <el-alert v-if="testMessage" :type="testMessage.type" :title="testMessage.text" :closable="false" show-icon data-testid="rule-test-result" />
      </el-form>
      <template #footer>
        <div class="drawer-footer">
          <el-button :loading="testing" :disabled="!form.channelIds.length" data-testid="test-rule-btn" @click="testRule">用最近一次事件试发</el-button>
          <span class="grow" />
          <el-button @click="drawerVisible = false">取消</el-button>
          <el-button type="primary" :loading="saving" data-testid="save-rule-btn" @click="saveRule">保存</el-button>
        </div>
      </template>
    </el-drawer>
  </div>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { INTERVAL_LABELS, alertsApi, categoryLabel, formatReceipt, intervalLabel } from '@/api/alerts'
import { notifyError } from '@/utils/errorNotification'
import AlertDeliveryList from './AlertDeliveryList.vue'

const SUBTABS = [['rules', '告警规则'], ['log', '发送记录']]
const SPACE_CATEGORIES = [['RUN_FAILED', '工作流运行失败'], ['QUALITY', '数据质量异常'], ['SCHEMA_CHANGED', '表结构变化'], ['METADATA', '元数据采集失败'], ['SOURCE_SYNC', '数据源调度同步失败']]
const SEVERITY_LABELS = { STRONG: '强规则', WEAK: '弱规则' }

const props = defineProps({ spaceId: { type: [Number, String], required: true }, spaceName: { type: String, default: '' } })
const tab = ref('rules'), loading = ref(false), loadError = ref('')
const rules = ref([]), channels = ref([]), channelsLoaded = ref(false)
const togglingKey = ref(''), saving = ref(false), testing = ref(false), drawerVisible = ref(false), testMessage = ref(null)
const optionCache = reactive({ workflows: null, tables: null, sources: null, owners: null })
const form = reactive({ key: '', defaultKey: null, name: '', category: 'RUN_FAILED', rangeType: 'ALL', objectIds: [], ownerIds: [], severity: 'ALL', channelIds: [], intervalType: 'EVERY', enabled: true })
let loadSeq = 0

const ruleKey = row => row?.key || row?.defaultKey || String(row?.id || '')
const primaryCategory = computed(() => (form.category === 'SOURCE' ? 'METADATA' : form.category))
const supportsOwner = computed(() => primaryCategory.value === 'RUN_FAILED' || primaryCategory.value === 'QUALITY')
const supportsFirst = computed(() => primaryCategory.value === 'METADATA' || primaryCategory.value === 'SOURCE_SYNC')
const objectRangeLabel = computed(() => (primaryCategory.value === 'RUN_FAILED' ? '指定工作流' : primaryCategory.value === 'QUALITY' || primaryCategory.value === 'SCHEMA_CHANGED' ? '指定表' : '指定数据源'))
const intervalOptions = computed(() => (supportsFirst.value ? ['FIRST', 'EVERY', 'MIN30', 'HOUR2', 'DAILY'] : ['EVERY', 'MIN30', 'HOUR2', 'DAILY']).map(k => [k, INTERVAL_LABELS[k]]))
const objectOptions = computed(() => (primaryCategory.value === 'RUN_FAILED' ? optionCache.workflows : primaryCategory.value === 'QUALITY' || primaryCategory.value === 'SCHEMA_CHANGED' ? optionCache.tables : optionCache.sources) || [])
const ownerOptions = computed(() => optionCache.owners || [])
const drawerChannels = computed(() => {
  const known = new Set(channels.value.map(c => Number(c.id)))
  const extras = form.channelIds.filter(id => !known.has(Number(id))).map(id => ({ id, name: `通道 #${id}（已停用/未授权）` }))
  return [...channels.value, ...extras]
})

const recipientFor = cat => (cat === 'SCHEMA_CHANGED' ? '下游表负责人' : cat === 'METADATA' || cat === 'SOURCE_SYNC' ? '空间管理员' : cat === 'QUALITY' ? '负责人，无有效负责人时通知可见的空间管理员' : '工作流负责人')
const channelName = id => channels.value.find(c => Number(c.id) === Number(id))?.name || `通道 #${id}`
const formatCategories = row => {
  const cats = (row.categories || []).map(categoryLabel).join('、')
  return row.categories?.includes('QUALITY') && SEVERITY_LABELS[row.severity] ? `${cats} · ${SEVERITY_LABELS[row.severity]}` : cats || '—'
}
const formatRange = row => (row.rangeType === 'OBJECT' ? `指定对象（${row.objectIds?.length || 0}）` : row.rangeType === 'OWNER' ? `指定负责人（${row.ownerIds?.length || 0}）` : '本空间全部')

async function ensureRangeOptions() {
  const sid = props.spaceId; if (!sid) return
  if (form.rangeType === 'OBJECT') {
    if (primaryCategory.value === 'RUN_FAILED' && !optionCache.workflows) {
      optionCache.workflows = ((await alertsApi.listSpaceWorkflows(sid))?.records || []).map(w => ({ id: w.id, name: w.workflowName || `#${w.id}` }))
    } else if ((primaryCategory.value === 'QUALITY' || primaryCategory.value === 'SCHEMA_CHANGED') && !optionCache.tables) {
      optionCache.tables = ((await alertsApi.listSpaceTables(sid))?.records || []).map(t => ({ id: t.id, name: t.dbName ? `${t.dbName}.${t.tableName}` : t.tableName }))
    } else if (supportsFirst.value && !optionCache.sources) {
      optionCache.sources = ((await alertsApi.listSpaceDatasources(sid)) || []).map(s => ({ id: s.id, name: s.name }))
    }
  } else if (form.rangeType === 'OWNER' && !optionCache.owners) {
    optionCache.owners = (await alertsApi.listSpaceOwners(sid)) || []
  }
}

function onCategoryChange() {
  form.objectIds = []
  if (!supportsOwner.value && form.rangeType === 'OWNER') { form.rangeType = 'ALL'; form.ownerIds = [] }
  if (primaryCategory.value !== 'QUALITY') form.severity = 'ALL'
  if (!supportsFirst.value && form.intervalType === 'FIRST') form.intervalType = 'EVERY'
  void ensureRangeOptions()
}
function onRangeChange() {
  if (form.rangeType !== 'OBJECT') form.objectIds = []
  if (form.rangeType !== 'OWNER') form.ownerIds = []
  void ensureRangeOptions()
}

const buildDraft = () => ({
  name: form.name.trim(), categories: form.category === 'SOURCE' ? ['METADATA', 'SOURCE_SYNC'] : [form.category],
  rangeType: form.rangeType, objectIds: form.rangeType === 'OBJECT' ? form.objectIds : [], ownerIds: form.rangeType === 'OWNER' ? form.ownerIds : [],
  severity: primaryCategory.value === 'QUALITY' ? form.severity : 'ALL', channelIds: form.channelIds, intervalType: form.intervalType, enabled: form.enabled
})

async function loadAll() {
  if (!props.spaceId) return
  const seq = ++loadSeq; loading.value = true; loadError.value = ''
  try {
    const [ch, rs] = await Promise.all([alertsApi.listSpaceChannels(props.spaceId), alertsApi.listSpaceRules(props.spaceId)])
    if (seq !== loadSeq) return
    channels.value = Array.isArray(ch) ? ch : []; channelsLoaded.value = true
    rules.value = Array.isArray(rs) ? rs : []
  } catch (err) {
    if (seq !== loadSeq) return
    rules.value = []; loadError.value = err?.message || '加载失败，请重试。'
  } finally { if (seq === loadSeq) loading.value = false }
}

function openRuleDrawer(row) {
  testMessage.value = null
  Object.assign(form, row
    ? { key: ruleKey(row), defaultKey: row.defaultKey || null, name: row.name || '', category: row.defaultKey === 'SOURCE' ? 'SOURCE' : (row.categories?.[0] || 'RUN_FAILED'), rangeType: row.rangeType || 'ALL', objectIds: [...(row.objectIds || [])], ownerIds: [...(row.ownerIds || [])], severity: row.severity || 'ALL', channelIds: [...(row.channelIds || [])], intervalType: row.intervalType || 'EVERY', enabled: Boolean(row.enabled) }
    : { key: '', defaultKey: null, name: '', category: 'RUN_FAILED', rangeType: 'ALL', objectIds: [], ownerIds: [], severity: 'ALL', channelIds: [], intervalType: 'EVERY', enabled: true })
  drawerVisible.value = true; void ensureRangeOptions()
}

async function saveRule() {
  if (!form.name.trim()) return notifyError('请填写规则名称')
  if (form.rangeType === 'OBJECT' && !form.objectIds.length) return notifyError('请选择至少一个对象')
  if (form.rangeType === 'OWNER' && !form.ownerIds.length) return notifyError('请选择至少一位负责人')
  saving.value = true
  try {
    const draft = buildDraft()
    if (form.key) await alertsApi.updateSpaceRule(props.spaceId, form.key, draft)
    else await alertsApi.createSpaceRule(props.spaceId, draft)
    drawerVisible.value = false; ElMessage.success('规则已保存'); await loadAll()
  } catch (err) { notifyError(err) } finally { saving.value = false }
}

async function testRule() {
  if (!form.channelIds.length) return
  testing.value = true; testMessage.value = null
  try {
    const entries = Object.entries((await alertsApi.testSpaceRule(props.spaceId, buildDraft())) || {})
    const allOk = entries.length > 0 && entries.every(([, r]) => r?.success)
    testMessage.value = { type: allOk ? 'success' : 'warning', text: entries.map(([cid, r]) => `${channelName(cid)}：${r?.success ? '成功' : '失败'}（${formatReceipt(r)}）`).join('；') || '试发完成' }
  } catch (err) { testMessage.value = { type: 'warning', text: err?.message || '试发失败' } } finally { testing.value = false }
}

async function toggleRule(row, enabled) {
  const key = ruleKey(row); togglingKey.value = key
  try { await alertsApi.updateSpaceRule(props.spaceId, key, { enabled }); row.enabled = enabled; ElMessage.success(enabled ? '已启用' : '已停用') }
  catch (err) { notifyError(err) } finally { togglingKey.value = '' }
}

async function removeRule(row) {
  if (row.defaultKey) return
  try { await ElMessageBox.confirm(`确认删除告警规则「${row.name}」？`, '删除告警规则', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }) } catch { return }
  try { await alertsApi.deleteSpaceRule(props.spaceId, ruleKey(row)); ElMessage.success('已删除'); await loadAll() } catch (err) { notifyError(err) }
}

watch(() => props.spaceId, () => {
  drawerVisible.value = false; testMessage.value = null; loadError.value = ''
  rules.value = []; channels.value = []; channelsLoaded.value = false
  optionCache.workflows = optionCache.tables = optionCache.sources = optionCache.owners = null
  void loadAll()
}, { immediate: true })
</script>

<style scoped>
.alert-rules { display: grid; gap: 12px; align-content: start; min-width: 0; }
.subtabs { display: flex; gap: 22px; border-bottom: 1px solid var(--el-border-color-light); }
.subtab { background: none; border: 0; font: inherit; font-size: 14px; color: var(--el-text-color-secondary); padding: 8px 0; cursor: pointer; border-bottom: 2px solid transparent; margin-bottom: -1px; }
.subtab.on { color: var(--el-color-primary); border-color: var(--el-color-primary); font-weight: 600; }
.toolbar, .drawer-footer { display: flex; gap: 8px; align-items: center; width: 100%; }
.grow { flex: 1; } .ml-6 { margin-left: 6px; }
.sub { font-size: 12px; color: var(--el-text-color-secondary); margin-top: 2px; } .muted { color: var(--el-text-color-secondary); font-size: 13px; }
.num { font-variant-numeric: tabular-nums; } .tags { display: flex; flex-wrap: wrap; gap: 4px; }
.group-title { font-weight: 600; font-size: 13px; border-bottom: 1px solid var(--el-border-color-lighter); padding-bottom: 6px; margin: 12px 0 10px; }
.group-title:first-child { margin-top: 0; }
</style>
