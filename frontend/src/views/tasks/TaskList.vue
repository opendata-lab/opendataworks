<template>
  <div class="task-list">
    <TaskTable />
  </div>
</template>

<script setup>
import TaskTable from './TaskTable.vue'
</script>

<style scoped>
.task-list {
  height: 100%;
  padding: 6px;
}
</style>
