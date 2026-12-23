<template>
  <el-card id="comic-prompts" shadow="hover" class="prompt-card" v-loading="loading">
    <template #header>
      <div class="prompt-header">
        <div>
          <h3>漫画正文提示词</h3>
          <p>画面描述、分镜分析、分段概要和最终简介各自的任务说明。版本保存后不会改动；每次任务会固定提交时所选的版本。</p>
        </div>
        <el-tag v-if="activeVersion" type="success" effect="plain">当前 v{{ activeVersion }}</el-tag>
      </div>
    </template>

    <el-alert
      class="prompt-alert"
      type="info"
      :closable="false"
      show-icon
      title="这里只编辑任务描述。系统仍会追加 JSON 结构、证据页和不得编造等固定约束；防提示词注入的系统提示词不在此处修改。切换版本不会影响已排队、进行中或已完成的任务。"
    />

    <div class="version-row">
      <span class="row-label">版本</span>
      <el-select
        :model-value="selectedVersion"
        placeholder="选择版本"
        filterable
        style="width: 300px"
        :disabled="!versions.length"
        @change="chooseVersion"
      >
        <el-option
          v-for="item in versions"
          :key="item.version"
          :value="item.version"
          :label="`v${item.version}${item.active ? '（当前）' : ''}${item.note ? ' · ' + item.note : ''}`"
        />
      </el-select>
      <el-button :disabled="!selected || selected.active" :loading="activating" @click="activate">设为当前版本</el-button>
      <el-button :disabled="!defaults" @click="fillDefaults">恢复默认文本</el-button>
    </div>

    <p v-if="selected" class="version-meta">
      创建时间 {{ formatDate(selected.createdAt) }}<template v-if="selected.note"> · {{ selected.note }}</template>
      <span v-if="!selected.active"> · 旧版本只读，修改后保存为新版本</span>
    </p>

    <el-form label-width="130px" class="prompt-form" @submit.prevent>
      <el-form-item label="画面描述">
        <div class="field-stack">
          <el-input v-model="form.vision" type="textarea" :rows="4" maxlength="8000" show-word-limit />
          <span class="field-help">关键画面交给视觉模型时的任务说明，用于生成画面事件和可见细节。</span>
        </div>
      </el-form-item>
      <el-form-item label="分镜分析">
        <div class="field-stack">
          <el-input v-model="form.layout" type="textarea" :rows="3" maxlength="8000" show-word-limit />
          <span class="field-help">深度分析中让分镜/区域模型按阅读方向梳理 panel、气泡和旁白。</span>
        </div>
      </el-form-item>
      <el-form-item label="分段概要">
        <div class="field-stack">
          <el-input v-model="form.segment" type="textarea" :rows="3" maxlength="8000" show-word-limit />
          <span class="field-help">多页正文先分段概括时使用的任务说明，需要保留人物和因果。</span>
        </div>
      </el-form-item>
      <el-form-item label="最终简介">
        <div class="field-stack">
          <el-input v-model="form.finalPrompt" type="textarea" :rows="3" maxlength="8000" show-word-limit />
          <span class="field-help">汇总全篇证据，生成无剧透简介和完整剧情。</span>
        </div>
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="form.note" maxlength="200" show-word-limit placeholder="选填，例如：更重视人物关系" style="max-width: 560px" />
      </el-form-item>
      <el-form-item label="版本操作">
        <div class="save-row">
          <el-button type="primary" :disabled="!selected || saving" :loading="saving" @click="save">保存为新版本</el-button>
          <el-checkbox v-model="form.activate">保存后设为当前版本</el-checkbox>
          <span class="field-help">将保存为 v{{ nextVersion }}，不会修改已保存的 v{{ selected ? selected.version : '—' }}。</span>
        </div>
      </el-form-item>
    </el-form>
  </el-card>
</template>

