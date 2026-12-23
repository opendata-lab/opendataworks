<template>
  <div class="datasource-page">
    <div v-if="canManage" class="source-heading">
      <div class="actions">
        <el-button type="primary" :disabled="!availableTypes.length" @click="openCreate">
          <el-icon><Plus /></el-icon>
          {{ spaceId ? '新增数据源' : '新增计算源' }}
        </el-button>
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
        <el-table-column v-if="!spaceId" label="绑定空间" width="100">
          <template #default="{ row }">
            <span data-testid="bound-spaces-cell">{{ row.boundSpaceCount ? `${row.boundSpaceCount} 个空间` : '未绑定' }}</span>
          </template>
        </el-table-column>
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
                  <el-dropdown-item v-if="!spaceId && isDorisRow(row)" command="health" data-testid="cluster-health-item">集群健康</el-dropdown-item>
                  <el-dropdown-item command="delete" divided>删除</el-dropdown-item>
                </el-dropdown-menu>
              </template>
            </el-dropdown>
          </template>
        </el-table-column>
      </el-table>

    <el-drawer v-model="dialogVisible" :title="dialogTitle" size="min(580px, 100%)" destroy-on-close class="source-drawer" data-testid="source-drawer">
      <!-- 规则随类型描述变化，切换类型时不应把尚未填写的字段立即标红 -->
      <el-form ref="formRef" :model="form" :rules="rules" :validate-on-rule-change="false" label-position="top">
        <div class="drawer-section-title">
          <span>{{ spaceId ? '连接信息' : '计算源' }}</span>
          <el-select v-if="spaceId && !isEdit" v-model="form.sourceType" size="small" class="type-select" @change="handleTypeChange" data-testid="engine-select">
            <el-option v-for="definition in availableTypes" :key="definition.type" :label="definition.label" :value="definition.type" />
          </el-select>
          <el-tag v-else-if="spaceId" size="small" type="info">{{ getSourceTypeLabel(form.sourceType) }}</el-tag>
        </div>
        <el-form-item :label="spaceId ? '数据源名称' : '计算源名称'" prop="clusterName">
          <el-input v-model="form.clusterName" :placeholder="spaceId ? '例如：生产 Doris / 本地 PostgreSQL' : '例如：生产 Doris 集群'" />
        </el-form-item>
        <el-form-item v-if="isSpaceDoris" label="绑定计算源" prop="clusterId">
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
          <div v-else class="cron-tip">FE 地址、查询端口和 HTTP 端口都跟随所选计算源，这里不再单独填写。</div>
        </el-form-item>
        <el-alert v-if="endpointLocked" type="info" :closable="false" class="drawer-alert" data-testid="endpoint-locked"
          :title="`已有 ${boundSpaceCount} 个空间绑定这个计算源，地址和查询端口不能改。要换集群请新增一个计算源。`" />
        <div class="field-grid">
          <el-form-item v-for="field in fields" :key="field.key" :label="fieldLabel(field)" :prop="field.key"
            :class="{ 'field-wide': !['fePort', 'feHttpPort'].includes(field.key) }">
            <el-input-number
              v-if="field.control === 'number'"
              v-model="form[field.key]"
              :min="field.key === 'fePort' ? 1 : undefined"
              :max="field.key === 'fePort' ? 65535 : undefined"
              :disabled="endpointLocked && field.key === 'fePort'"
              :controls="false"
              :data-testid="`field-${field.key}`"
            />
            <el-select v-else-if="field.control === 'select'" v-model="form[field.key]">
              <el-option v-for="option in field.options || []" :key="option.value" :label="option.label" :value="option.value" />
            </el-select>
            <el-switch v-else-if="field.control === 'switch'" v-model="form[field.key]" />
            <el-input v-else v-model="form[field.key]" :type="field.control === 'password' ? 'password' : 'text'" :show-password="field.control === 'password'"
              :placeholder="!spaceId && isEdit && field.key === 'password' ? '留空不修改' : ''"
              :disabled="endpointLocked && field.key === 'feHost'" :data-testid="`field-${field.key}`" />
            <div v-if="fieldHelp(field)" class="cron-tip">{{ fieldHelp(field) }}</div>
          </el-form-item>
        </div>
        <el-form-item v-if="showDefaultDatabase" label="默认数据库（可选）" prop="defaultDatabase">
          <el-input v-model="form.defaultDatabase" placeholder="例如：sales_dw" clearable data-testid="field-defaultDatabase" />
          <div class="cron-tip">SQL 里没写库名时，默认在这个库执行；不填时 SQL 需写 库名.表名。</div>
        </el-form-item>
        <div class="inline-row">
          <el-form-item :label="spaceId ? '设为默认数据源' : '设为默认计算源'" prop="isDefault">
            <el-switch v-model="form.isDefault" :active-value="1" :inactive-value="0" />
          </el-form-item>
          <el-form-item label="状态" prop="status">
            <el-select v-model="form.status" class="status-select">
              <el-option label="启用" value="active" />
              <el-option label="停用" value="inactive" />
            </el-select>
          </el-form-item>
        </div>

        <template v-if="spaceId">
          <div class="drawer-section-title drawer-section-title--split">
            <span>访问账号</span>
            <span class="section-actions">
              <el-button size="small" data-testid="fill-same-btn" @click="openSameAccount">用同一账号填充</el-button>
              <el-button v-if="form.sourceType === 'DORIS'" size="small" type="primary" data-testid="open-script-btn" @click="openScript">生成 Doris 建号脚本</el-button>
            </span>
          </div>
          <div v-for="(label, role) in accountRoles" :key="role" class="account-line">
            <div class="account-role">{{ label }} <span class="required-mark">*</span><small>{{ accountRoleHelp[role] }}</small></div>
            <el-input v-model.trim="slots[role].username" :aria-label="label + '用户名'" placeholder="用户名" :data-testid="`account-${role}-user`" />
            <el-input v-model="slots[role].password" type="password" show-password autocomplete="new-password"
                      :aria-label="label + '密码'" :placeholder="isEdit ? '留空沿用原密码' : '密码'" :data-testid="`account-${role}-password`" />
          </div>
          <p class="account-tip">按空间角色分别配 4 个账号，保存时逐个连接核验。只读账号和开发账号相同时，列表里会标「只读未隔离」。更换计算源或地址须重填全部密码，改用户名须重填对应密码。</p>

          <div v-if="supportsSpaceBatchSync" class="batch-fold" data-testid="batch-fold">
            <button type="button" class="fold-toggle" :aria-expanded="batchOpen" data-testid="batch-fold-toggle" @click="batchOpen = !batchOpen">
              <el-icon><ArrowDown v-if="batchOpen" /><ArrowRight v-else /></el-icon>
              <span>批同步配置（SeaTunnel）</span>
              <el-tag size="small" :type="batchEnabled ? 'primary' : 'info'" class="fold-tag">{{ batchEnabled ? `已开启 · ${form.syncUsername || '未填用户名'}` : '未开启' }}</el-tag>
            </button>
            <div v-show="batchOpen" class="fold-body">
              <el-form-item label="开启批同步">
                <el-switch v-model="batchEnabled" data-testid="batch-enabled" />
              </el-form-item>
              <template v-if="batchEnabled">
                <el-form-item label="同步用户名">
                  <el-input v-model="form.syncUsername" placeholder="SeaTunnel 同步使用的账号" data-testid="field-syncUsername" />
                </el-form-item>
                <el-form-item label="同步密码变量" data-testid="sync-password-template">
                  <div v-if="syncPasswordVar" class="sync-secret-row">
                    <code class="sync-secret-code">{{ syncPasswordVar }}</code>
                    <el-button type="primary" link size="small" data-testid="copy-sync-password-btn" @click="copySyncPasswordTemplate">复制</el-button>
                  </div>
                  <div class="cron-tip">
                    <template v-if="syncPasswordVar">在 Dolphin Worker 的 <code>/etc/odw-sync-secrets.env</code>（权限 600）里加入 <code>export {{ syncPasswordVar }}='同步账号密码'</code>。</template>
                    <template v-else>保存后显示要设置的环境变量名。</template>
                  </div>
                </el-form-item>
              </template>
              <div v-else class="cron-tip">关闭后保存会清空同步用户名，批同步任务不能使用这个数据源。</div>
            </div>
          </div>
        </template>
        <p v-else class="account-tip">平台后台账号只用于元数据采集、审计、质量检查和备份，不给空间成员查数据。</p>
        <el-alert v-if="selectedDefinition && selectedDefinition.driverStatus !== 'AVAILABLE'" title="所需 JDBC 驱动不可用，请联系管理员" type="error" :closable="false" />
        <el-alert v-if="draftTest" :type="draftTest.ok ? 'success' : 'error'" :closable="false" class="drawer-alert" data-testid="draft-test-result" :title="draftTest.message" />
      </el-form>
      <template #footer>
        <div class="dialog-footer">
          <el-button v-if="!spaceId" class="footer-left" :loading="draftTesting" data-testid="test-draft-btn" @click="handleTestDraft">测试查询连接</el-button>
          <span v-else class="footer-left footer-hint">保存时逐个验证 4 个账号能否登录</span>
          <el-button @click="dialogVisible = false">取消</el-button>
          <el-button type="primary" :loading="saving" :disabled="scriptLoading || selectedDefinition?.driverStatus !== 'AVAILABLE'" @click="handleSubmit">{{ spaceId ? '验证并保存' : '保存' }}</el-button>
        </div>
      </template>
    </el-drawer>

    <el-dialog v-model="sameVisible" title="用同一账号填充" width="min(420px, 94vw)" append-to-body data-testid="same-dialog">
      <el-form label-position="top">
        <el-form-item label="用户名"><el-input v-model.trim="sameForm.username" data-testid="same-username" /></el-form-item>
        <el-form-item label="密码"><el-input v-model="sameForm.password" type="password" show-password autocomplete="new-password" data-testid="same-password" /></el-form-item>
      </el-form>
      <el-alert type="warning" :closable="false" title="4 个角色共用一个账号时权限分不开，只读成员也能写数据。只建议在测试环境用。" />
      <template #footer>
        <el-button @click="sameVisible = false">取消</el-button>
        <el-button type="primary" :disabled="!sameForm.username" data-testid="same-confirm" @click="applySameAccount">填入</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="scriptVisible" title="生成 Doris 建号脚本" width="min(720px, 94vw)" append-to-body data-testid="script-dialog">
      <p class="account-tip script-intro">后端按校验过的库名生成 SQL。复制给 DBA 执行，执行完回到抽屉点「验证并保存」。</p>
      <el-form label-position="top" class="field-grid" @submit.prevent>
        <el-form-item label="授权数据库" class="field-wide-half">
          <el-select v-model="scriptForm.databases" multiple filterable allow-create default-first-option :reserve-keyword="false"
            placeholder="输入库名后回车" no-data-text="输入库名后回车" data-testid="script-databases" @change="refreshScript" />
        </el-form-item>
        <el-form-item label="账号前缀" class="field-wide-half">
          <el-input v-model.trim="scriptForm.prefix" data-testid="script-prefix" @change="refreshScript" />
          <div class="cron-tip">生成 _admin / _rw / _ro / _sched 四个账号</div>
        </el-form-item>
      </el-form>
      <div class="script-bar">
        <span class="cron-tip">这次打开抽屉期间密码保持不变，关闭抽屉后清除。</span>
        <el-button link type="primary" size="small" data-testid="regenerate-passwords" @click="regeneratePasswords">重新生成密码</el-button>
      </div>
      <el-alert v-if="scriptError" type="error" :closable="false" :title="scriptError" class="drawer-alert" />
      <el-input v-if="scriptResult" ref="scriptTextRef" type="textarea" :rows="10" readonly :model-value="scriptResult.sql" class="script-sql" data-testid="script-sql" />
      <el-alert v-if="manualCopy" type="warning" :closable="false" class="drawer-alert" data-testid="manual-copy"
        title="浏览器不允许自动复制，账号已填入。请在上面的框里全选（⌘A / Ctrl+A）后手动复制 SQL。" />
      <template #footer>
        <el-button @click="scriptVisible = false">取消</el-button>
        <el-button type="primary" :loading="scriptLoading" :disabled="!scriptResult" data-testid="copy-fill-btn" @click="copyAndFill">复制 SQL 并填入账号</el-button>
      </template>
    </el-dialog>

    <ClusterHealthDrawer v-if="!spaceId" v-model="healthOpen" :source="healthSource" />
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
import { ArrowDown, ArrowRight, Plus } from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import { computeSourceApi, dorisClusterApi, spaceDatasourceApi } from '@/api/doris'
import { notifyError } from '@/utils/errorNotification'
import ClusterHealthDrawer from './components/ClusterHealthDrawer.vue'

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
const accountRoleHelp = { ADMIN: '建表、改表结构', DEVELOPER: 'Data Studio 读写', VIEWER: '数据查询、智能问数', SCHEDULER: 'Dolphin 定时任务执行' }
const slots = reactive({})
const unisolated = computed(() => (clusters.value || []).filter(row => row.roIsolated === false).map(row => row.clusterName))
const scriptVisible = ref(false)
const scriptLoading = ref(false)
const scriptError = ref('')
const scriptResult = ref(null)
const scriptForm = reactive({ databases: [], prefix: '' })
const scriptTextRef = ref(null)
const manualCopy = ref(false)
// Passwords generated for this drawer session; sent back so edits to databases or prefix keep them.
let scriptPasswords = null
const sameVisible = ref(false)
const sameForm = reactive({ username: '', password: '' })
const computeOptions = ref([])
const computeOptionsError = ref(false)
const computeOptionsLoaded = ref(false)

