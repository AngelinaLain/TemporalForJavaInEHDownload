<template>
  <div class="pixiv-page">
    <PageHeading title="Pixiv 小说检索" eyebrow="NOVEL DISCOVERY" description="搜索 Pixiv 小说，选择单篇或整部系列导入独立的 Komga 小说书库。">
      <template #actions><el-button @click="router.push('/pixiv-collections')">小说合集</el-button><el-button @click="router.push('/pixiv-subscriptions')">小说订阅</el-button><el-button @click="router.push('/pixiv-accounts')">管理账号池</el-button></template>
    </PageHeading>

    <el-alert v-if="!accountLoading && !hasActiveAccount" class="notice" type="warning" :closable="false" show-icon
      title="当前没有可用的 Pixiv 账号。请先完成账号授权，再开始检索。" />

    <el-card shadow="never" class="search-card">
      <el-form class="search-form direct-form" @submit.prevent="lookupDirect">
        <el-form-item label="按 ID 查找"><el-radio-group v-model="directType"><el-radio-button value="novel">单篇 ID</el-radio-button><el-radio-button value="series">系列 ID</el-radio-button></el-radio-group></el-form-item>
        <el-form-item><el-input v-model="directId" clearable inputmode="numeric" placeholder="输入 Pixiv 小说或系列 ID" /></el-form-item>
        <el-form-item><el-button type="primary" native-type="submit" :loading="loading" :disabled="!hasActiveAccount">精确查找</el-button></el-form-item>
      </el-form>
      <el-divider content-position="left">或按条件检索</el-divider>
      <el-form class="search-form" @submit.prevent="startSearch">
        <el-form-item label="关键词"><el-input v-model="keyword" maxlength="200" clearable placeholder="输入标题、正文关键词或标签" /></el-form-item>
        <el-form-item label="标签（多选）"><el-select v-model="tags" multiple filterable allow-create default-first-option clearable placeholder="输入标签后按回车" class="tag-filter"><el-option v-for="tag in tagOptions" :key="tag" :label="tag" :value="tag" /></el-select></el-form-item>
        <el-form-item label="作者 ID"><el-input v-model="authorId" clearable placeholder="精确匹配 Pixiv 作者 ID" /></el-form-item>
        <el-form-item label="作者名"><el-input v-model="authorName" clearable placeholder="筛选作者名" /></el-form-item>
        <el-form-item label="检索范围"><el-select v-model="searchTarget">
          <el-option label="标签部分匹配" value="partial_match_for_tags" />
          <el-option label="标签完全匹配" value="exact_match_for_tags" />
          <el-option label="正文" value="text" />
          <el-option label="关键词" value="keyword" />
        </el-select></el-form-item>
        <el-form-item label="排序"><el-select v-model="sort">
          <el-option label="最新优先" value="date_desc" /><el-option label="最早优先" value="date_asc" />
        </el-select></el-form-item>
        <el-form-item label="导入合集"><el-select v-model="collectionId" clearable placeholder="默认小说书库"><el-option v-for="item in collections" :key="item.id" :label="item.name" :value="item.id" /></el-select></el-form-item>
        <el-form-item class="submit-field"><el-button type="primary" native-type="submit" :loading="loading" :disabled="!hasActiveAccount">搜索小说</el-button></el-form-item>
      </el-form>
    </el-card>

    <el-card shadow="never" class="results-card">
      <template #header><div class="card-heading"><strong>搜索结果</strong><span>仅显示元数据，导入时才抓取正文。</span><el-button size="small" :disabled="!selected.length || loading" @click="importSelected">导入选中 {{ selected.length }} 篇</el-button><el-button v-if="resultMode === 'series' && !isMerged(currentSeriesId)" size="small" type="primary" :disabled="!firstChapterId || loading" @click="importWholeSeries('MERGED')">合并为一本</el-button><el-tag v-if="resultMode === 'series' && isMerged(currentSeriesId)" type="success">已合并入库</el-tag><el-button v-if="resultMode === 'series'" size="small" :disabled="!firstChapterId || loading" @click="importWholeSeries('SPLIT')">按章节分册导入</el-button><el-button v-if="resultMode === 'series'" size="small" @click="subscribeSeries">订阅此系列</el-button><el-button v-if="resultMode === 'filtered'" size="small" type="primary" @click="subscribe">订阅此检索</el-button></div></template>
      <el-alert v-if="resultMode === 'series'" class="series-summary" type="info" :closable="false" :title="`${seriesTitle || `系列 #${currentSeriesId}`} · 共 ${seriesTotal} 章`" />
      <el-table :data="novels" v-loading="loading" row-key="novel_id" empty-text="输入关键词、标签或作者 ID 开始检索" @selection-change="selected = $event">
        <el-table-column type="selection" width="44" :selectable="selectableNovel" />
        <el-table-column label="小说" min-width="300">
          <template #default="{ row }">
            <div class="novel-name"><a :href="pixivUrl(row.novel_id)" target="_blank" rel="noopener noreferrer">{{ row.title || `Pixiv #${row.novel_id}` }}</a></div>
            <div class="secondary">{{ row.author_name || '未知作者' }} · ID {{ row.novel_id }}</div>
            <p v-if="row.caption" class="caption">{{ stripHtml(row.caption) }}</p>
          </template>
        </el-table-column>
        <el-table-column label="标签" min-width="180">
          <template #default="{ row }"><div class="tag-list"><el-tag v-for="tag in (row.tags || []).slice(0, 5)" :key="tag" size="small" type="info">{{ tag }}</el-tag></div></template>
        </el-table-column>
        <el-table-column label="系列" min-width="130"><template #default="{ row }">{{ row.series_id ? `系列 #${row.series_id}` : '单篇' }}</template></el-table-column>
        <el-table-column label="操作" width="310" fixed="right">
          <template #default="{ row }"><div class="row-actions">
            <el-tag v-if="novelStatus(row) === 'IMPORTED'" size="small" type="success">已入库</el-tag>
            <el-button v-else size="small" type="primary" :loading="importingKey === `n${row.novel_id}`" :disabled="!!importingKey || loading" @click="startImport(row, false)">导入单篇</el-button>
            <el-button v-if="row.series_id && !isMerged(row.series_id)" size="small" :loading="importingKey === `s${row.series_id}`" :disabled="!!importingKey || loading" @click="startImport(row, true, 'MERGED')">合并一本</el-button>
            <el-tag v-if="row.series_id && isMerged(row.series_id)" size="small" type="success">已合并</el-tag>
            <el-button v-if="row.series_id" size="small" :loading="importingKey === `s${row.series_id}`" :disabled="!!importingKey || loading" @click="startImport(row, true, 'SPLIT')">分册导入</el-button>
          </div></template>
        </el-table-column>
      </el-table>
      <div v-if="searched" class="result-footer"><span>{{ resultMode === 'series' ? `已显示 ${novels.length} 章` : `本页 ${novels.length} 部小说` }}</span><el-button v-if="hasNext" :loading="loading" @click="loadNext">{{ resultMode === 'series' ? '更多章节' : '下一页' }}</el-button></div>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'

