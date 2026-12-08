<template>
  <aside
    class="value-viewer"
    tabindex="0"
    aria-label="值查看器"
    @keydown="onKeydown"
  >
    <header class="value-viewer__header">
      <div class="value-viewer__tabs" role="tablist" aria-label="查看方式">
        <button
          type="button"
          role="tab"
          class="value-viewer__tab"
          :class="{ 'is-selected': mode === 'cell' }"
          :aria-selected="mode === 'cell'"
          data-test="tab-cell"
          @click="emit('update:mode', 'cell')"
        >单元格</button>
        <button
          type="button"
          role="tab"
          class="value-viewer__tab"
          :class="{ 'is-selected': mode === 'row' }"
          :aria-selected="mode === 'row'"
          data-test="tab-row"
          @click="emit('update:mode', 'row')"
        >整行</button>
      </div>
      <span class="value-viewer__position" data-test="position">第 {{ rowCount ? currentRowIndex + 1 : 0 }} / {{ rowCount }} 行</span>
      <div class="value-viewer__nav">
        <button
          type="button"
          class="value-viewer__icon-btn"
          aria-label="上一行"
          title="上一行"
          data-test="prev-row"
          :disabled="currentRowIndex <= 0"
          @click="moveRow(-1)"
        ><el-icon><ArrowUp /></el-icon></button>
        <button
          type="button"
          class="value-viewer__icon-btn"
          aria-label="下一行"
          title="下一行"
          data-test="next-row"
          :disabled="currentRowIndex >= rowCount - 1"
          @click="moveRow(1)"
        ><el-icon><ArrowDown /></el-icon></button>
        <button
          type="button"
          class="value-viewer__icon-btn"
          aria-label="关闭值查看器"
          title="关闭"
          data-test="close"
          @click="emit('close')"
        ><el-icon><Close /></el-icon></button>
      </div>
    </header>

    <div v-if="!currentRow" class="value-viewer__empty">暂无数据</div>

    <section v-else-if="mode === 'cell'" class="value-viewer__cell" data-test="cell-view">
      <div class="value-viewer__meta">
        <span class="value-viewer__label" :title="currentColumn?.label">{{ currentColumn?.label || '-' }}</span>
        <span v-if="currentColumn?.typeName" class="value-viewer__type">{{ currentColumn.typeName }}</span>
        <span class="value-viewer__length" data-test="length">{{ lengthText }}</span>
      </div>
      <div class="value-viewer__actions">
        <button
          v-if="parsedJson !== undefined"
          type="button"
          class="value-viewer__toggle"
          :class="{ 'is-selected': formatJson }"
          :aria-pressed="formatJson"
          data-test="toggle-json"
          @click="formatJson = !formatJson"
        >格式化 JSON</button>
        <button
          type="button"
          class="value-viewer__toggle"
          :class="{ 'is-selected': wrap }"
          :aria-pressed="wrap"
          data-test="toggle-wrap"
          @click="wrap = !wrap"
        >自动换行</button>
        <button
          type="button"
          class="value-viewer__toggle"
          data-test="copy"
          :disabled="isNullValue(currentValue)"
          @click="copyCurrent"
        >复制</button>
      </div>
      <div v-if="currentTruncation" class="value-viewer__notice" data-test="truncated-notice">
        值大小 {{ formatBytes(currentTruncation.bytes) }}，超过 64 KB，这里只显示前 64 KB。完整内容请导出。
      </div>
      <div class="value-viewer__body">
        <span v-if="isNullValue(currentValue)" class="value-viewer__null" data-test="cell-null">NULL</span>
        <span v-else-if="currentValue === ''" class="value-viewer__blank" data-test="cell-empty">（空字符串）</span>
        <pre v-else class="value-viewer__pre" :class="{ 'is-wrap': wrap }" data-test="cell-value">{{ displayText }}</pre>
      </div>
    </section>

    <section v-else class="value-viewer__row" data-test="row-view">
      <button
        v-for="column in columnList"
        :key="column.key"
        type="button"
        class="value-viewer__field"
        :class="{ 'is-current': column.key === currentColumn?.key }"
        :data-key="column.key"
        data-test="row-field"
        @click="openField(column.key)"
      >
        <span class="value-viewer__field-head">
          <span class="value-viewer__label">{{ column.label }}</span>
          <span v-if="column.typeName" class="value-viewer__type">{{ column.typeName }}</span>
          <span v-if="findTruncation(currentRowIndex, column.key)" class="value-viewer__flag">已截断</span>
        </span>
        <span v-if="isNullValue(currentRow[column.key])" class="value-viewer__null">NULL</span>
        <span v-else-if="currentRow[column.key] === ''" class="value-viewer__blank">（空字符串）</span>
        <span v-else class="value-viewer__field-value">{{ toRawText(currentRow[column.key]) }}</span>
      </button>
    </section>
  </aside>
