<template>
  <el-drawer v-model="open" :title="title" size="min(100%, 560px)" append-to-body>
    <el-form v-if="open" label-position="top" :disabled="readonly || busy" @submit.prevent="save">
      <el-form-item v-if="pickTable" label="表">
        <el-select v-model="selected" filterable remote value-key="id" :remote-method="search" :loading="searching"
                   placeholder="搜索本空间可见的表">
          <el-option v-for="option in options" :key="option.id" :label="option.qualifiedName || option.tableName" :value="option" />
        </el-select>
      </el-form-item>
      <template v-if="target">
        <el-form-item label="规则类型">
          <el-select v-model="form.ruleType" data-testid="rule-type" @change="resetParams">
            <el-option v-for="type in RULE_ORDER" :key="type" :value="type" :label="TYPES[type]" :disabled="typeDisabled(type)">
              <span>{{ TYPES[type] }}</span><span class="option-hint">{{ typeHint(type) }}</span>
            </el-option>
          </el-select>
        </el-form-item>
        <template v-if="TEMPLATE_TYPES.includes(form.ruleType) && form.ruleType !== 'ROW_COUNT_CHANGE'">
          <el-form-item label="检查范围">
            <el-select v-model="form.params.scope">
              <el-option :label="BIZ_DATE_PARTITION" value="BIZ_DATE_PARTITION" :disabled="!partitionColumn" />
              <el-option label="整表" value="TABLE" />
            </el-select>
            <p v-if="form.params.scope === 'BIZ_DATE_PARTITION'" class="hint">取工作流全局参数 biz_date 的值。分区列 {{ partitionColumn }}</p>
          </el-form-item>
        </template>
        <template v-if="form.ruleType === 'ROW_COUNT_CHANGE'">
          <el-form-item label="和哪天的分区比">
            <el-radio-group v-model="form.params.compareDays">
              <el-radio-button :value="1">1 天前</el-radio-button>
              <el-radio-button :value="7">7 天前（同一星期几）</el-radio-button>
            </el-radio-group>
            <p class="hint">比较业务日期分区（{{ partitionColumn }} = ${biz_date}）和往前推的那个分区的行数。</p>
          </el-form-item>
          <el-form-item label="波动不超过">
            <div class="inline-fields"><el-input-number v-model="form.params.maxChangePercent" :min="0" :max="100" :precision="1" /> %</div>
          </el-form-item>
        </template>
        <template v-else-if="form.ruleType === 'NULL_RATE'">
          <el-form-item label="字段">
            <el-select v-model="form.params.column" filterable data-testid="rule-column">
              <el-option v-for="field in fields" :key="field.fieldName" :label="field.fieldName" :value="field.fieldName" />
            </el-select>
          </el-form-item>
          <el-form-item label="空值率不超过">
            <div class="inline-fields"><el-input-number v-model="form.params.maxNullPercent" :min="0" :max="100" :precision="2" /> %</div>
          </el-form-item>
        </template>
        <template v-else-if="form.ruleType === 'UNIQUE'">
          <el-form-item label="字段（多个字段按组合判断）">
            <el-select v-model="form.params.columns" multiple filterable data-testid="rule-columns">
              <el-option v-for="field in fields" :key="field.fieldName" :label="field.fieldName" :value="field.fieldName" />
            </el-select>
            <p class="hint">字段组合出现多次即为重复，重复行数必须为 0。空值也算一个取值。</p>
          </el-form-item>
        </template>
        <template v-else-if="form.ruleType === 'VALUE_RANGE'">
          <el-form-item label="字段">
            <el-select v-model="form.params.column" filterable>
              <el-option v-for="field in fields" :key="field.fieldName" :label="field.fieldName" :value="field.fieldName" />
            </el-select>
          </el-form-item>
          <el-form-item label="允许的取值">
            <el-radio-group v-model="form.params.mode">
              <el-radio-button value="RANGE">数值范围</el-radio-button>
              <el-radio-button value="ENUM">固定取值</el-radio-button>
            </el-radio-group>
          </el-form-item>
          <el-form-item v-if="form.params.mode === 'RANGE'" label="最小值 / 最大值（可只填一个）">
            <div class="inline-fields">
              <el-input-number v-model="form.params.min" :controls="false" placeholder="最小值" />
              <span>—</span>
              <el-input-number v-model="form.params.max" :controls="false" placeholder="最大值" />
            </div>
          </el-form-item>
          <el-form-item v-else label="取值（输入后回车）">
            <el-select v-model="form.params.values" multiple filterable allow-create default-first-option :reserve-keyword="false" placeholder="例如 paid、refunded" />
          </el-form-item>
          <el-form-item label="允许超出的行数">
            <el-input-number v-model="form.params.maxViolations" :min="0" :precision="0" />
            <p class="hint">空值不计入超出，需要时另加空值率规则。</p>
          </el-form-item>
        </template>
        <template v-else-if="form.ruleType === 'ROW_COUNT'">
          <el-form-item label="检查范围">
            <el-select v-model="form.params.scope">
              <el-option :label="BIZ_DATE_PARTITION" value="BIZ_DATE_PARTITION" :disabled="!partitionColumn" />
              <el-option label="整表" value="TABLE" />
            </el-select>
            <p v-if="form.params.scope === 'BIZ_DATE_PARTITION'" class="hint">取工作流全局参数 biz_date 的值。分区列 {{ partitionColumn }}</p>
          </el-form-item>
          <el-form-item label="行数不少于">
            <el-input-number v-model="form.params.minRows" :min="0" :precision="0" />
          </el-form-item>
        </template>
        <template v-else-if="form.ruleType === 'FRESHNESS'">
          <el-form-item label="取值方式">
            <el-select v-model="form.params.mode" @change="clearFreshnessInput">
              <el-option v-for="mode in freshnessModes" :key="mode" :value="mode" :label="MODES[mode]" />
            </el-select>
            <p v-if="form.strength === 'STRONG'" class="hint">最新数据必须到达业务日期 ${biz_date}。</p>
          </el-form-item>
          <el-form-item v-if="form.params.mode === 'column'" label="时间字段">
            <el-select v-model="form.params.loadedAtField" filterable allow-create default-first-option>
              <el-option v-for="field in fields" :key="field.fieldName" :label="field.fieldName" :value="field.fieldName" />
            </el-select>
          </el-form-item>
          <el-form-item v-else-if="form.params.mode === 'partition'" label="分区日期格式">
            <el-input v-model="form.params.partitionFormat" placeholder="yyyyMMdd" />
          </el-form-item>
          <el-form-item v-else-if="form.params.mode === 'custom_sql'" label="返回一个时间戳的 SELECT">
            <el-input v-model="form.params.loadedAtQuery" type="textarea" :rows="4" />
          </el-form-item>
          <el-form-item v-if="form.params.mode === 'column'" label="筛选条件">
            <el-input v-model="form.params.filterExpr" placeholder="可选 WHERE 谓词" />
          </el-form-item>
          <template v-if="form.strength === 'WEAK'">
            <el-form-item v-for="threshold in thresholds" :key="threshold.key" :label="threshold.label">
              <div class="inline-fields">
                <el-input-number v-model="form.params[threshold.key + 'Count']" :min="1" :precision="0" />
                <el-select v-model="form.params[threshold.key + 'Period']" style="width: 94px">
                  <el-option v-for="(label, unit) in PERIODS" :key="unit" :label="label" :value="unit" />
                </el-select>
              </div>
            </el-form-item>
          </template>
        </template>
        <template v-else>
          <el-form-item label="SQL（返回一个数字）">
            <el-input v-model="form.params.sql" type="textarea" :rows="5" placeholder="SELECT COUNT(*) FROM orders WHERE amount < 0" />
            <p class="hint">只能是一条 SELECT，返回一行一列数值。业务日期写成带引号的 '${biz_date}'，例如 WHERE dt = '${biz_date}'。</p>
          </el-form-item>
          <el-form-item label="期望">
            <div class="inline-fields">
              <el-select v-model="form.params.op" style="width: 74px">
                <el-option v-for="op in ['=', '>=', '<=', '>', '<']" :key="op" :value="op" />
              </el-select>
              <el-input-number v-model="form.params.expected" />
            </div>
          </el-form-item>
        </template>
        <el-form-item v-if="form.ruleType === 'CUSTOM_SQL' || TEMPLATE_TYPES.includes(form.ruleType)">
          <el-button v-if="!readonly" :loading="busy" data-testid="rule-trial" @click="preview">试运行</el-button>
          <p v-if="trial" class="hint" role="status" data-testid="rule-trial-result">{{ RESULTS[trial.status] }} {{ valueLabel(trial) }} {{ trial.message }}</p>
        </el-form-item>
        <el-form-item label="强弱">
          <el-radio-group v-model="form.strength" @change="changeStrength">
            <el-radio-button value="STRONG" :disabled="!strongSupported">强：不通过就阻断下游</el-radio-button>
            <el-radio-button value="WEAK">弱：只告警</el-radio-button>
          </el-radio-group>
          <p v-if="form.strength === 'STRONG'" class="hint">
            在产出任务{{ taskNames ? ' ' + taskNames + ' ' : '' }}之后检查，不通过则下游不运行。
            <template v-if="workflowNames">保存后需重新发布：{{ workflowNames }}。</template>
          </p>
          <p v-else class="hint">不通过会发消息并进入待处理，不影响下游。</p>
        </el-form-item>
        <el-form-item v-if="form.strength === 'WEAK'" label="检查时机" data-testid="check-timing">
          <div class="timing">
            <el-checkbox v-model="form.checkAfterRun">产出任务成功后{{ taskNames ? `（${taskNames}）` : '' }}</el-checkbox>
            <div class="inline-fields">
              <el-checkbox v-model="dailyEnabled" @change="toggleDaily">每天定时</el-checkbox>
              <el-time-select v-if="dailyEnabled" v-model="form.checkDailyAt" start="00:00" end="23:30" step="00:30" style="width: 110px" data-testid="check-daily-at" />
            </div>
          </div>
          <p class="hint">
            <template v-if="!form.checkAfterRun && !dailyEnabled">请至少选择一种。</template>
            <template v-else-if="dailyEnabled">定时检查不依赖工作流，没有产出任务的表也能检查；需要业务日期的规则按前一天检查。</template>
            <template v-else-if="!producers.length">这张表还没有产出任务，只选「产出任务成功后」不会触发检查。</template>
          </p>
        </el-form-item>
        <el-form-item label="启用"><el-switch v-model="form.enabled" /></el-form-item>
        <h4 v-if="rule">最近结果</h4>
        <QualityHistory v-if="rule" :history="rule.recent" />
      </template>
    </el-form>
    <template #footer>
      <div class="drawer-actions">
        <el-button v-if="rule && !readonly" type="danger" plain :disabled="busy" @click="remove">删除</el-button>
        <span class="spacer" />
        <el-button :disabled="busy" @click="open = false">{{ readonly ? '关闭' : '取消' }}</el-button>
        <el-button v-if="!readonly" type="primary" :disabled="!target || tableLoading" :loading="busy" @click="save">保存</el-button>
      </div>
    </template>
  </el-drawer>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { tableApi } from '@/api/table'
