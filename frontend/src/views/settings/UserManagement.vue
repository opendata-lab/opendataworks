<template>
  <div class="user-management-page">
    <div class="page-heading-bar">
      <div>
        <span class="sub-title">管理普通用户与服务账号；点「空间」可查看或调整其所在空间与角色</span>
      </div>
      <div class="actions">
        <el-button type="primary" data-testid="new-user-btn" @click="openCreate()">
          <el-icon><Plus /></el-icon>
          {{ filters.accountType === 'SERVICE' ? '新增服务账号' : '新增普通用户' }}
        </el-button>
      </div>
    </div>

    <el-tabs v-model="filters.accountType" class="account-tabs" @tab-change="loadUsers">
      <el-tab-pane label="普通用户" name="USER" />
      <el-tab-pane label="服务账号" name="SERVICE" />
    </el-tabs>

    <div class="list-toolbar">
      <div class="filter-controls">
        <el-input
          v-model="filters.keyword"
          clearable
          :placeholder="filters.accountType === 'SERVICE' ? '搜索名称、标识' : '搜索用户名、姓名、邮箱'"
          aria-label="搜索用户"
          class="search-input"
          @clear="loadUsers"
          @keyup.enter="loadUsers"
        />
        <el-select
          v-model="filters.spaceId"
          placeholder="全部空间"
          aria-label="空间筛选"
          data-testid="space-filter"
          class="space-select"
          @change="loadUsers"
        >
          <el-option label="全部空间" value="" />
          <el-option
            v-for="space in allSpaces"
            :key="String(space.id)"
            :label="space.name"
            :value="String(space.id)"
          />
          <el-option label="无显式空间成员关系" value="none" />
        </el-select>
        <el-select
          v-model="filters.enabled"
          placeholder="全部状态"
          aria-label="状态筛选"
          class="status-select"
          @change="loadUsers"
        >
          <el-option label="全部状态" value="" />
          <el-option label="正常" :value="true" />
          <el-option label="已停用" :value="false" />
        </el-select>
        <el-button :loading="loading" @click="loadUsers">查询</el-button>
      </div>
      <span class="user-count">共 {{ displayedUsers.length }} 个账号</span>
    </div>

    <el-alert
      v-if="loadError"
      :title="loadError"
      type="error"
      :closable="false"
      show-icon
      class="load-alert"
    >
      <el-button text type="primary" @click="loadUsers">重试</el-button>
    </el-alert>

    <el-table
      v-else
      :key="filters.accountType"
      v-loading="loading"
      :data="displayedUsers"
      border
      empty-text="没有匹配的账号"
      style="width: 100%"
    >
      <template v-if="filters.accountType === 'SERVICE'">
        <el-table-column label="名称" min-width="160">
          <template #default="{ row }">
            <div class="cell-ellipsis" :title="row.nickname || ''">{{ row.nickname || '-' }}</div>
            <div class="sub-cell cell-ellipsis" :title="row.username || ''">{{ row.username }}</div>
          </template>
        </el-table-column>
        <el-table-column label="用途" min-width="160" show-overflow-tooltip>
          <template #default="{ row }">{{ row.description || '-' }}</template>
        </el-table-column>
        <el-table-column label="工具权限" min-width="120">
          <template #default="{ row }">
            <el-button text size="small" class="tools-cell" :data-testid="`mcp-tools-${row.id}`" @click="openTools(row)">
              <el-tag :type="toolsLabel(row.mcpTools, mcpCatalog).type" size="small">{{ toolsLabel(row.mcpTools, mcpCatalog).text }}</el-tag>
            </el-button>
          </template>
        </el-table-column>
        <el-table-column label="有效 Token" min-width="160">
          <template #default="{ row }">
            <div>{{ row.activeTokenCount || 0 }} 个</div>
            <div class="sub-cell" :title="formatDateTimeFull(row.lastTokenUsedAt)">最近使用 {{ formatDateTime(row.lastTokenUsedAt) }}</div>
          </template>
        </el-table-column>
      </template>
      <template v-else>
        <el-table-column prop="username" label="账号标识" min-width="130" show-overflow-tooltip />
        <el-table-column label="姓名" min-width="120">
          <template #default="{ row }">
            <div class="name-cell">
              <span class="cell-ellipsis" :title="row.nickname || row.name || ''">{{ row.nickname || row.name || '-' }}</span>
              <el-tag v-if="isSelf(row)" size="small" type="info" class="self-tag">当前登录</el-tag>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="平台角色" width="90">
          <template #default="{ row }">
            <el-tag :type="row.role === 'admin' ? 'warning' : 'info'" size="small">
              {{ row.role === 'admin' ? '管理员' : '普通用户' }}
            </el-tag>
          </template>
        </el-table-column>
      </template>
      <el-table-column label="所在空间" min-width="210">
        <template #default="{ row }">
          <button type="button" class="spaces-cell" :data-testid="`spaces-${row.id}`" @click="openSpaces(row)">
            <template v-if="row.spaces?.length">
              <el-tag
                v-for="s in row.spaces"
                :key="s.spaceId"
                size="small"
                type="info"
                class="space-tag"
              >
                {{ s.spaceName }} · {{ formatSpaceRole(s.role) }}
              </el-tag>
              <span v-if="row.publicSpaceCount > 0" class="sub-cell">
                + {{ row.publicSpaceCount }} 个公开空间
              </span>
            </template>
            <span v-else-if="row.publicSpaceCount > 0" class="sub-cell">
              仅公开空间（{{ row.publicSpaceCount }} 个）
            </span>
            <span v-else class="sub-cell">未加入空间</span>
          </button>
        </template>
      </el-table-column>
      <el-table-column v-if="filters.accountType !== 'SERVICE'" label="来源" width="116">
        <template #default="{ row }">
          {{ formatUserSource(row) }}
        </template>
      </el-table-column>
      <el-table-column label="状态" width="78">
        <template #default="{ row }">
          <el-tag :type="row.enabled !== false ? 'success' : 'danger'" size="small">
            {{ row.enabled !== false ? '正常' : '已停用' }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column v-if="filters.accountType !== 'SERVICE'" label="最近登录" width="148">
        <template #default="{ row }">
          <span class="time-cell" :title="formatDateTimeFull(row.lastLoginAt)">{{ formatDateTime(row.lastLoginAt) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" fixed="right" width="160" class-name="user-actions">
        <template #default="{ row }">
          <el-button type="primary" text size="small" :data-testid="`manage-spaces-${row.id}`" @click="openSpaces(row)">空间</el-button>
          <el-button type="primary" text size="small" @click="openEdit(row)">编辑</el-button>
          <el-dropdown trigger="click" @command="command => handleMoreCommand(command, row)">
            <el-button text size="small" :data-testid="`more-actions-${row.id}`">更多</el-button>
            <template #dropdown>
              <el-dropdown-menu>
                <el-dropdown-item v-if="isService(row)" command="tokens">管理 Token</el-dropdown-item>
                <el-dropdown-item v-if="isService(row)" command="tools">工具权限</el-dropdown-item>
                <el-dropdown-item
                  v-else
                  command="resetPassword"
                  :disabled="!isLocalUser(row)"
                  :title="!isLocalUser(row) ? '非本地账号不支持设置本地密码' : ''"
                >
                  重置密码
                </el-dropdown-item>
                <el-dropdown-item
                  command="toggleEnabled"
                  :disabled="saving || (row.enabled !== false && !!getProtectionReason(row, 'disable'))"
                  :title="row.enabled !== false ? getProtectionReason(row, 'disable') : ''"
                >
                  {{ row.enabled !== false ? '停用' : '启用' }}
                </el-dropdown-item>
                <el-dropdown-item
                  command="delete"
                  divided
                  :disabled="saving || !!getProtectionReason(row, 'delete')"
                  :title="getProtectionReason(row, 'delete')"
                >
                  <span class="danger-action">删除</span>
                </el-dropdown-item>
              </el-dropdown-menu>
            </template>
          </el-dropdown>
        </template>
      </el-table-column>
    </el-table>

    <el-dialog
      v-model="dialogVisible"
      :title="`${isEdit ? '编辑' : '新增'}${form.accountType === 'SERVICE' ? '服务账号' : '普通用户'}`"
      width="480px"
      @closed="clearDialogState"
    >
      <el-form ref="formRef" :model="form" label-width="100px" @submit.prevent="submitUser">
        <p v-if="!isEdit" class="account-type-hint">{{ form.accountType === 'SERVICE' ? '供 DataAgent 等应用通过 Token 调用，不能登录平台。' : '供人员登录平台，使用用户名和密码。' }}</p>
        <el-form-item v-if="form.accountType !== 'SERVICE'" label="用户名" required>
          <el-input
            v-model="form.username"
            :disabled="isEdit"
            autocomplete="off"
            placeholder="用于登录平台，创建后不可修改"
            aria-label="平台用户名"
          />
        </el-form-item>
        <el-form-item :label="form.accountType === 'SERVICE' ? '账号名称' : '姓名'" required>
          <el-input
            v-model="form.nickname"
            :placeholder="form.accountType === 'SERVICE' ? '例如：智能问数服务' : '请输入姓名或昵称'"
            :aria-label="form.accountType === 'SERVICE' ? '账号名称' : '姓名'"
          />
        </el-form-item>
        <el-form-item v-if="form.accountType === 'SERVICE'" label="用途">
          <el-input v-model="form.description" type="textarea" :rows="2" maxlength="500" show-word-limit placeholder="例如：DataAgent 访问生产数据" aria-label="服务账号用途" />
        </el-form-item>
        <el-form-item v-if="form.accountType !== 'SERVICE'" label="邮箱">
          <el-input
            v-model="form.email"
            placeholder="选填，例如 user@example.com"
            aria-label="邮箱"
          />
        </el-form-item>
        <el-form-item v-if="form.accountType !== 'SERVICE'" label="平台角色">
          <el-select
            v-model="form.role"
            :disabled="isEdit && !!getProtectionReason(editingUser, 'demote')"
            style="width: 100%"
            aria-label="平台角色"
          >
            <el-option label="普通用户" value="user" />
            <el-option label="管理员" value="admin" />
          </el-select>
          <div v-if="isEdit && getProtectionReason(editingUser, 'demote')" class="field-hint">
            {{ getProtectionReason(editingUser, 'demote') }}
          </div>
        </el-form-item>
        <el-form-item v-if="!isEdit && form.accountType !== 'SERVICE'" label="初始登录密码" required>
          <el-input
            v-model="form.password"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="至少 8 位，最多 72 字节初始登录密码"
            aria-label="初始登录密码"
          />
        </el-form-item>
        <el-form-item v-if="!isEdit" label="状态">
          <el-switch
            v-model="form.enabled"
            active-text="启用"
            inactive-text="停用"
          />
        </el-form-item>
      </el-form>
      <p v-if="formError" role="alert" class="form-error">{{ formError }}</p>
      <template #footer>
        <el-button :disabled="saving" @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" :disabled="saving" @click="submitUser">
          {{ isEdit ? '保存' : '创建账号' }}
        </el-button>
      </template>
    </el-dialog>

    <ServiceAccountTokens
      v-model="tokensVisible"
      :account="tokenTarget"
      show-access-link
      @configure-access="configureSpacesFromTokens"
    />
    <ServiceAccountTools v-model="toolsVisible" :account="toolsTarget" @saved="loadUsers" />
    <UserSpacesDrawer
      v-model="spacesVisible"
      :account="spacesTarget"
      :all-spaces="allSpaces"
      @changed="loadUsers"
    />

    <el-dialog
      v-model="resetDialogVisible"
      title="重置登录密码"
      width="440px"
      @closed="clearResetState"
    >
      <div v-if="resetTarget" class="dialog-context">
        为用户 <strong>{{ resetTarget.nickname || resetTarget.username }}</strong>（{{ resetTarget.username }}）设置新密码。重置后其现有会话将立即失效。
      </div>
      <el-form label-width="96px" @submit.prevent="submitResetPassword">
        <el-form-item label="新密码" required>
          <el-input
            v-model="resetForm.password"
            type="password"
            show-password
            autocomplete="new-password"
            placeholder="请输入 至少 8 位，最多 72 字节新密码"
            aria-label="重置新密码"
          />
        </el-form-item>
      </el-form>
      <p v-if="resetError" role="alert" class="form-error">{{ resetError }}</p>
      <template #footer>
        <el-button :disabled="resetting" @click="resetDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="resetting" :disabled="resetting" @click="submitResetPassword">
          确认重置
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { getActivePinia } from 'pinia'
import { ElMessage, ElMessageBox } from 'element-plus'
import { Plus } from '@element-plus/icons-vue'
import dayjs from 'dayjs'
import { usersApi } from '@/api/users'
import ServiceAccountTokens from './components/ServiceAccountTokens.vue'
import ServiceAccountTools from './components/ServiceAccountTools.vue'
import { toolsLabel } from './mcpTools'
import UserSpacesDrawer from './components/UserSpacesDrawer.vue'
import { useAuthStore } from '@/stores/auth'
import { spaceShortRoles, useSpaceStore } from '@/stores/spaces'
import { validateNewUserDraft, validatePasswordBytes } from '@/utils/userValidation'

const pinia = getActivePinia()
const authStore = pinia ? useAuthStore() : { currentUser: null, isAdmin: true }
const spacesStore = pinia ? useSpaceStore() : null

const loading = ref(false)
const saving = ref(false)
const resetting = ref(false)
const loadError = ref('')
const users = ref([])
const allSpaces = ref([])

const filters = reactive({
  keyword: '',
  enabled: '',
  accountType: 'USER',
  spaceId: ''
})

const dialogVisible = ref(false)
const isEdit = ref(false)
const editingUser = ref(null)
const formRef = ref(null)
const formError = ref('')
const form = reactive({
  accountType: 'USER',
  description: '',
  username: '',
  nickname: '',
  email: '',
  role: 'user',
  password: '',
  enabled: true
})

const resetDialogVisible = ref(false)
const resetTarget = ref(null)
const resetError = ref('')
const resetForm = reactive({
  password: ''
})

const tokensVisible = ref(false)
const tokenTarget = ref(null)
const isService = user => user?.accountType === 'SERVICE'
function openTokens(row) { tokenTarget.value = row; tokensVisible.value = true }
const toolsVisible = ref(false)
const toolsTarget = ref(null)
const mcpCatalog = ref([])
function openTools(row) { toolsTarget.value = row; toolsVisible.value = true }
async function loadMcpCatalog() {
  if (mcpCatalog.value.length) return
  try { mcpCatalog.value = (await usersApi.mcpToolCatalog()) || [] } catch { /* 列表照常显示，标签只显示数量 */ }
}
watch(() => filters.accountType, type => { if (type === 'SERVICE') loadMcpCatalog() }, { immediate: true })

const spacesVisible = ref(false)
const spacesTarget = ref(null)
function openSpaces(row) { spacesTarget.value = row; spacesVisible.value = true }
function configureSpacesFromTokens(account) { tokensVisible.value = false; openSpaces(account) }

const SOURCE_LABELS = {
  LOCAL: '本地',
  SSO: 'SSO',
  MCP: '智能体自动创建'
}

const formatSpaceRole = (role) => spaceShortRoles[role] || role || ''

const formatUserSource = (user) => {
  if (user?.source && SOURCE_LABELS[user.source]) return SOURCE_LABELS[user.source]
  const raw = String(user?.authSource || '').trim().toLowerCase()
  if (!raw || raw === 'local') return '本地'
  if (raw === 'mcp') return '智能体自动创建'
  return 'SSO'
}

const isLocalUser = (user) => {
  if (user?.source) return user.source === 'LOCAL'
  return !user?.authSource || String(user.authSource).toLowerCase() === 'local'
}

const isSelf = (user) => {
  if (!user || !authStore.currentUser) return false
  if (user.id !== undefined && authStore.currentUser.id !== undefined) {
    return String(user.id) === String(authStore.currentUser.id)
  }
  return Boolean(user.username && user.username === authStore.currentUser.username)
}

const enabledAdminCount = computed(() =>
  users.value.filter((u) => u.role === 'admin' && u.enabled !== false).length
)

const isLastEnabledAdmin = (user) =>
  Boolean(
    user &&
    user.role === 'admin' &&
    user.enabled !== false &&
    !filters.keyword &&
    filters.enabled === '' &&
    !filters.spaceId &&
    filters.accountType !== 'SERVICE' &&
    enabledAdminCount.value <= 1
  )

const getProtectionReason = (user, action) => {
  if (!user) return ''
  if (isSelf(user)) {
    if (action === 'disable') return '不能停用当前登录账号'
    if (action === 'delete') return '不能删除当前登录账号'
    if (action === 'demote') return '不能降级当前登录管理员角色'
  }
  if (isLastEnabledAdmin(user)) {
    if (action === 'disable') return '不能停用最后一个启用中的管理员'
    if (action === 'delete') return '不能删除最后一个启用中的管理员'
    if (action === 'demote') return '不能移除最后一个启用中的管理员'
  }
  return ''
}

const displayedUsers = computed(() => {
  const kw = String(filters.keyword ?? '').trim().toLowerCase()
  return users.value.filter((user) => {
    if (filters.accountType && (user.accountType || 'USER') !== filters.accountType) return false
    if (filters.enabled !== '' && Boolean(user.enabled !== false) !== Boolean(filters.enabled)) {
      return false
    }
    if (!kw) return true
    const haystack = [user.username, user.nickname, user.name, user.email]
      .filter(Boolean)
      .join(' ')
      .toLowerCase()
    return haystack.includes(kw)
  })
})

const formatDateTime = (value) => {
  if (!value) return '-'
  return dayjs(value).format('YYYY-MM-DD HH:mm')
}

const formatDateTimeFull = (value) => {
  if (!value) return ''
  return dayjs(value).format('YYYY-MM-DD HH:mm:ss')
}

function handleMoreCommand(command, row) {
  if (command === 'tokens') openTokens(row)
  else if (command === 'tools') openTools(row)
  else if (command === 'resetPassword') openResetPassword(row)
  else if (command === 'toggleEnabled') handleToggleEnabled(row)
  else if (command === 'delete') handleDelete(row)
}

async function loadAllSpaces() {
  if (!spacesStore) return
  try {
    const rows = await spacesStore.manageable()
    allSpaces.value = Array.isArray(rows) ? rows : []
  } catch {
    allSpaces.value = []
  }
}

let loadSeq = 0
async function loadUsers() {
  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  try {
    const res = await usersApi.list({
      keyword: filters.keyword?.trim() || '',
      enabled: filters.enabled,
      accountType: filters.accountType,
      spaceId: filters.spaceId
    })
    if (seq !== loadSeq) return
    users.value = Array.isArray(res) ? res : []
  } catch (error) {
    if (seq !== loadSeq) return
    loadError.value = error?.message || '加载用户列表失败'
  } finally {
    if (seq === loadSeq) {
      loading.value = false
    }
  }
}

function clearDialogState() {
  form.password = ''
  formError.value = ''
}

function openCreate(accountType = filters.accountType) {
  isEdit.value = false
  editingUser.value = null
  form.accountType = accountType
  form.description = ''
  form.username = ''
  form.nickname = ''
  form.email = ''
  form.role = 'user'
  form.password = ''
  form.enabled = true
  formError.value = ''
  dialogVisible.value = true
}

function openEdit(row) {
  isEdit.value = true
  editingUser.value = row
  form.accountType = row.accountType || 'USER'
  form.description = row.description || ''
  form.username = row.username || ''
  form.nickname = row.nickname || row.name || ''
  form.email = row.email || ''
  form.role = row.role || 'user'
  form.password = ''
  form.enabled = row.enabled !== false
  formError.value = ''
  dialogVisible.value = true
}

async function submitUser() {
  if (saving.value) return
  formError.value = ''

  if (form.accountType === 'SERVICE') {
    const name = form.nickname.trim()
    if (!name || name.length > 100) { formError.value = '账号名称不能为空且最多100字'; return }
    if (form.description.length > 500) { formError.value = '用途最多500字'; return }
    saving.value = true
    try {
      const payload = isEdit.value
        ? { nickname: name, description: form.description.trim() }
        : { accountType: 'SERVICE', nickname: name, description: form.description.trim(), enabled: form.enabled }
      const account = isEdit.value
        ? await usersApi.update(editingUser.value.id, payload)
        : await usersApi.create(payload)
      dialogVisible.value = false
      ElMessage.success(isEdit.value ? '账号资料已更新' : '服务账号已创建')
      if (!isEdit.value && account?.id) openTokens(account)
      await loadUsers()
    } catch (error) { formError.value = error?.message || '保存服务账号失败' }
    finally { saving.value = false }
    return
  }

  if (isEdit.value) {
    const nickname = String(form.nickname ?? '').trim()
    const email = String(form.email ?? '').trim()
    if (!nickname) {
      formError.value = '请输入姓名'
      return
    }
    if (nickname.length > 128) {
      formError.value = '姓名不能超过128字'
      return
    }
    if (email && (email.length > 128 || !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email))) {
      formError.value = '请输入有效的邮箱地址'
      return
    }
    const originalRole = editingUser.value?.role || 'user'
    const roleChanged = form.role !== originalRole
    if (roleChanged && form.role !== 'admin' && originalRole === 'admin' && getProtectionReason(editingUser.value, 'demote')) {
      formError.value = getProtectionReason(editingUser.value, 'demote')
      return
    }

    saving.value = true
    try {
      const payload = { nickname, email }
      if (roleChanged) payload.role = form.role
      await usersApi.update(editingUser.value.id, payload)
      dialogVisible.value = false
      ElMessage.success('用户资料已更新')
      await loadUsers()
    } catch (error) {
      formError.value = error?.message || '更新用户失败'
    } finally {
      saving.value = false
    }
    return
  }

  const check = validateNewUserDraft(form, users.value)
  if (!check.valid) {
    formError.value = check.message
    return
  }

  saving.value = true
  try {
    const created = await usersApi.create({
      accountType: 'USER',
      username: form.username.trim(),
      nickname: form.nickname.trim(),
      email: form.email.trim(),
      password: form.password,
      role: form.role,
      enabled: form.enabled
    })
    form.password = ''
    dialogVisible.value = false
    ElMessage.success('用户已创建，可在此分配空间')
    await loadUsers()
    if (created?.id !== undefined) openSpaces(created)
  } catch (error) {
    formError.value = error?.message || '创建用户失败'
  } finally {
    saving.value = false
  }
}

async function handleToggleEnabled(row) {
  if (saving.value) return
  const targetEnabled = row.enabled === false
  if (!targetEnabled) {
    const reason = getProtectionReason(row, 'disable')
    if (reason) {
      ElMessage.warning(reason)
      return
    }
    try {
      await ElMessageBox.confirm(
        `确认停用「${row.nickname || row.username}」？停用后该账号无法登录或调用 Token。`,
        '停用账号',
        { type: 'warning', confirmButtonText: '确认停用', cancelButtonText: '取消' }
      )
    } catch {
      return
    }
  }
  saving.value = true
  try {
    await usersApi.update(row.id, { enabled: targetEnabled })
    ElMessage.success(targetEnabled ? '已启用账号' : '账号已停用')
    await loadUsers()
  } finally {
    saving.value = false
  }
}

function clearResetState() {
  resetForm.password = ''
  resetError.value = ''
}

function openResetPassword(row) {
  if (isService(row)) { ElMessage.warning('服务账号请管理 Token'); return }
  if (!isLocalUser(row)) {
    ElMessage.warning('非本地账号不支持设置本地密码')
    return
  }
  resetTarget.value = row
  resetForm.password = ''
  resetError.value = ''
  resetDialogVisible.value = true
}

async function submitResetPassword() {
  if (resetting.value || !resetTarget.value) return
  resetError.value = ''
  const check = validatePasswordBytes(resetForm.password, '新密码')
  if (!check.valid) {
    resetError.value = check.message
    return
  }

  resetting.value = true
  try {
    await usersApi.resetPassword(resetTarget.value.id, {
      password: resetForm.password
    })
    resetForm.password = ''
    resetDialogVisible.value = false
    ElMessage.success('密码已重置')
  } catch (error) {
    resetError.value = error?.message || '重置密码失败'
  } finally {
    resetting.value = false
  }
}

async function handleDelete(row) {
  const reason = getProtectionReason(row, 'delete')
  if (reason) {
    ElMessage.warning(reason)
    return
  }
  try {
    await ElMessageBox.confirm(
      `确认删除「${row.nickname || row.username}」？删除后该账号将无法使用平台。`,
      '删除账号',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  saving.value = true
  try {
    await usersApi.remove(row.id)
    ElMessage.success('账号已删除')
    await loadUsers()
  } finally {
    saving.value = false
  }
}

onMounted(() => {
  void loadAllSpaces()
  void loadUsers()
})
</script>

<style scoped>
.account-tabs { margin-bottom: 8px; }
.sub-cell { color: var(--el-text-color-secondary); font-size: 12px; }
.name-cell { display: flex; align-items: center; gap: 6px; min-width: 0; }
.cell-ellipsis { min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.time-cell { white-space: nowrap; }
.danger-action { color: var(--el-color-danger); }
.spaces-cell { all: unset; cursor: pointer; display: flex; flex-wrap: wrap; align-items: center; gap: 4px 6px; }
.spaces-cell:focus-visible { outline: 2px solid var(--el-color-primary); outline-offset: 2px; }
.space-tag { max-width: 100%; }
.account-type-hint { margin: 0 0 18px 100px; color: var(--el-text-color-secondary); line-height: 1.6; font-size: 12px; }
.user-management-page {
  min-width: 0;
}

.page-heading-bar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 16px;
}

.sub-title {
  display: block;
  margin-top: 4px;
  color: #6b7280;
  font-size: 13px;
}

:deep(.user-actions .cell) {
  display: flex;
  align-items: center;
  white-space: nowrap;
}

:deep(.user-actions .el-button + .el-button),
:deep(.user-actions .el-button + .el-dropdown) {
  margin-left: 2px;
}

.list-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 16px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}

.filter-controls {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}

.search-input {
  width: 240px;
}

.space-select {
  width: 200px;
}

.status-select {
  width: 140px;
}

.user-count {
  font-size: 12px;
  color: #667085;
}

.load-alert {
  margin-bottom: 14px;
}

.self-tag {
  margin-left: 6px;
}

.dialog-context {
  margin-bottom: 14px;
  font-size: 13px;
  color: var(--el-text-color-regular);
  line-height: 1.6;
}

.field-hint {
  margin-top: 4px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.form-error {
  margin: 8px 0 0;
  color: var(--el-color-danger);
  font-size: 13px;
}
</style>
