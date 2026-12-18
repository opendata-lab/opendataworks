<template>
  <div class="datasource-page">
    <div class="source-heading">
        <div class="card-header">
          <div>
            <template v-if="spaceId">
              <span class="sub-title">按空间角色配置管理员、开发、只读和调度四个账号。保存时逐个连接并核验身份。</span>
            </template>
            <template v-else>
              <h3 class="page-title">计算源</h3>
              <span class="sub-title">平台账号只用于元数据采集、巡检、审计、备份等后台作业</span>
            </template>
          </div>
          <div v-if="canManage" class="actions">
            <el-button type="primary" :disabled="!availableTypes.length" @click="openCreate">
              <el-icon><Plus /></el-icon>
              {{ spaceId ? '新增数据源' : '新增计算源' }}
            </el-button>
          </div>
        </div>
    </div>

      <el-alert v-if="typeError" :title="typeError" type="error" :closable="false" />
      <el-alert
        v-if="spaceId && unisolated.length"
        type="warning"
        :closable="false"
        show-icon
        class="unisolated-alert"
        data-testid="unisolated-alert"
        :title="`${unisolated.join('、')} 的只读账号未隔离：只读成员和「所有用户」可能写入或删除数据。请为只读角色配置只有查询权限的独立账号。`"
      />
      <el-alert
        v-if="loadError"
        type="error"
        :closable="false"
        show-icon
        title="加载失败，请重试。"
        class="load-error-alert"
        data-testid="clusters-load-error"
      >
        <el-button text type="primary" @click="loadClusters">重试</el-button>
      </el-alert>
      <el-table v-else v-loading="loading" :data="clusters" :row-class-name="sourceRowClass" :empty-text="emptyTableText" border style="width: 100%">
        <el-table-column v-if="platformAdmin" type="expand" width="42">
          <template #default="{ row }">
            <SchemaBackupManager v-if="!capabilityReason(row.typeDefinition, 'backup')" :cluster="row" />
            <el-text v-else type="info">{{ capabilityReason(row.typeDefinition, 'backup') }}</el-text>
          </template>
        </el-table-column>
        <el-table-column prop="clusterName" :label="spaceId ? '数据源名称' : '计算源名称'" min-width="140" show-overflow-tooltip />
        <el-table-column label="类型" :width="spaceId ? 104 : 88">
          <template #default="{ row }">
            <el-tag size="small" :type="getSourceTypeTag(row.sourceType)">
              {{ getSourceTypeLabel(row.sourceType) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column :label="spaceId ? '计算源 / 连接信息' : '连接信息'" min-width="190">
          <template #default="{ row }">
            <div v-if="spaceId && row.sourceType === 'DORIS'" class="host-info" :title="row.computeSourceName || '-'">
              <el-tag size="small" type="info" class="host-tag">{{ row.computeSourceName || '-' }}</el-tag>
            </div>
            <div v-else class="host-info" :title="formatHostInfo(row)">
              <el-tag size="small" type="info" class="host-tag">{{ row.feHost }}</el-tag>
              <span class="divider">:</span>
              <span>{{ row.fePort }}</span>
              <span v-if="row.databaseName" class="host-db">/ {{ row.databaseName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column v-if="spaceId" prop="defaultDatabase" label="默认数据库" min-width="140">
          <template #default="{ row }">
            <span data-testid="default-database-cell">{{ row.defaultDatabase || '-' }}</span>
          </template>
        </el-table-column>
        <el-table-column v-if="spaceId" label="只读账号" min-width="180">
          <template #default="{ row }">
            <div class="account-cell">
              <span class="cell-ellipsis" :title="row.accounts?.VIEWER?.user || ''">{{ row.accounts?.VIEWER?.user }}</span>
              <el-tag v-if="!row.roIsolated" type="warning" size="small" class="isolated-tag">只读未隔离</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column v-else prop="username" label="平台账号" min-width="170" show-overflow-tooltip />
        <el-table-column label="状态" min-width="170">
          <template #default="{ row }">
            <el-tag type="success" size="small" v-if="row.status === 'active'">启用</el-tag>
            <el-tag type="info" size="small" v-else>停用</el-tag>
            <el-tooltip
              v-if="spaceId && row.dolphinSyncStatus === 'FAILED'"
              :content="row.dolphinSyncError || 'Dolphin 同步失败，请重新保存'"
              placement="top"
            >
              <el-tag type="danger" size="small" style="margin-left: 6px" data-testid="dolphin-unsynced-tag">
                调度未同步
              </el-tag>
            </el-tooltip>
            <el-tooltip
              v-else-if="spaceId && row.dolphinSyncStatus === 'UNBOUND'"
              :content="row.dolphinSyncError || '尚未绑定调度环境'"
              placement="top"
            >
              <el-tag type="warning" size="small" style="margin-left: 6px" data-testid="dolphin-unbound-tag">
                尚未绑定调度环境
              </el-tag>
            </el-tooltip>
          </template>
        </el-table-column>
        <el-table-column label="默认" width="72">
          <template #default="{ row }">
            <el-tag type="warning" size="small" v-if="row.isDefault === 1">默认</el-tag>
            <el-tag type="info" size="small" v-else>否</el-tag>
          </template>
        </el-table-column>
        <el-table-column v-if="!spaceId" prop="updatedAt" label="最近更新" width="148">
          <template #default="{ row }">
            <span class="time-cell" :title="formatDateTimeFull(row.updatedAt)">{{ formatDateTime(row.updatedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column v-if="canManage" label="操作" fixed="right" :width="spaceId ? 130 : 185" class-name="source-actions">
          <template #default="{ row }">
            <el-button type="primary" text size="small" @click="openEdit(row.id)">编辑</el-button>
            <el-button v-if="!spaceId" type="success" text size="small" :disabled="row.typeDefinition?.driverStatus !== 'AVAILABLE'" :title="row.typeDefinition?.driverStatus !== 'AVAILABLE' ? '所需 JDBC 驱动不可用' : ''" @click="handleTestConnection(row.id)">测试连接</el-button>
            <el-dropdown trigger="click" @command="command => handleMoreCommand(command, row)">
              <el-button text size="small" data-testid="more-actions-btn">更多</el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="setDefault" :disabled="row.isDefault === 1">设为默认</el-dropdown-item>
                  <el-dropdown-item command="delete" divided>删除</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
        </el-table-column>
      </el-table>

    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="min(660px, 94vw)" destroy-on-close>
      <!-- 规则随类型描述变化，切换类型时不应把尚未填写的字段立即标红 -->
      <el-form ref="formRef" :model="form" :rules="rules" :validate-on-rule-change="false" label-width="120px">
        <el-form-item v-if="spaceId" label="类型" prop="sourceType">
          <el-select v-model="form.sourceType" @change="handleTypeChange" data-testid="engine-select">
            <el-option v-for="definition in availableTypes" :key="definition.type" :label="definition.label" :value="definition.type" />
          </el-select>
        </el-form-item>
        <el-form-item :label="spaceId ? '数据源名称' : '计算源名称'" prop="clusterName">
          <el-input v-model="form.clusterName" :placeholder="spaceId ? '例如：生产 Doris / 本地 PostgreSQL' : '例如：生产 Doris 计算源'" />
        </el-form-item>
        <el-form-item v-if="!spaceId" label="类型" prop="sourceType">
          <el-select v-model="form.sourceType" disabled>
            <el-option v-for="definition in availableTypes" :key="definition.type" :label="definition.label" :value="definition.type" />
          </el-select>
        </el-form-item>
        <el-form-item v-if="isSpaceDoris" label="计算源" prop="clusterId">
          <el-select
            v-model="form.clusterId"
            placeholder="请选择已登记的 Doris 计算源"
            :no-data-text="computeOptionsError ? '加载失败，请重试。' : '暂无可用的 Doris 计算源，请联系平台管理员。'"
            data-testid="compute-source-select"
          >
            <el-option v-for="opt in computeOptions" :key="opt.id" :label="opt.name" :value="opt.id" />
          </el-select>
          <div v-if="computeOptionsError" class="cron-tip cron-tip--error" data-testid="compute-options-error">
            加载失败，请重试。
            <el-button link type="primary" size="small" @click="loadComputeOptions">重试</el-button>
          </div>
          <div v-else-if="computeOptionsLoaded && !computeOptions.length" class="cron-tip cron-tip--warning" data-testid="compute-options-empty">
            暂无可用的 Doris 计算源，请联系平台管理员。
          </div>
        </el-form-item>
        <el-form-item v-for="field in fields" :key="field.key" :label="field.label" :prop="field.key">
          <el-input-number
            v-if="field.control === 'number'"
            v-model="form[field.key]"
            :min="field.key === 'fePort' ? 1 : undefined"
            :max="field.key === 'fePort' ? 65535 : undefined"
            :data-testid="`field-${field.key}`"
          />
          <el-select v-else-if="field.control === 'select'" v-model="form[field.key]">
            <el-option v-for="option in field.options || []" :key="option.value" :label="option.label" :value="option.value" />
          </el-select>
          <el-switch v-else-if="field.control === 'switch'" v-model="form[field.key]" />
          <el-input v-else v-model="form[field.key]" :type="field.control === 'password' ? 'password' : 'text'" :show-password="field.control === 'password'" :data-testid="`field-${field.key}`" />
          <div v-if="field.help" class="cron-tip">{{ field.help }}</div>
        </el-form-item>
        <el-form-item v-if="supportsBatchSync" label="同步密码变量" data-testid="sync-password-template">
          <div v-if="syncPasswordEnvTemplate" class="sync-secret-template">
            <div class="sync-secret-row">
              <code class="sync-secret-code">{{ syncPasswordEnvTemplate }}</code>
              <el-button type="primary" link size="small" data-testid="copy-sync-password-btn" @click="copySyncPasswordTemplate">
                复制
              </el-button>
            </div>
            <div class="cron-tip">
              请将此行加入 Dolphin Worker 的 <code>/etc/odw-sync-secrets.env</code>（权限 600），并将占位符替换为同步账号的实际密码。
            </div>
          </div>
          <div v-else class="cron-tip">
            保存后，可在此获取可复制的 <code>export ODW_DS_&lt;clusterId&gt;_SYNC_PWD=...</code> 变量模板。
          </div>
        </el-form-item>
        <template v-if="spaceId">
          <el-form-item label="默认数据库" prop="defaultDatabase">
            <el-input
              v-model="form.defaultDatabase"
              placeholder="可选，例如：sales_dw"
              clearable
              data-testid="field-defaultDatabase"
            />
            <div class="cron-tip">定时调度的 SQL 默认在这个库执行；不填时 SQL 需写 库名.表名</div>
          </el-form-item>
          <el-form-item v-if="form.sourceType === 'DORIS'" label="建号辅助">
            <el-button :loading="generating" @click="generate">生成建号 SQL 并填入账号</el-button>
            <template v-if="sql">
              <p class="account-tip">含明文密码，仅在本次弹窗显示。交 DBA 核对库名和权限后执行。</p>
              <el-input type="textarea" :rows="6" readonly :model-value="sql" />
            </template>
          </el-form-item>
          <el-form-item v-for="(label, role) in accountRoles" :key="role" :label="label" required>
            <div class="account-row">
              <el-input v-model.trim="slots[role].username" :aria-label="label + '用户名'" placeholder="用户名" />
              <el-input v-model="slots[role].password" type="password" show-password autocomplete="new-password"
                        :aria-label="label + '密码'" :placeholder="isEdit ? '留空沿用原密码' : '密码'" />
            </div>
            <div v-if="accountRoleHelp[role]" class="cron-tip">{{ accountRoleHelp[role] }}</div>
          </el-form-item>
          <p class="account-tip">允许使用同一登录。更换计算源或地址须重填全部密码，变更用户名须重填对应密码。</p>
        </template>
        <p v-else class="account-tip">平台账号只用于元数据采集、巡检、审计、备份等后台作业，不给任何用户查询数据。</p>
        <el-alert v-if="selectedDefinition && selectedDefinition.driverStatus !== 'AVAILABLE'" title="所需 JDBC 驱动不可用，请联系管理员" type="error" :closable="false" />
        <el-form-item :label="spaceId ? '默认数据源' : '默认计算源'" prop="isDefault">
          <el-switch v-model="form.isDefault" :active-value="1" :inactive-value="0" />
        </el-form-item>
        <el-form-item label="状态" prop="status">
          <el-select v-model="form.status">
            <el-option label="启用" value="active" />
            <el-option label="停用" value="inactive" />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <div class="dialog-footer">
          <el-button @click="dialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="saving" :disabled="generating || selectedDefinition?.driverStatus !== 'AVAILABLE'" @click="handleSubmit">{{ spaceId ? '验证并保存' : '保存' }}</el-button>
        </div>
      </template>
    </el-dialog>


  </div>
</template>
<script setup>
import { capabilityReason, connectionRules, connectionDefaults, validateDefinitions } from '@/utils/datasourceTypes'

import { ref, reactive, computed, watch, onBeforeUnmount } from 'vue'
import { getActivePinia } from 'pinia'
import { useRoute, useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { useSpaceStore } from '@/stores/spaces'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus } from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import { computeSourceApi, dorisClusterApi, spaceDatasourceApi } from '@/api/doris'
import { notifyError } from '@/utils/errorNotification'
import SchemaBackupManager from '@/views/settings/components/SchemaBackupManager.vue'

const route = useRoute()
const router = useRouter()
const pinia = getActivePinia()
const authStore = pinia ? useAuthStore() : { isAdmin: false }
const spaceStore = pinia ? useSpaceStore() : null
// The parent keys this editor by space. A pending dialog always uses its original API.
const props = defineProps({ spaceId: Number, spaceName: String })
const { spaceId } = props
const api = spaceId ? spaceDatasourceApi(spaceId) : computeSourceApi
const platformAdmin = computed(() => !spaceId && authStore.isAdmin)
const canManage = computed(() => !!spaceId || platformAdmin.value)
const displaySpaceName = computed(() => props.spaceName || spaceStore?.find?.(spaceId)?.name || '')
const emptyTableText = computed(() => (spaceId
  ? (displaySpaceName.value
      ? `「${displaySpaceName.value}」尚未接入数据源。点击「新增数据源」配置连接和访问账号。`
      : '当前空间尚未接入数据源。点击「新增数据源」配置连接和访问账号。')
  : '暂无计算源。请先登记 Doris 计算源及平台账号。'))
const accountRoles = { ADMIN: '管理员', DEVELOPER: '开发', VIEWER: '只读', SCHEDULER: '调度' }
const accountRoleHelp = { SCHEDULER: 'Dolphin 定时运行使用' }
const slots = reactive({})
const unisolated = computed(() => (clusters.value || []).filter(row => row.roIsolated === false).map(row => row.clusterName))
const sql = ref('')
const generating = ref(false)
const computeOptions = ref([])
const computeOptionsError = ref(false)
const computeOptionsLoaded = ref(false)

function clearAccounts() {
  sql.value = ''
  generating.value = false
  for (const role in accountRoles) slots[role] = { username: '', password: '' }
}
clearAccounts()

async function generate() {
  const filled = Object.values(slots).some(slot => slot?.username || slot?.password)
  if (filled) {
    try {
      await ElMessageBox.confirm('生成新账号将覆盖当前填写的三个访问账号及密码，确认继续？', '覆盖已填写的账号',
        { type: 'warning', confirmButtonText: '覆盖', cancelButtonText: '取消' })
    } catch {
      return
    }
  }
  const seq = ++editRequestSeq
  generating.value = true
  try {
    const template = await api.accountSql()
    if (seq !== editRequestSeq) return
    sql.value = template.sql
    Object.assign(slots, template.accounts)
  } catch {
    // request displays the error without logging the response.
  } finally {
    if (seq === editRequestSeq) generating.value = false
  }
}

function handleMoreCommand(command, row) {
  if (command === 'setDefault') handleSetDefault(row.id)
  else if (command === 'delete') handleDelete(row)
}

const loading = ref(false)
const loadError = ref(false)
const saving = ref(false)
const clusters = ref([])
const highlightedSourceId = ref(null)
const sourceRowClass = ({ row }) => (
  highlightedSourceId.value && String(row?.id) === String(highlightedSourceId.value) ? 'is-target-row' : ''
)

const dialogVisible = ref(false)
const isEdit = ref(false)
const currentId = ref(null)
const formRef = ref(null)
const form = reactive({
  clusterId: null,
  clusterName: '',
  sourceType: '',
  databaseName: '',
  defaultDatabase: '',
  feHost: '',
  fePort: null,
  username: '',
  password: '',
  isDefault: 0,
  status: 'active'
})

const typeDefinitions = ref([])
const typeError = ref('')
const availableTypes = computed(() => (spaceId
  ? typeDefinitions.value
  : typeDefinitions.value.filter(d => d.type === 'DORIS')))
const selectedDefinition = computed(() => availableTypes.value.find(d => d.type === form.sourceType))
const isSpaceDoris = computed(() => Boolean(spaceId) && form.sourceType === 'DORIS')
const spaceDorisHiddenKeys = new Set(['feHost', 'fePort', 'feHttpPort', 'databaseName', 'username', 'password'])
const fields = computed(() => (selectedDefinition.value?.connectionFields || []).filter(field => {
  if (!spaceId) return true
  if (form.sourceType === 'DORIS') return !spaceDorisHiddenKeys.has(field.key)
  return !['username', 'password'].includes(field.key)
}))
const supportsBatchSync = computed(() => !spaceId && selectedDefinition.value?.capabilities?.batchSync?.supported === true)
const syncPasswordEnvTemplate = computed(() => (
  supportsBatchSync.value && isEdit.value && currentId.value
    ? `export ODW_DS_${currentId.value}_SYNC_PWD='<替换为同步账号密码>'`
    : ''
))

const validateOptionalPort = (label) => (_, value, callback) => {
  if (value === null || value === undefined || value === '') {
    callback()
    return
  }
  const num = Number(value)
  if (!Number.isInteger(num) || num < 1 || num > 65535) {
    callback(new Error(`${label}必须为 1-65535 之间的整数`))
    return
  }
  callback()
}

async function copySyncPasswordTemplate() {
  if (!syncPasswordEnvTemplate.value) return
  try {
    if (navigator?.clipboard?.writeText) {
      await navigator.clipboard.writeText(syncPasswordEnvTemplate.value)
      ElMessage.success('已复制同步密码变量模板')
      return
    }
    throw new Error('Clipboard API unavailable')
  } catch (error) {
    notifyError(error, { message: '复制失败，请手动复制模板内容' })
  }
}

const rules = computed(() => {
  const dynamicRules = connectionRules({ connectionFields: fields.value })
  const portFields = fields.value.filter(field => field.key === 'feHttpPort')
  for (const field of portFields) {
    dynamicRules[field.key] = [
      ...(dynamicRules[field.key] || []),
      { validator: validateOptionalPort(field.label || 'FE HTTP 端口'), trigger: ['change', 'blur'] }
    ]
  }
  const baseRules = {
    clusterName: [{ required: true, message: spaceId ? '请输入数据源名称' : '请输入计算源名称', trigger: 'blur' }],
    sourceType: [{ required: true, message: '请选择类型', trigger: 'change' }],
    ...dynamicRules
  }
  if (isSpaceDoris.value) {
    baseRules.clusterId = [{ required: true, message: '请选择计算源', trigger: 'change' }]
  }
  return baseRules
})

const dialogTitle = computed(() => (spaceId
  ? (isEdit.value ? '编辑数据源' : '新增数据源')
  : (isEdit.value ? '编辑计算源' : '新增计算源')))

const formatDateTime = value => {
  if (!value) return '-'
  return dayjs(value).format('YYYY-MM-DD HH:mm')
}

const formatDateTimeFull = value => {
  if (!value) return ''
  return dayjs(value).format('YYYY-MM-DD HH:mm:ss')
}

const formatHostInfo = row => {
  if (!row) return ''
  const hostPort = [row.feHost, row.fePort].filter(v => v !== null && v !== undefined && v !== '').join(':')
  return row.databaseName ? `${hostPort} / ${row.databaseName}` : hostPort
}

async function loadClusters() {
  loading.value = true
  loadError.value = false
  try {
    const rows = await api.list()
    clusters.value = Array.isArray(rows) ? rows : []
  } catch {
    clusters.value = []
    loadError.value = true
  } finally {
    loading.value = false
  }
}

async function loadComputeOptions() {
  if (!spaceId) return
  computeOptionsError.value = false
  try {
    const rows = await computeSourceApi.options()
    computeOptions.value = Array.isArray(rows) ? rows : []
  } catch {
    computeOptions.value = []
    computeOptionsError.value = true
  } finally {
    computeOptionsLoaded.value = true
  }
}

function resetForm() {
  clearAccounts()
  for (const definition of typeDefinitions.value) {
    for (const field of definition.connectionFields || []) delete form[field.key]
  }
  form.clusterId = null
  form.clusterName = ''
  form.sourceType = availableTypes.value[0]?.type || ''
  previousSourceType = form.sourceType
  form.databaseName = ''
  form.defaultDatabase = ''
  form.feHost = ''
  Object.assign(form, connectionDefaults(selectedDefinition.value))
  form.username = ''
  form.password = ''
  form.isDefault = 0
  form.status = 'active'
}

const baseConnectionKeys = new Set(['feHost', 'fePort', 'databaseName', 'username', 'password'])
let previousSourceType = ''
const getSourceTypeLabel = type => typeDefinitions.value.find(d => d.type === type)?.label || type || '未知类型'
const getSourceTypeTag = () => 'info'
function handleTypeChange(val) {
  editRequestSeq++
  if (spaceId) clearAccounts()
  const previous = availableTypes.value.find(d => d.type === previousSourceType)
  const current = availableTypes.value.find(d => d.type === val)
  if (val === 'DORIS' && spaceId) {
    form.feHost = ''
    form.fePort = null
    form.databaseName = ''
  } else {
    form.clusterId = null
    if (form.fePort === previous?.defaultPort || form.fePort == null) form.fePort = current?.defaultPort
  }
  for (const field of previous?.connectionFields || []) {
    if (!baseConnectionKeys.has(field.key)) delete form[field.key]
  }
  for (const field of current?.connectionFields || []) {
    if (!baseConnectionKeys.has(field.key) && (!spaceId || val !== 'DORIS' || !spaceDorisHiddenKeys.has(field.key))) {
      form[field.key] = field.defaultValue
    }
  }
  previousSourceType = val
}

let editRequestSeq = 0
watch(dialogVisible, visible => {
  if (!visible) {
    editRequestSeq++
    clearAccounts()
  }
}, { flush: 'sync' })
onBeforeUnmount(() => {
  editRequestSeq++
  highlightedSourceId.value = null
  dialogVisible.value = false
  clearAccounts()
})

watch(() => authStore?.currentUser?.userId, () => {
  editRequestSeq++
  highlightedSourceId.value = null
  dialogVisible.value = false
  clusters.value = []
  clearAccounts()
})

function openCreate() {
  editRequestSeq += 1
  resetForm()
  isEdit.value = false
  currentId.value = null
  dialogVisible.value = true
}

async function openEdit(id) {
  const reqSeq = ++editRequestSeq
  try {
    const data = await api.getById(id)
    if (reqSeq !== editRequestSeq) return
    resetForm()
    isEdit.value = true
    currentId.value = data?.id ?? id
    form.clusterId = data.clusterId ?? null
    form.clusterName = data.clusterName
    form.sourceType = data.sourceType || (spaceId ? '' : 'DORIS')
    previousSourceType = form.sourceType
    form.databaseName = data.databaseName || ''
    form.feHost = data.feHost || ''
    form.fePort = data.fePort ?? null
    form.username = data.username || ''
    form.isDefault = data.isDefault
    form.status = data.status || 'active'
    form.password = ''
    Object.assign(form, connectionDefaults(selectedDefinition.value), data, data.connectionOptions || {})
    if (spaceId) {
      form.defaultDatabase = data.defaultDatabase || ''
      for (const role in accountRoles) slots[role].username = data.accounts?.[role]?.user || ''
    }
    form.password = ''
    dialogVisible.value = true
  } catch {
    // request already displayed the error.
  }
}

async function handleSubmit() {
  if (selectedDefinition.value?.driverStatus !== 'AVAILABLE') return
  if (!formRef.value) return
  try {
    await formRef.value.validate()
  } catch {
    return
  }

  saving.value = true
  const connectionOptions = Object.fromEntries(fields.value
    .filter(field => !baseConnectionKeys.has(field.key))
    .map(field => {
      const value = form[field.key]
      if (field.control === 'number' && (value === '' || value === undefined)) {
        return [field.key, null]
      }
      const normalized = field.control === 'text' && typeof value === 'string' ? value.trim() : value
      return [field.key, normalized]
    }))
  const payload = {
    connectionOptions,
    clusterName: form.clusterName,
    sourceType: form.sourceType,
    isDefault: form.isDefault,
    status: form.status
  }
  if (isSpaceDoris.value) {
    payload.clusterId = form.clusterId
  } else {
    Object.assign(
      payload,
      Object.fromEntries(fields.value
        .filter(f => baseConnectionKeys.has(f.key) && f.key !== 'password')
        .map(f => [f.key, typeof form[f.key] === 'string' ? form[f.key].trim() : form[f.key]])),
      { feHost: form.feHost, fePort: form.fePort }
    )
  }
  const editing = isEdit.value && currentId.value != null
  if (spaceId) {
    const trimmedDefaultDb = typeof form.defaultDatabase === 'string' ? form.defaultDatabase.trim() : ''
    payload.defaultDatabase = trimmedDefaultDb || null
    payload.accounts = Object.fromEntries(Object.keys(accountRoles).map(role => [role, { ...slots[role] }]))
  } else {
    payload.username = form.username
    if (!editing || form.password) payload.password = form.password
  }

  const seq = editRequestSeq
  try {
    const result = editing ? await api.update(currentId.value, payload) : await api.create(payload)
    if (seq !== editRequestSeq) return
    if (spaceId && result?.dolphinSyncStatus === 'FAILED') {
      ElMessage.warning(`数据源已保存，但调度未同步：${result.dolphinSyncError || '请稍后重新保存'}`)
    } else if (spaceId && result?.dolphinSyncStatus === 'UNBOUND') {
      ElMessage.warning('数据源已保存，但当前空间尚未绑定调度环境')
    } else {
      ElMessage.success(editing ? '更新成功' : '创建成功')
    }
    if (result?.warnings?.length) {
      ElMessageBox.alert(result.warnings.join('\n'), '已保存，请核对权限', {
        type: 'warning', customStyle: { whiteSpace: 'pre-line' }
      }).catch(() => {})
    }
    dialogVisible.value = false
    await loadClusters()
  } catch {
    // Keep editable values after a failed verification. Never log the submitted credentials.
  } finally {
    saving.value = false
  }
}

async function handleDelete(row) {
  const kind = spaceId ? '数据源' : '计算源'
  try {
    await ElMessageBox.confirm(`确认删除${kind}「${row.clusterName}」吗？该操作不可恢复。`, '删除确认', {
      type: 'warning',
      confirmButtonText: '确认删除',
      cancelButtonText: '取消'
    })
  } catch {
    return
  }

  const drop = await api.remove(row.id)
  if (spaceId && drop) {
    ElMessageBox.alert('仅供 DBA 核对。确认没有其他数据源使用这些账号后再执行。\n' + drop, 'DROP USER 参考 SQL', {
      customStyle: { whiteSpace: 'pre-line' }
    }).catch(() => {})
  }
  ElMessage.success('删除成功')
  loadClusters()
}

async function handleSetDefault(id) {
  await api.setDefault(id)
  ElMessage.success(spaceId ? '已设为默认数据源' : '已设为默认计算源')
  loadClusters()
}

async function handleTestConnection(id) {
  try {
    const connected = await computeSourceApi.testConnection(id)
    if (connected) {
      ElMessage.success('连接成功')
    } else {
      notifyError('连接失败，请检查计算源地址、端口及平台账号凭据')
    }
  } catch (error) {
    console.error(error)
  }
}

async function applySourceTarget() {
  highlightedSourceId.value = null
  const id = route?.query?.sourceId
  if (!id) return
  if (!spaceId) {
    if (availableTypes.value.length) await openEdit(id)
    return
  }
  const querySpaceId = route?.query?.spaceId
  if (querySpaceId && String(querySpaceId) !== String(spaceId)) return
  const match = clusters.value.find(row => String(row.id) === String(id))
  if (!match) return
  highlightedSourceId.value = String(match.id)
  if (availableTypes.value.length) await openEdit(match.id)
}

async function initialize() {
  try { typeDefinitions.value = validateDefinitions(await dorisClusterApi.types()) }
  catch (error) { typeError.value = error.message || '数据源类型描述加载失败' }
  if (spaceId) {
    await loadComputeOptions()
  }
  await loadClusters()
  await applySourceTarget()
}
watch([() => route?.query?.sourceId, () => route?.query?.spaceId], () => { void applySourceTarget() })
initialize()
</script>

<style scoped>
.unisolated-alert { margin-bottom: 12px; }
.load-error-alert { margin-bottom: 12px; }
.source-heading { margin-bottom: 16px; }
.page-title { margin: 0 0 4px; font-size: 16px; font-weight: 600; color: var(--el-text-color-primary); }
.account-row { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; width: 100%; }
.account-tip { color: var(--el-text-color-secondary); font-size: 13px; line-height: 1.6; margin: 12px 0; }
.account-cell { display: flex; align-items: center; gap: 6px; min-width: 0; }
.cell-ellipsis { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.isolated-tag { flex-shrink: 0; }
.time-cell { white-space: nowrap; }

.card-header {
  display: flex;
  justify-content: space-between;
  align-items: center;
}

.sub-title {
  display: block;
  margin-top: 4px;
  color: #6b7280;
  font-size: 13px;
}

.actions {
  display: flex;
  gap: 8px;
}

.host-info {
  display: flex;
  align-items: center;
  gap: 4px;
  min-width: 0;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.host-tag {
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
}

.host-db {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}

:deep(.source-actions .cell) {
  display: flex;
  align-items: center;
  white-space: nowrap;
}

:deep(.source-actions .el-button + .el-button),
:deep(.source-actions .el-button + .el-dropdown) {
  margin-left: 2px;
}

.divider {
  color: #94a3b8;
}

.dialog-footer {
  text-align: right;
}

.cron-tip {
  margin-top: 4px;
  color: #94a3b8;
  font-size: 12px;
  line-height: 1.45;
}

.cron-tip--warning {
  color: var(--el-color-warning-dark-2, #b88230);
}

.cron-tip--error {
  color: var(--el-color-danger, #f56c6c);
}

.sync-secret-template {
  width: 100%;
}

.sync-secret-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding: 6px 10px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 6px;
  background: var(--el-fill-color-lighter);
}

.sync-secret-code {
  font-family: 'JetBrains Mono', Menlo, Consolas, monospace;
  font-size: 12px;
  color: var(--el-text-color-primary);
  word-break: break-all;
}
:deep(.is-target-row > td) { background-color: #ecf5ff !important; }

</style>
