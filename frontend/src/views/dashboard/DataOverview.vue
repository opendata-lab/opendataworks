<template>
  <div class="page-flow" v-loading="loading">
    <el-alert v-if="loadError" type="error" :title="loadError" :closable="false" show-icon>
      <el-button link type="primary" size="small" @click="loadData">重试</el-button>
    </el-alert>

    <template v-else-if="data">
      <div class="control-row">
        <span class="freshness-note" data-testid="asset-freshness">
          资产统计：{{ data.assetAsOfNote || '截至本次查询' }}（{{ formatDateTime(data.asOf) }}）
        </span>
      </div>

      <div class="kpi-grid-3">
        <div class="stat-card" data-testid="kpi-sources">
          <div class="stat-icon icon-blue"><el-icon><Coin /></el-icon></div>
          <div>
            <div class="stat-val">{{ data.sourceCount ?? 0 }}</div>
            <div class="stat-lbl"><span>数据源数</span><span class="freshness-note">截至本次查询</span></div>
          </div>
        </div>
        <div class="stat-card" data-testid="kpi-tables">
          <div class="stat-icon icon-sky"><el-icon><Grid /></el-icon></div>
          <div>
            <div class="stat-val">{{ data.totalTables ?? 0 }}</div>
            <div class="stat-lbl"><span>可见数据表</span><span class="freshness-note">截至本次查询</span></div>
          </div>
        </div>
        <div class="stat-card" data-testid="kpi-domains">
          <div class="stat-icon icon-amber"><el-icon><Folder /></el-icon></div>
          <div>
            <div class="stat-val">{{ data.totalDomains ?? 0 }}</div>
            <div class="stat-lbl"><span>数据域</span><span class="freshness-note">截至本次查询</span></div>
          </div>
        </div>
      </div>

      <div class="two-col">
        <section>
          <div class="sec-head">
            <div class="sec-title">按数仓分层 <span class="freshness-note">截至本次查询</span></div>
          </div>
          <div class="surface-box surface-box--pad">
            <div v-for="item in layerDistribution" :key="item.name" class="bar-row">
              <span class="bar-label">{{ item.name }}</span>
              <div class="bar-track">
                <div class="bar-fill" :style="{ width: barPct(item.count, maxLayerCount) }" />
              </div>
              <span class="bar-val">{{ item.count }} 张</span>
            </div>
          </div>
        </section>

        <section>
          <div class="sec-head">
            <div class="sec-title">按业务域 <span class="freshness-note">截至本次查询</span></div>
          </div>
          <div class="surface-box surface-box--pad">
            <template v-if="bizDistribution.length">
              <div v-for="(item, idx) in bizDistribution" :key="item.name" class="bar-row">
                <span class="bar-label" :title="item.name">{{ item.name }}</span>
                <div class="bar-track">
                  <div class="bar-fill" :style="{ width: barPct(item.count, maxBizCount), background: bizColor(idx) }" />
                </div>
                <span class="bar-val">{{ item.count }} 张</span>
              </div>
            </template>
            <div v-else class="empty-inline">暂无可见数据表</div>
          </div>
        </section>
      </div>

      <div class="two-col">
        <section data-testid="storage-section">
          <div class="sec-head">
            <div class="sec-title">
              存储占用
              <span class="freshness-note">
                共 {{ formatBytes(data.storage?.totalBytes) }} · {{ formatNumber(data.storage?.totalRows) }} 行 · 截至本次查询
              </span>
            </div>
          </div>
          <div class="surface-box">
            <el-table :data="data.storage?.topTables || []" size="small" empty-text="暂无存储占用数据">
              <el-table-column label="表名" min-width="170" show-overflow-tooltip>
                <template #default="{ row }">
                  <router-link v-if="row.spaceId" class="table-link" :to="tableLink(row)">
                    {{ formatTableName(row) }}
                  </router-link>
                  <span v-else>{{ formatTableName(row) }}</span>
                </template>
              </el-table-column>
              <el-table-column prop="layer" label="分层" width="76">
                <template #default="{ row }">{{ row.layer || '-' }}</template>
              </el-table-column>
              <el-table-column label="存储大小" width="104">
                <template #default="{ row }">{{ formatBytes(row.storageSize) }}</template>
              </el-table-column>
              <el-table-column label="行数" width="96">
                <template #default="{ row }">{{ formatNumber(row.rowCount) }}</template>
              </el-table-column>
            </el-table>
          </div>
        </section>

        <section data-testid="storage-trend-section">
          <div class="sec-head">
            <div class="sec-title">
              近 {{ data.storageTrend?.windowDays || 30 }} 天存储趋势
              <span class="freshness-note">按天末次快照求和 · 无历史不画点</span>
            </div>
          </div>
          <div class="surface-box surface-box--pad trend-box">
            <svg v-if="trendPoints.length" viewBox="0 0 420 156" class="trend-svg" aria-label="近30天存储趋势">
              <line x1="46" y1="18" x2="404" y2="18" stroke="#f1f5f9" />
              <line x1="46" y1="68" x2="404" y2="68" stroke="#f1f5f9" />
              <line x1="46" y1="118" x2="404" y2="118" stroke="#e2e8f0" />
              <text x="4" y="22" font-size="10" fill="#94a3b8">{{ formatBytes(trendMax) }}</text>
              <text x="4" y="72" font-size="10" fill="#94a3b8">{{ formatBytes(Math.round(trendMax / 2)) }}</text>
              <text x="20" y="122" font-size="10" fill="#94a3b8">0</text>
              <polyline v-if="trendPoints.length > 1" fill="none" stroke="#409eff" stroke-width="2.2" :points="trendPolyline" />
              <circle
                v-for="pt in trendSvgCoords"
                :key="pt.date"
                :cx="pt.x"
                :cy="pt.y"
                r="3"
                fill="#409eff"
              >
                <title>{{ pt.date }}: {{ formatBytes(pt.totalBytes) }}</title>
              </circle>
              <text x="46" y="138" font-size="10" fill="#94a3b8">{{ trendPoints[0].date.slice(5) }}</text>
              <text
                v-if="trendPoints.length > 1"
                x="366"
                y="138"
                font-size="10"
                fill="#94a3b8"
              >{{ trendPoints[trendPoints.length - 1].date.slice(5) }}</text>
            </svg>
            <div v-else class="empty-inline">近 30 天暂无表统计历史记录</div>
          </div>
        </section>
      </div>

      <section data-testid="completeness-section">
        <div class="sec-head">
          <div class="sec-title">元数据完整度 <span class="freshness-note">截至本次查询</span></div>
          <div class="completeness-pills">
            <span class="comp-pill">有表说明 <b>{{ data.completeness?.withCommentRate ?? 0 }}%</b></span>
            <span class="comp-pill">有负责人 <b>{{ data.completeness?.withOwnerRate ?? 0 }}%</b></span>
            <span class="comp-pill">有分层 <b>{{ data.completeness?.withLayerRate ?? 0 }}%</b></span>
          </div>
        </div>
        <div class="surface-box">
          <el-table :data="data.completeness?.leastCompleteTables || []" size="small" empty-text="所有可见表元数据均完整">
            <el-table-column label="待补全表（缺项最多 Top10）" min-width="220" show-overflow-tooltip>
              <template #default="{ row }">
                <router-link v-if="row.spaceId" class="table-link" :to="tableLink(row)">
                  {{ formatTableName(row) }}
                </router-link>
                <span v-else>{{ formatTableName(row) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="缺失项" min-width="200">
              <template #default="{ row }">
                <el-tag
                  v-for="field in row.missingFields || []"
                  :key="field"
                  type="warning"
                  size="small"
                  effect="plain"
                  class="missing-tag"
                >{{ field }}</el-tag>
              </template>
            </el-table-column>
          </el-table>
        </div>
      </section>

      <CleanupCandidates />

      <section>
        <div class="sec-head">
          <div class="sec-title">
            表访问总览
            <el-tag v-if="accessSyncMeta.label" :type="accessSyncMeta.type" size="small" effect="plain">
              {{ accessSyncMeta.label }}
            </el-tag>
            <span v-if="data.tableAccessLastSyncedAt" class="freshness-note">
              同步于 {{ formatDateTime(data.tableAccessLastSyncedAt) }}
            </span>
          </div>
        </div>
        <el-alert
          v-if="data.tableAccessNote"
          :title="data.tableAccessNote"
          :type="accessSyncMeta.alertType"
          show-icon
          :closable="false"
          class="access-alert"
        />
        <div class="two-col">
          <div data-testid="hot-tables-ranking">
            <div class="sec-head">
              <div class="sec-title">
                热点表 <span class="freshness-note">近 {{ data.hotWindowDays || 30 }} 天</span>
              </div>
            </div>
            <div class="surface-box">
              <el-table :data="hotTables" size="small" empty-text="近 30 天暂无访问记录">
                <el-table-column label="表名" min-width="170" show-overflow-tooltip>
                  <template #default="{ row }">
                    <router-link v-if="row.spaceId" class="table-link" :to="tableLink(row)">
                      {{ formatTableName(row) }}
                    </router-link>
                    <span v-else>{{ formatTableName(row) }}</span>
                  </template>
                </el-table-column>
                <el-table-column prop="accessCount" label="访问次数" width="96" />
                <el-table-column label="最近访问" min-width="145">
                  <template #default="{ row }">{{ formatDateTime(row.lastAccessTime) }}</template>
                </el-table-column>
              </el-table>
            </div>
          </div>

          <div data-testid="cold-tables-ranking">
            <div class="sec-head">
              <div class="sec-title">
                长期未用表 <span class="freshness-note">超 {{ data.coldWindowDays || 90 }} 天未访问</span>
              </div>
            </div>
            <div class="surface-box">
              <el-table :data="visibleColdTables" size="small" :empty-text="coldEmptyText">
                <el-table-column label="表名" min-width="170" show-overflow-tooltip>
                  <template #default="{ row }">
                    <router-link v-if="row.spaceId" class="table-link" :to="tableLink(row)">
                      {{ formatTableName(row) }}
                    </router-link>
                    <span v-else>{{ formatTableName(row) }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="最近访问" min-width="145">
                  <template #default="{ row }">{{ formatDateTime(row.lastAccessTime) }}</template>
                </el-table-column>
                <el-table-column label="距今天数" width="90">
                  <template #default="{ row }">
                    <el-tag v-if="row.daysSinceLastAccess != null" type="warning" size="small">
                      {{ row.daysSinceLastAccess }} 天
                    </el-tag>
                    <span v-else>-</span>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </div>
        </div>
      </section>
    </template>
  </div>
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { Coin, Folder, Grid } from '@element-plus/icons-vue'
import { getDataOverview } from '@/api/overview'
import CleanupCandidates from './CleanupCandidates.vue'

const loading = ref(false)
const loadError = ref('')
const data = ref(null)
let controller = null

const loadData = async () => {
  controller?.abort()
  controller = new AbortController()
  loading.value = true
  loadError.value = ''
  try {
    data.value = await getDataOverview({ signal: controller.signal })
  } catch (error) {
    if (controller.signal.aborted) return
    loadError.value = error?.message || '数据总览加载失败'
  } finally {
    loading.value = false
  }
}

onMounted(loadData)
onBeforeUnmount(() => controller?.abort())

const layerDistribution = computed(() => data.value?.layerDistribution || [])
const maxLayerCount = computed(() => Math.max(...layerDistribution.value.map((x) => x.count || 0), 1))
const bizDistribution = computed(() => data.value?.businessDomainDistribution || [])
const maxBizCount = computed(() => Math.max(...bizDistribution.value.map((x) => x.count || 0), 1))
const hotTables = computed(() => data.value?.hotTables || [])
const visibleColdTables = computed(() => {
  const status = data.value?.tableAccessSyncStatus
  if (status === 'READY' && data.value?.tableAccessCoverageComplete === true) {
    return data.value?.longUnusedTables || []
  }
  return []
})
const coldEmptyText = computed(() => {
  if (data.value?.tableAccessSyncStatus === 'READY' && data.value?.tableAccessCoverageComplete !== true) {
    return '审计覆盖天数不足，暂不作冷表判断'
  }
  return `暂无超过 ${data.value?.coldWindowDays || 90} 天未访问的表`
})

const accessSyncMeta = computed(() => {
  const map = {
    READY: { label: '已就绪', type: 'success', alertType: 'success' },
    BACKFILLING: { label: '历史回填中', type: 'warning', alertType: 'warning' },
    DEGRADED: { label: '同步异常', type: 'danger', alertType: 'error' },
    DISABLED: { label: '同步已关闭', type: 'info', alertType: 'warning' },
    UNAVAILABLE: { label: '统计不可用', type: 'danger', alertType: 'error' }
  }
  return map[data.value?.tableAccessSyncStatus] || { label: '', type: 'info', alertType: 'warning' }
})

const trendPoints = computed(() => data.value?.storageTrend?.points || [])
const trendMax = computed(() => Math.max(...trendPoints.value.map((p) => Number(p.totalBytes || 0)), 1))
const trendSvgCoords = computed(() => {
  const pts = trendPoints.value
  if (!pts.length) return []
  const max = trendMax.value
  return pts.map((p, idx) => {
    const x = pts.length === 1 ? 225 : 46 + (idx * 358) / (pts.length - 1)
    const y = 118 - (Number(p.totalBytes || 0) / max) * 100
    return { ...p, x: Math.round(x * 10) / 10, y: Math.round(y * 10) / 10 }
  })
})
const trendPolyline = computed(() => trendSvgCoords.value.map((p) => `${p.x},${p.y}`).join(' '))

const barPct = (count, max) => `${Math.round(((count || 0) / Math.max(max, 1)) * 100)}%`
const bizColor = (idx) => ['#409eff', '#52c41a', '#722ed1', '#fa8c16', '#94a3b8'][idx % 5]
const tableLink = (row) => ({ path: `/tables/${row.tableId}`, query: { spaceId: String(row.spaceId) } })
const formatTableName = (row) => (row?.dbName && row?.tableName ? `${row.dbName}.${row.tableName}` : row?.tableName || '-')
const formatDateTime = (v) => (v ? String(v).replace('T', ' ').split('.')[0] : '-')
const formatNumber = (n) => (n == null ? '0' : Number(n).toLocaleString('zh-CN'))
const formatBytes = (bytes) => {
  const val = Number(bytes || 0)
  if (!Number.isFinite(val) || val <= 0) return '0 B'
  const units = ['B', 'KB', 'MB', 'GB', 'TB', 'PB']
  let idx = 0
  let num = val
  while (num >= 1024 && idx < units.length - 1) {
    num /= 1024
    idx++
  }
  return `${num >= 100 || idx === 0 ? Math.round(num) : num.toFixed(1)} ${units[idx]}`
}
</script>

<style scoped>
.page-flow { display: flex; flex-direction: column; gap: 18px; }
.control-row { display: flex; align-items: center; justify-content: flex-end; gap: 10px; }
.freshness-note { font-size: 12px; color: #94a3b8; font-weight: 400; }
.kpi-grid-3 { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px; }
.two-col { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; }
.stat-card { display: flex; align-items: center; gap: 14px; padding: 15px 16px; background: #fff; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; }
.stat-icon { width: 44px; height: 44px; border-radius: 50%; display: flex; align-items: center; justify-content: center; font-size: 20px; flex: none; }
.icon-blue { background: #f0f9ff; color: #0284c7; }
.icon-sky { background: #e8f4fd; color: #1890ff; }
.icon-amber { background: #fff7e6; color: #fa8c16; }
.stat-val { font-size: 24px; font-weight: 700; color: #303133; line-height: 1.1; }
.stat-lbl { font-size: 12.5px; color: #606266; margin-top: 4px; display: flex; align-items: center; gap: 6px; }
.sec-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; margin-bottom: 8px; flex-wrap: wrap; }
.sec-title { font-size: 13.5px; font-weight: 600; color: var(--odw-text-primary, #1a202c); display: inline-flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.surface-box { background: #fff; border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; overflow: hidden; }
.surface-box--pad { padding: 14px 16px; }
.bar-row { display: flex; align-items: center; gap: 10px; margin-bottom: 9px; font-size: 12.5px; }
.bar-row:last-child { margin-bottom: 0; }
.bar-label { width: 68px; flex: none; color: #606266; text-align: right; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.bar-track { flex: 1; height: 10px; background: #edf2f7; border-radius: 5px; overflow: hidden; }
.bar-fill { height: 100%; border-radius: 5px; background: #409eff; }
.bar-val { width: 48px; flex: none; font-weight: 600; color: #1a202c; font-size: 12px; }
.trend-box { min-height: 180px; display: flex; align-items: center; justify-content: center; }
.trend-svg { width: 100%; height: 156px; }
.completeness-pills { display: flex; align-items: center; gap: 12px; flex-wrap: wrap; font-size: 12.5px; color: #606266; }
.comp-pill b { color: #1a202c; }
.missing-tag { margin-right: 4px; }
.access-alert { margin-bottom: 12px; }
.table-link { color: var(--el-color-primary); text-decoration: none; font-weight: 500; }
.table-link:hover { text-decoration: underline; }
.empty-inline { color: #94a3b8; font-size: 13px; text-align: center; padding: 24px 0; }
@media (max-width: 900px) {
  .kpi-grid-3, .two-col { grid-template-columns: 1fr; }
}
</style>
