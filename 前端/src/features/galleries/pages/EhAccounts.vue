<template>
  <div class="accounts-page">
    <PageHeading title="EH 账号池" eyebrow="ACCOUNT POOL" description="登录 EH 论坛后自动取得画廊 Cookie，并在后端加密保存。密码只用于本次登录。">
      <template #actions><el-button @click="load">刷新</el-button><el-button type="primary" @click="openCreate">添加账号</el-button></template>
    </PageHeading>
    <el-alert class="notice" type="info" :closable="false" show-icon title="账号按优先级轮询。登录遇到验证码时，请先在官方网页完成验证，再回到这里重试。" />
    <el-card shadow="never">
      <el-table :data="accounts" v-loading="loading" row-key="id" empty-text="尚未添加 EH 账号">
        <el-table-column prop="name" label="备注" min-width="150" />
        <el-table-column prop="username" label="EH 用户名" min-width="150" />
        <el-table-column label="状态" width="95"><template #default="{ row }"><el-tag :type="row.enabled ? 'success' : 'info'">{{ row.enabled ? '启用' : '停用' }}</el-tag></template></el-table-column>
        <el-table-column prop="priority" label="优先级" width="90" />
        <el-table-column label="最近登录" min-width="160"><template #default="{ row }">{{ row.lastLoginAt ? new Date(row.lastLoginAt).toLocaleString('zh-CN') : '—' }}</template></el-table-column>
        <el-table-column label="操作" width="250" fixed="right"><template #default="{ row }">
          <el-button size="small" @click="openEdit(row)">编辑</el-button>
          <el-button size="small" @click="openLogin(row)">重新登录</el-button>
          <el-button size="small" type="danger" plain @click="remove(row)">删除</el-button>
        </template></el-table-column>
      </el-table>
    </el-card>
    <el-dialog v-model="dialogOpen" :title="form.id ? (loginMode ? '重新登录 EH' : '编辑 EH 账号') : '添加 EH 账号'" width="520px" destroy-on-close @closed="clearForm">
      <el-form label-width="105px" @submit.prevent="submit">
        <el-form-item label="账号名称" required><el-input v-model="form.name" maxlength="128" /></el-form-item>
        <el-form-item label="EH 用户名" :required="loginMode"><el-input v-model="form.username" maxlength="128" :disabled="!loginMode" autocomplete="username" /></el-form-item>
        <el-form-item v-if="loginMode" label="EH 密码" required><el-input v-model="form.password" type="password" show-password autocomplete="current-password" /></el-form-item>
        <el-form-item label="优先级"><el-input-number v-model="form.priority" :min="0" :max="1000" /></el-form-item>
        <el-form-item label="参与轮询"><el-switch v-model="form.enabled" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="dialogOpen = false">取消</el-button><el-button type="primary" :loading="saving" @click="submit">{{ loginMode ? '登录并保存 Cookie' : '保存设置' }}</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../../../api'
import PageHeading from '../../../shared/components/PageHeading.vue'

const accounts = ref([]), loading = ref(false), saving = ref(false), dialogOpen = ref(false), loginMode = ref(true)
const initial = () => ({ id: null, name: '', username: '', password: '', priority: 10, enabled: true })
const form = reactive(initial())
function clearForm() { Object.assign(form, initial()) }
function openCreate() { clearForm(); loginMode.value = true; dialogOpen.value = true }
function openEdit(row) { Object.assign(form, initial(), row); loginMode.value = false; dialogOpen.value = true }
function openLogin(row) { Object.assign(form, initial(), row); loginMode.value = true; dialogOpen.value = true }
async function load() {
  loading.value = true
  try { accounts.value = (await api.get('/eh/accounts')).data || [] }
  finally { loading.value = false }
}
async function submit() {
  if (saving.value) return
  if (!form.name.trim()) return ElMessage.warning('请输入账号名称')
  if (loginMode.value && (!form.username.trim() || !form.password)) return ElMessage.warning('请输入 EH 用户名和密码')
  saving.value = true
  try {
    const payload = { id: form.id, name: form.name.trim(), username: form.username.trim(), priority: form.priority, enabled: form.enabled }
    if (loginMode.value) await api.post('/eh/accounts/login', { ...payload, password: form.password }, { timeout: 60000 })
    else await api.put(`/eh/accounts/${form.id}`, payload)
    dialogOpen.value = false
    clearForm()
    ElMessage.success(loginMode.value ? 'EH 登录成功，Cookie 已保存' : '账号设置已保存')
    await load()
  } finally { saving.value = false; form.password = '' }
}
async function remove(row) {
  try { await ElMessageBox.confirm(`删除 EH 账号“${row.name}”？`, '确认删除', { type: 'warning' }) }
  catch { return }
  await api.delete(`/eh/accounts/${row.id}`)
  ElMessage.success('账号已删除')
  await load()
}
onMounted(() => { void load() })
</script>

<style scoped>
.accounts-page { max-width: 1320px; margin: 0 auto; }
.notice { margin-bottom: 16px; }
</style>
