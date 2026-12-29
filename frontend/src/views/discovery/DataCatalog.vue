<template>
  <div class="catalog-page">
    <div v-if="noSpaces" class="state-box">
      <h3>暂无可访问空间</h3>
      <p>你还没有加入任何空间，请联系空间管理员。</p>
      <router-link class="state-link" to="/my-access">查看我的权限</router-link>
    </div>

    <template v-else>
      <div class="filter-bar">
        <input v-model="keywordInput" class="catalog-filter-input" type="text" placeholder="筛选表名、中文名、字段…"
          aria-label="筛选数据目录" autocomplete="off" spellcheck="false" @input="onKeywordInput" @keydown.enter="applyKeyword" />
        <select class="filter-select" aria-label="业务域" :value="state.businessDomain" @change="onBusinessDomainChange($event.target.value)">
          <option value="">全部业务域</option>
          <option v-for="b in businessDomainOptions" :key="b" :value="b">{{ b }}</option>
        </select>
        <select class="filter-select" aria-label="数据域" :value="state.dataDomain" @change="pushQuery({ dataDomain: $event.target.value, page: 1 })">
          <option value="">全部数据域</option>
          <option v-for="d in dataDomainOptions" :key="d" :value="d">{{ d }}</option>
        </select>
        <select class="filter-select" aria-label="分层" :value="state.layer" @change="pushQuery({ layer: $event.target.value, page: 1 })">
          <option value="">全部分层</option>
          <option v-for="l in facets.layers" :key="l" :value="l">{{ l }}</option>
        </select>
        <select class="filter-select" aria-label="数据源" :value="state.sourceId" @change="pushQuery({ sourceId: $event.target.value, db: '', page: 1 })">
          <option value="">全部数据源</option>
          <option v-for="src in facets.sources" :key="src.id" :value="src.id">{{ src.name }}（{{ src.spaceName }}）</option>
        </select>
        <select class="filter-select" aria-label="负责人" :value="state.owner" @change="pushQuery({ owner: $event.target.value, page: 1 })">
          <option value="">全部负责人</option>
          <option v-for="o in facets.owners" :key="o" :value="o">{{ o }}</option>
        </select>
        <label class="fav-toggle">
          <input type="checkbox" aria-label="只看收藏" :checked="state.favoriteOnly" @change="pushQuery({ favoriteOnly: $event.target.checked, page: 1 })" />
          只看收藏
        </label>
        <span v-if="state.db" class="active-chip">
          {{ state.db }}
          <button type="button" class="chip-close" aria-label="清除库筛选" @click="pushQuery({ db: '', page: 1 })">×</button>
        </span>
        <button v-if="hasAnyFilter" type="button" class="clear-btn" @click="clearAllFilters">清除筛选</button>
        <span class="filter-spacer" />
        <select class="filter-select sort-select" aria-label="排序" :value="state.sort" @change="pushQuery({ sort: $event.target.value, page: 1 })">
          <option v-for="opt in CATALOG_SORT_OPTIONS" :key="opt.value" :value="opt.value">{{ opt.label }}</option>
        </select>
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
          <div v-else-if="!tableRows.length" class="state-box">
            当前筛选下暂无可见数据表 · <router-link class="state-link" to="/my-access">查看我的权限</router-link>
          </div>
          <div v-else class="results-list">
            <div class="catalog-table-wrap">
              <table class="catalog-table">
                <thead>
                  <tr>
                    <th>表</th>
                    <th>分层</th>
                    <th>业务域 / 数据域</th>
                    <th>负责人</th>
                    <th class="num" title="来自 Doris 审计日志，含查询和任务读写，近 30 个自然日">近 30 天访问 ⓘ</th>
                    <th>最近更新</th>
                  </tr>
                </thead>
                <tbody>
                  <tr v-for="row in tableRows" :key="row.item.ref.id" class="catalog-row">
                    <td>
                      <div class="table-name-row">
                        <FavoriteButton v-if="row.defaultSpace" :object-ref="row.defaultSpace.ref"
                          :model-value="Boolean(row.defaultSpace.favorite)" @change="onFavoriteChange" />
                        <router-link v-if="row.tableLink" class="table-link" :to="row.tableLink">
                          <template v-for="(seg, idx) in highlightSegments(row.item.name, state.q)" :key="idx">
                            <mark v-if="seg.match" class="hl">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template>
                          </template>
                        </router-link>
                      </div>
                      <div class="table-sub">
                        <template v-if="row.item.comment">
                          <template v-for="(seg, idx) in highlightSegments(row.item.comment, state.q)" :key="idx">
                            <mark v-if="seg.match" class="hl">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template>
                          </template>
                        </template>
                        <template v-else>—</template>
                        <template v-if="row.item.db"> · {{ row.item.db }}</template>
                      </div>
                      <div v-if="row.matchedFields.length" class="field-hits">
                        <span v-for="f in row.matchedFields" :key="f.fieldName" class="field-hit-chip">
                          字段 {{ f.fieldName }}
                        </span>
                      </div>
                    </td>
                    <td>{{ row.item.layer || '—' }}</td>
                    <td>{{ row.domainText }}</td>
                    <td>{{ row.item.owner || '—' }}</td>
                    <td class="num">
                      <span v-if="row.metric?.accessCount30d == null" class="pill dim" :title="unknownReason(row.metric)">未知</span>
                      <span v-else-if="row.metric.accessCount30d === 0" class="heat-cell" :title="coverageTooltip(row.metric)">
                        <span v-if="row.metric.partialAccessStats" class="pill warn partial-tag">仅已同步</span>
                        <span class="muted">0</span>
                      </span>
                      <span v-else class="heat-cell" :title="coverageTooltip(row.metric)">
                        <span v-if="row.metric.partialAccessStats" class="pill warn partial-tag">仅已同步</span>
                        <span class="heat-val">{{ formatCount(row.metric.accessCount30d) }}</span>
                        <span class="heat-bar" :style="{ width: heatWidth(row.metric.accessCount30d) }" />
                      </span>
                    </td>
                    <td class="muted" :title="row.metric?.updatedAt || ''">{{ formatUpdatedAt(row.metric?.updatedAt) }}</td>
                  </tr>
                </tbody>
              </table>
            </div>
            <el-pagination v-if="total > size" class="results-pager" :current-page="state.page" :page-size="size" :total="total"
              layout="prev, pager, next, total" @current-change="(p) => pushQuery({ page: p })" />
          </div>
        </section>
      </div>
    </template>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { CATALOG_SORT_OPTIONS, portalSearchApi } from '@/api/portalSearch'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import FavoriteButton from '@/components/FavoriteButton.vue'
