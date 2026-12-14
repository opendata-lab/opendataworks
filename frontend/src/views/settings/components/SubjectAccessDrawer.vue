<template>
  <el-drawer
    :model-value="modelValue"
    :title="`${accountName} · 数据权限`"
    size="960px"
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
    @open="load()"
  >
    <div class="access-bar">
      <span class="access-hint">
        已在 {{ grantedCount }} /
        {{ sources.length }}
        个数据源有访问权限。首次分配角色会自动创建数据库登录账号，移除会删除平台创建的账号。
      </span>
      <div class="access-actions">
        <el-button
          type="danger"
          plain
          size="small"
          data-testid="revoke-all-btn"
          :disabled="!isLoadedForAccount || !grantedCount || revoking || savingSource !== null"
          :loading="revoking"
          @click="revokeAll"
        >
          回收全部权限
        </el-button>
        <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
      </div>
    </div>

    <el-alert
      v-if="loadError"
      :title="loadError"
      type="error"
      :closable="false"
      show-icon
      class="access-alert"
    />
    <el-alert
      v-if="isLoadedForAccount && isAccountDisabled"
      type="warning"
      :closable="false"
      show-icon
      class="access-alert"
      data-testid="disabled-account-alert"
      title="账号已停用，不能分配或修改数据源角色；已有权限仍可移除或回收。"
    />
    <el-alert
      v-if="revokeFailures.length"
      type="error"
      :closable="false"
      show-icon
      class="access-alert"
      :title="`有 ${revokeFailures.length} 个数据源回收失败，其余已回收`"
    >
      <div v-for="f in revokeFailures" :key="f.sourceId">{{ f.clusterName }}：{{ f.message }}</div>
    </el-alert>

    <el-table
      v-loading="loading"
      :data="sources"
      border
      row-key="sourceId"
      empty-text="暂无支持权限管理的数据源"
    >
      <el-table-column label="数据源" min-width="150">
        <template #default="{ row }">
          <div class="source-name">{{ row.clusterName }}</div>
          <el-tag size="small" type="info">{{ row.engine }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="角色" min-width="300">
        <template #default="{ row }">
          <el-checkbox-group
            v-if="row.roles?.length"
            v-model="drafts[row.sourceId]"
            class="role-list"
          >
            <el-checkbox
              v-for="role in row.roles"
              :key="role.id"
              :value="role.id"
              :disabled="isRoleCheckboxDisabled(row, role)"
              :title="roleDisabledReason(row, role)"
              :data-testid="`role-${row.sourceId}-${role.id}`"
            >
              <span>{{ role.name }}</span>
              <el-tag
                v-if="isRoleUnavailable(role)"
                size="small"
                type="warning"
                class="role-tag"
              >
                {{ role.status === 'DRAFT' ? '草稿 · 不可分配' : `${role.status} · 不可分配` }}
              </el-tag>
              <div v-if="isRoleUnavailable(role)" class="role-reason">
                {{ roleUnavailableReason(role) }}
              </div>
              <div class="role-summary">{{ summarizeGrants(role) }}</div>
            </el-checkbox>
          </el-checkbox-group>
          <span v-else class="muted">该数据源尚无角色，请在「数据源 → 权限配置」中创建</span>
        </template>
      </el-table-column>
      <el-table-column label="数据库账号" min-width="150">
        <template #default="{ row }">
          <template v-if="row.member?.account?.username">
            <div>{{ row.member.account.username }}</div>
            <el-tag v-if="row.member.account.managed" size="small">平台自动创建</el-tag>
          </template>
          <span v-else class="muted">首次授权时自动创建</span>
        </template>
      </el-table-column>
      <el-table-column label="状态" min-width="150">
        <template #default="{ row }">
          <el-tag v-if="row.member" size="small" :type="memberStatus(row.member).tagType">
            {{ memberStatus(row.member).label }}
          </el-tag>
          <span v-else class="muted">未授权</span>
          <div v-if="row.lastFailedOperation" class="row-error">
            最近失败：{{ row.lastFailedOperation.message || row.lastFailedOperation.state }}
          </div>
          <div v-if="rowErrors[row.sourceId]" class="row-error">{{ rowErrors[row.sourceId] }}</div>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="190" fixed="right">
        <template #default="{ row }">
          <el-button
            type="primary"
            text
            size="small"
            :data-testid="`save-${row.sourceId}`"
            :disabled="!!saveBlockedReason(row)"
            :title="saveBlockedReason(row)"
            :loading="savingSource === row.sourceId && activeAction === 'save'"
            @click="save(row)"
          >
            保存
          </el-button>
          <el-button
            v-if="canShowReapply(row)"
            type="warning"
            text
            size="small"
            :data-testid="`reapply-${row.sourceId}`"
            :disabled="!!reapplyBlockedReason(row)"
            :title="reapplyBlockedReason(row)"
            :loading="savingSource === row.sourceId && activeAction === 'reapply'"
            @click="reapply(row)"
          >
            重新应用
          </el-button>
          <el-button
            v-if="row.member"
            type="danger"
            text
            size="small"
            :data-testid="`remove-${row.sourceId}`"
            :disabled="!isLoadedForAccount || savingSource !== null || revoking"
            :loading="savingSource === row.sourceId && activeAction === 'remove'"
            @click="remove(row)"
          >
            移除
          </el-button>
        </template>
      </el-table-column>
    </el-table>
  </el-drawer>
</template>

<script setup>
import { computed, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { usersApi } from '@/api/users'
import { permissionsApi } from '@/api/permissions'
import { memberStatus, summarizeGrants } from '../composables/permissions/permissionLabels'
import { revokeAllAccess, sourcesWithAccess } from '../composables/permissions/subjectAccess'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  account: { type: Object, default: null },
})
const emit = defineEmits(['update:modelValue', 'changed'])

