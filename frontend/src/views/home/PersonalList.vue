<template>
  <div class="personal-list">
    <div class="sec-head"><h3 class="sec-title">{{ isRecent ? '最近访问' : '我的收藏' }}</h3></div>
    <div class="surface-box">
      <div v-if="error" class="box-state box-state--error">
        <span>{{ isRecent ? '最近访问' : '我的收藏' }}加载失败</span><button type="button" class="text-link" @click="load">重试</button>
      </div>
      <div v-else-if="loading && !items.length" class="box-state">加载中…</div>
      <div v-else-if="items.length" class="item-list">
        <div v-for="item in items" :key="refKey(item.ref)" class="item-row" data-testid="personal-item" @click="open(item.ref)">
          <div class="item-row-left">
            <span class="type-ico" :class="`type-${String(item.ref?.type || '').toLowerCase()}`">{{ TYPE_SHORT[item.ref?.type] || item.ref?.type }}</span>
            <div class="item-text">
              <div class="item-name">{{ item.ref?.type === 'TABLE' && item.db ? `${item.db}.${item.name}` : item.name }}</div>
              <div class="item-sub">
                <span v-if="item.spaceName" class="tag tag-gray">{{ item.spaceName }}</span>
                <span>{{ isRecent ? (item.sub || TYPE_FULL[item.ref?.type]) : TYPE_FULL[item.ref?.type] }}</span>
              </div>
            </div>
          </div>
          <div class="item-row-right">
            <span>{{ formatTime(item.time) }}</span>
            <FavoriteButton v-if="!isRecent" :object-ref="item.ref" :model-value="true" />
          </div>
        </div>
      </div>
      <div v-else class="box-state">{{ isRecent ? '暂无最近访问记录' : '暂无收藏' }}</div>
    </div>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import FavoriteButton from '@/components/FavoriteButton.vue'
import { personalObjectsApi, onFavoriteChanged } from '@/api/personalObjects'
import { formatNotificationTime } from '@/api/notifications'
import { objectLocation, refKey } from '@/utils/objectLocation'

// Backend caps one request at 50 items.
const LIMIT = 50
const TYPE_SHORT = { TABLE: '表', WORKFLOW: '流程', TASK: '任务', QUERY_HISTORY: '查询' }
const TYPE_FULL = { TABLE: '数据表', WORKFLOW: '工作流', TASK: '任务', QUERY_HISTORY: '查询历史' }

const route = useRoute()
const router = useRouter()
const isRecent = computed(() => route.meta?.personalKind !== 'favorite')
const items = ref([])
const loading = ref(false)
const error = ref(false)
let ctrl = null

const formatTime = (v) => (v ? formatNotificationTime(v).slice(5) : '')
const open = (r) => { const loc = objectLocation(r); if (loc) router.push(loc) }

async function load() {
  ctrl?.abort()
  ctrl = new AbortController()
  const signal = ctrl.signal
  loading.value = true
  error.value = false
  try {
    const rows = await personalObjectsApi.list(isRecent.value ? 'recent' : 'favorite', LIMIT, signal)
    if (signal.aborted) return
    items.value = Array.isArray(rows) ? rows : []
  } catch (e) {
    if (!signal.aborted) error.value = true
  } finally {
    if (!signal.aborted) loading.value = false
  }
}

const unsub = onFavoriteChanged(({ ref: changed, favorite }) => {
  if (!isRecent.value && !favorite) items.value = items.value.filter((i) => refKey(i.ref) !== refKey(changed))
})
watch(isRecent, () => { items.value = []; load() }, { immediate: true })
onBeforeUnmount(() => { ctrl?.abort(); unsub?.() })
</script>

<style scoped>
.personal-list { max-width: 880px; margin: 0 auto; padding: 4px 0 24px; }
.sec-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-bottom: 10px; }
.sec-title { margin: 0; font-size: 14px; font-weight: 600; color: var(--odw-text-primary, #1a202c); }
.surface-box { background: #fff; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; overflow: hidden; }
.box-state { padding: 30px 16px; text-align: center; font-size: 13px; color: var(--odw-text-secondary, #718096); display: flex; align-items: center; justify-content: center; gap: 8px; }
.box-state--error { color: #cf1322; }
.text-link { border: none; background: none; color: var(--el-color-primary, #2b6cb0); cursor: pointer; padding: 0; font-size: 13px; }
.item-list { display: flex; flex-direction: column; padding: 4px 0; }
.item-row { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 8px 12px; cursor: pointer; transition: background 0.15s; }
.item-row:hover { background: #f8fafc; }
.item-row + .item-row { border-top: 1px solid #f1f5f9; }
.item-row-left { display: flex; align-items: center; gap: 9px; min-width: 0; flex: 1; }
.item-text { min-width: 0; flex: 1; }
.item-name { font-size: 13.5px; font-weight: 500; color: var(--odw-text-primary, #1a202c); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.item-sub { font-size: 12px; color: var(--odw-text-secondary, #718096); display: flex; align-items: center; gap: 6px; margin-top: 2px; }
.item-row-right { display: flex; align-items: center; gap: 8px; flex: none; font-size: 12px; color: var(--odw-text-secondary, #718096); }
.type-ico { width: 28px; height: 26px; border-radius: 6px; display: inline-flex; align-items: center; justify-content: center; flex: none; font-size: 11px; font-weight: 600; }
.type-table { background: #e8f4fd; color: #1890ff; }
.type-workflow { background: #f0f5ff; color: #2f54eb; }
.type-task { background: #f9f0ff; color: #722ed1; }
.type-query_history { background: #e6fffb; color: #08979c; }
.tag { display: inline-flex; align-items: center; padding: 1px 7px; border-radius: 4px; font-size: 12px; line-height: 18px; border: 1px solid transparent; white-space: nowrap; }
.tag-gray { color: #4a5568; background: #edf2f7; border-color: #e2e8f0; }
</style>
