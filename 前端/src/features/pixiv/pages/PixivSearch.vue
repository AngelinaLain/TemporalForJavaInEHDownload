<template>
  <div class="pixiv-page">
    <PageHeading title="小说发现" eyebrow="PIXIV · DISCOVER" description="检索 Pixiv 在线作品。导入时才下载正文和插图。">
      <template #actions
        ><el-button @click="router.push('/pixiv-gallery')">我的书架</el-button
        ><el-button @click="router.push('/pixiv-subscriptions')">订阅中心</el-button
        ><el-button @click="router.push('/pixiv-accounts')">账号池</el-button></template
      >
    </PageHeading>
    <el-alert
      v-if="!ready && !initial"
      type="warning"
      title="没有可用的 Pixiv 账号，请先授权或等待冷却结束。"
      :closable="false"
    />
    <form class="px-panel px-stack" @submit.prevent="submit">
      <details v-if="saved.length">
        <summary>常用检索（本机 {{ saved.length }}）</summary>
        <div class="px-stack">
          <div v-for="(s, i) in saved" :key="i" class="px-row px-between">
            <button type="button" class="px-link" @click="restore(s)">{{ description(s) }}</button>
            <el-button text @click="persist(saved.filter((_, j) => j !== i))">移除</el-button>
          </div>
        </div>
      </details>
      <div class="px-row" aria-label="检索方式">
        <button
          v-for="(label, id) in modes"
          :key="id"
          type="button"
          class="px-tag"
          :aria-pressed="mode === id"
          @click="mode = id"
        >
          {{ label }}
        </button>
      </div>
      <div v-if="mode === 'search'" class="px-fields">
        <label
          >关键词范围<el-input v-if="draft.authorId" disabled model-value="标题与简介" /><el-select
            v-else
            v-model="draft.searchTarget"
          >
            <el-option v-for="(v, k) in scopes" :key="k" :value="k" :label="v" /> </el-select
        ></label>
        <label
          >关键词<el-input
            v-model.trim="draft.keyword"
            clearable
            maxlength="200"
            :placeholder="draft.authorId ? '作者作品标题或简介' : scopes[draft.searchTarget]"
        /></label>
        <label>包含标签<TagInput v-model="draft.tags" :choices="choices" /></label>
        <label
          >作者 ID<el-input v-model.trim="draft.authorId" clearable inputmode="numeric" placeholder="精确指定作者"
        /></label>
      </div>
      <div v-else class="px-bar">
        <el-input
          v-model.trim="direct[mode]"
          clearable
          :inputmode="mode === 'author' ? 'text' : 'numeric'"
          :placeholder="prompts[mode]"
          :aria-label="modes[mode]"
          maxlength="200"
        />
      </div>
      <details v-if="mode === 'search'">
        <summary>
          更多条件 · {{ draft.options.anyTag ? '任一标签' : '全部标签' }}{{ advanced ? ' · 已启用筛选' : '' }}
        </summary>
        <div class="px-stack">
          <NovelFilters v-model="draft.options" :choices="choices" />
          <div class="px-fields">
            <label
              >作者名包含<el-input v-model.trim="draft.authorName" clearable placeholder="在结果中筛选作者名"
            /></label>
            <label
              >排序<el-select v-model="draft.sort" :disabled="!!draft.authorId"
                ><el-option value="date_desc" label="最新优先" /><el-option
                  value="date_asc"
                  label="最早优先" /></el-select
            ></label>
          </div>
        </div>
      </details>
      <div class="px-row px-between">
        <span class="px-sub">{{ hint }}</span>
        <div class="px-row">
          <el-button @click="reset">清空</el-button
          ><el-button :loading="busy" :disabled="!ready" native-type="submit" type="primary">{{
            mode === 'author' ? '查找作者' : '开始检索'
          }}</el-button>
        </div>
      </div>
    </form>
    <section ref="results" v-if="active" v-loading="busy" class="px-panel px-stack">
      <header class="px-row px-between">
        <strong>{{ heading }}</strong>
        <el-button v-if="active.mode === 'search'" :disabled="busy" @click="remember">保存到本机</el-button>
        <el-button v-if="active.mode === 'series' || active.mode === 'search'" :disabled="busy" @click="subscribe"
          >订阅{{ active.mode === 'series' ? '系列' : '此检索' }}</el-button
        >
      </header>
      <div v-if="active.mode === 'author'">
        <div v-for="a in authors" :key="a.id" class="px-row px-between px-inset">
          <div>
            <strong>{{ a.name }}</strong> <span class="px-sub">@{{ a.account }} · ID {{ a.id }}</span>
          </div>
          <el-button @click="byAuthor(a.id)">查看作品</el-button>
        </div>
        <el-empty v-if="!authors.length" description="未找到作者" :image-size="60" />
      </div>
      <template v-else>
        <div class="px-row px-between">
          <span class="px-sub" role="status">{{ report }}</span>
          <div class="px-bar px-destination">
            <el-select v-model="collectionId" clearable placeholder="导入至默认书库" aria-label="导入合集"
              ><el-option v-for="item in collections" :key="item.id" :label="item.name" :value="item.id"
            /></el-select>
            <el-button v-if="selected.length" :disabled="!!importing" @click="batch"
              >导入选中 {{ selected.length }} 篇</el-button
            >
          </div>
        </div>
        <div v-if="rows.length" class="px-row px-between">
          <el-checkbox v-model="hideImported">隐藏已入库（本页 {{ importedCount }} 篇）</el-checkbox>
          <button class="px-link" :disabled="importing || busy" @click="refreshStatus">刷新入库状态</button>
        </div>
        <div v-if="active.mode === 'series' && rows.length" class="px-row">
          <el-button
            v-if="!merged.has(active.id)"
            type="primary"
            :disabled="!!importing"
            @click="start(rows[0], 'MERGED')"
            >整部合并为一本</el-button
          >
          <template v-else>
            <el-tag type="success">已合并入库</el-tag>
            <el-button
              v-if="rows.some((r) => !statuses[r.novel_id])"
              :disabled="importing"
              @click="start(rows[0], 'MERGED')"
              >重建合并本以收录新章</el-button
            >
          </template>
          <el-button :disabled="!!importing" @click="start(rows[0], 'SPLIT')">整部按章节分册</el-button>
        </div>
        <el-empty
          v-if="!rows.length"
          :description="
            hasNext ? '这几页没有符合筛选条件的作品，可继续向后查找' : '未找到作品，试试减少条件或更换关键词范围'
          "
          :image-size="64"
        />
        <el-empty v-else-if="!visibleRows.length" description="本页作品均已入库" :image-size="64" />
        <div v-else>
          <article v-for="row in visibleRows" :key="row.novel_id" class="px-book">
            <NovelCover :url="row.cover_url" />
            <div class="px-stack">
              <div class="px-row px-between">
                <h3>
                  <a
                    class="px-link"
                    :href="'https://www.pixiv.net/novel/show.php?id=' + row.novel_id"
                    target="_blank"
                    rel="noopener noreferrer"
                    >{{ row.series_order ? '第 ' + row.series_order + ' 章 · ' : '' }}{{ row.title || row.novel_id }} ↗</a
                  >
                </h3>
                <el-tag
                  v-if="statuses[row.novel_id]"
                  :type="statuses[row.novel_id] === 'FAILED' ? 'danger' : 'success'"
                  >{{ statusText(statuses[row.novel_id]) }}</el-tag
                >
              </div>
              <div class="px-row px-sub">
                <button v-if="row.author_id" class="px-link" @click="byAuthor(row.author_id)">
                  {{ row.author_name || row.author_id }}
                </button>
                <span>#{{ row.novel_id }}</span>
                <span v-if="row.details?.text_length != null">{{ row.details.text_length }} 字</span>
                <span v-if="row.details?.bookmark_count != null">{{ row.details.bookmark_count }} 收藏</span>
                <span v-if="row.details?.view_count != null">{{ row.details.view_count }} 浏览</span>
                <span>{{ dateOnly(row.details?.published_at) }}</span>
              </div>
              <button v-if="row.series_id && active.mode !== 'series'" class="px-link" @click="series(row.series_id)">
                系列 · {{ row.details?.series_title || row.series_id }} ›
              </button>
            </div>
            <div class="px-stack px-wide">
              <p v-if="row.caption" class="px-desc" :class="{ 'px-clamp': !row.open }">{{ plain(row.caption) }}</p>
              <NovelTags :tags="row.tags" :translations="row.details?.translations" :selected="draft.tags" @pick="pick" />
              <div class="px-row">
                <el-button
                  v-if="statuses[row.novel_id] === 'IMPORTED'"
                  @click="router.push({ path: '/pixiv-gallery', query: { id: row.novel_id } })"
                  >在书架查看</el-button
                >
                <el-checkbox v-if="available(statuses[row.novel_id])" v-model="selected" :value="row.novel_id"
                  >选择</el-checkbox
                >
                <el-button
                  v-if="row.tags == null || (!row.tags.length && active.mode === 'series' && !row.checked)"
                  :loading="row.checking"
                  @click="supplement(row)"
                  >获取标签</el-button
                >
                <el-button v-if="row.caption" text @click="row.open = !row.open">{{
                  row.open ? '收起简介' : '完整简介'
                }}</el-button>
                <el-button
                  v-if="available(statuses[row.novel_id])"
                  type="primary"
                  plain
                  :disabled="!!importing"
                  @click="start(row)"
                  >导入单篇</el-button
                >
                <template v-if="row.series_id && active.mode !== 'series'">
                  <el-button v-if="!merged.has(row.series_id)" :disabled="!!importing" @click="start(row, 'MERGED')"
                    >合并一本</el-button
                  >
                  <el-tag v-else>系列已合并</el-tag>
                  <el-button :disabled="!!importing" @click="start(row, 'SPLIT')">分册导入</el-button>
                </template>
              </div>
            </div>
          </article>
        </div>
      </template>
      <div class="px-row px-pager">
        <el-button v-if="history.length" :disabled="busy" @click="previous">上一页</el-button>
        <el-button v-if="hasNext" :disabled="busy" @click="next">{{
          active.mode === 'series' ? '更多章节' : '下一页'
        }}</el-button>
      </div>
    </section>
  </div>
