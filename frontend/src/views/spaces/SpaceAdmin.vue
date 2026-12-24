<template>
  <component :is="inline && space?.id ? 'div' : ElDialog" v-bind="containerProps">
    <el-form v-if="!space?.id" label-width="120px" @submit.prevent="create">
      <el-form-item label="空间名称" required>
        <el-input v-model.trim="name" maxlength="100" placeholder="请输入空间名称" />
      </el-form-item>
      <el-form-item label="调度环境" required>
        <el-select v-model="configId" placeholder="选择启用的 Dolphin 环境" style="width: 100%">
          <el-option v-for="c in configs" :key="c.id" :value="c.id" :label="c.configName" />
        </el-select>
        <div v-if="configsLoaded && !configs.length" class="form-hint form-hint--warning" data-testid="no-dolphin-env-hint">
          暂无启用的调度环境，请先在平台设置 → 调度引擎中配置
        </div>
      </el-form-item>
      <el-form-item label="其他空间管理员">
        <el-select v-model="subject" value-key="id" filterable clearable placeholder="可选，创建后也可指定" style="width: 100%">
          <el-option v-for="user in users" :key="user.id" :value="user" :label="label(user)" />
        </el-select>
        <div class="form-hint">创建者自动成为空间管理员</div>
      </el-form-item>
      <el-form-item label="公开访问">
        <div class="public-access-field">
          <el-checkbox v-model="allUsersReadOnly">允许所有用户只读访问</el-checkbox>
          <div class="form-hint">勾选后，所有用户均可只读访问此空间</div>
        </div>
      </el-form-item>
    </el-form>
    <template v-else>
      <div v-if="inline" class="space-name" data-testid="space-name-edit">
        <span class="field-label">空间名称</span>
        <el-input v-model.trim="spaceName" maxlength="100" style="width: 240px" />
        <el-button :disabled="busy || !spaceName || spaceName === space.name" @click="saveName">保存</el-button>
        <span v-if="spaceInfo?.projectName" class="field-hint">调度项目 {{ spaceInfo.projectName }}（不随空间名称改变）</span>
      </div>
      <div class="add">
        <el-select v-model="subject" value-key="id" filterable placeholder="选择成员或所有用户">
          <el-option v-for="user in available" :key="user.id" :value="user" :label="label(user)" />
        </el-select>
        <span v-if="subject?.accountType === 'ALL'">只读</span>
        <el-select v-else v-model="role" aria-label="新增成员角色">
          <el-option v-for="(text, key) in roles" :key="key" :value="key" :label="text" />
        </el-select>
        <el-button type="primary" :disabled="busy || !subject" @click="add">添加</el-button>
      </div>
      <el-table :data="members" v-loading="busy" :max-height="inline ? undefined : 380">
        <el-table-column label="成员" min-width="160">
          <template #default="{ row }">{{ memberName(row) }}</template>
        </el-table-column>
        <el-table-column label="角色" width="160">
          <template #default="{ row }">
            <span v-if="row.subjectType === 'ALL'">只读</span>
            <el-select v-else :model-value="row.role" @change="value => change(row, value)">
              <el-option v-for="(text, key) in roles" :key="key" :value="key" :label="text" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column width="80">
          <template #default="{ row }">
            <el-popconfirm :title="removeTitle(row)" :width="keepsPublicReadOnly(row) ? 320 : 280" confirm-button-text="移除" cancel-button-text="取消" @confirm="change(row)">
              <template #reference><el-button link type="danger">移除</el-button></template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </template>
    <template v-if="!space?.id" #footer>
      <div class="dialog-footer">
        <el-button :disabled="busy" @click="close">取消</el-button>
        <el-button type="primary" :loading="busy" :disabled="!name || !configId" @click="create">创建空间及 Dolphin 项目</el-button>
      </div>
    </template>
  </component>
</template>
<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElDialog, ElMessage } from 'element-plus'
import { usersApi } from '@/api/users'
import { settingsApi } from '@/api/settings'
import { useAuthStore } from '@/stores/auth'
import { spaceRoles as roles, useSpaceStore } from '@/stores/spaces'
import request from '@/utils/request'
import { spaceLifecycleApi } from '@/api/spaces'

const props = defineProps({ space: Object, inline: Boolean })
const emit = defineEmits(['close', 'revoked', 'created'])
const spaces = useSpaceStore()
const auth = useAuthStore()
const name = ref(''), configId = ref(), configs = ref([]), configsLoaded = ref(false)
const users = ref([]), members = ref([]), subject = ref(), role = ref('VIEWER')
const busy = ref(false)
const spaceName = ref(props.space?.name || '')
const spaceInfo = computed(() => spaces.find(props.space?.id))
const saveName = () => run(async () => {
  await spaceLifecycleApi.rename(props.space.id, spaceName.value)
  await spaces.refresh()
  ElMessage.success('已改名')
})
const allUsersReadOnly = ref(false)
const close = () => { if (!busy.value) emit('close') }
const containerProps = computed(() => props.inline && props.space?.id
  ? { class: 'space-members-panel' }
  : {
      modelValue: true,
      title: props.space?.id ? props.space.name + ' · 成员管理' : '新建空间',
      width: 'min(640px, 94vw)',
      beforeClose: close
    })
