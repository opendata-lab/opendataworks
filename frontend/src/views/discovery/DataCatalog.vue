<template>
  <div class="catalog-page">
    <div v-if="noSpaces" class="state-box">
      <h3>暂无可访问空间</h3>
      <p>你还没有加入任何空间，请联系空间管理员。</p>
      <router-link class="state-link" to="/my-access">查看我的权限</router-link>
    </div>

    <template v-else>
      <div class="filter-bar">
        <input v-model="keywordInput" class="catalog-filter-input" type="text" placeholder="筛选表名、中文名、字段..."
          aria-label="筛选数据目录" autocomplete="off" spellcheck="false" @input="onKeywordInput" @keydown.enter="applyKeyword" />
        <select class="filter-select" aria-label="空间范围" :value="state.spaceId" @change="onSpaceChange($event.target.value)">
          <option value="">我的全部空间</option>
          <option v-for="sp in spaces.items" :key="sp.id" :value="String(sp.id)">{{ sp.name }}</option>
        </select>
        <select class="filter-select" aria-label="数据源" :value="state.sourceId" @change="pushQuery({ sourceId: $event.target.value, db: '', page: 1 })">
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
        <span v-if="activeTreeLabel" class="active-chip">
          {{ activeTreeLabel }}
          <button type="button" class="chip-close" aria-label="清除目录节点筛选" @click="clearTreeFilter">×</button>
        </span>
        <button v-if="hasAnyFilter" type="button" class="clear-btn" @click="clearAllFilters">清除筛选</button>
      </div>

      <div class="catalog-layout">
        <aside class="catalog-tree-card">
          <div class="dim-switch" role="tablist">
            <button type="button" class="dim-btn" :class="{ active: state.dim === 'source' }" @click="switchDim('source')">数据源/库</button>
            <button type="button" class="dim-btn" :class="{ active: state.dim === 'layer' }" @click="switchDim('layer')">数仓分层</button>
            <button type="button" class="dim-btn" :class="{ active: state.dim === 'domain' }" @click="switchDim('domain')">业务/数据域</button>
          </div>
          <button type="button" class="tree-node" :class="{ active: !hasTreeSelection }" @click="clearTreeFilter">
            <span>全部可见表</span><span class="tree-count">{{ tree.totalTables }}</span>
          </button>

          <div v-if="treeError" class="tree-error">目录树加载失败</div>
          <template v-else>
            <template v-for="node in currentTreeNodes" :key="node.key">
              <button type="button" class="tree-node" :class="{ active: isNodeActive(node) }" @click="selectTreeNode(node)">
                <span class="tree-label">{{ node.children?.length ? '▾ ' : '' }}{{ node.label }}</span>
                <span class="tree-count">{{ node.count }}</span>
              </button>
              <button v-for="child in node.children || []" :key="child.key" type="button" class="tree-node child"
                :class="{ active: isNodeActive(child, node) }" @click="selectTreeNode(child, node)">
                <span class="tree-label">{{ child.label }}</span>
                <span class="tree-count">{{ child.count }}</span>
              </button>
            </template>
          </template>
        </aside>

        <section class="catalog-results">
          <div v-if="loading" class="state-box" role="status">正在加载数据目录…</div>
          <div v-else-if="errorState" class="state-box" role="alert">
            <p>{{ errorState.message }}</p>
            <button v-if="errorState.retryable" type="button" class="retry-btn" @click="fetchAll">重试</button>
          </div>
          <div v-else-if="!items.length" class="state-box">
            当前筛选下暂无可见数据表 · <router-link class="state-link" to="/my-access">查看我的权限</router-link>
          </div>
          <div v-else class="results-list">
            <TableResultRow v-for="item in items" :key="item.ref.id" :item="item" :keyword="state.q"
              :current-space-id="spaces.currentSpaceId" :preferred-space-id="state.spaceId" />
            <el-pagination v-if="total > size" class="results-pager" :current-page="state.page" :page-size="size" :total="total" layout="prev, pager, next, total" @current-change="(p) => pushQuery({ page: p })" />
          </div>
        </section>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { portalSearchApi } from '@/api/portalSearch'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import TableResultRow from '@/components/TableResultRow.vue'

const route = useRoute(), router = useRouter(), auth = useAuthStore(), spaces = useSpaceStore()
const tree = ref({ totalTables: 0, sources: [], layers: [], domains: [] })
const items = ref([]), facets = ref({ sources: [], layers: [], owners: [] }), total = ref(0)
const loading = ref(false), treeError = ref(false), errorState = ref(null), size = 20
let controller = null, seq = 0, kwTimer = null

