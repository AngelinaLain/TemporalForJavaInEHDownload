<template>
  <div class="pixiv-page">
    <PageHeading
      title="我的书架"
      eyebrow="PIXIV · LIBRARY"
      description="仅搜索已入库小说。合并本按书显示，点开即可查看各章。"
    >
      <template #actions>
        <el-button @click="router.push('/pixiv-tags')">标签中心</el-button>
        <el-button @click="router.push('/pixiv-collections')">管理合集</el-button>
        <el-button @click="router.push('/pixiv-library')">导入任务</el-button>
        <el-button type="primary" @click="router.push('/pixiv-search')">小说发现</el-button>
      </template>
    </PageHeading>
    <IllustrationDrawer ref="illustrations" />
    <form class="px-panel px-stack" @submit.prevent="search">
      <div class="px-bar">
        <el-select v-model="form.field" aria-label="范围"
          ><el-option v-for="(label, key) in fields" :key="key" :label="label" :value="key"
        /></el-select>
        <el-input
          v-model.trim="form.keyword"
          maxlength="200"
          clearable
          :placeholder="'搜索' + fields[form.field]"
          @clear="search"
        />
        <el-button native-type="submit" type="primary" :loading="busy">搜索书架</el-button>
        <el-button @click="clear">重置</el-button>
      </div>
      <button
        class="px-link px-mobile-action"
        type="button"
        aria-controls="shelf-advanced"
        :aria-expanded="expanded"
        @click="expanded = !expanded"
      >
        {{ expanded ? '收起筛选 ▴' : '标签、作者、合集与排序 ▾' }}
      </button>
      <div id="shelf-advanced" class="px-stack" :class="{ 'px-folded': !expanded }">
        <div class="px-fields">
          <label>包含标签<TagInput v-model="form.tags" :choices="choices" /></label>
          <label>作者<el-input v-model.trim="form.author" placeholder="作者名或 ID" maxlength="255" clearable /></label>
          <label
            >合集<el-select v-model="form.collectionId" clearable placeholder="全部合集" @change="search">
              <el-option label="未分类" :value="-1" /><el-option
                v-for="c in collections"
                :key="c.id"
                :value="c.id"
                :label="c.name"
              /> </el-select
          ></label>
          <label
            >排序<el-select v-model="form.sort" @change="search">
              <el-option label="最近更新" value="latest" /><el-option label="最早更新" value="earliest" />
              <el-option label="匹配篇幅最长" value="length" /><el-option
                label="匹配篇最高收藏"
                value="bookmarks"
              /> </el-select
          ></label>
        </div>
        <NovelTags
          v-if="choices.length"
          :tags="choices.slice(0, 10).map((t) => t.name)"
          :translations="aliases"
          :selected="form.tags"
          :limit="8"
          @pick="pick"
        />
        <details>
          <summary>
            更多条件 · {{ form.options.anyTag ? '任一标签' : '全部标签' }}{{ advanced ? ' · 已启用筛选' : '' }}
          </summary>
          <NovelFilters v-model="form.options" :choices="choices" />
          <el-checkbox v-model="form.showBlocked">显示已屏蔽的书籍</el-checkbox>
          <div class="px-sub">
            包含条件按单篇或同一章判断。排除与屏蔽标签对整本书生效。缺少收藏数据的旧书不参与最低收藏数筛选。
          </div>
        </details>
        <el-button class="px-mobile-action" type="primary" native-type="submit" :loading="busy">应用筛选</el-button>
      </div>
    </form>
    <section ref="results" v-loading="busy" class="px-panel px-stack">
      <div class="px-row px-between">
        <div class="px-count" role="status">共 {{ total }} 本 · 第 {{ page }} / {{ pages }} 页</div>
        <div class="px-row">
          <el-checkbox
            v-if="books.length"
            :model-value="ids.length === books.length"
            @change="ids = $event ? books.map((b) => b.key) : []"
            >全选本页</el-checkbox
          >
          <el-button v-if="ids.length" @click="assign(chosen)">管理分类（{{ ids.length }}）</el-button>
          <el-button @click="illustrations.open(chosen)">插图检查{{ ids.length ? '（' + ids.length + '）' : '' }}</el-button>
          <el-button @click="load(page)">刷新</el-button>
        </div>
      </div>
      <div v-if="applied" class="px-sub">{{ applied }}</div>
      <el-empty v-if="!books.length" description="未找到书籍，试试放宽条件或检查屏蔽标签" :image-size="68" />
      <div v-else>
        <article v-for="book in books" :key="book.key" class="px-book">
          <NovelCover :url="book.coverUrl" />
          <div class="px-stack">
            <div class="px-row px-between">
              <h3>{{ book.title }}</h3>
              <el-checkbox v-model="ids" :value="book.key">选择</el-checkbox>
            </div>
            <div class="px-row px-sub">
              <button class="px-link" @click="byAuthor(book)">
                {{ book.authorName || '未知作者' }}
              </button>
              <span>{{
                book.merged ? '合并本 · ' + book.chapters.length + ' 章' : book.seriesId ? '系列分册' : '单篇'
              }}</span>
              <span>{{ book.textLength.toLocaleString() }} 字</span>
              <span v-if="!book.merged && book.details.bookmark_count != null"
                >{{ book.details.bookmark_count }} 收藏</span
              >
              <span>{{ dateOnly(book.updatedAt) }} 更新</span>
              <span>{{ book.collectionNames.join('、') || '未分类' }}</span>
            </div>
          </div>
          <div class="px-stack px-wide">
            <p v-if="book.caption" class="px-desc" :class="{ 'px-clamp': !book.open }">{{ plain(book.caption) }}</p>
            <NovelTags
              :tags="book.tags"
              :translations="{ ...book.details.translations, ...aliases }"
              :selected="form.tags"
              @pick="pick"
            />
            <div class="px-row">
              <a
                v-if="book.komgaUrl"
                :href="book.komgaUrl"
                target="_blank"
                rel="noopener noreferrer"
                class="el-button el-button--primary"
                >在 Komga 打开 ↗</a
              >
              <span v-else class="px-sub">暂无 Komga 链接</span>
              <el-button :aria-expanded="!!book.open" @click="book.open = !book.open">{{
                book.open ? '收起' : book.merged ? '展开章节' : '作品详情'
              }}</el-button>
              <el-button @click="assign([book])">管理分类</el-button>
              <el-button @click="illustrations.open([book])">检查与补图</el-button>
              <el-button v-if="book.tags.length" text @click="similar(book)">相似题材</el-button>
            </div>
            <div v-if="book.open" class="px-stack">
              <div v-if="book.komgaUrl" class="px-row px-sub">
                <el-button :loading="book.checking" @click="progress(book)">查看 Komga 进度</el-button>
                <span aria-live="polite">服务端 API 账号 · {{ book.progress || '点击查询' }}</span>
              </div>
              <div v-for="c in book.chapters" :key="c.novelId" class="px-inset px-stack">
                <div class="px-row px-between">
                  <strong>{{ c.seriesOrder ? '第 ' + c.seriesOrder + ' 章 · ' : '' }}{{ c.title }}</strong>
                  <el-tag v-if="c.matched && applied && book.merged">符合条件</el-tag>
                  <a class="px-link" :href="c.sourceUrl" target="_blank" rel="noopener noreferrer"
                    >Pixiv #{{ c.novelId }} ↗</a
                  >
                </div>
                <span class="px-sub"
                  >{{ c.authorName }} · {{ c.textLength }} 字 · {{ c.collectionNames?.join('、') || '未分类' }}
                  <template v-if="parsed(c.details).bookmark_count != null">
                    · {{ parsed(c.details).bookmark_count }} 收藏</template
                  >
                  <template v-if="parsed(c.details).view_count != null">
                    · {{ parsed(c.details).view_count }} 浏览</template
                  >
                  <template v-if="parsed(c.details).published_at">
                    · {{ dateOnly(parsed(c.details).published_at) }} 发布</template
                  ></span
                >
                <p v-if="c.caption && book.merged" class="px-desc">{{ plain(c.caption) }}</p>
                <NovelTags
                  :tags="c.tags"
                  :limit="99"
                  :translations="{ ...parsed(c.details).translations, ...aliases }"
                  :selected="form.tags"
                  @pick="pick"
                />
                <div class="px-row">
                  <el-button :loading="c.refreshing" @click="refreshMetadata(c, book)">从 Pixiv 刷新标签与热度</el-button>
                  <el-button v-if="book.merged" @click="assign([{ chapters: [c] }])">管理本章分类</el-button>
                </div>
              </div>
            </div>
          </div>
        </article>
      </div>
      <div v-if="pages > 1" class="px-row px-pager">
        <el-button :disabled="page <= 1" @click="load(page - 1)">上一页</el-button>
        <span>{{ page }} / {{ pages }}</span>
        <el-button :disabled="page >= pages" @click="load(page + 1)">下一页</el-button>
      </div>
    </section>
    <el-dialog v-model="dialog" title="管理合集分类" width="min(460px,94vw)">
      <div class="px-stack">
        <span>{{ move ? '将替换原有合集分类' : '加入合集' }} · 共 {{ chapters.length }} 篇，归档路径保持不变</span>
        <el-select v-model="target" placeholder="选择目标合集"
          ><el-option v-for="c in collections" :key="c.id" :value="c.id" :label="c.name"
        /></el-select>
        <el-button v-if="!collections.length" @click="router.push('/pixiv-collections')">创建合集</el-button>
      </div>
      <template #footer
        ><el-button @click="dialog = false">取消</el-button
        ><el-button type="primary" :disabled="!target" :loading="saving" @click="save">{{
          move ? '确认替换' : '加入合集'
        }}</el-button></template
      >
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref, nextTick } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import NovelTags from '../components/NovelTags.vue'
import TagInput from '../components/TagInput.vue'
import NovelFilters from '../components/NovelFilters.vue'
import NovelCover from '../components/NovelCover.vue'
import IllustrationDrawer from '../components/IllustrationDrawer.vue'
const illustrations = ref(null)
import * as api from '../api'
import { dateOnly, options, parsed, plain, shelfBook } from '../novels'
const router = useRouter(),
  route = useRoute()
