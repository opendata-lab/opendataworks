import request from '@/utils/request'

export function getDataOverview(config = {}) {
  return request({
    url: '/v1/portal/overview/data',
    method: 'get',
    ...config
  })
}

export function getOpsOverview(params = {}, config = {}) {
  return request({
    url: '/v1/portal/overview/ops',
    method: 'get',
    params,
    ...config
  })
}

export function getPortalRuns(params = {}, config = {}) {
  return request({
    url: '/v1/portal/runs',
    method: 'get',
    params,
    ...config
  })
}

export function getPlatformStatus(config = {}) {
  return request({
    url: '/v1/portal/overview/platform',
    method: 'get',
    ...config
  })
}
