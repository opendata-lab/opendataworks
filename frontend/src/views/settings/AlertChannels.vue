<template>
  <div class="alert-channels">
    <div class="subtabs" role="tablist">
      <button v-for="[k, l] in SUBTABS" :key="k" type="button" role="tab" :aria-selected="tab === k" :class="['subtab', { on: tab === k }]" :data-testid="`subtab-${k}`" @click="switchTab(k)">{{ l }}</button>
    </div>

    <template v-if="tab === 'list'">
      <div class="toolbar">
        <el-input v-model="filters.name" clearable placeholder="搜索通道名称" aria-label="搜索通道" data-testid="channel-search" class="w-md" @keyup.enter="loadChannels" @clear="loadChannels" @blur="loadChannelsIfDirty" />
        <el-select v-model="filters.type" placeholder="全部类型" aria-label="类型" data-testid="channel-type" class="w-md" @change="loadChannels">
          <el-option value="" label="全部类型" /><el-option v-for="[k, l] in CHANNEL_TYPES" :key="k" :value="k" :label="l" />
        </el-select>
        <el-select v-model="filters.state" placeholder="全部状态" aria-label="状态" data-testid="channel-state" class="w-md" @change="loadChannels">
          <el-option value="" label="全部状态" /><el-option value="enabled" label="启用" /><el-option value="disabled" label="停用" /><el-option value="failed" label="最近发送失败" />
        </el-select>
        <span class="grow" />
        <el-button data-testid="open-preview-btn" @click="openPreview('QUALITY')">消息预览</el-button>
        <el-button type="primary" data-testid="add-channel-btn" @click="openChannelDrawer(null)">添加通道</el-button>
      </div>

      <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon>
        <el-button text type="primary" @click="loadChannels">重试</el-button>
      </el-alert>

      <el-table v-else v-loading="loading" :data="channels" border empty-text="暂无告警通道" style="width: 100%">
        <el-table-column label="通道" min-width="160">
          <template #default="{ row }"><div>{{ row.name }}</div><div class="sub">{{ channelTypeLabel(row.type) }}</div></template>
        </el-table-column>
        <el-table-column label="可用空间" min-width="130" show-overflow-tooltip><template #default="{ row }">{{ formatSpaces(row) }}</template></el-table-column>
        <el-table-column label="被规则使用" width="116">
          <template #default="{ row }">
            <el-button v-if="row.referenceCount > 0" link type="primary" data-testid="channel-refs-btn" @click="showRefs(row, false)">{{ row.referenceCount }} 条规则</el-button>
            <span v-else class="muted">未使用</span>
          </template>
        </el-table-column>
        <el-table-column label="最近发送" min-width="190">
          <template #default="{ row }">
            <template v-if="row.last">
              <span class="mono">{{ formatAlertTime(row.last.sentAt) }}</span>
              <el-tag :type="statusMeta(row.last.status).type" size="small" class="ml-6">{{ statusMeta(row.last.status).label }}</el-tag>
              <div v-if="row.last.reason" class="sub">{{ row.last.reason }}</div>
            </template>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column label="近 7 天 发送 / 失败" width="146" align="right">
          <template #default="{ row }"><span class="num">{{ row.sent7d || 0 }} / <span :class="{ bad: row.failed7d > 0 }">{{ row.failed7d || 0 }}</span></span></template>
        </el-table-column>
        <el-table-column label="启用" width="76"><template #default="{ row }"><el-switch :model-value="row.enabled" :loading="togglingId === row.id" @change="val => toggleChannel(row, val)" /></template></el-table-column>
        <el-table-column label="操作" width="210">
          <template #default="{ row }">
            <el-button link type="primary" :loading="testingRowId === row.id" data-testid="row-test-btn" @click="testRow(row)">测试</el-button>
            <el-button link type="primary" data-testid="row-edit-btn" @click="openChannelDrawer(row)">编辑</el-button>
            <el-button link type="primary" data-testid="row-log-btn" @click="openChannelLog(row)">发送记录</el-button>
            <el-button link type="danger" data-testid="row-delete-btn" @click="removeChannel(row)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </template>

    <template v-else-if="tab === 'platform'">
      <el-table v-loading="platformLoading" :data="platformRules" border empty-text="暂无平台告警规则" style="width: 100%">
        <el-table-column label="消息" prop="name" min-width="170" />
        <el-table-column label="触发" min-width="190"><template #default="{ row }"><span class="muted">{{ PLATFORM_TRIGGERS[row.defaultKey] || '—' }}</span></template></el-table-column>
        <el-table-column label="发到" min-width="290">
          <template #default="{ row }">
            <div class="platform-targets">
              <el-tag type="info" size="small">平台管理员（站内）</el-tag>
              <el-select :model-value="row.channelIds || []" multiple collapse-tags collapse-tags-tooltip placeholder="选择外发通道" size="small" class="w-target" data-testid="platform-rule-channels" @change="ids => updatePlatformRule(row, { channelIds: ids, enabled: row.enabled })">
                <el-option v-for="c in allChannels" :key="c.id" :value="c.id" :label="c.enabled ? c.name : `${c.name}（已停用）`" :disabled="!c.enabled && !(row.channelIds || []).includes(c.id)" />
              </el-select>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="防刷屏" width="160"><template #default="{ row }"><span class="muted">{{ intervalLabel(row.intervalType) }}</span></template></el-table-column>
        <el-table-column label="启用" width="76"><template #default="{ row }"><el-switch :model-value="row.enabled" @change="val => updatePlatformRule(row, { channelIds: row.channelIds || [], enabled: val })" /></template></el-table-column>
      </el-table>
    </template>

    <AlertDeliveryList v-else mode="platform" :channels="allChannels" :initial-channel-id="logChannelId" />

    <el-drawer v-model="drawerVisible" :title="form.id ? '编辑告警通道' : '添加告警通道'" size="min(560px, 100%)" data-testid="channel-drawer">
      <el-form label-width="96px" @submit.prevent="saveChannel">
        <el-form-item label="类型" required>
          <el-select v-model="form.type" data-testid="ch-type" style="width: 100%">
            <el-option v-for="[k, l] in CHANNEL_TYPES" :key="k" :value="k" :label="l" />
          </el-select>
        </el-form-item>
        <el-form-item label="名称" required><el-input v-model.trim="form.name" maxlength="128" data-testid="ch-name" /></el-form-item>
        <el-form-item :label="form.type === 'FEISHU' ? 'Webhook 地址' : '接收地址'" :required="!form.id">
          <el-input v-model.trim="form.url" :placeholder="form.id ? '已配置，留空保留原地址' : (form.type === 'FEISHU' ? 'https://open.feishu.cn/open-apis/bot/v2/hook/...' : 'http(s)://...')" data-testid="ch-url" />
        </el-form-item>
        <el-form-item label="签名密钥">
          <el-input v-model="form.secret" type="password" show-password :placeholder="secretPlaceholder" data-testid="ch-secret" />
        </el-form-item>
        <el-form-item v-if="form.type === 'WEBHOOK'" label="请求头">
          <el-input v-model="form.headersText" type="textarea" :rows="3" :placeholder="form.id && form.headersConfigured ? '已配置，留空保留原请求头' : '每行一条，格式 Key: Value'" data-testid="ch-headers" />
          <el-button link type="primary" size="small" @click="openPreview('QUALITY')">查看 JSON 格式</el-button>
        </el-form-item>
        <el-form-item label="可用空间">
          <el-select v-model="form.allSpaces" data-testid="ch-scope" style="width: 100%">
            <el-option :value="true" label="全部空间" /><el-option :value="false" label="指定空间" />
          </el-select>
          <el-select v-if="!form.allSpaces" v-model="form.spaceIds" multiple filterable placeholder="选择空间" data-testid="ch-spaces" style="width: 100%; margin-top: 8px">
            <el-option v-for="sp in allSpaces" :key="sp.id" :value="sp.id" :label="sp.name" />
          </el-select>
        </el-form-item>
        <el-form-item label="启用"><el-switch v-model="form.enabled" data-testid="ch-enabled" /></el-form-item>
        <el-form-item label="测试">
          <div class="test-row">
            <el-button :loading="testingDrawer" data-testid="drawer-test-btn" @click="testDraft">发送测试消息</el-button>
            <div v-if="testReceipt" class="test-receipt" data-testid="drawer-test-result">
              <el-tag :type="testReceipt.success ? 'success' : 'danger'" size="small">{{ testReceipt.success ? '成功' : '失败' }}</el-tag>
              <span>{{ formatReceipt(testReceipt) }}</span>
            </div>
          </div>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="drawerVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" data-testid="save-channel-btn" @click="saveChannel">保存</el-button>
      </template>
    </el-drawer>

    <el-drawer v-model="previewVisible" title="消息预览" size="min(680px, 100%)" data-testid="preview-drawer">
      <div class="preview-body">
        <div class="chips">
          <button v-for="[k, l] in PREVIEW_CATS" :key="k" type="button" :class="['chip', { on: previewCat === k }]" :data-testid="`preview-cat-${k}`" @click="loadPreview(k)">{{ l }}</button>
        </div>
        <div v-if="previewLoading" v-loading="true" class="loading-box" />
        <template v-else-if="previewData">
          <div class="section-title">飞书群里看到的</div>
          <div class="feishu-card" data-testid="preview-card">
            <div class="feishu-head">{{ previewCard.title }}</div>
            <div class="feishu-body">
              <div v-for="(line, i) in previewCard.lines" :key="i">{{ line }}</div>
              <div v-if="previewCard.buttons.length" class="feishu-actions"><span v-for="(btn, i) in previewCard.buttons" :key="i" class="feishu-btn">{{ btn }}</span></div>
            </div>
          </div>
          <div class="section-title">通用 Webhook 收到的 JSON</div>
          <pre class="alert-json" data-testid="preview-json">{{ JSON.stringify(previewData.event, null, 2) }}</pre>
        </template>
      </div>
    </el-drawer>

    <el-dialog v-model="refsDialog.visible" :title="refsDialog.blocked ? `不能删除「${refsDialog.name}」` : `「${refsDialog.name}」被引用的规则`" width="460px" data-testid="refs-dialog">
      <div class="refs-body">
        <div>该通道正被 {{ refsDialog.items.length }} 条规则使用：</div>
        <ul class="refs-list">
          <li v-for="(r, i) in refsDialog.items" :key="`${r.scopeId}-${r.ruleId}-${i}`">{{ r.spaceName || '平台' }} · {{ r.ruleName }}</li>
        </ul>
      </div>
      <template #footer><el-button type="primary" @click="refsDialog.visible = false">知道了</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { getActivePinia } from 'pinia'
