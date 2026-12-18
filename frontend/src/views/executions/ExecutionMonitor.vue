<template>
  <div class="execution-monitor">
    <el-empty
      v-if="!isDemoMode && spaces.loaded && !spaces.items.length"
      description="你还没有加入任何空间，请联系空间管理员"
    />
    <RunsPanel v-else mode="global" />
  </div>
</template>

<script setup>
import { isDemoMode } from '@/demo/runtime'
import { useSpaceStore } from '@/stores/spaces'
import RunsPanel from './RunsPanel.vue'

const spaces = useSpaceStore()
</script>

<style scoped>
.execution-monitor {
  max-width: 1280px;
  margin: 0 auto;
}
</style>
