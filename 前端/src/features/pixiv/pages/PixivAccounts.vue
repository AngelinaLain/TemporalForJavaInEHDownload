<template>
  <div class="pixiv-page">
    <PageHeading title="Pixiv 账号池" eyebrow="ACCOUNT POOL" description="维护抓取账号的 refresh token、优先级与状态。令牌仅在提交时传输，页面不会显示已保存的令牌。">
      <template #actions><el-button @click="load">刷新</el-button><el-button type="primary" @click="openCreate">添加账号</el-button></template>
    </PageHeading>
    <el-alert class="notice" type="info" :closable="false" show-icon title="账号按优先级和最久未使用时间轮询；触发限流后自动冷却，失效令牌需重新填写。" />
    <el-card shadow="never">
      <el-table :data="accounts" v-loading="loading" row-key="id" empty-text="尚未添加 Pixiv 账号">
        <el-table-column prop="accountName" label="备注" min-width="150" />
        <el-table-column label="Pixiv 用户" min-width="160"><template #default="{ row }">{{ row.pixivUserName || row.pixivUserId || '尚未验证' }}</template></el-table-column>
        <el-table-column label="状态" width="120"><template #default="{ row }"><el-tag :type="statusMeta(row.status, row.cooldownUntil).type">{{ statusMeta(row.status, row.cooldownUntil).label }}</el-tag></template></el-table-column>
        <el-table-column prop="priority" label="优先级" width="90" />
        <el-table-column prop="totalRequests" label="请求数" width="95" />
        <el-table-column label="冷却截止" min-width="150"><template #default="{ row }">{{ formatDate(row.cooldownUntil) }}</template></el-table-column>
        <el-table-column label="最近使用" min-width="150"><template #default="{ row }">{{ formatDate(row.lastUsedAt) }}</template></el-table-column>
        <el-table-column prop="lastError" label="最近错误" min-width="160" show-overflow-tooltip />
        <el-table-column label="操作" width="220" fixed="right"><template #default="{ row }"><div class="actions">
          <el-button size="small" :loading="verifyingId === row.id" :disabled="verifyingId !== null" @click="verify(row)">测试连通性</el-button>
          <el-button size="small" @click="openEdit(row)">编辑</el-button>
          <el-button size="small" type="danger" plain @click="remove(row)">删除</el-button>
        </div></template></el-table-column>
      </el-table>
      <el-empty v-if="!loading && !accounts.length" description="添加账号后即可搜索 Pixiv 小说" />
    </el-card>

    <el-dialog v-model="dialogOpen" :title="form.id ? '编辑 Pixiv 账号' : '添加 Pixiv 账号'" width="520px" destroy-on-close @closed="clearForm">
      <el-form label-width="110px" @submit.prevent="save">
        <el-form-item label="备注名称" required><el-input v-model="form.accountName" maxlength="128" placeholder="例如：主账号" /></el-form-item>
        <el-form-item :label="form.id ? '更新令牌' : 'Refresh Token'" :required="!form.id || form.requiresToken">
          <el-input v-model="form.refreshToken" type="password" show-password autocomplete="new-password" :placeholder="form.id ? '留空表示保留原令牌' : '粘贴 Pixiv refresh token'" />
        </el-form-item>
        <el-form-item v-if="form.id" label="令牌说明"><span class="hint">已有令牌不会回填；修改失效账号时请填写新令牌。</span></el-form-item>
        <el-form-item label="优先级"><el-input-number v-model="form.priority" :min="0" :max="1000" /></el-form-item>
        <el-form-item label="参与轮询"><el-switch v-model="form.enabled" /></el-form-item>
      </el-form>
      <template #footer><el-button @click="dialogOpen = false">取消</el-button><el-button type="primary" :loading="saving" @click="save">保存</el-button></template>
    </el-dialog>
  </div>
</template>

<script setup>
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'

const accounts = ref([])
const loading = ref(false)
const saving = ref(false)
const verifyingId = ref(null)
const dialogOpen = ref(false)
const initial = () => ({ id: null, accountName: '', refreshToken: '', priority: 10, enabled: true, requiresToken: false })
const form = reactive(initial())

const statusMeta = (status, cooldownUntil) => status === 'RATE_LIMITED' && cooldownUntil && new Date(cooldownUntil) < new Date()
  ? { label: '冷却结束', type: 'success' } : ({
  ACTIVE: { label: '可用', type: 'success' }, RATE_LIMITED: { label: '冷却中', type: 'warning' },
  EXPIRED: { label: '令牌失效', type: 'danger' }, DISABLED: { label: '已停用', type: 'info' }
}[status] || { label: status || '未知', type: 'info' })
const formatDate = value => value ? new Date(value).toLocaleString('zh-CN') : '—'

async function load() {
  loading.value = true
  try { accounts.value = (await pixiv.listAccounts()).data || [] }
  finally { loading.value = false }
}
function clearForm() { Object.assign(form, initial()) }
function openCreate() { clearForm(); dialogOpen.value = true }
function openEdit(row) {
  Object.assign(form, initial(), { id: row.id, accountName: row.accountName, priority: row.priority,
    enabled: row.status !== 'DISABLED', requiresToken: row.status === 'EXPIRED' })
  dialogOpen.value = true
}

async function save() {
  if (saving.value) return
  if (!form.accountName.trim()) return ElMessage.warning('请输入备注名称')
  if ((!form.id || form.requiresToken) && !form.refreshToken.trim()) return ElMessage.warning('请输入 refresh token')
  const payload = { accountName: form.accountName.trim(), refreshToken: form.refreshToken.trim() || null,
    priority: form.priority, enabled: form.enabled }
  saving.value = true
  try {
    if (form.id) await pixiv.updateAccount(form.id, payload)
    else await pixiv.createAccount(payload)
    dialogOpen.value = false
    clearForm()
    ElMessage.success('账号已保存')
    await load()
  } finally { saving.value = false }
}

async function verify(row) {
  verifyingId.value = row.id
  try {
    await pixiv.verifyAccount(row.id)
    ElMessage.success('Pixiv 账号验证成功')
    await load()
  } finally { verifyingId.value = null }
}

async function remove(row) {
  try { await ElMessageBox.confirm(`删除账号“${row.accountName}”？此操作无法恢复。`, '确认删除', { type: 'warning' }) }
  catch { return }
  await pixiv.deleteAccount(row.id)
  ElMessage.success('账号已删除')
  await load()
}

onMounted(() => { void load() })
</script>

<style scoped>
.pixiv-page { max-width: 1320px; margin: 0 auto; }
.notice { margin-bottom: 16px; }
.actions { display: flex; gap: 4px; flex-wrap: wrap; }
.actions :deep(.el-button + .el-button) { margin-left: 0; }
.hint { color: var(--app-text-muted, #8492a8); font-size: 12px; line-height: 1.6; }
</style>