import { qualityApi } from '@/api/quality'
import QualityHistory from './QualityHistory.vue'
import { askBizDate, BIZ_DATE_PARTITION, MODES, PERIODS, RESULTS, TEMPLATE_TYPES, TYPES, valueLabel } from './qualityDisplay'

const props = defineProps({ table: Object, rule: Object, readonly: Boolean, pickTable: Boolean })
const open = defineModel({ type: Boolean, default: false })
const emit = defineEmits(['changed'])
const selected = ref(null), options = ref([]), searching = ref(false), tableLoading = ref(false)
const metadata = ref(null), fields = ref([]), producers = ref([]), trial = ref(null), busy = ref(false)
const target = computed(() => selected.value || props.table || props.rule?.table)
const partitionColumn = computed(() => metadata.value?.partitionColumn || '')
const engineSupported = computed(() => ['DORIS', 'MYSQL'].includes(
  (props.table?.sourceType || selected.value?.sourceType || props.rule?.sourceType || metadata.value?.sourceType || '').toUpperCase()))
const strongSupported = computed(() => engineSupported.value || props.rule?.strength === 'STRONG')
const RULE_ORDER = ['ROW_COUNT', 'ROW_COUNT_CHANGE', 'NULL_RATE', 'UNIQUE', 'VALUE_RANGE', 'FRESHNESS', 'CUSTOM_SQL']
// 模板规则只支持 Doris / MySQL；行数波动还要表按业务日期分区。编辑已有规则时不禁用它自己的类型
const typeDisabled = type => type !== props.rule?.ruleType && (
  (TEMPLATE_TYPES.includes(type) && !engineSupported.value) || (type === 'ROW_COUNT_CHANGE' && !partitionColumn.value))
