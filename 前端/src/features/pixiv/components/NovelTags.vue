<template>
  <div class="px-row px-tags">
    <span v-if="!names.length" class="px-sub">{{ tags == null ? '标签未提供' : '暂无标签' }}</span>
    <button
      v-for="t in visible"
      :key="t"
      class="px-tag"
      type="button"
      :aria-pressed="selected.includes(t)"
      @click="emit('pick', t)"
    >
      {{ selected.includes(t) ? '✓ ' : '#' }}{{ t
      }}<span v-if="translations[t] && translations[t] !== t"> · {{ translations[t] }}</span>
    </button>
    <button v-if="names.length > limit" type="button" class="px-link" :aria-expanded="open" @click="open = !open">
      {{ open ? '收起标签' : '+ ' + (names.length - visible.length) + ' 个标签' }}
    </button>
  </div>
</template>
<script setup>
import { computed, ref } from 'vue'
import { tagsOf } from '../novels'
import '../pixiv.css'
const props = defineProps({
  tags: [String, Array],
  translations: { type: Object, default: () => ({}) },
  selected: { type: Array, default: () => [] },
  limit: { type: Number, default: () => 5 }
})
const emit = defineEmits(['pick'])
const open = ref(false)
const names = computed(() =>
  tagsOf(props.tags).sort((a, b) => Number(props.selected.includes(b)) - Number(props.selected.includes(a)))
)
const visible = computed(() => (open.value ? names.value : names.value.slice(0, props.limit)))
</script>
