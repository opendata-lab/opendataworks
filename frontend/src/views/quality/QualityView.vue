<template>
  <main class="quality-view">
    <el-tabs v-model="tab" @tab-change="changeTab">
      <el-tab-pane name="summary" label="质量大盘" />
      <el-tab-pane name="rules" label="规则配置" />
      <el-tab-pane name="results" label="运行记录" />
    </el-tabs>
    <el-alert v-if="error" title="数据质量加载失败" type="error" :closable="false" />
    <section v-loading="loading">
      <template v-if="tab === 'summary' && summary">
        <div class="metric-grid">
          <div><strong>{{ summary.counts.today }}</strong><span>今天检查次数</span></div>
          <div><strong class="failed">{{ summary.counts.strongFailed + summary.counts.weakFailed }}</strong>
            <span>今天未通过（强 {{ summary.counts.strongFailed }} · 弱 {{ summary.counts.weakFailed }}）</span></div>
          <div><strong>{{ passRate }}</strong><span>近 7 天通过率</span></div>
          <div><strong>{{ summary.coveredTables }} / {{ summary.totalTables }}</strong><span>有规则的表 / 表总数</span></div>
        </div>
        <h3>近 7 天问题最多的表</h3>
        <el-table :data="summary.problems" border empty-text="近 7 天没有未通过的检查">
          <el-table-column label="表" min-width="180"><template #default="{ row }">{{ tableLabel(row.table) }}</template></el-table-column>
          <el-table-column prop="failures" label="未通过次数" width="110" align="right" />
          <el-table-column label="最近一次" min-width="235"><template #default="{ row }">
            {{ timeLabel(row.latest) }} · {{ TYPES[row.ruleType] }} {{ valueLabel(row) }}
          </template></el-table-column>
          <el-table-column prop="table.owner" label="负责人" min-width="110" />
          <el-table-column width="92"><template #default="{ row }"><el-button link type="primary" @click="showResults(row.table)">看记录</el-button></template></el-table-column>
        </el-table>
      </template>
      <template v-if="tab !== 'summary'">
        <div class="filter-row">
          <el-input v-model="keyword" placeholder="搜索表名" clearable @change="filterChanged" />
          <el-select v-if="tab === 'rules'" v-model="strength" aria-label="规则强弱" @change="filterChanged">
            <el-option label="强 + 弱" value="" /><el-option label="强" value="STRONG" /><el-option label="弱" value="WEAK" />
          </el-select>
          <template v-else>
            <el-select v-model="status" aria-label="检查结果" @change="filterChanged">
              <el-option label="全部结果" value="" />
              <el-option v-for="(label, value) in RESULTS" :key="value" :label="label" :value="value" />
            </el-select>
            <el-select v-model="days" aria-label="时间范围" @change="filterChanged">
              <el-option label="近 7 天" :value="7" /><el-option label="近 30 天" :value="30" />
            </el-select>
            <el-tag v-if="selectedTable" closable @close="showResults(null)">{{ tableLabel(selectedTable) }}</el-tag>
          </template>
          <el-button v-if="tab === 'rules' && canWrite" type="primary" class="add-rule" @click="edit(null)">添加规则</el-button>
        </div>
        <el-table v-if="tab === 'rules'" :data="rows" border empty-text="暂无规则" :key="tab">
          <el-table-column label="表" min-width="170"><template #default="{ row }">{{ tableLabel(row.table) }}</template></el-table-column>
          <el-table-column label="规则" min-width="135"><template #default="{ row }">{{ TYPES[row.ruleType] }} <el-tag v-if="!row.enabled" type="info" size="small">停用</el-tag></template></el-table-column>
          <el-table-column label="强弱" width="76"><template #default="{ row }"><el-tag :type="strengthType(row.strength)">{{ strengthLabel(row.strength) }}</el-tag></template></el-table-column>
          <el-table-column label="最近结果" min-width="150"><template #default="{ row }">
            <template v-if="row.recent?.length"><el-tag :type="resultType(row.recent[0])">{{ RESULTS[row.recent[0].status] }}</el-tag> {{ valueLabel(row.recent[0]) }}</template>
            <span v-else>—</span>
          </template></el-table-column>
          <el-table-column label="最近 7 次" width="105"><template #default="{ row }"><QualityHistory dots :history="row.recent" /></template></el-table-column>
          <el-table-column label="产出任务" min-width="140"><template #default="{ row }">{{ row.producers.map(item => item.taskName).join('、') || '—' }}</template></el-table-column>
          <el-table-column width="78"><template #default="{ row }"><el-button link type="primary" @click="edit(row)">{{ canWrite ? '编辑' : '查看' }}</el-button></template></el-table-column>
        </el-table>
        <el-table v-else :data="rows" border empty-text="暂无检查记录" :key="tab">
          <el-table-column label="时间" width="150"><template #default="{ row }">{{ timeLabel(row.result.createdAt) }}</template></el-table-column>
          <el-table-column label="表" min-width="160"><template #default="{ row }">{{ tableLabel(row.table) }}</template></el-table-column>
          <el-table-column label="规则" min-width="105"><template #default="{ row }">{{ TYPES[row.result.ruleType] }}</template></el-table-column>
          <el-table-column label="强弱" width="72"><template #default="{ row }"><el-tag :type="strengthType(row.result.strength)">{{ strengthLabel(row.result.strength) }}</el-tag></template></el-table-column>
          <el-table-column label="结果" width="98"><template #default="{ row }"><el-tag :type="resultType(row.result)" :title="row.result.message">{{ RESULTS[row.result.status] }}</el-tag></template></el-table-column>
          <el-table-column label="实际值" min-width="115"><template #default="{ row }">{{ valueLabel(row.result) || '—' }}</template></el-table-column>
          <el-table-column label="触发" width="86"><template #default="{ row }">{{ TRIGGERS[row.result.trigger] || '—' }}</template></el-table-column>
          <el-table-column label="任务实例" min-width="110"><template #default="{ row }">
            <router-link v-if="row.runId" :to="objectLocation({ type: 'RUN', id: row.runId, spaceId: spaces.currentSpaceId })">#{{ row.result.workflowInstanceId }}</router-link>
            <span v-else>{{ row.result.workflowInstanceId ? '#' + row.result.workflowInstanceId : '—' }}</span>
          </template></el-table-column>
        </el-table>
        <el-pagination v-if="total > pageSize" v-model:current-page="page" :page-size="pageSize" :total="total" layout="prev, pager, next" @current-change="load" />
      </template>
    </section>
    <QualityRuleDrawer v-if="drawer" v-model="drawer" :rule="editing" :pick-table="!editing" :readonly="!canWrite" @changed="load" />
  </main>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { qualityApi } from '@/api/quality'