const state = computed(() => ({
  dim: ['source', 'layer', 'domain'].includes(route.query.dim) ? route.query.dim : 'source',
  q: String(route.query.q || '').trim(),
  spaceId: String(route.query.spaceId || ''),
  sourceId: String(route.query.sourceId || ''), db: String(route.query.db || ''),
  layer: String(route.query.layer || ''),
  businessDomain: String(route.query.businessDomain || ''), dataDomain: String(route.query.dataDomain || ''),
  owner: String(route.query.owner || ''),
  page: Math.max(1, Number.parseInt(String(route.query.page || '1'), 10) || 1)
}))

const keywordInput = ref(state.value.q)
watch(() => state.value.q, (v) => { if (v !== keywordInput.value) keywordInput.value = v })

const noSpaces = computed(() => spaces.loaded && !spaces.failed && spaces.items.length === 0)
const currentTreeNodes = computed(() => (state.value.dim === 'source' ? tree.value.sources : state.value.dim === 'layer' ? tree.value.layers : tree.value.domains) || [])
const hasTreeSelection = computed(() => Boolean(state.value.sourceId || state.value.db || state.value.layer || state.value.businessDomain || state.value.dataDomain))
const hasAnyFilter = computed(() => Boolean(state.value.q || state.value.spaceId || state.value.owner || hasTreeSelection.value))
const activeTreeLabel = computed(() => (state.value.dataDomain ? `${state.value.businessDomain || '未归类'} / ${state.value.dataDomain}` : state.value.businessDomain || state.value.db || state.value.layer || ''))

function pushQuery(patch) {
  const next = { ...state.value, ...patch }, query = {}
  if (next.dim && next.dim !== 'source') query.dim = next.dim
  for (const k of ['q', 'spaceId', 'sourceId', 'db', 'layer', 'businessDomain', 'dataDomain', 'owner']) {
    if (next[k]) query[k] = next[k]
  }
  if (next.page > 1) query.page = String(next.page)
  router.push({ path: '/catalog', query })
}

const applyKeyword = () => { if (kwTimer) { clearTimeout(kwTimer); kwTimer = null } pushQuery({ q: keywordInput.value.trim(), page: 1 }) }
const onKeywordInput = () => { if (kwTimer) clearTimeout(kwTimer); kwTimer = setTimeout(applyKeyword, 200) }
const switchDim = (dim) => pushQuery({ dim, sourceId: '', db: '', layer: '', businessDomain: '', dataDomain: '', page: 1 })
const onSpaceChange = (spaceId) => pushQuery({ spaceId, sourceId: '', db: '', layer: '', businessDomain: '', dataDomain: '', owner: '', page: 1 })
const clearTreeFilter = () => pushQuery({ sourceId: '', db: '', layer: '', businessDomain: '', dataDomain: '', page: 1 })
const clearAllFilters = () => { keywordInput.value = ''; pushQuery({ q: '', spaceId: '', sourceId: '', db: '', layer: '', businessDomain: '', dataDomain: '', owner: '', page: 1 }) }

function isNodeActive(node, parent = null) {
  if (node.key.startsWith('source:')) return state.value.sourceId === node.sourceId && !state.value.db
  if (node.key.startsWith('db:')) return state.value.sourceId === node.sourceId && state.value.db === node.db
  if (node.key.startsWith('layer:')) return state.value.layer === node.label
  if (node.key.startsWith('bdom:')) return state.value.businessDomain === node.label && !state.value.dataDomain
  return Boolean(node.key.startsWith('ddom:') && parent && state.value.businessDomain === parent.label && state.value.dataDomain === node.label)
}

function selectTreeNode(node, parent = null) {
  if (node.key.startsWith('source:')) pushQuery({ sourceId: node.sourceId, db: '', page: 1 })
  else if (node.key.startsWith('db:')) pushQuery({ sourceId: node.sourceId, db: node.db, page: 1 })
  else if (node.key.startsWith('layer:')) pushQuery({ layer: node.label, page: 1 })
  else if (node.key.startsWith('bdom:')) pushQuery({ businessDomain: node.label, dataDomain: '', page: 1 })
  else if (node.key.startsWith('ddom:') && parent) pushQuery({ businessDomain: parent.label, dataDomain: node.label, page: 1 })
}

