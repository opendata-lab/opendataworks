<template>
  <span v-if="isDemoMode">{{ task.taskName }}</span>
  <router-link v-else-if="owner" :to="{ path: '/workflows', query: { spaceId: owner.id, tab: 'tasks', taskId: task.id } }">
    {{ owner.name }} · {{ task.taskName }}
  </router-link>
  <span v-else>其他空间的任务</span>
</template>
<script setup>
import { computed } from 'vue'
import { useSpaceStore } from '@/stores/spaces'
import { isDemoMode } from '@/demo/runtime'
const props = defineProps({ task: Object })
const spaces = useSpaceStore()
const owner = computed(() => spaces.find(props.task.spaceId))
</script>
<style scoped>
a { color: var(--el-color-primary); text-decoration: none; }
a:hover { text-decoration: underline; }
</style>