import { useSpaceStore } from '@/stores/spaces'
import { objectLocation } from '@/utils/objectLocation'
import QualityHistory from './QualityHistory.vue'
import QualityRuleDrawer from './QualityRuleDrawer.vue'
import { RESULTS, TRIGGERS, TYPES, resultType, strengthLabel, timeLabel, valueLabel } from './qualityDisplay'

const spaces = useSpaceStore()
const canWrite = computed(() => spaces.canWriteTables)
const tab = ref('summary'), keyword = ref(''), strength = ref(''), status = ref(''), days = ref(7), selectedTable = ref(null)
const summary = ref(null), rows = ref([]), loading = ref(false), error = ref(false), total = ref(0), page = ref(1)
const drawer = ref(false), editing = ref(null), pageSize = 20
const strengthType = value => value === 'STRONG' ? 'danger' : 'warning'
const tableLabel = table => table.name?.startsWith(`${table.database}.`) ? table.name : [table.database, table.name].filter(Boolean).join('.')
const passRate = computed(() => {
  const { weekTotal, weekPassed } = summary.value.counts
  return weekTotal ? `${Math.round(100 * weekPassed / weekTotal)}%` : '—'
})

let sequence = 0
async function load() {
  const id = ++sequence
  const current = tab.value
  loading.value = true
  error.value = false
  try {
    if (current === 'summary') {
      const data = await qualityApi.summary()
      if (id === sequence) summary.value = data
    } else {
      const params = { keyword: keyword.value.trim(), page: page.value, size: pageSize }
      const data = current === 'rules'
        ? await qualityApi.rules({ ...params, strength: strength.value })
        : await qualityApi.results({ ...params, status: status.value, days: days.value, tableId: selectedTable.value?.id })
      if (id === sequence) {
        rows.value = data.records || []
        total.value = data.total || 0
      }
    }
  } catch {
    if (id === sequence) error.value = true
  } finally {
    if (id === sequence) loading.value = false
  }
}
function filterChanged() { page.value = 1; load() }
function changeTab() {
  rows.value = []
  total.value = 0
  keyword.value = ''
  selectedTable.value = null
  filterChanged()
}
function showResults(table) {
  tab.value = 'results'
  selectedTable.value = table
  rows.value = []
  filterChanged()
}
function edit(rule) { editing.value = rule; drawer.value = true }
watch(() => spaces.currentSpaceId, () => {
  summary.value = null
  drawer.value = false
  changeTab()
}, { immediate: true })
</script>

<style scoped>
.quality-view { padding: 16px 20px; color: var(--el-text-color-primary); }
.metric-grid { display: grid; grid-template-columns: repeat(auto-fit, minmax(175px, 1fr)); gap: 12px; margin-bottom: 22px; }
.metric-grid > div { display: grid; gap: 6px; padding: 14px 16px; border: 1px solid var(--el-border-color-light); border-radius: 6px; }
.metric-grid strong { font-size: 24px; }
.metric-grid span { color: var(--el-text-color-secondary); }
.failed { color: var(--el-color-danger); }
h3 { margin: 0 0 10px; font-size: 15px; }
.filter-row { display: flex; gap: 10px; align-items: center; flex-wrap: wrap; margin: 0 0 12px; }
.filter-row .el-input { width: 195px; }
.filter-row .el-select { width: 120px; }
.add-rule { margin-left: auto; }
.el-pagination { justify-content: flex-end; margin-top: 12px; }
</style>
