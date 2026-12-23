<template>
  <section v-if="table?.id" v-loading="loading" class="quality-panel">
    <div class="quality-toolbar">
      <span>{{ rules.length }} 条规则<span v-if="producerNames"> · 产出任务 {{ producerNames }}</span></span>
      <div v-if="canWrite" class="quality-actions">
        <el-button size="small" :disabled="!enabled.length" :loading="checking" @click="checkAll">立即检查</el-button>
        <el-button type="primary" size="small" @click="edit(null)">添加规则</el-button>
      </div>
    </div>
    <el-alert v-if="error" type="error" :title="error" :closable="false" />
    <el-empty v-else-if="!loading && !rules.length" description="暂无数据质量规则" :image-size="64" />
    <div v-for="rule in rules" :key="rule.id" class="rule-row">
      <div class="rule-heading">
        <el-tag :type="rule.strength === 'STRONG' ? 'danger' : 'warning'" size="small">{{ strengthLabel(rule.strength) }}</el-tag>
        <strong>{{ TYPES[rule.ruleType] }}</strong>
        <el-tag v-if="!rule.enabled" type="info" size="small">停用</el-tag>
        <span class="spacer" />
        <QualityHistory dots :history="rule.recent" />
        <el-button link type="primary" @click="edit(rule)">{{ canWrite ? '编辑' : '查看' }}</el-button>
      </div>
      <div>{{ ruleDetails(rule) }}</div>
      <div v-if="rule.recent?.length" class="recent">
        最近 {{ timeLabel(rule.recent[0].createdAt) }}
        <el-tag :type="resultType(rule.recent[0])" size="small">{{ RESULTS[rule.recent[0].status] }}</el-tag>
        {{ valueLabel(rule.recent[0]) }}
      </div>
    </div>
    <p v-if="rules.length" class="recent">最近 7 次结果 · 绿 通过 · 红 强规则未通过 · 黄 弱规则未通过 · 灰 执行失败</p>
    <QualityRuleDrawer v-if="drawer" v-model="drawer" :rule="editing" :table="table" :readonly="!canWrite" @changed="reload" />
  </section>
  <el-empty v-else description="表尚未纳入数据目录" :image-size="64" />
</template>

<script setup>
import { computed, inject, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { qualityApi } from '@/api/quality'
import { isDemoMode } from '@/demo/runtime'
import QualityRuleDrawer from '@/views/quality/QualityRuleDrawer.vue'
import QualityHistory from '@/views/quality/QualityHistory.vue'
import { askBizDate, RESULTS, TYPES, resultType, ruleDetails, strengthLabel, timeLabel, valueLabel } from '@/views/quality/qualityDisplay'

const ctx = inject('dataStudioCtx')
const table = computed(() => ctx.tabStates[ctx.activeTab.value]?.table)
const canWrite = computed(() => !isDemoMode && ctx.canWriteTables?.value)
const rules = ref([]), producers = ref([]), loading = ref(false), checking = ref(false), error = ref('')
const drawer = ref(false), editing = ref(null), reloadKey = ref(0)
const reload = () => { reloadKey.value += 1 }
const enabled = computed(() => rules.value.filter(rule => rule.enabled))
const producerNames = computed(() => [...new Set(producers.value.map(row => row.taskName))].filter(Boolean).join('、'))

watch(() => [table.value?.id, ctx.spaces?.currentSpaceId, reloadKey.value], async ([id, spaceId], previous, onCleanup) => {
  let active = true
  onCleanup(() => { active = false })
  if (!previous || id !== previous[0] || spaceId !== previous[1]) {
    drawer.value = false
    rules.value = []
    producers.value = []
    checking.value = false
  }
  error.value = ''
  if (!id) { loading.value = false; return }
  loading.value = true
  try {
    const [data, writers] = await Promise.all([qualityApi.tableRules(id), qualityApi.producers(id)])
    if (active) { rules.value = data || []; producers.value = writers || [] }
  } catch {
    if (active) error.value = '数据质量规则加载失败'
  } finally {
    if (active) loading.value = false
  }
}, { immediate: true })

function edit(rule) {
  editing.value = rule
  drawer.value = true
}

async function checkAll() {
  const id = table.value.id
  const spaceId = ctx.spaces?.currentSpaceId
  const sameTable = () => table.value?.id === id && ctx.spaces?.currentSpaceId === spaceId
  const batch = enabled.value
  checking.value = true
  try {
    const bizDate = await askBizDate(batch)
    if (!sameTable()) return
    let failed = 0
    for (const rule of batch) {
      if (!sameTable()) return
      try {
        const result = await qualityApi.check(id, rule.id, { bizDate })
        if (result.status !== 'PASS') failed++
      } catch { failed++ }
    }
    if (sameTable()) ElMessage[failed ? 'warning' : 'success'](
      failed ? `检查完成，${failed} 条规则未通过或执行失败` : '检查完成，全部通过'
    )
  } catch {
    // The operator dismissed the date prompt.
  } finally {
    if (sameTable()) { checking.value = false; reload() }
  }
}
</script>

<style scoped>
.quality-panel { padding: 12px; }
.quality-toolbar, .quality-actions, .rule-heading { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.quality-toolbar { justify-content: space-between; margin-bottom: 14px; }
.rule-row { display: grid; gap: 6px; padding: 12px 0; border-bottom: 1px solid var(--el-border-color-lighter); }
.spacer { flex: 1; }
.recent, .quality-toolbar { color: var(--el-text-color-secondary); font-size: 12px; }
</style>
