<template>
  <div class="pixiv-page">
    <PageHeading title="Pixiv 画廊列表" eyebrow="PIXIV LIBRARY" description="按标题、标签、作者或合集查找已入库小说，并批量管理合集分类。">
      <template #actions><el-button @click="router.push('/pixiv-collections')">管理合集</el-button><el-button @click="router.push('/pixiv-library')">入库状态</el-button><el-button :loading="loading" @click="load">刷新</el-button></template>
    </PageHeading>
    <el-card shadow="never">
      <div class="toolbar">
        <el-input v-model="keyword" placeholder="标题关键词" clearable @keyup.enter="search" @clear="search" />
        <el-input v-model="tag" placeholder="标签（完整匹配）" clearable @keyup.enter="search" @clear="search" />
        <el-input v-model="author" placeholder="作者名或作者 ID" clearable @keyup.enter="search" @clear="search" />
        <el-select v-model="collectionId" placeholder="全部合集" clearable @change="search">
          <el-option label="未分类" :value="-1" />
          <el-option v-for="item in collections" :key="item.id" :label="item.name" :value="item.id" />
        </el-select>
        <el-button type="primary" :loading="loading" @click="search">检索</el-button><el-button @click="resetFilters">重置</el-button>
      </div>
      <div v-if="selectedRows.length" class="batch-bar">
        <span>当前页已选 {{ selectedRows.length }} 本</span>
        <el-button size="small" :disabled="hasCategorizedSelection" @click="openAssignment('add', selectedRows)">批量加入合集</el-button>
        <el-button size="small" type="primary" @click="openAssignment('move', selectedRows)">批量修改分类</el-button>
        <span v-if="hasCategorizedSelection" class="hint">已分类作品请用“批量修改分类”更换合集。</span>
      </div>
      <el-table :data="records" v-loading="loading" row-key="novelId" empty-text="暂无符合条件的已入库小说" @selection-change="onSelectionChange">
        <el-table-column type="selection" width="48" />
        <el-table-column prop="title" label="标题" min-width="230" />
        <el-table-column label="作者" min-width="140"><template #default="{ row }"><button class="filter-link" @click="filterAuthor(row)">{{ row.authorName || row.authorId || '—' }}</button></template></el-table-column>
        <el-table-column label="标签" min-width="190"><template #default="{ row }"><div class="tag-list"><el-tag v-for="item in parseTags(row.tags).slice(0, 3)" :key="item" class="tag" size="small" type="info" @click="filterTag(item)">{{ item }}</el-tag><span v-if="!parseTags(row.tags).length">—</span></div></template></el-table-column>
        <el-table-column label="系列" min-width="140"><template #default="{ row }">{{ row.seriesTitle || (row.seriesId ? `系列 #${row.seriesId}` : '单篇') }}</template></el-table-column>
        <el-table-column label="所属合集" min-width="150"><template #default="{ row }">{{ row.collectionNames?.length ? row.collectionNames.join('、') : '未分类' }}</template></el-table-column>
        <el-table-column label="更新时间" width="170"><template #default="{ row }">{{ formatDate(row.updatedAt) }}</template></el-table-column>
        <el-table-column label="操作" width="175" fixed="right"><template #default="{ row }"><el-button size="small" @click="showDetail(row)">详情</el-button><el-button size="small" type="primary" @click="openAssignment(row.collectionNames?.length ? 'move' : 'add', [row])">{{ row.collectionNames?.length ? '修改分类' : '加入合集' }}</el-button></template></el-table-column>
      </el-table>
      <div class="pager"><el-button :disabled="page === 1 || loading" @click="page--; load()">上一页</el-button><span>第 {{ page }} 页</span><el-button :disabled="records.length < size || loading" @click="page++; load()">下一页</el-button></div>
    </el-card>
    <el-drawer v-model="detailOpen" title="Pixiv 小说详情" size="min(560px, 100%)">
      <el-descriptions v-if="selected" :column="1" border>
        <el-descriptions-item label="标题">{{ selected.title }}</el-descriptions-item>
        <el-descriptions-item label="作者">{{ selected.authorName || '—' }}</el-descriptions-item>
        <el-descriptions-item label="所属合集">{{ selected.collectionNames?.length ? selected.collectionNames.join('、') : '未分类' }}</el-descriptions-item>
        <el-descriptions-item label="标签"><el-tag v-for="item in parseTags(selected.tags)" :key="item" class="tag">{{ item }}</el-tag><span v-if="!parseTags(selected.tags).length">—</span></el-descriptions-item>
        <el-descriptions-item label="描述">{{ selected.caption || '—' }}</el-descriptions-item>
        <el-descriptions-item label="归档路径">{{ selected.archivePath || '—' }}</el-descriptions-item>
        <el-descriptions-item label="源链接"><a :href="selected.sourceUrl" target="_blank" rel="noopener noreferrer">在 Pixiv 打开 ↗</a></el-descriptions-item>
        <el-descriptions-item label="Komga 链接"><a v-if="selected.komgaUrl" :href="selected.komgaUrl" target="_blank" rel="noopener noreferrer">在 Komga 打开 ↗</a><span v-else>未配置可访问的 Komga 地址</span></el-descriptions-item>
      </el-descriptions>
    </el-drawer>
    <el-dialog v-model="collectionDialog" :title="assignmentMode === 'move' ? '修改合集分类' : '加入小说合集'" width="min(500px, 95vw)">
      <p class="dialog-description">已选 {{ assignmentNovelIds.length }} 本作品。{{ assignmentMode === 'move' ? '本系统中的原分类会被替换，归档文件位置不变。Komga 按系列归类：若同系列其他书籍仍在旧合集，旧合集会继续显示该系列。' : '作品会加入所选合集。' }}</p>
      <el-select v-model="selectedCollectionId" placeholder="选择目标合集" style="width:100%"><el-option v-for="item in collections" :key="item.id" :label="item.name" :value="item.id" /></el-select>
      <template #footer><el-button @click="collectionDialog = false">取消</el-button><el-button type="primary" :loading="assigning" :disabled="!selectedCollectionId" @click="saveAssignment">{{ assignmentMode === 'move' ? '确认修改' : '加入' }}</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'

