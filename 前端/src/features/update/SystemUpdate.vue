<template>
  <div class="updates">
    <PageHeading title="系统更新" eyebrow="GALLERY IMPORT · GITHUB" description="选择要安装的版本，核对更新说明后再更新。">
      <template #actions>
        <el-button :icon="Refresh" :loading="busy" @click="check">检查更新</el-button>
      </template>
    </PageHeading>

    <section class="summary panel">
      <div><small>{{ !status.revision && agent?.source ? '宿主机源码版本' : '当前运行版本' }}</small>
        <strong>{{ short(status.revision || agent?.source) || '未标记' }}</strong></div>
      <div><small>主分支最新提交</small><strong>{{ short(latest) || '—' }}</strong></div>
      <div><small>宿主机更新进程</small>
        <strong class="connection" :class="{ online: status.online && !lost }">
          {{ lost ? '重新连接中' : status.online ? '已连接' : '未连接' }}
        </strong>
      </div>
      <el-tag v-if="status.revision && status.revision === latest" type="success" effect="light">已是主分支最新版本</el-tag>
    </section>
    <el-alert v-if="lost" type="warning" show-icon :closable="false"
      title="暂时无法连接后台，正在自动重连。服务切换期间无需重复提交。" />
    <details v-else-if="!status.online" class="panel setup">
      <summary>可以查看版本说明。展开查看如何连接宿主机以启用安装。</summary>
      <p>在运行 Docker Compose 的部署目录中启动 <code>python3 deploy/updater.py</code> 并保持运行。
        Windows 使用 <code>python deploy/updater.py</code>。首次部署需更新后台和 Compose 配置。</p>
    </details>
    <section v-if="status.pending || (agent && agent.stage !== 'idle')" class="panel job" aria-live="polite">
      <div class="line">
        <b>{{ status.pending ? '正在更新' : agent?.stage === 'success' ? '上次更新成功' : '上次更新未完成' }}
          <code v-if="!queued && agent?.target">{{ short(agent.target) }}</code></b>
        <small v-if="agent?.updated">{{ date(agent.updated * 1000) }}</small>
      </div>
      <el-progress v-if="status.pending" :percentage="progress" :show-text="false" :stroke-width="5" />
      <p v-if="agent">{{ queued ? '任务已提交，等待宿主机处理。' : agent.message }}</p>
      <p v-if="agent?.source && status.revision && agent.source !== status.revision">
        宿主机源码 {{ short(agent.source) }} 与运行版本不同。
      </p>
      <el-button v-if="!status.pending && agent?.stage === 'success'" link type="primary" @click="reload">刷新管理页面</el-button>
    </section>

    <div class="browser panel">
      <section class="catalog">
        <div class="tabs">
          <button v-for="tab in tabs" :key="tab.label" :aria-pressed="releases === tab.release"
            :disabled="busy" @click="load(tab.release, 1)">{{ tab.label }}</button>
        </div>
        <div class="versions" v-loading="busy" aria-label="可选版本">
          <el-alert v-if="error" :title="error" type="error" :closable="false" />
          <el-empty v-else-if="!busy && !items.length" :image-size="68"
            :description="releases ? '暂无发布版本，可切换到主分支' : '本页没有更多提交'" />
          <button v-for="(item, i) in items" :key="item.id" class="entry" :aria-pressed="item === selected"
            @click="selected = item">
            <span class="line"><code>{{ item.id }}</code>
              <em v-if="item.sha && item.sha === status.revision">运行中</em>
              <em v-else-if="item.preview">预发布</em>
              <em v-else-if="!releases && page === 1 && i === 0">最新</em>
              <small>{{ date(item.date, true) }}</small></span>
            <span class="title">{{ item.title }}</span>
          </button>
        </div>
        <div class="paging">
          <el-button size="small" :disabled="busy || page === 1" @click="load(releases, page - 1)">上一页</el-button>
          <small>第 {{ page }} 页</small>
          <el-button size="small" :disabled="busy || !more" @click="load(releases, page + 1)">下一页</el-button>
        </div>
      </section>

      <section class="detail" v-if="selected">
        <div class="line">
          <span class="label">{{ releases ? '发布说明' : '提交说明' }}</span>
          <a :href="selected.url" target="_blank" rel="noopener noreferrer">在 GitHub 查看 ↗</a>
        </div>
        <h2>{{ selected.notes ? selected.title : '主分支 · ' + selected.id }}</h2>
        <small>{{ selected.id }} · {{ date(selected.date) }}</small>
        <div class="notes">{{ selected.notes || selected.title }}</div>
        <footer>
          <p>将更新画廊、Pixiv、AI 服务和管理页面。仅支持主线向前更新，请提前备份数据库并避开导入任务。</p>
          <el-button type="primary" :icon="Download" :loading="submitting" :disabled="disabled" @click="install">
            {{ current ? '当前运行版本' : '更新至 ' + selected.id }}
          </el-button>
        </footer>
      </section>
      <el-empty v-else description="选择版本查看更新说明" />
    </div>
  </div>
</template>

<script setup>
import { computed, ref, onMounted, onBeforeUnmount } from 'vue'
import { Download, Refresh } from '@element-plus/icons-vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import PageHeading from '../../shared/components/PageHeading.vue'
import api from '../../api'
import { versions, resolveVersion } from './github'

