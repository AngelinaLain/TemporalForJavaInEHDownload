<template>
  <div class="visual-page">
    <PageHeading title="视觉指纹管理" eyebrow="VISUAL MATCHING" description="生成画廊采样指纹，维护历史索引，并对候选作品进行视觉复核。">
      <template #actions><el-button @click="$router.push('/dedupe-reviews#dedupe-settings')">调整去重参数</el-button><el-button :loading="loading" @click="loadStatus">刷新状态</el-button></template>
    </PageHeading>
    <el-card shadow="never">
      <el-row :gutter="16">
        <el-col :xs="12" :sm="6">
          <el-statistic title="当前视觉算法" prefix="V" :value="status.algorithmVersion || 0" />
        </el-col>
        <el-col :xs="12" :sm="6">
          <el-statistic title="已有感知哈希" :value="status.hashedGalleries || 0" />
        </el-col>
        <el-col :xs="12" :sm="6">
          <el-statistic title="V3 索引完整" :value="status.fingerprintedGalleries || 0" />
        </el-col>
        <el-col :xs="12" :sm="6">
          <el-statistic title="已降级，待补全" :value="status.partialGalleries || 0" />
        </el-col>
      </el-row>

      <el-divider />
      <div class="actions">
        <el-button type="primary" :disabled="jobRunning" @click="startRefresh(false)">补全缺失/旧版本</el-button>
        <el-button type="warning" plain :disabled="jobRunning" @click="confirmForceRefresh">强制全部重算</el-button>
      </div>
      <el-alert
        title="V3 结合感知哈希和 DINOv2 判重，CLIP 标签仅供参考。补全会读取归档并向已启用的内网 GPU 发送缩略图。强制刷新会重读全部归档，复用仍有效的向量。"
        type="info"
        :closable="false"
        show-icon
        class="notice"
      />
    </el-card>

    <el-card shadow="hover" class="job-card">
      <template #header>
        <div class="header-row">
          <div>
            <strong>算法对照与 AI 视觉复核</strong>
            <p class="review-hint">对照只读取已保存的证据。输入两个已归档的 GID，可先为这两本建立索引，再查看 V2 与 V3 的差异。</p>
          </div>
          <el-button @click="$router.push('/ai-settings')">AI 设置</el-button>
        </div>
      </template>
      <div class="review-form">
        <el-input-number v-model="reviewForm.leftGid" :min="1" :controls="false" placeholder="左侧 GID" />
        <el-input-number v-model="reviewForm.rightGid" :min="1" :controls="false" placeholder="右侧 GID" />
        <el-button type="primary" :loading="comparing" @click="compareStored">对照 V2 / V3</el-button>
        <el-button :disabled="jobRunning" :loading="indexing" @click="indexPair">补全这两本</el-button>
        <el-button :loading="reviewLoading" :disabled="reviewRunning" @click="startAiReview">启动 AI 复核</el-button>
      </div>
      <section v-if="comparison" class="model-evidence">
        <el-divider />
        <div v-for="row in comparisonRows" :key="row.algorithmVersion" class="model-row">
          <el-tag :type="row.algorithmVersion === 3 ? 'success' : 'info'">V{{ row.algorithmVersion }}</el-tag>
          <strong>{{ row.similarity }}% 相似</strong>
          <span>匹配 {{ row.matchedPages }} 页 · 覆盖 {{ row.sampleCoverage }}%</span>
          <span>{{ row.reason }}</span>
        </div>
        <el-alert v-if="comparison.current.algorithmVersion !== 3" type="info" :closable="false"
                  title="两侧缺少兼容的 DINOv2 向量，暂时只显示 V2。请补全这两本后重新对照。" />
        <div v-for="item in comparison.galleries" :key="item.gid" class="model-row">
          <strong>GID {{ item.gid }}</strong>
          <span :title="item.dinoVersion">{{ item.backend === 'REMOTE_GPU' ? '远端 GPU' : item.backend ? '本地 CPU' : '尚无 V3 索引' }}</span>
          <span v-if="item.warning">{{ item.warning }}</span>
          <span v-if="item.labels" :title="item.clipVersion">CLIP 推测</span>
          <el-tag v-for="(pages, label) in item.labels" :key="label" type="info" effect="plain">
            {{ label }} · {{ pages.join('、') }} 页
          </el-tag>
        </div>
      </section>
      <template v-if="reviewState.job">
        <el-divider />
        <div class="review-status">
          <span>最近的 AI 复核 · {{ reviewState.job.leftGid }} / {{ reviewState.job.rightGid }} · {{ reviewState.job.id }}</span>
          <el-tag :type="reviewTag.type">{{ reviewTag.label }}</el-tag>
        </div>
        <el-alert v-if="reviewState.job.lastError" :title="reviewState.job.lastError" type="warning" :closable="false" show-icon class="notice" />
        <dl v-if="reviewState.result" class="job-facts review-result">
          <div><dt>判断</dt><dd>{{ decisionLabel(reviewState.result.decision) }}</dd></div>
          <div><dt>置信度</dt><dd>{{ percent(reviewState.result.confidence) }}</dd></div>
          <div><dt>DINOv2 相似度</dt><dd>{{ percent(reviewState.result.embeddingSimilarity) }}</dd></div>
          <div><dt>感知哈希</dt><dd>{{ percent(reviewState.result.perceptualHashSimilarity) }}</dd></div>
          <div><dt>匹配页面</dt><dd>{{ reviewState.result.matchedPages }}/{{ reviewState.result.comparedPages }}</dd></div>
          <div><dt>LLM 传图</dt><dd>{{ reviewState.result.imagesTransmitted ? '是' : '否' }}</dd></div>
        </dl>
        <section v-if="evidence" class="model-evidence">
          <div class="model-row">
            <el-tag :type="evidence.backend === 'REMOTE_GPU' ? 'success' : 'info'">
              {{ evidence.backend === 'REMOTE_GPU' ? '远端 GPU' : '本地 CPU' }}{{ evidence.dinoCached ? ' · 向量缓存' : '' }}
            </el-tag>
            <span>{{ evidence.gpuName }} {{ evidence.modelVersion }}</span>
            <span>{{ evidence.remoteImagesAttempted ? '已请求 GPU 处理缩略图' : '本次未向 GPU 发送图片' }}</span>
          </div>
          <template v-if="evidence.clipVersion">
            <strong>CLIP 页面类型推测</strong>
            <span class="review-hint"> {{ evidence.clipVersion }} · 页码从 1 开始，标签不参与判重</span>
            <div v-for="side in semanticSides" :key="side.gid" class="model-row">
              <b>GID {{ side.gid }}</b>
              <el-tag v-for="(pages, label) in side.labels" :key="label" type="info" effect="plain">
                {{ label }} · {{ pages.join('、') }} 页
              </el-tag>
              <span v-if="!side.labels">未能识别</span>
            </div>
          </template>
        </section>
        <el-alert v-if="reviewState.result?.reason" :title="reviewState.result.reason" type="info" :closable="false" show-icon />
      </template>
    </el-card>

    <el-card v-if="job" shadow="hover" class="job-card">
      <template #header>
        <div class="header-row">
          <strong>最近刷新任务</strong>
          <el-tag :type="jobTag.type">{{ jobTag.label }}</el-tag>
        </div>
      </template>
      <el-progress :percentage="progress" :status="progressStatus" />
      <dl class="job-facts">
        <div><dt>总数</dt><dd>{{ job.total || 0 }}</dd></div>
        <div><dt>已处理</dt><dd>{{ job.processed || 0 }}</dd></div>
        <div><dt>成功</dt><dd>{{ job.succeeded || 0 }}</dd></div>
        <div><dt>失败</dt><dd>{{ job.failed || 0 }}</dd></div>
        <div><dt>当前 GID</dt><dd>{{ job.currentGid || '-' }}</dd></div>
        <div><dt>算法版本</dt><dd>{{ job.algorithmVersion || '-' }}</dd></div>
      </dl>
      <el-alert v-if="job.lastError" :title="job.lastError" type="warning" :closable="false" show-icon />
    </el-card>

    <el-card v-if="failedGalleries.length" shadow="hover" class="failure-card">
      <template #header>
        <div class="header-row">
          <div>
            <strong>失败画廊</strong>
            <span class="failure-hint">每条失败均已保存，可选择后单独重试。</span>
          </div>
          <el-button
            type="primary"
            :disabled="jobRunning || !selectedFailures.length"
            :loading="loading"
            @click="retrySelected"
          >重试所选（{{ selectedFailures.length }}）</el-button>
        </div>
      </template>
      <el-table :data="failedGalleries" row-key="gid" @selection-change="selectedFailures = $event">
        <el-table-column type="selection" width="48" />
        <el-table-column prop="gid" label="GID" width="150" />
        <el-table-column prop="error" label="错误" min-width="420" show-overflow-tooltip />
      </el-table>
    </el-card>
  </div>
