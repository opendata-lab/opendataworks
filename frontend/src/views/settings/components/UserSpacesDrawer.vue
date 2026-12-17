<template>
  <el-drawer
    :model-value="modelValue"
    :title="`${accountName} · 空间`"
    size="620px"
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
    @open="load()"
  >
    <div class="drawer-bar">
      <span class="drawer-hint">管理该账号的项目空间成员关系与角色；通过「所有用户」获得的公开空间只读访问可一键转为显式成员。</span>
      <el-button size="small" :loading="loading" @click="load()">刷新</el-button>
    </div>

    <el-alert
      v-if="loadError"
      :title="loadError"
      type="error"
      :closable="false"
      show-icon
      class="drawer-alert"
    />
    <el-alert
      v-if="isAccountDisabled"
      type="warning"
      :closable="false"
      show-icon
      class="drawer-alert"
      data-testid="disabled-account-alert"
      title="账号已停用，不能加入空间或调整角色；已有显式成员关系仍可移出。"
    />

    <el-table
      v-loading="loading"
      :data="memberships"
      border
      row-key="spaceId"
      :row-class-name="rowClassName"
      empty-text="暂未加入任何空间"
    >
      <el-table-column label="空间" min-width="200">
        <template #default="{ row }">
          <span class="space-name">{{ row.spaceName }}</span>
          <span v-if="row.via === 'ALL'" class="public-badge">公开空间</span>
        </template>
      </el-table-column>
      <el-table-column label="角色" width="150">
        <template #default="{ row }">
          <el-select
            v-if="row.via === 'MEMBER'"
            :model-value="row.role"
            size="small"
            :disabled="busy || isAccountDisabled"
            :data-testid="`space-role-${row.spaceId}`"
            aria-label="空间角色"
            @change="role => updateRole(row, role)"
          >
            <el-option v-for="(label, key) in roleOptions" :key="key" :value="key" :label="label" />
          </el-select>
          <span v-else class="public-role" :data-testid="`space-role-${row.spaceId}`">只读</span>
        </template>
      </el-table-column>
      <el-table-column label="操作" width="100" fixed="right">
        <template #default="{ row }">
          <el-popconfirm
            v-if="row.via === 'MEMBER'"
            :title="removeConfirmTitle(row)"
            :width="keepsPublicReadOnly(row) ? 320 : 260"
            confirm-button-text="移出"
            cancel-button-text="取消"
            @confirm="removeMember(row)"
          >
            <template #reference>
              <el-button
                type="danger"
                link
                size="small"
                :disabled="busy"
                :data-testid="`remove-space-${row.spaceId}`"
              >
                移出
              </el-button>
            </template>
          </el-popconfirm>
          <el-button
            v-else
            type="primary"
            link
            size="small"
            :disabled="busy || isAccountDisabled"
            :data-testid="`promote-space-${row.spaceId}`"
            @click="promoteToMember(row)"
          >
            设为成员
          </el-button>
        </template>
      </el-table-column>
    </el-table>

    <div class="join-space-section">
      <div class="join-space-label">加入空间</div>
      <div class="join-space-row">
        <el-select
          v-model="newSpaceId"
          filterable
          clearable
          placeholder="选择空间"
          aria-label="选择加入的空间"
          data-testid="add-space-select"
          :disabled="busy || isAccountDisabled || !availableSpaces.length"
        >
          <el-option
            v-for="item in availableSpaces"
            :key="String(item.id)"
            :value="String(item.id)"
            :label="item.name"
          />
        </el-select>
        <el-select
          v-model="newRole"
          aria-label="加入空间角色"
          data-testid="add-space-role"
          :disabled="busy || isAccountDisabled"
        >
          <el-option v-for="(label, key) in roleOptions" :key="key" :value="key" :label="label" />
        </el-select>
        <el-button
          type="primary"
          data-testid="add-space-btn"
          :loading="working"
          :disabled="busy || isAccountDisabled || !newSpaceId"
          @click="addMember"
        >
          添加
        </el-button>
      </div>
    </div>
  </el-drawer>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { getActivePinia } from 'pinia'
import { ElMessage } from 'element-plus'
import { usersApi } from '@/api/users'
import request from '@/utils/request'
import { useAuthStore } from '@/stores/auth'
import { spaceShortRoles as roleOptions, useSpaceStore } from '@/stores/spaces'

const props = defineProps({
  modelValue: { type: Boolean, default: false },
  account: { type: Object, default: null },
  allSpaces: { type: Array, default: () => [] }
})
const emit = defineEmits(['update:modelValue', 'changed'])

const pinia = getActivePinia()
const authStore = pinia ? useAuthStore() : null
const spacesStore = pinia ? useSpaceStore() : null

const loading = ref(false)
const working = ref(false)
const loadError = ref('')
const memberships = ref([])
const fetchedSpaces = ref([])
const newSpaceId = ref('')
const newRole = ref('VIEWER')

const busy = computed(() => loading.value || working.value)
const accountName = computed(() => props.account?.nickname || props.account?.username || '账号')
const accountType = computed(() => props.account?.accountType || 'USER')
const isAccountDisabled = computed(() => props.account?.enabled === false)
const sameAccount = (id) => props.account?.id != null && String(props.account.id) === String(id)

