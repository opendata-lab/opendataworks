<template>
  <div ref="rootEl" class="odw-search" :class="[`odw-search--${variant}`, { 'is-focused': focused, 'is-open': open, 'has-value': Boolean(query) }]">
    <div class="odw-search-box">
      <span class="odw-search-ico" aria-hidden="true">
        <svg viewBox="0 0 24 24" width="15" height="15" fill="none" stroke="currentColor" stroke-width="2"><circle cx="11" cy="11" r="7" /><path d="M20 20l-3.5-3.5" stroke-linecap="round" /></svg>
      </span>
      <input ref="inputEl" v-model="query" class="odw-search-input" type="text" :placeholder="placeholder"
        autocomplete="off" spellcheck="false" role="combobox" aria-label="全局搜索" aria-autocomplete="list" :aria-expanded="String(open)"
        @focus="onFocus" @click="onInputClick" @compositionstart="composing = true" @compositionend="composing = false" @keydown="onKeydown" />
      <button v-if="query" type="button" class="odw-search-clear" title="清空" aria-label="清空搜索" tabindex="-1" @mousedown.prevent @click.stop="clearQuery">×</button>
      <button v-if="showSubmit" type="button" class="odw-search-submit" @mousedown.prevent @click="submitTerm(query)">搜索</button>
    </div>

    <div v-if="open" class="sdd-panel" role="listbox" @mousedown.prevent>
      <div class="sdd-scroll">
        <template v-if="!trimmedQuery">
          <div class="sdd-group-title"><span>最近搜索</span></div>
          <div v-if="recentTerms.length" class="sdd-chip-row">
            <button v-for="e in flatModel.termEntries" :key="e.key" type="button" class="sdd-chip" :class="{ 'is-active': activeIndex === e.idx }" role="option" @click="activate(e)">{{ e.term }}</button>
          </div>
          <div v-else class="sdd-muted">暂无最近搜索</div>

          <div class="sdd-group-title"><span>最近访问</span></div>
          <div v-if="recentError" class="sdd-empty">最近访问加载失败</div>
          <template v-else-if="flatModel.objEntries.length">
            <div v-for="e in flatModel.objEntries" :key="e.key" class="sdd-item" :class="{ 'is-active': activeIndex === e.idx }" role="option" @click="activate(e)">
              <div class="sdd-item-main">
                <span class="type-badge" :class="`type-${e.item.ref.type.toLowerCase()}`">{{ TYPE_LABELS[e.item.ref.type] || e.item.ref.type }}</span>
                <div class="sdd-item-text">
                  <div class="sdd-item-name">{{ e.item.name }}</div>
                  <div class="sdd-item-sub"><span class="sdd-tag">{{ e.item.spaceName }}</span><span v-if="e.item.sub">{{ e.item.sub }}</span></div>
                </div>
              </div>
              <span v-if="e.item.time" class="sdd-time">{{ formatTime(e.item.time) }}</span>
            </div>
          </template>
          <div v-else class="sdd-empty">{{ recentLoading ? '加载中…' : '暂无最近访问记录' }}</div>
        </template>

        <template v-else>
          <div v-if="loading" class="sdd-empty" role="status">正在搜索…</div>
          <div v-else-if="failed" class="sdd-empty" role="alert">搜索加载失败，请稍后重试</div>
          <template v-else>
            <div v-if="!suggestTotal" class="sdd-empty">
              未找到与「{{ trimmedQuery }}」匹配的可见对象 · <router-link to="/my-access" @click="close">查看我的权限</router-link>
            </div>
            <template v-for="group in flatModel.groups" v-else :key="group.type">
              <div class="sdd-group-title"><span>{{ group.label }} ({{ group.count }})</span></div>
              <div v-for="e in group.entries" :key="e.key" class="sdd-item" :class="{ 'is-active': activeIndex === e.idx }" role="option" @click="activate(e)">
                <div class="sdd-item-main">
                  <span class="type-badge" :class="`type-${group.type.toLowerCase()}`">{{ group.short }}</span>
                  <div class="sdd-item-text">
                    <div class="sdd-item-name">
                      <template v-for="(seg, idx) in highlightSegments(displayItemName(e.item), trimmedQuery)" :key="idx">
                        <mark v-if="seg.match" class="hl">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template>
                      </template>
                    </div>
                    <div class="sdd-item-sub">
                      <template v-if="e.item.spaces?.length"><span v-for="sp in e.item.spaces" :key="sp.spaceId" class="sdd-tag">{{ sp.spaceName }}</span></template>
                      <span v-else class="sdd-tag">{{ e.item.spaceName }}</span>
                    </div>
                    <div v-if="e.fieldHits?.length" class="sdd-field-line">
                      <span class="field-tag">字段命中</span>
                      <span class="sdd-field-text">{{ e.fieldHits.map(f => f.fieldComment ? `${f.fieldName} ${f.fieldComment}` : f.fieldName).join(' · ') }}</span>
                    </div>
                  </div>
                </div>
              </div>
            </template>
          </template>
        </template>
      </div>

      <div v-if="trimmedQuery && flatModel.viewAll" class="sdd-footer-row" :class="{ 'is-active': activeIndex === flatModel.viewAll.idx }" role="option" @click="activate(flatModel.viewAll)">
        <span class="sdd-footer-hint">{{ suggestTotal ? `共 ${suggestTotal} 条匹配 · Enter 查看全部` : '按 Enter 前往结果页' }}</span>
        <span>查看全部结果 ›</span>
      </div>
    </div>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { portalSearchApi } from '@/api/portalSearch'