import { CHANNEL_TYPES, alertsApi, cardPreviewParts, channelTypeLabel, formatAlertTime, formatReceipt, intervalLabel, statusMeta } from '@/api/alerts'
import { useSpaceStore } from '@/stores/spaces'
import { notifyError } from '@/utils/errorNotification'
import AlertDeliveryList from './AlertDeliveryList.vue'

const SUBTABS = [['list', '通道'], ['platform', '平台级告警'], ['log', '发送记录']]
const PREVIEW_CATS = [['QUALITY', '数据质量异常'], ['RUN_FAILED', '工作流运行失败'], ['SCHEMA_CHANGED', '表结构变化']]
const PLATFORM_TRIGGERS = { COMPUTE: 'Doris 计算源采集连续失败', BACKUP_RUN: '某次备份运行失败', BACKUP_CAPACITY: '用量超过上限的 80%' }

const spaceStore = getActivePinia() ? useSpaceStore() : null
const tab = ref('list'), logChannelId = ref('')
const filters = reactive({ name: '', type: '', state: '' })
const loading = ref(false), loadError = ref(''), channels = ref([]), allChannels = ref([]), allSpaces = ref([])
const platformLoading = ref(false), platformRules = ref([])
const togglingId = ref(null), testingRowId = ref(null), saving = ref(false), testingDrawer = ref(false)
const drawerVisible = ref(false), testReceipt = ref(null)
const form = reactive({ id: null, type: 'FEISHU', name: '', url: '', secret: '', headersText: '', allSpaces: true, spaceIds: [], enabled: true, secretConfigured: false, headersConfigured: false })
const previewVisible = ref(false), previewCat = ref('QUALITY'), previewLoading = ref(false), previewData = ref(null)
const refsDialog = reactive({ visible: false, blocked: false, name: '', items: [] })
let lastFilterName = ''