const router = useRouter()
const keyword = ref('')
const directType = ref('novel'), directId = ref(''), resultMode = ref('')
const currentSeriesId = ref(null), seriesTitle = ref(''), seriesTotal = ref(0), firstChapterId = ref(null), nextLastOrder = ref(null)
const tags = ref([])
const authorId = ref('')
const authorName = ref('')
const collectionId = ref(null)
const collections = ref([])
const selected = ref([])
const searchTarget = ref('partial_match_for_tags')
const sort = ref('date_desc')
const loading = ref(false)
const accountLoading = ref(true)
const hasActiveAccount = ref(false)
const novels = ref([])
const hasNext = ref(false)
const nextOffset = ref(0)
const searched = ref(false)
const importingKey = ref('')
const novelStatuses = ref({})
const mergedSeriesIds = ref(new Set())
const tagOptions = computed(() => [...new Set(novels.value.flatMap(n => n.tags || []))].slice(0, 100))
const novelStatus = row => novelStatuses.value[row.novel_id]
const isMerged = id => mergedSeriesIds.value.has(Number(id))
const selectableNovel = row => novelStatus(row) !== 'IMPORTED'

async function loadImportStatus(rows, seriesId = null, reset = true) {
  const novelIds = [...new Set(rows.map(row => Number(row.novel_id)).filter(Boolean))]
  const seriesIds = [...new Set([...rows.map(row => Number(row.series_id)), Number(seriesId)].filter(Boolean))]
  const result = (await pixiv.importStatus(novelIds, seriesIds)).data || {}
  novelStatuses.value = reset ? (result.novels || {}) : { ...novelStatuses.value, ...(result.novels || {}) }
  mergedSeriesIds.value = new Set([...(reset ? [] : mergedSeriesIds.value), ...(result.mergedSeriesIds || [])].map(Number))
  selected.value = reset ? [] : selected.value.filter(selectableNovel)
}