const loading = ref(false)
const loadError = ref('')
const access = ref(null)
const drafts = reactive({})
const rowErrors = reactive({})
const savingSource = ref(null)
const activeAction = ref('')
const revoking = ref(false)
const revokeFailures = ref([])

const accountName = computed(() => props.account?.nickname || props.account?.username || '账号')
const sameAccount = (id) => props.account?.id != null && String(props.account.id) === String(id)
const isLoadedForAccount = computed(() =>
  Boolean(!loading.value && !loadError.value && access.value && sameAccount(access.value.userId))
)
const isAccountDisabled = computed(() =>
  typeof access.value?.enabled === 'boolean' ? !access.value.enabled : props.account?.enabled === false
)
const sources = computed(() => access.value?.sources || [])
const grantedCount = computed(() => sourcesWithAccess(access.value).length)

const sameIds = (a, b) =>
  a.length === b.length && a.every((id) => b.some((x) => String(x) === String(id)))

const clearMap = (target) => { for (const key of Object.keys(target)) delete target[key] }

function resetState() {
  access.value = null
  clearMap(drafts)
  clearMap(rowErrors)
  revokeFailures.value = []
  loadError.value = ''
}

const isRoleUnavailable = (role) => Boolean(role?.status && role.status !== 'ACTIVE')
const roleUnavailableReason = (role) =>
  !isRoleUnavailable(role)
    ? ''
    : role.status === 'DRAFT'
      ? '角色处于草稿状态，请先激活后再分配'
      : `角色状态为 ${role.status}，暂不可分配`

function isRoleCheckboxDisabled(row, role) {
  if (!isLoadedForAccount.value || savingSource.value !== null || revoking.value || isAccountDisabled.value) {
    return true
  }
  return isRoleUnavailable(role) && !(drafts[row.sourceId] || []).some((id) => String(id) === String(role.id))
}

function roleDisabledReason(row, role) {
  if (!isLoadedForAccount.value) return '数据权限未就绪，请先刷新'
  if (isAccountDisabled.value) return '账号已停用，不能分配或修改角色'
  return roleUnavailableReason(role)
}

let loadSeq = 0
watch(() => props.account?.id, () => {
  loadSeq += 1
  loading.value = false
  savingSource.value = null
  activeAction.value = ''
  revoking.value = false
  resetState()
})

