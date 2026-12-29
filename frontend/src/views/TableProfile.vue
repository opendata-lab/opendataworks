<template>
  <div class="table-profile">
    <el-skeleton v-if="!options && !loadError" animated :rows="4" />
    <el-empty v-else-if="loadError" :description="loadError" />
    <el-empty v-else-if="!options.supported" :description="options.unsupportedReason || '仅支持 Doris 表'" />
    <template v-else>
      <div class="toolbar">
        <label for="profile-scope">范围</label>
        <el-select id="profile-scope" v-model="scopeValue" :disabled="!options.partitioned" placeholder="选择分区"
                   class="scope-select" @change="resetResult">
          <el-option v-for="p in options.partitions" :key="p.partitionId" :value="p.partitionId"
                     :label="`分区 ${p.partitionName}${p.latest ? '（最新）' : ''}`" />
          <el-option :value="FULL" label="全表" />
        </el-select>
        <span class="grow" />
        <el-button :disabled="!canRun" @click="showSql">查看 SQL</el-button>
        <el-button type="primary" :disabled="!canRun || state === 'running'" @click="run">开始剖析</el-button>
      </div>

      <div class="split">
        <div class="picker">
          <el-input v-model="search" placeholder="搜索字段名或说明" clearable />
          <div class="chips">
            <el-check-tag v-for="(label, key) in CATEGORY_FILTERS" :key="key" :checked="categoryFilter === key"
                          @change="categoryFilter = key">{{ label }}</el-check-tag>
          </div>
          <div class="columns">
            <div v-for="f in visibleFields" :key="f.id" class="col-row" :class="{ locked: !f.selectable }"
                   :title="f.selectable ? '' : f.disabledReason">
              <el-checkbox :model-value="selected.includes(f.id)"
                           :disabled="!f.selectable || (!selected.includes(f.id) && selected.length >= options.maxColumns)"
                           @change="toggle(f.id)" />
              <span class="col-name">{{ f.name }}<small>{{ f.comment }}{{ f.selectable ? '' : ` · ${f.disabledReason || '不可选'}` }}</small></span>
              <span class="col-type">{{ f.type }}</span>
            </div>
            <span v-if="!visibleFields.length" class="muted">没有匹配的字段</span>
          </div>
          <div class="picker-foot">
            <span class="muted">已选 {{ selected.length }}/{{ options.maxColumns }}</span>
            <el-button link type="primary" :disabled="!selected.length" @click="clearSelection">清空</el-button>
          </div>
        </div>

        <div class="result">
          <div v-if="state === 'idle'" class="placeholder muted">勾选字段后开始剖析</div>
          <div v-else-if="state === 'running'" class="placeholder">
            <span>正在查询… 已用 {{ elapsed }} 秒</span>
            <code v-if="runningSql" class="sql-line">{{ runningSql }}</code>
            <el-button @click="cancel">取消查询</el-button>
          </div>
          <div v-else-if="state === 'cancelled'" class="placeholder muted">已取消</div>
          <el-alert v-else-if="state === 'error'" type="error" :closable="false" :title="runError">
            <el-button link type="primary" @click="run">重试</el-button>
          </el-alert>
          <template v-else-if="result">
            <div class="info" data-testid="profile-info">
              {{ result.sampleRows ? `样本 ${fmt(result.sampleRows)} 行` : '当前范围无数据' }}
              · {{ scopeLabel(result.scope) }}
              <template v-if="result.estimatedRows != null && result.estimatedRows >= 0"> · 约 {{ fmt(result.estimatedRows) }} 行</template>
              · 用时 {{ formatDurationMs(result.elapsedMs) }}
            </div>
            <el-table v-if="result.sampleRows" :data="result.columns" border>
              <el-table-column prop="fieldName" label="字段" min-width="140" />
              <el-table-column prop="fieldType" label="类型" min-width="120" />
              <el-table-column label="空值率" min-width="140">
                <template #default="{ row }">
                  <span class="nullbar"><i :style="{ width: pct(row.nullRate) }" /></span>{{ pct(row.nullRate) }}
                </template>
              </el-table-column>
              <el-table-column label="去重数（样本内）" min-width="130" align="right">
                <template #default="{ row }">{{ fmt(row.distinctCount) }}</template>
              </el-table-column>
              <el-table-column label="特征" min-width="200">
                <template #default="{ row }">{{ feature(row) }}</template>
              </el-table-column>
            </el-table>
            <div v-if="result.sampleRows" class="profiles">
              <section v-for="c in result.columns" :key="c.fieldId" class="profile-card">
                <h4>{{ c.fieldName }} <small>{{ c.fieldComment }}</small></h4>
                <div v-if="c.topValues?.length" class="bars">
                  <div v-for="v in distribution(c)" :key="v.value == null ? '\u0000null' : `v:${v.value}`" class="bar">
                    <span :class="{ muted: v.value == null }">{{ v.value == null ? 'NULL' : (v.value === '' ? '（空串）' : v.value) }}</span>
                    <span class="track"><i :style="{ width: `${(v.count / maxCount(c)) * 100}%` }" /></span>
                    <span class="num">{{ fmt(v.count) }}</span>
                  </div>
                </div>
                <span v-else-if="c.allUnique" class="muted">样本内每个值都不同</span>
                <div v-else-if="c.category === 'NUMERIC' && c.min != null" class="stats">
                  <div><span>最小</span><b>{{ c.min }}</b></div>
                  <div><span>最大</span><b>{{ c.max }}</b></div>
                  <div><span>平均</span><b>{{ c.avg }}</b></div>
                  <div><span>零值</span><b>{{ pct(c.zeroRate) }}</b></div>
                </div>
                <div v-else-if="c.category === 'DATETIME' && c.min != null" class="stats">
                  <div><span>最早</span><b>{{ c.min }}</b></div>
                  <div><span>最晚</span><b>{{ c.max }}</b></div>
                </div>
                <span v-else class="muted">全部为空</span>
              </section>
            </div>
          </template>
        </div>
      </div>
    </template>

    <el-dialog v-model="sqlVisible" title="将执行的 SQL" width="640px">
      <pre class="sql-block">{{ previewSql }}</pre>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import { tableApi } from '@/api/table'
