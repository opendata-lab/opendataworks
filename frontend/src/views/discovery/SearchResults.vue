<template>
  <div class="search-page">
    <div v-if="noSpaces" class="state-box">
      <h3>暂无可访问空间</h3>
      <p>你还没有加入任何空间，请联系空间管理员。</p>
      <router-link class="state-link" to="/my-access">查看我的权限</router-link>
    </div>

    <template v-else>
      <div class="search-controls">
        <div class="search-bar-row">
          <GlobalSearch ref="searchBox" variant="results" :model-value="state.q" :scope="state.scope" :space-id="state.spaceId" :current-space-id="spaces.currentSpaceId" :navigate-on-submit="false" @submit="onSearchSubmit" />
          <select class="filter-select scope-select" aria-label="空间范围" :value="scopeSelectValue" @change="onScopeChange($event.target.value)">
            <option value="all">我的全部空间</option>
            <option v-for="sp in spaces.items" :key="sp.id" :value="`space:${sp.id}`">{{ sp.name }}</option>
          </select>
          <button type="button" class="search-btn" @click="searchBox?.submitCurrent?.()">搜索</button>
        </div>

        <div class="search-tabs" role="tablist">
          <button v-for="tab in tabs" :key="tab.key" type="button" role="tab" class="tab-btn"
            :class="{ active: state.type === tab.key }" :aria-selected="String(state.type === tab.key)" @click="pushQuery({ type: tab.key, page: 1 })">
            {{ tab.label }} <span class="tab-count">{{ tab.count }}</span>
          </button>
        </div>

        <div v-if="state.type === 'all' || state.type === 'table'" class="filter-bar">
          <select class="filter-select" aria-label="数据源" :value="state.sourceId" @change="pushQuery({ sourceId: $event.target.value, page: 1 })">
            <option value="">全部数据源</option>
            <option v-for="src in facets.sources" :key="src.id" :value="src.id">{{ src.name }}（{{ src.spaceName }}）</option>
          </select>
          <select class="filter-select" aria-label="分层" :value="state.layer" @change="pushQuery({ layer: $event.target.value, page: 1 })">
            <option value="">全部分层</option>
            <option v-for="l in facets.layers" :key="l" :value="l">{{ l }}</option>
          </select>
          <select class="filter-select" aria-label="负责人" :value="state.owner" @change="pushQuery({ owner: $event.target.value, page: 1 })">
            <option value="">全部负责人</option>
            <option v-for="o in facets.owners" :key="o" :value="o">{{ o }}</option>
          </select>
          <button v-if="hasTableFilters" type="button" class="clear-btn" @click="pushQuery({ sourceId: '', layer: '', owner: '', page: 1 })">清除筛选</button>
        </div>
      </div>

      <div v-if="!state.q" class="state-box">请输入关键词搜索可见的表、工作流或任务。</div>
      <div v-else-if="loading" class="state-box" role="status">正在搜索…</div>
      <div v-else-if="errorState" class="state-box" role="alert">
        <p>{{ errorState.message }}</p>
        <button v-if="errorState.retryable" type="button" class="retry-btn" @click="fetchResults">重试</button>
      </div>
      <div v-else-if="!items.length" class="state-box">
        未找到符合条件的可见对象 · <router-link class="state-link" to="/my-access">查看我的权限</router-link>
      </div>
      <div v-else class="results-list">
        <template v-for="item in items" :key="`${item.ref.type}:${item.ref.spaceId}:${item.ref.id}`">
          <TableResultRow v-if="item.ref.type === 'TABLE'" :item="item" :keyword="state.q"
            :current-space-id="spaces.currentSpaceId" :preferred-space-id="state.scope === 'all' ? '' : state.spaceId" />
          <article v-else class="result-card">
            <div class="result-row-head">
              <div class="result-title-group">
                <span class="tag" :class="item.ref.type === 'WORKFLOW' ? 'tag-purple' : 'tag-green'">{{ item.ref.type === 'WORKFLOW' ? '工作流' : '任务' }}</span>
                <router-link class="result-title" :to="objectLocation(item.ref)">
                  <template v-for="(seg, idx) in highlightSegments(item.name, state.q)" :key="idx">
                    <mark v-if="seg.match" class="hl">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template>
                  </template>
                </router-link>
                <span v-if="item.extra" class="tag tag-gray">{{ item.extra }}</span>
              </div>
              <FavoriteButton :object-ref="item.ref" :model-value="Boolean(item.favorite)" />
            </div>
            <div v-if="item.comment" class="result-desc">{{ item.comment }}</div>
            <div class="result-meta"><span class="tag tag-gray">{{ item.spaceName }}</span><span v-if="item.owner">负责人 {{ item.owner }}</span></div>
          </article>
        </template>
        <el-pagination v-if="total > size" class="results-pager" :current-page="state.page" :page-size="size" :total="total" layout="prev, pager, next, total" @current-change="(p) => pushQuery({ page: p })" />
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, inject, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { portalSearchApi } from '@/api/portalSearch'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import { highlightSegments, objectLocation } from '@/utils/objectLocation'
import GlobalSearch from '@/components/GlobalSearch.vue'
import TableResultRow from '@/components/TableResultRow.vue'
import FavoriteButton from '@/components/FavoriteButton.vue'
import { PORTAL_SEARCH_FOCUS_KEY } from '@/utils/portalSearchFocus'