const candidateSpaces = computed(() => (props.allSpaces?.length ? props.allSpaces : fetchedSpaces.value))
const explicitSpaceIds = computed(() => new Set(
  memberships.value.filter(item => item.via === 'MEMBER').map(item => String(item.spaceId))
))
const availableSpaces = computed(() =>
  candidateSpaces.value.filter(space => !explicitSpaceIds.value.has(String(space.id)))
)

const rowClassName = ({ row }) => (row?.via === 'ALL' ? 'public-space-row' : '')

let loadSeq = 0
watch(() => props.account?.id, () => {
  loadSeq += 1
  loading.value = false
  working.value = false
  loadError.value = ''
  memberships.value = []
  newSpaceId.value = ''
  newRole.value = 'VIEWER'
})

async function load() {
  const accountId = props.account?.id
  if (accountId == null) {
    memberships.value = []
    return
  }
  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  try {
    const tasks = [usersApi.spaces(accountId, { errorNotification: 'silent' })]
    if (!props.allSpaces?.length && spacesStore) {
      tasks.push(spacesStore.manageable().catch(() => []))
    }
    const [rows, manageableRows] = await Promise.all(tasks)
    if (seq !== loadSeq || !sameAccount(accountId)) return
    memberships.value = Array.isArray(rows) ? rows : []
    if (Array.isArray(manageableRows)) fetchedSpaces.value = manageableRows
  } catch (error) {
    if (seq !== loadSeq) return
    memberships.value = []
    loadError.value = error?.message || '加载空间成员关系失败'
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

async function runWrite(action, successMessage) {
  if (busy.value || !props.account?.id) return
  const targetId = props.account.id
  working.value = true
  try {
    await action(targetId)
    if (!sameAccount(targetId)) return
    ElMessage.success(successMessage)
    emit('changed')
    if (spacesStore && String(targetId) === String(authStore?.currentUser?.userId)) {
      await spacesStore.refresh()
    }
    await load()
  } catch {
    // request interceptor notifies the server error.
  } finally {
    working.value = false
  }
}

async function addMember() {
  if (!newSpaceId.value || isAccountDisabled.value) return
  const spaceId = newSpaceId.value
  const role = newRole.value
  await runWrite(async (targetId) => {
    await request.post(`/v1/spaces/${spaceId}/members`, {
      subjectType: accountType.value,
      subjectId: targetId,
      role
    })
    newSpaceId.value = ''
    newRole.value = 'VIEWER'
  }, '已加入空间')
}

async function updateRole(row, role) {
  if (!row || row.via !== 'MEMBER' || !role || role === row.role || isAccountDisabled.value) return
  await runWrite(async (targetId) => {
    await request.put(`/v1/spaces/${row.spaceId}/members/${accountType.value}/${targetId}`, { role })
  }, `已更新「${row.spaceName}」角色`)
}

const keepsPublicReadOnly = (row) => accountType.value === 'USER' && Boolean(row?.publicReadOnly)
const removeConfirmTitle = (row) => (
  keepsPublicReadOnly(row)
    ? `确认将 ${accountName.value} 移出「${row.spaceName}」显式成员？该空间已开启「所有用户」公开只读访问，移出后仍保留只读权限；如需完全收回访问，请停用账号。`
    : `确认将 ${accountName.value} 移出「${row.spaceName}」？`
)

async function removeMember(row) {
  if (!row || row.via !== 'MEMBER') return
  const message = keepsPublicReadOnly(row)
    ? `已移出「${row.spaceName}」显式成员；因空间已开启「所有用户」，当前生效角色仍为只读`
    : `已将 ${accountName.value} 移出「${row.spaceName}」`
  await runWrite(async (targetId) => {
    await request.delete(`/v1/spaces/${row.spaceId}/members/${accountType.value}/${targetId}`)
  }, message)
}

async function promoteToMember(row) {
  if (!row || row.via !== 'ALL' || isAccountDisabled.value) return
  await runWrite(async (targetId) => {
    await request.post(`/v1/spaces/${row.spaceId}/members`, {
      subjectType: accountType.value,
      subjectId: targetId,
      role: 'VIEWER'
    })
  }, `已将账号设为「${row.spaceName}」成员`)
}

defineExpose({
  load,
  memberships,
  availableSpaces,
  newSpaceId,
  newRole,
  addMember,
  updateRole,
  removeMember,
  promoteToMember,
  removeConfirmTitle
})
</script>

<style scoped>
.drawer-bar {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 12px;
  margin-bottom: 14px;
}

.drawer-hint {
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.6;
}

.drawer-alert {
  margin-bottom: 12px;
}

.space-name {
  font-weight: 500;
}

.public-badge {
  margin-left: 8px;
  font-size: 12px;
  color: var(--el-text-color-secondary);
}

.public-role {
  color: var(--el-text-color-secondary);
  font-size: 13px;
}

:deep(.public-space-row) {
  color: var(--el-text-color-secondary);
  background-color: var(--el-fill-color-lighter);
}

.join-space-section {
  margin-top: 20px;
  padding-top: 16px;
  border-top: 1px solid var(--el-border-color-lighter);
}

.join-space-label {
  font-size: 13px;
  font-weight: 600;
  margin-bottom: 10px;
  color: var(--el-text-color-primary);
}

.join-space-row {
  display: grid;
  grid-template-columns: 1fr 120px auto;
  gap: 8px;
  align-items: center;
}
</style>