import { formatDurationMs } from '@/utils/duration'

const props = defineProps({ tableId: { type: [String, Number], required: true } })

const FULL = 'FULL'
const CATEGORY_FILTERS = { all: '全部', TEXT: '文本', NUMERIC: '数值', DATETIME: '日期' }

const options = ref(null)
const loadError = ref('')
const scopeValue = ref(null)
const search = ref('')
const categoryFilter = ref('all')
const selected = ref([])
const state = ref('idle')
const result = ref(null)
const runError = ref('')
const runningSql = ref('')
const elapsed = ref(0)
const sqlVisible = ref(false)
const previewSql = ref('')

let token = 0
let activeQueryId = null
let controller = null
let timer = null

const visibleFields = computed(() => {
  const kw = search.value.trim().toLowerCase()
  return (options.value?.fields || []).filter(f => (categoryFilter.value === 'all' || f.category === categoryFilter.value)
    && (!kw || f.name.toLowerCase().includes(kw) || (f.comment || '').toLowerCase().includes(kw)))
})
const canRun = computed(() => selected.value.length > 0 && scopeValue.value != null)
const partitionId = () => (scopeValue.value === FULL ? null : scopeValue.value)
const body = () => ({ fieldIds: [...selected.value], partitionId: partitionId() })

const fmt = n => (n == null ? '—' : Number(n).toLocaleString())
const pct = r => (r == null ? '—' : `${Math.round(r * 1000) / 10}%`)
const scopeLabel = s => (s?.type === 'PARTITION' ? `分区 ${s.partitionName}` : '全表')
function feature(c) {
  if (c.allUnique) return '样本内全部唯一'
  if (c.category === 'TEXT' && c.topValues?.length) return `前 ${c.topValues.length} 个值占 ${pct(c.topValues.reduce((a, v) => a + v.count, 0) / (result.value?.sampleRows || 1))}`
  if (c.category === 'NUMERIC' && c.min != null) return `${c.min} ~ ${c.max}`
  if (c.category === 'DATETIME' && c.min != null) return `${c.min} ~ ${c.max}`
  return '—'
}

// 文本列：非空值频次在前，NULL 另起一行灰显（与字符串 "NULL" 区分）
const distribution = c => (c.nullCount > 0 ? [...c.topValues, { value: null, count: c.nullCount }] : c.topValues)
const maxCount = c => Math.max(...distribution(c).map(v => v.count), 1)

function stopTimer() {
  if (timer) clearInterval(timer)
  timer = null
}

function abandonRun() {
  token++
  stopTimer()
  controller?.abort()
  controller = null
  if (activeQueryId) tableApi.profileCancel(props.tableId, activeQueryId).catch(() => {})
  activeQueryId = null
}

function resetResult() {
  if (state.value === 'running') abandonRun()
  state.value = 'idle'
  result.value = null
}

function toggle(id) {
  selected.value = selected.value.includes(id) ? selected.value.filter(x => x !== id) : [...selected.value, id]
  resetResult()
}

function clearSelection() {
  selected.value = []
  resetResult()
}

const errorText = (err, fallback) => err?.response?.data?.message || err?.message || fallback

async function showSql() {
  try {
    previewSql.value = (await tableApi.profilePreview(props.tableId, body())).sql
    sqlVisible.value = true
  } catch (err) {
    runError.value = errorText(err, '生成 SQL 失败')
    state.value = 'error'
  }
}