const route = useRoute(), router = useRouter(), auth = useAuthStore(), spaces = useSpaceStore()
const searchBox = ref(null), items = ref([]), total = ref(0), loading = ref(false), errorState = ref(null)
const counts = ref({ all: 0, table: 0, workflow: 0, task: 0 })
const facets = ref({ sources: [], layers: [], owners: [] })
const size = 20
let controller = null, seq = 0

const state = computed(() => {
  const scope = ['all', 'current', 'space'].includes(route.query.scope) ? route.query.scope : 'all'
  const type = ['all', 'table', 'workflow', 'task'].includes(route.query.type) ? route.query.type : 'all'
  return {
    q: String(route.query.q || '').trim(), type, scope,
    spaceId: scope === 'all' ? '' : String(route.query.spaceId || ''),
    sourceId: String(route.query.sourceId || ''), layer: String(route.query.layer || ''), owner: String(route.query.owner || ''),
    page: Math.max(1, Number.parseInt(String(route.query.page || '1'), 10) || 1)
  }
})

const noSpaces = computed(() => spaces.loaded && !spaces.failed && spaces.items.length === 0)
const scopeSelectValue = computed(() => (state.value.scope === 'all' ? 'all' : state.value.spaceId ? `space:${state.value.spaceId}` : 'all'))
const hasTableFilters = computed(() => Boolean(state.value.sourceId || state.value.layer || state.value.owner))
const tabs = computed(() => [
  { key: 'all', label: '全部', count: counts.value.all || 0 },
  { key: 'table', label: '表', count: counts.value.table || 0 },
  { key: 'workflow', label: '工作流', count: counts.value.workflow || 0 },
  { key: 'task', label: '任务', count: counts.value.task || 0 }
])

function pushQuery(patch) {
  const next = { ...state.value, ...patch }, query = { type: next.type || 'all', scope: next.scope || 'all' }
  if (next.q) query.q = next.q
  if (query.scope !== 'all' && next.spaceId) query.spaceId = next.spaceId
  if (next.sourceId) query.sourceId = next.sourceId
  if (next.layer) query.layer = next.layer
  if (next.owner) query.owner = next.owner
  if (next.page > 1) query.page = String(next.page)
  router.push({ path: '/search', query })
}

const onSearchSubmit = ({ q }) => pushQuery({ q, page: 1 })
function onScopeChange(val) {
  const clear = { sourceId: '', layer: '', owner: '', page: 1 }
  if (val === 'all') pushQuery({ scope: 'all', spaceId: '', ...clear })
  else if (val.startsWith('space:')) pushQuery({ scope: 'space', spaceId: val.slice(6), ...clear })
}