import { personalObjectsApi } from '@/api/personalObjects'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import { highlightSegments, objectLocation, pickDefaultTableSpace } from '@/utils/objectLocation'

const MAX_TERMS = 5
const TYPE_LABELS = { TABLE: '表', WORKFLOW: '流程', TASK: '任务', QUERY_HISTORY: '查询' }
const EMPTY_COUNTS = { all: 0, table: 0, workflow: 0, task: 0 }

const props = defineProps({
  variant: { type: String, default: 'topbar' },
  modelValue: { type: String, default: '' },
  scope: { type: String, default: 'all' },
  spaceId: { type: String, default: '' },
  currentSpaceId: { type: String, default: '' },
  placeholder: { type: String, default: '搜索表、工作流、任务  ⌘K' },
  showSubmit: { type: Boolean, default: false },
  navigateOnSubmit: { type: Boolean, default: true },
  userId: { type: String, default: '' }
})
const emit = defineEmits(['update:modelValue', 'submit', 'select'])

const router = useRouter(), auth = useAuthStore(), spaces = useSpaceStore()
const rootEl = ref(null), inputEl = ref(null)
const query = ref(props.modelValue || ''), focused = ref(false), open = ref(false), activeIndex = ref(-1)
const recentTerms = ref([]), recentObjects = ref([]), recentLoading = ref(false), recentError = ref(false)
const suggestItems = ref([]), suggestCounts = ref({ ...EMPTY_COUNTS }), loading = ref(false), failed = ref(false)

let composing = false, syncingFromProp = false, timer = null, sugCtrl = null, recCtrl = null, sugSeq = 0, recSeq = 0

const effectiveUserId = computed(() => String(props.userId || auth.currentUser?.userId || ''))
const effectiveCurrentSpaceId = computed(() => String(props.currentSpaceId || spaces.currentSpaceId || ''))
const trimmedQuery = computed(() => query.value.trim())
const suggestTotal = computed(() => suggestCounts.value.all || 0)
const storageKey = (uid) => (uid ? `odw.recentSearches.${uid}` : '')