</template>

<script setup>
// 管理视觉指纹补全与失败重试，并查看两部画廊的 AI 视觉复核结果。
import PageHeading from '../../../shared/components/PageHeading.vue'
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../../../api'

const loading = ref(false)
const reviewLoading = ref(false)
const status = reactive({ algorithmVersion: 0, fingerprintedGalleries: 0, latestJob: null, failedGalleries: [] })
const reviewForm = reactive({ leftGid: null, rightGid: null })
const comparing = ref(false)
const indexing = ref(false)
const comparison = ref(null)
const comparisonRows = computed(() => comparison.value?.current.algorithmVersion === 3
  ? [comparison.value.baseline, comparison.value.current] : [comparison.value.baseline])
watch(reviewForm, () => { comparison.value = null })
const pairValid = () => [reviewForm.leftGid, reviewForm.rightGid].every(gid => Number.isSafeInteger(gid) && gid > 0)
  && reviewForm.leftGid !== reviewForm.rightGid
const compareStored = async () => {
  if (!pairValid()) return ElMessage.warning('请输入两个不同的有效 GID')
  const params = { ...reviewForm }
  comparing.value = true
  try {
    const res = await api.get('/visual-dedup/compare', { params })
    if (params.leftGid === reviewForm.leftGid && params.rightGid === reviewForm.rightGid) comparison.value = res.data
  } finally { comparing.value = false }
}
const indexPair = async () => {
  if (!pairValid()) return ElMessage.warning('请输入两个不同的有效 GID')
  indexing.value = true
  try {
    await api.post('/visual-dedup/refresh/retry', { gids: [reviewForm.leftGid, reviewForm.rightGid] })
    comparison.value = null
    ElMessage.success('已提交两本归档的索引任务，完成后可重新对照')
    await loadStatus()
  } finally { indexing.value = false }
}
const reviewState = reactive({ job: null, result: null })
const evidence = computed(() => reviewState.result?.visualEvidence)
const semanticSides = computed(() => [
  { gid: reviewState.job?.leftGid, labels: evidence.value?.leftLabels },
  { gid: reviewState.job?.rightGid, labels: evidence.value?.rightLabels }
])
const selectedFailures = ref([])
const job = computed(() => status.latestJob)
const failedGalleries = computed(() => status.failedGalleries || [])
const jobRunning = computed(() => ['QUEUED', 'RUNNING'].includes(job.value?.status))
const reviewRunning = computed(() => ['QUEUED', 'RUNNING'].includes(reviewState.job?.status))
const progress = computed(() => {
  if (!job.value?.total) return jobRunning.value ? 0 : 100
  return Math.min(100, Math.round((job.value.processed || 0) * 100 / job.value.total))
})
const progressStatus = computed(() => {
  if (job.value?.status === 'FAILED') return 'exception'
  if (job.value?.status === 'COMPLETED') return 'success'
  if (job.value?.status === 'COMPLETED_WITH_ERRORS') return 'warning'
  return undefined
})
const jobTag = computed(() => ({
  QUEUED: { label: '等待执行', type: 'info' },
  RUNNING: { label: '执行中', type: 'warning' },
  COMPLETED: { label: '已完成', type: 'success' },
  COMPLETED_WITH_ERRORS: { label: '完成但有失败', type: 'warning' },
  FAILED: { label: '失败', type: 'danger' }
}[job.value?.status] || { label: job.value?.status || '-', type: 'info' }))
const reviewTag = computed(() => ({
  QUEUED: { label: '等待执行', type: 'info' }, RUNNING: { label: '分析中', type: 'warning' },
  COMPLETED: { label: '已完成', type: 'success' }, COMPLETED_WITH_WARNINGS: { label: '完成（有提示）', type: 'warning' },
  FAILED: { label: '失败', type: 'danger' }
}[reviewState.job?.status] || { label: reviewState.job?.status || '-', type: 'info' }))