function clearAccounts() {
  scriptPasswords = null
  scriptResult.value = null
  scriptError.value = ''
  scriptLoading.value = false
  scriptVisible.value = false
  manualCopy.value = false
  sameVisible.value = false
  sameForm.username = ''
  sameForm.password = ''
  for (const role in accountRoles) slots[role] = { username: '', password: '' }
}
clearAccounts()

const slotsFilled = () => Object.values(slots).some(slot => slot?.username || slot?.password)

async function confirmOverwrite() {
  if (!slotsFilled()) return true
  try {
    await ElMessageBox.confirm('将覆盖当前填写的 4 个访问账号和密码，确认继续？', '覆盖已填写的账号',
      { type: 'warning', confirmButtonText: '覆盖', cancelButtonText: '取消' })
    return true
  } catch {
    return false
  }
}

function openSameAccount() {
  sameForm.username = ''
  sameForm.password = ''
  sameVisible.value = true
}

async function applySameAccount() {
  if (!sameForm.username || !(await confirmOverwrite())) return
  for (const role in accountRoles) slots[role] = { username: sameForm.username, password: sameForm.password }
  sameVisible.value = false
  ElMessage.success('已填入 4 个角色')
}

const randomPrefix = () => 'odw_' + Math.random().toString(16).slice(2, 8)

