<template>
  <div class="pixiv-page">
    <PageHeading title="Pixiv 流量与代理" eyebrow="PIXIV SETTINGS" description="调整 Pixiv 请求速率，并配置小说检索、授权和图片下载使用的 HTTP 代理。">
      <template #actions><el-button :loading="loading || proxyLoading" @click="refresh">刷新</el-button></template>
    </PageHeading>
    <el-card shadow="never" v-loading="loading">
      <el-form class="settings-form" label-width="170px" @submit.prevent="save">
        <el-form-item label="每分钟最多请求数">
          <el-input-number v-model="form.requestsPerMinute" :min="1" :max="600" :step="1" />
          <div class="hint">默认 12 次，约每 5 秒发起一次。包含登录、检索、小说详情及嵌入图片元数据请求。</div>
        </el-form-item>
        <el-form-item label="同时请求数">
          <el-input-number v-model="form.maxConcurrent" :min="1" :max="8" :step="1" />
          <div class="hint">默认 1 个。提高后可并行请求，但总速率仍受上面的限制。</div>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="saving" :disabled="loading || !changed" @click="save">保存设置</el-button>
          <span class="hint saved-hint">保存后 worker 最多约 2 秒读取新设置。</span>
        </el-form-item>
      </el-form>
    </el-card>
    <el-card class="proxy-card" shadow="never" v-loading="proxyLoading">
      <template #header><strong>Pixiv HTTP 代理</strong></template>
      <el-alert v-if="proxySaved && !proxySaved.url" type="warning" :closable="false" title="尚未配置代理；请保存后再进行 Pixiv 授权或检索。" />
      <p v-else-if="proxySaved?.source === 'ENVIRONMENT'" class="hint">当前使用服务器环境配置；保存后将使用这里的设置。</p>
      <el-form class="settings-form" label-width="170px" @submit.prevent="saveProxy">
        <el-form-item label="代理地址">
          <el-input v-model="proxyForm.url" placeholder="http://10.10.10.32:7893" clearable @blur="extractProxyCredentials" />
          <div class="hint">可粘贴带账号密码的完整代理地址；保存时会分开加密存放密码。地址必须能从容器访问。</div>
        </el-form-item>
        <el-form-item label="用户名"><el-input v-model="proxyForm.username" autocomplete="off" /></el-form-item>
        <el-form-item label="密码">
          <el-input v-model="proxyForm.password" type="password" show-password autocomplete="new-password"
            :disabled="proxyForm.clearPassword" :placeholder="proxySaved?.passwordConfigured ? '已设置；留空保持原密码' : '未设置密码'" />
          <div class="hint">保存后不会再显示原密码。</div>
          <el-checkbox v-model="proxyForm.clearPassword" @change="proxyForm.password = ''">清除已保存的密码</el-checkbox>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="proxySaving" :disabled="proxyLoading || !proxyChanged" @click="saveProxy">保存代理设置</el-button>
          <span class="hint saved-hint">保存后新请求会使用更新的代理，worker 最多约 2 秒读取新设置。</span>
        </el-form-item>
      </el-form>
    </el-card>
  </div>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import * as pixiv from '../api'

const form = reactive({ requestsPerMinute: 12, maxConcurrent: 1 })
const saved = ref(null)
const loading = ref(false)
const saving = ref(false)
const changed = computed(() => !saved.value || form.requestsPerMinute !== saved.value.requestsPerMinute || form.maxConcurrent !== saved.value.maxConcurrent)
const proxyForm = reactive({ url: '', username: '', password: '', clearPassword: false })
const proxySaved = ref(null)
const proxyLoading = ref(false)
const proxySaving = ref(false)
const proxyChanged = computed(() => !proxySaved.value || proxyForm.url !== proxySaved.value.url ||
  proxyForm.username !== proxySaved.value.username || !!proxyForm.password || proxyForm.clearPassword)

async function load() {
  loading.value = true
  try {
    const settings = (await pixiv.getTrafficSettings()).data
    Object.assign(form, settings)
    saved.value = { ...settings }
  } finally { loading.value = false }
}

async function save() {
  if (saving.value || loading.value) return
  const settings = { requestsPerMinute: form.requestsPerMinute, maxConcurrent: form.maxConcurrent }
  if (!Number.isInteger(settings.requestsPerMinute) || settings.requestsPerMinute < 1 || settings.requestsPerMinute > 600 ||
      !Number.isInteger(settings.maxConcurrent) || settings.maxConcurrent < 1 || settings.maxConcurrent > 8) {
    return ElMessage.warning('请输入有效的速率和并发数')
  }
  saving.value = true
  try {
    const result = (await pixiv.updateTrafficSettings(settings)).data
    Object.assign(form, result)
    saved.value = { ...result }
    ElMessage.success('Pixiv 流量设置已保存')
  } finally { saving.value = false }
}

function extractProxyCredentials() {
  try {
    const url = new URL(proxyForm.url.trim())
    if (url.username || url.password) {
      proxyForm.username = decodeURIComponent(url.username)
      proxyForm.password = decodeURIComponent(url.password)
      proxyForm.clearPassword = false
      proxyForm.url = url.origin
    }
  } catch { /* Validation below reports malformed URLs. */ }
}

async function loadProxy() {
  proxyLoading.value = true
  try {
    const settings = (await pixiv.getProxySettings()).data
    proxySaved.value = settings
    Object.assign(proxyForm, { url: settings.url || '', username: settings.username || '', password: '', clearPassword: false })
  } finally { proxyLoading.value = false }
}

async function saveProxy() {
  if (proxySaving.value || proxyLoading.value) return
  extractProxyCredentials()
  try {
    const url = new URL(proxyForm.url.trim())
    if (url.protocol !== 'http:' || !url.hostname || !url.port || url.username || url.password ||
        (url.pathname !== '/' && url.pathname !== '') || url.search || url.hash) throw new Error('invalid')
  } catch { return ElMessage.warning('请输入不含账号密码的 HTTP 代理地址及端口') }
  proxySaving.value = true
  try {
    const settings = (await pixiv.updateProxySettings({ url: proxyForm.url.trim(), username: proxyForm.username.trim(),
      password: proxyForm.password || null, clearPassword: proxyForm.clearPassword })).data
    proxySaved.value = settings
    Object.assign(proxyForm, { url: settings.url, username: settings.username, password: '', clearPassword: false })
    ElMessage.success('Pixiv 代理设置已保存')
  } finally { proxySaving.value = false }
}

function refresh() { void load(); void loadProxy() }
onMounted(refresh)
</script>

<style scoped>
.pixiv-page { max-width: 1100px; margin: 0 auto; }
.settings-form { max-width: 720px; padding-top: 8px; }
.proxy-card { margin-top: 16px; }
.settings-form :deep(.el-form-item__content) { display: block; }
.hint { color: var(--app-text-muted, #8492a8); font-size: 12px; line-height: 1.6; margin-top: 6px; }
.saved-hint { margin-left: 14px; }
@media (max-width: 600px) { .settings-form :deep(.el-form-item__label) { width: 100% !important; justify-content: flex-start; } .settings-form :deep(.el-form-item__content) { margin-left: 0 !important; } }
</style>