</template>

<script setup>
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ArrowUp, ArrowDown, Close } from '@element-plus/icons-vue'
import { copyText } from '@/utils/clipboard'

const props = defineProps({
  columns: { type: Array, default: () => [] },
  columnMeta: { type: Array, default: () => [] },
  rows: { type: Array, default: () => [] },
  truncatedCells: { type: Array, default: () => [] },
  rowIndex: { type: Number, default: 0 },
  columnKey: { type: String, default: '' },
  mode: { type: String, default: 'cell' }
})

const emit = defineEmits(['update:rowIndex', 'update:columnKey', 'update:mode', 'close'])

const formatJson = ref(true)
const wrap = ref(true)

const isNullValue = (value) => value === null || value === undefined

const toRawText = (value) => {
  if (isNullValue(value)) return ''
  if (typeof value === 'object') {
    try {
      return JSON.stringify(value)
    } catch (error) {
      return String(value)
    }
  }
  return String(value)
}

// Only an object or array counts as JSON worth formatting; a bare number or
// quoted string parses as JSON too but gains nothing from pretty-printing.
const parseJsonValue = (value) => {
  if (value && typeof value === 'object') return value
  if (typeof value !== 'string') return undefined
  const text = value.trim()
  if (!(text.startsWith('{') || text.startsWith('['))) return undefined
  try {
    const parsed = JSON.parse(text)
    return parsed && typeof parsed === 'object' ? parsed : undefined
  } catch (error) {
    return undefined
  }
}