let timer
// 读取指纹版本、后台任务和失败记录，供进度区及重试选择使用。
const loadStatus = async () => {
  loading.value = true
  try {
    const res = await api.get('/visual-dedup/status')
    Object.assign(status, res.data || {})
  } finally {
    loading.value = false
  }
}

// 启动缺失指纹补全或全量重算，然后重新读取后台状态。
const startRefresh = async force => {
  loading.value = true
  try {
    await api.post('/visual-dedup/refresh', { force })
    ElMessage.success(force ? '全量视觉指纹重算已启动' : '视觉指纹补全已启动')
    await loadStatus()
  } finally {
    loading.value = false
  }
}

// 全量重算会覆盖现有指纹，先说明影响并取得用户确认。
const confirmForceRefresh = async () => {
  try {
    await ElMessageBox.confirm('将重新读取所有已有画廊归档并覆盖当前版本指纹，是否继续？', '确认全量重算', {
      type: 'warning', confirmButtonText: '开始重算', cancelButtonText: '取消'
    })
  } catch {
    return
  }
  await startRefresh(true)
}

// 只提交用户选中的失败 GID，避免重复处理全部画廊。
const retrySelected = async () => {
  const gids = selectedFailures.value.map(failure => failure.gid)
  if (!gids.length) return
  loading.value = true
  try {
    await api.post('/visual-dedup/refresh/retry', { gids })
    selectedFailures.value = []
    ElMessage.success(`已开始重试 ${gids.length} 个失败画廊`)
    await loadStatus()
  } finally {
    loading.value = false
  }
}

