<template>
  <component :is="inline && space?.id ? 'div' : ElDialog" v-bind="containerProps">
    <el-form v-if="!space?.id" label-width="100px" @submit.prevent="create">
      <el-form-item label="空间名称"><el-input v-model.trim="name" maxlength="100" /></el-form-item>
      <el-form-item label="调度环境">
        <el-select v-model="configId" placeholder="选择启用的 Dolphin 环境">
          <el-option v-for="c in configs" :key="c.id" :value="c.id" :label="c.configName" />
        </el-select>
      </el-form-item>
      <el-form-item label="空间管理员">
        <el-select v-model="subject" value-key="id" filterable clearable placeholder="可选，创建后也可指定">
          <el-option v-for="user in users" :key="user.id" :value="user" :label="label(user)" />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-checkbox v-model="allUsersReadOnly">允许所有用户只读访问</el-checkbox>
        <div>你将自动成为空间管理员。</div>
      </el-form-item>
      <el-form-item><el-button type="primary" native-type="submit" :loading="busy" :disabled="!name || !configId">创建空间及 Dolphin 项目</el-button></el-form-item>
    </el-form>
    <template v-else>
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
          <template #default="{ row }">{{ label(users.find(u => u.id === row.subjectId)) || row.subjectType + ' #' + row.subjectId }}</template>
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
            <el-popconfirm :title="removeTitle(row)" :width="280" confirm-button-text="移除" cancel-button-text="取消" @confirm="change(row)">
              <template #reference><el-button link type="danger">移除</el-button></template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </template>
  </component>
</template>
<script setup>
import { computed, onMounted, ref } from 'vue'
import { ElDialog } from 'element-plus'
import { usersApi } from '@/api/users'
import { settingsApi } from '@/api/settings'
import { useAuthStore } from '@/stores/auth'
import { spaceRoles as roles, useSpaceStore } from '@/stores/spaces'
import request from '@/utils/request'

const props = defineProps({ space: Object, inline: Boolean })
const emit = defineEmits(['close', 'revoked', 'created'])
const spaces = useSpaceStore()
const auth = useAuthStore()
const name = ref(''), configId = ref(), configs = ref([])
const users = ref([]), members = ref([]), subject = ref(), role = ref('VIEWER')
const busy = ref(false)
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
const available = computed(() => users.value.filter(u => !members.value.some(m => m.subjectId === u.id)))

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
    configs.value = environments
    users.value = accounts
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
const removeTitle = row => row.subjectType === 'ALL'
  ? `确认关闭「${props.space?.name}」的公开只读访问？通过「所有用户」访问的账号将失去这项授权。`
  : `确认将 ${label(users.value.find(u => u.id === row.subjectId)) || row.subjectType + ' #' + row.subjectId} 移出「${props.space?.name}」？`
const change = (row, value) => run(async () => {
  const path = url + '/' + row.subjectType + '/' + row.subjectId
  if (value) await request.put(path, { role: value })
  else await request.delete(path)
  if (row.subjectType === 'ALL' || String(row.subjectId) === String(auth.currentUser?.userId)) await spaces.refresh()
})
</script>
<style scoped>
.add { display: grid; grid-template-columns: 1fr 150px auto; gap: 8px; margin-bottom: 14px; }
</style>