const router = useRouter()
const records = ref([]), loading = ref(false), page = ref(1), size = 50
const keyword = ref(''), tag = ref(''), author = ref(''), collectionId = ref(null)
const selectedRows = ref([]), selected = ref(null), detailOpen = ref(false)
const collections = ref([]), collectionDialog = ref(false), selectedCollectionId = ref(null), assigning = ref(false)
const assignmentMode = ref('add'), assignmentNovelIds = ref([])
const hasCategorizedSelection = computed(() => selectedRows.value.some(row => row.collectionNames?.length))
const formatDate = value => value ? new Date(value).toLocaleString('zh-CN') : '—'
function parseTags(raw) { try { const tags = JSON.parse(raw || '[]'); return Array.isArray(tags) ? tags : [] } catch { return [] } }
async function loadCollections() { collections.value = (await pixiv.listCollections()).data || [] }
async function load() {
  loading.value = true
  selectedRows.value = []
  try {
    records.value = (await pixiv.listGallery(page.value, size, { keyword: keyword.value.trim(), tag: tag.value.trim(),
      author: author.value.trim(), ...(collectionId.value == null ? {} : { collectionId: collectionId.value }) })).data || []
  } finally { loading.value = false }
}
function search() { page.value = 1; void load() }
function resetFilters() { keyword.value = ''; tag.value = ''; author.value = ''; collectionId.value = null; search() }
function filterTag(value) { tag.value = value; search() }
function filterAuthor(row) { author.value = row.authorId || row.authorName || ''; search() }
function showDetail(row) { selected.value = row; detailOpen.value = true }
function onSelectionChange(rows) { selectedRows.value = rows }
async function openAssignment(mode, rows) {
  if (!rows.length || rows.length > 100) return ElMessage.warning('请选择 1–100 本作品')
  if (mode === 'add' && rows.some(row => row.collectionNames?.length)) return ElMessage.warning('已分类作品请使用“修改分类”')
  assignmentMode.value = mode
  assignmentNovelIds.value = rows.map(row => row.novelId)
  selectedCollectionId.value = null
  await loadCollections()
  collectionDialog.value = true
}
async function saveAssignment() {
  if (assigning.value || !selectedCollectionId.value) return
  assigning.value = true
  try {
    if (assignmentMode.value === 'move') await pixiv.moveCollectionBooks(selectedCollectionId.value, assignmentNovelIds.value)
    else await pixiv.addCollectionBooks(selectedCollectionId.value, assignmentNovelIds.value)
    collectionDialog.value = false
    ElMessage.success(assignmentMode.value === 'move' ? '合集分类已修改' : '已加入小说合集')
    await load()
  } finally { assigning.value = false }
}
onMounted(() => { void Promise.allSettled([loadCollections(), load()]) })
</script>

<style scoped>
.pixiv-page { max-width: 1500px; margin: 0 auto; }
.toolbar { display: grid; grid-template-columns: repeat(3, minmax(130px, 1fr)) minmax(170px, 1fr) auto auto; gap: 10px; margin-bottom: 16px; }
.toolbar :deep(.el-select) { width: 100%; }
.batch-bar { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; padding: 10px 12px; margin-bottom: 12px; border-radius: 8px; background: #eef4ff; }
.hint, .dialog-description { color: var(--app-text-muted, #8492a8); font-size: 12px; line-height: 1.6; }
.dialog-description { margin: 0 0 14px; }
.pager { display: flex; justify-content: flex-end; align-items: center; gap: 12px; margin-top: 16px; }
.tag-list { display: flex; flex-wrap: wrap; }
.tag { margin: 2px 5px 2px 0; cursor: pointer; }
.filter-link { border: 0; padding: 0; background: none; color: var(--app-accent, #4169e1); cursor: pointer; text-align: left; }
a { color: var(--app-accent, #4169e1); text-decoration: none; }
@media (max-width: 1050px) { .toolbar { grid-template-columns: repeat(2, minmax(130px, 1fr)); } }
@media (max-width: 600px) { .toolbar { grid-template-columns: 1fr; } }
</style>
