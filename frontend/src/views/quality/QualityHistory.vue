<template>
  <span v-if="dots" class="quality-dots" aria-label="最近 7 次结果">
    <i v-for="(result, index) in [...history].reverse()" :key="result.id || index"
       :class="resultType(result)" :title="`${timeLabel(result.createdAt)} · ${RESULTS[result.status]}`" />
    <span v-if="!history.length">—</span>
  </span>
  <el-table v-else :data="history" empty-text="暂无检查记录">
    <el-table-column label="时间" min-width="145"><template #default="{ row }">{{ timeLabel(row.createdAt) }}</template></el-table-column>
    <el-table-column label="结果" min-width="92"><template #default="{ row }"><el-tag :type="resultType(row)">{{ RESULTS[row.status] }}</el-tag></template></el-table-column>
    <el-table-column label="实际值" min-width="110"><template #default="{ row }">{{ valueLabel(row) || '—' }}</template></el-table-column>
    <el-table-column label="触发" min-width="76"><template #default="{ row }">{{ TRIGGERS[row.trigger] || '—' }}</template></el-table-column>
  </el-table>
</template>

<script setup>
import { RESULTS, TRIGGERS, resultType, timeLabel, valueLabel } from './qualityDisplay'
defineProps({ history: { type: Array, default: () => [] }, dots: Boolean })
</script>

<style scoped>
.quality-dots { display: inline-flex; gap: 3px; align-items: center; color: var(--el-text-color-secondary); }
.quality-dots i { width: 7px; height: 7px; border-radius: 2px; background: var(--el-color-info); }
.quality-dots .success { background: var(--el-color-success); }
.quality-dots .danger { background: var(--el-color-danger); }
.quality-dots .warning { background: var(--el-color-warning); }
</style>