</template>

<script setup>
import { computed, nextTick, onMounted, reactive, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as api from '../api'
import NovelFilters from '../components/NovelFilters.vue'
import TagInput from '../components/TagInput.vue'
import NovelTags from '../components/NovelTags.vue'
import NovelCover from '../components/NovelCover.vue'
import { available, dateOnly, options, plain, statusText } from '../novels'

import { description, fetchNovelPage, scopes, subscriptionDraft } from '../novelSearch'
import { useNovelImports } from '../composables/useNovelImports'
import { useSavedSearches } from '../composables/useSavedSearches'

function restore(q) {
  mode.value = 'search'
  draft.value = JSON.parse(JSON.stringify(q))
  return submit()
}
const router = useRouter(),
  route = useRoute()
const modes = { search: '条件检索', author: '找作者', novel: '单篇 ID', series: '系列 ID' }
const prompts = {
  author: '输入作者名，再从候选中选择',
  novel: '输入小说 ID 或 Pixiv 小说链接',
  series: '输入系列 ID 或 Pixiv 系列链接'
}
const empty = () => ({
  keyword: '',
  tags: [],
  authorId: '',
  authorName: '',
  searchTarget: 'keyword',
  sort: 'date_desc',
  options: options()
})
const draft = ref(empty()),
  mode = ref('search'),
  direct = reactive({ author: '', novel: '', series: '' })
const results = ref(null)
const ready = ref(false),
  initial = ref(true),
  busy = ref(false)
const rows = ref([]),
  authors = ref([]),
  selected = ref([])
const active = ref(null),
  heading = ref(''),
  report = ref(''),
  history = ref([]),
  hasNext = ref(false),
  cursor = ref(null),
  nextCursor = ref(null)
const collections = ref([]),
  collectionId = ref(null),
  popular = ref([])
const { saved, persist, remember } = useSavedSearches(active)
const { importing, statuses, merged, refreshStatus, start, batch } = useNovelImports({ rows, selected, collectionId, busy })
const hideImported = ref(false)
const importedCount = computed(() => rows.value.filter((r) => statuses.value[r.novel_id] === 'IMPORTED').length)
const visibleRows = computed(() =>
  hideImported.value ? rows.value.filter((r) => statuses.value[r.novel_id] !== 'IMPORTED') : rows.value
)
const advanced = computed(
  () => JSON.stringify(draft.value.options) !== JSON.stringify(options()) || draft.value.authorName
)
const choices = computed(() => {
  const map = new Map(popular.value.map((t) => [t.name, t]))
  for (const row of rows.value)
    for (const name of row.tags || [])
      if (!map.has(name)) map.set(name, { name, translation: row.details?.translations?.[name] })
  return [...map.values()]
})
const hint = computed(() => {
  const d = draft.value
  if (mode.value !== 'search') return prompts[mode.value]
  if (d.authorId) return '按作者 ID 获取作品，使用原站顺序。关键词只匹配标题与简介。'
  return (d.keyword ? 'Pixiv 按所选范围检索。' : '仅填标签时按完整标签检索。') + '标签组合、作者名和数值条件会逐页复筛。'
})
function reset() {
  if (busy.value || importing.value) return
  hideImported.value = false
  active.value = null
  rows.value = []
  selected.value = []
  history.value = []
  draft.value = empty()
  Object.keys(direct).forEach((k) => (direct[k] = ''))
  mode.value = 'search'
}
function submit() {
  if (busy.value || importing.value || !ready.value) return
  const q = JSON.parse(JSON.stringify(draft.value))
  if (mode.value === 'search') {
    if (!q.authorId && !q.keyword && !q.tags.length) {
      if (q.authorName) {
        direct.author = q.authorName
        mode.value = 'author'
        return submit()
      }
      return ElMessage.warning('请输入关键词、标签或作者 ID')
    }
    if (q.authorId && !/^[1-9]\d{0,19}$/.test(q.authorId)) return ElMessage.warning('请填写有效作者 ID')
    if (q.options.minLength != null && q.options.maxLength != null && q.options.minLength > q.options.maxLength)
      return ElMessage.warning('最少字数不能大于最多字数')
    if (q.tags.some((t) => t.length > 64)) return ElMessage.warning('单个标签最多 64 字')
    if (q.authorId) q.sort = 'date_desc'
    return load({ mode: 'search', q }, 0)
  }
  if (mode.value === 'author') {
    if (!direct.author) return ElMessage.warning('请输入作者名')
    return load({ mode: 'author', q: { authorName: direct.author, searchTarget: 'users' } }, 0)
  }
  const raw = direct[mode.value]
  const id = Number(
    raw.match(mode.value === 'series' ? /novel\/series\/(\d+)/ : /show\.php\?id=(\d+)/)?.[1] ||
      (/^\d+$/.test(raw) ? raw : '')
  )
  if (!Number.isSafeInteger(id) || id <= 0) return ElMessage.warning('请检查 ID 或链接类型')
  return load({ mode: mode.value, id }, null)
}
async function load(request, offset, direction = 'new') {
  if (busy.value || importing.value) return
  busy.value = true
  try {
    const { items, candidates, more, next, title, info, append, state } =
      await fetchNovelPage(api, request, offset, rows.value.length)
    statuses.value = { ...(append ? statuses.value : {}), ...state.novels }
    merged.value = new Set([...(append ? merged.value : []), ...(state.mergedSeriesIds || [])].map(Number))
    if (direction === 'new') history.value = []
    if (direction === 'next' && !append) history.value.push(cursor.value)
    if (direction === 'previous') history.value.pop()
    if (!append) selected.value = []
    const list = append ? [...rows.value, ...items] : items
    rows.value = [...new Map(list.map((r) => [r.novel_id, r])).values()]
    authors.value = candidates
    heading.value = title
    report.value = info
    active.value = request
    hasNext.value = more
    cursor.value = offset
    nextCursor.value = next
    await nextTick()
    if (!append && window.matchMedia('(max-width:720px)').matches) results.value?.scrollIntoView({ block: 'start' })
  } finally {
    busy.value = false
  }
}
function next() {
  return load(active.value, nextCursor.value, 'next')
}
function previous() {
  return load(active.value, history.value.at(-1), 'previous')
}
function byAuthor(id) {
  reset()
  draft.value.authorId = String(id)
  return submit()
}
function series(id) {
  mode.value = 'series'
  direct.series = String(id)
  return submit()
}
function pick(t) {
  mode.value = 'search'
  const tags = draft.value.tags
  if (tags.includes(t)) tags.splice(tags.indexOf(t), 1)
  else if (tags.length < 10) tags.push(t)
  else return ElMessage.warning('最多选择 10 个标签')
  if (tags.length || draft.value.keyword || draft.value.authorId) return submit()
  active.value = null
  rows.value = []
  selected.value = []
}
async function supplement(row) {
  row.checking = true
  try {
    Object.assign(row, (await api.lookupNovel(row.novel_id)).data, {
      series_id: row.series_id,
      series_order: row.series_order,
      checked: true
    })
  } finally {
    row.checking = false
  }
}
function subscribe() {
  const draft = subscriptionDraft(active.value, heading.value, selected.value, collectionId.value)
  sessionStorage.setItem('pixiv-subscription-draft', JSON.stringify(draft))
  router.push({ path: '/pixiv-subscriptions', query: { create: '1' } })
}
onMounted(async () => {
  if (route.query.tag) draft.value.tags = [String(route.query.tag)]
  await Promise.allSettled([
    api.listCollections().then((r) => (collections.value = r.data || [])),
    api.listTags({ size: 100 }).then((r) => (popular.value = r.data || [])),
    api
      .listAccounts()
      .then(
        (r) =>
          (ready.value = (r.data || []).some(
            (a) =>
              ['ACTIVE', 'RATE_LIMITED'].includes(a.status) &&
              (!a.cooldownUntil || new Date(a.cooldownUntil) < new Date())
          ))
      )
  ])
  initial.value = false
})
</script>
