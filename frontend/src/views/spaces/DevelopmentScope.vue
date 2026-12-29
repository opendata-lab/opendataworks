<template><slot /></template>
<script setup>
import { onBeforeUnmount, provide } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import request from '@/utils/request'
import { createWorkflowApi } from '@/api/workflow'
import { createTaskApi } from '@/api/task'
import { createExecutionApi } from '@/api/execution'
import { canWriteSpace, isSpaceAdmin, useSpaceStore } from '@/stores/spaces'

// Layout keys the subtree by user, space, binding, role and page. Never look up
// the next space from an old dialog, confirmation or asynchronous callback.
const { space } = defineProps({ space: { type: Object, required: true } })
const spaceId = space.id
const spaces = useSpaceStore()
spaces.remember(spaceId)
const route = useRoute()
const router = useRouter()
function taskEntry(drawer) {
  const { taskId, createTask, ...query } = route.query
  if (taskId && /^\d+$/.test(taskId)) drawer.open(Number(taskId))
  else if (createTask && spaces.draft && canWriteSpace(space)) {
    drawer.open(null, spaces.draft)
    spaces.draft = null
  } else return
  router.replace({ path: route.path, query })
}
const controller = new AbortController()
const signal = controller.signal
onBeforeUnmount(() => controller.abort())

const send = config => request({ ...config, signal, params: { ...config.params, spaceId } })
const write = (method, url, data, config) => {
  const scoped = url.startsWith('/v1/workflows') || url.startsWith('/v1/tasks')
  return send({ ...config, method, url, data: scoped && data ? { ...data, spaceId } : data })
}
const client = {
  get: (url, config) => send({ ...config, url }),
  delete: (url, config) => send({ ...config, url, method: 'delete' }),
  post: (url, data, config) => write('post', url, data, config),
  put: (url, data, config) => write('put', url, data, config)
}
provide('development', {
  space, signal, taskEntry, canWrite: canWriteSpace(space), isSpaceAdmin: isSpaceAdmin(space),
  workflowApi: createWorkflowApi(client),
  taskApi: createTaskApi(client),
  execution: createExecutionApi(send)
})
</script>
