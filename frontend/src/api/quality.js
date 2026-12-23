import request from '@/utils/request'

const rules = tableId => `/v1/tables/${tableId}/quality-rules`
const rule = (tableId, ruleId) => `${rules(tableId)}/${ruleId}`

export const qualityApi = {
  tableRules: tableId => request.get(rules(tableId)),
  producers: tableId => request.get(`${rules(tableId)}/producers`),
  save: (tableId, ruleId, form) => ruleId
    ? request.put(rule(tableId, ruleId), form)
    : request.post(rules(tableId), form),
  remove: (tableId, ruleId) => request.delete(rule(tableId, ruleId)),
  check: (tableId, ruleId, payload) => request.post(
    `${ruleId ? rule(tableId, ruleId) : rules(tableId)}/check`, payload
  ),
  tableSummary: tableId => request.get(`/v1/tables/${tableId}/quality-summary`, { errorNotification: 'silent' }),
  summary: () => request.get('/v1/quality/summary'),
  rules: params => request.get('/v1/quality/rules', { params }),
  results: params => request.get('/v1/quality/results', { params })
}
