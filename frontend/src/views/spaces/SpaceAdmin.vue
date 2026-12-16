<template>
  <el-dialog :model-value="true" :title="space.id ? space.name + ' · 管理成员' : '新建空间'"
             width="min(640px, 94vw)" :before-close="close">
    <el-form v-if="!space.id" label-width="100px" @submit.prevent="create">
      <el-form-item label="空间名称"><el-input v-model.trim="name" maxlength="100" /></el-form-item>
      <el-form-item label="调度环境">
        <el-select v-model="configId" placeholder="选择启用的 Dolphin 环境">
          <el-option v-for="c in configs" :key="c.id" :value="c.id" :label="c.configName" />
        </el-select>
      </el-form-item>
      <el-form-item><el-button type="primary" native-type="submit" :loading="busy" :disabled="!name || !configId">创建空间及 Dolphin 项目</el-button></el-form-item>
    </el-form>
    <template v-else>
      <div class="add">
        <el-select v-model="subject" value-key="id" filterable placeholder="用户或服务账号">
          <el-option v-for="user in available" :key="user.id" :value="user" :label="label(user)" />
        </el-select>
        <el-select v-model="role" aria-label="新增成员角色">
          <el-option v-for="(text, key) in roles" :key="key" :value="key" :label="text" />
        </el-select>
        <el-button type="primary" :disabled="busy || !subject" @click="add">添加</el-button>
      </div>
      <el-table :data="members" v-loading="busy" max-height="380">
        <el-table-column label="成员" min-width="160">
          <template #default="{ row }">{{ label(users.find(u => u.id === row.subjectId)) || row.subjectType + ' #' + row.subjectId }}</template>
        </el-table-column>
        <el-table-column label="角色" width="120">
          <template #default="{ row }">
            <el-select :model-value="row.role" @change="value => change(row, value)">
              <el-option v-for="(text, key) in roles" :key="key" :value="key" :label="text" />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column width="80">
          <template #default="{ row }">
            <el-popconfirm title="确认移除此成员？" @confirm="change(row)">
              <template #reference><el-button link type="danger">移除</el-button></template>
            </el-popconfirm>
          </template>
        </el-table-column>
      </el-table>
    </template>
  </el-dialog>
</template>
<script setup>
import { computed, onMounted, ref } from 'vue'
import { usersApi } from '@/api/users'
import { settingsApi } from '@/api/settings'
import { useSpaceStore } from '@/stores/spaces'
import request from '@/utils/request'

const props = defineProps({ space: Object })
const emit = defineEmits(['close'])
const spaces = useSpaceStore()
const name = ref(''), configId = ref(), configs = ref([])
const users = ref([]), members = ref([]), subject = ref(), role = ref('VIEWER')
const roles = { VIEWER: '只读', DEVELOPER: '开发' }
const busy = ref(false)
const close = () => { if (!busy.value) emit('close') }
const url = '/v1/spaces/' + props.space.id + '/members'
const label = u => u && (u.accountType === 'SERVICE' ? '服务账号 · ' : '用户 · ') + (u.nickname || u.username) + ' (' + u.username + ')'
const available = computed(() => users.value.filter(u => u.enabled && !members.value.some(m => m.subjectId === u.id)))

async function run(action) {
  if (busy.value) return
  busy.value = true
  try {
    await action()
    if (props.space.id) members.value = await request.get(url)
  } catch {
    // request reports the server error.
  } finally { busy.value = false }
}

onMounted(() => run(async () => {
  if (props.space.id) {
    users.value = (await Promise.all(['USER', 'SERVICE'].map(accountType => usersApi.list({ accountType })))).flat()
  } else configs.value = await settingsApi.listDolphinConfigs({ activeOnly: true })
}))
const create = () => run(async () => {
  if (!name.value || !configId.value) return
  await request.post('/v1/spaces', { name: name.value, dolphinConfigId: configId.value })
  await spaces.refresh()
  emit('close')
})
const add = () => run(async () => {
  await request.post(url, { subjectType: subject.value.accountType, subjectId: subject.value.id, role: role.value })
  subject.value = null
})
const change = (row, value) => run(() => {
  const path = url + '/' + row.subjectType + '/' + row.subjectId
  return value ? request.put(path, { role: value }) : request.delete(path)
})
</script>
<style scoped>
.add { display: grid; grid-template-columns: 1fr 110px auto; gap: 8px; margin-bottom: 14px; }
</style>
