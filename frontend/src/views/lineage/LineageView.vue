<template>
  <div class="lineage-view">
    <el-form :model="filters" inline label-width="80px" class="lineage-filter-bar">
        <el-form-item label="数据源">
          <el-select
            v-model="filters.clusterId"
            placeholder="全部"
            no-data-text="请空间管理员添加数据源"
            clearable
            filterable
            style="width: 180px"
            @change="handleClusterChange"
          >
            <el-option v-for="item in clusterOptions" :key="item.id" :label="item.clusterName" :value="item.id" />
          </el-select>
        </el-form-item>
        <el-form-item label="Schema">
          <el-select
            v-model="filters.dbName"
            placeholder="全部"
            clearable
            filterable
            style="width: 180px"
            @change="handleSchemaChange"
          >
            <el-option v-for="item in schemaOptions" :key="item" :label="item" :value="item" />
          </el-select>
        </el-form-item>
        <el-form-item label="中心表">
          <el-select
            v-model="filters.tableId"
            placeholder="输入关键词搜索表"
            clearable
            filterable
            remote
            reserve-keyword
            :loading="tableSearchLoading"
            :remote-method="handleTableSearch"
            style="width: 260px"
          >
            <el-option
              v-for="item in tableOptions"
              :key="item.id"
              :label="formatTableOptionLabel(item)"
              :value="item.id"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="关联层级">
          <el-select v-model="filters.depth" :disabled="!filters.tableId" style="width: 150px">
            <el-option v-for="item in depthOptions" :key="item.value" :label="item.label" :value="item.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="孤立表">
          <el-switch
            v-model="filters.showIsolated"
            inline-prompt
            active-text="显示"
            inactive-text="隐藏"
          />
        </el-form-item>
        <el-form-item label="数仓层">
          <el-select v-model="filters.layer" placeholder="全部" clearable style="width: 140px">
            <el-option v-for="layer in layerOptions" :key="layer.value" :label="layer.label" :value="layer.value" />
          </el-select>
        </el-form-item>
        <el-form-item label="业务域">
          <el-select v-model="filters.businessDomain" placeholder="全部" clearable style="width: 160px" @change="handleBusinessChange">
            <el-option v-for="item in businessDomains" :key="item.domainCode" :label="item.domainName" :value="item.domainCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="数据域">
          <el-select v-model="filters.dataDomain" placeholder="全部" clearable style="width: 160px">
            <el-option v-for="item in dataDomains" :key="item.domainCode" :label="item.domainName" :value="item.domainCode" />
          </el-select>
        </el-form-item>
        <el-form-item label="关键词">
          <el-input v-model="filters.keyword" placeholder="表名/描述" clearable style="width: 220px" @keyup.enter="handleSearch" />
        </el-form-item>
        <el-form-item>
          <el-button type="primary" @click="handleSearch">
            <el-icon><Search /></el-icon>
            查询
          </el-button>
          <el-button @click="handleReset">重置</el-button>
        </el-form-item>
      </el-form>

    <div class="chart-surface">
      <div class="graph-toolbar">
        <el-radio-group v-model="currentLayout" size="small" @change="handleLayoutChange">
          <el-radio-button value="dagre">层级图 (Dagre)</el-radio-button>
          <el-radio-button value="force" disabled>网状图 (Force)</el-radio-button>
          <el-radio-button value="indented">树状图 (Vertical)</el-radio-button>
        </el-radio-group>
      </div>
      <div class="chart-container" v-loading="loading">
        <LineageFlow
          v-if="graphData && graphData.nodes && graphData.nodes.length"
          ref="lineageFlowRef"
          :graph="graphData"
          :layout="currentLayout"
          :focus="focusTable"
          :show-isolated="filters.showIsolated"
          @nodeClick="handleNodeClick"
          @cycleDetected="handleCycleDetected"
        />
      </div>
      <div class="empty" v-if="!loading && (!graphData || graphData.nodes.length === 0)">
        <el-empty :description="!isDemoMode && clustersLoaded && !clusterOptions.length ? '请空间管理员添加数据源' : '暂无血缘数据，请调整筛选条件'" />
      </div>
    </div>

    <el-dialog v-model="dialogVisible" title="表详情" width="500px">
      <el-descriptions :column="1" border>
        <el-descriptions-item label="表名">{{ currentNode?.name }}</el-descriptions-item>
        <el-descriptions-item label="数据源">{{ getClusterName(currentNode?.clusterId) }}</el-descriptions-item>
        <el-descriptions-item label="Schema">{{ currentNode?.dbName || '-' }}</el-descriptions-item>
        <el-descriptions-item label="层级">{{ currentNode?.layer }}</el-descriptions-item>
        <el-descriptions-item label="业务域">{{ currentNode?.businessDomain || '-' }}</el-descriptions-item>
        <el-descriptions-item label="数据域">{{ currentNode?.dataDomain || '-' }}</el-descriptions-item>
        <el-descriptions-item label="上游节点数">{{ currentNode?.inDegree || 0 }}</el-descriptions-item>
        <el-descriptions-item label="下游节点数">{{ currentNode?.outDegree || 0 }}</el-descriptions-item>
      </el-descriptions>

      <div class="task-section" v-loading="tasksLoading">
        <p v-if="relatedTasks.otherSpaceTasks">其他空间的任务</p>
        <div class="task-entry">
          <div class="task-entry-header">
            <span>写入任务 ({{ relatedTasks.writeTasks.length }})</span>
            <el-button
              v-if="spaces.canDevelop || isDemoMode"
              type="primary"
              size="small"
              plain
              :disabled="isDemoMode || !currentNode?.tableId"
              @click="goCreateRelatedTask('write')"
            >
              <el-icon><Plus /></el-icon>
              新增写入任务
            </el-button>
          </div>
          <div v-if="relatedTasks.writeTasks.length" class="task-entry-list">
            <div v-for="task in relatedTasks.writeTasks" :key="task.id" class="task-entry-item">
              <div class="task-entry-title">
                <TaskLink :task="task" />
                <el-tag v-if="task.status && (isDemoMode || spaces.find(task.spaceId))" size="small" :type="taskStatusTag(task.status)">
                  {{ task.status }}
                </el-tag>
              </div>
              <div v-if="isDemoMode || spaces.find(task.spaceId)" class="task-entry-meta">
                <span>引擎: {{ task.engine || '-' }}</span>
                <span v-if="task.taskCode">编码: {{ task.taskCode }}</span>
              </div>
            </div>
          </div>
          <el-empty v-else description="暂无写入任务" :image-size="50" />
        </div>

        <div class="task-entry">
          <div class="task-entry-header">
            <span>读取任务 ({{ relatedTasks.readTasks.length }})</span>
            <el-button
              v-if="spaces.canDevelop || isDemoMode"
              type="primary"
              size="small"
              plain
              :disabled="isDemoMode || !currentNode?.tableId"
              @click="goCreateRelatedTask('read')"
            >
              <el-icon><Plus /></el-icon>
              新增读取任务
            </el-button>
          </div>
          <div v-if="relatedTasks.readTasks.length" class="task-entry-list">
            <div v-for="task in relatedTasks.readTasks" :key="task.id" class="task-entry-item">
              <div class="task-entry-title">
                <TaskLink :task="task" />
                <el-tag v-if="task.status && (isDemoMode || spaces.find(task.spaceId))" size="small" :type="taskStatusTag(task.status)">
                  {{ task.status }}
                </el-tag>
              </div>
              <div v-if="isDemoMode || spaces.find(task.spaceId)" class="task-entry-meta">
                <span>引擎: {{ task.engine || '-' }}</span>
                <span v-if="task.taskCode">编码: {{ task.taskCode }}</span>
              </div>
            </div>
          </div>
          <el-empty v-else description="暂无读取任务" :image-size="50" />
        </div>
      </div>
      <template #footer>
        <span class="dialog-footer">
          <el-button @click="dialogVisible = false">关闭</el-button>
          <el-button @click="goToDataStudio">在数据开发中打开</el-button>
          <el-button v-if="!isDemoMode && currentNode?.tableId" type="primary"
                     @click="router.push(route.query.spaceId ? { path: `/tables/${currentNode.tableId}`, query: { spaceId: route.query.spaceId } } : `/tables/${currentNode.tableId}`)">
            查看表详情
          </el-button>
        </span>
      </template>
    </el-dialog>


  </div>
