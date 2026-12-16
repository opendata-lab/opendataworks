<template>
  <el-table
    v-loading="loading"
    :data="instances"
    :row-key="getInstanceRowKey"
    :expand-row-keys="expandedRowKeys"
    stripe
    :empty-text="emptyText"
    style="width: 100%"
    @expand-change="handleExpandChange"
  >
    <el-table-column v-if="expandable" type="expand" width="44">
      <template #default="{ row }">
        <div class="task-instance-panel">
          <el-empty
            v-if="!row.expandable"
            description="该记录在提交 Dolphin 前失败，没有任务实例"
            :image-size="56"
          />
          <div v-else-if="tasks(row)?.loading" class="expand-loading">
            <el-icon class="is-loading"><Loading /></el-icon>
            正在读取 Dolphin 任务实例…
          </div>
          <el-alert
            v-else-if="tasks(row)?.error"
            type="error"
            :closable="false"
            show-icon
          >
            <template #title>
              <span>{{ tasks(row).error }}</span>
              <el-button link type="primary" @click="loadTaskInstances(row)">重试</el-button>
            </template>
          </el-alert>
          <el-button
            v-if="tasks(row)?.historyCount"
            class="history-toggle"
            link
            type="primary"
            :aria-expanded="tasks(row).showHistory"
            @click="tasks(row).showHistory = !tasks(row).showHistory"
          >{{ tasks(row).showHistory ? '收起历史' : '历史' }}（{{ tasks(row).historyCount }}）</el-button>
          <el-table
            v-if="tasks(row)?.records"
            :data="visibleTasks(row)"
            size="small"
            border
            empty-text="本次运行没有任务实例"
          >
            <el-table-column prop="platformTaskId" label="任务ID" width="90">
              <template #default="{ row: task }">{{ task.platformTaskId || '-' }}</template>
            </el-table-column>
            <el-table-column prop="taskName" label="任务名称" min-width="180">
              <template #default="{ row: task }">
                {{ task.taskName }}
                <el-tag v-if="task.flag === 'NO'" type="info" size="small">历史</el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="status" label="状态" width="110">
              <template #default="{ row: task }">
                <el-tag :type="getInstanceStatusType(task.status)" size="small">
                  {{ getInstanceStatusText(task.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="host" label="主机" min-width="150">
              <template #default="{ row: task }">{{ task.host || '-' }}</template>
            </el-table-column>
            <el-table-column prop="retryTimes" label="重试次数" width="90">
              <template #default="{ row: task }">{{ task.retryTimes ?? 0 }}</template>
            </el-table-column>
            <el-table-column prop="startTime" label="开始时间" width="170">
              <template #default="{ row: task }">{{ formatInstanceDateTime(task.startTime) }}</template>
            </el-table-column>
            <el-table-column prop="endTime" label="结束时间" width="170">
              <template #default="{ row: task }">{{ formatInstanceDateTime(task.endTime) }}</template>
            </el-table-column>
            <el-table-column prop="durationSeconds" label="时长" width="100">
              <template #default="{ row: task }">{{ formatDurationSeconds(task.durationSeconds) }}</template>
            </el-table-column>
            <el-table-column label="操作" width="110" fixed="right">
              <template #default="{ row: task }">
                <el-button
                  v-if="task.taskInstanceId != null"
                  link
                  type="primary"
                  @click="selectedLog = { workflowId: row.workflowId, instanceId: row.instanceId, task }"
                >日志</el-button>
                <el-button
                  v-if="canRerun(row) && task.flag !== 'NO' && task.dolphinTaskCode > 0"
                  link type="primary"
                  @click="pending = { row, task, action: 'TASK_ONLY', label: '运行' }"
                >运行</el-button>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </template>
    </el-table-column>

    <el-table-column
      v-if="showWorkflowName"
      prop="workflowName"
      label="工作流"
      min-width="180"
      show-overflow-tooltip
    />
    <el-table-column prop="instanceId" label="实例ID" width="130">
      <template #default="{ row }">
        <el-link
          v-if="row.instanceId && row.dolphinInstanceUrl"
          type="primary"
          @click="openDolphinInstance(row)"
        >
          #{{ row.instanceId }}
        </el-link>
        <span v-else>{{ row.instanceId || '-' }}</span>
      </template>
    </el-table-column>
    <el-table-column prop="scheduleTime" label="调度日期" min-width="170">
      <template #default="{ row }">{{ formatInstanceDateTime(row.scheduleTime) }}</template>
    </el-table-column>
    <el-table-column prop="status" label="状态" width="110">
      <template #default="{ row }">
        <el-tag :type="getInstanceStatusType(row.status)" size="small">
          {{ getInstanceStatusText(row.status) }}
        </el-tag>
      </template>
    </el-table-column>
    <el-table-column prop="triggerType" label="触发方式" width="100">
      <template #default="{ row }">
        <el-tag size="small" effect="plain">{{ getTriggerTypeText(row.triggerType) }}</el-tag>
      </template>
    </el-table-column>
    <el-table-column v-if="showSource" prop="source" label="来源" width="100">
      <template #default="{ row }">
        <el-tooltip
          :content="row.executionSource === 'cache' ? 'Dolphin 暂不可用，当前展示缓存数据' : ''"
          :disabled="row.executionSource !== 'cache'"
        >
          <el-tag :type="row.source === 'platform' ? 'primary' : 'info'" size="small">
            {{ getExecutionSourceText(row.source) }}
          </el-tag>
        </el-tooltip>
      </template>
    </el-table-column>
    <el-table-column prop="startTime" label="开始时间" min-width="170">
      <template #default="{ row }">{{ formatInstanceDateTime(row.startTime) }}</template>
    </el-table-column>
    <el-table-column prop="endTime" label="结束时间" min-width="170">
      <template #default="{ row }">{{ formatInstanceDateTime(row.endTime) }}</template>
    </el-table-column>
    <el-table-column prop="durationSeconds" label="时长" width="100">
      <template #default="{ row }">{{ formatDurationSeconds(row.durationSeconds) }}</template>
    </el-table-column>
    <el-table-column
      v-if="showErrorMessage"
      prop="errorMessage"
      label="错误信息"
      min-width="180"
      show-overflow-tooltip
    >
      <template #default="{ row }">{{ row.errorMessage || '-' }}</template>
    </el-table-column>
    <el-table-column v-if="canWrite && expandable" label="操作" width="176" fixed="right">
      <template #default="{ row }">
        <el-button
          v-if="row.expandable && row.status === 'running'"
          link type="danger"
          @click="pending = { row, action: 'STOP', label: '停止' }"
        >停止</el-button>
        <template v-if="canRerun(row)">
          <el-button
            link type="primary"
            @click="pending = { row, action: 'REPEAT_RUNNING', label: '重跑' }"
          >重跑</el-button>
          <el-button
            v-if="row.status === 'failed'"
            link type="primary"
            @click="pending = { row, action: 'START_FAILURE_TASK_PROCESS', label: '从失败处重跑' }"
          >从失败处重跑</el-button>
        </template>
      </template>
    </el-table-column>
  </el-table>
  <el-dialog
    v-if="pending"
    :model-value="true"
    :title="`确认${pending.label}`"
    width="min(440px, calc(100vw - 32px))"
    append-to-body
    :show-close="!submitting"
    :close-on-click-modal="false"
    :close-on-press-escape="!submitting"
    @close="pending = null"
  >
    <p>{{ pending.row.workflowName }} · 实例 #{{ pending.row.instanceId }}</p>
    <template v-if="pending.task">
      <p>节点：{{ pending.task.taskName }}</p>
      <el-radio-group v-model="pending.action" :disabled="submitting" aria-label="运行范围">
        <el-radio value="TASK_ONLY">只跑本节点</el-radio>
        <el-radio value="TASK_POST">加下游</el-radio>
      </el-radio-group>
    </template>
    <template #footer>
      <el-button :disabled="submitting" @click="pending = null">取消</el-button>
      <el-button :type="pending.action === 'STOP' ? 'danger' : 'primary'" :loading="submitting" @click="submit">
        确认{{ pending.label }}
      </el-button>
    </template>
  </el-dialog>
  <TaskInstanceLogDialog
    v-if="selectedLog"
    :workflow-id="selectedLog.workflowId"
    :instance-id="selectedLog.instanceId"
    :task="selectedLog.task"
    @closed="selectedLog = null"
  />
</template>

<script setup>
import { useDevelopment } from '@/views/spaces/development'
/**
 * 工作流实例表格，供「执行监控」与工作流详情「执行历史」共用。
 *
 * 组件只负责渲染一行实例，不持有任何列表查询逻辑：查哪些实例（全部工作流还是
 * 某一个）完全由调用方决定并通过 instances 传入。展开行时懒加载任务实例，
 * 点击日志后由弹窗按需加载日志。
 */
import { onBeforeUnmount, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { Loading } from '@element-plus/icons-vue'
import { notifyError } from '@/utils/errorNotification'
import TaskInstanceLogDialog from './TaskInstanceLogDialog.vue'
import {
  formatDurationSeconds,
  formatInstanceDateTime,
  getExecutionSourceText,
  getInstanceRowKey,
  getInstanceStatusText,
  getInstanceStatusType,
  getTriggerTypeText
} from './workflowInstanceDisplay'

const { execution: { executeWorkflowInstance, getWorkflowExecutionTasks }, canWrite, signal } = useDevelopment()
const props = defineProps({
  instances: {
    type: Array,
    default: () => []
  },
  loading: {
    type: Boolean,
    default: false
  },
  emptyText: {
    type: String,
    default: '暂无执行记录'
  },
  showWorkflowName: {
    type: Boolean,
    default: false
  },
  showSource: {
    type: Boolean,
    default: false
  },
  showErrorMessage: {
    type: Boolean,
    default: false
  },
  expandable: {
    type: Boolean,
    default: false
  }
})

const emit = defineEmits(['refresh'])
const pending = ref(null)
const submitting = ref(false)
const canRerun = row => canWrite && row.expandable && row.workflowOnline && ['success', 'failed', 'killed'].includes(row.status)

// Dolphin 异步处理命令。首次刷新仍为原记录或正在停止时，再查一次。
let refreshTimer
onBeforeUnmount(() => clearTimeout(refreshTimer))
const refreshAfterSubmit = row => {
  emit('refresh')
  clearTimeout(refreshTimer)
  refreshTimer = setTimeout(() => {
    const current = props.instances.find(item => getInstanceRowKey(item) === getInstanceRowKey(row))
    if (!current || props.loading) return
    if (current.dolphinState === 'READY_STOP' || (current.status === row.status && current.startTime === row.startTime)) {
      emit('refresh')
    }
  }, 2000)
}

const submit = async () => {
  if (submitting.value) return
  const { row, action, task, label } = pending.value
  submitting.value = true
  try {
    await executeWorkflowInstance(row.workflowId, row.instanceId, action, task?.dolphinTaskCode)
    if (signal?.aborted) return
    ElMessage.success(`${label}请求已提交`)
    pending.value = null
    refreshAfterSubmit(row)
  } catch (error) {
    notifyError(error)
  } finally {
    submitting.value = false
  }
}

const expandedRowKeys = ref([])
const selectedLog = ref(null)
const taskInstances = ref({})
const tasks = row => taskInstances.value[getInstanceRowKey(row)]
const visibleTasks = row => {
  const { records, showHistory } = tasks(row)
  return showHistory ? records : records.filter(task => task.flag !== 'NO')
}

watch(
  () => props.instances,
  () => {
    expandedRowKeys.value = []
    taskInstances.value = {}
  }
)

const handleExpandChange = (row, expandedRows) => {
  const key = getInstanceRowKey(row)
  const expanded = expandedRows.some((item) => getInstanceRowKey(item) === key)
  if (!expanded) {
    expandedRowKeys.value = expandedRowKeys.value.filter((item) => item !== key)
    return
  }
  if (!expandedRowKeys.value.includes(key)) {
    expandedRowKeys.value.push(key)
  }
  if (row.expandable && !tasks(row)) {
    loadTaskInstances(row)
  }
}

const loadTaskInstances = async (row) => {
  const state = reactive({ loading: true, showHistory: false })
  taskInstances.value[getInstanceRowKey(row)] = state
  try {
    state.records = await getWorkflowExecutionTasks(row.workflowId, row.instanceId)
    state.historyCount = state.records.filter(task => task.flag === 'NO').length
  } catch (error) {
    state.error = `任务实例加载失败：${error.message}`
  } finally {
    state.loading = false
  }
}

const openDolphinInstance = (row) => {
  window.open(row.dolphinInstanceUrl, '_blank')
}
</script>

<style scoped>
.task-instance-panel {
  padding: 12px 24px 18px 68px;
}

.history-toggle {
  margin-bottom: 8px;
}

.expand-loading {
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 90px;
  gap: 8px;
  color: #909399;
}
</style>
