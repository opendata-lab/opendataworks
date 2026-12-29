import { ElMessageBox } from 'element-plus'

export const TYPES = {
  ROW_COUNT: '行数下限', ROW_COUNT_CHANGE: '行数波动', NULL_RATE: '空值率', UNIQUE: '唯一性',
  VALUE_RANGE: '取值范围', FRESHNESS: '数据新鲜度', CUSTOM_SQL: '自定义 SQL'
}
/** 模板规则：生成 SQL 检查，只支持 Doris / MySQL 表 */
export const TEMPLATE_TYPES = ['ROW_COUNT_CHANGE', 'NULL_RATE', 'UNIQUE', 'VALUE_RANGE']
export const RESULTS = { PASS: '通过', FAIL: '未通过', ERROR: '执行失败' }
export const TRIGGERS = { AFTER_RUN: '产出后', MANUAL: '手动', NODE: '调度', SCHEDULE: '定时', INSPECTION: '巡检（已下线）', DEADLINE: '定时' }
export const BIZ_DATE_PARTITION = '业务日期分区（dt = ${biz_date}）'
export const PERIODS = { minute: '分钟', hour: '小时', day: '天' }
export const MODES = { column: '时间字段', partition: '最新分区', custom_sql: '自定义时间查询', metadata: '表元数据' }

export const strengthLabel = strength => strength === 'STRONG' ? '强' : '弱'
export const timeLabel = value => value?.replace('T', ' ').slice(0, 16) || '—'
export const resultType = result => result?.status === 'PASS' ? 'success'
  : result?.status === 'FAIL' ? (result.strength === 'STRONG' ? 'danger' : 'warning') : 'info'

/** 按大小自适应：x 秒 / x 分 y 秒 / x 小时 y 分 / x 天 y 小时 */
export function durationLabel(seconds) {
  const total = Math.max(0, Math.round(Number(seconds)))
  if (!Number.isFinite(total)) return '—'
  const d = Math.floor(total / 86400), h = Math.floor((total % 86400) / 3600), m = Math.floor((total % 3600) / 60)
  if (d) return h ? `${d} 天 ${h} 小时` : `${d} 天`
  if (h) return m ? `${h} 小时 ${m} 分` : `${h} 小时`
  const sec = total % 60
  if (m) return sec ? `${m} 分 ${sec} 秒` : `${m} 分`
  return `${sec} 秒`
}

export function valueLabel(result) {
  if (result?.actualValue == null) return ''
  if (result.ruleType === 'FRESHNESS' && result.strength === 'WEAK') return `数据年龄 ${durationLabel(result.actualValue)}`
  if (result.ruleType === 'ROW_COUNT') return `${result.actualValue} 行`
  if (result.ruleType === 'ROW_COUNT_CHANGE') return `波动 ${result.actualValue}%`
  if (result.ruleType === 'NULL_RATE') return `空值率 ${result.actualValue}%`
  if (result.ruleType === 'UNIQUE') return `${result.actualValue} 行重复`
  if (result.ruleType === 'VALUE_RANGE') return `${result.actualValue} 行超出范围`
  return result.actualValue
}

/** 弱规则的检查时机：产出后 / 每天 HH:mm */
export function timingLabel(rule) {
  if (rule.strength !== 'WEAK') return ''
  return [rule.checkAfterRun !== false ? '产出后检查' : '', rule.checkDailyAt ? `每天 ${rule.checkDailyAt} 检查` : ''].filter(Boolean).join('、')
}

export function ruleDetails(rule) {
  const timing = timingLabel(rule)
  const details = ruleParamsDetails(rule)
  return timing ? `${details} · ${timing}` : details
}

function ruleParamsDetails(rule) {
  const p = rule.params
  if (!p) return '规则详情需要该表全部字段的查看权限'
  if (rule.ruleType === 'ROW_COUNT') {
    return `${p.scope === 'TABLE' ? '整表' : BIZ_DATE_PARTITION} · 行数 ≥ ${p.minRows}`
  }
  if (rule.ruleType === 'CUSTOM_SQL') return `期望值 ${p.op} ${p.expected}`
  const scope = p.scope === 'BIZ_DATE_PARTITION' ? BIZ_DATE_PARTITION : '整表'
  if (rule.ruleType === 'ROW_COUNT_CHANGE') return `与 ${p.compareDays} 天前的分区比 · 波动 ≤ ${p.maxChangePercent}%`
  if (rule.ruleType === 'NULL_RATE') return `${scope} · ${p.column} 空值率 ≤ ${p.maxNullPercent}%`
  if (rule.ruleType === 'UNIQUE') return `${scope} · ${(p.columns || []).join(' + ')} 不重复`
  if (rule.ruleType === 'VALUE_RANGE') {
    const range = p.mode === 'ENUM' ? `取值属于 ${(p.values || []).join('、')}`
      : [p.min != null ? `≥ ${p.min}` : '', p.max != null ? `≤ ${p.max}` : ''].filter(Boolean).join(' 且 ')
    return `${scope} · ${p.column} ${range}${p.maxViolations ? ` · 允许 ${p.maxViolations} 行超出` : ''}`
  }
  return [MODES[p.mode], p.loadedAtField, rule.strength === 'STRONG' ? '≥ 业务日期 ${biz_date}' :
    [p.warnAfterCount, p.errorAfterCount].some(value => value != null)
      ? `时效阈值 ${p.errorAfterCount ?? p.warnAfterCount} ${PERIODS[p.errorAfterPeriod ?? p.warnAfterPeriod]}` : ''].filter(Boolean).join(' · ')
}

export async function askBizDate(rules) {
  const needsDate = rules.some(({ ruleType, strength, params }) =>
    (ruleType === 'ROW_COUNT' && params?.scope === 'BIZ_DATE_PARTITION') ||
    ruleType === 'ROW_COUNT_CHANGE' ||
    (TEMPLATE_TYPES.includes(ruleType) && params?.scope === 'BIZ_DATE_PARTITION') ||
    (ruleType === 'FRESHNESS' && strength === 'STRONG') ||
    (ruleType === 'CUSTOM_SQL' && params?.sql?.includes('${biz_date}'))
  )
  if (!needsDate) return undefined
  const { value } = await ElMessageBox.prompt('请输入业务日期 biz_date', '业务日期', {
    inputPlaceholder: 'YYYY-MM-DD 或 YYYYMMDD',
    inputPattern: /^(\d{4}-\d{2}-\d{2}|\d{8})$/,
    inputErrorMessage: '请输入 YYYY-MM-DD 或 YYYYMMDD',
    confirmButtonText: '检查',
    cancelButtonText: '取消'
  })
  return value
}