import { highlightSegments, objectLocation, pickDefaultTableSpace } from '@/utils/objectLocation'

const SORT_VALUES = new Set(CATALOG_SORT_OPTIONS.map((o) => o.value))
const route = useRoute(), router = useRouter(), auth = useAuthStore(), spaces = useSpaceStore()
const tree = ref({ totalTables: 0, sources: [], layers: [], domains: [] })
const items = ref([]), facets = ref({ sources: [], layers: [], owners: [] }), total = ref(0)
const metrics = ref({}), maxAccessCount30d = ref(null), favoriteOverrides = ref({})
const loading = ref(false), treeError = ref(false), errorState = ref(null), size = 20
let controller = null, seq = 0, kwTimer = null

const state = computed(() => {
  const rawSort = String(route.query.sort || '').trim()
  return {
    dim: ['source', 'layer', 'domain'].includes(route.query.dim) ? route.query.dim : 'source',
    q: String(route.query.q || '').trim(),
    spaceId: String(route.query.spaceId || ''),
    sourceId: String(route.query.sourceId || ''), db: String(route.query.db || ''),
    layer: String(route.query.layer || ''),
    businessDomain: String(route.query.businessDomain || ''), dataDomain: String(route.query.dataDomain || ''),
    owner: String(route.query.owner || ''),
    favoriteOnly: ['1', 'true'].includes(String(route.query.favoriteOnly || '').toLowerCase()),
    sort: SORT_VALUES.has(rawSort) ? rawSort : 'default',
    page: Math.max(1, Number.parseInt(String(route.query.page || '1'), 10) || 1)
  }
})

const keywordInput = ref(state.value.q)
watch(() => state.value.q, (v) => { if (v !== keywordInput.value) keywordInput.value = v })