const pixivUrl = id => `https://www.pixiv.net/novel/show.php?id=${Number(id)}`
const stripHtml = value => String(value || '').replace(/<[^>]*>/g, ' ').replace(/\s+/g, ' ').trim()

async function loadAccounts() {
  accountLoading.value = true
  try {
    const response = await pixiv.listAccounts()
    hasActiveAccount.value = (response.data || []).some(item =>
      ['ACTIVE', 'RATE_LIMITED'].includes(item.status) && (!item.cooldownUntil || new Date(item.cooldownUntil) < new Date()))
  } finally { accountLoading.value = false }
}

async function search(offset) {
  const query = keyword.value.trim()
  if (!query && !tags.value.length && !authorId.value.trim() && !authorName.value.trim()) return ElMessage.warning('请输入关键词、标签或作者')
  loading.value = true
  try {
    const response = await pixiv.searchNovels({ keyword: query, tags: tags.value, authorId: authorId.value.trim(), authorName: authorName.value.trim(), searchTarget: searchTarget.value, sort: sort.value, offset })
    const result = response.data || {}
    await loadImportStatus(result.novels || [])
    novels.value = result.novels || []
    hasNext.value = Boolean(result.has_next ?? result.hasNext)
    nextOffset.value = Number(result.next_offset ?? result.nextOffset ?? 0)
    searched.value = true
    resultMode.value = 'filtered'
  } finally { loading.value = false }
}

function startSearch() { void search(0) }
function loadNext() { if (resultMode.value === 'series') void lookupSeriesPage(nextLastOrder.value); else void search(nextOffset.value) }

async function lookupDirect() {
  const id = directId.value.trim()
  if (!/^[1-9]\d*$/.test(id) || !Number.isSafeInteger(Number(id))) return ElMessage.warning('请输入有效的 Pixiv ID')
  loading.value = true
  try {
    if (directType.value === 'novel') {
      const novel = (await pixiv.lookupNovel(id)).data
      await loadImportStatus(novel ? [novel] : [])
      novels.value = novel ? [novel] : []
      resultMode.value = 'novel'; hasNext.value = false; searched.value = true
    } else {
      currentSeriesId.value = Number(id)
      await lookupSeriesPage(null)
    }
  } finally { loading.value = false }
}
async function lookupSeriesPage(cursor) {
  loading.value = true
  try {
    const result = (await pixiv.lookupSeries(currentSeriesId.value, cursor)).data || {}
    const chapters = (result.chapters || []).map(chapter => ({ ...chapter, series_id: currentSeriesId.value, tags: [] }))
    await loadImportStatus(chapters, currentSeriesId.value, cursor == null)
    if (cursor == null) { novels.value = chapters; firstChapterId.value = chapters[0]?.novel_id || null }
    else { const seen = new Set(novels.value.map(item => item.novel_id)); novels.value = [...novels.value, ...chapters.filter(item => !seen.has(item.novel_id))] }
    seriesTitle.value = result.series_title ?? result.seriesTitle ?? ''
    seriesTotal.value = result.total_novels ?? result.totalNovels ?? chapters.length
    hasNext.value = Boolean(result.has_next ?? result.hasNext)
    nextLastOrder.value = result.next_last_order ?? result.nextLastOrder ?? null
    resultMode.value = 'series'; searched.value = true
  } finally { loading.value = false }
}
function importWholeSeries(mode) {
  if (!firstChapterId.value) return
  void startImport({ novel_id: firstChapterId.value, series_id: currentSeriesId.value, title: seriesTitle.value }, true, mode)
}
function subscribeSeries() {
  sessionStorage.setItem('pixiv-subscription-draft', JSON.stringify({ name: seriesTitle.value || `系列 #${currentSeriesId.value}`,
    scope: 'SERIES', seriesId: currentSeriesId.value, seriesTitle: seriesTitle.value, collectionId: collectionId.value }))
  router.push({ path: '/pixiv-subscriptions', query: { create: '1' } })
}

