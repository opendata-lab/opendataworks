<template>
  <article class="result-card">
    <div class="result-row-head">
      <div class="result-title-group">
        <span class="tag tag-blue">表</span>
        <router-link v-if="tableLink" class="result-title" :to="tableLink">
          <template v-for="(seg, idx) in highlightSegments(fullTableName, keyword)" :key="idx">
            <mark v-if="seg.match" class="hl">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template>
          </template>
        </router-link>
        <span class="tag" :class="item.layer ? 'tag-purple' : 'tag-gray'">{{ item.layer || '未分类' }}</span>
      </div>
      <div class="result-actions">
        <router-link v-if="studioLink" class="action-link" :to="studioLink">Studio</router-link>
        <router-link v-if="lineageLink" class="action-link" :to="lineageLink">血缘</router-link>
        <FavoriteButton v-if="activeSpace" :object-ref="activeSpace.ref" :model-value="Boolean(activeSpace.favorite)" @change="onFavoriteChange" />
      </div>
    </div>

    <div v-if="item.comment" class="result-desc">
      <template v-for="(seg, idx) in highlightSegments(item.comment, keyword)" :key="idx">
        <mark v-if="seg.match" class="hl">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template>
      </template>
    </div>

    <div class="result-meta">
      <span v-if="activeSpace?.sourceName" class="source-name">{{ activeSpace.sourceName }}</span>
      <span v-if="activeSpace?.sourceName">·</span>
      <span>{{ domainText }}</span>
      <template v-if="item.owner"><span>·</span><span>负责人 {{ item.owner }}</span></template>
      <span>·</span><span>可见空间：</span>
      <button v-for="sp in spaceList" :key="sp.spaceId" type="button" class="tag space-chip"
        :class="sp.spaceId === activeSpace?.spaceId ? 'tag-blue' : 'tag-gray'"
        :aria-pressed="String(sp.spaceId === activeSpace?.spaceId)" @click="selectSpace(sp.spaceId)">
        {{ sp.spaceName }}<template v-if="sp.spaceId === currentSpaceId">（当前）</template>
      </button>
    </div>

    <div v-if="activeFields.length" class="field-hits">
      <div v-for="field in activeFields" :key="field.fieldName" class="field-hit-row">
        <span class="tag tag-orange">字段命中</span>
        <b class="field-name">
          <template v-for="(seg, idx) in highlightSegments(field.fieldName, keyword)" :key="idx">
            <mark v-if="seg.match" class="hl">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template>
          </template>
        </b>
        <span v-if="field.fieldComment" class="field-comment">
          <template v-for="(seg, idx) in highlightSegments(field.fieldComment, keyword)" :key="idx">
            <mark v-if="seg.match" class="hl">{{ seg.text }}</mark><template v-else>{{ seg.text }}</template>
          </template>
        </span>
      </div>
    </div>
  </article>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import FavoriteButton from './FavoriteButton.vue'
import {
  highlightSegments,
  objectLocation,
  pickDefaultTableSpace,
  tableLineageLocation,
  tableStudioLocation
} from '@/utils/objectLocation'

const props = defineProps({
  item: { type: Object, required: true },
  keyword: { type: String, default: '' },
  currentSpaceId: { type: String, default: '' },
  preferredSpaceId: { type: String, default: '' }
})
const emit = defineEmits(['favorite-change', 'select-space'])

const spaceList = computed(() => {
  if (props.item.spaces?.length) return props.item.spaces
  return props.item.ref ? [{ ref: props.item.ref, spaceId: String(props.item.ref.spaceId || ''), spaceName: props.item.spaceName || '', sourceName: '', favorite: Boolean(props.item.favorite), hitTypes: [], matchedFields: [] }] : []
})

const defaultSpaceId = () =>
  String(pickDefaultTableSpace(props.item, { currentSpaceId: props.currentSpaceId, preferredSpaceId: props.preferredSpaceId })?.spaceId || '')

const selectedSpaceId = ref(defaultSpaceId())
const favoriteOverrides = ref({})