</template>

<script setup>
import { ref, reactive, onMounted, onBeforeUnmount, nextTick, watch, defineAsyncComponent } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { Search, Plus } from '@element-plus/icons-vue'
import { lineageApi } from '@/api/lineage'
import { businessDomainApi, dataDomainApi } from '@/api/domain'
import { tableApi } from '@/api/table'
import { dorisClusterApi } from '@/api/doris'
import { isDemoMode, showDemoReadonlyMessage } from '@/demo/runtime'
import { ElMessage, ElNotification } from 'element-plus'
import TaskLink from '../spaces/TaskLink.vue'
import { useSpaceStore } from '@/stores/spaces'

const LineageFlow = defineAsyncComponent({
  loader: () => import('./LineageFlow.vue'),
  suspensible: false
})

const loading = ref(false)
const graphData = ref(null)
const businessDomains = ref([])
const dataDomains = ref([])
const clusterOptions = ref([])
const clustersLoaded = ref(false)
const schemaOptions = ref([])
const tableOptions = ref([])
const tableSearchLoading = ref(false)
const tableOptionCache = reactive({})
const route = useRoute()
const router = useRouter()
const currentLayout = ref('dagre')
const dialogVisible = ref(false)
const currentNode = ref(null)
const relatedTasks = ref({ writeTasks: [], readTasks: [] })
const tasksLoading = ref(false)
const spaces = useSpaceStore()
const lineageFlowRef = ref(null)
let tableSearchTimer = null
let spaceSessionSeq = 0