function loadRecentTerms(uid) {
  const key = storageKey(uid)
  if (!key) { recentTerms.value = []; return }
  try {
    const parsed = JSON.parse(localStorage.getItem(key) || '[]')
    recentTerms.value = Array.isArray(parsed) ? parsed.filter((t) => typeof t === 'string' && t.trim()).slice(0, MAX_TERMS) : []
  } catch { recentTerms.value = [] }
}

function saveRecentTerm(raw) {
  const term = String(raw || '').trim(), key = storageKey(effectiveUserId.value)
  if (!term || !key) return
  recentTerms.value = [term, ...recentTerms.value.filter((t) => t !== term)].slice(0, MAX_TERMS)
  try { localStorage.setItem(key, JSON.stringify(recentTerms.value)) } catch {}
}

const flatModel = computed(() => {
  const entries = []
  if (!trimmedQuery.value) {
    const termEntries = recentTerms.value.map((term) => { const e = { kind: 'recent-search', term, key: `t:${term}`, idx: entries.length }; entries.push(e); return e })
    const objEntries = (!recentLoading.value && !recentError.value)
      ? recentObjects.value.map((item) => { const e = { kind: 'object', item, ref: item.ref, key: `r:${item.ref.type}:${item.ref.spaceId}:${item.ref.id}`, idx: entries.length }; entries.push(e); return e })
      : []
    return { entries, termEntries, objEntries, groups: [], viewAll: null }
  }
  const defs = [
    { type: 'TABLE', label: '表', short: '表', count: suggestCounts.value.table || 0 },
    { type: 'WORKFLOW', label: '工作流', short: '流程', count: suggestCounts.value.workflow || 0 },
    { type: 'TASK', label: '任务', short: '任务', count: suggestCounts.value.task || 0 }
  ]
  const preferredSpaceId = props.scope === 'all' ? '' : props.spaceId
  const groups = (loading.value || failed.value) ? [] : defs.map((d) => {
    const matched = suggestItems.value.filter((i) => i.ref?.type === d.type)
    if (!matched.length) return null
    return {
      ...d,
      entries: matched.map((item) => {
        const sp = d.type === 'TABLE'
          ? pickDefaultTableSpace(item, { currentSpaceId: effectiveCurrentSpaceId.value, preferredSpaceId })
          : null
        const targetRef = sp?.ref || item.ref
        const fieldHits = sp?.matchedFields?.slice(0, 2) || []
        const e = { kind: 'object', item, ref: targetRef, fieldHits, key: `s:${targetRef.type}:${targetRef.spaceId}:${targetRef.id}`, idx: entries.length }
        entries.push(e)
        return e
      })
    }
  }).filter(Boolean)
  const viewAll = { kind: 'view-all', term: trimmedQuery.value, key: 'view-all', idx: entries.length }
  entries.push(viewAll)
  return { entries, termEntries: [], objEntries: [], groups, viewAll }
})

const displayItemName = (item) => (item.ref?.type === 'TABLE' && item.db ? `${item.db}.${item.name}` : item.name)
const formatTime = (t) => String(t).replace('T', ' ').slice(5, 16)

function cancelSuggest() {
  if (timer) { clearTimeout(timer); timer = null }
  if (sugCtrl) { sugCtrl.abort(); sugCtrl = null }
  sugSeq++
}

function resetSuggestions() {
  cancelSuggest()
  suggestItems.value = []
  suggestCounts.value = { ...EMPTY_COUNTS }
  activeIndex.value = -1
  loading.value = false
  failed.value = false
}

function cancelPending() {
  cancelSuggest()
  if (recCtrl) { recCtrl.abort(); recCtrl = null }
  recSeq++
}

async function loadRecentObjects() {
  if (recCtrl) recCtrl.abort()
  recCtrl = new AbortController()
  const seq = ++recSeq
  recentLoading.value = true; recentError.value = false
  try {
    const rows = await personalObjectsApi.list('recent', 5, recCtrl.signal)
    if (seq !== recSeq || !open.value) return
    recentObjects.value = Array.isArray(rows) ? rows : []
  } catch (err) {
    if (seq !== recSeq || err?.name === 'AbortError' || err?.code === 'ERR_CANCELED') return
    recentError.value = true; recentObjects.value = []
  } finally { if (seq === recSeq) recentLoading.value = false }
}

