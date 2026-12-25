<template>
  <el-dialog :model-value="true" :title="`删除空间「${space.name}」`" width="560px" data-testid="space-delete-dialog" @close="emit('close')">
    <div v-loading="loading">
      <template v-if="preview">
        <p class="lead">删除后空间立即对所有人隐藏，保留 14 天，期间平台管理员可以恢复；到期后自动清理。</p>
        <div class="box">
          <div class="box-title">立即处理</div>
          <div>上线中的定时调度 <b>{{ preview.onlineSchedules }}</b> 个会被下线；正在运行的实例会跑完，不会被停止</div>
          <div>空间数据源 <b>{{ preview.datasources }}</b> 个会被停用</div>
        </div>
        <div class="box">
          <div class="box-title">14 天后清理</div>
          <div>工作流 <b>{{ preview.workflows }}</b> 个、任务 <b>{{ preview.tasks }}</b> 个（含 Dolphin 里的工作流定义和项目）</div>
          <div>成员 <b>{{ preview.members }}</b> 个、空间数据源 <b>{{ preview.datasources }}</b> 个、收藏和最近访问</div>
        </div>
        <div class="box">
          <div class="box-title">保留</div>
          <div>运行记录、查询历史、质量检查结果、备份恢复记录和消息；Doris 里的表和数据不受影响</div>
        </div>
        <el-alert
          v-if="preview.downstreamWorkflows?.length"
          type="warning"
          :closable="false"
          show-icon
          class="downstream-warning"
          data-testid="space-delete-downstream-warning"
          :title="`以下其他空间的工作流读取了本空间产出的表（共 ${preview.downstreamWorkflows.length} 个，不影响删除，请提前知会）`"
        >
          <ul class="downstream-list">
            <li v-for="(item, idx) in preview.downstreamWorkflows" :key="`${item.spaceName}-${item.workflowName}-${idx}`">
              {{ item.spaceName }} / {{ item.workflowName }}
            </li>
          </ul>
        </el-alert>
        <template v-if="preview.dropLoginSql">
          <div class="box-title">请 DBA 在清理后删除这些账号（平台不会自动删除）</div>
          <el-input :model-value="preview.dropLoginSql" type="textarea" :rows="3" readonly data-testid="space-delete-sql" />
        </template>
        <el-form label-position="top" class="confirm" @submit.prevent>
          <el-form-item :label="`输入空间名称「${preview.name}」确认删除`">
            <el-input v-model="confirmName" data-testid="space-delete-confirm" />
          </el-form-item>
        </el-form>
      </template>
    </div>
    <template #footer>
      <el-button @click="emit('close')">取消</el-button>
      <el-button type="danger" :disabled="!preview || confirmName.trim() !== preview.name" :loading="busy" data-testid="space-delete-submit" @click="submit">删除空间</el-button>
    </template>
  </el-dialog>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { spaceLifecycleApi } from '@/api/spaces'

const props = defineProps({ space: { type: Object, required: true } })
const emit = defineEmits(['close', 'deleted'])
const preview = ref(null)
const loading = ref(true)
const busy = ref(false)
const confirmName = ref('')

onMounted(async () => {
  try { preview.value = await spaceLifecycleApi.deletionPreview(props.space.id) } catch { emit('close') } finally { loading.value = false }
})

async function submit() {
  busy.value = true
  try {
    const result = await spaceLifecycleApi.remove(props.space.id, confirmName.value.trim())
    if (result?.failedSchedules?.length) {
      ElMessage.warning(`已删除。${result.failedSchedules.join('、')} 的定时调度下线失败，到期清理时会删除其定义`)
    } else {
      ElMessage.success('已删除，14 天内可在「已删除」里恢复')
    }
    emit('deleted')
  } finally {
    busy.value = false
  }
}
</script>

<style scoped>
.lead { margin: 0 0 12px; }
.box { border: 1px solid var(--el-border-color-lighter); border-radius: 6px; padding: 8px 12px; margin-bottom: 10px; font-size: 13px; line-height: 1.8; }
.box-title { font-weight: 600; margin-bottom: 2px; font-size: 13px; }
.downstream-warning { margin-bottom: 10px; }
.downstream-list { margin: 4px 0 0; padding-left: 18px; font-size: 13px; line-height: 1.7; }
.confirm { margin-top: 12px; }
</style>
