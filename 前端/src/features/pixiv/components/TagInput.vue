<template>
  <el-select
    v-model="model"
    multiple
    filterable
    allow-create
    default-first-option
    clearable
    :multiple-limit="limit"
    :placeholder="placeholder"
    :aria-label="placeholder"
  >
    <el-option v-for="tag in choices" :key="tag.name" :value="tag.name" :label="tagLabel(tag)" />
  </el-select>
</template>
<script setup>
import { tagLabel } from '../novels'
defineProps({
  choices: { type: Array, default: () => [] },
  placeholder: { type: String, default: '标签全名，回车添加' },
  limit: { type: Number, default: 10 }
})
const model = defineModel({ type: Array, required: true })
</script>
