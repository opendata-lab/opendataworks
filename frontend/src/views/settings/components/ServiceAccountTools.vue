<template>
  <el-drawer
    :model-value="modelValue"
    :title="`工具权限 · ${account?.nickname || account?.username || ''}`"
    size="560px"
    :close-on-click-modal="!saving"
    @update:model-value="value => emit('update:modelValue', value)"
    @open="load"
  >
    <div v-loading="loading" class="tools-body">
      <div class="tools-summary">
        <span v-if="all">已开通<b>全部 {{ catalog.length }}</b> 个工具，以后新增的工具也自动开通</span>
        <span v-else>已开通 <b>{{ selected.size }}</b> / {{ catalog.length }} 个工具</span>
        <div class="tools-shortcuts">
          <el-button size="small" data-testid="tools-all-read" @click="setAllRead">全部只读</el-button>
          <el-button size="small" data-testid="tools-all" @click="setAll">全部读写</el-button>
        </div>
      </div>
      <p class="tools-note">这里决定账号能看到和调用哪些 MCP 工具。实际执行时还要看账号在对应空间的角色：只读成员调用写工具会被拒绝。</p>
      <div class="tools-groups">
        <div v-for="group in groups" :key="group.name" class="tools-group">
          <div class="tools-group-row">
            <el-button text size="small" class="tools-toggle" :aria-expanded="expanded.has(group.name)" :aria-label="`展开${group.name}`" @click="toggle(group.name)">
              <el-icon><component :is="expanded.has(group.name) ? ArrowDown : ArrowRight" /></el-icon>
            </el-button>
            <span class="tools-group-name">{{ group.name }}</span>
            <span class="tools-group-count">{{ group.tools.filter(t => selected.has(t.name)).length }}/{{ group.tools.length }}</span>
            <el-radio-group :model-value="levelOf(group)" size="small" class="tools-level" :aria-label="`${group.name}权限`" @update:model-value="level => setLevel(group, level)">
              <el-radio-button value="none">不允许</el-radio-button>
              <el-radio-button value="r">只读</el-radio-button>
              <el-radio-button value="rw" :disabled="!group.tools.some(t => !t.readOnly)">读写</el-radio-button>
            </el-radio-group>
            <el-tag v-if="levelOf(group) === 'mixed'" type="warning" size="small">自定义</el-tag>
          </div>
          <div v-if="expanded.has(group.name)" class="tools-list">
            <label v-for="tool in group.tools" :key="tool.name" class="tools-item">
              <el-checkbox :model-value="selected.has(tool.name)" :disabled="tool.locked" :data-testid="`tool-${tool.name}`" @update:model-value="checked => setTool(tool.name, checked)" />
              <span class="tools-item-text">
                <span class="tools-item-name">{{ tool.name }}</span>
                <span class="tools-item-desc">{{ tool.title || tool.description }}{{ tool.locked ? ' · 始终开通' : '' }}</span>
              </span>
              <el-tag size="small" :type="tool.readOnly ? 'info' : 'warning'">{{ tool.readOnly ? '只读' : '写' }}</el-tag>
            </label>
          </div>
        </div>
      </div>
    </div>
    <template #footer>
      <el-button :disabled="saving" @click="emit('update:modelValue', false)">取消</el-button>
      <el-button type="primary" :loading="saving" data-testid="tools-save" @click="save">保存</el-button>
    </template>
  </el-drawer>
</template>

<script setup>
import { computed, ref } from 'vue'
import { ElMessage } from 'element-plus'
import { ArrowDown, ArrowRight } from '@element-plus/icons-vue'
import { usersApi } from '@/api/users'
import { applyGroupLevel, groupCatalog, groupLevel, readOnlyNames } from '../mcpTools'

const props = defineProps({ modelValue: Boolean, account: { type: Object, default: null } })
const emit = defineEmits(['update:modelValue', 'saved'])

const catalog = ref([])
const selected = ref(new Set())
const all = ref(true)
const loading = ref(false)
const saving = ref(false)
const expanded = ref(new Set())
const groups = computed(() => groupCatalog(catalog.value))

async function load() {
  if (!props.account) return
  loading.value = true
  expanded.value = new Set()
  try {
    const [tools, selection] = await Promise.all([usersApi.mcpToolCatalog(), usersApi.getMcpTools(props.account.id)])
    catalog.value = tools || []
    all.value = !!selection?.all
    selected.value = new Set(all.value ? catalog.value.map(t => t.name) : selection?.tools || [])
  } finally {
    loading.value = false
  }
}

const levelOf = group => groupLevel(group.tools, selected.value)
function setLevel(group, level) { selected.value = applyGroupLevel(group.tools, selected.value, level); all.value = false }
function setTool(name, checked) {
  const next = new Set(selected.value)
  checked ? next.add(name) : next.delete(name)
  selected.value = next
  all.value = false
}
function setAllRead() { selected.value = new Set(readOnlyNames(catalog.value)); all.value = false }
function setAll() { selected.value = new Set(catalog.value.map(t => t.name)); all.value = true }
function toggle(name) {
  const next = new Set(expanded.value)
  next.has(name) ? next.delete(name) : next.add(name)
  expanded.value = next
}

async function save() {
  saving.value = true
  try {
    const body = all.value ? { all: true, tools: [] } : { all: false, tools: catalog.value.map(t => t.name).filter(n => selected.value.has(n)) }
    await usersApi.saveMcpTools(props.account.id, body)
    ElMessage.success('已保存，下次获取工具列表时生效')
    emit('saved')
    emit('update:modelValue', false)
  } finally {
    saving.value = false
  }
}
</script>

<style scoped>
.tools-body { display: flex; flex-direction: column; gap: 12px; }
.tools-summary { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; font-size: 13px; }
.tools-summary b { margin: 0 2px; }
.tools-shortcuts { margin-left: auto; display: flex; gap: 6px; }
.tools-note { margin: 0; font-size: 12px; color: var(--el-text-color-secondary); }
.tools-groups { border: 1px solid var(--el-border-color-lighter); border-radius: 6px; }
.tools-group + .tools-group { border-top: 1px solid var(--el-border-color-lighter); }
.tools-group-row { display: flex; align-items: center; gap: 8px; padding: 8px 12px; flex-wrap: wrap; }
.tools-toggle { width: 20px; padding: 0; }
.tools-group-name { font-weight: 500; }
.tools-group-count { font-size: 12px; color: var(--el-text-color-secondary); }
.tools-level { margin-left: auto; }
.tools-list { padding: 0 12px 8px 40px; display: flex; flex-direction: column; }
.tools-item { display: grid; grid-template-columns: 20px 1fr auto; gap: 8px; align-items: start; padding: 4px 0; cursor: pointer; }
.tools-item-text { display: flex; flex-direction: column; min-width: 0; }
.tools-item-name { font-family: var(--el-font-family-mono, ui-monospace, monospace); font-size: 12px; }
.tools-item-desc { font-size: 12px; color: var(--el-text-color-secondary); }
</style>
