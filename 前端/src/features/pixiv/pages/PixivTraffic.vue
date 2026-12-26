<template>
  <div class="pixiv-page">
    <PageHeading title="流量与代理" eyebrow="NETWORK SETTINGS" description="共用一个 HTTP 代理，分别控制 EH 画廊和 Pixiv 的请求速率。">
      <template #actions><el-button :loading="loading || proxyLoading || ehLoading" @click="refresh">刷新</el-button></template>
    </PageHeading>
    <el-card shadow="never" v-loading="loading">
      <template #header><strong>Pixiv 请求速率</strong></template>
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
      <template #header><strong>EH 与 Pixiv 共用 HTTP 代理</strong></template>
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
          <span class="hint saved-hint">保存后两边的新请求会使用更新的代理，worker 和 EH 服务最多约 2 秒读取新设置。</span>
        </el-form-item>
      </el-form>
    </el-card>
    <el-card class="proxy-card" shadow="never" v-loading="ehLoading">
      <template #header><strong>EH 画廊请求速率</strong></template>
      <el-form class="settings-form" label-width="170px" @submit.prevent="saveEh">
        <el-form-item label="启用限速"><el-switch v-model="ehForm.enabled" /></el-form-item>
        <el-form-item label="周期内最多请求数">
          <el-input-number v-model="ehForm.limitForPeriod" :min="1" :max="6000" :step="1" />
          <div class="hint">EH 主服务和抓取 Worker 各自按此额度限流，各进程内的网页、API 和下载请求共享额度。</div>
        </el-form-item>
        <el-form-item label="刷新周期（秒）"><el-input-number v-model="ehForm.refreshPeriodSeconds" :min="1" :max="3600" :step="1" /></el-form-item>
        <el-form-item label="排队等待（秒）"><el-input-number v-model="ehForm.timeoutSeconds" :min="1" :max="3600" :step="1" /></el-form-item>
        <el-form-item label="代理冷却（秒）">
          <el-input-number v-model="ehForm.proxyCooldownSeconds" :min="0" :max="3600" :step="1" />
          <div class="hint">收到 403 或 502 后暂停使用该代理的时间。</div>
        </el-form-item>
        <el-form-item>
          <el-button type="primary" :loading="ehSaving" :disabled="ehLoading || !ehChanged" @click="saveEh">保存 EH 设置</el-button>
          <span class="hint saved-hint">保存后立即用于新请求。</span>
        </el-form-item>
      </el-form>
    </el-card>
  </div>
</template>

<script setup>
import '../pixiv.css'
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage } from 'element-plus'
import PageHeading from '../../../shared/components/PageHeading.vue'
import api from '../../../api'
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
const proxyChanged = computed(() => !proxySaved.value || proxySaved.value.source === 'ENVIRONMENT' || proxyForm.url !== proxySaved.value.url ||
  proxyForm.username !== proxySaved.value.username || !!proxyForm.password || proxyForm.clearPassword)
const ehForm = reactive({ enabled: true, limitForPeriod: 60, refreshPeriodSeconds: 60, timeoutSeconds: 120, proxyCooldownSeconds: 300 })
const ehSaved = ref(null)
const ehLoading = ref(false)
const ehSaving = ref(false)
const ehChanged = computed(() => !ehSaved.value || Object.keys(ehForm).some(key => ehForm[key] !== ehSaved.value[key]))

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
    ElMessage.success('共用代理设置已保存')
  } finally { proxySaving.value = false }
}

async function loadEh() {
  ehLoading.value = true
  try {
    const settings = (await api.get('/eh/traffic-settings')).data
    Object.assign(ehForm, settings)
    ehSaved.value = { ...settings }
  } finally { ehLoading.value = false }
}

async function saveEh() {
  if (ehSaving.value || ehLoading.value) return
  const bounds = { limitForPeriod: [1, 6000], refreshPeriodSeconds: [1, 3600], timeoutSeconds: [1, 3600], proxyCooldownSeconds: [0, 3600] }
  if (Object.entries(bounds).some(([key, [min, max]]) => !Number.isInteger(ehForm[key]) || ehForm[key] < min || ehForm[key] > max)) {
    return ElMessage.warning('请输入有效的 EH 流量参数')
  }
  ehSaving.value = true
  try {
    const settings = (await api.put('/eh/traffic-settings', { ...ehForm })).data
    Object.assign(ehForm, settings)
    ehSaved.value = { ...settings }
    ElMessage.success('EH 流量设置已保存')
  } finally { ehSaving.value = false }
}

function refresh() { void Promise.allSettled([load(), loadProxy(), loadEh()]) }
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