const filters = reactive({
  clusterId: '',
  dbName: '',
  tableId: null,
  depth: 1,
  showIsolated: false,
  layer: '',
  businessDomain: '',
  dataDomain: '',
  keyword: ''
})

const layerOptions = [
  { label: 'ODS', value: 'ODS' },
  { label: 'DWD', value: 'DWD' },
  { label: 'DIM', value: 'DIM' },
  { label: 'DWS', value: 'DWS' },
  { label: 'ADS', value: 'ADS' }
]

const depthOptions = [
  { label: '1 层（直接上下游）', value: 1 },
  { label: '2 层（含间接血缘）', value: 2 },
  { label: '3 层', value: 3 },
  { label: '不限层级', value: -1 }
]

const resolveRouteFocus = () => {
  if (route.query.tableId) return String(route.query.tableId)
  if (route.query.focus) return String(route.query.focus)
  return ''
}

const focusTable = ref(resolveRouteFocus())

const toValidTableId = (value) => {
  const parsed = Number(value)
  return Number.isFinite(parsed) && parsed > 0 ? parsed : null
}

const formatTableOptionLabel = (option) => {
  if (!option) return ''
  const pieces = [option.tableName || '-']
  const meta = []
  if (option.dbName) meta.push(option.dbName)
  if (option.layer) meta.push(option.layer)
  if (meta.length) {
    pieces.push(`(${meta.join(' / ')})`)
  }
  return pieces.join(' ')
}

const rememberTableOptions = (items = []) => {
  items.forEach((item) => {
    if (!item?.id) return
    tableOptionCache[item.id] = item
  })
}

const loadClusters = async () => {
  const seq = spaceSessionSeq
  try {
    const list = await dorisClusterApi.list()
    if (seq !== spaceSessionSeq) return
    clusterOptions.value = Array.isArray(list) ? list : []
    clustersLoaded.value = true
  } catch (error) {
    if (seq !== spaceSessionSeq) return
    console.error('加载数据源失败:', error)
    clusterOptions.value = []
    clustersLoaded.value = true
  }
}

