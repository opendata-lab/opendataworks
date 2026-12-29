<template>
  <el-drawer :model-value="modelValue" size="min(860px, 100%)" data-testid="cluster-health-drawer" @update:model-value="v => emit('update:modelValue', v)">
    <template #header>
      <div class="head">
        <div class="title">集群健康 · {{ source?.clusterName }}</div>
        <div class="sub">查询于 {{ checkedAt }}（打开时现查，不存历史）</div>
      </div>
    </template>
    <div class="toolbar">
      <el-button size="small" data-testid="health-thresholds-btn" @click="openThresholds">阈值设置</el-button>
      <el-button size="small" :loading="loading" data-testid="health-refresh-btn" @click="load">刷新</el-button>
    </div>
    <div v-loading="loading">
      <el-alert v-if="error" type="error" :title="error" :closable="false" show-icon />
      <template v-else-if="health">
        <div class="cards">
          <div class="card"><div class="v">{{ aliveCount }} / {{ nodes.length }}</div><div class="k">BE 在线</div></div>
          <div class="card"><div class="v">{{ maxDisk == null ? '—' : `${Math.round(maxDisk)}%` }}</div><div class="k">最高单盘使用率</div></div>
          <div class="card"><div class="v">{{ health.tabletIssues.items.length }}</div><div class="k">副本 / Tablet 异常</div></div>
          <div class="card"><div class="v">{{ health.slowQueries.items.length }}</div><div class="k">近 24h 慢查询 &gt; {{ t.slowQuerySeconds }}s</div></div>
        </div>

        <h4>节点</h4>
        <el-alert v-if="health.nodes.error" type="warning" :title="health.nodes.error" :closable="false" />
        <el-table v-else :data="nodes" size="small" border data-testid="health-nodes">
          <el-table-column prop="host" label="BE" min-width="120" />
          <el-table-column label="状态" width="80">
            <template #default="{ row }"><el-tag size="small" :type="row.alive ? 'success' : 'danger'">{{ row.alive ? 'Alive' : '离线' }}</el-tag></template>
          </el-table-column>
          <el-table-column label="最高单盘使用率" min-width="200">
            <template #default="{ row }">
              <div v-if="row.maxDiskUsedPct != null" class="disk">
                <div class="track"><div class="fill" :class="diskClass(row.maxDiskUsedPct)" :style="{ width: Math.min(100, row.maxDiskUsedPct) + '%' }" /><div class="mark" /></div>
                <span class="tnum">{{ Math.round(row.maxDiskUsedPct) }}%</span>
              </div>
              <span v-else>—</span>
            </template>
          </el-table-column>
          <el-table-column label="可用 / 总容量" width="140"><template #default="{ row }"><span class="tnum">{{ size(row.availBytes) }} / {{ size(row.totalBytes) }}</span></template></el-table-column>
          <el-table-column label="Tablet 数" width="100"><template #default="{ row }"><span class="tnum">{{ row.tabletNum?.toLocaleString() ?? '—' }}</span></template></el-table-column>
          <el-table-column label="内存" width="80"><template #default>不可用</template></el-table-column>
        </el-table>
        <p class="hint">竖线是 Doris 默认高水位 85%。SHOW BACKENDS 在 2.x 不返回内存，显示「不可用」（#691）。</p>

        <h4>近 24 小时慢查询 前 20</h4>
        <el-alert v-if="health.slowQueries.error" type="warning" :title="health.slowQueries.error" :closable="false" />
        <el-table v-else :data="health.slowQueries.items" size="small" border empty-text="没有超过阈值的慢查询" data-testid="health-slow">
          <el-table-column label="开始" width="110"><template #default="{ row }">{{ time(row.startedAt) }}</template></el-table-column>
          <el-table-column prop="user" label="用户" width="110" />
          <el-table-column prop="database" label="库" width="100" />
          <el-table-column label="耗时" width="100"><template #default="{ row }"><span class="tnum">{{ formatDurationMs(row.durationMs) }}</span></template></el-table-column>
          <el-table-column label="扫描行数" width="100"><template #default="{ row }"><span class="tnum">{{ row.scanRows?.toLocaleString() ?? '—' }}</span></template></el-table-column>
          <el-table-column prop="statement" label="SQL" min-width="240" show-overflow-tooltip />
        </el-table>

        <h4>副本 / Tablet 异常</h4>
        <el-alert v-if="health.tabletIssues.error" type="warning" :title="health.tabletIssues.error" :closable="false" class="gap" />
        <el-table :data="health.tabletIssues.items" size="small" border empty-text="没有副本或 Tablet 异常" data-testid="health-tablets">
          <el-table-column prop="target" label="表" min-width="180" />
          <el-table-column prop="problem" label="问题" min-width="240" />
          <el-table-column prop="suggestion" label="建议" min-width="160" />
        </el-table>

        <h4>未分区大表</h4>
        <el-alert v-if="health.unpartitioned.error" type="warning" :title="health.unpartitioned.error" :closable="false" />
        <el-table v-else :data="health.unpartitioned.items" size="small" border :empty-text="`没有超过 ${t.largeUnpartitionedTableGb} GB 的未分区表`" data-testid="health-unpartitioned">
          <el-table-column prop="table" label="表" min-width="220" />
          <el-table-column label="大小" width="120"><template #default="{ row }"><span class="tnum">{{ size(row.storageBytes) }}</span></template></el-table-column>
          <el-table-column label="行数" width="120"><template #default="{ row }"><span class="tnum">{{ row.rowCount?.toLocaleString() ?? '—' }}</span></template></el-table-column>
        </el-table>
        <p class="hint">当前阈值：单 tablet &gt; {{ t.maxTabletGb }} GB 算过大；分区 &lt; {{ t.smallPartitionGb }} GB 却有多个分桶算过多；未分区且 &gt; {{ t.largeUnpartitionedTableGb }} GB 算大表；慢查询 &gt; {{ t.slowQuerySeconds }} 秒。默认取 Doris 官方分桶建议。</p>
      </template>
    </div>

    <el-dialog v-model="thresholdDialog" title="阈值设置" width="420px" append-to-body data-testid="health-thresholds-dialog">
      <el-form label-position="top">
        <el-form-item label="单 tablet 过大（GB）"><el-input-number v-model="form.maxTabletGb" :min="1" data-testid="threshold-maxTabletGb" /></el-form-item>
        <el-form-item label="小分区（GB，小于它却有多个分桶算过多）"><el-input-number v-model="form.smallPartitionGb" :min="1" /></el-form-item>
        <el-form-item label="未分区大表（GB）"><el-input-number v-model="form.largeUnpartitionedTableGb" :min="1" /></el-form-item>
        <el-form-item label="慢查询（秒）"><el-input-number v-model="form.slowQuerySeconds" :min="1" data-testid="threshold-slowQuerySeconds" /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="thresholdDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="!thresholdsReady" data-testid="threshold-save" @click="saveThresholds">保存并刷新</el-button>
      </template>
    </el-dialog>
  </el-drawer>
