<template>
  <div class="pixiv-page">
    <PageHeading title="Pixiv 小说合集" eyebrow="NOVEL COLLECTIONS" description="为小说建立独立归档目录，并同步到 Komga 合集。">
      <template #actions><el-button @click="router.push('/pixiv-subscriptions')">小说订阅</el-button><el-button type="primary" @click="openCreate">新建合集</el-button></template>
    </PageHeading>
    <el-card shadow="never"><el-table :data="collections" v-loading="loading" row-key="id" empty-text="暂无小说合集">
      <el-table-column prop="name" label="名称" min-width="210" /><el-table-column prop="description" label="描述" min-width="260" />
      <el-table-column prop="itemCount" label="小说数" width="100" /><el-table-column label="Komga" min-width="180"><template #default="{ row }">{{ row.komgaCollectionId || '首次导入后创建' }}</template></el-table-column>
      <el-table-column label="操作" width="220"><template #default="{ row }"><el-button size="small" @click="showBooks(row)">书籍</el-button><el-button size="small" @click="openEdit(row)">编辑</el-button><el-button size="small" type="danger" text @click="remove(row)">删除</el-button></template></el-table-column>
    </el-table></el-card>
    <el-dialog v-model="dialog" :title="editingId ? '编辑小说合集' : '新建小说合集'" width="min(500px, 95vw)"><el-form label-width="75px"><el-form-item label="名称"><el-input v-model="form.name" maxlength="120" /></el-form-item><el-form-item label="描述"><el-input v-model="form.description" type="textarea" :rows="3" maxlength="1000" /></el-form-item></el-form><template #footer><el-button @click="dialog = false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存</el-button></template></el-dialog>
    <el-drawer v-model="booksOpen" :title="`${booksTitle} · 书籍`" size="min(700px, 100%)"><el-table :data="books"><el-table-column prop="title" label="标题" min-width="250" /><el-table-column prop="authorName" label="作者" min-width="150" /><el-table-column label="操作" width="90"><template #default="{ row }"><el-button size="small" @click="selectedBook = row">详情</el-button></template></el-table-column></el-table><el-descriptions v-if="selectedBook" title="作品详情" :column="1" border class="book-detail"><el-descriptions-item label="标题">{{ selectedBook.title }}</el-descriptions-item><el-descriptions-item label="作者">{{ selectedBook.authorName || '—' }}</el-descriptions-item><el-descriptions-item label="标签"><el-tag v-for="tag in parseTags(selectedBook.tags)" :key="tag" class="tag">{{ tag }}</el-tag><span v-if="!parseTags(selectedBook.tags).length">—</span></el-descriptions-item><el-descriptions-item label="描述">{{ selectedBook.caption || '—' }}</el-descriptions-item><el-descriptions-item label="源链接"><a :href="selectedBook.sourceUrl" target="_blank" rel="noopener noreferrer">在 Pixiv 打开 ↗</a></el-descriptions-item><el-descriptions-item label="Komga 链接"><a v-if="selectedBook.komgaUrl" :href="selectedBook.komgaUrl" target="_blank" rel="noopener noreferrer">在 Komga 打开 ↗</a><span v-else>尚无可用链接</span></el-descriptions-item></el-descriptions></el-drawer>
  </div>
</template>
<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'
const router = useRouter()
const collections = ref([]), books = ref([]), selectedBook = ref(null), loading = ref(false), saving = ref(false), dialog = ref(false), booksOpen = ref(false), booksTitle = ref(''), editingId = ref(null)
const form = reactive({ name: '', description: '' })
async function load() { loading.value = true; try { collections.value = (await pixiv.listCollections()).data || [] } finally { loading.value = false } }
function openCreate() { editingId.value = null; Object.assign(form, { name: '', description: '' }); dialog.value = true }
function openEdit(row) { editingId.value = row.id; Object.assign(form, { name: row.name, description: row.description || '' }); dialog.value = true }
async function save() { if (!form.name.trim()) return ElMessage.warning('请输入合集名称'); saving.value = true; try { if (editingId.value) await pixiv.updateCollection(editingId.value, form); else await pixiv.createCollection(form); dialog.value = false; await load() } finally { saving.value = false } }
async function showBooks(row) { booksTitle.value = row.name; selectedBook.value = null; books.value = (await pixiv.collectionBooks(row.id)).data || []; booksOpen.value = true }
function parseTags(raw) { try { const tags = JSON.parse(raw || '[]'); return Array.isArray(tags) ? tags : [] } catch { return [] } }
async function remove(row) { try { await ElMessageBox.confirm(`删除合集“${row.name}”？已归档 EPUB 文件不会删除。`, '确认删除', { type: 'warning' }) } catch { return }; await pixiv.deleteCollection(row.id); await load() }
onMounted(load)
</script>
<style scoped>.pixiv-page { max-width: 1320px; margin: 0 auto; }.book-detail { margin-top: 24px; }.tag { margin: 2px 5px 2px 0; }a { color: var(--app-accent, #4169e1); text-decoration: none; }</style>