async function run() {
  abandonRun()
  const mine = ++token
  const queryId = `${Date.now().toString(36)}-${Math.random().toString(36).slice(2, 10)}`
  activeQueryId = queryId
  controller = new AbortController()
  state.value = 'running'
  result.value = null
  runningSql.value = ''
  elapsed.value = 0
  const started = Date.now()
  timer = setInterval(() => { elapsed.value = Math.floor((Date.now() - started) / 1000) }, 1000)
  tableApi.profilePreview(props.tableId, body())
    .then(p => { if (mine === token) runningSql.value = p.sql.replace(/\s+/g, ' ') })
    .catch(() => {})
  try {
    const res = await tableApi.profileRun(props.tableId, { ...body(), queryId }, controller.signal)
    if (mine !== token) return
    result.value = res
    state.value = res.cancelled ? 'cancelled' : 'done'
  } catch (err) {
    if (mine !== token) return
    runError.value = errorText(err, '剖析失败')
    state.value = 'error'
  } finally {
    if (mine === token) {
      stopTimer()
      activeQueryId = null
      controller = null
    }
  }
}

function cancel() {
  abandonRun()
  state.value = 'cancelled'
}

watch(() => props.tableId, async (id, _, onCleanup) => {
  let active = true
  onCleanup(() => { active = false })
  abandonRun()
  options.value = null
  loadError.value = ''
  selected.value = []
  state.value = 'idle'
  result.value = null
  try {
    const opts = await tableApi.profileOptions(id)
    if (!active) return
    options.value = opts
    scopeValue.value = opts.partitioned ? (opts.defaultPartitionId ?? null) : FULL
  } catch (err) {
    if (active) loadError.value = errorText(err, '字段剖析加载失败')
  }
}, { immediate: true })

onBeforeUnmount(abandonRun)
</script>

<style scoped>
.table-profile { display: grid; gap: 12px; }
.toolbar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.toolbar label { color: var(--odw-text-secondary); }
.scope-select { width: 260px; }
.grow { flex: 1; }
.split { display: grid; grid-template-columns: minmax(240px, 300px) minmax(0, 1fr); gap: 16px; align-items: start; }
.picker { display: grid; gap: 8px; }
.chips { display: flex; gap: 6px; flex-wrap: wrap; }
.columns { display: grid; gap: 2px; max-height: 420px; overflow: auto; }
.col-row { display: grid; grid-template-columns: auto minmax(0, 1fr) auto; gap: 8px; align-items: center; padding: 4px 2px; }
.col-row.locked { color: var(--odw-text-secondary); }
.col-name { display: grid; overflow-wrap: anywhere; }
.col-name small, h4 small { color: var(--odw-text-secondary); font-weight: 400; }
.col-type { font-family: var(--el-font-family-mono, monospace); font-size: 12px; color: var(--odw-text-secondary); }
.picker-foot { display: flex; justify-content: space-between; align-items: center; }
.result { display: grid; gap: 12px; min-width: 0; }
.placeholder { min-height: 220px; display: grid; place-content: center; justify-items: center; gap: 10px; text-align: center; }
.muted { color: var(--odw-text-secondary); }
.sql-line { font-size: 12px; color: var(--odw-text-secondary); overflow-wrap: anywhere; }
.info { color: var(--odw-text-secondary); }
.nullbar { display: inline-block; width: 60px; height: 6px; margin-right: 6px; background: var(--el-fill-color); border-radius: 3px; vertical-align: middle; overflow: hidden; }
.nullbar i { display: block; height: 100%; background: var(--el-color-warning); }
.profiles { display: grid; grid-template-columns: repeat(auto-fill, minmax(260px, 1fr)); gap: 20px 24px; margin-top: 8px; }
.profile-card h4 { margin: 0 0 8px; font-size: 14px; }
.bars { display: grid; gap: 4px; }
.bar { display: grid; grid-template-columns: minmax(60px, 120px) minmax(0, 1fr) auto; gap: 8px; align-items: center; font-size: 13px; }
.bar > span:first-child { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.track { height: 8px; background: var(--el-fill-color); border-radius: 4px; overflow: hidden; }
.track i { display: block; height: 100%; background: var(--el-color-primary); }
.num { font-variant-numeric: tabular-nums; }
.stats { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 8px 16px; }
.stats span { display: block; font-size: 12px; color: var(--odw-text-secondary); }
.stats b { font-weight: 600; overflow-wrap: anywhere; }
.sql-block { margin: 0; white-space: pre-wrap; font-family: var(--el-font-family-mono, monospace); }
@media (max-width: 900px) { .split { grid-template-columns: minmax(0, 1fr); } }
</style>
