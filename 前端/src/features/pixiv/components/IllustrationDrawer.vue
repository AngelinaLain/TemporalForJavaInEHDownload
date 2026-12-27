<template>
  <el-drawer v-model="visible" size="min(560px, 100%)" title="插图检查与补图" class="ill-drawer"
    @closed="stop">
    <div class="px-stack ill-body">
      <section class="scope px-stack">
        <div class="px-row px-between">
          <strong>{{ scopeLabel }}</strong>
          <el-button v-if="selected.length" text @click="selected = []">切换至全库</el-button>
        </div>
        <div class="buttons modes" role="group" aria-label="检查方式">
          <button type="button" :aria-pressed="!deep" :disabled="locked" @click="deep = false">本地检查</button>
          <button type="button" :aria-pressed="deep" :disabled="locked" @click="deep = true">原站深度检查</button>
        </div>
        <p v-if="deep" class="px-sub">
          逐章比对 Pixiv 正文，找出连标记都消失的插图。每个账号两次比对至少间隔 10 秒，遇到限流会暂停。正文变化时保留原件。
        </p>
        <p v-else class="px-sub">
          检查 EPUB 中的图片占位、图片文件和资源清单。补图会先检查，仅修复有问题的书，并保留原件。
        </p>
        <div class="buttons">
          <el-button :disabled="locked" @click="check">{{ deep ? '开始深度检查' : '开始检查' }}</el-button>
          <el-button :disabled="locked" type="primary" @click="confirmRepair()">
            {{ selected.length === 1 ? '一键补图' : '批量补图' }}
          </el-button>
        </div>
      </section>
      <el-alert v-if="error" type="warning" :closable="false">
        {{ error }} <el-button link type="primary" @click="refresh()">重新加载</el-button>
      </el-alert>
      <section v-if="report" class="px-stack">
        <div class="px-row px-between">
          <strong>{{ report.deep ? '原站深度' : '本地' }}{{ report.repair ? '补图' : '检查' }} · {{ report.stopping ? '停止中' : report.paused ? '已暂停' : running ? '进行中' : report.cancelled ? '已停止' : '已结束' }}</strong>
          <span class="px-sub" role="status" aria-live="polite">{{ report.done }} / {{ report.total }} 本</span>
        </div>
        <el-progress :percentage="Math.floor(report.done * 100 / report.total)" :show-text="false" :stroke-width="7" />
        <div class="counts">
          <div><b>{{ report.done - (report.cancelled || 0) - report.issues - report.failed - report.fixed - report.warnings }}</b>正常</div>
          <div><b>{{ report.issues }}</b>待补图</div>
          <div><b>{{ report.fixed }}</b>已修复</div>
          <div><b>{{ report.failed + report.warnings }}</b>需复核</div>
        </div>
        <el-alert v-if="report.paused" type="warning" :closable="false" :title="report.paused" />
        <div v-if="running && report.deep" class="px-row">
          <el-button v-if="report.resumable" type="primary" :disabled="submitting" @click="control('resume')">继续任务</el-button>
          <el-button :disabled="submitting || report.stopping" @click="control('stop')">停止任务</el-button>
        </div>
        <p v-if="report.cancelled" class="px-sub">{{ report.cancelled }} 本已停止，已完成的结果保留。</p>
        <p v-if="running" class="px-sub">可关闭此页，后台会继续处理。再次打开可查看进度。</p>
        <p v-else class="px-sub">以下是最近一次任务的结果，可能与当前选择范围不同。</p>
        <el-button v-if="!running && report.issues" type="primary" :disabled="locked" @click="confirmRepair('ISSUES')">
          一键补齐全部 {{ report.issues }} 本
        </el-button>
        <div class="px-row px-between">
          <el-checkbox v-model="problems" @change="changePage(1)">仅看异常</el-checkbox>
          <el-button text :loading="loading" @click="refresh()">刷新结果</el-button>
        </div>
        <div v-if="!report.items.length" class="px-sub">当前没有异常记录</div>
        <article v-for="item in report.items" :key="item.key" class="ill-item">
          <div class="px-row px-between">
            <strong>{{ item.title }}</strong>
            <el-tag :type="meta[item.status]?.[1]">{{ meta[item.status]?.[0] || item.status }}</el-tag>
          </div>
          <div v-if="item.images" class="px-sub">
            共 {{ item.images }} 处插图
            <template v-if="item.missing"> · {{ item.chapters }} 章 · {{ item.status === 'FIXED' ? '已补' : '异常' }} {{ item.missing }} 处</template>
          </div>
          <div class="px-row px-between">
            <span class="px-sub">{{ item.message }}</span>
            <el-button v-if="['MISSING','ERROR','WARNING'].includes(item.status)" :disabled="locked"
              @click="confirmRepair('SELECTED', item)">{{ item.status === 'MISSING' ? '一键补图' : '重试补图' }}</el-button>
          </div>
        </article>
        <el-pagination v-if="report.matched > 20" :current-page="page" :page-size="20" :total="report.matched"
          layout="prev, pager, next" :pager-count="5" small @current-change="changePage" />
      </section>
      <el-empty v-else-if="!loading && !error" :image-size="68" description="暂无检查记录" />
    </div>
  </el-drawer>
</template>

<script setup>
import { computed, onBeforeUnmount, ref } from 'vue'
import { ElMessageBox } from 'element-plus'
import { illustrationReport, startIllustrations, controlIllustrations } from '../api'