<script setup>
import { computed, onMounted, reactive, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import {
  activatePromptVersion,
  createPromptVersion,
  listPromptVersions,
} from '../../content/api'

const loading = ref(false)
const saving = ref(false)
const activating = ref(false)
const versions = ref([])
const activeVersion = ref(null)
const selectedVersion = ref(null)
const defaults = ref(null)
const form = reactive({ vision: '', layout: '', segment: '', finalPrompt: '', note: '', activate: true })
let snapshot = ''

const selected = computed(() => versions.value.find(item => item.version === selectedVersion.value) || null)
const nextVersion = computed(() => versions.value.reduce((max, item) => Math.max(max, item.version), 0) + 1)

function fields() {
  return [form.vision, form.layout, form.segment, form.finalPrompt, form.note]
}

function capture() {
  snapshot = JSON.stringify(fields())
}

function isDirty() {
  return JSON.stringify(fields()) !== snapshot
}

function apply(item) {
  selectedVersion.value = item ? item.version : null
  form.vision = item?.vision || ''
  form.layout = item?.layout || ''
  form.segment = item?.segment || ''
  form.finalPrompt = item?.finalPrompt || ''
  form.note = item?.note || ''
  form.activate = true
  capture()
}

function formatDate(value) {
  return value ? String(value).replace('T', ' ').slice(0, 19) : '未知'
}

async function load(preferredVersion) {
  loading.value = true
  try {
    const response = await listPromptVersions()
    const data = response.data || {}
    versions.value = Array.isArray(data.versions) ? data.versions : []
    activeVersion.value = data.active ?? versions.value.find(item => item.active)?.version ?? null
    defaults.value = data.defaults || null
    const keep = preferredVersion ?? selectedVersion.value
    const target = versions.value.find(item => item.version === keep)
      || versions.value.find(item => item.version === activeVersion.value)
      || versions.value[0]
    apply(target)
  } finally {
    loading.value = false
  }
}

async function confirmDiscard(action) {
  if (!isDirty()) return true
  try {
    await ElMessageBox.confirm(
      '当前编辑内容尚未保存，继续会丢失这些修改。',
      action,
      { type: 'warning', confirmButtonText: '继续', cancelButtonText: '取消' },
    )
    return true
  } catch {
    return false
  }
}

async function chooseVersion(value) {
  const target = versions.value.find(item => item.version === value)
  if (!target || target.version === selectedVersion.value) return
  if (!(await confirmDiscard('切换提示词版本'))) return
  apply(target)
}

async function activate() {
  if (!selected.value || selected.value.active) return
  const target = selected.value.version
  activating.value = true
  try {
    const response = await activatePromptVersion(target)
    const actual = response.data || {}
    activeVersion.value = actual.active ?? actual.version ?? target
    versions.value = versions.value.map(item => ({ ...item, active: item.version === activeVersion.value }))
    ElMessage.success(`当前提示词已切换为 v${activeVersion.value}`)
  } finally {
    activating.value = false
  }
}

async function fillDefaults() {
  if (!defaults.value) return
  if (!(await confirmDiscard('恢复默认文本'))) return
  form.vision = defaults.value.vision || ''
  form.layout = defaults.value.layout || ''
  form.segment = defaults.value.segment || ''
  form.finalPrompt = defaults.value.finalPrompt || ''
  form.note = ''
  ElMessage.info('已填入内置默认文本；保存后会创建新版本。')
}

async function save() {
  if (fields().slice(0, 4).some(value => !String(value || '').trim())) {
    ElMessage.warning('画面描述、分镜分析、分段概要和最终简介都不能为空')
    return
  }
  saving.value = true
  try {
    const response = await createPromptVersion({ ...form })
    const created = response.data || {}
    ElMessage.success(`已保存 v${created.version ?? nextVersion.value}${created.active ? '，并设为当前版本' : ''}`)
    await load(created.version)
  } finally {
    saving.value = false
  }
}

onMounted(() => load())
</script>

<style scoped>
.prompt-card { margin-top: 16px; }
.prompt-header { display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; }
.prompt-header h3 { margin: 0; }
.prompt-header p { margin: 7px 0 0; color: var(--app-text-secondary, #64748b); font-size: calc(14px * var(--app-font-scale, 1)); line-height: 1.5; }
.prompt-alert { margin-bottom: 14px; }
.version-row { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; margin: 12px 0 4px; }
.row-label { font-weight: 600; }
.version-meta { margin: 4px 0 12px; color: var(--app-text-muted, #8492a8); font-size: calc(13px * var(--app-font-scale, 1)); }
.prompt-form { max-width: 980px; padding-top: 8px; }
.field-stack { width: 100%; display: grid; gap: 6px; }
.field-help { color: var(--app-text-muted, #8492a8); font-size: calc(13px * var(--app-font-scale, 1)); line-height: 1.5; }
.save-row { display: flex; align-items: center; flex-wrap: wrap; gap: 10px; }
@media (max-width: 700px) {
  .prompt-header { flex-direction: column; }
  .version-row .el-select { width: 100% !important; }
}
</style>