const formatBytes = (bytes) => {
  const size = Number(bytes) || 0
  if (size >= 1024 * 1024) return `${(size / (1024 * 1024)).toFixed(1)} MB`
  if (size >= 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${size} B`
}

const columnList = computed(() => {
  if (Array.isArray(props.columnMeta) && props.columnMeta.length) {
    return props.columnMeta.map((item) => ({
      key: String(item?.key ?? ''),
      label: String(item?.label ?? item?.key ?? ''),
      typeName: item?.typeName ? String(item.typeName) : ''
    }))
  }
  return (props.columns || []).map((key) => ({ key: String(key ?? ''), label: String(key ?? ''), typeName: '' }))
})

const rowCount = computed(() => (Array.isArray(props.rows) ? props.rows.length : 0))
// A new query can return fewer rows than the stored index; clamp for display.
const currentRowIndex = computed(() => Math.min(Math.max(0, Number(props.rowIndex) || 0), Math.max(0, rowCount.value - 1)))
const currentRow = computed(() => (rowCount.value ? props.rows[currentRowIndex.value] || null : null))
const currentColumn = computed(() =>
  columnList.value.find((column) => column.key === props.columnKey) || columnList.value[0] || null
)
const currentValue = computed(() => (currentRow.value && currentColumn.value ? currentRow.value[currentColumn.value.key] : null))

const findTruncation = (rowIndex, key) =>
  (props.truncatedCells || []).find((cell) => Number(cell?.row) === rowIndex && cell?.key === key) || null

const currentTruncation = computed(() =>
  currentColumn.value ? findTruncation(currentRowIndex.value, currentColumn.value.key) : null
)

const rawText = computed(() => toRawText(currentValue.value))
const parsedJson = computed(() => parseJsonValue(currentValue.value))
const displayText = computed(() =>
  parsedJson.value !== undefined && formatJson.value ? JSON.stringify(parsedJson.value, null, 2) : rawText.value
)

const lengthText = computed(() => {
  if (currentTruncation.value) return `原始 ${formatBytes(currentTruncation.value.bytes)}，已截断`
  if (isNullValue(currentValue.value)) return ''
  return `${Array.from(rawText.value).length.toLocaleString('en-US')} 字符`
})

const moveRow = (delta) => {
  const next = currentRowIndex.value + delta
  if (next < 0 || next >= rowCount.value) return
  emit('update:rowIndex', next)
}

const openField = (key) => {
  emit('update:columnKey', key)
  emit('update:mode', 'cell')
}

const copyCurrent = async () => {
  if (isNullValue(currentValue.value)) return
  await copyText(rawText.value)
  ElMessage.success('已复制')
}

const onKeydown = (event) => {
  if (event.key === 'Escape') {
    event.preventDefault()
    emit('close')
  } else if (event.key === 'ArrowUp') {
    event.preventDefault()
    moveRow(-1)
  } else if (event.key === 'ArrowDown') {
    event.preventDefault()
    moveRow(1)
  }
}
</script>

<style scoped>
.value-viewer {
  flex: 0 0 340px;
  width: 340px;
  min-height: 0;
  display: flex;
  flex-direction: column;
  border-left: 1px solid #e2e8f0;
  background: #fff;
  font-size: var(--studio-font-ui, 12px);
  color: #334155;
  outline: none;
}

.value-viewer:focus-visible {
  box-shadow: inset 0 0 0 1px #9ab6d8;
}

.value-viewer__header {
  display: flex;
  align-items: center;
  gap: 8px;
  height: 32px;
  padding: 0 6px 0 8px;
  border-bottom: 1px solid #eef1f5;
  flex-shrink: 0;
}

.value-viewer__tabs {
  display: flex;
  gap: 2px;
}

.value-viewer__tab,
.value-viewer__toggle,
.value-viewer__icon-btn {
  border: 0;
  background: transparent;
  color: #64748b;
  font: inherit;
  cursor: pointer;
  border-radius: 3px;
}

.value-viewer__tab,
.value-viewer__toggle {
  height: 22px;
  padding: 0 6px;
}

.value-viewer__tab:hover,
.value-viewer__toggle:hover:not(:disabled),
.value-viewer__icon-btn:hover:not(:disabled) {
  color: #3f6fa7;
}

.value-viewer__tab.is-selected,
.value-viewer__toggle.is-selected {
  color: #3f6fa7;
  background: #edf3fb;
}

.value-viewer__position {
  flex: 1;
  min-width: 0;
  color: #94a3b8;
  white-space: nowrap;
}

.value-viewer__nav {
  display: flex;
  gap: 2px;
}

.value-viewer__icon-btn {
  width: 22px;
  height: 22px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}

.value-viewer__icon-btn:disabled,
.value-viewer__toggle:disabled {
  color: #cbd5e1;
  cursor: not-allowed;
}

.value-viewer__empty {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
  color: #94a3b8;
}

.value-viewer__cell {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 10px 8px;
}

.value-viewer__meta {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.value-viewer__label {
  font-weight: 600;
  color: #1f2f3d;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}

.value-viewer__type {
  color: #64748b;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: var(--studio-font-detail, 11px);
  white-space: nowrap;
}

.value-viewer__length {
  margin-left: auto;
  color: #94a3b8;
  white-space: nowrap;
}

.value-viewer__actions {
  display: flex;
  gap: 4px;
}

.value-viewer__notice {
  padding: 6px 8px;
  border-radius: 3px;
  background: #fdf6ec;
  color: #b4741f;
  line-height: 1.5;
}

.value-viewer__body {
  flex: 1;
  min-height: 0;
  overflow: auto;
}

.value-viewer__pre {
  margin: 0;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: var(--studio-font-reading, 12px);
  line-height: 1.55;
  color: #1f2f3d;
  white-space: pre;
}

.value-viewer__pre.is-wrap {
  white-space: pre-wrap;
  word-break: break-all;
}

.value-viewer__null {
  color: #94a3b8;
  font-style: italic;
}

.value-viewer__blank {
  color: #94a3b8;
}

.value-viewer__row {
  flex: 1;
  min-height: 0;
  overflow: auto;
  padding: 4px 0;
}

.value-viewer__field {
  display: flex;
  flex-direction: column;
  gap: 2px;
  width: 100%;
  padding: 6px 10px;
  border: 0;
  border-bottom: 1px solid #f1f4f8;
  background: transparent;
  text-align: left;
  font: inherit;
  color: inherit;
  cursor: pointer;
}

.value-viewer__field:hover {
  background: #f8fafc;
}

.value-viewer__field.is-current {
  background: #f3f7fc;
}

.value-viewer__field-head {
  display: flex;
  align-items: baseline;
  gap: 8px;
  min-width: 0;
}

.value-viewer__flag {
  color: #b4741f;
  font-size: var(--studio-font-detail, 11px);
}

.value-viewer__field-value {
  display: -webkit-box;
  -webkit-box-orient: vertical;
  -webkit-line-clamp: 3;
  line-clamp: 3;
  overflow: hidden;
  white-space: pre-wrap;
  word-break: break-all;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  line-height: 1.5;
  color: #1f2f3d;
}
</style>
