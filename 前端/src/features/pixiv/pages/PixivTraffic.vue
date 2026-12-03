<template>
  <div class="pixiv-page">
    <PageHeading title="Pixiv 流量控制" eyebrow="TRAFFIC CONTROL" description="调整 Pixiv worker 的请求速率和同时进行的请求数。">
      <template #actions><el-button :loading="loading" @click="load">刷新</el-button></template>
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

onMounted(() => { void load() })
</script>

<style scoped>
.pixiv-page { max-width: 1100px; margin: 0 auto; }
.settings-form { max-width: 720px; padding-top: 8px; }
.settings-form :deep(.el-form-item__content) { display: block; }
.hint { color: var(--app-text-muted, #8492a8); font-size: 12px; line-height: 1.6; margin-top: 6px; }
.saved-hint { margin-left: 14px; }
@media (max-width: 600px) { .settings-form :deep(.el-form-item__label) { width: 100% !important; justify-content: flex-start; } .settings-form :deep(.el-form-item__content) { margin-left: 0 !important; } }
</style>
