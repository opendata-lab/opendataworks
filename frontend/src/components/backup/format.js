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
