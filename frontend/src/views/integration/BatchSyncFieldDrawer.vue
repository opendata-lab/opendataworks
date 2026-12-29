<template>
  <el-drawer :model-value="Boolean(row)" :title="title" size="560px" destroy-on-close @update:model-value="v => { if (!v) emit('close') }">
    <div v-if="row" class="tbl">
      <table>
        <thead><tr><th>源字段</th><th>类型</th><th>目标字段</th><th>类型</th><th /></tr></thead>
        <tbody>
          <tr v-for="(c, i) in row.columns || []" :key="i">
            <td :class="{ muted: !c.source }">{{ c.source || '—' }}</td>
            <td class="mono muted">{{ c.sourceType || '' }}</td>
            <td :class="{ muted: !c.target }">{{ c.target || '—' }}</td>
            <td class="mono muted">{{ c.targetType || '' }}</td>
            <td>
              <span v-if="c.source && c.target" class="pill ok">一致</span>
              <span v-else-if="c.source" class="pill warn">目标没有，不同步</span>
              <span v-else class="pill dim">源表没有</span>
            </td>
          </tr>
        </tbody>
      </table>
    </div>
    <template #footer><el-button @click="emit('close')">关闭</el-button></template>
  </el-drawer>
</template>

<script setup>
import { computed } from 'vue'
const props = defineProps({ row: { type: Object, default: null }, sourceDb: { type: String, default: '' } })
const emit = defineEmits(['close'])
const title = computed(() => !props.row ? '字段对比' : `字段对比：${props.sourceDb ? `${props.sourceDb}.` : ''}${props.row.sourceTable} → ${props.row.targetTable || '—'}`)
</script>

<style scoped>
.tbl { overflow-x: auto; background: #fff; border: 1px solid #e2e8f0; border-radius: 8px; }
table { width: 100%; border-collapse: collapse; font-size: 13px; }
th, td { text-align: left; padding: 8px 11px; border-bottom: 1px solid #e2e8f0; white-space: nowrap; }
th { color: #64748b; font-weight: 500; font-size: 12px; background: #f1f5f9; }
tr:last-child td { border-bottom: 0; }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; }
.muted { color: #64748b; }
.pill { display: inline-block; font-size: 11px; padding: 1px 7px; border-radius: 10px; line-height: 17px; }
.pill.ok { color: #15803d; background: #e7f5ec; }
.pill.warn { color: #9a5b00; background: #fdf3e1; }
.pill.dim { color: #64748b; background: #f1f5f9; }
</style>
