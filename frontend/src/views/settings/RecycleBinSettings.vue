<template>
  <h2>回收站设置</h2>
  <p>延长保留期也会保护已删除的表。缩短保留期不会提前清理已有表。</p>
  <el-button v-if="failed" @click="load">加载失败，点击重试</el-button>
  <el-form v-else inline @submit.prevent="save">
    <el-form-item label="Doris 表保留天数">
      <el-input-number v-model="days" :min="1" :precision="0" :disabled="!loaded || saving" />
    </el-form-item>
    <el-button type="primary" native-type="submit" :loading="saving" :disabled="!loaded || !days">保存</el-button>
  </el-form>
</template>
<script setup>
import { onMounted, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { tableApi } from '@/api/table'
import { notifyError } from '@/utils/errorNotification'

const days = ref()
const loaded = ref(false)
const saving = ref(false)
const failed = ref(false)
async function load() {
  failed.value = false
  try {
    days.value = await tableApi.retentionDays()
    loaded.value = true
  } catch (error) {
    failed.value = true
    notifyError(error)
  }
}
onMounted(load)
async function save() {
  if (!loaded.value || !days.value || saving.value) return
  saving.value = true
  try {
    await tableApi.saveRetentionDays(days.value)
    ElMessage.success('已保存回收站设置')
  } catch (error) {
    notifyError(error)
  } finally {
    saving.value = false
  }
}
</script>
<style scoped>
p { margin: 12px 0 20px; color: var(--el-text-color-secondary); }
</style>