const tabs = [{ label: '主分支', release: false }, { label: 'GitHub 发布', release: true }]
const status = ref({}), lost = ref(false), busy = ref(false), submitting = ref(false)
const items = ref([]), selected = ref(null), error = ref(''), page = ref(1), more = ref(false)
const releases = ref(false), latest = ref('')
const agent = computed(() => status.value.agent)
const queued = computed(() => status.value.pending && ['idle', 'success', 'failed'].includes(agent.value?.stage))
const progress = computed(() => ({ fetch: 10, build: 28, workers: 55, services: 70, frontend: 84, verify: 94 })[agent.value?.stage] || 4)
const current = computed(() => !!selected.value?.sha && selected.value.sha === status.value.revision && agent.value?.stage !== 'failed')
const disabled = computed(() => !status.value.online || lost.value || status.value.pending || current.value || busy.value || submitting.value)
const short = (sha) => sha?.slice(0, 10)
const date = (value, compact = false) => new Date(value).toLocaleString('zh-CN',
  { dateStyle: 'medium', timeStyle: compact ? undefined : 'short' })
const reload = () => window.location.reload()
const endpoint = '/system/update'
let timer, stopped = false, pollId = 0
async function poll() {
  clearTimeout(timer)
  const id = ++pollId
  try {
    const res = await api.get(endpoint, { silent: true, timeout: 7000 })
    if (id !== pollId) return
    status.value = res.data
    lost.value = false
  } catch {
    if (id === pollId) lost.value = true
  } finally {
    if (!stopped && id === pollId) timer = setTimeout(poll, status.value.pending || lost.value ? 3000 : 12000)
  }
}
async function load(release, number) {
  if (busy.value) return
  busy.value = true
  releases.value = release
  page.value = number
  error.value = ''
  items.value = []
  selected.value = null
  more.value = false
  try {
    const result = await versions(release, number)
    items.value = result.items
    selected.value = items.value[0] || null
    more.value = result.more
    if (!release && number === 1) latest.value = selected.value?.sha || ''
  } catch (e) {
    error.value = '无法读取 GitHub 版本，请检查网络。' + e.message
  } finally { busy.value = false }
}
function check() {
  poll()
  load(releases.value, 1)
}
async function install() {
  if (disabled.value) return
  const item = selected.value
  submitting.value = true
  try {
    const sha = await resolveVersion(item)
    item.sha = sha
    if (item !== selected.value) return
    if (current.value) return ElMessage.info('已在运行该版本')
    await ElMessageBox.confirm('将切换到 ' + item.id + '（' + short(sha) + '）。服务会短暂重启，数据库可能自动迁移。请确认已备份并暂停重要任务。',
      '确认系统更新', { confirmButtonText: '开始更新', cancelButtonText: '取消', type: 'warning' })
    ++pollId
    status.value = (await api.post(endpoint, { sha }, { silent: true })).data
  } catch (e) {
    if (e instanceof Error) ElMessage.error(e.message)
  } finally {
    submitting.value = false
    poll()
  }
}
onMounted(check)
onBeforeUnmount(() => { stopped = true; clearTimeout(timer) })
</script>

<style scoped>
.updates { max-width: 1220px; margin: auto; color: var(--app-text); overflow-wrap: anywhere; }
.panel { border: 1px solid var(--app-border); border-radius: var(--app-radius); background: var(--app-surface); }
.summary, .line, .paging, .tabs, footer { display: flex; align-items: center; gap: 10px; }
.summary { padding: 20px 24px; gap: 16px 9%; flex-wrap: wrap; margin-bottom: 16px; }
.summary strong { display: block; margin-top: 7px; font-size: 16px; }
small, p, .setup { color: var(--app-text-muted); font-size: 13px; }
.connection::before { content: ''; display: inline-block; width: 8px; height: 8px; background: #a0abc0; border-radius: 50%; margin-right: 8px; }
.online::before { background: #20ad84; }
.setup, .job { padding: 16px 20px; line-height: 1.65; margin-top: 14px; }
summary, button { cursor: pointer; }
p { margin: 8px 0 0; line-height: 1.7; }
.job .el-progress { margin-top: 12px; }
.browser { margin-top: 16px; display: grid; grid-template-columns: minmax(290px, 35%) minmax(0, 1fr); overflow: hidden; }
.catalog { border-right: 1px solid var(--app-border); }
.tabs { padding: 14px 16px; }
.tabs button, .entry { background: transparent; border: 0; text-align: left; color: inherit; font: inherit; font-size: 13px; }
.tabs button { padding: 9px 13px; border-radius: 7px; font-weight: 600; }
.tabs button[aria-pressed=true], .entry[aria-pressed=true], .entry:hover { color: var(--app-accent); background: var(--el-color-primary-light-9); }
.versions { min-height: 120px; max-height: 455px; overflow: auto; }
.entry { display: block; width: 100%; padding: 15px 18px; border-top: 1px solid var(--app-border); }
.entry[aria-pressed=true] { box-shadow: inset 3px 0 var(--app-accent); }
.line { justify-content: space-between; flex-wrap: wrap; }
.entry code { font-size: 13px; font-weight: 600; }
.entry small { font-size: 11px; margin-left: auto; }
em, .label, a { color: var(--app-accent); font-size: 12px; font-style: normal; text-decoration: none; }
.title { margin-top: 8px; line-height: 1.55; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.paging, footer { justify-content: space-between; padding: 14px 18px; border-top: 1px solid var(--app-border); }
.detail { padding: 26px; display: flex; flex-direction: column; min-width: 0; }
h2 { margin: 16px 0 8px; font-size: 20px; line-height: 1.5; }
.notes { flex: 1; white-space: pre-wrap; font-size: 14px; line-height: 1.85; padding: 20px 0; }
footer { padding: 16px 0 0; flex-wrap: wrap; }
footer p { margin: 0; flex: 1 1 240px; }
@media(max-width: 850px) {
  .browser { display: block; }
  .catalog { border: 0; border-bottom: 1px solid var(--app-border); }
  .versions { max-height: 225px; }
  .summary, .detail { padding: 16px; }
  .browser > .el-empty { display: none; }
}
</style>