</template>

<script setup>
import { formatDurationMs } from '@/utils/duration'
import { computed, reactive, ref, watch } from 'vue'
import { computeSourceApi } from '@/api/doris'

const props = defineProps({ modelValue: Boolean, source: { type: Object, default: null } })
const emit = defineEmits(['update:modelValue'])

const loading = ref(false)
const error = ref('')
const health = ref(null)
const thresholdDialog = ref(false)
const saving = ref(false)
const form = reactive({ maxTabletGb: 10, smallPartitionGb: 1, largeUnpartitionedTableGb: 200, slowQuerySeconds: 60 })
let seq = 0

const nodes = computed(() => health.value?.nodes?.items || [])
const aliveCount = computed(() => nodes.value.filter(n => n.alive).length)
const maxDisk = computed(() => nodes.value.reduce((m, n) => (n.maxDiskUsedPct != null && (m == null || n.maxDiskUsedPct > m) ? n.maxDiskUsedPct : m), null))
const t = computed(() => health.value?.thresholds || form)
const checkedAt = computed(() => (health.value?.checkedAt ? String(health.value.checkedAt).replace('T', ' ').slice(5, 19) : '—'))

const size = b => {
  const n = Number(b) || 0
  if (n >= 1024 ** 4) return `${(n / 1024 ** 4).toFixed(2)} TB`
  if (n >= 1024 ** 3) return `${(n / 1024 ** 3).toFixed(1)} GB`
  if (n >= 1024 ** 2) return `${(n / 1024 ** 2).toFixed(1)} MB`
  return n > 0 ? `${Math.max(1, Math.round(n / 1024))} KB` : '0'
}
const time = v => (v ? String(v).replace('T', ' ').slice(5, 16) : '—')
const diskClass = pct => (pct >= 85 ? 'danger' : pct >= 70 ? 'warn' : 'ok')

async function load() {
  if (!props.source?.id) return
  const mine = ++seq
  loading.value = true
  error.value = ''
  try {
    const res = await computeSourceApi.health(props.source.id)
    if (mine === seq) health.value = res
  } catch (e) {
    if (mine === seq) error.value = e?.message || '集群健康读取失败'
  } finally {
    if (mine === seq) loading.value = false
  }
}

// 先从服务端读已保存的阈值再允许保存，健康数据还没回来时也不会用默认值覆盖
const thresholdsReady = ref(false)
async function openThresholds() {
  thresholdsReady.value = false
  thresholdDialog.value = true
  Object.assign(form, await computeSourceApi.healthThresholds())
  thresholdsReady.value = true
}

async function saveThresholds() {
  saving.value = true
  try {
    await computeSourceApi.saveHealthThresholds({ ...form })
    thresholdDialog.value = false
    await load()
  } finally {
    saving.value = false
  }
}

watch(() => [props.modelValue, props.source?.id], ([open]) => {
  if (open) { health.value = null; void load() }
}, { immediate: true })
</script>

<style scoped>
.head .title { font-size: 16px; font-weight: 600; }
.head .sub { font-size: 12px; color: var(--el-text-color-secondary); margin-top: 4px; }
.toolbar { display: flex; justify-content: flex-end; gap: 8px; margin-bottom: 12px; }
.cards { display: grid; grid-template-columns: repeat(4, 1fr); gap: 12px; margin-bottom: 16px; }
.card { border: 1px solid var(--el-border-color-lighter); border-radius: 6px; padding: 12px; }
.card .v { font-size: 20px; font-weight: 600; font-variant-numeric: tabular-nums; }
.card .k { font-size: 12px; color: var(--el-text-color-secondary); margin-top: 4px; }
h4 { margin: 18px 0 8px; font-size: 14px; }
.hint { font-size: 12px; color: var(--el-text-color-secondary); margin: 6px 0 0; }
.gap { margin-bottom: 8px; }
.disk { display: flex; align-items: center; gap: 8px; }
.track { position: relative; flex: 1; height: 6px; background: var(--el-fill-color); border-radius: 3px; }
.fill { height: 100%; border-radius: 3px; }
.fill.ok { background: var(--el-color-success); }
.fill.warn { background: var(--el-color-warning); }
.fill.danger { background: var(--el-color-danger); }
.mark { position: absolute; left: 85%; top: -3px; width: 1px; height: 12px; background: var(--el-text-color-regular); }
.tnum { font-variant-numeric: tabular-nums; }
</style>
