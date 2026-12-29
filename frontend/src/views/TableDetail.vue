<template>
  <article v-if="detail" class="table-detail">
    <header>
      <div class="title-row">
        <h2>{{ qualifiedName }}</h2>
        <FavoriteButton v-if="tableRef" :object-ref="tableRef" v-model="favorite" :disabled="!favoriteReady" />
      </div>
      <el-button v-if="spaces.canWriteTables" link type="primary" @click="openStudio">在 Data Studio 中编辑</el-button>
      <p>{{ detail.tableComment || '暂无表描述' }}</p>
    </header>

    <el-tabs v-model="activeTab" class="detail-tabs">
      <el-tab-pane label="概览" name="overview">
    <el-descriptions :column="3" direction="vertical" border>
      <el-descriptions-item label="负责人">{{ detail.owner || '—' }}</el-descriptions-item>
      <el-descriptions-item label="业务域">{{ detail.businessDomain || '—' }}</el-descriptions-item>
      <el-descriptions-item label="数据域">{{ detail.dataDomain || '—' }}</el-descriptions-item>
      <el-descriptions-item label="分层">{{ detail.layer || '—' }}</el-descriptions-item>
      <el-descriptions-item label="最近数据更新">
        {{ detail.maxLoadedAt?.replace('T', ' ') || '暂无记录' }}
      </el-descriptions-item>
      <el-descriptions-item label="近 30 天访问次数">
        {{ detail.accessCount30d ?? '暂无统计' }}
        <span v-if="detail.accessCount30d != null && detail.partialAccessStats">（仅已同步数据）</span>
      </el-descriptions-item>
      <el-descriptions-item label="数据备份" :span="3">
        <span data-testid="table-backup-status">{{ backupText }}</span>
      </el-descriptions-item>
    </el-descriptions>
      </el-tab-pane>

      <el-tab-pane :label="`字段（${detail.fields.length}）`" name="fields">
      <el-table :data="detail.fields" border empty-text="暂无可见字段">
        <el-table-column prop="fieldName" label="字段名" min-width="150" />
        <el-table-column prop="fieldType" label="类型" min-width="120" />
        <el-table-column prop="fieldComment" label="字段注释" min-width="240" />
      </el-table>
      </el-tab-pane>

      <el-tab-pane label="字段剖析" name="profile" lazy>
        <TableProfile :table-id="route.params.id" />
      </el-tab-pane>

      <el-tab-pane label="血缘" name="lineage">
    <section>
      <div class="section-heading">
        <h3>表血缘</h3>
        <router-link :to="{ path: '/lineage', query: { tableId: route.params.id, ...(route.query.spaceId ? { spaceId: route.query.spaceId } : {}) } }">查看完整血缘图 →</router-link>
      </div>
      <div v-for="(label, key) in directions" :key="key" class="neighbors">
        <span>{{ label }}</span>
        <span v-if="!detail.lineage[key].length">暂无可见表</span>
        <router-link v-for="table in detail.lineage[key]" :key="table.id"
                     :to="route.query.spaceId ? { path: `/tables/${table.id}`, query: { spaceId: route.query.spaceId } } : `/tables/${table.id}`" :title="table.tableComment">
          {{ table.tableName }}
        </router-link>
      </div>
    </section>

    <section v-if="tasks">
      <h3>关联任务</h3>
      <div v-for="(label, key) in taskTypes" :key="key" class="neighbors">
        <span>{{ label }}</span>
        <TaskLink v-for="task in tasks[key]" :key="task.id" :task="task" />
        <span v-if="!tasks[key]?.length">暂无可见任务</span>
      </div>
      <span v-if="tasks.otherSpaceTasks">其他空间的任务</span>
    </section>
      </el-tab-pane>

      <el-tab-pane label="数据质量" name="quality">
        <div class="quality-summary">
          <template v-if="quality">
            {{ quality.ruleCount }} 条规则 · {{ quality.latest ? '最近结果 ' + RESULTS[quality.latest.status] : '暂无检查结果' }}
            <el-button link type="primary" @click="openStudio('quality')">在 Data Studio 中查看</el-button>
          </template>
          <span v-else>暂无质量规则</span>
        </div>
      </el-tab-pane>
    </el-tabs>
  </article>
  <el-empty v-else-if="error" :description="error">
    <p v-if="error === '无权查看'" class="access-hint">
      <router-link to="/my-access">查看我的权限</router-link> / 联系管理员
    </p>
  </el-empty>
  <el-skeleton v-else animated :rows="6" />
</template>

