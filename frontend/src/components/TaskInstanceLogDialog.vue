<template>
  <el-dialog
    :model-value="true"
    :title="title"
    width="min(960px, calc(100vw - 32px))"
    top="8vh"
    append-to-body
    :close-on-click-modal="false"
    @closed="emit('closed')"
  >
    <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
    <pre v-if="content" ref="logEl" class="task-log" tabindex="0" aria-label="任务日志" :aria-busy="loading">{{ content }}</pre>
    <el-skeleton v-else-if="loading" :rows="4" animated />
    <p v-else-if="!error" role="status">暂无日志</p>
    <template #footer>
      <el-button :disabled="loading" @click="loadNext">刷新</el-button>
      <el-button v-if="hasMore" type="primary" :disabled="loading" @click="loadNext">
        加载更多
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { useDevelopment } from '@/views/spaces/development'
import { createSpaceExecutionApi } from '@/api/execution'
import { isDemoMode } from '@/demo/runtime'
import { computed, nextTick, onMounted, ref } from 'vue'
import { getInstanceStatusText } from './workflowInstanceDisplay'

const { execution: devExecution } = useDevelopment()
const props = defineProps({
  instanceId: { type: [Number, String], required: true },
  workflowId: { type: [Number, String], required: true },
  spaceId: { type: [Number, String], default: null },
  task: { type: Object, required: true }
})
const emit = defineEmits(['closed'])
const title = computed(() => `任务日志 · ${props.task.taskName}（${getInstanceStatusText(props.task.status)}）`)

const content = ref('')
const nextSkipLineNum = ref(0)
const hasMore = ref(false)
const loading = ref(false)
const error = ref('')
const logEl = ref(null)

const resolveLogApi = () => {
  if (!isDemoMode && props.spaceId != null && props.spaceId !== '' && typeof createSpaceExecutionApi === 'function') {
    return createSpaceExecutionApi(props.spaceId)
  }
  return devExecution
}

const loadNext = async () => {
  if (loading.value) return
  loading.value = true
  error.value = ''
  const skipLineNum = nextSkipLineNum.value
  try {
    const chunk = await resolveLogApi().getTaskInstanceLog(
      props.workflowId,
      props.instanceId,
      props.task.taskInstanceId,
      { skipLineNum }
    )
    content.value = skipLineNum === 0 ? chunk.content : content.value + chunk.content
    nextSkipLineNum.value = chunk.nextSkipLineNum
    hasMore.value = chunk.hasMore
    // 失败任务的报错通常在日志末尾，首次打开时直接滚到底部。
    if (skipLineNum === 0 && props.task.status === 'failed') {
      await nextTick()
      if (logEl.value) logEl.value.scrollTop = logEl.value.scrollHeight
    }
  } catch (err) {
    error.value = err.message || '日志加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(loadNext)
</script>

<style scoped>
.task-log {
  max-height: 58vh;
  overflow: auto;
  margin: 12px 0 0;
  padding: 12px 16px;
  border-radius: var(--el-border-radius-base);
  background: var(--el-fill-color-light);
  color: var(--el-text-color-primary);
  font: 0.8125rem/1.55 ui-monospace, SFMono-Regular, Consolas, monospace;
}
</style>
