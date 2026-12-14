<template>
  <article v-loading="loading" class="my-access">
    <el-alert v-if="error" :title="error" type="error" :closable="false" show-icon class="access-alert" />
    <el-descriptions v-if="data" :column="2" border>
      <el-descriptions-item label="当前账号">{{ displayAccount }}</el-descriptions-item>
      <el-descriptions-item label="平台角色">
        <el-tag size="small" :type="data.role === 'admin' ? 'warning' : 'info'">
          {{ data.role === 'admin' ? '管理员' : '普通用户' }}
        </el-tag>
      </el-descriptions-item>
    </el-descriptions>

    <section class="sources-section">
      <div class="section-heading">
        <div>
          <h3>数据源权限</h3>
          <p class="hint">展示您本人在各数据源的角色及个人数据库账号映射状态；如需调整请联系管理员。</p>
        </div>
        <el-button size="small" :loading="loading" @click="load">刷新</el-button>
      </div>
      <el-table :data="data?.sources || []" border empty-text="暂无支持权限管理的数据源">
        <el-table-column label="数据源" min-width="180">
          <template #default="{ row }">
            <span class="source-name">{{ row.clusterName }}</span>
            <el-tag size="small" type="info" class="engine-tag">{{ row.engine }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column label="角色" min-width="220">
          <template #default="{ row }">
            <div v-if="row.roles?.length" class="role-tags">
              <el-tag v-for="role in row.roles" :key="role.id" size="small" effect="plain">{{ role.name }}</el-tag>
            </div>
            <span v-else class="muted">未分配</span>
          </template>
        </el-table-column>
        <el-table-column label="个人数据库账号状态" width="160">
          <template #default="{ row }">
            <el-tag size="small" :type="statusMeta(row.accountStatus).type">{{ statusMeta(row.accountStatus).label }}</el-tag>
          </template>
        </el-table-column>
      </el-table>
    </section>
  </article>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { usersApi } from '@/api/users'

const STATUS_MAP = {
  READY: { label: '正常', type: 'success' },
  ERROR: { label: '异常', type: 'danger' },
  UNCONFIGURED: { label: '未配置', type: 'info' },
}
const loading = ref(false), error = ref(''), data = ref(null)
const displayAccount = computed(() => {
  if (!data.value) return '—'
  const { nickname, username } = data.value
  return nickname && nickname !== username ? `${nickname}（${username}）` : username || '—'
})
const statusMeta = (status) => STATUS_MAP[status] || STATUS_MAP.UNCONFIGURED

async function load() {
  loading.value = true
  error.value = ''
  try {
    data.value = await usersApi.myDatasourceAccess({ errorNotification: 'silent' })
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
.sources-section { margin-top: 24px; }
.section-heading { display: flex; justify-content: space-between; align-items: flex-start; gap: 12px; margin-bottom: 12px; }
h3 { margin: 0; font-size: 16px; }
.hint { margin: 4px 0 0; font-size: 12px; color: var(--odw-text-secondary); }
.source-name { font-weight: 500; }
.engine-tag { margin-left: 8px; }
.role-tags { display: flex; flex-wrap: wrap; gap: 6px; }
.muted { font-size: 12px; color: var(--odw-text-secondary); }
</style>