const loadSchemas = async () => {
  const seq = spaceSessionSeq
  try {
    const list = await tableApi.listDatabases(filters.clusterId || null)
    if (seq !== spaceSessionSeq) return
    schemaOptions.value = Array.isArray(list) ? list : []
  } catch (error) {
    if (seq !== spaceSessionSeq) return
    console.error('加载 Schema 失败:', error)
    schemaOptions.value = []
  }
}

const fetchTableOptions = async (keyword) => {
  const trimmed = String(keyword || '').trim()
  if (!trimmed) {
    const current = filters.tableId && tableOptionCache[filters.tableId] ? [tableOptionCache[filters.tableId]] : []
    tableOptions.value = current
    return
  }
  tableSearchLoading.value = true
  try {
    const params = {
      keyword: trimmed,
      limit: 30,
      clusterId: filters.clusterId || undefined,
      dbName: filters.dbName || undefined
    }
    const result = await tableApi.searchOptions(params)
    const list = Array.isArray(result) ? result : []
    tableOptions.value = list
    rememberTableOptions(list)
  } catch (error) {
    console.error('搜索中心表失败:', error)
  } finally {
    tableSearchLoading.value = false
  }
}

const ensureCenterTableSelected = async (rawTableId) => {
  const tableId = toValidTableId(rawTableId)
  if (!tableId) return false

  try {
    const table = await tableApi.getById(tableId)
    if (!table?.id) return false

    filters.clusterId = table.clusterId || ''
    await loadSchemas()
    filters.dbName = table.dbName || ''
    filters.tableId = table.id

    const option = {
      id: table.id,
      tableName: table.tableName,
      tableComment: table.tableComment,
      layer: table.layer,
      dbName: table.dbName
    }
    rememberTableOptions([option])
    tableOptions.value = [option]
    focusTable.value = String(table.id)
    return true
  } catch (error) {
    console.error('初始化中心表失败:', error)
    return false
  }
}

const loadRelatedTasks = async () => {
  relatedTasks.value = { writeTasks: [], readTasks: [] }

  const tableId = currentNode.value?.tableId
  if (!tableId) return

  tasksLoading.value = true
  try {
    const data = await tableApi.getTasks(tableId)
    if (currentNode.value?.tableId !== tableId) return
    relatedTasks.value = {
      otherSpaceTasks: data?.otherSpaceTasks,
      writeTasks: Array.isArray(data?.writeTasks) ? data.writeTasks : [],
      readTasks: Array.isArray(data?.readTasks) ? data.readTasks : []
    }
  } catch (error) {
    console.error('加载关联任务失败:', error)
  } finally {
    tasksLoading.value = false
  }
}

const buildParams = () => {
  const params = {}
  if (filters.tableId) {
    params.tableId = filters.tableId
    params.depth = filters.depth
    // 中心表模式下优先保证链路完整，不用其它筛选条件裁剪上下游
    return params
  }
  if (filters.clusterId) params.clusterId = filters.clusterId
  if (filters.dbName) params.dbName = filters.dbName
  if (filters.layer) params.layer = filters.layer
  if (filters.businessDomain) params.businessDomain = filters.businessDomain
  if (filters.dataDomain) params.dataDomain = filters.dataDomain
  if (filters.keyword) params.keyword = filters.keyword.trim()
  return params
}

const loadBusinessDomains = async () => {
  businessDomains.value = await businessDomainApi.list()
}

const loadDataDomains = async () => {
  const params = {}
  if (filters.businessDomain) {
    params.businessDomain = filters.businessDomain
  }
  dataDomains.value = await dataDomainApi.list(params)
}

const handleBusinessChange = async () => {
  filters.dataDomain = ''
  await loadDataDomains()
}

const handleClusterChange = async () => {
  filters.dbName = ''
  filters.tableId = null
  tableOptions.value = []
  await loadSchemas()
}