const previewCard = computed(() => cardPreviewParts(previewData.value?.card))
const secretPlaceholder = computed(() => (form.id && form.secretConfigured ? '已配置，留空保留原密钥' : form.type === 'FEISHU' ? '机器人开启签名校验时填写' : '可不填'))
const formatSpaces = row => (row.allSpaces ? '全部空间' : (row.spaceIds || []).map(id => allSpaces.value.find(s => Number(s.id) === Number(id))?.name || `空间 #${id}`).join('、') || '—')

function parseHeaders(text) {
  const lines = String(text || '').split('\n').map(l => l.trim()).filter(Boolean)
  if (!lines.length) return undefined
  const out = {}
  for (const line of lines) {
    const idx = line.indexOf(':')
    if (idx <= 0) throw new Error(`请求头格式无效：${line}`)
    out[line.slice(0, idx).trim()] = line.slice(idx + 1).trim()
  }
  return out
}

function buildDraft() {
  const headers = form.type === 'WEBHOOK' ? parseHeaders(form.headersText) : undefined
  return {
    ...(form.id ? { id: form.id } : {}), name: form.name.trim(), type: form.type, enabled: form.enabled,
    allSpaces: form.allSpaces, spaceIds: form.allSpaces ? [] : form.spaceIds,
    ...(form.url.trim() ? { url: form.url.trim() } : {}), ...(form.secret ? { secret: form.secret } : {}), ...(headers ? { headers } : {})
  }
}

