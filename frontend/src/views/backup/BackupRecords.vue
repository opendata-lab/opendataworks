<template>
  <div class="backup-records">
    <el-empty v-if="!isAdmin" description="备份记录只对当前空间的管理员开放" data-testid="backup-forbidden" />
    <template v-else>
      <div class="summary-line" data-testid="backup-summary">
        <template v-if="summary?.configured">
          <span>备份空间已用 <strong class="tnum">{{ summary.usagePct }}%（{{ fmtGb(summary.usedBytes) }} / {{ fmtGb(summary.capBytes) }} GB）</strong></span>
          <el-tag v-if="summary.overWarning" type="warning" size="small" effect="plain">超过 80%</el-tag>
          <span class="divider" />
          <span>全量周期 <strong>{{ weekday }} {{ summary.fullTime }}</strong></span>
          <span class="divider" />
          <span>保留期 <strong>{{ summary.retentionWeeks }} 周</strong><span class="text-muted">（保留期内任意一次备份都可恢复）</span></span>
          <span class="divider" />
          <span class="text-muted">备份范围由平台管理员设置</span>
        </template>
        <span v-else-if="summary" class="text-muted">平台尚未配置数据备份，请联系平台管理员</span>
      </div>
      <BackupRunsTable
        v-if="spaceId"
        ref="runsTable"
        :key="spaceId"
        :load="params => spaceBackupApi.listRuns(spaceId, params)"
        :detail="id => spaceBackupApi.getRunDetail(spaceId, id)"
        :initial-status="String(route.query.status || '')"
        :restore-from="row => { restoreFrom = { clusterId: row.clusterId, dbName: row.dbName, runId: row.id, backupAt: row.startedAt || row.finishedAt }; restoreOpen = true }"
      >
        <template #actions>
          <el-button type="primary" size="small" data-testid="open-restore" @click="restoreFrom = null; restoreOpen = true">恢复表</el-button>
        </template>
      </BackupRunsTable>
      <RestoreTableDialog v-if="spaceId" v-model="restoreOpen" :space-id="spaceId" :from="restoreFrom" @submitted="runsTable?.reload(1)" />
    </template>
  </div>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRoute } from 'vue-router'
import { spaceBackupApi } from '@/api/dataBackup'
import { useSpaceStore } from '@/stores/spaces'
import BackupRunsTable from '@/components/backup/BackupRunsTable.vue'
import RestoreTableDialog from './RestoreTableDialog.vue'
import { WEEKDAY_LABELS, fmtGb } from '@/components/backup/format'

const route = useRoute()
const spaces = useSpaceStore()
const spaceId = computed(() => String(route.query.spaceId || ''))
// 只看当前空间的角色：库的可见性按当前空间算
const isAdmin = computed(() => spaces.find(spaceId.value)?.role === 'ADMIN')
const summary = ref(null)
const restoreOpen = ref(false)
// 从某条备份记录点「恢复」时带上库和这次备份，弹窗只列这个库的表，固定恢复到这次备份
const restoreFrom = ref(null)
const runsTable = ref(null)
const weekday = computed(() => WEEKDAY_LABELS[(summary.value?.fullWeekday || 7) - 1])

watch([spaceId, isAdmin], async ([id, admin]) => {
  summary.value = null
  if (!id || !admin) return
  const res = await spaceBackupApi.summary(id)
  if (id === spaceId.value) summary.value = res
}, { immediate: true })
</script>

<style scoped>
.backup-records { display: flex; flex-direction: column; gap: 16px; }
.summary-line { display: flex; flex-wrap: wrap; align-items: center; gap: 10px; padding: 12px 14px; border: 1px solid var(--el-border-color-lighter); border-radius: 6px; font-size: 13px; }
.divider { width: 1px; height: 14px; background: var(--el-border-color); }
.tnum { font-variant-numeric: tabular-nums; }
.text-muted { color: var(--el-text-color-secondary); }
</style>