const url = '/v1/spaces/' + props.space?.id + '/members'
const label = u => u?.accountType === 'ALL' ? '所有用户' : u && (u.accountType === 'SERVICE' ? '服务账号 · ' : '用户 · ') + (u.nickname || u.username) + ' (' + u.username + ')'
const memberName = row => label(users.value.find(u => u.id === row.subjectId)) || row.subjectType + ' #' + row.subjectId
const available = computed(() => users.value.filter(u => !members.value.some(m => m.subjectId === u.id)))
const hasPublicAccess = computed(() => members.value.some(m => m.subjectType === 'ALL'))
const keepsPublicReadOnly = row => row.subjectType === 'USER' && hasPublicAccess.value

async function run(action) {
  if (busy.value) return
  busy.value = true
  try {
    await action()
    if (props.space?.id) {
      if (auth.isAdmin || spaces.find(props.space.id)?.role === 'ADMIN') {
        members.value = await request.get(url)
      } else {
        emit('revoked')
      }
    }
  } catch {
    // request reports the server error.
  } finally { busy.value = false }
}

onMounted(() => run(async () => {
  if (props.space?.id) {
    const options = await request.get('/v1/spaces/' + props.space.id + '/member-options')
    users.value = [...options, { id: 0, accountType: 'ALL' }]
  } else {
    const [environments, accounts] = await Promise.all([
      settingsApi.listDolphinConfigs({ activeOnly: true }), usersApi.list({ enabled: true })
    ])
    configs.value = Array.isArray(environments) ? environments : []
    configsLoaded.value = true
    users.value = Array.isArray(accounts) ? accounts : []
  }
}))
const create = () => run(async () => {
  if (!name.value || !configId.value) return
  await request.post('/v1/spaces', {
    name: name.value, dolphinConfigId: configId.value, allUsersReadOnly: allUsersReadOnly.value,
    adminSubjectType: subject.value?.accountType, adminSubjectId: subject.value?.id
  })
  await spaces.refresh()
  emit('created')
  emit('close')
})
const add = () => run(async () => {
  const { accountType, id } = subject.value
  await request.post(url, { subjectType: accountType, subjectId: id, role: accountType === 'ALL' ? 'VIEWER' : role.value })
  if (accountType === 'ALL' || String(id) === String(auth.currentUser?.userId)) await spaces.refresh()
  subject.value = null
  role.value = 'VIEWER'
})
const removeTitle = row => {
  if (row.subjectType === 'ALL') {
    return `确认关闭「${props.space?.name}」的公开只读访问？通过「所有用户」访问的账号将失去这项授权。`
  }
  if (keepsPublicReadOnly(row)) {
    return `确认移除显式成员 ${memberName(row)}？「${props.space?.name}」已开启「所有用户」公开只读访问，移除后该用户仍保留只读权限；如需完全收回访问，请停用账号或关闭公开访问。`
  }
  return `确认将 ${memberName(row)} 移出「${props.space?.name}」？`
}
const change = (row, value) => run(async () => {
  const path = url + '/' + row.subjectType + '/' + row.subjectId
  if (value) {
    await request.put(path, { role: value })
  } else {
    const retainedReadOnly = keepsPublicReadOnly(row)
    const targetName = memberName(row)
    await request.delete(path)
    if (row.subjectType === 'ALL') {
      ElMessage.success(`已关闭「${props.space?.name}」的公开只读访问`)
    } else if (retainedReadOnly) {
      ElMessage.success(`已移除显式成员 ${targetName}；由于「${props.space?.name}」已开启「所有用户」，当前生效角色仍为只读`)
    } else {
      ElMessage.success(`已将 ${targetName} 移出「${props.space?.name}」`)
    }
  }
  if (row.subjectType === 'ALL' || String(row.subjectId) === String(auth.currentUser?.userId)) await spaces.refresh()
})
</script>
<style scoped>
.add { display: grid; grid-template-columns: 1fr 150px auto; gap: 8px; margin-bottom: 14px; }
.form-hint { margin-top: 4px; color: var(--el-text-color-secondary); font-size: 12px; line-height: 1.5; }
.form-hint--warning { color: var(--el-color-warning-dark-2, #b88230); }
.public-access-field { display: flex; flex-direction: column; align-items: flex-start; }
.dialog-footer { text-align: right; }
.space-name { display: flex; align-items: center; gap: 8px; margin-bottom: 16px; flex-wrap: wrap; }
.field-label { color: var(--el-text-color-regular); font-size: 13px; }
.field-hint { color: var(--el-text-color-secondary); font-size: 12px; }
</style>