const typeHint = type => {
  if (TEMPLATE_TYPES.includes(type) && !engineSupported.value) return '仅 Doris / MySQL 表'
  if (type === 'ROW_COUNT_CHANGE' && !partitionColumn.value) return '需按业务日期分区'
  return { ROW_COUNT_CHANGE: '和前几天比', NULL_RATE: '字段空值占比', UNIQUE: '字段不重复', VALUE_RANGE: '数值范围或固定取值' }[type] || ''
}
const freshnessModes = computed(() => {
  const modes = ['column']
  if (partitionColumn.value || props.rule?.params?.mode === 'partition') modes.push('partition')
  if (form.strength === 'WEAK') {
    modes.push('custom_sql')
    if (strongSupported.value || props.rule?.params?.mode === 'metadata') modes.push('metadata')
  }
  return modes
})
const thresholds = [{ key: 'errorAfter', label: '失败阈值' }, { key: 'warnAfter', label: '预警阈值（可选）' }]
const taskNames = computed(() => [...new Set(producers.value.map(row => row.taskName))].filter(Boolean).join('、'))
const workflowNames = computed(() => [...new Set(producers.value.map(row => row.workflowName))].filter(Boolean).join('、'))
const title = computed(() => `${props.readonly ? '查看规则' : props.rule ? '编辑规则' : '添加规则'}${target.value ? ' · ' + (target.value.tableName || target.value.name) : ''}`)
const form = reactive({ ruleType: 'ROW_COUNT', strength: 'STRONG', params: {}, enabled: true, checkAfterRun: true, checkDailyAt: null })
const dailyEnabled = ref(false)
function toggleDaily(on) { form.checkDailyAt = on ? (form.checkDailyAt || '09:00') : null }