const expanded = ref(false)
const fields = { all: '标题与简介', title: '标题与系列名', caption: '简介', id: '小说或系列 ID' }
const empty = () => ({
  keyword: '',
  field: 'all',
  author: '',
  collectionId: null,
  tags: [],
  options: options(),
  sort: 'latest',
  showBlocked: false
})
const form = ref(empty()),
  query = ref(empty()),
  choices = ref([]),
  collections = ref([]),
  busy = ref(false)
const books = ref([]),
  ids = ref([]),
  page = ref(1),
  total = ref(0),
  size = 20
const pages = computed(() => Math.max(1, Math.ceil(total.value / size)))
const aliases = computed(() =>
  Object.fromEntries(choices.value.filter((t) => t.alias || t.translation).map((t) => [t.name, t.alias || t.translation]))
)
const chosen = computed(() => books.value.filter((b) => ids.value.includes(b.key)))
const advanced = computed(
  () => form.value.showBlocked || JSON.stringify(form.value.options) !== JSON.stringify(options())
)
const applied = computed(() => {
  const q = query.value,
    o = q.options
  return [
    q.keyword && fields[q.field] + '含「' + q.keyword + '」',
    q.author,
    q.tags.join(o.anyTag ? ' 或 ' : ' 且 '),
    o.excludeTags.length ? '排除 ' + o.excludeTags.join('、') : '',
    q.collectionId === -1 ? '未分类' : collections.value.find((c) => c.id === q.collectionId)?.name,
    { series: '系列章节', single: '单篇' }[o.kind],
    o.minLength != null ? '至少 ' + o.minLength + ' 字' : '',
    o.maxLength != null ? '最多 ' + o.maxLength + ' 字' : '',
    o.minBookmarks != null ? '至少 ' + o.minBookmarks + ' 收藏' : '',
    q.showBlocked ? '包含已屏蔽作品' : ''
  ]
    .filter(Boolean)
    .join(' · ')
})
const results = ref(null) // Scroll to matches after an explicit filter change.
let version = 0
async function load(n, filters = query.value, scroll = true) {
  const v = ++version
  busy.value = true
  try {
    const result = (await api.searchShelf({ ...filters, page: n, size })).data
    if (v !== version) return
    if (n > 1 && !result.books.length) return load(1, filters)
    query.value = filters
    ids.value = []
    page.value = n
    total.value = result.total
    books.value = result.books.map(shelfBook)
    await nextTick()
    if (scroll && window.matchMedia('(max-width:720px)').matches) results.value?.scrollIntoView({ block: 'start' })
  } finally {
    if (v === version) busy.value = false
  }
}
function search(scroll = true) {
  const o = form.value.options
  if (o.minLength != null && o.maxLength != null && o.minLength > o.maxLength) return ElMessage.warning('请检查字数范围')
  return load(1, JSON.parse(JSON.stringify(form.value)), scroll !== false)
}
function clear() {
  form.value = empty()
  return search()
}
function byAuthor(book) {
  form.value.author = book.authorId || book.authorName || ''
  return search()
}
function pick(t) {
  const tags = form.value.tags
  if (tags.includes(t)) tags.splice(tags.indexOf(t), 1)
  else if (tags.length < 10) tags.push(t)
  else return ElMessage.warning('最多选择 10 个标签')
  return search()
}
function similar(book) {
  form.value = empty()
  form.value.tags = book.tags.slice(0, 10)
  form.value.options.anyTag = true
  return search()
}
const chapters = ref([]),
  target = ref(null),
  dialog = ref(false),
  saving = ref(false)