async function load(options) {
  const opts = options && typeof options === 'object' && !('target' in options) ? options : {}
  const accountId = props.account?.id
  if (accountId == null) {
    loadSeq += 1
    loading.value = false
    resetState()
    return
  }
  const sameLoaded = access.value != null && String(access.value.userId) === String(accountId)
  const preserveDirty = Boolean(opts.preserveDirtyDrafts && sameLoaded)
  const prevPersisted = new Map(
    (sameLoaded ? access.value.sources || [] : []).map((s) => [String(s.sourceId), s.member?.roleIds || []])
  )
  if (!sameLoaded) resetState()
  else if (!opts.preserveResults) {
    clearMap(rowErrors)
    revokeFailures.value = []
  }

  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  try {
    const data = await usersApi.datasourceAccess(accountId, { errorNotification: 'silent' })
    if (seq !== loadSeq || !sameAccount(accountId)) return
    if (!data || String(data.userId) !== String(accountId)) {
      resetState()
      loadError.value = '加载的数据权限与当前账号不匹配，请重试'
      return
    }
    access.value = data
    const nextSources = data.sources || []
    const validIds = new Set(nextSources.map((s) => String(s.sourceId)))
    for (const key of Object.keys(drafts)) if (!validIds.has(String(key))) delete drafts[key]
    for (const source of nextSources) {
      const sid = String(source.sourceId)
      const serverIds = [...(source.member?.roleIds || [])]
      const shouldReset = !preserveDirty || opts.resetSourceIds?.has(sid)
      const isDirty =
        Object.prototype.hasOwnProperty.call(drafts, source.sourceId) &&
        !sameIds(drafts[source.sourceId] || [], prevPersisted.get(sid) || [])
      if (shouldReset || !isDirty) drafts[source.sourceId] = serverIds
    }
  } catch (error) {
    if (seq !== loadSeq) return
    resetState()
    loadError.value = error?.message || '加载数据权限失败'
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

function saveBlockedReason(row) {
  if (!isLoadedForAccount.value) return loading.value ? '正在加载数据权限' : '数据权限未就绪，请先刷新'
  if (savingSource.value !== null || revoking.value) return '正在执行其他操作'
  if (isAccountDisabled.value) return '账号已停用，不能分配或修改角色'
  const draft = drafts[row.sourceId] || []
  if ((row.roles || []).some((r) => isRoleUnavailable(r) && draft.some((id) => String(id) === String(r.id)))) {
    return '包含不可分配的角色，请先激活或取消勾选'
  }
  if (sameIds(draft, row.member?.roleIds || [])) return '角色未变化'
  if (!draft.length) return row.member ? '如需收回全部角色，请使用「移除」' : '请至少选择一个角色'
  return ''
}

function canShowReapply(row) {
  return row.member?.status === 'ERROR'
}

function reapplyBlockedReason(row) {
  if (!isLoadedForAccount.value) return loading.value ? '正在加载数据权限' : '数据权限未就绪，请先刷新'
  if (savingSource.value !== null || revoking.value) return '正在执行其他操作'
  if (isAccountDisabled.value) return '账号已停用，不能重新应用权限'
  const persisted = row.member?.roleIds || []
  if (!persisted.length && !row.member?.account?.username) {
    return '成员尚无已保存角色，请先选择角色后保存'
  }
  if ((row.roles || []).some((r) => isRoleUnavailable(r) && persisted.some((id) => String(id) === String(r.id)))) {
    return '包含不可分配的角色，请先激活后再重新应用'
  }
  return ''
}

async function submitRoles(row, roleIds, { action, successText, failText }) {
  const targetId = String(access.value.userId)
  const targetType = access.value.accountType
  savingSource.value = row.sourceId
  activeAction.value = action
  rowErrors[row.sourceId] = ''
  let ok = false
  try {
    await permissionsApi.assignMemberRoles(
      row.sourceId,
      targetType,
      targetId,
      { roleIds: [...roleIds], expectedRevision: row.member?.revision ?? 0 },
      { errorNotification: 'silent' }
    )
    ok = true
    ElMessage.success(successText)
    emit('changed')
  } catch (error) {
    if (sameAccount(targetId)) rowErrors[row.sourceId] = error?.message || failText
  } finally {
    if (savingSource.value === row.sourceId) {
      savingSource.value = null
      activeAction.value = ''
    }
  }
  if (sameAccount(targetId)) {
    await load({
      preserveDirtyDrafts: true,
      resetSourceIds: ok ? new Set([String(row.sourceId)]) : undefined,
      preserveResults: true,
    })
  }
}

async function save(row) {
  if (saveBlockedReason(row)) return
  await submitRoles(row, drafts[row.sourceId] || [], {
    action: 'save',
    successText: `${row.clusterName} 权限已保存`,
    failText: '保存失败',
  })
}

async function reapply(row) {
  if (!canShowReapply(row) || reapplyBlockedReason(row)) return
  const targetId = String(access.value.userId)
  try {
    await ElMessageBox.confirm(
      `按当前已保存角色重新应用「${row.clusterName}」的数据权限？`,
      '重新应用权限',
      { type: 'warning', confirmButtonText: '确认重新应用', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  if (!isLoadedForAccount.value || !sameAccount(targetId)) return
  const currentRow = sources.value.find((s) => String(s.sourceId) === String(row.sourceId))
  if (!currentRow || !canShowReapply(currentRow) || reapplyBlockedReason(currentRow)) return
  await submitRoles(currentRow, currentRow.member?.roleIds || [], {
    action: 'reapply',
    successText: `${currentRow.clusterName} 权限已重新应用`,
    failText: '重新应用失败',
  })
}

async function remove(row) {
  if (!isLoadedForAccount.value || savingSource.value !== null || revoking.value) return
  const targetId = String(access.value.userId)
  const targetType = access.value.accountType
  try {
    await ElMessageBox.confirm(
      `从「${row.clusterName}」移除该账号的全部角色，并删除平台为其创建的数据库登录账号？`,
      '移除数据源访问',
      { type: 'warning', confirmButtonText: '确认移除', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  if (!isLoadedForAccount.value || !sameAccount(targetId)) return
  savingSource.value = row.sourceId
  activeAction.value = 'remove'
  rowErrors[row.sourceId] = ''
  let removed = false
  try {
    await permissionsApi.removeMember(row.sourceId, targetType, targetId, { errorNotification: 'silent' })
    removed = true
    ElMessage.success(`已从 ${row.clusterName} 移除`)
    emit('changed')
  } catch (error) {
    if (sameAccount(targetId)) rowErrors[row.sourceId] = error?.message || '移除失败'
  } finally {
    if (savingSource.value === row.sourceId) {
      savingSource.value = null
      activeAction.value = ''
    }
  }
  if (sameAccount(targetId)) {
    await load({
      preserveDirtyDrafts: true,
      resetSourceIds: removed ? new Set([String(row.sourceId)]) : undefined,
      preserveResults: true,
    })
  }
}

async function revokeAll() {
  if (!isLoadedForAccount.value || !grantedCount.value || revoking.value || savingSource.value !== null) return
  const currentAccess = access.value
  const targetId = String(currentAccess.userId)
  try {
    await ElMessageBox.confirm(
      `回收该账号在 ${grantedCount.value} 个数据源的全部权限，并删除平台为其创建的数据库登录账号？`,
      '回收全部权限',
      { type: 'warning', confirmButtonText: '确认回收', cancelButtonText: '取消' }
    )
  } catch {
    return
  }
  if (!isLoadedForAccount.value || !sameAccount(targetId)) return
  revoking.value = true
  revokeFailures.value = []
  let failures = []
  try {
    failures = await revokeAllAccess(currentAccess)
    if (sameAccount(targetId)) revokeFailures.value = failures
    if (!failures.length) ElMessage.success('已回收全部数据源权限')
    emit('changed')
  } finally {
    revoking.value = false
  }
  if (sameAccount(targetId)) {
    const failedIds = new Set(failures.map((f) => String(f.sourceId)))
    const revokedIds = new Set(
      sourcesWithAccess(currentAccess).map((s) => String(s.sourceId)).filter((id) => !failedIds.has(id))
    )
    await load({ preserveDirtyDrafts: true, resetSourceIds: revokedIds, preserveResults: true })
  }
}

defineExpose({
  load,
  drafts,
  rowErrors,
  revokeFailures,
  access,
  save,
  reapply,
  remove,
  revokeAll,
  saveBlockedReason,
  reapplyBlockedReason,
})
</script>

<style scoped>
.access-bar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 16px;
  margin-bottom: 14px;
  flex-wrap: wrap;
}
.access-hint {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.6;
  flex: 1 1 360px;
}
.access-actions {
  display: flex;
  gap: 8px;
}
.access-alert {
  margin-bottom: 12px;
}
.source-name {
  font-weight: 500;
  margin-bottom: 4px;
}
.role-list {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
}
.role-list :deep(.el-checkbox) {
  height: auto;
  align-items: flex-start;
}
.role-tag {
  margin-left: 6px;
}
.role-reason {
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
  line-height: 1.4;
  white-space: normal;
}
.role-summary {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  line-height: 1.5;
  white-space: normal;
}
.muted {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.row-error {
  color: var(--el-color-danger);
  font-size: 12px;
  margin-top: 4px;
  line-height: 1.4;
}
</style>