const meta = {
  PAUSED: ['暂停', 'warning'], COOLDOWN: ['冷却中', 'warning'], CANCELLED: ['已停止', 'info'],
  PENDING: ['等待中', 'info'], RUNNING: ['处理中', 'primary'], OK: ['正常', 'success'],
  MISSING: ['待补图', 'warning'], FIXED: ['已修复', 'success'], ERROR: ['失败', 'danger'], WARNING: ['需复核', 'warning']
}
const deep = ref(false)
const visible = ref(false), loading = ref(false), submitting = ref(false), error = ref('')
const selected = ref([]), report = ref(null), problems = ref(false), page = ref(1)
const scopeLabel = computed(() => selected.value.length === 1 ? selected.value[0].title
  : selected.value.length ? '已选择 ' + selected.value.length + ' 本' : '全库 · 含已屏蔽书籍')
const running = computed(() => report.value && report.value.done < report.value.total)
const locked = computed(() => Boolean(running.value || loading.value || submitting.value || error.value))
let timer, version = 0, id

function stop() {
  clearTimeout(timer)
  loading.value = false
  version++
}
function open(books) {
  stop()
  deep.value = false
  selected.value = [...books]
  report.value = null
  problems.value = false
  page.value = 1
  id = undefined
  visible.value = true
  refresh()
}
async function refresh() {
  stop()
  const request = version
  loading.value = true
  try {
    const result = await illustrationReport({ id, page: page.value, problems: problems.value })
    if (request !== version) return
    report.value = result.data || null
    id = report.value?.id
    if (running.value) deep.value = !!report.value.deep
    error.value = ''
    if (running.value && visible.value) timer = setTimeout(refresh, report.value.paused ? 15000 : 3000)
  } catch {
    if (request === version) error.value = '无法获取任务状态'
  } finally {
    if (request === version) loading.value = false
  }
}
function changePage(n) {
  page.value = n
  refresh()
}
async function check() {
  if (deep.value && !selected.value.length) {
    try {
      await ElMessageBox.confirm('将按账号限速逐章访问全库，可能需要较长时间。可关闭页面或随时停止。', '全库深度检查',
        { confirmButtonText: '开始深度检查', cancelButtonText: '取消', customClass: 'ill-confirm' })
    } catch { return }
  }
  start(false)
}
async function control(action) {
  if (action === 'stop') {
    try {
      await ElMessageBox.confirm('将停止后续比对，正在写入的文件会完成校验。', '停止任务',
        { confirmButtonText: '确定停止', cancelButtonText: '取消', customClass: 'ill-confirm' })
    } catch { return }
  }
  submitting.value = true
  try { await controlIllustrations(id, action) }
  finally {
    submitting.value = false
    if (visible.value) refresh()
  }
}
async function start(repair, scope, item) {
  const keys = item ? [item.key] : selected.value.map(b => b.key)
  submitting.value = true
  try {
    const result = await startIllustrations({
      repair, deep: scope ? !!report.value?.deep : deep.value, scope: scope || (keys.length ? 'SELECTED' : 'ALL'), keys, previous: report.value?.id
    })
    id = result.data
    if (!visible.value) return
    problems.value = false
    changePage(1)
  } catch {
    id = undefined
    if (visible.value) refresh()
  } finally {
    submitting.value = false
  }
}
async function confirmRepair(scope, item) {
  const prefix = (scope ? report.value?.deep : deep.value) ? '将逐章访问 Pixiv 并修复' : '将检查并修复'
  const target = item?.title || (scope === 'ISSUES' ? '本次检查发现的 ' + report.value.issues + ' 本' : scopeLabel.value)
  try {
    await ElMessageBox.confirm(prefix + '「' + target + '」。仅替换校验通过的文件，随后更新 Komga 索引，分页可能变化。',
      '确认补图', { confirmButtonText: '开始补图', cancelButtonText: '取消', customClass: 'ill-confirm' })
  } catch { return }
  start(true, scope, item)
}
defineExpose({ open })
onBeforeUnmount(stop)
</script>

<style scoped>
.ill-body { overflow-wrap: anywhere; padding-bottom: calc(16px + env(safe-area-inset-bottom)); }
.ill-body p { margin: 0; line-height: 1.65; }
.scope { border: 1px solid var(--app-border); padding: 14px; border-radius: 12px; }
.buttons, .counts { display: grid; grid-template-columns: repeat(2, minmax(0,1fr)); gap: 8px; }
.modes { border-radius: 10px; background: var(--app-bg, #f1f4fa); padding: 4px; gap: 3px; }
.modes button { color: var(--app-text-secondary); padding: 6px 2px; min-height: 42px; font: inherit; font-size: 13px; border-radius: 8px; border: 1px solid transparent; background: transparent; cursor: pointer; }
.modes button[aria-pressed=true] { background: var(--app-surface); border-color: var(--app-border); color: var(--app-accent); font-weight: 600; }
.modes button:disabled { cursor: default; }
.buttons .el-button { margin: 0; min-height: 42px; }
.counts { grid-template-columns: repeat(4, minmax(0,1fr)); text-align: center; font-size: 12px; color: var(--app-text-muted); }
.counts b { display: block; font-size: 20px; color: var(--app-text); }
.ill-item { padding-top: 12px; border-top: 1px solid var(--app-border); display: grid; gap: 6px; grid-template-columns: minmax(0,1fr); }
.ill-item strong { flex: 1 1 135px; font-size: 14px; }
:global(.el-message-box.ill-confirm) { max-width: calc(100vw - 28px); overflow-wrap: anywhere; }
@media (max-width: 720px) {
  .ill-body :deep(.el-button) { min-height: 42px; }
  .ill-body :deep(.el-pagination) { justify-content: center; flex-wrap: wrap; }
  .ill-body :deep(.el-pager li) { min-width: 28px; }
}
</style>