async function loadSpaces() {
  if (!spaceStore) return
  try { const rows = await spaceStore.manageable(); allSpaces.value = Array.isArray(rows) ? rows : [] } catch { allSpaces.value = [] }
}

async function loadChannels() {
  loading.value = true; loadError.value = ''; lastFilterName = filters.name.trim()
  try {
    const params = {
      name: lastFilterName || undefined, type: filters.type || undefined,
      enabled: filters.state === 'enabled' ? true : filters.state === 'disabled' ? false : undefined,
      failed: filters.state === 'failed' ? true : undefined
    }
    const rows = await alertsApi.listChannels(params)
    channels.value = Array.isArray(rows) ? rows : []
    if (!params.name && !params.type && params.enabled === undefined && !params.failed) allChannels.value = channels.value
  } catch (err) {
    channels.value = []; loadError.value = err?.message || '加载失败，请重试。'
  } finally { loading.value = false }
}

const loadChannelsIfDirty = () => { if (filters.name.trim() !== lastFilterName) void loadChannels() }

async function loadPlatformRules() {
  platformLoading.value = true
  try {
    if (!allChannels.value.length) allChannels.value = (await alertsApi.listChannels()) || []
    platformRules.value = (await alertsApi.listPlatformRules()) || []
  } catch (err) { notifyError(err) } finally { platformLoading.value = false }
}

const switchTab = next => { tab.value = next; if (next === 'list') void loadChannels(); else if (next === 'platform') void loadPlatformRules() }
const openChannelLog = row => { logChannelId.value = String(row.id); tab.value = 'log' }

function openChannelDrawer(row) {
  testReceipt.value = null
  Object.assign(form, row
    ? { id: row.id, type: row.type, name: row.name, url: '', secret: '', headersText: '', allSpaces: Boolean(row.allSpaces), spaceIds: [...(row.spaceIds || [])], enabled: Boolean(row.enabled), secretConfigured: Boolean(row.secretConfigured), headersConfigured: Boolean(row.headersConfigured) }
    : { id: null, type: 'FEISHU', name: '', url: '', secret: '', headersText: '', allSpaces: true, spaceIds: [], enabled: true, secretConfigured: false, headersConfigured: false })
  drawerVisible.value = true
}

async function testDraft() {
  let draft; try { draft = buildDraft() } catch (err) { return notifyError(err) }
  testingDrawer.value = true
  try { testReceipt.value = await alertsApi.testChannel(draft) } catch (err) { notifyError(err) } finally { testingDrawer.value = false }
}

async function saveChannel() {
  if (!form.name.trim()) return notifyError('请填写通道名称')
  if (!form.id && !form.url.trim()) return notifyError('请填写接收地址')
  if (!form.allSpaces && !form.spaceIds.length) return notifyError('请选择至少一个可用空间')
  let draft; try { draft = buildDraft() } catch (err) { return notifyError(err) }
  saving.value = true
  try {
    if (form.id) await alertsApi.updateChannel(form.id, draft)
    else await alertsApi.createChannel(draft)
    drawerVisible.value = false; ElMessage.success('已保存'); await loadChannels()
  } catch (err) { notifyError(err) } finally { saving.value = false }
}

async function toggleChannel(row, enabled) {
  togglingId.value = row.id
  try { await alertsApi.updateChannel(row.id, { enabled }); row.enabled = enabled; ElMessage.success(enabled ? '已启用' : '已停用') }
  catch (err) { notifyError(err) } finally { togglingId.value = null }
}

async function testRow(row) {
  testingRowId.value = row.id
  try {
    const r = await alertsApi.testChannel({ id: row.id })
    if (r?.success) ElMessage.success(`测试成功：${formatReceipt(r)}`)
    else notifyError(formatReceipt(r))
  } catch (err) { notifyError(err) } finally { testingRowId.value = null }
}

