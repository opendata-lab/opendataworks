<template>
  <div ref="rootRef" class="bell-wrap">
    <button type="button" class="bell-btn" :class="{ open }" aria-label="消息中心" :aria-expanded="open" data-testid="notification-bell-trigger" @click="toggle">
      <el-icon :size="17"><Bell /></el-icon>
      <span v-if="unreadCount > 0" class="bell-badge" data-testid="notification-bell-badge">{{ unreadCount > 99 ? '99+' : unreadCount }}</span>
    </button>
    <div v-if="open" class="bell-popover" role="dialog" aria-label="站内消息" data-testid="notification-bell-popover">
      <div class="bell-pop-header">
        <span class="bell-pop-title">消息</span>
        <button type="button" class="bell-link" :disabled="unreadCount === 0 || markingAll" data-testid="bell-mark-all-read" @click="handleMarkAllRead">全部已读</button>
      </div>
      <div class="bell-pop-list">
        <div v-if="loadError" class="bell-pop-error" data-testid="bell-load-error">
          <span>{{ loadError }}</span>
          <button type="button" class="bell-link" @click="fetchSummary">重试</button>
        </div>
        <div v-else-if="loading && !items.length" class="bell-pop-empty">加载中...</div>
        <template v-else-if="items.length">
          <div v-for="item in items" :key="item.eventId" class="bell-pop-item" :class="{ unread: !item.readAt }" data-testid="bell-item" @click="handleOpenItem(item)">
            <span class="unread-dot" :class="{ read: !!item.readAt }" />
            <div class="bell-pop-body">
              <div class="bell-pop-row1">
                <span>{{ item.title }}</span>
                <el-tag v-if="item.recovered" type="success" size="small">已恢复</el-tag>
                <el-tag v-else-if="item.status === 'ignored'" type="info" size="small">已忽略</el-tag>
              </div>
              <div class="bell-pop-meta">
                <span>{{ formatMeta(item) }}</span>
                <span v-if="!item.recovered && item.hasPending && item.readAt" class="pending-hint"> · 待处理未消除</span>
              </div>
            </div>
          </div>
        </template>
        <div v-else class="bell-pop-empty" data-testid="bell-empty">暂无站内消息</div>
      </div>
      <div class="bell-pop-footer">
        <button type="button" class="bell-link" data-testid="bell-view-all" @click="go('/notifications')">查看全部消息</button>
        <button type="button" class="bell-link" data-testid="bell-settings" @click="go('/notifications/settings')">通知设置</button>
      </div>
    </div>
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { getActivePinia } from 'pinia'
import { Bell } from '@element-plus/icons-vue'
import { useAuthStore } from '@/stores/auth'
import { objectLocation } from '@/utils/objectLocation'
import {
  formatNotificationMeta,
  notificationState,
  notificationsApi,
  resetNotificationState,
  syncNotificationUnread
} from '@/api/notifications'

const POLL_MS = 60_000
const router = useRouter()
const authStore = getActivePinia() ? useAuthStore(getActivePinia()) : null
const rootRef = ref(null), open = ref(false), loading = ref(false), markingAll = ref(false)
const loadError = ref(''), items = ref([])
const unreadCount = notificationState.unreadCount
let seq = 0, controller = null, pollTimer = null

const abortInFlight = () => { if (controller) { controller.abort(); controller = null } }
const stopPolling = () => { if (pollTimer != null) { clearInterval(pollTimer); pollTimer = null } }
function startPolling() {
  stopPolling()
  if ((typeof document !== 'undefined' && document.visibilityState === 'hidden') || (authStore && !authStore.currentUser?.userId)) return
  pollTimer = setInterval(() => { void fetchSummary() }, POLL_MS)
}
async function fetchSummary() {
  if (authStore && !authStore.currentUser?.userId) return
  abortInFlight()
  const mySeq = ++seq
  controller = new AbortController()
  loading.value = true
  try {
    const data = await notificationsApi.list({ page: 1, size: 5 }, { signal: controller.signal, errorNotification: 'silent', skipAuthRefresh: true })
    if (mySeq !== seq) return
    items.value = Array.isArray(data?.items) ? data.items : []
    syncNotificationUnread(Number(data?.unreadCount || 0))
    loadError.value = ''
  } catch (err) {
    if (mySeq !== seq || err?.code === 'ERR_CANCELED' || err?.name === 'AbortError') return
    loadError.value = '消息加载失败，请重试'
  } finally {
    if (mySeq === seq) { loading.value = false; controller = null }
  }
}
const formatMeta = formatNotificationMeta
function toggle() { open.value = !open.value; if (open.value) void fetchSummary() }
function go(path) { open.value = false; router.push(path) }
async function handleOpenItem(item) {
  if (!item) return
  if (!item.readAt) {
    try {
      const res = await notificationsApi.markRead(item.eventId, { errorNotification: 'silent' })
      const readAt = res?.readAt || new Date().toISOString()
      item.readAt = readAt
      syncNotificationUnread(typeof res?.unreadCount === 'number' ? res.unreadCount : Math.max(0, unreadCount.value - 1), { readEventId: item.eventId, readAt })
    } catch { /* navigate anyway */ }
  }
  const target = objectLocation(item.ref, { category: item.category, historyId: item.historyId })
  open.value = false
  if (target) router.push(target)
}
async function handleMarkAllRead() {
  if (markingAll.value || unreadCount.value === 0) return
  markingAll.value = true
  try {
    const res = await notificationsApi.markAllRead()
    const readAt = new Date().toISOString()
    items.value = items.value.map(i => (i.readAt ? i : { ...i, readAt }))
    syncNotificationUnread(Number(res?.unreadCount ?? 0), { readAll: true, readAt })
  } finally { markingAll.value = false }
}
const onDocumentClick = e => { if (open.value && rootRef.value && !rootRef.value.contains(e.target)) open.value = false }
const onKeydown = e => { if (e.key === 'Escape' && open.value) open.value = false }
const onVisibilityChange = () => { if (document.visibilityState === 'hidden') stopPolling(); else { void fetchSummary(); startPolling() } }