function openScript() {
  manualCopy.value = false
  if (!scriptForm.prefix) scriptForm.prefix = randomPrefix()
  if (!scriptForm.databases.length && form.defaultDatabase?.trim()) scriptForm.databases = [form.defaultDatabase.trim()]
  scriptVisible.value = true
  if (scriptForm.databases.length) void refreshScript()
}

// Its own counter: a script request must not cancel loading or saving the drawer.
let scriptSeq = 0
async function refreshScript() {
  manualCopy.value = false
  // Bump first so a pending response for the old input cannot bring its SQL back.
  const seq = ++scriptSeq
  if (!scriptForm.databases.length || !scriptForm.prefix) {
    scriptResult.value = null
    scriptLoading.value = false
    scriptError.value = scriptForm.databases.length ? '请填写账号前缀' : '请至少填写一个授权数据库'
    return
  }
  scriptLoading.value = true
  scriptError.value = ''
  try {
    const result = await api.accountSql({ databases: [...scriptForm.databases], prefix: scriptForm.prefix, passwords: scriptPasswords })
    if (seq !== scriptSeq) return
    scriptResult.value = result
    scriptPasswords = Object.fromEntries(Object.entries(result.accounts || {}).map(([role, login]) => [role, login.password]))
  } catch (error) {
    if (seq !== scriptSeq) return
    scriptResult.value = null
    scriptError.value = error?.message || '生成失败，请检查库名和前缀'
  } finally {
    if (seq === scriptSeq) scriptLoading.value = false
  }
}

