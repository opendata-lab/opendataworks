<template>
  <div v-click-outside="close" class="global-search" @keydown.esc="close">
    <el-input v-model="keyword" :prefix-icon="Search" clearable aria-label="搜索表或字段"
      :placeholder="`搜索「${space.name}」`" :title="`在「${space.name}」搜索表或字段`" @focus="open = true" @click="open = true" @input="open = true" />

    <section v-if="open && keyword.trim()" class="search-panel" aria-label="全局搜索结果">
      <div class="search-scope">搜索空间：{{ space.name }}</div>
      <div v-if="rows.length" class="filters">
        <el-select v-model="source" :teleported="false" clearable filterable placeholder="数据源" aria-label="数据源">
          <el-option v-for="[id, name] in sources" :key="id" :label="name" :value="id" />
        </el-select>
        <el-select v-model="layer" :teleported="false" clearable placeholder="分层" aria-label="分层">
          <el-option v-for="item in layers" :key="item" :value="item" />
        </el-select>
        <el-select v-model="owner" :teleported="false" clearable filterable placeholder="负责人" aria-label="负责人">
          <el-option v-for="item in owners" :key="item" :value="item" />
        </el-select>
      </div>
      <div role="status">{{ status }}</div>
      <div v-if="!loading && !failed && !rows.length" class="access-hint">
        <router-link to="/my-access" @click="close">查看我的权限</router-link> / 联系管理员
      </div>
      <ul v-if="filtered.length" :key="page" class="matches">
        <li v-for="row in shown" :key="row.tableId">
          <div class="links">
            <router-link :to="studio(row)" title="在数据开发中打开" @click="close">
              {{ row.dbName }}.{{ row.tableName }}
            </router-link>
            <span class="link-group">
              <router-link :to="{ path: `/tables/${row.tableId}`, query: { spaceId: space.id } }" @click="close">详情</router-link>
              <router-link :to="{ path: '/lineage', query: { tableId: row.tableId, spaceId: space.id } }" @click="close">血缘</router-link>
            </span>
          </div>
          <div class="metadata">{{ [row.clusterName, row.layer, row.owner].filter(Boolean).join(' · ') }}</div>
          <div v-if="row.tableNameHit"><b>表名</b> {{ row.tableName }}</div>
          <div v-if="row.tableComment"><b>表注释</b> {{ row.tableComment }}</div>
          <div v-for="field in row.fields" :key="field.fieldName">
            <b>{{ field.fieldNameHit ? '字段名' : '字段注释' }}</b> {{ field.fieldName }}
            <template v-if="field.fieldComment">
              <b v-if="field.fieldNameHit">字段注释</b> {{ field.fieldComment }}
            </template>
          </div>
        </li>
      </ul>
      <el-pagination v-if="filtered.length > pageSize" v-model:current-page="page" size="small"
        layout="prev, pager, next" :pager-count="5" :page-size="pageSize" :total="filtered.length" />
    </section>
  </div>
</template>

<script setup>
import { computed, ref, shallowRef, watch } from 'vue'
import { ClickOutside as vClickOutside } from 'element-plus'
import { Search } from '@element-plus/icons-vue'
import { tableApi } from '@/api/table'

const props = defineProps({ space: { type: Object, required: true } })
const keyword = ref('')
const open = ref(false)
const rows = shallowRef([])
const loading = ref(false)
const failed = ref(false)
const source = ref()
const layer = ref()
const owner = ref()
const page = ref(1)
const pageSize = 10
const sources = computed(() => new Map(rows.value.map(r => [r.clusterId, r.clusterName])))
const layers = computed(() => new Set(rows.value.map(r => r.layer).filter(Boolean)))
const owners = computed(() => new Set(rows.value.map(r => r.owner).filter(Boolean)))
const filtered = computed(() => rows.value.filter(r =>
  (!source.value || r.clusterId === source.value) &&
  (!layer.value || r.layer === layer.value) &&
  (!owner.value || r.owner === owner.value)))
const shown = computed(() => filtered.value.slice((page.value - 1) * pageSize, page.value * pageSize))
const status = computed(() => {
  if (loading.value) return '正在搜索…'
  if (failed.value) return '搜索失败，请稍后重试'
  return filtered.value.length ? `找到 ${filtered.value.length} 张表` : '未找到匹配的表'
})
const studio = ({ clusterId, dbName, tableId, tableName }) => ({
  path: '/datastudio', query: { clusterId, database: dbName, tableId, tableName, spaceId: props.space.id }
})
const close = () => { open.value = false }

watch([source, layer, owner], () => { page.value = 1 })
watch(() => open.value && keyword.value.trim(), (term, _, onCleanup) => {
  rows.value = []
  page.value = 1
  source.value = layer.value = owner.value = undefined
  failed.value = false
  loading.value = !!term
  if (!term) return
  const controller = new AbortController()
  const { signal } = controller
  const timer = setTimeout(async () => {
    try {
      const result = await tableApi.globalSearch(term, signal, props.space.id)
      if (!signal.aborted) rows.value = result
    } catch {
      if (!signal.aborted) failed.value = true
    } finally {
      if (!signal.aborted) loading.value = false
    }
  }, 200)
  onCleanup(() => {
    clearTimeout(timer)
    controller.abort()
  })
})
</script>

<style scoped>
.global-search { width: 180px; }
.search-panel {
  position: absolute;
  top: 100%;
  right: 8px;
  box-sizing: border-box;
  width: min(560px, 100% - 16px);
  padding: 16px;
  border-radius: var(--odw-radius-md);
  color: var(--odw-text-primary);
  background: var(--odw-bg-card);
  box-shadow: var(--el-box-shadow);
  font-size: 13px;
  line-height: 1.7;
}
.filters, .links { display: flex; gap: 8px; justify-content: space-between; }
.filters, .search-scope { margin-bottom: 8px; }
.search-scope { overflow-wrap: anywhere; }
.filters > * { min-width: 0; }
.matches { margin: 0; padding: 0; list-style: none; max-height: min(52vh, 480px); overflow: auto; }
li { border-top: 1px solid var(--odw-border); padding: 10px 0; overflow-wrap: anywhere; }
a { color: var(--odw-primary); font-size: 14px; text-decoration: none; }
a:first-child { font-weight: 600; }
a:last-child { flex-shrink: 0; }
a:hover, a:focus { text-decoration: underline; }
b, .metadata, [role="status"] { color: var(--odw-text-secondary); font-size: 12px; }
b { font-weight: 500; margin-right: 4px; }
@container (max-width: 900px) { .global-search { width: 142px; } }
@container (max-width: 460px) { .global-search { width: 110px; } }
.link-group { display: inline-flex; gap: 12px; }
</style>