function scheduleSuggest(term) {
  resetSuggestions()
  if (!term) {
    if (open.value) loadRecentObjects()
    return
  }
  const seq = sugSeq
  loading.value = true
  timer = setTimeout(async () => {
    timer = null
    if (!open.value || seq !== sugSeq) return
    const ctrl = new AbortController()
    sugCtrl = ctrl
    try {
      const params = { mode: 'suggest', q: term, scope: props.scope }
      if (props.scope !== 'all' && props.spaceId) params.spaceId = props.spaceId
      const res = await portalSearchApi.search(params, ctrl.signal)
      if (seq !== sugSeq || !open.value || ctrl.signal.aborted) return
      suggestItems.value = res?.items || []
      suggestCounts.value = res?.counts || { ...EMPTY_COUNTS }
    } catch (err) {
      if (seq !== sugSeq || ctrl.signal.aborted || err?.name === 'AbortError' || err?.code === 'ERR_CANCELED') return
      failed.value = true; suggestItems.value = []; suggestCounts.value = { ...EMPTY_COUNTS }
    } finally { if (seq === sugSeq) loading.value = false }
  }, 200)
}

const openPanel = () => { open.value = true; activeIndex.value = -1; trimmedQuery.value ? scheduleSuggest(trimmedQuery.value) : loadRecentObjects() }
const close = () => { open.value = false; focused.value = false; activeIndex.value = -1; cancelPending() }
const focus = () => { inputEl.value?.focus(); focused.value = true; if (!open.value) openPanel() }
const onFocus = () => { focused.value = true; if (!open.value) openPanel() }
const onInputClick = () => { if (!open.value) openPanel() }
const clearQuery = () => { query.value = ''; open.value = true; inputEl.value?.focus() }

function submitTerm(raw) {
  const term = String(raw || '').trim()
  close()
  if (term) saveRecentTerm(term)
  const navQuery = { q: term, type: 'all', scope: props.scope || 'all' }
  if (navQuery.scope !== 'all' && props.spaceId) navQuery.spaceId = props.spaceId
  emit('submit', { q: term, scope: navQuery.scope, spaceId: navQuery.spaceId })
  if (props.navigateOnSubmit && term) router.push({ path: '/search', query: navQuery })
}

function activate(entry) {
  if (!entry) return
  if (entry.kind === 'recent-search') { query.value = entry.term; open.value = true; inputEl.value?.focus() }
  else if (entry.kind === 'object') { close(); const loc = objectLocation(entry.ref); emit('select', { ref: entry.ref, location: loc }); if (loc) router.push(loc) }
  else if (entry.kind === 'view-all') submitTerm(entry.term)
}

function onKeydown(e) {
  if (composing || e.isComposing || e.keyCode === 229) return
  const total = flatModel.value.entries.length
  if (e.key === 'ArrowDown') { e.preventDefault(); if (!open.value) openPanel(); if (total) activeIndex.value = activeIndex.value < total - 1 ? activeIndex.value + 1 : 0 }
  else if (e.key === 'ArrowUp') { e.preventDefault(); if (!open.value) openPanel(); if (total) activeIndex.value = activeIndex.value <= 0 ? total - 1 : activeIndex.value - 1 }
  else if (e.key === 'Enter') { e.preventDefault(); (open.value && activeIndex.value >= 0 && flatModel.value.entries[activeIndex.value]) ? activate(flatModel.value.entries[activeIndex.value]) : submitTerm(query.value) }
  else if (e.key === 'Escape' && open.value) { e.preventDefault(); e.stopPropagation(); close() }
}