watch(() => [props.item, props.preferredSpaceId, props.currentSpaceId], () => {
  selectedSpaceId.value = defaultSpaceId()
  favoriteOverrides.value = {}
})

const activeSpace = computed(() => {
  const sp = spaceList.value.find((s) => String(s.spaceId) === String(selectedSpaceId.value)) || spaceList.value[0]
  if (!sp) return null
  const ov = favoriteOverrides.value[String(sp.spaceId)]
  return ov === undefined ? sp : { ...sp, favorite: ov }
})

const fullTableName = computed(() => (props.item.db ? `${props.item.db}.${props.item.name}` : props.item.name))
const domainText = computed(() => (!props.item.businessDomain && !props.item.dataDomain ? '未分类' : `${props.item.businessDomain || '未分类'} / ${props.item.dataDomain || '未分类'}`))
const activeFields = computed(() => activeSpace.value?.matchedFields || [])
const tableLink = computed(() => (activeSpace.value ? objectLocation(activeSpace.value.ref) : null))
const studioLink = computed(() => (activeSpace.value ? tableStudioLocation(props.item, activeSpace.value) : null))
const lineageLink = computed(() => (activeSpace.value ? tableLineageLocation(props.item, activeSpace.value) : null))

const selectSpace = (spaceId) => { selectedSpaceId.value = String(spaceId); emit('select-space', String(spaceId)) }
const onFavoriteChange = ({ ref, favorite }) => {
  if (!ref?.spaceId) return
  favoriteOverrides.value = { ...favoriteOverrides.value, [String(ref.spaceId)]: favorite }
  emit('favorite-change', { ref, favorite })
}
</script>

<style scoped>
.result-card { background: var(--odw-bg-card, #fff); border: 1px solid var(--odw-border, #e2e8f0); border-radius: 8px; padding: 14px 16px; transition: border-color 0.15s; }
.result-card:hover { border-color: #cbd5e1; }
.result-row-head { display: flex; align-items: center; justify-content: space-between; gap: 10px; }
.result-title-group { display: flex; align-items: center; gap: 8px; min-width: 0; flex-wrap: wrap; }
.result-title { font-size: 15px; font-weight: 600; color: var(--odw-primary, #2c5282); text-decoration: none; }
.result-title:hover { text-decoration: underline; }
.result-actions { display: inline-flex; align-items: center; gap: 8px; flex: none; }
.action-link { font-size: 12px; color: #409eff; text-decoration: none; }
.action-link:hover { text-decoration: underline; }
.result-desc { margin-top: 5px; font-size: 13px; color: #606266; }
.result-meta { margin-top: 7px; font-size: 12px; color: var(--odw-text-secondary, #718096); display: flex; align-items: center; gap: 6px; flex-wrap: wrap; }
.tag { display: inline-flex; align-items: center; padding: 1px 7px; border-radius: 4px; font-size: 12px; line-height: 18px; border: 1px solid transparent; white-space: nowrap; }
.tag-blue { color: #2b6cb0; background: #ebf8ff; border-color: #bee3f8; }
.tag-gray { color: #4a5568; background: #edf2f7; border-color: #e2e8f0; }
.tag-purple { color: #531dab; background: #f9f0ff; border-color: #d3adf7; }
.tag-orange { color: #d46b08; background: #fff7e6; border-color: #ffd591; }
.space-chip { cursor: pointer; font-family: inherit; }
.space-chip:hover { filter: brightness(0.96); }
.field-hits { margin-top: 8px; padding: 7px 10px; border-radius: 6px; background: #f8fafc; border: 1px solid #edf2f7; display: flex; flex-direction: column; gap: 4px; font-size: 12px; }
.field-hit-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.field-name { font-family: ui-monospace, SFMono-Regular, Menlo, monospace; color: #1a202c; }
.field-comment { color: #606266; }
.hl { background: #fef08a; color: #713f12; padding: 0 2px; border-radius: 2px; font-weight: 600; }
</style>
