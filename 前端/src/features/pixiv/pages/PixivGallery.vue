<template>
  <div class="pixiv-page">
    <PageHeading title="Pixiv 画廊列表" eyebrow="PIXIV LIBRARY" description="浏览已入库的 Pixiv 小说，并将作品加入合集。">
      <template #actions><el-button @click="router.push('/pixiv-library')">入库状态</el-button><el-button :loading="loading" @click="load">刷新</el-button></template>
    </PageHeading>
    <el-card shadow="never">
      <div class="toolbar"><el-input v-model="keyword" placeholder="按标题搜索" clearable style="max-width: 320px" @keyup.enter="search" @clear="search" /><el-button @click="search">搜索</el-button></div>
      <el-table :data="records" v-loading="loading" row-key="novelId" empty-text="暂无已入库 Pixiv 小说">
        <el-table-column prop="title" label="标题" min-width="260" />
        <el-table-column prop="authorName" label="作者" min-width="140" />
        <el-table-column label="系列" min-width="150"><template #default="{ row }">{{ row.seriesTitle || (row.seriesId ? `系列 #${row.seriesId}` : '单篇') }}</template></el-table-column>
        <el-table-column label="所属合集" min-width="150"><template #default="{ row }">{{ row.collectionNames?.length ? row.collectionNames.join('、') : '—' }}</template></el-table-column>
        <el-table-column label="更新时间" width="170"><template #default="{ row }">{{ formatDate(row.updatedAt) }}</template></el-table-column>
        <el-table-column label="操作" width="170" fixed="right"><template #default="{ row }"><el-button size="small" @click="showDetail(row)">详情</el-button><el-button v-if="!row.collectionNames?.length" size="small" type="primary" @click="assign(row)">加入合集</el-button></template></el-table-column>
      </el-table>
      <div class="pager"><el-button :disabled="page === 1 || loading" @click="page--; load()">上一页</el-button><span>第 {{ page }} 页</span><el-button :disabled="records.length < size || loading" @click="page++; load()">下一页</el-button></div>
    </el-card>
    <el-drawer v-model="detailOpen" title="Pixiv 小说详情" size="min(560px, 100%)">
      <el-descriptions v-if="selected" :column="1" border>
        <el-descriptions-item label="标题">{{ selected.title }}</el-descriptions-item>
        <el-descriptions-item label="作者">{{ selected.authorName || '—' }}</el-descriptions-item>
        <el-descriptions-item label="所属合集">{{ selected.collectionNames?.length ? selected.collectionNames.join('、') : '—' }}</el-descriptions-item>
        <el-descriptions-item label="标签"><el-tag v-for="tag in parseTags(selected.tags)" :key="tag" class="tag">{{ tag }}</el-tag><span v-if="!parseTags(selected.tags).length">—</span></el-descriptions-item>
        <el-descriptions-item label="描述">{{ selected.caption || '—' }}</el-descriptions-item>
        <el-descriptions-item label="归档路径">{{ selected.archivePath || '—' }}</el-descriptions-item>
        <el-descriptions-item label="源链接"><a :href="selected.sourceUrl" target="_blank" rel="noopener noreferrer">在 Pixiv 打开 ↗</a></el-descriptions-item>
        <el-descriptions-item label="Komga 链接"><a v-if="selected.komgaUrl" :href="selected.komgaUrl" target="_blank" rel="noopener noreferrer">在 Komga 打开 ↗</a><span v-else>未配置可访问的 Komga 地址</span></el-descriptions-item>
      </el-descriptions>
    </el-drawer>
    <el-dialog v-model="collectionDialog" title="加入小说合集" width="min(460px, 95vw)"><el-select v-model="selectedCollectionId" placeholder="选择合集" style="width:100%"><el-option v-for="item in collections" :key="item.id" :label="item.name" :value="item.id" /></el-select><template #footer><el-button @click="collectionDialog = false">取消</el-button><el-button type="primary" :loading="assigning" :disabled="!selectedCollectionId" @click="saveAssignment">加入</el-button></template></el-dialog>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'

const router = useRouter()
const records = ref([]), loading = ref(false), page = ref(1), size = 50, keyword = ref('')
const selected = ref(null), detailOpen = ref(false)
const collections = ref([]), collectionDialog = ref(false), selectedCollectionId = ref(null), assigning = ref(false), assigningNovelId = ref(null)
const formatDate = value => value ? new Date(value).toLocaleString('zh-CN') : '—'
function parseTags(raw) { try { const tags = JSON.parse(raw || '[]'); return Array.isArray(tags) ? tags : [] } catch { return [] } }
async function load() { loading.value = true; try { records.value = (await pixiv.listGallery(page.value, size, keyword.value)).data || [] } finally { loading.value = false } }
function search() { page.value = 1; void load() }
function showDetail(row) { selected.value = row; detailOpen.value = true }
async function assign(row) { if (row.collectionNames?.length) return ElMessage.warning('该小说已在合集中'); assigningNovelId.value = row.novelId; selectedCollectionId.value = null; collections.value = (await pixiv.listCollections()).data || []; collectionDialog.value = true }
async function saveAssignment() { assigning.value = true; try { await pixiv.addCollectionBooks(selectedCollectionId.value, [assigningNovelId.value]); collectionDialog.value = false; ElMessage.success('已加入小说合集'); await load() } finally { assigning.value = false } }
onMounted(load)
</script>

<style scoped>
.pixiv-page { max-width: 1320px; margin: 0 auto; }
.toolbar { display: flex; gap: 10px; margin-bottom: 16px; }
.pager { display: flex; justify-content: flex-end; align-items: center; gap: 12px; margin-top: 16px; }
.tag { margin: 2px 5px 2px 0; }
a { color: var(--app-accent, #4169e1); text-decoration: none; }
</style>