function resetParams() {
  trial.value = null
  if (form.ruleType === 'ROW_COUNT') {
    form.params = { scope: partitionColumn.value ? 'BIZ_DATE_PARTITION' : 'TABLE', minRows: 100000 }
  } else if (form.ruleType === 'FRESHNESS') {
    form.strength = 'WEAK'
    form.params = { mode: 'column', partitionFormat: 'yyyyMMdd', errorAfterCount: 1, errorAfterPeriod: 'day', warnAfterPeriod: 'day' }
  } else if (form.ruleType === 'ROW_COUNT_CHANGE') {
    form.params = { compareDays: 1, maxChangePercent: 30 }
  } else if (form.ruleType === 'NULL_RATE') {
    form.params = { scope: partitionColumn.value ? 'BIZ_DATE_PARTITION' : 'TABLE', column: null, maxNullPercent: 0 }
  } else if (form.ruleType === 'UNIQUE') {
    form.params = { scope: partitionColumn.value ? 'BIZ_DATE_PARTITION' : 'TABLE', columns: [] }
  } else if (form.ruleType === 'VALUE_RANGE') {
    form.params = { scope: partitionColumn.value ? 'BIZ_DATE_PARTITION' : 'TABLE', column: null, mode: 'RANGE', min: null, max: null, values: [], maxViolations: 0 }
  } else form.params = { sql: '', op: '=', expected: 0 }
}
function clearFreshnessInput() {
  form.params.loadedAtField = null
  form.params.loadedAtQuery = null
  form.params.filterExpr = null
}
function changeStrength() {
  if (form.ruleType === 'FRESHNESS' && !freshnessModes.value.includes(form.params.mode)) {
    form.params.mode = 'column'
    clearFreshnessInput()
  }
}
watch(open, visible => {
  if (!visible) return
  selected.value = null
  options.value = []
  metadata.value = props.table || null
  Object.assign(form, { ruleType: 'ROW_COUNT', strength: 'STRONG', enabled: true, checkAfterRun: true, checkDailyAt: null })
  resetParams()
  if (props.rule) {
    const { ruleType, strength, enabled, params, checkAfterRun, checkDailyAt } = props.rule
    Object.assign(form, { ruleType, strength, enabled, params: { ...params }, checkAfterRun: checkAfterRun !== false, checkDailyAt: checkDailyAt || null })
  }
  dailyEnabled.value = Boolean(form.checkDailyAt)
}, { immediate: true })

