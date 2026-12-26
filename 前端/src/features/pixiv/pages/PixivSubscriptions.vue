<template>
  <div class="pixiv-page">
    <PageHeading
      title="Pixiv 小说订阅"
      eyebrow="NOVEL RSS"
      description="定时检查检索条件或小说系列，将新增内容导入指定合集。"
    >
      <template #actions
        ><el-button @click="router.push('/pixiv-search')">检索小说</el-button
        ><el-button type="primary" @click="openCreate">新建订阅</el-button></template
      >
    </PageHeading>
    <div v-loading="loading" class="px-stack">
      <article v-for="row in subscriptions" :key="row.id" class="px-panel px-stack">
        <div class="px-row px-between">
          <strong>{{ row.name }}</strong
          ><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '运行中' : '已暂停' }}</el-tag>
        </div>
        <div v-if="row.scope === 'SERIES'">
          系列 #{{ row.seriesId }} · {{ row.seriesImportMode === 'SPLIT' ? '按章节分册' : '合并一本' }}
        </div>
        <div v-else class="px-stack">
          <div>
            {{
              [
                row.keyword,
                row.authorName,
                row.authorId && '作者 #' + row.authorId,
                parsed(row.searchOptions).anyTag ? '任一标签' : '全部标签'
              ]
                .filter(Boolean)
                .join(' · ')
            }}
          </div>
          <NovelTags
            v-if="parseTags(row.tags).length"
            :tags="row.tags"
            @pick="(t) => router.push({ path: '/pixiv-search', query: { tag: t } })"
          />
        </div>
        <div class="px-row px-sub">
          <span>{{ collectionName(row.collectionId) }}</span
          ><span>每 {{ row.intervalMinutes }} 分钟</span> <span>{{ row.autoImport ? '自动导入' : '仅记录' }}</span
          ><span>上次检查 {{ formatDate(row.lastPollAt) }}</span>
        </div>
        <p v-if="row.lastError" class="px-desc">{{ row.lastError }}</p>
        <div class="px-row">
          <el-button @click="showItems(row)">记录</el-button><el-button @click="openEdit(row)">编辑</el-button>
          <el-button :loading="polling === row.id" @click="poll(row)">立即检查</el-button>
          <el-button type="danger" text @click="remove(row)">删除</el-button>
        </div>
      </article>
      <el-empty v-if="!subscriptions.length" description="暂无小说订阅" />
    </div>
    <el-dialog v-model="dialog" :title="editingId ? '编辑小说订阅' : '新建小说订阅'" width="min(640px, 96vw)">
      <el-form label-width="110px" @submit.prevent="save">
        <el-form-item label="名称"><el-input v-model="form.name" maxlength="120" /></el-form-item>
        <el-form-item label="订阅类型"
          ><el-radio-group v-model="form.scope"
            ><el-radio-button value="SEARCH">检索</el-radio-button
            ><el-radio-button value="SERIES">系列</el-radio-button></el-radio-group
          ></el-form-item
        >
        <template v-if="form.scope === 'SEARCH'">
          <el-form-item label="关键词"><el-input v-model="form.keyword" placeholder="关键词、标题或正文" /></el-form-item>
          <el-form-item label="标签"
            ><el-select
              v-model="form.tags"
              multiple
              filterable
              allow-create
              default-first-option
              placeholder="输入多个标签后按回车"
              style="width: 100%"
              ><el-option v-for="tag in form.tags" :key="tag" :value="tag" :label="tag" /></el-select
          ></el-form-item>
          <el-form-item label="作者 ID"><el-input v-model="form.authorId" placeholder="Pixiv 作者 ID" /></el-form-item>
          <el-form-item v-if="form.authorId" label="检索方式">按作者获取作品，关键词只匹配标题和简介</el-form-item>
          <el-form-item label="作者名"
            ><el-input v-model="form.authorName" placeholder="可选，进一步筛选"
          /></el-form-item>
          <el-form-item v-if="!form.authorId" label="检索范围"
            ><el-select v-model="form.searchTarget"
              ><el-option label="标签部分匹配" value="partial_match_for_tags" /><el-option
                label="标签完全匹配"
                value="exact_match_for_tags" /><el-option label="正文" value="text" /><el-option
                label="关键词"
                value="keyword" /></el-select
          ></el-form-item>
          <NovelFilters v-model="form.options" />
        </template>
        <template v-else
          ><el-form-item label="系列 ID"><el-input v-model="form.seriesId" placeholder="Pixiv 系列 ID" /></el-form-item
          ><el-form-item label="系列标题"><el-input v-model="form.seriesTitle" /></el-form-item
          ><el-form-item label="导入方式"
            ><el-radio-group v-model="form.seriesImportMode"
              ><el-radio value="MERGED">合并为一本</el-radio><el-radio value="SPLIT">按章节分册</el-radio></el-radio-group
            ></el-form-item
          ></template
        >
        <el-form-item label="存入合集"
          ><el-select v-model="form.collectionId" clearable placeholder="默认小说书库"
            ><el-option v-for="item in collections" :key="item.id" :value="item.id" :label="item.name" /></el-select
          ><el-button text @click="createCollectionInline">新建合集</el-button></el-form-item
        >
        <el-form-item label="检查间隔"
          ><el-input-number v-model="form.intervalMinutes" :min="15" :max="10080" />
          <span class="muted">分钟</span></el-form-item
        >
        <el-form-item label="检索页数"><el-input-number v-model="form.maxPages" :min="1" :max="10" /></el-form-item>
        <el-form-item label="首次扫描"
          ><el-radio-group v-model="form.initialMode"
            ><el-radio value="NEW_ONLY">仅记录现有，导入后续新增</el-radio
            ><el-radio value="CURRENT">导入当前结果</el-radio></el-radio-group
          ></el-form-item
        >
        <el-form-item label="自动导入"><el-switch v-model="form.autoImport" /></el-form-item>
        <el-form-item label="启用"><el-switch v-model="form.enabled" /></el-form-item>
        <el-alert
          v-if="form.selectedNovelIds?.length"
          type="info"
          :closable="false"
          :title="`已从检索页选择 ${form.selectedNovelIds.length} 篇，保存时提交导入`"
        />
      </el-form>
      <template #footer
        ><el-button @click="dialog = false">取消</el-button
        ><el-button type="primary" :loading="saving" @click="save">保存</el-button></template
      >
    </el-dialog>
    <el-drawer v-model="itemsOpen" :title="`${itemsTitle} · 发现记录`" size="min(650px, 100%)"
      ><div class="px-stack">
        <div v-for="item in items" :key="item.novelId" class="px-inset">
          <strong>{{ item.title }}</strong>
          <div class="px-sub">{{ item.status }} · {{ formatDate(item.discoveredAt) }}</div>
        </div>
        <el-empty v-if="!items.length" description="暂无记录" /></div
    ></el-drawer>
  </div>