async function showRefs(row, blocked) {
  try {
    const items = await alertsApi.channelReferences(row.id)
    Object.assign(refsDialog, { visible: true, blocked, name: row.name, items: Array.isArray(items) ? items : [] })
  } catch (err) { notifyError(err) }
}

async function removeChannel(row) {
  if (row.referenceCount > 0) return showRefs(row, true)
  try { await ElMessageBox.confirm(`确认删除告警通道「${row.name}」？`, '删除告警通道', { type: 'warning', confirmButtonText: '删除', cancelButtonText: '取消' }) } catch { return }
  try { await alertsApi.deleteChannel(row.id); ElMessage.success('已删除'); await loadChannels() }
  catch (err) {
    const refs = err?.response?.data?.data
    if (err?.response?.status === 409 && Array.isArray(refs)) { Object.assign(refsDialog, { visible: true, blocked: true, name: row.name, items: refs }); return }
    notifyError(err)
  }
}

async function updatePlatformRule(row, draft) {
  try { Object.assign(row, await alertsApi.updatePlatformRule(row.key || row.defaultKey, draft)); ElMessage.success('已保存') }
  catch (err) { notifyError(err) }
}

async function loadPreview(cat) {
  previewCat.value = cat; previewLoading.value = true
  try { previewData.value = await alertsApi.previewMessage(cat) } catch (err) { previewData.value = null; notifyError(err) } finally { previewLoading.value = false }
}
const openPreview = cat => { previewVisible.value = true; void loadPreview(cat) }

onMounted(() => { void loadSpaces(); void loadChannels() })
</script>

<style scoped>
.alert-channels { display: grid; gap: 12px; align-content: start; min-width: 0; }
.subtabs { display: flex; gap: 22px; border-bottom: 1px solid var(--el-border-color-light); }
.subtab { background: none; border: 0; font: inherit; font-size: 14px; color: var(--el-text-color-secondary); padding: 8px 0; cursor: pointer; border-bottom: 2px solid transparent; margin-bottom: -1px; }
.subtab.on { color: var(--el-color-primary); border-color: var(--el-color-primary); font-weight: 600; }
.toolbar, .platform-targets, .test-row { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.w-md { width: 168px; } .w-target { width: 220px; } .grow { flex: 1; } .ml-6 { margin-left: 6px; }
.sub { font-size: 12px; color: var(--el-text-color-secondary); margin-top: 2px; } .muted { color: var(--el-text-color-secondary); font-size: 13px; }
.mono { font-family: ui-monospace, "SF Mono", Menlo, monospace; font-size: 12px; } .num { font-variant-numeric: tabular-nums; } .bad { color: var(--el-color-danger); }
.test-receipt { display: flex; align-items: center; gap: 6px; font-size: 13px; }
.preview-body, .refs-body { display: grid; gap: 12px; align-content: start; font-size: 13px; }
.chips { display: flex; gap: 6px; flex-wrap: wrap; }
.chip { border: 1px solid var(--el-border-color); background: var(--el-bg-color); color: var(--el-text-color-primary); border-radius: 14px; padding: 4px 12px; font-size: 12px; cursor: pointer; }
.chip.on { border-color: var(--el-color-primary); color: var(--el-color-primary); background: var(--el-color-primary-light-9); font-weight: 500; }
.loading-box { min-height: 140px; } .section-title { font-weight: 600; font-size: 13px; }
.feishu-card { border: 1px solid var(--el-border-color); border-radius: 8px; overflow: hidden; max-width: 420px; }
.feishu-head { background: var(--el-color-danger); color: #fff; padding: 8px 12px; font-weight: 600; font-size: 13px; }
.feishu-body { padding: 10px 12px; display: grid; gap: 4px; font-size: 13px; }
.feishu-actions { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 6px; }
.feishu-btn { border: 1px solid var(--el-border-color); border-radius: 4px; padding: 2px 10px; font-size: 12px; }
.alert-json { margin: 0; padding: 10px 12px; background: var(--el-fill-color-light); border-radius: 6px; font-family: ui-monospace, "SF Mono", Menlo, monospace; font-size: 12px; overflow: auto; max-height: 300px; }
.refs-list { margin: 0; padding-left: 18px; display: grid; gap: 4px; color: var(--el-text-color-secondary); }
</style>
