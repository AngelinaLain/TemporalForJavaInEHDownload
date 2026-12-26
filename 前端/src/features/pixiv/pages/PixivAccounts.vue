<template>
  <div class="pixiv-page">
    <PageHeading
      title="Pixiv 账号池"
      eyebrow="ACCOUNT POOL"
      description="通过 Pixiv 登录获取抓取授权，管理账号优先级与状态。此页面不接收账号密码或 refresh token。"
    >
      <template #actions
        ><el-button @click="load">刷新</el-button
        ><el-button type="primary" @click="openCreate">添加账号</el-button></template
      >
    </PageHeading>
    <el-alert
      class="notice"
      type="info"
      :closable="false"
      show-icon
      title="账号按优先级和最久未使用时间轮询；令牌失效时重新打开 Pixiv 登录授权。"
    />
    <el-card shadow="never">
      <div v-loading="loading" class="px-stack">
        <article class="px-inset px-stack" v-for="row in accounts" :key="row.id">
          <div class="px-row px-between">
            <strong>{{ row.accountName }} · {{ row.pixivUserName || row.pixivUserId || '尚未验证' }}</strong>
            <el-tag :type="statusMeta(row.status, row.cooldownUntil).type">{{
              statusMeta(row.status, row.cooldownUntil).label
            }}</el-tag>
          </div>
          <div class="px-row px-sub">
            <span>优先级 {{ row.priority }}</span
            ><span>请求 {{ row.totalRequests }} 次</span><span>最近使用 {{ formatDate(row.lastUsedAt) }}</span
            ><span v-if="row.cooldownUntil">冷却截止 {{ formatDate(row.cooldownUntil) }}</span>
          </div>
          <p v-if="row.lastError" class="px-desc">{{ row.lastError }}</p>
          <div class="px-row">
            <el-button :loading="verifyingId === row.id" :disabled="verifyingId !== null" @click="verify(row)"
              >测试连通性</el-button
            >
            <el-button @click="openEdit(row)">编辑</el-button>
            <el-button type="danger" plain @click="remove(row)">删除</el-button>
          </div>
        </article>
      </div>
      <el-empty v-if="!loading && !accounts.length" description="添加账号后即可搜索 Pixiv 小说" />
    </el-card>

    <el-dialog
      v-model="dialogOpen"
      :title="form.id ? '管理 Pixiv 账号' : '添加 Pixiv 账号'"
      width="min(580px,94vw)"
      destroy-on-close
      @closed="clearForm"
    >
      <el-form label-width="110px" @submit.prevent="form.id ? saveSettings() : startLogin()">
        <el-form-item label="账号名称" required
          ><el-input v-model="form.accountName" maxlength="128" placeholder="Pixiv ID、邮箱或便于识别的备注"
        /></el-form-item>
        <el-form-item label="优先级"><el-input-number v-model="form.priority" :min="0" :max="1000" /></el-form-item>
        <el-form-item label="参与轮询"><el-switch v-model="form.enabled" /></el-form-item>
      </el-form>
      <div class="oauth-flow">
        <el-alert
          type="info"
          :closable="false"
          title="在 Pixiv 官方页面输入账号密码并完成验证码；本站只接收一次性授权码。"
        />
        <div class="oauth-actions">
          <el-button :loading="startingLogin" @click="startLogin">{{
            loginUrl ? '重新生成登录链接' : '获取 Pixiv 登录链接'
          }}</el-button>
          <a v-if="loginUrl" :href="loginUrl" target="_blank" rel="noopener noreferrer" class="login-link"
            >打开 Pixiv 登录 ↗</a
          >
        </div>
        <template v-if="loginUrl">
          <p class="hint">
            在新页面按 F12 打开“网络”，开启“保留日志”。登录后找到 callback 或 pixiv:// 请求，复制其中的 code
            参数或完整地址。授权码通常很快过期，请立即提交。
          </p>
          <el-input
            v-model="authorizationCode"
            type="textarea"
            :rows="2"
            maxlength="2048"
            placeholder="粘贴一次性授权码或回调地址"
          />
          <el-button type="primary" :loading="finishingLogin" :disabled="!authorizationCode.trim()" @click="finishLogin"
            >完成授权并保存账号</el-button
          >
        </template>
      </div>
      <template #footer
        ><el-button @click="dialogOpen = false">关闭</el-button
        ><el-button v-if="form.id" type="primary" :loading="saving" @click="saveSettings"
          >保存账号设置</el-button
        ></template
      >
    </el-dialog>
  </div>
</template>