const noSpaces = computed(() => spaces.loaded && !spaces.failed && spaces.items.length === 0)
const currentTreeNodes = computed(() => (state.value.dim === 'source' ? tree.value.sources : state.value.dim === 'layer' ? tree.value.layers : tree.value.domains) || [])
const hasTreeSelection = computed(() => Boolean(state.value.sourceId || state.value.db || state.value.layer || state.value.businessDomain || state.value.dataDomain))
const hasAnyFilter = computed(() => Boolean(state.value.q || state.value.spaceId || state.value.owner || state.value.favoriteOnly || state.value.sort !== 'default' || hasTreeSelection.value))

const businessDomainOptions = computed(() => {
  const list = (tree.value.domains || []).map((n) => n.label)
  if (state.value.businessDomain && !list.includes(state.value.businessDomain)) list.push(state.value.businessDomain)
  return list
})

const dataDomainOptions = computed(() => {
  const domains = tree.value.domains || []
  const matched = state.value.businessDomain ? domains.filter((n) => n.label === state.value.businessDomain) : domains
  const seen = new Set(), list = []
  for (const node of matched) {
    for (const child of node.children || []) {
      if (!seen.has(child.label)) { seen.add(child.label); list.push(child.label) }
    }
  }
  if (state.value.dataDomain && !seen.has(state.value.dataDomain)) list.push(state.value.dataDomain)
  return list
})

const tableRows = computed(() => items.value.map((item) => {
  const picked = pickDefaultTableSpace(item, { currentSpaceId: spaces.currentSpaceId, preferredSpaceId: state.value.spaceId })
  const ovKey = picked ? `${item.ref.id}:${picked.spaceId}` : ''
  const defaultSpace = picked && ovKey in favoriteOverrides.value ? { ...picked, favorite: favoriteOverrides.value[ovKey] } : picked
  const domainText = !item.businessDomain && !item.dataDomain ? '未归类' : `${item.businessDomain || '未归类'} / ${item.dataDomain || '未归类'}`
  return {
    item, defaultSpace, domainText,
    tableLink: defaultSpace ? objectLocation(defaultSpace.ref) : null,
    matchedFields: defaultSpace?.matchedFields || [],
    metric: metrics.value?.[item.ref.id] || null
  }
}))

function pushQuery(patch) {
  const next = { ...state.value, ...patch }, query = {}
  if (next.dim && next.dim !== 'source') query.dim = next.dim
  for (const k of ['q', 'spaceId', 'sourceId', 'db', 'layer', 'businessDomain', 'dataDomain', 'owner']) {
    if (next[k]) query[k] = next[k]
  }
  if (next.favoriteOnly) query.favoriteOnly = '1'
  if (next.sort && next.sort !== 'default') query.sort = next.sort
  if (next.page > 1) query.page = String(next.page)
  router.push({ path: '/catalog', query })
}

const applyKeyword = () => { if (kwTimer) { clearTimeout(kwTimer); kwTimer = null } pushQuery({ q: keywordInput.value.trim(), page: 1 }) }
const onKeywordInput = () => { if (kwTimer) clearTimeout(kwTimer); kwTimer = setTimeout(applyKeyword, 200) }
const onBusinessDomainChange = (value) => pushQuery({ businessDomain: value, dataDomain: '', page: 1 })
const switchDim = (dim) => pushQuery({ dim })
const clearTreeFilter = () => pushQuery({ sourceId: '', db: '', layer: '', businessDomain: '', dataDomain: '', page: 1 })
const clearAllFilters = () => {
  keywordInput.value = ''
  pushQuery({ q: '', spaceId: '', sourceId: '', db: '', layer: '', businessDomain: '', dataDomain: '', owner: '', favoriteOnly: false, sort: 'default', page: 1 })
}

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

function onFavoriteChange({ ref: objRef, favorite }) {
  if (!objRef?.id || !objRef?.spaceId) return
  favoriteOverrides.value = { ...favoriteOverrides.value, [`${objRef.id}:${objRef.spaceId}`]: favorite }
}

const formatCount = (n) => Number(n).toLocaleString('en-US')
const heatWidth = (n) => (maxAccessCount30d.value > 0 ? `${Math.max(4, Math.round((Number(n) / maxAccessCount30d.value) * 50))}px` : '4px')

function unknownReason(metric) {
  if (metric?.status === 'UNSUPPORTED') return '非 Doris 数据源，暂不支持审计访问统计'
  if (metric?.status === 'DISABLED') return 'Doris 审计访问同步已关闭'
  return '这个数据源没有采集 Doris 审计日志'
}

