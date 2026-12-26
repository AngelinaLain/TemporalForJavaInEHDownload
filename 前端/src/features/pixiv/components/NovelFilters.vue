<template>
  <div class="px-fields">
    <label
      >多标签关系<el-select v-model="opt.anyTag"
        ><el-option label="全部满足（同一篇）" :value="false" /><el-option label="任一满足" :value="true" /></el-select
    ></label>
    <label
      >排除标签<TagInput v-model="opt.excludeTags" :choices="choices" :limit="20" placeholder="不包含这些标签"
    /></label>
    <label
      >作品类型<el-select v-model="opt.kind"
        ><el-option label="全部作品" value="" /><el-option label="单篇" value="single" /><el-option
          label="系列章节"
          value="series" /></el-select
    ></label>
    <label
      >最少字数<el-input-number
        v-model="opt.minLength"
        :precision="0"
        :min="0"
        :max="99999999"
        :controls="false"
        placeholder="不限"
    /></label>
    <label
      >最多字数<el-input-number
        v-model="opt.maxLength"
        :precision="0"
        :min="0"
        :max="99999999"
        :controls="false"
        placeholder="不限"
    /></label>
    <label
      >最低收藏数<el-input-number
        v-model="opt.minBookmarks"
        :precision="0"
        :min="0"
        :max="99999999"
        :controls="false"
        placeholder="不限"
    /></label>
  </div>
</template>
<script setup>
import TagInput from './TagInput.vue'
defineProps({ choices: Array })
const opt = defineModel({ type: Object, required: true })
</script>
