<template>
  <section class="space-list-page">
    <div class="toolbar">
      <el-radio-group v-if="auth.isAdmin" v-model="view" size="small" data-testid="space-view" @change="onView">
        <el-radio-button value="active">使用中</el-radio-button>
        <el-radio-button value="deleted">已删除{{ deleted.length ? `（${deleted.length}）` : '' }}</el-radio-button>
      </el-radio-group>
      <span v-else class="sub-title">管理平台项目空间，新建空间后可在「空间设置」配置成员与数据源。</span>
      <el-button v-if="auth.isAdmin && view === 'active'" type="primary" @click="creating = true">新建空间</el-button>
    </div>
    <el-table v-if="view === 'deleted'" :data="deleted" border empty-text="回收期内没有已删除的空间" data-testid="deleted-spaces">
      <el-table-column label="空间名称" prop="name" min-width="160" />
      <el-table-column label="删除时间" min-width="150"><template #default="{ row }">{{ fmt(row.deletedAt) }}</template></el-table-column>
      <el-table-column label="删除人" prop="deletedBy" width="110" />
      <el-table-column label="剩余" width="90"><template #default="{ row }">{{ daysLeft(row.purgeAfter) }} 天</template></el-table-column>
      <el-table-column label="工作流 / 任务" width="120"><template #default="{ row }">{{ row.workflows }} / {{ row.tasks }}</template></el-table-column>
      <el-table-column label="操作" width="140">
        <template #default="{ row }">
          <el-button link type="primary" :data-testid="`restore-space-${row.id}`" @click="restore(row)">恢复</el-button>
          <el-button link type="primary" @click="rename(row)">改名</el-button>
        </template>
      </el-table-column>
    </el-table>
    <p v-if="view === 'deleted'" class="sub-title hint">删除后保留 14 天，期间可恢复；到期后自动清理工作流、任务、Dolphin 项目和空间数据源，运行记录等历史保留。恢复后工作流保持下线，由空间管理员确认后重新上线。</p>
    <template v-if="view === 'active'">
    <el-result v-if="spaces.failed" icon="error" title="空间加载失败">
      <template #extra><el-button @click="reload">重试</el-button></template>
    </el-result>
    <el-table v-else :data="rows" border empty-text="暂无空间">
      <el-table-column label="空间名称" min-width="180">
        <template #default="{ row }">
          <span v-if="!row.role">{{ row.name }}</span>
          <el-button v-else link type="primary" @click="router.push({ path: '/datastudio', query: { spaceId: String(row.id) } })">{{ row.name }}</el-button>
          <el-tag v-if="String(row.id) === spaces.lastId" type="info" size="small">上次进入</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="我的角色" min-width="120">
        <template #default="{ row }">{{ spaceRoles[row.role] || '未加入' }}</template>
      </el-table-column>
      <el-table-column label="工作流数" min-width="100">
        <template #default="{ row }">{{ row.workflowCount ?? '—' }}</template>
      </el-table-column>
      <el-table-column label="操作" :width="auth.isAdmin ? 230 : 160">
        <template #default="{ row }">
          <el-button link type="primary" @click="router.push({ path: '/settings', query: { tab: 'members', spaceId: String(row.id) } })">成员</el-button>
          <el-button link type="primary" @click="router.push({ path: '/settings', query: { tab: 'datasource', spaceId: String(row.id) } })">数据源</el-button>
          <template v-if="auth.isAdmin">
            <el-button link type="primary" :data-testid="`rename-space-${row.id}`" @click="rename(row)">改名</el-button>
            <el-button v-if="!row.isDefault" link type="danger" :data-testid="`delete-space-${row.id}`" @click="deleting = row">删除</el-button>
          </template>
        </template>
      </el-table-column>
    </el-table>
    </template>
    <SpaceDeleteDialog v-if="deleting" :space="deleting" @close="deleting = null" @deleted="afterDelete" />
    <SpaceAdmin v-if="creating" :space="{}" @created="reload" @close="creating = false" />
  </section>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import { spaceRoles, useSpaceStore } from '@/stores/spaces'
import SpaceAdmin from './SpaceAdmin.vue'
import SpaceDeleteDialog from './SpaceDeleteDialog.vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { spaceLifecycleApi } from '@/api/spaces'

const router = useRouter()
const auth = useAuthStore()
const spaces = useSpaceStore()
const creating = ref(false)
const managed = ref([])
const view = ref('active')
const deleted = ref([])
const deleting = ref(null)

async function loadDeleted() {
  deleted.value = auth.isAdmin ? await spaceLifecycleApi.deleted().catch(() => []) : []
}
function onView(v) { if (v === 'deleted') loadDeleted() }
const fmt = t => (t ? String(t).replace('T', ' ').slice(0, 16) : '—')
const daysLeft = t => Math.max(0, Math.ceil((new Date(String(t)).getTime() - Date.now()) / 86400000))

async function rename(row) {
  let value
  try {
    ({ value } = await ElMessageBox.prompt('只改门户里的名称，Dolphin 项目名不变。', `改名：${row.name}`, {
      inputValue: row.name, confirmButtonText: '保存', cancelButtonText: '取消',
      inputValidator: v => (v && v.trim().length > 0 && v.trim().length <= 100) || '名称为 1–100 个字'
    }))
  } catch { return }
  await spaceLifecycleApi.rename(row.id, value.trim())
  ElMessage.success('已改名')
  await reload()
  if (view.value === 'deleted') await loadDeleted()
}

async function restore(row) {
  try {
    await ElMessageBox.confirm(`恢复空间「${row.name}」？成员、数据源和工作流都会回来，工作流保持下线，需要空间管理员确认后重新上线。`, '恢复空间', { confirmButtonText: '恢复', cancelButtonText: '取消' })
  } catch { return }
  await spaceLifecycleApi.restore(row.id)
  ElMessage.success('已恢复')
  await Promise.all([reload(), loadDeleted()])
}

async function afterDelete() {
  deleting.value = null
  await Promise.all([reload(), loadDeleted()])
}

async function reload() {
  await spaces.refresh()
  managed.value = auth.isAdmin ? await spaces.manageable().catch(() => []) : []
}

watch(() => auth.isAdmin, async admin => {
  managed.value = admin ? await spaces.manageable().catch(() => []) : []
}, { immediate: true })

const rows = computed(() => auth.isAdmin
  ? [...spaces.items, ...managed.value.filter(s => !spaces.find(s.id))]
  : spaces.items)
</script>

<style scoped>
.space-list-page { min-width: 0; }
.toolbar { display: flex; align-items: center; justify-content: space-between; margin-bottom: 16px; gap: 12px; }
.sub-title { color: #6b7280; font-size: 13px; }
.el-tag { margin-left: 10px; }
.hint { margin-top: 10px; }
</style>
