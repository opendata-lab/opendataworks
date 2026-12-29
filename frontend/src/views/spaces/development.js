import { inject } from 'vue'
import { workflowApi } from '@/api/workflow'
import { taskApi } from '@/api/task'
import * as execution from '@/api/execution'

// The offline demo uses the existing in-memory adapters without a space.
export const useDevelopment = () => inject('development', {
  workflowApi, taskApi, execution, space: {}, canWrite: true, isSpaceAdmin: true
})

export const resolveIsSpaceAdmin = (dev) => (
  typeof dev?.isSpaceAdmin === 'boolean'
    ? dev.isSpaceAdmin
    : (!dev?.space?.role || dev.space.role === 'ADMIN')
)
