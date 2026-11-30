<template>
  <div class="pixiv-page">
    <PageHeading title="Pixiv 小说入库" eyebrow="NOVEL LIBRARY" description="查看抓取、EPUB 打包、Komga 入库状态与归档结果。">
      <template #actions><el-button @click="router.push('/pixiv-search')">检索小说</el-button><el-button :loading="loading" @click="load">刷新</el-button></template>
    </PageHeading>
    <el-card shadow="never">
      <div class="toolbar"><span>最近记录</span><el-select v-model="limit" style="width: 130px" @change="load"><el-option :value="50" label="最近 50 条" /><el-option :value="100" label="最近 100 条" /><el-option :value="200" label="最近 200 条" /></el-select></div>
      <el-table :data="records" v-loading="loading" row-key="novelId" empty-text="暂无 Pixiv 小说入库记录">
        <el-table-column label="小说" min-width="260"><template #default="{ row }"><div class="title">{{ row.title || `Pixiv #${row.novelId}` }}</div><div class="secondary">{{ row.authorName || '未知作者' }} · #{{ row.novelId }}</div></template></el-table-column>
        <el-table-column label="系列" min-width="150"><template #default="{ row }">{{ row.seriesTitle || (row.seriesId ? `系列 #${row.seriesId}` : '单篇') }}</template></el-table-column>
        <el-table-column label="状态" width="125"><template #default="{ row }"><el-tag :type="statusMeta(row.status).type">{{ statusMeta(row.status).label }}</el-tag></template></el-table-column>
        <el-table-column label="更新时间" min-width="170"><template #default="{ row }">{{ formatDate(row.updatedAt) }}</template></el-table-column>
        <el-table-column label="操作" width="230" fixed="right"><template #default="{ row }"><div class="actions"><el-button size="small" @click="showDetail(row)">详情</el-button><el-button v-if="row.status === 'IMPORTED'" size="small" @click="assign(row)">加入合集</el-button><el-button v-if="row.status === 'FAILED'" size="small" type="primary" :loading="retryingId === row.novelId" @click="retry(row)">重试</el-button></div></template></el-table-column>
      </el-table>
    </el-card>

    <el-drawer v-model="detailOpen" title="小说入库详情" size="min(520px, 100%)">
      <template v-if="selected"><el-descriptions :column="1" border>
        <el-descriptions-item label="小说 ID">{{ selected.novelId }}</el-descriptions-item>
        <el-descriptions-item label="标题">{{ selected.title }}</el-descriptions-item>
        <el-descriptions-item label="作者">{{ selected.authorName || '—' }}</el-descriptions-item>
        <el-descriptions-item label="系列">{{ selected.seriesTitle || selected.seriesId || '单篇' }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{ statusMeta(selected.status).label }}</el-descriptions-item>
        <el-descriptions-item label="字数">{{ selected.textLength ?? '—' }}</el-descriptions-item>
        <el-descriptions-item label="Komga Book ID">{{ selected.komgaBookId || '—' }}</el-descriptions-item>
        <el-descriptions-item label="归档路径">{{ selected.archivePath || '—' }}</el-descriptions-item>
        <el-descriptions-item label="最近错误">{{ selected.lastError || '—' }}</el-descriptions-item>
      </el-descriptions><p class="detail-link"><a :href="pixivUrl(selected.novelId)" target="_blank" rel="noopener noreferrer">在 Pixiv 打开小说 ↗</a></p></template>
    </el-drawer>
    <el-dialog v-model="collectionDialog" title="加入小说合集" width="min(460px, 95vw)"><el-select v-model="selectedCollectionId" placeholder="选择合集" style="width:100%"><el-option v-for="item in collections" :key="item.id" :label="item.name" :value="item.id" /></el-select><template #footer><el-button @click="collectionDialog = false">取消</el-button><el-button type="primary" :disabled="!selectedCollectionId" @click="saveAssignment">加入</el-button></template></el-dialog>
  </div>
</template>

<script setup>
import { onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'

const router = useRouter()
const records = ref([])
const loading = ref(false)
const limit = ref(50)
const retryingId = ref(null)
const detailOpen = ref(false)
const selected = ref(null)
const collections = ref([]), collectionDialog = ref(false), selectedCollectionId = ref(null), assigningNovelId = ref(null)
const statusMeta = status => ({
  DISCOVERED: { label: '已发现', type: 'info' }, FETCHING: { label: '抓取中', type: 'primary' },
  PACKAGING: { label: '打包中', type: 'primary' }, WAITING_KOMGA: { label: '等待 Komga', type: 'warning' },
  IMPORTED: { label: '已入库', type: 'success' }, FAILED: { label: '失败', type: 'danger' }
}[status] || { label: status || '未知', type: 'info' })
const formatDate = value => value ? new Date(value).toLocaleString('zh-CN') : '—'
const pixivUrl = id => `https://www.pixiv.net/novel/show.php?id=${Number(id)}`

async function load() {
  loading.value = true
  try { records.value = (await pixiv.listNovels(limit.value)).data || [] }
  finally { loading.value = false }
}
function showDetail(row) { selected.value = row; detailOpen.value = true }
async function assign(row) { assigningNovelId.value = row.novelId; selectedCollectionId.value = null; collections.value = (await pixiv.listCollections()).data || []; collectionDialog.value = true }
async function saveAssignment() { await pixiv.addCollectionBooks(selectedCollectionId.value, [assigningNovelId.value]); collectionDialog.value = false; ElMessage.success('已加入 Komga 小说合集') }
async function retry(row) {
  try { await ElMessageBox.confirm(`重新提交“${row.title}”的导入任务？`, '确认重试', { type: 'warning' }) }
  catch { return }
  retryingId.value = row.novelId
  try {
    await pixiv.importNovel(row.novelId, row.seriesId)
    ElMessage.success('已重新提交导入任务')
    await load()
  } finally { retryingId.value = null }
}
onMounted(() => { void load() })
</script>

<style scoped>
.pixiv-page { max-width: 1320px; margin: 0 auto; }
.toolbar { display: flex; justify-content: space-between; align-items: center; margin-bottom: 16px; color: var(--app-text-muted, #8492a8); font-size: 12px; }
.title { font-weight: 600; }
.secondary { margin-top: 5px; color: var(--app-text-muted, #8492a8); font-size: 12px; }
.actions { display: flex; gap: 5px; }
.actions :deep(.el-button + .el-button) { margin-left: 0; }
.detail-link { margin-top: 20px; }
.detail-link a { color: var(--app-accent, #4169e1); text-decoration: none; }
</style>
