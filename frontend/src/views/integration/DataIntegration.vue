<template>
  <div class="data-integration">
    <BatchSyncWizard v-if="wizardOpen && isSpaceAdmin" @close="closeWizard" />
    <TaskTable v-else ref="tableRef" node-type="SEATUNNEL" @batch-sync="wizardOpen = true" />
  </div>
</template>

<script setup>
import { nextTick, ref, watch } from 'vue'
import { useDevelopment } from '@/views/spaces/development'
import TaskTable from '@/views/tasks/TaskTable.vue'
import BatchSyncWizard from './BatchSyncWizard.vue'

const dev = useDevelopment()
const isSpaceAdmin = dev.isSpaceAdmin ?? true
const wizardOpen = ref(false)
const tableRef = ref(null)

watch(() => dev.space?.id, () => {
  wizardOpen.value = false
})

const closeWizard = async (refresh = false) => {
  wizardOpen.value = false
  if (refresh) {
    await nextTick()
    tableRef.value?.refresh?.()
  }
}
</script>

<style scoped>
.data-integration { padding: 16px 20px; min-width: 0; height: 100%; overflow: auto; box-sizing: border-box; }
</style>
