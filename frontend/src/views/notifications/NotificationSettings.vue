<template>
  <div class="settings-page">
    <div class="control-row">
      <el-button link type="primary" data-testid="back-to-messages" @click="router.push('/notifications')">← 消息中心</el-button>
    </div>
    <el-alert v-if="loadError" :title="loadError" type="error" :closable="false" show-icon class="settings-alert">
      <el-button text type="primary" @click="loadSettings">重试</el-button>
    </el-alert>
    <div v-else v-loading="loading" class="settings-surface">
      <div v-for="item in settings" :key="item.category" class="setting-row" :data-testid="`setting-row-${item.category}`">
        <div>
          <div class="setting-label">
            <span>{{ item.label }}</span>
            <el-tag v-if="item.comingSoon" size="small" type="info" data-testid="coming-soon-tag">待接入</el-tag>
          </div>
          <div class="setting-desc">{{ item.description }}</div>
        </div>
        <el-switch :model-value="item.enabled" :loading="!!saving[item.category]" :disabled="!!saving[item.category]" :aria-label="item.label" :data-testid="`setting-switch-${item.category}`" @change="val => handleToggle(item, val)" />
      </div>
    </div>
  </div>
</template>

<script setup>
import { onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { getActivePinia } from 'pinia'
import { ElMessage } from 'element-plus'
import { useAuthStore } from '@/stores/auth'
import { notificationsApi } from '@/api/notifications'

const router = useRouter(), authStore = getActivePinia() ? useAuthStore(getActivePinia()) : null
const settings = ref([]), loading = ref(false), loadError = ref(''), saving = reactive({})
let seq = 0, controller = null
const abortInFlight = () => { if (controller) { controller.abort(); controller = null } }

async function loadSettings() {
  abortInFlight()
  const mySeq = ++seq
  controller = new AbortController()
  loading.value = true; loadError.value = ''
  try {
    const rows = await notificationsApi.getSettings({ signal: controller.signal, errorNotification: 'silent' })
    if (mySeq !== seq) return
    settings.value = Array.isArray(rows) ? rows : []
  } catch (err) {
    if (mySeq !== seq || err?.code === 'ERR_CANCELED' || err?.name === 'AbortError') return
    settings.value = []; loadError.value = err?.message || '加载通知设置失败，请重试'
  } finally {
    if (mySeq === seq) { loading.value = false; controller = null }
  }
}
async function handleToggle(item, nextVal) {
  if (saving[item.category]) return
  const prev = item.enabled
  item.enabled = nextVal; saving[item.category] = true
  try {
    await notificationsApi.updateSetting(item.category, nextVal)
    ElMessage.success(`已${nextVal ? '开启' : '关闭'}「${item.label}」站内通知`)
  } catch { item.enabled = prev }
  finally { saving[item.category] = false }
}
watch(() => authStore?.currentUser?.userId, () => { seq++; abortInFlight(); settings.value = []; if (authStore?.currentUser?.userId) void loadSettings() })
onMounted(() => { void loadSettings() })
onBeforeUnmount(() => { seq++; abortInFlight() })
</script>

<style scoped>
.settings-page { max-width: 980px; margin: 0 auto; padding: 16px 20px; }
.control-row { margin-bottom: 12px; display: flex; align-items: center; }
.settings-alert { margin-bottom: 12px; }
.settings-surface { background: #fff; border: 1px solid var(--el-border-color-light, #e4e7ed); border-radius: 6px; padding: 4px 16px; }
.setting-row { display: flex; align-items: center; justify-content: space-between; gap: 16px; padding: 13px 4px; border-bottom: 1px solid var(--el-border-color-lighter, #ebeef5); }
.setting-row:last-child { border-bottom: none; }
.setting-label { display: flex; align-items: center; gap: 8px; font-size: 14px; font-weight: 500; }
.setting-desc { margin-top: 2px; font-size: 12.5px; color: var(--el-text-color-secondary, #909399); }
</style>