async function fetchAll() {
  if (controller) controller.abort()
  const callSeq = ++seq
  errorState.value = null; treeError.value = false
  if (noSpaces.value) { tree.value = { totalTables: 0, sources: [], layers: [], domains: [] }; items.value = []; total.value = 0; return }
  controller = new AbortController()
  loading.value = true
  try {
    const s = state.value
    const [treeRes, tableRes] = await Promise.all([
      portalSearchApi.catalogTree({ spaceId: s.spaceId, q: s.q }, controller.signal),
      portalSearchApi.catalogTables({ spaceId: s.spaceId, sourceId: s.sourceId, db: s.db, layer: s.layer, businessDomain: s.businessDomain, dataDomain: s.dataDomain, owner: s.owner, q: s.q, page: s.page, size }, controller.signal)
    ])
    if (callSeq !== seq) return
    tree.value = treeRes || { totalTables: 0, sources: [], layers: [], domains: [] }
    items.value = tableRes?.items || []; facets.value = tableRes?.facets || { sources: [], layers: [], owners: [] }; total.value = tableRes?.total || 0
  } catch (err) {
    if (callSeq !== seq || err?.name === 'AbortError' || err?.code === 'ERR_CANCELED') return
    treeError.value = true
    errorState.value = err?.response?.status === 403 ? { message: '无权访问所选空间或数据源', retryable: false } : { message: err?.message || '数据目录加载失败', retryable: true }
    items.value = []; total.value = 0
  } finally { if (callSeq === seq) loading.value = false }
}

watch(() => [route.fullPath, auth.currentUser?.userId, noSpaces.value], fetchAll, { immediate: true })
onBeforeUnmount(() => { if (kwTimer) clearTimeout(kwTimer); if (controller) controller.abort(); seq++ })
</script>

<style scoped>
.catalog-page { max-width: 1280px; margin: 0 auto; display: flex; flex-direction: column; gap: 14px; }
.filter-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.catalog-filter-input { height: 32px; width: 220px; padding: 0 10px; border: 1px solid #dcdfe6; border-radius: 4px; background: #fff; font-size: 12.5px; outline: none; }
.catalog-filter-input:focus { border-color: #409eff; }
.filter-select { height: 32px; padding: 0 8px; border: 1px solid #dcdfe6; border-radius: 4px; background: #fff; font-size: 12.5px; color: #606266; }
.active-chip { display: inline-flex; align-items: center; gap: 4px; padding: 2px 8px; border-radius: 4px; font-size: 12px; color: #2b6cb0; background: #ebf8ff; border: 1px solid #bee3f8; }
.chip-close { border: none; background: transparent; cursor: pointer; color: inherit; font-size: 13px; padding: 0; }
.clear-btn, .state-link { border: none; background: transparent; color: #409eff; font-size: 12.5px; cursor: pointer; text-decoration: none; }
.retry-btn { margin-top: 8px; height: 30px; padding: 0 12px; border: 1px solid #dcdfe6; border-radius: 4px; background: #fff; cursor: pointer; }
.catalog-layout { display: grid; grid-template-columns: 236px minmax(0, 1fr); gap: 14px; align-items: start; }
.catalog-tree-card { background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 12px; }
.dim-switch { display: grid; grid-template-columns: repeat(3, 1fr); background: #f1f5f9; padding: 2px; border-radius: 6px; margin-bottom: 10px; }
.dim-btn { border: none; background: transparent; padding: 5px 4px; font-size: 11.5px; border-radius: 4px; cursor: pointer; color: #606266; white-space: nowrap; }
.dim-btn.active { background: #fff; color: #2c5282; font-weight: 600; box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08); }
.tree-node { width: 100%; border: none; background: transparent; padding: 6px 8px; border-radius: 5px; display: flex; align-items: center; justify-content: space-between; font-size: 13px; color: #303133; cursor: pointer; text-align: left; }
.tree-node:hover { background: #f8fafc; }
.tree-node.active { background: #ecf5ff; color: #409eff; font-weight: 600; }
.tree-node.child { padding-left: 22px; font-size: 12.5px; }
.tree-label { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tree-count { font-size: 11px; color: #718096; flex: none; margin-left: 6px; }
.tree-error { padding: 12px 6px; font-size: 12px; color: #f5222d; }
.results-list { display: flex; flex-direction: column; gap: 10px; }
.state-box { background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 36px 20px; text-align: center; color: #718096; font-size: 13px; }
.state-box h3 { margin: 0 0 8px; font-size: 15px; color: #1a202c; }
.results-pager { margin-top: 6px; justify-content: flex-end; }
</style>
