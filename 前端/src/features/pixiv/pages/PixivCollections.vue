<template>
  <div class="pixiv-page">
    <PageHeading
      title="Pixiv 小说合集"
      eyebrow="NOVEL COLLECTIONS"
      description="为小说建立独立归档目录，并同步到 Komga 合集。"
    >
      <template #actions
        ><el-button @click="router.push('/pixiv-subscriptions')">小说订阅</el-button
        ><el-button type="primary" @click="openCreate">新建合集</el-button></template
      >
    </PageHeading>
    <div v-loading="loading" class="px-stack">
      <div v-for="row in collections" :key="row.id" class="px-panel px-stack">
        <div class="px-row px-between">
          <strong>{{ row.name }} · {{ row.itemCount }} 篇</strong
          ><span class="px-sub">Komga · {{ row.komgaCollectionId || '首次导入后创建' }}</span>
        </div>
        <p v-if="row.description" class="px-desc">{{ row.description }}</p>
        <div class="px-row">
          <el-button @click="router.push({ path: '/pixiv-gallery', query: { collection: row.id } })"
            >在书架查看</el-button
          >
          <el-button @click="openEdit(row)">编辑</el-button
          ><el-button type="danger" text @click="remove(row)">删除</el-button>
        </div>
      </div>
      <el-empty v-if="!collections.length" description="暂无小说合集" />
    </div>
    <el-dialog v-model="dialog" :title="editingId ? '编辑小说合集' : '新建小说合集'" width="min(500px, 95vw)"
      ><el-form label-width="75px"
        ><el-form-item label="名称"><el-input v-model="form.name" maxlength="120" /></el-form-item
        ><el-form-item label="描述"
          ><el-input v-model="form.description" type="textarea" :rows="3" maxlength="1000" /></el-form-item></el-form
      ><template #footer
        ><el-button @click="dialog = false">取消</el-button
        ><el-button type="primary" :loading="saving" @click="save">保存</el-button></template
      ></el-dialog
    >
  </div>
</template>
<script setup>
import { onMounted, reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'
import '../pixiv.css'
const router = useRouter()
const collections = ref([]),
  loading = ref(false),
  saving = ref(false),
  dialog = ref(false),
  editingId = ref(null)
const form = reactive({ name: '', description: '' })
async function load() {
  loading.value = true
  try {
    collections.value = (await pixiv.listCollections()).data || []
  } finally {
    loading.value = false
  }
}
function openCreate() {
  editingId.value = null
  Object.assign(form, { name: '', description: '' })
  dialog.value = true
}
function openEdit(row) {
  editingId.value = row.id
  Object.assign(form, { name: row.name, description: row.description || '' })
  dialog.value = true
}
async function save() {
  if (!form.name.trim()) return ElMessage.warning('请输入合集名称')
  saving.value = true
  try {
    if (editingId.value) await pixiv.updateCollection(editingId.value, form)
    else await pixiv.createCollection(form)
    dialog.value = false
    await load()
  } finally {
    saving.value = false
  }
}
async function remove(row) {
  try {
    await ElMessageBox.confirm(`删除合集“${row.name}”？已归档 EPUB 文件不会删除。`, '确认删除', { type: 'warning' })
  } catch {
    return
  }
  await pixiv.deleteCollection(row.id)
  await load()
}
onMounted(load)
</script>
