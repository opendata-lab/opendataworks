<template>
  <el-dialog
    :model-value="modelValue"
    title="导出查询结果"
    width="540px"
    append-to-body
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
    @open="resetForm"
  >
    <el-form label-width="84px" class="export-form" @submit.prevent>
      <el-form-item label="格式">
        <el-radio-group v-model="form.format" data-test="export-format">
          <el-radio v-for="item in EXPORT_FORMATS" :key="item.value" :value="item.value">{{ item.label }}</el-radio>
        </el-radio-group>
      </el-form-item>

      <el-form-item label="范围">
        <el-radio-group v-model="form.range" class="range-group" data-test="export-range">
          <el-radio :value="EXPORT_RANGE_RETURNED">已返回的行（{{ returnedRowCount }} 行）</el-radio>
          <el-radio :value="EXPORT_RANGE_SELECTED" :disabled="!selectionScope">
            {{ selectionScope ? `选中区域（${selectionScope.rows.length} 行 × ${selectionScope.columns.length} 列）` : '选中区域（未选择）' }}
          </el-radio>
          <el-radio :value="EXPORT_RANGE_RERUN" :disabled="!canRerun">重新查询全量（最多 10,000 行）</el-radio>
        </el-radio-group>
        <div v-if="!sourceTableName" class="field-hint" data-test="export-rerun-hint">
          按当前 SQL 重新执行，SQL 里的 LIMIT 仍然生效
        </div>
      </el-form-item>

      <el-form-item v-if="form.format === 'SQL'" label="目标表名">
        <el-input
          v-model="form.targetTable"
          placeholder="例如 opendataworks.orders_backup"
          data-test="export-target-table"
          :class="{ 'is-error': !!targetTableError }"
          @input="targetTableError = ''"
        />
        <div v-if="targetTableError" class="field-hint is-error" role="alert">{{ targetTableError }}</div>
        <div v-else class="field-hint">{{ sourceTableName ? '已按表标签的表填好，可修改' : '自定义查询不确定目标表，请填写' }}</div>
      </el-form-item>

      <el-form-item v-if="form.format === 'CSV'" label="选项">
        <el-checkbox v-model="form.includeHeader">包含表头</el-checkbox>
        <el-checkbox v-model="form.bom">UTF-8 BOM（Excel 直接打开不乱码）</el-checkbox>
      </el-form-item>

      <el-form-item label="文件名">
        <div class="file-name">
          <el-input v-model="form.fileName" data-test="export-file-name" />
          <span class="file-ext">{{ fileExtension }}</span>
        </div>
      </el-form-item>
    </el-form>

    <el-alert
      v-if="truncatedInScope > 0"
      type="warning"
      :closable="false"
      show-icon
      class="export-alert"
      :title="`有 ${truncatedInScope} 个值超过 64 KB 已截断，导出文件中也是截断后的值。要完整值请选「重新查询全量」。`"
    />
    <el-alert
      v-else-if="form.range === EXPORT_RANGE_RETURNED && resultSet?.hasMore"
      type="info"
      :closable="false"
      show-icon
      class="export-alert"
      title="查询结果没有全部返回，这里只导出已返回的行。要更多行请选「重新查询全量」。"
    />

    <p class="export-note" data-test="export-note">按你的表权限执行。{{ binaryExportNote }}。</p>

    <template #footer>
      <el-button @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="exporting" data-test="export-submit" @click="submit">导出</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import dayjs from 'dayjs'
import { dataQueryApi } from '@/api/query'
import { notifyError } from '@/utils/errorNotification'
import {
  EXPORT_FORMATS,
  EXPORT_RANGE_RERUN,
  EXPORT_RANGE_RETURNED,
  EXPORT_RANGE_SELECTED,
  buildExportRequest,
  buildExportSuccessNotice,
  countTruncatedInScope,
  formatSourceTableName,
  getFormatExtension,
  readBlobErrorMessage,
  readExportResponseMeta,
  resolveRerunSql,
  resolveResultColumns,
  sliceSelection
} from './exportRequest'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  resultSet: { type: Object, default: null },
  // 网格 selection-change 的 range；没有选区时为 null
  selectionRange: { type: Object, default: null },
  // { clusterId, database, executedSql, sourceTable: { dbName, tableName } | null, sourceType }
  context: { type: Object, default: () => ({}) }
})
const emit = defineEmits(['update:modelValue', 'exported'])