</template>

<script setup>
import NovelTags from '../components/NovelTags.vue'
import NovelFilters from '../components/NovelFilters.vue'
import { options, parsed } from '../novels'
import { onMounted, reactive, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'
const router = useRouter(),
  route = useRoute()
const subscriptions = ref([]),
  collections = ref([]),
  items = ref([])
const loading = ref(false),
  saving = ref(false),
  polling = ref(null),
  dialog = ref(false),
  itemsOpen = ref(false),
  itemsTitle = ref(''),
  editingId = ref(null)
const defaults = () => ({
  name: '',
  scope: 'SEARCH',
  keyword: '',
  tags: [],
  authorId: '',
  authorName: '',
  searchTarget: 'keyword',
  options: options(),
  seriesId: null,
  seriesTitle: '',
  intervalMinutes: 60,
  maxPages: 3,
  enabled: true,
  autoImport: true,
  initialMode: 'NEW_ONLY',
  seriesImportMode: 'MERGED',
  collectionId: null,
  selectedNovelIds: []
})
const form = reactive(defaults())
const parseTags = (value) => {
  try {
    return Array.isArray(value) ? value : JSON.parse(value || '[]')
  } catch {
    return []
  }
}
const formatDate = (value) => (value ? new Date(value).toLocaleString('zh-CN') : '—')
const collectionName = (id) => collections.value.find((item) => item.id === id)?.name || '默认书库'
async function load() {
  loading.value = true
  try {
    ;[subscriptions.value, collections.value] = await Promise.all([
      pixiv.listSubscriptions().then((r) => r.data || []),
      pixiv.listCollections().then((r) => r.data || [])
    ])
  } finally {
    loading.value = false
  }
}
function openCreate() {
  editingId.value = null
  Object.assign(form, defaults())
  dialog.value = true
}
function openEdit(row) {
  editingId.value = row.id
  Object.assign(form, row, {
    tags: parseTags(row.tags),
    options: { ...options(), ...parsed(row.searchOptions) },
    selectedNovelIds: []
  })
  dialog.value = true
}
async function createCollectionInline() {
  const result = await ElMessageBox.prompt('合集名称（也用于 NAS 子目录）', '新建小说合集', {
    inputPattern: /^[^<>:"/\\|?*\x00-\x1f]{1,120}$/,
    inputErrorMessage: '名称含非法字符'
  }).catch(() => null)
  if (!result) return
  const created = (await pixiv.createCollection({ name: result.value, description: '' })).data
  await load()
  form.collectionId = created.id
}
async function save() {
  if (!form.name.trim()) return ElMessage.warning('请输入订阅名称')
  if (
    form.scope === 'SEARCH' &&
    !form.keyword.trim() &&
    !form.tags.length &&
    !form.authorId.trim() &&
    !form.authorName.trim()
  )
    return ElMessage.warning('请输入关键词、标签或作者')
  if (form.scope === 'SERIES' && !Number(form.seriesId)) return ElMessage.warning('请输入系列 ID')
  if (form.scope === 'SEARCH' && !form.keyword.trim() && !form.tags.length && !form.authorId.trim())
    return ElMessage.warning('仅按作者订阅时，请使用作者 ID，避免同名误匹配')
  if (form.options.minLength != null && form.options.maxLength != null && form.options.minLength > form.options.maxLength)
    return ElMessage.warning('请检查字数范围')
  saving.value = true
  try {
    const payload = { ...form, seriesId: form.scope === 'SERIES' ? Number(form.seriesId) : null }
    if (editingId.value) await pixiv.updateSubscription(editingId.value, payload)
    else await pixiv.createSubscription(payload)
    sessionStorage.removeItem('pixiv-subscription-draft')
    dialog.value = false
    ElMessage.success('订阅已保存')
    await load()
  } finally {
    saving.value = false
  }
}
async function poll(row) {
  polling.value = row.id
  try {
    await pixiv.pollSubscription(row.id)
    await load()
    ElMessage.success('检查完成')
  } finally {
    polling.value = null
  }
}
async function showItems(row) {
  itemsTitle.value = row.name
  items.value = (await pixiv.subscriptionItems(row.id)).data || []
  itemsOpen.value = true
}
async function remove(row) {
  try {
    await ElMessageBox.confirm(`删除订阅“${row.name}”及其发现记录？`, '确认删除', { type: 'warning' })
  } catch {
    return
  }
  await pixiv.deleteSubscription(row.id)
  await load()
}
onMounted(async () => {
  await load()
  if (route.query.create === '1') {
    openCreate()
    try {
      Object.assign(form, JSON.parse(sessionStorage.getItem('pixiv-subscription-draft') || '{}'))
    } catch {
      /* ignore stale draft */
    }
  }
})
</script>

<style scoped>
.pixiv-page {
  max-width: 1320px;
  margin: 0 auto;
}
.muted {
  color: #8492a8;
  font-size: 12px;
  margin: 3px 8px 0 0;
}
.error {
  color: #c45656;
  font-size: 12px;
  max-width: 230px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.actions {
  display: flex;
  flex-wrap: wrap;
  gap: 3px;
}
.actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
</style>
