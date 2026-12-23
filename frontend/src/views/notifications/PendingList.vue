<template>
  <div class="pending-page">
    <div class="control-row">
      <div class="control-left">
        <el-select v-model="spaceFilter" placeholder="全部空间" aria-label="空间筛选" data-testid="pending-space-filter" style="width: 200px" @change="handleSpaceChange">
          <el-option label="全部空间" value="all" />
          <el-option v-for="s in spaceOptions" :key="s.id" :label="spaceOptionLabel(s)" :value="String(s.id)" />
        </el-select>
        <span class="pending-count">共 {{ total }} 项待处理</span>
      </div>
    </div>
    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon class="pending-alert">
      <el-button text type="primary" @click="loadPending">重试</el-button>
    </el-alert>
    <div v-else v-loading="loading" class="pending-list">
      <div v-for="item in items" :key="item.key" class="pending-row" data-testid="pending-item">
        <div class="pending-body">
          <div class="pending-title-row">
            <el-tag size="small" :type="item.category === 'QUALITY_STRONG' ? 'danger' : item.category === 'QUALITY_WEAK' ? 'warning' : 'info'">{{ categoryLabel(item.category) }}</el-tag>
            <span class="pending-title">{{ item.title }}</span>
            <el-tag v-if="item.spaceName" size="small" effect="plain">{{ item.spaceName }}</el-tag>
          </div>
          <div v-if="item.summary" class="pending-summary">{{ item.summary }}</div>
          <div v-if="item.openedAt" class="pending-meta">发现时间：{{ formatNotificationTime(item.openedAt) }}</div>
        </div>
        <el-button v-if="objectLocation(item.ref, { category: item.category, historyId: item.historyId })" size="small" type="primary" data-testid="pending-action" @click="handleOpen(item)">
          {{ item.actionLabel || '去处理' }}
        </el-button>
      </div>
      <div v-if="!loading && !items.length" class="pending-empty" data-testid="pending-empty">当前无待处理事项</div>
    </div>
    <div v-if="total > pageSize" class="pending-pager">
      <el-pagination background layout="total, prev, pager, next" :total="total" :current-page="page" :page-size="pageSize" @current-change="handlePageChange" />
    </div>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { getActivePinia } from 'pinia'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import { objectLocation } from '@/utils/objectLocation'
import { categoryLabel, formatNotificationTime, notificationsApi } from '@/api/notifications'

const route = useRoute(), router = useRouter(), pinia = getActivePinia()
const authStore = pinia ? useAuthStore(pinia) : null, spaceStore = pinia ? useSpaceStore(pinia) : null
const spaceOptions = computed(() => spaceStore?.items || [])
const spaceFilter = ref(route?.query?.spaceId ? String(route.query.spaceId) : 'all'), page = ref(1), pageSize = 20
const items = ref([]), total = ref(0), bySpace = ref({}), loading = ref(false), loadError = ref('')
let seq = 0, controller = null

const abortInFlight = () => { if (controller) { controller.abort(); controller = null } }
const spaceOptionLabel = s => (bySpace.value?.[String(s.id)] ? `${s.name} (${bySpace.value[String(s.id)]})` : s.name)
async function loadPending() {
  abortInFlight()
  const mySeq = ++seq
  controller = new AbortController()
  loading.value = true; loadError.value = ''
  try {
    const params = { page: page.value, size: pageSize }
    if (spaceFilter.value && spaceFilter.value !== 'all') params.spaceId = spaceFilter.value
    const data = await notificationsApi.listPending(params, { signal: controller.signal, errorNotification: 'silent' })
    if (mySeq !== seq) return
    items.value = Array.isArray(data?.items) ? data.items : []
    total.value = Number(data?.total || 0); bySpace.value = data?.bySpace || {}
  } catch (err) {
    if (mySeq !== seq || err?.code === 'ERR_CANCELED' || err?.name === 'AbortError') return
    items.value = []; total.value = 0; bySpace.value = {}; loadError.value = err?.message || '加载待处理列表失败，请重试'
  } finally {
    if (mySeq === seq) { loading.value = false; controller = null }
  }
}
const handleSpaceChange = () => { page.value = 1; void loadPending() }
const handlePageChange = next => { page.value = next; void loadPending() }
const handleOpen = item => { const t = objectLocation(item.ref, { category: item.category, historyId: item.historyId }); if (t) router.push(t) }
watch(() => authStore?.currentUser?.userId, () => {
  seq++; abortInFlight(); items.value = []; total.value = 0; bySpace.value = {}; spaceFilter.value = 'all'; page.value = 1
  if (authStore?.currentUser?.userId) void loadPending()
})
onMounted(() => { void loadPending() })
onBeforeUnmount(() => { seq++; abortInFlight() })
</script>

<style scoped>
.pending-page { width: 100%; }
.control-row { display: flex; align-items: center; justify-content: space-between; margin-bottom: 14px; }
.control-left { display: flex; align-items: center; gap: 12px; }
.pending-count { font-size: 13px; color: var(--el-text-color-secondary, #909399); }
.pending-alert { margin-bottom: 12px; }
.pending-list { display: flex; flex-direction: column; gap: 10px; }
.pending-row { display: flex; align-items: center; justify-content: space-between; gap: 16px; padding: 12px 16px; background: #fff; border: 1px solid var(--el-border-color-light, #e4e7ed); border-radius: 6px; }
.pending-body { flex: 1; min-width: 0; }
.pending-title-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 14px; }
.pending-title { font-weight: 500; }
.pending-summary { margin-top: 4px; font-size: 12.5px; color: var(--el-text-color-regular, #606266); }
.pending-meta { margin-top: 4px; font-size: 12px; color: var(--el-text-color-secondary, #909399); }
.pending-empty { padding: 30px; text-align: center; color: #389e0d; border: 1px solid var(--el-border-color-lighter, #ebeef5); border-radius: 6px; }
.pending-pager { margin-top: 16px; display: flex; justify-content: flex-end; }
</style>
