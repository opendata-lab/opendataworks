<template>
  <button type="button" class="favorite-btn" :class="{ starred: localValue, pending }"
    :disabled="disabled || pending" :aria-pressed="String(localValue)" :aria-label="label" :title="label" @click="toggle">
    <svg viewBox="0 0 24 24" width="16" height="16" aria-hidden="true">
      <path d="M12 2.5l2.92 5.92 6.53.95-4.72 4.6 1.11 6.5L12 17.4l-5.84 3.07 1.11-6.5-4.72-4.6 6.53-.95L12 2.5z"
        :fill="localValue ? 'currentColor' : 'none'" stroke="currentColor" stroke-width="1.8" stroke-linejoin="round" />
    </svg>
  </button>
</template>

<script setup>
import { computed, ref, watch } from 'vue'
import { personalObjectsApi } from '@/api/personalObjects'
import { refKey } from '@/utils/objectLocation'

const props = defineProps({
  objectRef: { type: Object, required: true },
  modelValue: { type: Boolean, default: false },
  disabled: { type: Boolean, default: false },
  stopPropagation: { type: Boolean, default: true }
})
const emit = defineEmits(['update:modelValue', 'change', 'error'])

const localValue = ref(props.modelValue)
const pending = ref(false)
let seq = 0

watch(() => [refKey(props.objectRef), props.modelValue], () => {
  seq++
  pending.value = false
  localValue.value = props.modelValue
})

const label = computed(() => (localValue.value ? '取消收藏' : '收藏（不订阅通知）'))

async function toggle(event) {
  if (props.stopPropagation) event?.stopPropagation?.()
  if (props.disabled || pending.value) return
  const targetRef = { ...props.objectRef }
  const prev = localValue.value, next = !prev, callSeq = ++seq
  localValue.value = next
  pending.value = true
  try {
    const res = await personalObjectsApi.setFavorite(targetRef, next)
    if (callSeq !== seq) return
    const confirmed = Boolean(res?.favorite ?? next)
    localValue.value = confirmed
    emit('update:modelValue', confirmed)
    emit('change', { ref: targetRef, favorite: confirmed })
  } catch (err) {
    if (callSeq !== seq) return
    localValue.value = prev
    emit('error', err)
  } finally {
    if (callSeq === seq) pending.value = false
  }
}
</script>

<style scoped>
.favorite-btn { border: none; background: transparent; cursor: pointer; padding: 4px; border-radius: 4px; color: #cbd5e0; display: inline-flex; align-items: center; justify-content: center; transition: color 0.15s, background 0.15s; }
.favorite-btn:hover:not(:disabled) { background: #fefcbf; color: #d69e2e; }
.favorite-btn.starred { color: #ecc94b; }
.favorite-btn:disabled { cursor: not-allowed; opacity: 0.6; }
</style>
