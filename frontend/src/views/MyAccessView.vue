<template>
  <article v-loading="loading" class="my-access">
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon class="access-alert" />
    <el-descriptions v-if="authStore?.currentUser" :column="2" border>
      <el-descriptions-item label="当前账号">{{ displayAccount }}</el-descriptions-item>
      <el-descriptions-item label="平台角色">
        <el-tag size="small" :type="authStore.currentUser.role === 'admin' ? 'warning' : 'info'">
          {{ authStore.currentUser.role === 'admin' ? '管理员' : '普通用户' }}
        </el-tag>
      </el-descriptions-item>
    </el-descriptions>

    <section class="spaces-section">
      <div class="section-heading">
        <div>
          <h3>我的空间</h3>
          <p class="hint">这里显示您可访问的项目空间与有效角色。如需调整，请联系空间管理员。</p>
        </div>
        <el-button size="small" :loading="loading" @click="load">刷新</el-button>
      </div>
      <el-table :data="spaces" border empty-text="你还没有加入任何空间，请联系空间管理员">
        <el-table-column prop="spaceName" label="空间" min-width="200">
          <template #default="{ row }">
            <span class="space-name">{{ row.spaceName }}</span>
          </template>
        </el-table-column>
        <el-table-column label="角色" width="140">
          <template #default="{ row }">
            <el-tag size="small" :type="roleTagType(row.role)" effect="plain">
              {{ formatRole(row.role) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="加入方式" width="180">
          <template #default="{ row }">
            <span :class="{ muted: row.via === 'ALL' }">
              {{ row.via === 'ALL' ? '公开空间（所有用户）' : '空间成员' }}
            </span>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </article>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { getActivePinia } from 'pinia'
import { usersApi } from '@/api/users'
import { useAuthStore } from '@/stores/auth'
import { spaceShortRoles } from '@/stores/spaces'

const authStore = getActivePinia() ? useAuthStore() : null
const loading = ref(false)
const error = ref('')
const spaces = ref([])

const displayAccount = computed(() => {
  const user = authStore?.currentUser
  if (!user) return '—'
  const { nickname, username } = user
  return nickname && nickname !== username ? `${nickname}（${username}）` : username || '—'
})

const formatRole = (role) => spaceShortRoles[role] || role || '—'
const roleTagType = (role) => (role === 'ADMIN' ? 'warning' : role === 'DEVELOPER' ? 'primary' : 'info')

async function load() {
  loading.value = true
  error.value = ''
  try {
    const rows = await usersApi.mySpaces({ errorNotification: 'silent' })
    spaces.value = Array.isArray(rows) ? rows : []
  } catch (err) {
    error.value = err?.message || '加载我的权限失败'
  } finally {
    loading.value = false
  }
}

onMounted(load)
</script>

<style scoped>
.my-access { padding: 20px; background: var(--odw-bg-card); color: var(--odw-text-primary); }
.access-alert { margin-bottom: 16px; }
.spaces-section { margin-top: 24px; }
.section-heading { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; margin-bottom: 12px; }
h3 { margin: 0; font-size: 16px; }
.hint { margin: 4px 0 0; font-size: 12px; color: var(--odw-text-secondary); }
.space-name { font-weight: 500; }
.muted { font-size: 12px; color: var(--odw-text-secondary); }
</style>