const handleSchemaChange = () => {
  filters.tableId = null
  tableOptions.value = []
}

const handleTableSearch = (query) => {
  if (tableSearchTimer) {
    clearTimeout(tableSearchTimer)
  }
  tableSearchTimer = setTimeout(() => {
    fetchTableOptions(query)
  }, 250)
}

const handleSearch = () => {
  if (lineageFlowRef.value && graphData.value && filters.keyword && !filters.tableId) {
    lineageFlowRef.value.searchNode(filters.keyword.trim())
  }
  loadData()
}

const handleReset = async () => {
  filters.clusterId = ''
  filters.dbName = ''
  filters.tableId = null
  filters.depth = 1
  filters.showIsolated = false
  filters.layer = ''
  filters.businessDomain = ''
  filters.dataDomain = ''
  filters.keyword = ''
  tableOptions.value = []
  focusTable.value = ''
  currentLayout.value = 'dagre'
  await loadDataDomains()
  await loadSchemas()
  await router.replace({ query: route.query.spaceId ? { spaceId: route.query.spaceId } : {} })
  await loadData()
}

const handleLayoutChange = (val) => {
  lineageFlowRef.value?.fitGraph?.()
}

const loadData = async () => {
  const seq = spaceSessionSeq
  loading.value = true
  try {
    const res = await lineageApi.getLineageGraph(buildParams())
    if (seq !== spaceSessionSeq) return
    if (!res || !res.nodes || res.nodes.length === 0) {
      graphData.value = null
    } else {
      graphData.value = {
        nodes: (res?.nodes || [])
          .map((node) => ({
            ...node,
            id: node?.id != null ? String(node.id) : '',
            name: node?.name || node?.tableName || '-'
          }))
          .filter((node) => !!node.id),
        edges: (res?.edges || [])
          .map((edge) => ({
            ...edge,
            source: edge?.source != null ? String(edge.source) : '',
            target: edge?.target != null ? String(edge.target) : ''
          }))
          .filter((edge) => edge.source && edge.target)
      }
    }

    await nextTick()
  } catch (error) {
    if (seq !== spaceSessionSeq) return
    console.error('加载血缘数据失败:', error)
  } finally {
    if (seq === spaceSessionSeq) {
      loading.value = false
    }
  }
}

const handleCycleDetected = (cycles) => {
  if (!Array.isArray(cycles) || !cycles.length) return
  ElNotification({
    title: '循环依赖提醒',
    message: `检测到 ${cycles.length} 处循环依赖，已用红色虚线标出`,
    type: 'warning',
    duration: 0
  })
}

const handleNodeClick = (nodeModel) => {
  currentNode.value = nodeModel
  dialogVisible.value = true
  loadRelatedTasks()
}

const getClusterName = (clusterId) => {
  if (!clusterId) return '-'
  const cluster = clusterOptions.value.find((item) => String(item.id) === String(clusterId))
  return cluster?.clusterName || String(clusterId)
}

const goToDataStudio = async () => {
  const tableId = currentNode.value?.tableId
  if (!tableId) return
  try {
    const info = await tableApi.getById(tableId)
    const clusterId = info?.clusterId || info?.sourceId
    const database = info?.dbName || info?.databaseName || info?.database
    if (!clusterId || !database) {
      ElMessage.warning('缺少集群或数据库信息，无法打开 DataStudio')
      return
    }
    router.push({
      path: '/datastudio',
      query: {
        clusterId: String(clusterId),
        database: String(database),
        tableId: String(tableId),
        ...(route.query.spaceId ? { spaceId: route.query.spaceId } : {})
      }
    })
    dialogVisible.value = false
  } catch (error) {
    console.error('加载表信息失败', error)
  }
}

const goCreateRelatedTask = (relation) => {
  if (isDemoMode) {
    showDemoReadonlyMessage('新增关联任务')
    return
  }
  const tableId = currentNode.value?.tableId
  if (!tableId) return
  spaces.createTask(router, { relation, tableId })
}