function regeneratePasswords() {
  scriptPasswords = null
  void refreshScript()
}

async function copyAndFill() {
  const result = scriptResult.value
  if (!result || !(await confirmOverwrite())) return
  for (const role in accountRoles) {
    const login = result.accounts?.[role]
    if (login) slots[role] = { username: login.username, password: login.password }
  }
  try {
    if (!navigator?.clipboard?.writeText) throw new Error('Clipboard API unavailable')
    await navigator.clipboard.writeText(result.sql)
    scriptVisible.value = false
    ElMessage.success('SQL 已复制，4 个账号已填入')
  } catch {
    manualCopy.value = true
    scriptTextRef.value?.textarea?.select?.()
  }
}

// 集群健康只给 Doris 计算源（平台管理员在计算源页才能看到这个菜单）
const healthOpen = ref(false)
const healthSource = ref(null)
const isDorisRow = row => String(row?.sourceType || 'DORIS').toUpperCase() === 'DORIS'

function handleMoreCommand(command, row) {
  if (command === 'health') { healthSource.value = row; healthOpen.value = true; return }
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
// Batch-sync user lives in the space datasource's fold; the compute source never uses it.
// MySQL keeps only 默认数据库 (its connection database was never saved); PostgreSQL keeps only
// its required connection database.
// Address, both ports, then the account; other descriptor fields keep their order after them.
const fieldOrder = ['feHost', 'fePort', 'feHttpPort', 'databaseName', 'username', 'password']
const byFieldOrder = (a, b) => {
  const rank = key => (fieldOrder.includes(key) ? fieldOrder.indexOf(key) : fieldOrder.length)
  return rank(a.key) - rank(b.key)
}
const fields = computed(() => (selectedDefinition.value?.connectionFields || []).filter(field => {
  if (field.key === 'syncUsername') return false
  if (!spaceId) return field.key !== 'databaseName'
  if (form.sourceType === 'DORIS') return !spaceDorisHiddenKeys.has(field.key)
  if (form.sourceType === 'MYSQL' && field.key === 'databaseName') return false
  return !['username', 'password'].includes(field.key)
}).sort(byFieldOrder))
const computeLabels = {
  feHost: ['FE 主机地址', ''],
  fePort: ['查询端口', 'MySQL 协议，用于查询和元数据采集'],
  feHttpPort: ['HTTP 端口', '用于 Stream Load 和集群健康'],
  username: ['平台后台账号', ''],
  password: ['密码', '']
}
const fieldLabel = field => (!spaceId && computeLabels[field.key]?.[0]) || field.label
const fieldHelp = field => (!spaceId && computeLabels[field.key] ? computeLabels[field.key][1] : field.help)
const showDefaultDatabase = computed(() => Boolean(spaceId) && ['DORIS', 'MYSQL'].includes(form.sourceType))
const boundSpaceCount = ref(0)
const endpointLocked = computed(() => !spaceId && isEdit.value && boundSpaceCount.value > 0)
const supportsSpaceBatchSync = computed(() => Boolean(spaceId) && selectedDefinition.value?.capabilities?.batchSync?.supported === true)
const batchEnabled = ref(false)
const batchOpen = ref(false)
const editClusterId = ref(null)
const savedEndpoint = ref('')
const endpointKey = () => [String(form.feHost || '').trim(), form.fePort ?? '', String(form.databaseName || '').trim()].join('|')
// SeaTunnel reads ODW_DS_<physical cluster id>_SYNC_PWD (SeaTunnelConfigRenderer.syncPasswordPlaceholder).
// A changed MySQL / PostgreSQL endpoint may save under another physical id, so the name waits for the save.
const syncPasswordVar = computed(() => {
  if (!isSpaceDoris.value && endpointKey() !== savedEndpoint.value) return ''
  const id = isSpaceDoris.value ? form.clusterId : editClusterId.value
  return id ? `ODW_DS_${id}_SYNC_PWD` : ''
})
const draftTest = ref(null)
const draftTesting = ref(false)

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
  if (!syncPasswordVar.value) return
  try {
    if (navigator?.clipboard?.writeText) {
      await navigator.clipboard.writeText(`export ${syncPasswordVar.value}='<替换为同步账号密码>'`)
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
  form.syncUsername = ''
  batchEnabled.value = false
  batchOpen.value = false
  editClusterId.value = null
  savedEndpoint.value = ''
  boundSpaceCount.value = 0
  draftTest.value = null
  scriptForm.databases = []
  scriptForm.prefix = ''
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
      editClusterId.value = data.clusterId ?? null
      savedEndpoint.value = endpointKey()
      form.syncUsername = data.connectionOptions?.syncUsername || ''
      batchEnabled.value = Boolean(form.syncUsername)
    } else {
      boundSpaceCount.value = Number(data.boundSpaceCount || 0)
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
    // Types without the field (PostgreSQL) keep what was saved before.
    payload.defaultDatabase = trimmedDefaultDb || null
    if (supportsSpaceBatchSync.value) {
      // Off saves an empty sync user, which the backend drops.
      payload.connectionOptions.syncUsername = batchEnabled.value && typeof form.syncUsername === 'string' ? form.syncUsername.trim() : ''
    }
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

async function handleTestDraft() {
  draftTest.value = null
  draftTesting.value = true
  const host = typeof form.feHost === 'string' ? form.feHost.trim() : form.feHost
  const draft = {
    feHost: host, fePort: form.fePort, username: form.username, password: form.password || '',
    connectionOptions: { feHttpPort: form.feHttpPort ?? null }
  }
  try {
    await computeSourceApi.testDraft(isEdit.value ? currentId.value : null, draft)
    draftTest.value = { ok: true, message: `用当前表单测试 ${host}:${form.fePort}（查询端口）连接成功。只测了查询端口和平台账号登录，没有测 HTTP 端口${form.feHttpPort ? ' ' + form.feHttpPort : ''}。` }
  } catch (error) {
    draftTest.value = { ok: false, message: error?.message || '连接失败，请检查地址、查询端口和平台账号' }
  } finally {
    draftTesting.value = false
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
.source-drawer :deep(.el-drawer__body) { padding-top: 4px; }
.drawer-section-title { display: flex; align-items: center; gap: 8px; font-weight: 600; font-size: 14px; margin: 8px 0 12px; }
.drawer-section-title--split { border-top: 1px solid var(--el-border-color-lighter); padding-top: 16px; margin-top: 4px; }
.section-actions { margin-left: auto; display: flex; gap: 6px; }
.type-select { margin-left: auto; width: 140px; }
.drawer-section-title .el-tag { margin-left: auto; }
.field-grid { display: grid; grid-template-columns: 1fr 1fr; column-gap: 12px; }
.field-grid > .el-form-item { grid-column: span 1; }
.field-grid > .field-wide { grid-column: 1 / -1; }
.field-grid :deep(.el-input-number) { width: 100%; }
.inline-row { display: flex; gap: 24px; align-items: flex-start; }
.status-select { width: 120px; }
.drawer-alert { margin-bottom: 12px; }
.account-line { display: grid; grid-template-columns: 96px 1fr 1fr; gap: 8px; align-items: center; margin-bottom: 8px; }
.account-role { font-size: 13px; line-height: 1.3; }
.account-role small { display: block; color: var(--el-text-color-secondary); font-size: 11px; }
.required-mark { color: var(--el-color-danger); }
.batch-fold { border-top: 1px solid var(--el-border-color-lighter); padding-top: 12px; margin-top: 4px; }
.fold-toggle { display: flex; align-items: center; gap: 6px; width: 100%; border: 0; background: none; padding: 0; font: inherit; font-weight: 600; font-size: 14px; color: var(--el-text-color-primary); cursor: pointer; }
.fold-tag { margin-left: auto; }
.fold-body { margin-top: 12px; }
.footer-left { margin-right: auto; }
.footer-hint { color: var(--el-text-color-secondary); font-size: 12px; align-self: center; }
.dialog-footer { display: flex; gap: 8px; align-items: center; }
.script-intro { margin-top: 0; }
.script-bar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 8px; }
.script-sql :deep(textarea) { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; font-size: 12px; }
.field-wide-half { grid-column: span 1; }
@media (max-width: 560px) {
  .field-grid { grid-template-columns: 1fr; }
  .account-line { grid-template-columns: 1fr; }
}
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

.source-heading {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 10px;
}

.sync-secret-code {
  font-family: 'JetBrains Mono', Menlo, Consolas, monospace;
  font-size: 12px;
  color: var(--el-text-color-primary);
  word-break: break-all;
}
:deep(.is-target-row > td) { background-color: #ecf5ff !important; }

</style>