function coverageTooltip(metric) {
  const date = metric?.coverageStart ? String(metric.coverageStart).slice(0, 10) : ''
  if (metric?.partialAccessStats) {
    const prefix = metric.status === 'DEGRADED' ? '同步降级，仅已同步数据' : '仅已同步数据'
    return date ? `${prefix}（统计自 ${date}）` : prefix
  }
  return date ? `统计自 ${date}` : '近 30 个自然日'
}

function formatUpdatedAt(raw) {
  if (!raw) return '—'
  const m = String(raw).replace('T', ' ').match(/^(\d{4})-(\d{2})-(\d{2})(?: (\d{2}:\d{2}))?/)
  if (!m) return String(raw)
  const [, y, mo, d, hm] = m, now = new Date()
  const dayKey = (dt) => `${dt.getFullYear()}-${String(dt.getMonth() + 1).padStart(2, '0')}-${String(dt.getDate()).padStart(2, '0')}`
  const key = `${y}-${mo}-${d}`
  if (key === dayKey(now)) return hm ? `今天 ${hm}` : '今天'
  if (key === dayKey(new Date(now.getFullYear(), now.getMonth(), now.getDate() - 1))) return hm ? `昨天 ${hm}` : '昨天'
  return Number(y) === now.getFullYear() ? `${mo}-${d}` : key
}

async function fetchAll() {
  if (controller) controller.abort()
  const callSeq = ++seq
  errorState.value = null; treeError.value = false
  if (noSpaces.value) {
    tree.value = { totalTables: 0, sources: [], layers: [], domains: [] }
    items.value = []; metrics.value = {}; maxAccessCount30d.value = null; total.value = 0
    return
  }
  controller = new AbortController()
  loading.value = true
  try {
    const s = state.value
    const [treeRes, tableRes] = await Promise.all([
      portalSearchApi.catalogTree({ spaceId: s.spaceId, q: s.q }, controller.signal),
      portalSearchApi.catalogTables({
        spaceId: s.spaceId, sourceId: s.sourceId, db: s.db, layer: s.layer,
        businessDomain: s.businessDomain, dataDomain: s.dataDomain, owner: s.owner,
        q: s.q, favoriteOnly: s.favoriteOnly, sort: s.sort, page: s.page, size
      }, controller.signal)
    ])
    if (callSeq !== seq) return
    tree.value = treeRes || { totalTables: 0, sources: [], layers: [], domains: [] }
    items.value = tableRes?.items || []
    facets.value = tableRes?.facets || { sources: [], layers: [], owners: [] }
    metrics.value = tableRes?.metrics || {}
    maxAccessCount30d.value = tableRes?.maxAccessCount30d ?? null
    total.value = tableRes?.total || 0
    favoriteOverrides.value = {}
  } catch (err) {
    if (callSeq !== seq || err?.name === 'AbortError' || err?.code === 'ERR_CANCELED') return
    treeError.value = true
    errorState.value = err?.response?.status === 403 ? { message: '无权访问所选空间或数据源', retryable: false } : { message: err?.message || '数据目录加载失败', retryable: true }
    items.value = []; metrics.value = {}; maxAccessCount30d.value = null; total.value = 0
  } finally { if (callSeq === seq) loading.value = false }
}

watch(() => [route.fullPath, auth.currentUser?.userId, noSpaces.value], fetchAll, { immediate: true })
onBeforeUnmount(() => { if (kwTimer) clearTimeout(kwTimer); if (controller) controller.abort(); seq++ })
</script>

