// 全局共用的时长格式化：按大小自适应单位，最多显示两级（x 天 y 小时 / x 小时 y 分 / x 分 y 秒 / x 秒）。

const invalid = value => value === null || value === undefined || value === '' || !Number.isFinite(Number(value)) || Number(value) < 0

/** 秒数 → 「20 秒」「12 分 30 秒」「2 小时 13 分」「1 天 2 小时」；无效值返回 '-' */
export function formatDuration(seconds) {
  if (invalid(seconds)) return '-'
  const total = Math.round(Number(seconds))
  const d = Math.floor(total / 86400)
  const h = Math.floor((total % 86400) / 3600)
  const m = Math.floor((total % 3600) / 60)
  const s = total % 60
  if (d) return h ? `${d} 天 ${h} 小时` : `${d} 天`
  if (h) return m ? `${h} 小时 ${m} 分` : `${h} 小时`
  if (m) return s ? `${m} 分 ${s} 秒` : `${m} 分`
  return `${s} 秒`
}

/** 毫秒 → 不到 1 秒显示「350 毫秒」，不到 1 分钟保留一位小数「1.2 秒」，更长同 formatDuration */
export function formatDurationMs(ms) {
  if (invalid(ms)) return '-'
  const value = Number(ms)
  if (value < 1000) return `${Math.round(value)} 毫秒`
  if (value < 60_000) return `${Number((value / 1000).toFixed(1))} 秒`
  return formatDuration(value / 1000)
}