const taskStatusTag = (status) => {
  const normalized = String(status || '').toLowerCase()
  if (normalized === 'published') return 'success'
  if (normalized === 'running') return 'warning'
  if (normalized === 'draft') return 'info'
  return ''
}

watch(
  () => route.query.tableId,
  async (tableId) => {
    if (!tableId) return
    const changed = await ensureCenterTableSelected(tableId)
    if (changed) {
      await loadData()
    }
  }
)

watch(
  () => filters.tableId,
  (tableId) => {
    focusTable.value = tableId ? String(tableId) : ''
  }
)

watch(
  () => route.query.focus,
  (focus) => {
    if (route.query.tableId) return
    focusTable.value = focus ? String(focus) : ''
  }
)

const reloadForSpace = async () => {
  const seq = ++spaceSessionSeq
  dialogVisible.value = false
  currentNode.value = null
  relatedTasks.value = { writeTasks: [], readTasks: [] }
  graphData.value = null
  clusterOptions.value = []
  clustersLoaded.value = false
  schemaOptions.value = []
  tableOptions.value = []
  Object.keys(tableOptionCache).forEach(k => delete tableOptionCache[k])
  filters.clusterId = ''
  filters.dbName = ''
  filters.tableId = null
  focusTable.value = resolveRouteFocus()
  await Promise.all([loadBusinessDomains(), loadDataDomains(), loadClusters()])
  if (seq !== spaceSessionSeq) return
  await loadSchemas()
  if (seq !== spaceSessionSeq) return
  if (route.query.tableId) {
    await ensureCenterTableSelected(route.query.tableId)
    if (seq !== spaceSessionSeq) return
  }
  await loadData()
}

watch(
  () => route.query.spaceId,
  (nextId, prevId) => {
    if (nextId === prevId) return
    void reloadForSpace()
  }
)

onMounted(async () => {
  await Promise.all([loadBusinessDomains(), loadDataDomains(), loadClusters()])
  await loadSchemas()
  if (route.query.tableId) {
    await ensureCenterTableSelected(route.query.tableId)
  }
  await loadData()
})

onBeforeUnmount(() => {
  if (tableSearchTimer) {
    clearTimeout(tableSearchTimer)
    tableSearchTimer = null
  }
})
</script>

<style scoped>
.lineage-view {
  height: 100%;
  padding: 6px;
}

.lineage-view :deep(.el-card) {
  border-radius: 12px;
  box-shadow: 0 1px 3px rgba(0, 0, 0, 0.08);
}

.lineage-view :deep(.el-card__body) {
  padding: 16px;
}

.filter-card {
  margin-bottom: 12px;
}

.chart-card {
  min-height: 500px;
  display: flex;
  flex-direction: column;
}

.card-header {
    display: flex;
    justify-content: space-between;
    align-items: center;
}

.chart-container {
  width: 100%;
  height: calc(100vh - 260px);
  background: #fdfdfd; 
}

.empty {
  display: flex;
  justify-content: center;
  align-items: center;
  height: 320px;
}

.task-section {
  margin-top: 16px;
}

.task-entry + .task-entry {
  margin-top: 14px;
}

.task-entry-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 10px;
  font-weight: 500;
}

.task-entry-list {
  max-height: 240px;
  overflow: auto;
  padding-right: 6px;
}

.task-entry-item {
  padding: 10px 12px;
  border-radius: 10px;
  background: #fafafa;
  border: 1px solid rgba(0, 0, 0, 0.04);
  margin-bottom: 10px;
}

.task-entry-title {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 8px;
}

.lineage-filter-bar {
  margin-bottom: 10px;
}

.chart-surface {
  position: relative;
  background: #fff;
  border: 1px solid var(--odw-border, #e2e8f0);
  border-radius: 8px;
  padding: 10px 12px;
}

.graph-toolbar {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 8px;
}

.task-entry-meta {
  display: flex;
  gap: 12px;
  flex-wrap: wrap;
  color: #909399;
  font-size: 12px;
  margin-top: 6px;
}
</style>
