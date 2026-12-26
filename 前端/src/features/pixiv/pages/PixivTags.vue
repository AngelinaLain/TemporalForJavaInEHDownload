<template>
  <div class="pixiv-page">
    <PageHeading title="标签中心" eyebrow="PIXIV · TAGS" description="按已入库书籍数统计。收藏置顶，屏蔽仅影响书架展示。">
      <template #actions><el-button @click="router.push('/pixiv-gallery')">我的书架</el-button></template>
    </PageHeading>
    <form class="px-panel px-stack" @submit.prevent="load(1)">
      <div class="px-bar">
        <el-select v-model="scope" aria-label="标签范围" @change="load(1)"
          ><el-option value="" label="全部标签" /><el-option value="favorite" label="我的收藏" /><el-option
            value="blocked"
            label="已屏蔽"
        /></el-select>
        <el-input v-model.trim="term" clearable placeholder="搜索原文、Pixiv 译名或自定义别名" @clear="load(1)" />
        <el-button type="primary" native-type="submit">搜索</el-button>
      </div>
      <div v-if="related" class="px-row">
        与 #{{ related }} 同篇出现<el-button @click="relate('')">返回所有标签</el-button>
      </div>
    </form>
    <div v-loading="busy">
      <div class="px-tag-grid">
        <section v-for="t in rows" :key="t.name" class="px-panel px-stack">
          <div class="px-row px-between">
            <button class="px-link" @click="shelf(t)">
              <strong>#{{ t.name }}</strong>
            </button>
            <span class="px-sub">{{ t.count }} 本</span>
          </div>
          <div class="px-sub">
            {{ [t.alias, t.translation].filter(Boolean).join(' · ') || '暂无译名' }} {{ t.blocked ? ' · 已屏蔽' : '' }}
          </div>
          <div class="px-row">
            <el-button
              size="small"
              :type="t.favorite ? 'primary' : 'default'"
              plain
              :disabled="busy"
              @click="update({ ...t, favorite: !t.favorite })"
              >{{ t.favorite ? '★ 已收藏' : '☆ 收藏' }}</el-button
            >
            <el-button size="small" @click="relate(t.name)">相关标签</el-button>
            <el-button size="small" @click="router.push({ path: '/pixiv-search', query: { tag: t.name } })"
              >搜原站</el-button
            >
            <el-button size="small" @click="manage(t)">管理</el-button>
          </div>
        </section>
      </div>
      <el-empty v-if="!rows.length" description="暂无匹配标签" />
      <div class="px-row px-pager">
        <el-button :disabled="page === 1" @click="load(page - 1)">上一页</el-button>第 {{ page }} 页<el-button
          :disabled="rows.length < size"
          @click="load(page + 1)"
          >下一页</el-button
        >
      </div>
    </div>
    <el-dialog v-model="open" title="管理标签" width="min(420px,94vw)">
      <div class="px-stack">
        <strong>#{{ current.name }}</strong>
        <el-input v-model="current.alias" maxlength="128" clearable placeholder="自定义中文译名或别名" />
        <el-checkbox v-model="current.blocked">从书架隐藏带有此标签的书籍</el-checkbox>
      </div>
      <template #footer
        ><el-button @click="open = false">取消</el-button
        ><el-button :loading="busy" type="primary" @click="update(current)">保存</el-button></template
      >
    </el-dialog>
  </div>
</template>
<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import PageHeading from '../../../shared/components/PageHeading.vue'
import { listTags, updateTag } from '../api'
import '../pixiv.css'
const router = useRouter()
const term = ref(''),
  related = ref(''),
  scope = ref(''),
  rows = ref([]),
  page = ref(1),
  size = 36
const open = ref(false),
  current = ref({}),
  busy = ref(false)
let request = 0
async function load(n) {
  const id = ++request
  busy.value = true
  try {
    const result = await listTags({ page: n, size, scope: scope.value, term: term.value, related: related.value })
    if (id !== request) return
    rows.value = result.data || []
    page.value = n
  } finally {
    if (id === request) busy.value = false
  }
}
function manage(tag) {
  current.value = { ...tag }
  open.value = true
}
function relate(name) {
  related.value = name
  scope.value = ''
  term.value = ''
  return load(1)
}
function shelf(t) {
  router.push({ path: '/pixiv-gallery', query: { tag: t.name, blocked: t.blocked ? '1' : undefined } })
}
async function update(tag) {
  busy.value = true
  try {
    await updateTag(tag)
    open.value = false
    await load(page.value)
  } finally {
    busy.value = false
  }
}
onMounted(() => load(1))
</script>
<style scoped>
.px-tag-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(min(285px, 100%), 1fr));
  gap: 12px;
}
.px-tag-grid section {
  margin: 0;
  align-content: start;
}
</style>
