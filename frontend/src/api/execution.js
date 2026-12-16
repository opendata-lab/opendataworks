import request from '../utils/request'

export function createExecutionApi(request) {
  /**
   * 查询统一工作流实例监控数据，列表与统计来自同一响应快照。
   */
  function getWorkflowExecutionInstances(params) {
    return request({
      url: '/v1/executions/workflow-instances',
      method: 'get',
      params
    })
  }

  /**
   * 懒加载一次工作流运行中的 Dolphin 任务实例。
   */
  function getWorkflowExecutionTasks(workflowId, instanceId) {
    return request({
      url: `/v1/executions/workflows/${workflowId}/instances/${instanceId}/tasks`,
      method: 'get'
    })
  }

  function executeWorkflowInstance(workflowId, instanceId, action, taskCode) {
    return request({
      url: `/v1/executions/workflows/${workflowId}/instances/${instanceId}/execute`,
      method: 'post',
      params: { action, taskCode }
    })
  }

  function getTaskInstanceLog(workflowId, instanceId, taskInstanceId, params) {
    return request({
      url: `/v1/executions/workflows/${workflowId}/task-instances/${taskInstanceId}/log`,
      method: 'get',
      params: { ...params, instanceId },
      errorNotification: 'caller'
    })
  }
  return { getWorkflowExecutionInstances, getWorkflowExecutionTasks, executeWorkflowInstance, getTaskInstanceLog }
}

export const { getWorkflowExecutionInstances, getWorkflowExecutionTasks, executeWorkflowInstance, getTaskInstanceLog } = createExecutionApi(request)
