<template>
  <div class="datasource-page">
    <div class="source-heading">
        <div class="card-header">
          <div>
            <span v-if="spaceId" class="sub-title">按空间角色配置三个账号。保存时逐个连接并核验身份。</span>
            <span v-else class="sub-title">统一配置数据源，维护平台连接、数据权限配置与结构备份</span>
          </div>
          <div v-if="canManage" class="actions">
            <el-button type="primary" :disabled="!typeDefinitions.length" @click="openCreate">
              <el-icon><Plus /></el-icon>
              新增数据源
            </el-button>
          </div>
        </div>
    </div>

      <el-alert v-if="typeError" :title="typeError" type="error" :closable="false" />
      <el-table v-loading="loading" :data="clusters" border style="width: 100%">
        <el-table-column v-if="platformAdmin" type="expand" width="42">
          <template #default="{ row }">
            <SchemaBackupManager v-if="!capabilityReason(row.typeDefinition, 'backup')" :cluster="row" />
            <el-text v-else type="info">{{ capabilityReason(row.typeDefinition, 'backup') }}</el-text>
          </template>
        </el-table-column>
        <el-table-column prop="clusterName" label="数据源名称" min-width="160" />
        <el-table-column label="类型" min-width="110">
          <template #default="{ row }">
            <el-tag size="small" :type="getSourceTypeTag(row.sourceType)">
              {{ getSourceTypeLabel(row.sourceType) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column v-if="platformAdmin" label="数据权限" min-width="180">
          <template #default="{ row }">
            <el-button text size="small" type="primary" data-testid="permission-summary" @click="openPermissions(row)">
              {{ permissionSummaryText(row.id) }}
            </el-button>
            <el-tag v-if="permissionSummaries[row.id]?.errorCount" size="small" type="danger">
              {{ permissionSummaries[row.id].errorCount }} 异常
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="连接信息" min-width="220">
          <template #default="{ row }">
            <div class="host-info">
              <el-tag size="small" type="info">{{ row.feHost }}</el-tag>
              <span class="divider">:</span>
              <span>{{ row.fePort }}</span>
              <span v-if="row.databaseName">/ {{ row.databaseName }}</span>
            </div>
          </template>
        </el-table-column>
        <el-table-column v-if="spaceId" label="只读账号" min-width="180">
          <template #default="{ row }">
            {{ row.accounts.VIEWER.user }}
            <el-tag v-if="!row.roIsolated" type="warning" size="small">只读未隔离</el-tag>
          </template>
        </el-table-column>
        <el-table-column v-else prop="username" label="用户名" min-width="100" />
        <el-table-column label="状态" min-width="120">
          <template #default="{ row }">
            <el-tag type="success" v-if="row.status === 'active'">启用</el-tag>
            <el-tag type="info" v-else>停用</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="默认" min-width="90">
          <template #default="{ row }">
            <el-tag type="warning" v-if="row.isDefault === 1">默认</el-tag>
            <el-tag type="info" v-else>否</el-tag>
          </template>
        </el-table-column>
        <el-table-column v-if="!spaceId" prop="updatedAt" label="最近更新" min-width="180">
          <template #default="{ row }">
            <span>{{ formatDateTime(row.updatedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column v-if="canManage" label="操作" fixed="right" :width="spaceId ? 200 : 290">
          <template #default="{ row }">
            <el-button type="primary" text size="small" @click="openEdit(row.id)">编辑</el-button>
            <el-button v-if="!spaceId" type="success" text size="small" :disabled="row.typeDefinition?.driverStatus !== 'AVAILABLE'" :title="row.typeDefinition?.driverStatus !== 'AVAILABLE' ? '所需 JDBC 驱动不可用' : ''" @click="handleTestConnection(row.id)">测试连接</el-button>
            <el-button v-if="!spaceId" type="primary" text size="small" data-testid="open-permissions-btn" @click="openPermissions(row)">权限配置</el-button>
            <el-dropdown trigger="click" @command="command => handleMoreCommand(command, row)">
              <el-button text size="small" data-testid="more-actions-btn">更多</el-button>
              <template #dropdown>
                <el-dropdown-menu>
                  <el-dropdown-item command="setDefault" :disabled="row.isDefault === 1">设为默认</el-dropdown-item>
                  <el-dropdown-item v-if="!spaceId" command="metadataSync">元数据采集</el-dropdown-item>
                  <el-dropdown-item command="delete" divided>删除</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
        </el-table-column>
      </el-table>


    <DatasourcePermissionCenter
      v-if="platformAdmin"
      v-model="permissionVisible"
      :cluster="permissionCluster"
      :clusters="clusters"
      @source-change="handlePermissionSourceChange"
    />
    <el-dialog v-model="dialogVisible" :title="dialogTitle" width="min(660px, 94vw)" destroy-on-close>
      <!-- 规则随类型描述变化，切换类型时不应把尚未填写的字段立即标红 -->
      <el-form ref="formRef" :model="form" :rules="rules" :validate-on-rule-change="false" label-width="120px">
        <el-form-item label="数据源名称" prop="clusterName">
          <el-input v-model="form.clusterName" placeholder="例如：生产 Doris / 本地 PostgreSQL" />
        </el-form-item>
        <el-form-item label="类型" prop="sourceType">
          <el-select v-model="form.sourceType" @change="handleTypeChange">
            <el-option v-for="definition in typeDefinitions" :key="definition.type" :label="definition.label" :value="definition.type" />
          </el-select>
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
          <el-input v-else v-model="form[field.key]" :type="field.control === 'password' ? 'password' : 'text'" :show-password="field.control === 'password'" />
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
            保存数据源后，可在此获取可复制的 <code>export ODW_DS_&lt;clusterId&gt;_SYNC_PWD=...</code> 变量模板。
          </div>
        </el-form-item>
        <template v-if="spaceId">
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
          </el-form-item>
          <p class="account-tip">允许使用同一登录。更换地址须重填全部密码，变更用户名须重填对应密码。</p>
        </template>
        <p v-else class="account-tip">连接账号用于平台元数据采集与后台检查；个人访问在权限配置中分配角色并绑定账号。</p>
        <el-alert v-if="selectedDefinition && selectedDefinition.driverStatus !== 'AVAILABLE'" title="所需 JDBC 驱动不可用，请联系管理员" type="error" :closable="false" />
        <el-form-item label="默认数据源" prop="isDefault">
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
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus } from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import { dorisClusterApi, spaceDatasourceApi } from '@/api/doris'
import { notifyError } from '@/utils/errorNotification'
import DatasourcePermissionCenter from './components/DatasourcePermissionCenter.vue'
import SchemaBackupManager from '@/views/settings/components/SchemaBackupManager.vue'

const route = useRoute()
const router = useRouter()
const authStore = getActivePinia() ? useAuthStore() : { isAdmin: false }
// The parent keys this editor by space. A pending dialog always uses its original API.
const { spaceId } = defineProps({ spaceId: Number })
const api = spaceId ? spaceDatasourceApi(spaceId) : dorisClusterApi
const platformAdmin = computed(() => !spaceId && authStore.isAdmin)
const canManage = computed(() => !!spaceId || platformAdmin.value)
const accountRoles = { ADMIN: '管理员', DEVELOPER: '开发', VIEWER: '只读' }
const slots = reactive({})
const sql = ref('')
const generating = ref(false)
function clearAccounts() {
  sql.value = ''
  generating.value = false
  for (const role in accountRoles) slots[role] = { username: '', password: '' }
}
clearAccounts()

async function generate() {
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

const permissionVisible = ref(false)
const permissionCluster = ref(null)

function openPermissions(row) {
  permissionCluster.value = row
  permissionVisible.value = true
}

const permissionSummaries = ref({})

function permissionSummaryText(id) {
  const summary = permissionSummaries.value[id]
  return summary ? `${summary.memberCount} 位成员 · ${summary.roleCount} 个角色` : '-'
}

async function loadPermissionSummaries() {
  if (!platformAdmin.value) return
  const rows = await dorisClusterApi.permissionSummary()
  permissionSummaries.value = Object.fromEntries(rows.map(row => [row.sourceId, row]))
}

// Counts change inside the permission drawer; refresh them when it closes.
watch(permissionVisible, visible => { if (!visible) loadPermissionSummaries() })

function handleMoreCommand(command, row) {
  if (command === 'setDefault') handleSetDefault(row.id)
  else if (command === 'metadataSync') router?.push({ path: '/metadata-sync', query: { sourceId: row.id } })
  else if (command === 'delete') handleDelete(row)
}

function handlePermissionSourceChange(newSourceId) {
  const found = clusters.value.find(c => String(c.id) === String(newSourceId))
  if (found) permissionCluster.value = found
}
const loading = ref(false)
const saving = ref(false)
const clusters = ref([])

const dialogVisible = ref(false)
const isEdit = ref(false)
const currentId = ref(null)
const formRef = ref(null)
const form = reactive({
  clusterName: '',
  sourceType: '',
  databaseName: '',
  feHost: '',
  fePort: null,
  username: '',
  password: '',
  isDefault: 0,
  status: 'active'
})

const typeDefinitions = ref([])
const typeError = ref('')
const selectedDefinition = computed(() => typeDefinitions.value.find(d => d.type === form.sourceType))
const fields = computed(() => (selectedDefinition.value?.connectionFields || []).filter(field =>
  !spaceId || !['username', 'password'].includes(field.key)))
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
  const portFields = (selectedDefinition.value?.connectionFields || []).filter(field => field.key === 'feHttpPort')
  for (const field of portFields) {
    dynamicRules[field.key] = [
      ...(dynamicRules[field.key] || []),
      { validator: validateOptionalPort(field.label || 'FE HTTP 端口'), trigger: ['change', 'blur'] }
    ]
  }
  return {
    clusterName: [{ required: true, message: '请输入数据源名称', trigger: 'blur' }],
    sourceType: [{ required: true, message: '请选择类型', trigger: 'change' }],
    ...dynamicRules
  }
})

const dialogTitle = computed(() => (isEdit.value ? '编辑数据源' : '新增数据源'))

const formatDateTime = value => {
  if (!value) return '-'
  return dayjs(value).format('YYYY-MM-DD HH:mm:ss')
}

async function loadClusters() {
  loading.value = true
  try {
    const [list] = await Promise.all([api.list(), loadPermissionSummaries()])
    clusters.value = list
  } finally {
    loading.value = false
  }
}

function resetForm() {
  clearAccounts()
  for (const definition of typeDefinitions.value) {
    for (const field of definition.connectionFields || []) delete form[field.key]
  }
  form.clusterName = ''
  form.sourceType = typeDefinitions.value[0]?.type || ''
  previousSourceType = form.sourceType
  form.databaseName = ''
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
  const previous = typeDefinitions.value.find(d => d.type === previousSourceType)
  const current = typeDefinitions.value.find(d => d.type === val)
  if (form.fePort === previous?.defaultPort) form.fePort = current?.defaultPort
  for (const field of previous?.connectionFields || []) {
    if (!baseConnectionKeys.has(field.key)) delete form[field.key]
  }
  for (const field of current?.connectionFields || []) {
    if (!baseConnectionKeys.has(field.key)) form[field.key] = field.defaultValue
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
    form.clusterName = data.clusterName
    form.sourceType = data.sourceType || ''
    previousSourceType = form.sourceType
    form.databaseName = data.databaseName || ''
    form.feHost = data.feHost
    form.fePort = data.fePort
    form.username = data.username
    form.isDefault = data.isDefault
    form.status = data.status || 'active'
    form.password = ''
    Object.assign(form, connectionDefaults(selectedDefinition.value), data, data.connectionOptions || {})
    if (spaceId) {
      for (const role in accountRoles) slots[role].username = data.accounts[role].user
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
  const connectionOptions = Object.fromEntries((selectedDefinition.value?.connectionFields || [])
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
    ...Object.fromEntries(fields.value.filter(f => baseConnectionKeys.has(f.key) && f.key !== 'password').map(f => [f.key, typeof form[f.key] === 'string' ? form[f.key].trim() : form[f.key]])),
    feHost: form.feHost,
    fePort: form.fePort,
    isDefault: form.isDefault,
    status: form.status
  }
  const editing = isEdit.value && currentId.value != null
  if (spaceId) {
    payload.accounts = Object.fromEntries(Object.keys(accountRoles).map(role => [role, { ...slots[role] }]))
  } else {
    payload.username = form.username
    if (!editing || form.password) payload.password = form.password
  }

  const seq = editRequestSeq
  try {
    const result = editing ? await api.update(currentId.value, payload) : await api.create(payload)
    if (seq !== editRequestSeq) return
    ElMessage.success(editing ? '更新成功' : '创建成功')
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
  try {
    await ElMessageBox.confirm(`确认删除数据源「${row.clusterName}」吗？该操作不可恢复。`, '删除确认', {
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
  ElMessage.success('已设为默认数据源')
  loadClusters()
}

async function handleTestConnection(id) {
  try {
    const connected = await dorisClusterApi.testConnection(id)
    if (connected) {
      ElMessage.success('连接成功')
    } else {
      notifyError('连接失败，请检查数据源地址、端口、数据库及凭据')
    }
  } catch (error) {
    console.error(error)
  }
}

async function initialize() {
  try { typeDefinitions.value = validateDefinitions(await dorisClusterApi.types()) }
  catch (error) { typeError.value = error.message || '数据源类型描述加载失败' }
  await loadClusters()
  if (!spaceId && route?.query?.sourceId) await openEdit(route.query.sourceId)
}
watch(() => route?.query?.sourceId, id => { if (!spaceId && id && typeDefinitions.value.length) openEdit(id) })
initialize()
</script>

<style scoped>
.source-heading { margin-bottom: 16px; }
.account-row { display: grid; grid-template-columns: 1fr 1fr; gap: 10px; width: 100%; }
.account-tip { color: var(--el-text-color-secondary); font-size: 13px; line-height: 1.6; margin: 12px 0; }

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
  gap: 6px;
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

</style>
