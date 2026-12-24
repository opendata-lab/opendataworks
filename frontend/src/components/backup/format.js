// 备份页面共用的大小和时间格式
export const GB = 1024 * 1024 * 1024

export const fmtGb = b => {
  const v = (Number(b) || 0) / GB
  return v === 0 ? '0' : (Number.isInteger(v) ? v : Math.round(v * 10) / 10).toLocaleString()
}

export const fmtSize = b => {
  const n = Number(b) || 0
  if (n <= 0) return '—'
  if (n >= GB) return `${fmtGb(n)} GB`
  if (n >= 1048576) return `${Math.round(n / 104857.6) / 10} MB`
  return `${Math.max(1, Math.round(n / 1024))} KB`
}

export const fmtTime = (ts, short = false) => {
  if (!ts) return '—'
  const s = String(ts).replace('T', ' ')
  return s.length >= 16 ? s.slice(short ? 5 : 0, 16) : s
}

export const WEEKDAY_LABELS = ['每周一', '每周二', '每周三', '每周四', '每周五', '每周六', '每周日']

const span = seconds => {
  const s = Math.max(0, Math.round(seconds))
  if (s < 60) return `${s} 秒`
  if (s < 3600) return `${Math.floor(s / 60)} 分${s % 60 ? ` ${s % 60} 秒` : ''}`
  const m = Math.floor((s % 3600) / 60)
  return `${Math.floor(s / 3600)} 小时${m ? ` ${m} 分` : ''}`
}
const parse = ts => (ts ? new Date(String(ts).replace(' ', 'T')).getTime() : NaN)

/** 运行耗时：结束 − 开始；还在跑的显示已进行多久；没有开始时间（跳过、未提交）显示 —。 */
export const fmtDuration = (row, now = Date.now()) => {
  const start = parse(row?.startedAt)
  if (Number.isNaN(start)) return '—'
  const end = parse(row?.finishedAt)
  if (!Number.isNaN(end)) return span((end - start) / 1000)
  return row?.status === 'RUNNING' || row?.status === 'PENDING' ? `已进行 ${span((now - start) / 1000)}` : '—'
}