async function startImport(novel, series, mode = 'MERGED') {
  if (series ? (mode === 'MERGED' && isMerged(novel.series_id)) : novelStatus(novel) === 'IMPORTED') return
  const label = series ? (mode === 'SPLIT' ? '按章节分册' : '合并为一本') : '单篇小说'
  try {
    await ElMessageBox.confirm(`将“${novel.title}”作为${label}导入 Pixiv 小说书库？${mode === 'SPLIT' ? '全部分册入库成功后将移除旧合并版。' : ''}`, '确认导入', { type: 'info' })
  } catch { return }
  importingKey.value = `${series ? 's' : 'n'}${series ? novel.series_id : novel.novel_id}`
  try {
    const response = await pixiv.importNovel(novel.novel_id, series ? novel.series_id : null, collectionId.value, mode)
    ElMessage.success(`已提交导入任务：${response.data?.workflowId || '处理中'}`)
  } finally { importingKey.value = '' }
}

async function importSelected() {
  const toImport = selected.value.filter(selectableNovel)
  if (!toImport.length) return
  try { await ElMessageBox.confirm(`导入选中的 ${toImport.length} 篇小说？`, '批量导入') } catch { return }
  for (const item of toImport) await pixiv.importNovel(item.novel_id, null, collectionId.value)
  ElMessage.success('已提交选中小说的导入任务')
}
function subscribe() {
  sessionStorage.setItem('pixiv-subscription-draft', JSON.stringify({ name: keyword.value.trim() || tags.value.join('、') || `作者 ${authorId.value}`,
    scope: 'SEARCH', keyword: keyword.value.trim(), tags: tags.value, authorId: authorId.value.trim(), authorName: authorName.value.trim(),
    searchTarget: searchTarget.value, collectionId: collectionId.value, selectedNovelIds: selected.value.map(item => item.novel_id) }))
  router.push({ path: '/pixiv-subscriptions', query: { create: '1' } })
}
onMounted(async () => { await loadAccounts(); collections.value = (await pixiv.listCollections()).data || [] })
</script>

<style scoped>
.pixiv-page { max-width: 1320px; margin: 0 auto; }
.notice, .search-card { margin-bottom: 16px; }
.search-form { display: flex; flex-wrap: wrap; gap: 10px 16px; align-items: flex-end; }
.search-form :deep(.el-form-item) { margin-bottom: 0; }
.search-form :deep(.el-input) { width: min(340px, 100%); }
.search-form :deep(.el-select) { width: 170px; }
.search-form :deep(.tag-filter) { width: min(340px, 100%); }
.direct-form { align-items: center; }
.series-summary { margin-bottom: 12px; }
.card-heading { display: flex; align-items: baseline; gap: 12px; flex-wrap: wrap; }
.card-heading span, .secondary, .caption, .result-footer { color: var(--app-text-muted, #8492a8); font-size: 12px; }
.novel-name a { color: var(--app-accent, #4169e1); text-decoration: none; font-weight: 600; }
.novel-name a:hover { text-decoration: underline; }
.secondary { margin-top: 5px; }
.caption { display: -webkit-box; -webkit-box-orient: vertical; -webkit-line-clamp: 2; overflow: hidden; margin: 7px 0 0; line-height: 1.5; }
.tag-list, .row-actions, .result-footer { display: flex; gap: 6px; flex-wrap: wrap; align-items: center; }
.row-actions :deep(.el-button + .el-button) { margin-left: 0; }
.result-footer { justify-content: space-between; margin-top: 16px; }
@media (max-width: 700px) { .search-form, .search-form :deep(.el-form-item), .search-form :deep(.el-input), .search-form :deep(.el-select) { width: 100%; } }
</style>