const move = computed(() => chapters.value.some((c) => c.collectionNames?.length))
function assign(items) {
  chapters.value = items.flatMap((b) => b.chapters)
  if (chapters.value.length > 100) return ElMessage.warning('单次最多处理 100 篇，请减少选择或展开章节逐篇操作')
  target.value = null
  dialog.value = true
}
async function refreshMetadata(chapter, book) {
  chapter.refreshing = true
  try {
    await api.refreshMetadata(chapter.novelId)
    await load(page.value, query.value, false)
    const updated = books.value.find((b) => b.key === book.key)
    if (updated) updated.open = true
    ElMessage.success('已更新本地书架，EPUB 与 Komga 保持原样')
    choices.value = (await api.listTags({ size: 150 })).data || []
  } finally {
    chapter.refreshing = false
  }
}
async function progress(book) {
  book.checking = true
  try {
    const { page, pages, completed } = (await api.readProgress(book.novelId)).data
    book.progress = completed
      ? '已读完'
      : page > 0
        ? '第 ' + page + ' 页' + (pages ? ' / 共 ' + pages + ' 页' : '')
        : '未开始'
  } catch {
    book.progress = '暂时无法获取'
  } finally {
    book.checking = false
  }
}
async function save() {
  saving.value = true
  try {
    const action = move.value ? api.moveCollectionBooks : api.addCollectionBooks
    await action(
      target.value,
      chapters.value.map((c) => c.novelId)
    )
    ElMessage.success('合集分类已更新')
    dialog.value = false
    await load(page.value)
  } finally {
    saving.value = false
  }
}
onMounted(() => {
  if (route.query.id) {
    form.value.field = 'id'
    form.value.keyword = String(route.query.id)
  }
  if (route.query.tag) form.value.tags = [String(route.query.tag)]
  if (route.query.collection) form.value.collectionId = Number(route.query.collection)
  if (route.query.blocked === '1') form.value.showBlocked = true
  return Promise.allSettled([
    search(false),
    api.listCollections().then((r) => (collections.value = r.data || [])),
    api.listTags({ size: 150 }).then((r) => (choices.value = r.data || []))
  ])
})
</script>