<style scoped>
.catalog-page { display: flex; flex-direction: column; gap: 12px; }
.filter-bar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.catalog-filter-input { height: 32px; width: 200px; padding: 0 10px; border: 1px solid #dcdfe6; border-radius: 6px; background: #fff; font-size: 13px; outline: none; }
.catalog-filter-input:focus { border-color: #2c5282; }
.filter-select { height: 32px; padding: 0 8px; border: 1px solid #dcdfe6; border-radius: 6px; background: #fff; font-size: 13px; color: #303133; }
.fav-toggle { display: inline-flex; align-items: center; gap: 5px; font-size: 13px; color: #64748b; cursor: pointer; user-select: none; white-space: nowrap; }
.filter-spacer { flex: 1; }
.active-chip { display: inline-flex; align-items: center; gap: 4px; padding: 2px 8px; border-radius: 4px; font-size: 12px; color: #2b6cb0; background: #ebf8ff; border: 1px solid #bee3f8; }
.chip-close { border: none; background: transparent; cursor: pointer; color: inherit; font-size: 13px; padding: 0; }
.clear-btn, .state-link { border: none; background: transparent; color: #2c5282; font-size: 12.5px; cursor: pointer; text-decoration: none; white-space: nowrap; }
.retry-btn { margin-top: 8px; height: 30px; padding: 0 12px; border: 1px solid #dcdfe6; border-radius: 4px; background: #fff; cursor: pointer; }
.catalog-layout { display: grid; grid-template-columns: 236px minmax(0, 1fr); gap: 14px; align-items: start; }
.catalog-tree-card { background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 12px; }
.dim-switch { display: grid; grid-template-columns: repeat(3, 1fr); background: #f1f5f9; padding: 2px; border-radius: 6px; margin-bottom: 10px; }
.dim-btn { border: none; background: transparent; padding: 5px 4px; font-size: 11.5px; border-radius: 4px; cursor: pointer; color: #606266; white-space: nowrap; }
.dim-btn.active { background: #fff; color: #2c5282; font-weight: 600; box-shadow: 0 1px 2px rgba(0, 0, 0, 0.08); }
.tree-node { width: 100%; border: none; background: transparent; padding: 6px 8px; border-radius: 5px; display: flex; align-items: center; justify-content: space-between; font-size: 13px; color: #303133; cursor: pointer; text-align: left; }
.tree-node:hover { background: #f8fafc; }
.tree-node.active { background: #ecf5ff; color: #2c5282; font-weight: 600; }
.tree-node.child { padding-left: 22px; font-size: 12.5px; }
.tree-label { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.tree-count { font-size: 11px; color: #718096; flex: none; margin-left: 6px; }
.tree-error { padding: 12px 6px; font-size: 12px; color: #f5222d; }
.results-list { display: flex; flex-direction: column; gap: 10px; min-width: 0; }
.catalog-table-wrap { overflow-x: auto; background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; }
.catalog-table { width: 100%; border-collapse: collapse; font-size: 13px; }
.catalog-table th, .catalog-table td { text-align: left; padding: 9px 12px; border-bottom: 1px solid #e2e8f0; white-space: nowrap; vertical-align: middle; }
.catalog-table th { color: #64748b; font-weight: 500; font-size: 12px; background: #f8fafc; }
.catalog-table tbody tr:last-child td { border-bottom: 0; }
.catalog-table tbody tr:hover td { background: #f8fafc; }
.catalog-table .num { text-align: right; font-variant-numeric: tabular-nums; }
.table-name-row { display: inline-flex; align-items: center; gap: 4px; }
.table-link { color: #2c5282; font-weight: 500; text-decoration: none; }
.table-link:hover { text-decoration: underline; }
.table-sub { font-size: 12px; color: #64748b; margin-top: 2px; padding-left: 24px; }
.field-hits { display: flex; gap: 4px; flex-wrap: wrap; margin-top: 4px; padding-left: 24px; }
.field-hit-chip { font-size: 11px; padding: 0 6px; border-radius: 4px; background: #fff7e6; color: #b45309; border: 1px solid #fde68a; }
.hl { background: #fef08a; color: #713f12; padding: 0 2px; border-radius: 2px; font-weight: 600; }
.muted { color: #64748b; }
.pill { display: inline-block; font-size: 11px; padding: 1px 7px; border-radius: 10px; line-height: 17px; white-space: nowrap; }
.pill.dim { color: #64748b; background: #f1f5f9; }
.pill.warn { color: #9a5b00; background: #fdf3e1; }
.partial-tag { margin-right: 6px; }
.heat-cell { display: inline-flex; align-items: center; justify-content: flex-end; }
.heat-bar { display: inline-block; height: 6px; border-radius: 3px; background: #3b82c4; margin-left: 6px; opacity: 0.72; }
.state-box { background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; padding: 36px 20px; text-align: center; color: #718096; font-size: 13px; }
.state-box h3 { margin: 0 0 8px; font-size: 15px; color: #1a202c; }
.results-pager { margin-top: 6px; justify-content: flex-end; }
</style>
