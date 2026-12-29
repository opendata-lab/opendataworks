<template>
  <div class="alert-delivery">
    <div class="toolbar">
      <el-select v-model="filters.days" aria-label="时间范围" data-testid="delivery-days" class="w-sm" @change="applyFilters">
        <el-option :value="1" label="近 24 小时" /><el-option :value="7" label="近 7 天" /><el-option :value="30" label="近 30 天" />
      </el-select>
      <el-select v-if="isPlatform" v-model="filters.channelId" clearable placeholder="全部通道" aria-label="通道" data-testid="delivery-channel" class="w-md" @change="applyFilters">
        <el-option value="" label="全部通道" />
        <el-option v-for="c in channels" :key="c.id" :value="String(c.id)" :label="c.name" />
      </el-select>
      <el-select v-model="filters.category" placeholder="全部类别" aria-label="消息类别" data-testid="delivery-category" class="w-md" @change="applyFilters">
        <el-option value="" label="全部类别" />
        <el-option v-for="[k, l] in categoryOptions" :key="k" :value="k" :label="l" />
      </el-select>
      <el-select v-model="filters.status" placeholder="全部状态" aria-label="状态" data-testid="delivery-status" class="w-sm" @change="applyFilters">
        <el-option value="" label="全部状态" />
        <el-option v-for="(meta, k) in DELIVERY_STATUS" :key="k" :value="k" :label="meta.label" />
      </el-select>
      <el-input v-model="filters.search" clearable placeholder="对象名称" aria-label="对象名称" data-testid="delivery-search" class="w-md" @keyup.enter="applyFilters" @clear="applyFilters" @blur="applyIfDirty" />
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon>
      <el-button text type="primary" @click="loadList">重试</el-button>
    </el-alert>

    <el-table v-else v-loading="loading" :data="items" border empty-text="暂无发送记录" style="width: 100%">
      <el-table-column label="发送时间" width="168"><template #default="{ row }"><span class="mono">{{ formatAlertTime(row.sentAt || row.occurredAt) }}</span></template></el-table-column>
      <el-table-column label="通道" prop="channelName" min-width="130" show-overflow-tooltip />
      <el-table-column label="消息类别" min-width="126"><template #default="{ row }">{{ categoryLabel(row.category) }}</template></el-table-column>
      <el-table-column label="对象" min-width="180" show-overflow-tooltip>
        <template #default="{ row }">
          <el-button v-if="internalPath(row.url)" link type="primary" @click="openTarget(row.url)">{{ row.objectName || '—' }}</el-button>
          <span v-else>{{ row.objectName || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" width="90"><template #default="{ row }"><el-tag :type="statusMeta(row.status).type" size="small">{{ statusMeta(row.status).label }}</el-tag></template></el-table-column>
      <el-table-column label="说明" min-width="180" show-overflow-tooltip><template #default="{ row }"><span class="muted">{{ formatNote(row) }}</span></template></el-table-column>
      <el-table-column label="操作" width="144">
        <template #default="{ row }">
          <el-button v-if="canResend(row)" link type="primary" :loading="resendingId === row.id" data-testid="resend-btn" @click="resend(row)">重新发送</el-button>
          <el-button link type="primary" data-testid="detail-btn" @click="openDetail(row)">查看消息</el-button>
        </template>
      </el-table-column>
    </el-table>

    <div class="footer">
      <span class="muted">共 {{ total }} 条 · 每页 {{ PAGE_SIZE }} 条</span>
      <el-pagination v-if="total > PAGE_SIZE" background layout="prev, pager, next" :page-size="PAGE_SIZE" :total="total" :current-page="page" @current-change="onPageChange" />
    </div>

    <el-drawer v-model="drawerVisible" title="发送详情" size="min(640px, 100%)" data-testid="delivery-detail-drawer">
      <div v-if="detailLoading" v-loading="true" class="loading-box" />
      <el-alert v-else-if="detailError" :title="detailError" type="error" :closable="false" show-icon />
      <div v-else-if="detail" class="drawer-body">
        <el-descriptions :column="2" border size="small">
          <el-descriptions-item label="发送时间"><span class="mono">{{ formatAlertTime(detail.sentAt || detail.occurredAt) }}</span></el-descriptions-item>
          <el-descriptions-item label="通道">{{ detail.channelName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="消息类别">{{ categoryLabel(detail.category) }}</el-descriptions-item>
          <el-descriptions-item label="对象">{{ detail.objectName || '—' }}</el-descriptions-item>
          <el-descriptions-item label="状态"><el-tag :type="statusMeta(detail.status).type" size="small">{{ statusMeta(detail.status).label }}</el-tag></el-descriptions-item>
          <el-descriptions-item label="耗时 / 尝试">{{ detail.elapsedMs != null ? formatDurationMs(detail.elapsedMs) : '—' }} · {{ detail.attempts || 0 }} 次</el-descriptions-item>
          <el-descriptions-item label="说明" :span="2">{{ formatNote(detail) }}</el-descriptions-item>
        </el-descriptions>
        <template v-if="detailCard.title">
          <div class="section-title">飞书卡片</div>
          <div class="feishu-card">
            <div class="feishu-head">{{ detailCard.title }}</div>
            <div class="feishu-body">
              <div v-for="(line, i) in detailCard.lines" :key="i">{{ line }}</div>
              <div v-if="detailCard.buttons.length" class="feishu-actions"><span v-for="(btn, i) in detailCard.buttons" :key="i" class="feishu-btn">{{ btn }}</span></div>
            </div>
          </div>
        </template>
        <template v-if="detail.message?.event">
          <div class="section-title">Webhook JSON</div>
          <pre class="alert-json" data-testid="delivery-detail-json">{{ JSON.stringify(detail.message.event, null, 2) }}</pre>
        </template>
      </div>
    </el-drawer>
  </div>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import { ALERT_CATEGORIES, DELIVERY_STATUS, alertsApi, cardPreviewParts, categoryLabel, formatAlertTime, statusMeta } from '@/api/alerts'
import { formatDurationMs } from '@/utils/duration'
import { notifyError } from '@/utils/errorNotification'

const PAGE_SIZE = 20
const props = defineProps({
  mode: { type: String, default: 'platform' },
  spaceId: { type: [Number, String], default: null },
  channels: { type: Array, default: () => [] },
  initialChannelId: { type: [Number, String], default: '' }
})

const router = useRouter()
const isPlatform = computed(() => props.mode !== 'space')
const categoryOptions = computed(() => (isPlatform.value ? ALERT_CATEGORIES : ALERT_CATEGORIES.filter(([k]) => k !== 'BACKUP')))
const filters = reactive({ days: 7, channelId: '', category: '', status: '', search: '' })
const loading = ref(false), loadError = ref(''), items = ref([]), total = ref(0), page = ref(1)
const drawerVisible = ref(false), detailLoading = ref(false), detailError = ref(''), detail = ref(null), resendingId = ref(null)
let listSeq = 0, detailSeq = 0, lastSearch = ''

const detailCard = computed(() => cardPreviewParts(detail.value?.message?.card))
const currentScope = () => (isPlatform.value ? null : props.spaceId)

function internalPath(url) {
  if (!url) return ''
  try { const u = new URL(url, 'http://local'); return u.pathname && u.pathname !== '/' ? `${u.pathname}${u.search}` : '' } catch { return '' }
}
const openTarget = url => { const p = internalPath(url); if (p && router) void router.push(p) }
function formatNote(row) {
  const parts = []
  if (row?.httpStatus != null && row.status === 'FAILED') parts.push(`HTTP ${row.httpStatus}`)
  if (row?.businessCode != null && row.businessCode !== 0) parts.push(`code ${row.businessCode}`)
  if (row?.reason && !parts.includes(row.reason)) parts.push(row.reason)
  return parts.join('，') || '—'
}
const canResend = row => Boolean(row && row.status === 'FAILED' && (isPlatform.value || (row.scopeId != null && String(row.scopeId) === String(props.spaceId))))
const clearDetail = () => { detailSeq++; drawerVisible.value = false; detailLoading.value = false; detailError.value = ''; detail.value = null }

async function loadList() {
  if (!isPlatform.value && !props.spaceId) return
  const seq = ++listSeq
  loading.value = true; loadError.value = ''; lastSearch = filters.search.trim()
  try {
    const data = await alertsApi.listDeliveries(currentScope(), {
      days: filters.days, channelId: isPlatform.value && filters.channelId ? Number(filters.channelId) : undefined,
      category: filters.category || undefined, status: filters.status || undefined, search: lastSearch || undefined, page: page.value, size: PAGE_SIZE
    })
    if (seq !== listSeq) return
    items.value = Array.isArray(data?.items) ? data.items : []
    total.value = Number(data?.total || 0)
  } catch (err) {
    if (seq !== listSeq) return
    items.value = []; total.value = 0; loadError.value = err?.message || '加载失败，请重试。'
  } finally { if (seq === listSeq) loading.value = false }
}

const applyFilters = () => { page.value = 1; void loadList() }
const applyIfDirty = () => { if (filters.search.trim() !== lastSearch) applyFilters() }
const onPageChange = next => { page.value = next; void loadList() }

async function openDetail(row) {
  if (!row?.id) return
  const seq = ++detailSeq
  drawerVisible.value = true; detailLoading.value = true; detailError.value = ''; detail.value = null
  try {
    const data = await alertsApi.detailDelivery(currentScope(), row.id)
    if (seq === detailSeq) detail.value = data
  } catch (err) {
    if (seq === detailSeq) detailError.value = err?.message || '发送记录不存在或无权查看'
  } finally { if (seq === detailSeq) detailLoading.value = false }
}

async function resend(row) {
  if (!canResend(row) || resendingId.value != null) return
  resendingId.value = row.id
  try { await alertsApi.resendDelivery(currentScope(), row.id); ElMessage.success('已重新提交发送'); void loadList() }
  catch (err) { notifyError(err) } finally { resendingId.value = null }
}

watch(() => props.initialChannelId, val => {
  if (isPlatform.value) { filters.channelId = val ? String(val) : ''; page.value = 1; void loadList() }
})
watch(() => [props.mode, props.spaceId], () => {
  clearDetail(); items.value = []; total.value = 0; page.value = 1; loadError.value = ''
  filters.channelId = isPlatform.value && props.initialChannelId ? String(props.initialChannelId) : ''
  void loadList()
}, { immediate: true })
</script>

<style scoped>
.alert-delivery { display: grid; gap: 12px; align-content: start; min-width: 0; }
.toolbar { display: flex; flex-wrap: wrap; gap: 8px; align-items: center; }
.w-sm { width: 120px; } .w-md { width: 164px; }
.mono { font-family: ui-monospace, "SF Mono", Menlo, monospace; font-size: 12px; }
.muted { color: var(--el-text-color-secondary); font-size: 13px; }
.footer { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.loading-box { min-height: 160px; } .drawer-body { display: grid; gap: 14px; align-content: start; }
.section-title { font-weight: 600; font-size: 13px; }
.feishu-card { border: 1px solid var(--el-border-color); border-radius: 8px; overflow: hidden; max-width: 420px; }
.feishu-head { background: var(--el-color-danger); color: #fff; padding: 8px 12px; font-weight: 600; font-size: 13px; }
.feishu-body { padding: 10px 12px; display: grid; gap: 4px; font-size: 13px; }
.feishu-actions { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 6px; }
.feishu-btn { border: 1px solid var(--el-border-color); border-radius: 4px; padding: 2px 10px; font-size: 12px; }
.alert-json { margin: 0; padding: 10px 12px; background: var(--el-fill-color-light); border-radius: 6px; font-family: ui-monospace, "SF Mono", Menlo, monospace; font-size: 12px; overflow: auto; max-height: 300px; }
</style>