async function fetchResults() {
  if (controller) controller.abort()
  const callSeq = ++seq
  errorState.value = null
  if (noSpaces.value || !state.value.q) {
    items.value = []; counts.value = { all: 0, table: 0, workflow: 0, task: 0 }; facets.value = { sources: [], layers: [], owners: [] }; total.value = 0; loading.value = false
    return
  }
  controller = new AbortController()
  loading.value = true
  try {
    const s = state.value
    const params = { mode: 'results', q: s.q, type: s.type, scope: s.scope, page: s.page, size, sourceId: s.sourceId, layer: s.layer, owner: s.owner }
    if (s.scope !== 'all' && s.spaceId) params.spaceId = s.spaceId
    const res = await portalSearchApi.search(params, controller.signal)
    if (callSeq !== seq) return
    items.value = res?.items || []; counts.value = res?.counts || { all: 0, table: 0, workflow: 0, task: 0 }
    facets.value = res?.facets || { sources: [], layers: [], owners: [] }; total.value = res?.total || 0
  } catch (err) {
    if (callSeq !== seq || err?.name === 'AbortError' || err?.code === 'ERR_CANCELED') return
    errorState.value = err?.response?.status === 403 ? { message: '无权访问所选空间或对象', retryable: false } : { message: err?.message || '搜索服务加载失败', retryable: true }
    items.value = []; total.value = 0
  } finally { if (callSeq === seq) loading.value = false }
}

watch(() => [route.fullPath, auth.currentUser?.userId, noSpaces.value], fetchResults, { immediate: true })
const searchFocusRegistry = inject(PORTAL_SEARCH_FOCUS_KEY, null)
onMounted(() => searchFocusRegistry?.register(() => searchBox.value?.focus?.()))
onBeforeUnmount(() => { searchFocusRegistry?.unregister(); if (controller) controller.abort(); seq++ })
</script>

<style scoped>
.search-page { max-width: 1280px; margin: 0 auto; display: flex; flex-direction: column; gap: 14px; }
.search-controls { display: flex; flex-direction: column; gap: 10px; }
.search-bar-row { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; }
.search-btn { height: 36px; padding: 0 14px; border: 1px solid #2c5282; border-radius: 4px; background: #2c5282; color: #fff; font-size: 13px; cursor: pointer; }
.search-btn:hover { background: #3a6baa; }
.search-tabs { display: flex; gap: 4px; border-bottom: 1px solid #ebeef5; }
.tab-btn { padding: 8px 14px; border: none; background: transparent; font-size: 13.5px; font-weight: 500; color: #606266; cursor: pointer; border-bottom: 2px solid transparent; margin-bottom: -1px; display: inline-flex; align-items: center; gap: 5px; }
.tab-btn:hover, .tab-btn.active { color: #409eff; }
.tab-btn.active { border-bottom-color: #409eff; font-weight: 600; }
.tab-count { font-size: 11px; padding: 0 6px; border-radius: 10px; background: #edf2f7; color: #718096; }
.tab-btn.active .tab-count { background: #ecf5ff; color: #409eff; }
.filter-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.filter-select { height: 32px; padding: 0 8px; border: 1px solid #dcdfe6; border-radius: 4px; background: #fff; font-size: 12.5px; color: #606266; }
.scope-select { height: 36px; }
.clear-btn, .state-link { border: none; background: transparent; color: #409eff; font-size: 12.5px; cursor: pointer; text-decoration: none; }
.retry-btn { margin-top: 8px; height: 30px; padding: 0 12px; border: 1px solid #dcdfe6; border-radius: 4px; background: #fff; cursor: pointer; }
.results-list { display: flex; flex-direction: column; gap: 10px; }
.result-card { background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 14px 16px; }
.result-row-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.result-title-group { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.result-title { font-size: 15px; font-weight: 600; color: #2c5282; text-decoration: none; }
.result-title:hover { text-decoration: underline; }
.result-desc { margin-top: 5px; font-size: 13px; color: #606266; }
.result-meta { margin-top: 7px; font-size: 12px; color: #718096; display: flex; align-items: center; gap: 8px; }
.tag { display: inline-flex; align-items: center; padding: 1px 7px; border-radius: 4px; font-size: 12px; border: 1px solid transparent; }
.tag-purple { color: #531dab; background: #f9f0ff; border-color: #d3adf7; }
.tag-green { color: #389e0d; background: #f6ffed; border-color: #b7eb8f; }
.tag-gray { color: #4a5568; background: #edf2f7; border-color: #e2e8f0; }
.hl { background: #fef08a; color: #713f12; padding: 0 2px; border-radius: 2px; font-weight: 600; }
.state-box { background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 36px 20px; text-align: center; color: #718096; font-size: 13px; }
.state-box h3 { margin: 0 0 8px; font-size: 15px; color: #1a202c; }
.results-pager { margin-top: 6px; justify-content: flex-end; }
</style>