<script setup>
import '../pixiv.css'
import { onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'

const accounts = ref([])
const loading = ref(false)
const saving = ref(false)
const startingLogin = ref(false)
const finishingLogin = ref(false)
const verifyingId = ref(null)
const dialogOpen = ref(false)
const loginUrl = ref('')
const loginState = ref('')
const authorizationCode = ref('')
const initial = () => ({ id: null, accountName: '', priority: 10, enabled: true, originalStatus: '' })
const form = reactive(initial())

const statusMeta = (status, cooldownUntil) =>
  status === 'RATE_LIMITED' && cooldownUntil && new Date(cooldownUntil) < new Date()
    ? { label: '冷却结束', type: 'success' }
    : {
        ACTIVE: { label: '可用', type: 'success' },
        RATE_LIMITED: { label: '冷却中', type: 'warning' },
        EXPIRED: { label: '令牌失效', type: 'danger' },
        DISABLED: { label: '已停用', type: 'info' }
      }[status] || { label: status || '未知', type: 'info' }
const formatDate = (value) => (value ? new Date(value).toLocaleString('zh-CN') : '—')

async function load() {
  loading.value = true
  try {
    accounts.value = (await pixiv.listAccounts()).data || []
  } finally {
    loading.value = false
  }
}
function clearForm() {
  Object.assign(form, initial())
  loginUrl.value = ''
  loginState.value = ''
  authorizationCode.value = ''
}
function openCreate() {
  clearForm()
  dialogOpen.value = true
}
function openEdit(row) {
  clearForm()
  Object.assign(form, initial(), {
    id: row.id,
    accountName: row.accountName,
    priority: row.priority,
    enabled: row.status !== 'DISABLED',
    originalStatus: row.status
  })
  dialogOpen.value = true
}

async function saveSettings() {
  if (saving.value) return
  if (!form.accountName.trim()) return ElMessage.warning('请输入备注名称')
  if (form.originalStatus === 'EXPIRED' && form.enabled) return ElMessage.warning('令牌已失效，请先重新授权')
  const payload = {
    accountName: form.accountName.trim(),
    refreshToken: null,
    priority: form.priority,
    enabled: form.enabled
  }
  saving.value = true
  try {
    await pixiv.updateAccount(form.id, payload)
    dialogOpen.value = false
    clearForm()
    ElMessage.success('账号已保存')
    await load()
  } finally {
    saving.value = false
  }
}

async function startLogin() {
  if (!form.accountName.trim()) return ElMessage.warning('请输入账号名称')
  startingLogin.value = true
  loginUrl.value = ''
  loginState.value = ''
  authorizationCode.value = ''
  try {
    const result = (
      await pixiv.startAccountLogin({
        accountName: form.accountName.trim(),
        priority: form.priority,
        enabled: form.enabled,
        accountId: form.id
      })
    ).data
    loginState.value = result.state
    loginUrl.value = result.loginUrl
  } finally {
    startingLogin.value = false
  }
}

async function finishLogin() {
  if (!loginState.value || !authorizationCode.value.trim()) return
  finishingLogin.value = true
  try {
    await pixiv.completeAccountLogin({ state: loginState.value, authorizationCode: authorizationCode.value.trim() })
    dialogOpen.value = false
    clearForm()
    ElMessage.success('Pixiv 账号授权成功')
    await load()
  } finally {
    finishingLogin.value = false
    authorizationCode.value = ''
    loginState.value = ''
    loginUrl.value = ''
  }
}

async function verify(row) {
  verifyingId.value = row.id
  try {
    await pixiv.verifyAccount(row.id)
    ElMessage.success('Pixiv 账号验证成功')
    await load()
  } finally {
    verifyingId.value = null
  }
}

async function remove(row) {
  try {
    await ElMessageBox.confirm(`删除账号“${row.accountName}”？此操作无法恢复。`, '确认删除', { type: 'warning' })
  } catch {
    return
  }
  await pixiv.deleteAccount(row.id)
  ElMessage.success('账号已删除')
  await load()
}

onMounted(() => {
  void load()
})
</script>

<style scoped>
.pixiv-page {
  max-width: 1320px;
  margin: 0 auto;
}
.notice {
  margin-bottom: 16px;
}
.actions {
  display: flex;
  gap: 4px;
  flex-wrap: wrap;
}
.actions :deep(.el-button + .el-button) {
  margin-left: 0;
}
.hint {
  color: var(--app-text-muted, #8492a8);
  font-size: 12px;
  line-height: 1.6;
}
.oauth-flow {
  display: grid;
  gap: 12px;
  border-top: 1px solid var(--app-border, #e7eaf0);
  padding-top: 18px;
}
.oauth-actions {
  display: flex;
  align-items: center;
  gap: 14px;
  flex-wrap: wrap;
}
.login-link {
  color: var(--app-accent, #4169e1);
  text-decoration: none;
}
.login-link:hover {
  text-decoration: underline;
}
</style>