const onDocMouseDown = (e) => { if (open.value && rootEl.value && !rootEl.value.contains(e.target)) close() }

watch(query, (val) => {
  if (syncingFromProp) return
  emit('update:modelValue', val)
  open.value = true
  scheduleSuggest(val.trim())
}, { flush: 'sync' })

watch(() => props.modelValue, (v) => {
  const next = v || ''
  if (next === query.value) return
  syncingFromProp = true
  query.value = next
  syncingFromProp = false
  resetSuggestions()
  if (open.value && next.trim()) scheduleSuggest(next.trim())
})

watch(effectiveUserId, (uid) => { cancelPending(); recentObjects.value = []; resetSuggestions(); loadRecentTerms(uid) }, { immediate: true })
watch(() => [props.scope, props.spaceId], () => { resetSuggestions(); if (open.value && trimmedQuery.value) scheduleSuggest(trimmedQuery.value) })
onMounted(() => document.addEventListener('mousedown', onDocMouseDown))
onBeforeUnmount(() => { document.removeEventListener('mousedown', onDocMouseDown); cancelPending() })

defineExpose({ focus, close, submitCurrent: () => submitTerm(query.value) })
</script>

<style scoped>
.odw-search { position: relative; text-align: left; }
.odw-search-box { display: flex; align-items: center; gap: 8px; transition: border-color 0.2s, box-shadow 0.2s, background 0.2s; }
.odw-search-ico { display: inline-flex; align-items: center; flex: none; color: #94a3b8; }
.odw-search-input { flex: 1; border: none; outline: none; background: transparent; min-width: 0; color: inherit; font-size: inherit; }
.odw-search-clear { width: 18px; height: 18px; border-radius: 50%; border: none; background: #cbd5e1; color: #fff; font-size: 12px; cursor: pointer; flex: none; display: inline-flex; align-items: center; justify-content: center; }
.odw-search-clear:hover { background: #94a3b8; }
.odw-search-submit { height: 32px; padding: 0 14px; border: none; border-radius: 5px; background: var(--odw-primary, #2c5282); color: #fff; font-size: 13px; cursor: pointer; flex: none; }
.odw-search--topbar { width: 220px; flex: none; }
/* The box keeps its width so it never pushes the menu; only the dropdown is wider. */
.odw-search--topbar .sdd-panel { left: auto; right: 0; width: 400px; }
.odw-search--topbar .odw-search-box { height: 32px; padding: 0 8px 0 10px; border-radius: 6px; background: rgba(255, 255, 255, 0.14); border: 1px solid rgba(255, 255, 255, 0.26); color: rgba(255, 255, 255, 0.95); font-size: 13px; }
.odw-search--topbar .odw-search-ico { color: rgba(255, 255, 255, 0.78); }
.odw-search--topbar .odw-search-input::placeholder { color: rgba(255, 255, 255, 0.72); }
.odw-search--topbar.is-focused .odw-search-box, .odw-search--topbar.is-open .odw-search-box { background: #fff; border-color: #63b3ed; color: #1a202c; box-shadow: 0 2px 10px rgba(15, 23, 42, 0.2); }
.odw-search--topbar.is-focused .odw-search-ico, .odw-search--topbar.is-open .odw-search-ico { color: #64748b; }
.odw-search--topbar.is-focused .odw-search-input::placeholder, .odw-search--topbar.is-open .odw-search-input::placeholder { color: #94a3b8; }
.odw-search--hero { max-width: 680px; width: 100%; margin: 0 auto; }
.odw-search--hero .odw-search-box { background: #fff; border: 1.5px solid #cbd5e1; border-radius: 8px; height: 46px; padding: 0 6px 0 14px; font-size: 15px; }
.odw-search--hero.is-focused .odw-search-box, .odw-search--hero.is-open .odw-search-box { border-color: #409eff; box-shadow: 0 0 0 3px rgba(64, 158, 255, 0.14); }
.odw-search--results { flex: 1; min-width: 240px; }
.odw-search--results .odw-search-box { height: 36px; padding: 0 10px; background: #fff; border: 1px solid #dcdfe6; border-radius: 4px; font-size: 13.5px; }
.odw-search--results.is-focused .odw-search-box, .odw-search--results.is-open .odw-search-box { border-color: #409eff; box-shadow: 0 0 0 2px rgba(64, 158, 255, 0.12); }
.sdd-panel { display: flex; flex-direction: column; position: absolute; top: calc(100% + 6px); left: 0; right: 0; background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; box-shadow: 0 12px 32px rgba(15, 23, 42, 0.18); z-index: 350; max-height: min(540px, calc(100vh - 130px)); overflow: hidden; color: #1a202c; }
.sdd-scroll { flex: 1; min-height: 0; overflow-y: auto; }
.sdd-group-title { font-size: 11.5px; font-weight: 600; color: #718096; padding: 7px 12px 3px; }
.sdd-chip-row { display: flex; flex-wrap: wrap; gap: 6px; padding: 4px 12px 8px; }
.sdd-chip { padding: 3px 10px; border-radius: 14px; background: #f1f5f9; color: #606266; font-size: 12px; border: 1px solid transparent; cursor: pointer; }
.sdd-chip:hover, .sdd-chip.is-active { background: #ecf5ff; color: #409eff; border-color: #409eff; }
.sdd-muted { padding: 4px 12px 8px; font-size: 12px; color: #718096; }
.sdd-item { display: flex; align-items: center; justify-content: space-between; gap: 8px; padding: 6px 12px; cursor: pointer; border-left: 2px solid transparent; }
.sdd-item:hover { background: #f8fafc; }
.sdd-item.is-active { background: #ecf5ff; border-left-color: #409eff; }
.sdd-item-main { display: flex; align-items: center; gap: 9px; min-width: 0; flex: 1; }
.sdd-time { font-size: 11.5px; color: #718096; flex: none; }
.type-badge { width: 28px; height: 24px; border-radius: 5px; display: inline-flex; align-items: center; justify-content: center; flex: none; font-size: 11px; font-weight: 600; }
.type-table { background: #e8f4fd; color: #1890ff; }
.type-workflow { background: #f0f5ff; color: #2f54eb; }
.type-task { background: #f9f0ff; color: #722ed1; }
.type-query_history { background: #e6fffb; color: #08979c; }
.sdd-item-text { min-width: 0; flex: 1; }
.sdd-item-name { font-size: 13px; font-weight: 500; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sdd-item-sub { margin-top: 2px; font-size: 11.5px; color: #718096; display: flex; gap: 5px; flex-wrap: wrap; }
.sdd-tag { padding: 0 5px; border-radius: 3px; background: #edf2f7; color: #4a5568; font-size: 11px; }
.sdd-field-line { margin-top: 2px; font-size: 11.5px; color: #606266; display: flex; align-items: center; gap: 5px; }
.field-tag { padding: 0 5px; border-radius: 3px; background: #fff7e6; color: #d46b08; font-size: 10.5px; }
.sdd-field-text { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.sdd-footer-row { flex: none; padding: 9px 12px; border-top: 1px solid #ebeef5; background: #f8fafc; display: flex; align-items: center; justify-content: space-between; font-size: 12.5px; color: #409eff; font-weight: 500; cursor: pointer; border-left: 2px solid transparent; }
.sdd-footer-row:hover { background: #f1f5f9; }
.sdd-footer-row.is-active { background: #ecf5ff; border-left-color: #409eff; }
.sdd-footer-hint { font-size: 12px; color: #718096; font-weight: 400; }
.sdd-empty { padding: 18px 14px; text-align: center; color: #718096; font-size: 13px; }
.hl { background: #fef08a; color: #713f12; padding: 0 2px; border-radius: 2px; font-weight: 600; }
</style>
