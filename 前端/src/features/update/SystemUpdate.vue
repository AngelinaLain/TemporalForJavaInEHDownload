<template>
  <div class="updates">
    <PageHeading title="系统更新" eyebrow="GALLERY IMPORT · GITHUB" description="仅检查 GitHub 正式发布的版本。选择版本即可查看更新说明。">
      <template #actions>
        <el-button :icon="Refresh" :loading="busy" @click="check">检查更新</el-button>
      </template>
    </PageHeading>

    <section class="summary panel">
      <div><small>{{ !status.revision && agent?.source ? '宿主机源码版本' : '当前运行版本' }}</small>
        <strong :title="revision">{{ installed || (busy ? '查询中…' : '未匹配正式版') }}</strong></div>
      <div><small>最新正式版</small><strong>{{ latest || '—' }}</strong></div>
      <div><small>宿主机更新进程</small>
        <strong class="connection" :class="{ online: status.online && !lost }">
          {{ lost ? '重新连接中' : status.online ? '已连接' : '未连接' }}
        </strong>
      </div>
      <el-tag v-if="!error && !lost && installed && installed === latest" type="success" effect="light">已是最新正式版</el-tag>
      <el-tag v-else-if="!error && !lost && newer(latest, installed)" type="primary" effect="light">有新版本可用</el-tag>
    </section>
    <el-alert v-if="lost" type="warning" show-icon :closable="false"
      title="暂时无法连接后台，正在自动重连。服务切换期间无需重复提交。" />
    <details v-else-if="!status.online" class="panel setup">
      <summary>可以查看版本说明。展开查看如何连接宿主机以启用安装。</summary>
      <p>在运行 Docker Compose 的部署目录中启动 <code>python3 deploy/updater.py</code> 并保持运行。
        Windows 使用 <code>python deploy/updater.py</code>。首次部署需更新后台和 Compose 配置。</p>
    </details>
    <details v-if="commitHistory" class="panel setup">
      <summary>历史记录 · 非正式版提交 {{ short(agent.target) }}（{{ agent.stage === 'failed' ? '未完成' : '已完成' }}）</summary>
      <p>{{ date(agent.updated * 1000) }} · {{ agent.message }}</p>
      <p v-if="agent.source !== status.revision">宿主机源码与运行中的正式版不同。此记录不参与版本检查。</p>
    </details>
    <section v-else-if="status.pending || (agent && agent.stage !== 'idle')" class="panel job" aria-live="polite">
      <div class="line">
        <b>{{ status.pending ? '正在更新' : agent?.stage === 'success' ? '上次更新成功' : '上次更新未完成' }}
          <code v-if="!queued && agent?.target">{{ currentRelease(catalog, agent.target) || short(agent.target) }}</code></b>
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
        <div class="line catalog-heading">
          <b>GitHub 正式版</b>
          <a :href="home + '/commits/main/'" target="_blank" rel="noopener noreferrer">提交记录 ↗</a>
        </div>
        <div :key="page" class="versions" v-loading="busy" aria-label="可选版本">
          <el-alert v-if="error" :title="error" type="error" :closable="false" />
          <el-empty v-else-if="!busy && !items.length" :image-size="68" description="暂无正式发布版本" />
          <button v-for="item in items" :key="item.id" class="entry" :aria-pressed="item === selected"
            @click="selected = item">
            <span class="line"><code>{{ item.id }}</code>
              <em v-if="item.id === installed">当前版本</em>
              <em v-if="item.id === latest">最新</em>
              <small>{{ date(item.date, true) }}</small></span>
            <span class="title">{{ item.title }}</span>
          </button>
        </div>
        <div v-if="catalog.length > pageSize" class="paging">
          <el-button size="small" :disabled="busy || page === 1" @click="turn(page - 1)">上一页</el-button>
          <small>第 {{ page }} 页</small>
          <el-button size="small" :disabled="busy || page * pageSize >= catalog.length" @click="turn(page + 1)">下一页</el-button>
        </div>
      </section>

      <section class="detail" v-if="selected">
        <div class="line">
          <span class="label">发布说明</span>
          <a :href="selected.url" target="_blank" rel="noopener noreferrer">在 GitHub 查看 ↗</a>
        </div>
        <h2>{{ selected.title }}</h2>
        <small>{{ selected.id }} · {{ date(selected.date) }}</small>
        <div class="notes">{{ selected.notes }}</div>
        <footer>
          <p v-if="current">当前已安装此正式版。</p>
          <p v-else-if="older">此版本早于当前版本，仅供查看说明。</p>
          <p v-else>将更新画廊、Pixiv、AI 服务和管理页面。请提前备份数据库并避开导入任务。</p>
          <el-button type="primary" :icon="Download" :loading="submitting" :disabled="disabled" @click="install">
            {{ current ? '当前运行版本' : older ? '不支持降级' : '更新至 ' + selected.id }}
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
import { currentRelease, home, newer, releaseCatalog, resolveVersion } from './github'

const pageSize = 20
const status = ref({}), lost = ref(false), busy = ref(false), submitting = ref(false)
const catalog = ref([]), selected = ref(null), error = ref(''), page = ref(1), latest = ref('')
const items = computed(() => catalog.value.slice((page.value - 1) * pageSize, page.value * pageSize))
const agent = computed(() => status.value.agent)
const revision = computed(() => status.value.revision || agent.value?.source)
const installed = computed(() => currentRelease(catalog.value, revision.value))
const commitHistory = computed(() => !status.value.pending && !busy.value && !error.value && agent.value?.target
  && ['failed', 'success'].includes(agent.value.stage) && !currentRelease(catalog.value, agent.value.target))
const queued = computed(() => status.value.pending && ['idle', 'success', 'failed'].includes(agent.value?.stage))
const progress = computed(() => ({ fetch: 10, build: 28, workers: 55, services: 70, frontend: 84, verify: 94 })[agent.value?.stage] || 4)
const current = computed(() => !!selected.value && (selected.value.id === installed.value || selected.value.sha === revision.value)
  && !(agent.value?.stage === 'failed' && agent.value?.target === selected.value.sha))
const older = computed(() => newer(installed.value, selected.value?.id))
const disabled = computed(() => !!error.value || !status.value.online || lost.value || status.value.pending || current.value || older.value || busy.value || submitting.value)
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
function turn(number) {
  page.value = number
  selected.value = items.value[0] || null
}
async function check() {
  if (busy.value) return
  poll()
  busy.value = true
  error.value = ''
  try {
    const result = await releaseCatalog()
    catalog.value = result.items
    latest.value = result.latest
    turn(1)
  } catch (e) {
    error.value = '无法读取 GitHub 版本，请检查网络。' + e.message
  } finally { busy.value = false }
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
.summary, .line, .paging, footer { display: flex; align-items: center; gap: 10px; }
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
.catalog-heading { padding: 20px 18px; font-size: 14px; }
.entry { background: transparent; border: 0; text-align: left; color: inherit; font: inherit; font-size: 13px; }
.entry[aria-pressed=true], .entry:hover { color: var(--app-accent); background: var(--el-color-primary-light-9); }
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
