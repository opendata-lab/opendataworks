import request from '../utils/request'

/**
 * 手动触发全量巡检
 */
export function runInspection(data) {
  return request({
    url: '/v1/inspections/run',
    method: 'post',
    data
  })
}

/**
 * 获取巡检记录列表
 */
export function getInspectionRecords(limit = 20) {
  return request({
    url: '/v1/inspections/records',
    method: 'get',
    params: { limit }
  })
}

/**
 * 获取巡检记录详情
 */
export function getInspectionDetail(recordId) {
  return request({
    url: `/v1/inspections/records/${recordId}`,
    method: 'get'
  })
}

/**
 * 获取巡检问题列表
 */
export function getInspectionIssues(params) {
  return request({
    url: '/v1/inspections/issues',
    method: 'get',
    params
  })
}

/**
 * 按 ID 获取获准查看的单条巡检问题
 */
export function getInspectionIssue(issueId, config = {}) {
  return request({
    url: `/v1/inspections/issues/${issueId}`,
    method: 'get',
    ...config
  })
}

/**
 * 获取巡检规则可选责任人
 */
export function getInspectionRuleOwnerOptions() {
  return request({
    url: '/v1/inspections/rules/owner-options',
    method: 'get'
  })
}

/**
 * 更新问题状态
 */
export function updateIssueStatus(issueId, data) {
  return request({
    url: `/v1/inspections/issues/${issueId}/status`,
    method: 'put',
    data
  })
}

/**
 * 一键修复问题
 */
export function fixInspectionIssue(issueId, data = {}) {
  return request({
    url: `/v1/inspections/issues/${issueId}/fix`,
    method: 'post',
    data
  })
}

/**
 * 查看问题修复方案
 */
export function getIssueFixPlan(issueId) {
  return request({
    url: `/v1/inspections/issues/${issueId}/fix-plan`,
    method: 'get'
  })
}

/**
 * 获取巡检概览统计
 */
export function getInspectionOverview() {
  return request({
    url: '/v1/inspections/overview',
    method: 'get'
  })
}

/**
 * 获取巡检规则列表
 */
export function getInspectionRules(params) {
  return request({
    url: '/v1/inspections/rules',
    method: 'get',
    params
  })
}

/**
 * 更新巡检规则启用状态
 */
export function updateRuleEnabled(ruleId, data) {
  return request({
    url: `/v1/inspections/rules/${ruleId}/enabled`,
    method: 'put',
    data
  })
}

/**
 * 更新巡检规则配置（rule_config / severity / 名称 / 描述）
 */
export function updateRule(ruleId, data) {
  return request({
    url: `/v1/inspections/rules/${ruleId}`,
    method: 'put',
    data
  })
}