const form = reactive({
  format: 'CSV',
  range: EXPORT_RANGE_RETURNED,
  targetTable: '',
  includeHeader: true,
  bom: true,
  fileName: ''
})
const exporting = ref(false)
const targetTableError = ref('')

const returnedRowCount = computed(() => (Array.isArray(props.resultSet?.rows) ? props.resultSet.rows.length : 0))
const selectionScope = computed(() => sliceSelection(props.resultSet, props.selectionRange))
const sourceTableName = computed(() => formatSourceTableName(props.context?.sourceTable))
const canRerun = computed(
  () => !!props.context?.clusterId && !!resolveRerunSql(props.context, props.resultSet)
)
const fileExtension = computed(() => getFormatExtension(form.format))
const binaryExportNote = computed(() =>
  form.format === 'SQL' ? '二进制列导出为 NULL' : '二进制列按 Base64 文本导出'
)

const truncatedInScope = computed(() => {
  if (form.range === EXPORT_RANGE_RERUN) return 0
  if (form.range === EXPORT_RANGE_SELECTED) return countTruncatedInScope(props.resultSet, selectionScope.value)
  const columns = resolveResultColumns(props.resultSet)
  const rows = Array.isArray(props.resultSet?.rows) ? props.resultSet.rows : []
  return countTruncatedInScope(props.resultSet, { columns, rows, rowOffset: 0 })
})

const resetForm = () => {
  form.format = 'CSV'
  form.range = selectionScope.value && selectionScope.value.rows.length > 1 ? EXPORT_RANGE_SELECTED : EXPORT_RANGE_RETURNED
  form.targetTable = sourceTableName.value
  form.includeHeader = true
  form.bom = true
  const base = props.context?.sourceTable?.tableName || 'query_result'
  form.fileName = `${base}_${dayjs().format('YYYYMMDD_HHmmss')}`
  targetTableError.value = ''
}

const triggerDownload = (blob, fileName) => {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  document.body.appendChild(link)
  link.click()
  link.remove()
  setTimeout(() => URL.revokeObjectURL(url), 0)
}

const submit = async () => {
  const built = buildExportRequest({
    form,
    resultSet: props.resultSet,
    selectionRange: props.selectionRange,
    context: props.context
  })
  if (!built.ok) {
    if (form.format === 'SQL' && !String(form.targetTable || '').trim()) {
      targetTableError.value = built.message
    } else {
      ElMessage.warning(built.message)
    }
    return
  }
  exporting.value = true
  try {
    const response = await dataQueryApi.exportFile(built.body, {
      params: { spaceId: props.resultSet?.executedSpaceId }
    })
    const meta = readExportResponseMeta(response.headers)
    const fileName = meta.fileName || `${form.fileName || 'export'}${fileExtension.value}`
    triggerDownload(response.data, fileName)
    const notice = buildExportSuccessNotice(meta)
    if (notice.type === 'warning') {
      ElMessage.warning(notice.message)
    } else {
      ElMessage.success(notice.message)
    }
    emit('exported', { fileName, ...meta })
    emit('update:modelValue', false)
  } catch (error) {
    notifyError(error, { message: await readBlobErrorMessage(error) })
  } finally {
    exporting.value = false
  }
}
</script>

<style scoped>
.range-group {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 4px;
}

.field-hint {
  width: 100%;
  margin-top: 4px;
  font-size: 12px;
  line-height: 18px;
  color: var(--el-text-color-secondary);
}

.field-hint.is-error {
  color: var(--el-color-danger);
}

.is-error :deep(.el-input__wrapper) {
  box-shadow: 0 0 0 1px var(--el-color-danger) inset;
}

.file-name {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
}

.file-ext {
  color: var(--el-text-color-secondary);
}

.export-alert {
  margin-top: 4px;
}

.export-note {
  margin: 12px 0 0;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
</style>
