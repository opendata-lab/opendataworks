<template>
  <div class="msg-page">
    <div class="control-row">
      <div class="control-left">
        <div class="tab-group" role="tablist">
          <button type="button" class="tab-btn" :class="{ active: !unreadOnly }" data-testid="tab-all" @click="setUnreadOnly(false)">
            全部 <span v-if="!unreadOnly" class="tab-count">{{ total }}</span>
          </button>
          <button type="button" class="tab-btn" :class="{ active: unreadOnly }" data-testid="tab-unread" @click="setUnreadOnly(true)">
            未读 <span class="tab-count">{{ unreadCount }}</span>
          </button>
        </div>
        <el-select v-model="spaceFilter" placeholder="全部空间" aria-label="空间筛选" data-testid="msg-space-filter" style="width: 170px" @change="handleFilterChange">
          <el-option label="全部空间" value="all" />
          <el-option v-for="s in spaceOptions" :key="s.id" :label="s.name" :value="String(s.id)" />
          <el-option v-if="isPlatformAdmin" label="平台级" value="platform" />
        </el-select>
        <el-select v-model="categoryFilter" placeholder="全部类型" aria-label="类型筛选" data-testid="msg-cat-filter" style="width: 180px" @change="handleFilterChange">
          <el-option label="全部类型" value="all" />
          <el-option v-for="(label, code) in NOTIFICATION_CATEGORY_LABELS" :key="code" :label="label" :value="code" />
        </el-select>
      </div>
      <div class="control-right">
        <el-button size="small" :disabled="unreadCount === 0 || markingAll" data-testid="mark-all-read" @click="handleMarkAllRead">全部已读</el-button>
        <el-button size="small" data-testid="go-settings" @click="router.push('/notifications/settings')">通知设置</el-button>
      </div>
    </div>

    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon class="msg-alert">
      <el-button text type="primary" @click="loadMessages">重试</el-button>
    </el-alert>

    <div v-else v-loading="loading" class="msg-list">
      <div v-for="m in items" :key="m.eventId" class="msg-row" :class="{ unread: !m.readAt }" data-testid="msg-item">
        <div class="msg-main">
          <span class="unread-dot" :class="{ read: !!m.readAt }" />
          <div class="msg-body">
            <div class="msg-title-row">
              <el-tag size="small" type="info">{{ categoryLabel(m.category) }}</el-tag>
              <span class="msg-title" :class="{ bold: !m.readAt }">{{ m.title }}</span>
              <el-tag v-if="m.recovered" size="small" type="success">已恢复</el-tag>
              <el-tag v-else-if="m.status === 'ignored'" size="small" type="info">已忽略</el-tag>
              <el-tag v-else-if="m.hasPending && m.readAt" size="small" type="warning">已读 · 待处理未解决</el-tag>
            </div>
            <div v-if="m.summary" class="msg-summary">{{ m.summary }}</div>
            <div class="msg-meta">{{ formatNotificationMeta(m) }}</div>
          </div>
        </div>
        <div class="msg-actions">
          <el-button v-if="!m.readAt" size="small" data-testid="mark-one-read" @click="handleMarkOneRead(m)">标为已读</el-button>
          <el-button v-if="objectLocation(m.ref, { category: m.category, historyId: m.historyId })" size="small" type="primary" data-testid="open-msg-detail" @click="handleOpen(m)">查看详情</el-button>
        </div>
      </div>
      <div v-if="!loading && !items.length" class="msg-empty" data-testid="msg-empty">当前筛选下暂无消息</div>
    </div>

    <div v-if="total > pageSize" class="msg-pager">
      <el-pagination background layout="total, prev, pager, next" :total="total" :current-page="page" :page-size="pageSize" @current-change="handlePageChange" />
    </div>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { getActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import { objectLocation } from '@/utils/objectLocation'
import {
  NOTIFICATION_CATEGORY_LABELS,
  categoryLabel,
  formatNotificationMeta,
  notificationState,
  notificationsApi,
  resetNotificationState,
  syncNotificationUnread
} from '@/api/notifications'

const router = useRouter(), pinia = getActivePinia()
const authStore = pinia ? useAuthStore(pinia) : null, spaceStore = pinia ? useSpaceStore(pinia) : null
const isPlatformAdmin = computed(() => !!authStore?.isAdmin), spaceOptions = computed(() => spaceStore?.items || [])
const unreadOnly = ref(false), spaceFilter = ref('all'), categoryFilter = ref('all'), page = ref(1), pageSize = 20
const items = ref([]), total = ref(0), loading = ref(false), markingAll = ref(false), loadError = ref('')
const unreadCount = notificationState.unreadCount
let seq = 0, controller = null

const abortInFlight = () => { if (controller) { controller.abort(); controller = null } }
async function loadMessages() {
  abortInFlight()
  const mySeq = ++seq
  controller = new AbortController()
  loading.value = true; loadError.value = ''
  try {
    const params = { page: page.value, size: pageSize }
    if (unreadOnly.value) params.unreadOnly = true
    if (spaceFilter.value && spaceFilter.value !== 'all') params.spaceId = spaceFilter.value
    if (categoryFilter.value && categoryFilter.value !== 'all') params.category = categoryFilter.value
    const data = await notificationsApi.list(params, { signal: controller.signal, errorNotification: 'silent' })
    if (mySeq !== seq) return
    items.value = Array.isArray(data?.items) ? data.items : []
    total.value = Number(data?.total || 0)
    syncNotificationUnread(Number(data?.unreadCount || 0))
  } catch (err) {
    if (mySeq !== seq || err?.code === 'ERR_CANCELED' || err?.name === 'AbortError') return
    items.value = []; total.value = 0; loadError.value = err?.message || '加载消息失败，请重试'
  } finally {
    if (mySeq === seq) { loading.value = false; controller = null }
  }
}
const setUnreadOnly = val => { if (unreadOnly.value !== val) { unreadOnly.value = val; page.value = 1; void loadMessages() } }
const handleFilterChange = () => { page.value = 1; void loadMessages() }
const handlePageChange = next => { page.value = next; void loadMessages() }
async function handleMarkOneRead(m) {
  const res = await notificationsApi.markRead(m.eventId)
  const readAt = res?.readAt || new Date().toISOString()
  m.readAt = readAt
  syncNotificationUnread(typeof res?.unreadCount === 'number' ? res.unreadCount : Math.max(0, unreadCount.value - 1), { readEventId: m.eventId, readAt })
  if (unreadOnly.value) void loadMessages()
}
async function handleOpen(m) {
  if (!m.readAt) {
    try {
      const res = await notificationsApi.markRead(m.eventId, { errorNotification: 'silent' })
      const readAt = res?.readAt || new Date().toISOString()
      m.readAt = readAt
      syncNotificationUnread(typeof res?.unreadCount === 'number' ? res.unreadCount : Math.max(0, unreadCount.value - 1), { readEventId: m.eventId, readAt })
    } catch { /* navigate anyway */ }
  }
  const target = objectLocation(m.ref, { category: m.category, historyId: m.historyId })
  if (target) router.push(target)
}
async function handleMarkAllRead() {
  if (markingAll.value || unreadCount.value === 0) return
  markingAll.value = true
  try {
    const res = await notificationsApi.markAllRead(), readAt = new Date().toISOString()
    items.value = items.value.map(i => (i.readAt ? i : { ...i, readAt }))
    syncNotificationUnread(Number(res?.unreadCount ?? 0), { readAll: true, readAt })
    if (unreadOnly.value) void loadMessages()
  } finally { markingAll.value = false }
}
watch(() => authStore?.currentUser?.userId, () => {
  seq++; abortInFlight(); items.value = []; total.value = 0; spaceFilter.value = 'all'; categoryFilter.value = 'all'; page.value = 1
  resetNotificationState()
  if (authStore?.currentUser?.userId) void loadMessages()
})
onMounted(() => { void loadMessages() })
onBeforeUnmount(() => { seq++; abortInFlight() })
</script>

<style scoped>
.msg-page { width: 100%; }
.control-row { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; border-bottom: 1px solid var(--el-border-color-lighter, #ebeef5); padding-bottom: 10px; margin-bottom: 14px; }
.control-left, .control-right { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.tab-group { display: inline-flex; gap: 4px; }
.tab-btn { border: none; background: transparent; padding: 6px 10px; font-size: 13.5px; cursor: pointer; color: var(--el-text-color-regular, #606266); border-bottom: 2px solid transparent; }
.tab-btn.active { color: var(--el-color-primary, #409eff); font-weight: 600; border-bottom-color: var(--el-color-primary, #409eff); }
.tab-count { margin-left: 4px; font-size: 12px; color: var(--el-text-color-secondary, #909399); }
.msg-alert { margin-bottom: 12px; }
.msg-list { display: flex; flex-direction: column; gap: 10px; }
.msg-row { display: flex; align-items: center; justify-content: space-between; gap: 16px; padding: 12px 16px; background: #fff; border: 1px solid var(--el-border-color-light, #e4e7ed); border-radius: 6px; }
.msg-row.unread { background: #f0f7ff; border-color: #bfdbfe; }
.msg-main { display: flex; align-items: flex-start; gap: 10px; flex: 1; min-width: 0; }
.unread-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--el-color-primary, #409eff); margin-top: 7px; flex: none; }
.unread-dot.read { background: transparent; }
.msg-body { flex: 1; min-width: 0; }
.msg-title-row { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; font-size: 14px; }
.msg-title.bold { font-weight: 600; }
.msg-summary { margin-top: 4px; font-size: 12.5px; color: var(--el-text-color-regular, #606266); }
.msg-meta { margin-top: 4px; font-size: 12px; color: var(--el-text-color-secondary, #909399); }
.msg-actions { display: flex; align-items: center; gap: 8px; flex: none; }
.msg-empty { padding: 36px; text-align: center; color: var(--el-text-color-secondary, #909399); border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 6px; }
.msg-pager { margin-top: 16px; display: flex; justify-content: flex-end; }
</style>