watch(() => [open.value, target.value?.id], async ([visible, id], _, onCleanup) => {
  if (!visible || !id) { tableLoading.value = false; return }
  let active = true
  onCleanup(() => { active = false })
  tableLoading.value = true
  fields.value = []
  producers.value = props.rule?.producers || []
  const [info, columns, writers] = await Promise.allSettled([
    props.table?.id === id ? Promise.resolve(props.table) : tableApi.getById(id),
    tableApi.getFields(id),
    qualityApi.producers(id)
  ])
  if (!active) return
  if (info.status === 'fulfilled') metadata.value = info.value
  if (columns.status === 'fulfilled') fields.value = columns.value || []
  if (writers.status === 'fulfilled') producers.value = writers.value || []
  if (!props.rule && form.ruleType === 'ROW_COUNT') form.params.scope = partitionColumn.value ? 'BIZ_DATE_PARTITION' : 'TABLE'
  if (!strongSupported.value) form.strength = 'WEAK'
  tableLoading.value = false
}, { immediate: true })

let searchSequence = 0
async function search(keyword) {
  const seq = ++searchSequence
  searching.value = Boolean(keyword.trim())
  if (!searching.value) { options.value = []; return }
  try {
    const matches = await tableApi.searchOptions({ keyword, limit: 30 })
    if (seq === searchSequence) options.value = matches || []
  } catch {
    if (seq === searchSequence) options.value = []
  } finally {
    if (seq === searchSequence) searching.value = false
  }
}

function payload() {
  const params = { ...form.params }
  if (params.scope === 'BIZ_DATE_PARTITION' || form.ruleType === 'ROW_COUNT_CHANGE') params.partitionColumn = partitionColumn.value
  if (form.ruleType === 'VALUE_RANGE') {
    if (params.mode === 'ENUM') { delete params.min; delete params.max } else delete params.values
    for (const key of ['min', 'max']) if (params[key] == null) delete params[key]
  }
  for (const { key } of thresholds) if (params[key + 'Count'] == null) delete params[key + 'Period']
  return { ...form, params }
}
async function preview() {
  busy.value = true
  trial.value = null
  try {
    const draft = payload()
    const bizDate = await askBizDate([draft])
    trial.value = await qualityApi.check(target.value.id, props.rule?.id, { draft, bizDate })
  } catch {
    // Cancellation is handled by the prompt and API errors by the request client.
  } finally { busy.value = false }
}
async function save() {
  if (!target.value || busy.value || tableLoading.value) return
  busy.value = true
  try {
    const saved = await qualityApi.save(target.value.id, props.rule?.id, payload())
    const affected = saved.strength === 'STRONG' || props.rule?.strength === 'STRONG' ? [...new Set(saved.producers.map(row => row.workflowName))] : []
    ElMessage.success(affected.length ? `已保存。需重新发布：${affected.join('、')}` : '已保存')
    emit('changed')
    open.value = false
  } catch {
    // The request client displays the API error.
  } finally { busy.value = false }
}
async function remove() {
  try {
    await ElMessageBox.confirm('删除此规则？检查记录将保留。', '删除规则', { type: 'warning' })
    busy.value = true
    const affected = await qualityApi.remove(target.value.id, props.rule.id)
    const names = props.rule.strength === 'STRONG' ? [...new Set(affected.map(row => row.workflowName))] : []
    ElMessage.success(names.length ? `已删除。需重新发布：${names.join('、')}` : '已删除')
    emit('changed')
    open.value = false
  } catch {
    // Cancellation is handled by the prompt and API errors by the request client.
  } finally { busy.value = false }
}
</script>

<style scoped>
.inline-fields, .drawer-actions { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.spacer { flex: 1; }
.hint { margin: 5px 0 0; width: 100%; color: var(--el-text-color-secondary); line-height: 1.5; }
.timing { display: flex; flex-direction: column; gap: 6px; }
.option-hint { float: right; margin-left: 16px; color: var(--el-text-color-secondary); font-size: 12px; }
</style>
