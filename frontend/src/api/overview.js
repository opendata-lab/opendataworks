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

// 数据总览「清理候选」：孤立表与已废弃仍有下游的表（只含自己空间看得到的表）
export function getCleanupCandidates(config = {}) {
  return request({
    url: '/v1/portal/overview/cleanup',
    method: 'get',
    ...config
  })
}