<script setup>
import { computed, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useSpaceStore } from '@/stores/spaces'
import TaskLink from './spaces/TaskLink.vue'
import TableProfile from './TableProfile.vue'
import FavoriteButton from '@/components/FavoriteButton.vue'
import { useRouter, useRoute } from 'vue-router'
import { qualityApi } from '@/api/quality'
import { RESULTS } from './quality/qualityDisplay'
import { tableApi } from '@/api/table'
import { spaceBackupApi } from '@/api/dataBackup'
import { personalObjectsApi, onFavoriteChanged } from '@/api/personalObjects'
import { normalizePositiveId, refKey } from '@/utils/objectLocation'

const route = useRoute()
const router = useRouter()
const spaces = useSpaceStore()
const tasks = ref()
const activeTab = ref('overview')
const taskTypes = { writeTasks: '写入任务', readTasks: '读取任务' }
const quality = ref(null)
const backup = ref(null)
// 只显示状态，没有操作；恢复在空间的备份记录页
const backupText = computed(() => {
  const b = backup.value
  if (!b) return '—'
  if (b.state === 'BACKED_UP') {
    return `最近备份：${String(b.lastBackupAt || '').replace('T', ' ').slice(5, 16)}（${b.lastRunType === 'FULL' ? '全量' : '增量'}）`
  }
  if (b.state === 'PENDING_FIRST') return '已纳入备份，尚待首次备份'
  return '未备份（不在备份范围，可联系平台管理员）'
})
async function openStudio(inspector) {
  const tableId = route.params.id
  const { clusterId, dbName } = await tableApi.getById(tableId)
  if (route.params.id === tableId) {
    router.push({
      path: '/datastudio',
      query: { clusterId, database: dbName, tableId, ...(inspector === 'quality' ? { inspector } : {}), ...(route.query.spaceId ? { spaceId: route.query.spaceId } : {}) }
    })
  }
}
const detail = ref(null)
const error = ref('')
const favorite = ref(false)
const favoriteReady = ref(false)
const directions = { upstreamTables: '直接上游', downstreamTables: '直接下游' }
const qualifiedName = computed(() => {
  const { dbName, tableName } = detail.value
  return dbName && !tableName.startsWith(`${dbName}.`) ? `${dbName}.${tableName}` : tableName
})
const tableRef = computed(() => {
  const id = normalizePositiveId(route.params.id)
  const spaceId = normalizePositiveId(route.query.spaceId || spaces.currentSpaceId)
  return id && spaceId ? { type: 'TABLE', id, spaceId } : null
})

let unsubFav = null
onMounted(() => {
  unsubFav = onFavoriteChanged(({ ref: changedRef, favorite: next }) => {
    if (tableRef.value && refKey(changedRef) === refKey(tableRef.value)) {
      favorite.value = Boolean(next)
    }
  })
})
onBeforeUnmount(() => unsubFav?.())

watch(() => [route.params.id, route.query.spaceId], async ([id], _, onCleanup) => {
  let active = true
  onCleanup(() => { active = false })
  tasks.value = null
  quality.value = null
  backup.value = null
  detail.value = null
  error.value = ''
  favorite.value = false
  favoriteReady.value = false
  if (!id) return
  try {
    const data = await tableApi.getDetail(id)
    if (!active) return
    detail.value = data
    qualityApi.tableSummary(id).then(summary => { if (active) quality.value = summary }).catch(() => {})
    spaceBackupApi.tableStatus(id).then(status => { if (active) backup.value = status }).catch(() => {})
    const refObj = tableRef.value
    if (refObj) {
      personalObjectsApi.recordVisit(refObj).catch(() => {})
      personalObjectsApi.getState(refObj).then((state) => {
        if (!active) return
        if (state) favorite.value = Boolean(state.favorite)
        favoriteReady.value = true
      }).catch(() => { if (active) favoriteReady.value = true })
    }
    tableApi.getTasks(id).then((related) => { if (active) tasks.value = related }).catch(() => {})
  } catch (err) {
    if (active) error.value = err.response?.data?.code === 403 || err.response?.status === 403 ? '无权查看' : '表详情加载失败'
  }
}, { immediate: true })
</script>

<style scoped>
.table-detail {
  padding: 20px;
  background: var(--odw-bg-card);
  color: var(--odw-text-primary);
  overflow-wrap: anywhere;
}
.title-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
h2, h3, p { margin: 0; }
h2 { font-size: 20px; }
h3 { font-size: 16px; margin-bottom: 12px; }
p { margin: 6px 0 16px; white-space: pre-wrap; color: var(--odw-text-secondary); }
section + section { margin-top: 24px; }
.detail-tabs { margin-top: 12px; }
.quality-summary { color: var(--odw-text-secondary); }
.section-heading, .neighbors { display: flex; flex-wrap: wrap; gap: 6px 16px; align-items: baseline; }
.section-heading { justify-content: space-between; }
.neighbors { line-height: 1.9; color: var(--odw-text-secondary); }
a { color: var(--el-color-primary); text-decoration: none; }
a:hover { text-decoration: underline; }
</style>
