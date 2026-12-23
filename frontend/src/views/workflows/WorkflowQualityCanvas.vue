<template>
  <div v-if="nodes.length" class="quality-canvas" aria-label="工作流画布">
    <VueFlow
      :nodes="nodes"
      :edges="edges"
      :nodes-draggable="false"
      :nodes-connectable="false"
      :edges-updatable="false"
      fit-view-on-init
    >
      <template #node-workflow-task="{ data }">
        <div class="canvas-task">
          <Handle :position="Position.Left" type="target" />
          <div class="task-type">{{ data.type }}</div>
          <div class="task-name">{{ data.name }}</div>
          <el-button v-if="data.ruleCount" class="nodrag" link type="primary" @click.stop="selected = data">
            质量检查 {{ data.ruleCount }}
          </el-button>
          <Handle :position="Position.Right" type="source" />
        </div>
      </template>
    </VueFlow>
    <el-dialog :model-value="!!selected" :title="`质量检查 · ${selected?.name || ''}`"
      width="min(680px, 94vw)" @closed="selected = null" @update:model-value="selected = null">
      <el-table :data="selected?.rules || []" size="small">
        <el-table-column prop="tableName" label="表" min-width="160">
          <template #default="{ row }">
            <router-link :to="{ path: '/datastudio', query: { spaceId, tableId: row.tableId, inspector: 'quality' } }">
              {{ row.tableName }}
            </router-link>
          </template>
        </el-table-column>
        <el-table-column prop="label" label="规则" min-width="180" />
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="row.published ? 'success' : 'warning'" size="small">
              {{ row.published ? '已发布' : '待发布' }}
            </el-tag>
          </template>
        </el-table-column>
      </el-table>
    </el-dialog>
  </div>
</template>

<script setup>
import '@vue-flow/core/dist/style.css'
import '@vue-flow/core/dist/theme-default.css'
import { computed, shallowRef } from 'vue'
import { Handle, MarkerType, Position, VueFlow } from '@vue-flow/core'
import { workflowQualityGraph } from './workflowQualityGraph'

const props = defineProps({
  definition: { type: [String, Object], default: null },
  checks: { type: Array, default: () => [] },
  spaceId: { type: [Number, String], default: null }
})

const selected = shallowRef(null)
const graph = computed(() => workflowQualityGraph(props.definition, props.checks))
const nodes = computed(() => graph.value.nodes)
const edges = computed(() => graph.value.edges.map(edge => ({ ...edge, markerEnd: MarkerType.ArrowClosed })))
</script>

<style scoped>
.quality-canvas {
  height: 300px;
  margin-bottom: 24px;
  border: 1px solid var(--el-border-color-light);
  background: var(--el-fill-color-lighter);
}
.canvas-task {
  width: 212px;
  min-height: 64px;
  padding: 8px 12px;
  border: 1px solid var(--el-border-color);
  border-radius: 6px;
  background: var(--el-bg-color);
}
.task-type {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.task-name {
  overflow-wrap: anywhere;
  font-weight: 600;
}
</style>