watch(notificationState.syncVersion, () => {
  const change = notificationState.lastChange.value
  if (!change || !items.value.length) return
  if (change.readAll) {
    items.value = items.value.map(i => (i.readAt ? i : { ...i, readAt: change.readAt || new Date().toISOString() }))
  } else if (change.readEventId) {
    items.value = items.value.map(i => (String(i.eventId) === String(change.readEventId) && !i.readAt ? { ...i, readAt: change.readAt || new Date().toISOString() } : i))
  }
})
watch(() => authStore?.currentUser?.userId, next => {
  seq++; abortInFlight(); stopPolling(); open.value = false; items.value = []; loadError.value = ''
  resetNotificationState()
  if (next) { void fetchSummary(); startPolling() }
})
onMounted(() => {
  document.addEventListener('click', onDocumentClick); document.addEventListener('keydown', onKeydown)
  document.addEventListener('visibilitychange', onVisibilityChange); void fetchSummary(); startPolling()
})
onBeforeUnmount(() => {
  seq++; abortInFlight(); stopPolling()
  document.removeEventListener('click', onDocumentClick); document.removeEventListener('keydown', onKeydown)
  document.removeEventListener('visibilitychange', onVisibilityChange)
})
defineExpose({ fetchSummary })
</script>

<style scoped>
.bell-wrap { position: relative; display: inline-flex; align-items: center; }
.bell-btn { width: 32px; height: 32px; border-radius: 6px; border: none; background: transparent; color: inherit; display: inline-flex; align-items: center; justify-content: center; cursor: pointer; position: relative; }
.bell-btn:hover, .bell-btn.open { background: rgba(255, 255, 255, 0.14); }
.bell-badge { position: absolute; top: 2px; right: 1px; min-width: 16px; height: 16px; padding: 0 4px; border-radius: 8px; background: var(--el-color-danger, #f56c6c); color: #fff; font-size: 10px; font-weight: 600; line-height: 16px; text-align: center; }
.bell-popover { position: absolute; top: calc(100% + 8px); right: 0; width: 372px; z-index: 300; background: var(--el-bg-color-overlay, #fff); border: 1px solid var(--el-border-color-light, #e4e7ed); border-radius: 8px; box-shadow: 0 6px 20px rgba(0, 0, 0, 0.12); color: var(--el-text-color-primary, #303133); }
.bell-pop-header, .bell-pop-footer { padding: 10px 14px; display: flex; align-items: center; justify-content: space-between; }
.bell-pop-header { border-bottom: 1px solid var(--el-border-color-lighter, #ebeef5); }
.bell-pop-title { font-weight: 600; font-size: 14px; }
.bell-pop-list { max-height: 330px; overflow-y: auto; }
.bell-pop-item { padding: 11px 14px; border-bottom: 1px solid var(--el-border-color-lighter, #ebeef5); cursor: pointer; display: flex; gap: 10px; align-items: flex-start; }
.bell-pop-item:hover { background: #f8fafc; }
.bell-pop-item.unread { background: #f0f7ff; }
.bell-pop-item.unread:hover { background: #e6f2ff; }
.unread-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--el-color-primary, #409eff); margin-top: 6px; flex: none; }
.unread-dot.read { background: transparent; }
.bell-pop-body { flex: 1; min-width: 0; }
.bell-pop-row1 { display: flex; align-items: center; gap: 6px; flex-wrap: wrap; font-size: 13px; font-weight: 500; line-height: 1.4; }
.bell-pop-meta { margin-top: 3px; font-size: 12px; color: var(--el-text-color-secondary, #909399); }
.pending-hint { color: #d46b08; }
.bell-pop-footer { border-top: 1px solid var(--el-border-color-lighter, #ebeef5); background: #fafbfc; border-radius: 0 0 8px 8px; font-size: 13px; }
.bell-pop-empty, .bell-pop-error { padding: 24px 14px; text-align: center; font-size: 13px; color: var(--el-text-color-secondary, #909399); }
.bell-pop-error { color: var(--el-color-danger, #f56c6c); display: flex; justify-content: center; gap: 8px; align-items: center; }
.bell-link { border: none; background: transparent; color: var(--el-color-primary, #409eff); cursor: pointer; font-size: 12.5px; padding: 0; }
.bell-link:disabled { color: var(--el-text-color-placeholder, #c0c4cc); cursor: not-allowed; }
</style>