// 校验两侧 GID 后启动复核，并保存任务 ID 以便刷新页面后继续查看。
const startAiReview = async () => {
  if (!pairValid()) return ElMessage.warning('请输入两个不同的有效 GID')
  reviewLoading.value = true
  try {
    const response = await api.post('/visual-dedup/ai-review', reviewForm)
    localStorage.setItem('visualAiReviewJobId', response.data.jobId)
    ElMessage.success('AI 视觉复核已提交到 Temporal')
    await loadAiReview(response.data.jobId)
  } finally { reviewLoading.value = false }
}
// 按任务 ID 读取 AI 复核进度和证据。
const loadAiReview = async id => {
  if (!id) return
  const response = await api.get(`/visual-dedup/ai-review/${id}`)
  Object.assign(reviewState, response.data || {})
}
const percent = value => value == null ? '-' : `${Math.round(Number(value) * 100)}%`
const decisionLabel = value => ({ SAME_CONTENT: '同一内容', POSSIBLE_VARIANT: '可能为版本差异', DIFFERENT_CONTENT: '不同内容', INSUFFICIENT_EVIDENCE: '证据不足' }[value] || value)

onMounted(async () => {
  await loadStatus()
  const savedReviewId = localStorage.getItem('visualAiReviewJobId')
  if (savedReviewId) await loadAiReview(savedReviewId).catch(() => localStorage.removeItem('visualAiReviewJobId'))
  timer = window.setInterval(() => {
    if (jobRunning.value) void loadStatus()
    if (reviewRunning.value && reviewState.job?.id) void loadAiReview(reviewState.job.id)
  }, 5000)
})
onBeforeUnmount(() => window.clearInterval(timer))
</script>

<style scoped>
.visual-page { max-width: 1920px; margin: 0 auto; }
.header-row { display: flex; align-items: center; justify-content: space-between; gap: 20px; }
.header-row h3 { margin: 0 0 8px; }
.header-row p { margin: 0; color: var(--app-text-secondary, #64748b); font-size: calc(14px * var(--app-font-scale, 1)); }
.actions { display: flex; gap: 10px; }
.actions .el-button + .el-button { margin-left: 0; }
.notice, .job-card, .failure-card { margin-top: 16px; }
.failure-hint { margin-left: 12px; color: var(--app-text-muted, #8492a8); font-size: calc(13px * var(--app-font-scale, 1)); }
.review-hint { margin: 6px 0 0; color: var(--app-text-muted, #8492a8); font-size: calc(13px * var(--app-font-scale, 1)); }
.review-form { display: flex; gap: 12px; align-items: center; flex-wrap: wrap; }
.review-status { display: flex; justify-content: space-between; align-items: center; color: var(--app-text-secondary, #64748b); }
.review-result { margin-bottom: 12px; }
.model-evidence { margin-bottom: 16px; overflow-wrap: anywhere; }
.model-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px 14px; margin: 10px 0; font-size: 13px; }
.model-row .el-tag { white-space: normal; height: auto; padding-block: 5px; max-width: 100%; }
.job-facts { display: grid; grid-template-columns: repeat(6, 1fr); gap: 10px; margin: 18px 0; }
.job-facts div { padding: 10px; border-radius: 6px; background: var(--app-surface-muted, #f6f8fc); text-align: center; }
.job-facts dt { color: var(--app-text-muted, #8492a8); font-size: calc(12px * var(--app-font-scale, 1)); }
.job-facts dd { margin: 5px 0 0; color: var(--app-text, #25354b); font-weight: 600; }
@media (max-width: 900px) {
  .header-row { align-items: flex-start; flex-direction: column; }
  .job-facts { grid-template-columns: repeat(2, 1fr); }
}
</style>
