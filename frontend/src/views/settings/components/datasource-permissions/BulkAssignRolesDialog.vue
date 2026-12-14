<template>
  <el-dialog v-model="bulkAssignDialogVisible" title="批量授权" width="520px" append-to-body>
    <div class="dialog-source-strip">
      <span>数据源：<strong>{{ activeClusterName }}</strong></span>
    </div>
    <el-form label-width="88px" @submit.prevent="submitBulkAssign">
      <el-form-item label="成员" required>
        <el-select
          v-model="bulkAssignForm.userIds"
          multiple filterable collapse-tags collapse-tags-tooltip
          placeholder="选择多个平台用户或服务账号" aria-label="选择批量授权成员" style="width: 100%"
        >
          <el-option v-for="u in platformUsers" :key="u.id" :value="String(u.id)" :label="formatUserOption(u)" />
        </el-select>
      </el-form-item>
      <el-form-item label="分配角色" required>
        <div class="role-checkbox-list" role="group" aria-label="批量授权角色列表">
          <label v-for="r in overview.roles" :key="r.id" class="role-check-item">
            <input
              type="checkbox" :data-testid="`bulk-role-${r.id}`"
              :checked="bulkAssignForm.roleIds.includes(r.id)"
              @change="toggleBulkAssignRole(r.id, $event.target.checked)"
            />
            <div class="role-check-meta">
              <strong>{{ r.name }}</strong>
              <small>{{ summarizeRoleGrants(r) }}</small>
            </div>
          </label>
          <div v-if="!overview.roles.length" class="muted-text">当前数据源尚无角色，请先在「角色」页签新建角色</div>
        </div>
      </el-form-item>
    </el-form>
    <p class="field-hint">逐人追加所选角色并保留各自独立数据库账号，单人失败不影响其余成员。</p>
    <p v-if="bulkAssignError" role="alert" class="form-error">{{ bulkAssignError }}</p>
    <div v-if="bulkAssignResults.length" class="bulk-results" data-testid="bulk-assign-results">
      <div class="bulk-results-summary">
        执行结果：成功 {{ bulkSuccessCount }}，失败 {{ bulkAssignResults.length - bulkSuccessCount }}
      </div>
      <div v-for="item in bulkAssignResults" :key="`${item.subjectType}:${item.subjectId}`" class="bulk-result-row">
        <span class="bulk-result-name">{{ item.name }}</span>
        <el-tag size="small" :type="item.ok ? 'success' : 'danger'">{{ item.ok ? '成功' : '失败' }}</el-tag>
        <span v-if="!item.ok" class="bulk-result-reason">{{ item.message }}</span>
      </div>
    </div>
    <template #footer>
      <el-button :disabled="bulkAssignSaving" @click="bulkAssignDialogVisible = false">关闭</el-button>
      <el-button type="primary" data-testid="confirm-bulk-assign-btn" :loading="bulkAssignSaving" :disabled="bulkAssignSaving" @click="submitBulkAssign">
        确认批量授权
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { computed, toRefs } from 'vue'

const props = defineProps({ model: { type: Object, required: true } })
const {
  overview, platformUsers, activeClusterName, summarizeRoleGrants,
  bulkAssignDialogVisible, bulkAssignSaving, bulkAssignError,
  bulkAssignForm, bulkAssignResults, toggleBulkAssignRole, submitBulkAssign,
} = toRefs(props.model)

const bulkSuccessCount = computed(() => bulkAssignResults.value.filter((item) => item.ok).length)
const formatUserOption = (u) => {
  const base = u.nickname && u.nickname !== u.username ? `${u.nickname}（${u.username}）` : u.nickname || u.username
  const tags = [u.accountType === 'SERVICE' ? '服务账号' : '', u.enabled === false ? '已停用' : ''].filter(Boolean)
  return tags.length ? `${base} [${tags.join(' · ')}]` : base
}
</script>

<style scoped lang="scss">
@use './permission-shared';
.bulk-results { margin-top: 12px; border-top: 1px solid #e4e7ed; padding-top: 10px; font-size: 13px; }
.bulk-results-summary { font-weight: 500; margin-bottom: 6px; }
.bulk-result-row { display: flex; align-items: center; gap: 8px; padding: 4px 0; flex-wrap: wrap; }
.bulk-result-name { font-weight: 500; }
.bulk-result-reason { color: var(--el-color-danger); font-size: 12px; }
</style>
