<template>
  <div ref="dashboardRef" class="dashboard-page">
    <header class="page-heading">
      <div>
        <p class="eyebrow">LIBRARY INTELLIGENCE</p>
        <h1>数据概览<span>看清规模、结构与待处理事项</span></h1>
        <p class="page-description">在同一筛选范围内比较内容分布，点击统计项进入对应画廊，继续检索与处理。</p>
      </div>
      <div class="heading-actions">
        <span class="update-time">{{ lastUpdated ? '更新于 ' + lastUpdated : '等待数据' }}</span>
        <button class="button secondary fullscreen-button" @click="toggleFullscreen"><el-icon><FullScreen /></el-icon>{{ fullscreen ? '退出大屏' : '全屏大屏' }}</button>
        <button class="button secondary" :disabled="loading" @click="refresh"><el-icon :class="{ spinning: loading }"><Refresh /></el-icon>刷新</button>
      </div>
    </header>

    <form class="filter-panel" @submit.prevent="applyFilters">
      <div class="filter-topline">
        <span class="filter-title"><el-icon><Filter /></el-icon>分析范围</span>
        <div class="time-presets">
          <button v-for="item in presets" :key="item.days" type="button" :class="{ active: draft.days === item.days && !draft.from && !draft.to }" @click="selectPreset(item.days)">{{ item.label }}</button>
        </div>
        <label class="auto-refresh">
        <input v-model="autoRefresh" type="checkbox" />每 30 秒更新</label>
      </div>
      <div class="filter-fields">
        <label><span>抓取日期起</span><input v-model="draft.from" type="date" aria-label="抓取开始日期" @change="draft.days = 0" /></label>
        <label><span>抓取日期止</span><input v-model="draft.to" type="date" aria-label="抓取结束日期" @change="draft.days = 0" /></label>
        <label><span>当前状态</span><select v-model="draft.status" aria-label="当前下载状态"><option value="">全部状态</option><option v-for="status in STATUS_OPTIONS" :key="status.value" :value="status.value">{{ status.label }}</option></select></label>
        <label><span>作品版本</span><select v-model="draft.dedupe" aria-label="作品版本"><option value="all">全部版本</option><option value="preferred">首选版本</option><option value="duplicates">重复版本</option></select></label>
        <label><span>合集归属</span><select v-model="draft.collectionScope" aria-label="合集归属" @change="draft.collectionId = ''"><option value="all">全部记录</option><option value="assigned">已归入合集</option><option value="unassigned">独立画廊</option></select></label>
        <label class="collection-filter"><span>指定合集</span><select v-model="draft.collectionId" aria-label="指定合集" :disabled="draft.collectionScope === 'unassigned'"><option value="">不限合集</option><option v-for="item in collectionOptions" :key="item.id" :value="String(item.id)">{{ item.name }}</option></select></label>
        <label><span>时间粒度</span><select v-model="draft.grain" aria-label="时间粒度"><option value="day">按日</option><option value="week">按周</option><option value="month">按月</option></select></label>
        <button class="button primary" type="submit" :disabled="loading">应用范围</button><button class="text-button reset-button" type="button" @click="resetFilters">重置</button>
      </div>
      <div v-if="filterValidation" class="validation-message" role="alert">{{ filterValidation }}</div>
    </form>

    <div v-if="analyticsError" class="feedback error-feedback" role="alert"><el-icon><Warning /></el-icon><span>{{ analyticsError }}{{ hasLoaded ? '，保留上一次成功的数据。' : '。' }}</span><button class="text-button" @click="refresh">重试</button></div>
    <p v-if="displayHint" class="measurement-note" role="status">{{ displayHint }}</p>
    <div class="scope-bar"><span><i />{{ scopeDescription }}</span><span v-if="hasPendingFilters" class="pending-note">有尚未应用的筛选</span><div class="scope-actions"><div class="view-switch" role="group" aria-label="统计查看方式"><button :class="{ active: viewMode === 'chart' }" :aria-pressed="viewMode === 'chart'" @click="viewMode = 'chart'"><el-icon><DataAnalysis /></el-icon>图表</button><button :class="{ active: viewMode === 'table' }" :aria-pressed="viewMode === 'table'" @click="viewMode = 'table'"><el-icon><List /></el-icon>明细表</button></div><button class="text-button graph-link" @click="router.push('/tag-network')">打开关系图谱<el-icon><ArrowRight /></el-icon></button></div></div>

    <section class="metric-grid" :class="{ 'initial-loading': loading && !hasLoaded }" aria-label="关键统计">
      <button v-for="metric in metrics" :key="metric.label" class="metric-card" :class="metric.tone" :disabled="!hasLoaded || metric.value === '—' || metric.value === '0'" @click="openGalleries(metric.filter)">
        <div class="metric-top"><span>{{ metric.label }}</span><el-icon><component :is="metric.icon" /></el-icon></div><strong>{{ metric.value }}</strong><div class="metric-bottom"><small>{{ metric.note }}</small><el-icon><ArrowRight /></el-icon></div>
      </button>
    </section>
    <p class="measurement-note">以上是筛选范围内记录的当前状态；容量来自画廊元数据，不能视为实际磁盘占用或某日入库吞吐量。</p>

    <section class="primary-grid">
      <article class="panel trend-panel">
        <header class="panel-heading"><div><h2>采集节奏</h2><p>按抓取时间观察记录与容量的分布</p></div><div class="small-tabs" role="group" aria-label="趋势指标"><button :class="{ active: trendMetric === 'count' }" @click="trendMetric = 'count'">画廊数</button><button :class="{ active: trendMetric === 'size' }" @click="trendMetric = 'size'">容量</button></div></header>
        <div class="trend-summary"><strong>{{ formatCount(trendMetric === 'count' ? timelineTotal : timelineSizeGb, trendMetric === 'count' ? 0 : 1) }}<small>{{ trendMetric === 'count' ? '条记录' : 'GB 元数据容量' }}</small></strong><span>{{ grainLabel }} · {{ timelineRangeLabel }}</span></div>
        <div v-show="viewMode === 'chart'" class="chart-wrap"><div ref="timelineRef" class="chart trend-chart" /><div v-if="!timeline.length && !loading" class="chart-empty">当前范围暂无时间数据</div></div>
        <div v-if="viewMode === 'table'" class="table-wrap trend-table"><table><thead><tr><th>抓取周期</th><th>画廊数</th><th>容量 / GB</th><th /></tr></thead><tbody><tr v-for="row in timeline" :key="row.date"><td>{{ row.date }}</td><td>{{ formatCount(row.value) }}</td><td>{{ formatCount(Number(row.size_mb || 0) / 1024, 2) }}</td><td><button class="text-button" :disabled="!canDrill(row)" @click="drill(row)">查看</button></td></tr><tr v-if="!timeline.length"><td colspan="4" class="empty-cell">暂无时间数据</td></tr></tbody></table></div>
        <footer class="panel-footer">{{ analytics.timelineRange?.truncated ? '时间线仅展示最近一段周期；上方总体指标仍覆盖完整筛选范围。' : '点击时间点或“查看”可进入该周期内的画廊。' }}</footer>
      </article>
      <article class="panel">
        <header class="panel-heading"><div><h2>当前状态分布</h2><p>定位等待、异常与已完成记录</p></div><span class="panel-chip">{{ statusRows.length }} 种状态</span></header>
        <div v-show="viewMode === 'chart'" class="chart-wrap"><div ref="statusRef" class="chart status-chart" /><div v-if="!statusRows.length && !loading" class="chart-empty">当前范围暂无状态数据</div></div>
        <div v-if="viewMode === 'table'" class="table-wrap status-table">
          <table>
            <thead><tr><th>状态</th><th>数量</th><th>占比</th></tr></thead>
            <tbody><tr v-for="row in statusRows" :key="row.name"><td><button class="table-link" @click="drill(row)"><i :style="{ background: getStatusMeta(row.name).color }" />{{ getStatusMeta(row.name).label }}</button></td><td>{{ formatCount(row.value) }}</td><td>{{ percent(row.value) }}%</td></tr><tr v-if="!statusRows.length"><td colspan="3" class="empty-cell">暂无状态数据</td></tr></tbody></table>
        </div>
        <footer class="panel-footer">状态是当前记录快照，点击扇区筛选对应记录。</footer>
      </article>
    </section>

    <section class="secondary-grid">
      <article class="panel content-panel">
        <header class="panel-heading"><div><h2>内容结构</h2><p>在评分、篇幅、体积与作品版本间切换</p></div></header>
        <div class="dimension-tabs" role="group" aria-label="内容结构维度"><button v-for="item in dimensions" :key="item.key" :class="{ active: dimension === item.key }" @click="dimension = item.key">{{ item.label }}</button></div>
        <div v-show="viewMode === 'chart'" class="chart-wrap"><div ref="contentRef" class="chart content-chart" /><div v-if="!contentRows.length && !loading" class="chart-empty">当前维度暂无数据</div></div>
        <div v-if="viewMode === 'table'" class="table-wrap content-table"><table><thead><tr><th>区间 / 分类</th><th>画廊数</th><th>占比</th><th /></tr></thead><tbody><tr v-for="row in contentRows" :key="row.name"><td>{{ row.name }}</td><td>{{ formatCount(row.value) }}</td><td>{{ percent(row.value) }}%</td><td><button class="text-button" :disabled="!canDrill(row)" @click="drill(row)">查看</button></td></tr><tr v-if="!contentRows.length"><td colspan="4" class="empty-cell">暂无数据</td></tr></tbody></table></div>
        <footer class="panel-footer">{{ dimensionDescription }}；点击区间查看对应画廊。</footer>
      </article>
      <article class="panel collection-panel">
        <header class="panel-heading"><div><h2>合集与独立画廊</h2><p>查看内容如何归组</p></div><button class="text-button" @click="router.push('/collections')">管理合集<el-icon><ArrowRight /></el-icon></button></header>
        <div class="collection-summary">
          <div>
            <strong>{{ formatCount(overview.assigned) }}</strong>
            <span>已归入合集</span>
          </div>
          <div>
            <strong>{{ formatCount(Math.max(0, total - Number(overview.assigned || 0))) }}</strong>
            <span>独立画廊</span>
          </div>
          <span class="completion-ring">{{ percent(overview.assigned) }}<small>% 归组率</small></span>
        </div>
        <div v-show="viewMode === 'chart'" class="chart-wrap">
          <div ref="collectionRef" class="chart collection-chart" />
          <div v-if="!collectionRows.length && !loading" class="chart-empty">暂无合集归属数据</div>
        </div>
        <div v-if="viewMode === 'table'" class="table-wrap collection-table">
          <table>
            <thead>
              <tr>
                <th>合集</th>
                <th>画廊数</th>
                <th />
              </tr>
            </thead>
            <tbody>
              <tr v-for="row in collectionRows" :key="row.id || row.name">
                <td>{{ row.name }}</td>
                <td>{{ formatCount(row.value) }}</td>
                <td><button class="text-button" :disabled="!canDrill(row)" @click="drill(row)">查看</button></td>
              </tr>
                <tr v-if="!collectionRows.length">
                <td colspan="3" class="empty-cell">暂无合集数据</td>
              </tr>
            </tbody>
          </table>
        </div>
        <footer class="panel-footer">仅展示数量靠前的合集，完整归属可在画廊列表中检索。</footer>
      </article>
    </section>

    <section class="three-grid">
      <article class="panel">
        <header class="panel-heading"><div><h2>语言标签</h2><p>从语言视角发现内容</p></div><span class="panel-chip">TOP {{ languageRows.length || '—' }}</span></header>
        <div v-show="viewMode === 'chart'" class="chart-wrap"><div ref="languageRef" class="chart ranking-chart" /><div v-if="!languageRows.length && !loading" class="chart-empty">暂无语言标签</div></div>
        <div v-if="viewMode === 'table'" class="table-wrap ranking-table"><table><thead><tr><th>语言</th><th>出现数</th><th /></tr></thead><tbody><tr v-for="row in languageRows" :key="row.name"><td>{{ languageLabel(row.name) }}</td><td>{{ formatCount(row.value) }}</td><td><button class="text-button" :disabled="!canDrill(row)" @click="drill(row)">查看</button></td></tr><tr v-if="!languageRows.length"><td colspan="3" class="empty-cell">暂无数据</td></tr></tbody></table></div>
        <footer class="panel-footer">按语言标签计数，同一画廊可带有多个语言标签。</footer>
      </article>
      <article class="panel">
        <header class="panel-heading"><div><h2>检索来源</h2><p>采集记录使用的检索关键词</p></div><span class="panel-chip">TOP {{ queryRows.length || '—' }}</span></header>
        <div v-show="viewMode === 'chart'" class="chart-wrap"><div ref="queryRef" class="chart ranking-chart" /><div v-if="!queryRows.length && !loading" class="chart-empty">暂无检索来源</div></div>
        <div v-if="viewMode === 'table'" class="table-wrap ranking-table"><table><thead><tr><th>来源关键词</th><th>画廊数</th><th /></tr></thead><tbody><tr v-for="row in queryRows" :key="row.name"><td>{{ row.name }}</td><td>{{ formatCount(row.value) }}</td><td><button class="text-button" :disabled="!canDrill(row)" @click="drill(row)">查看</button></td></tr><tr v-if="!queryRows.length"><td colspan="3" class="empty-cell">暂无数据</td></tr></tbody></table></div>
        <footer class="panel-footer">此处是采集时记录的关键词，不是站内搜索次数。</footer>
      </article>
      <article class="panel quality-panel">
        <header class="panel-heading"><div><h2>元数据待完善</h2><p>快速定位缺失信息</p></div><el-icon class="quality-icon"><DocumentChecked /></el-icon></header>
        <div class="quality-list"><button v-for="row in qualityRows" :key="row.name" :disabled="!canDrill(row)" @click="drill(row)"><div><span>{{ row.name }}</span><strong>{{ formatCount(row.value) }}<small>{{ percent(row.value) }}%</small></strong></div><span class="quality-track"><i :style="{ width: Math.min(100, Number(percent(row.value))) + '%' }" /></span></button><div v-if="!qualityRows.length" class="quality-empty">暂无缺失项统计</div></div>
        <div class="quality-note"><el-icon><InfoFilled /></el-icon><span>同一画廊可能同时缺失多项信息，各项数量不能相加作为缺失画廊总数。</span></div>
      </article>
    </section>

    <section class="rss-grid">
      <article class="panel">
        <header class="panel-heading"><div><h2>RSS 订阅分析</h2><p>从订阅发现到匹配既有画廊、归入合集的链路</p></div><div class="small-tabs" role="group" aria-label="RSS 指标"><button :class="{ active: rssMetric === 'funnel' }" :aria-pressed="rssMetric === 'funnel'" @click="rssMetric = 'funnel'">漏斗</button><button :class="{ active: rssMetric === 'trend' }" :aria-pressed="rssMetric === 'trend'" @click="rssMetric = 'trend'">近两周</button></div></header>
        <div class="rss-metrics">
          <div><span>订阅发现</span><strong>{{ formatCount(rssOverview.discovered) }}</strong><small>满足条件 {{ formatCount(rssOverview.eligible) }}</small></div>
          <div><span>已入库</span><strong>{{ formatCount(rssOverview.imported) }}</strong><small>匹配已有 {{ formatCount(rssOverview.matched) }}</small></div>
          <div><span>已归合集</span><strong>{{ formatCount(rssOverview.placed) }}</strong><small>归位率 {{ rssRate(rssOverview.placementRate) }}%</small></div>
          <div><span>待人工复核</span><strong>{{ formatCount(rssOverview.pendingReview) }}</strong><small>入库未归位 {{ formatCount(rssOverview.unplaced) }}</small></div>
        </div>
        <div v-if="rssError" class="service-error">{{ rssError }}</div>
        <div v-show="viewMode === 'chart'" class="chart-wrap"><div ref="rssFunnelRef" class="chart rss-chart" /><div v-if="rssChartEmpty" class="chart-empty">{{ rssEmptyText }}</div></div>
        <div v-if="viewMode === 'table'" class="table-wrap rss-table">
          <table v-if="rssMetric === 'funnel'">
            <thead><tr><th>阶段</th><th>数量</th><th /></tr></thead>
            <tbody><tr v-for="row in rssFunnel" :key="row.key"><td>{{ row.name }}</td><td>{{ formatCount(row.value) }}</td><td /></tr><tr v-if="!rssFunnel.length"><td colspan="3" class="empty-cell">暂无 RSS 订阅数据</td></tr></tbody>
          </table>
          <table v-else>
            <thead><tr><th>日期</th><th>发现</th><th>满足条件</th><th>已归合集</th></tr></thead>
            <tbody><tr v-for="row in rssDaily" :key="row.date"><td>{{ row.date }}</td><td>{{ formatCount(row.discovered) }}</td><td>{{ formatCount(row.eligible) }}</td><td>{{ formatCount(row.placed) }}</td></tr><tr v-if="!rssDaily.length"><td colspan="4" class="empty-cell">暂无趋势数据</td></tr></tbody>
          </table>
        </div>
        <footer class="panel-footer">{{ rssOverview.activeSubscriptions || 0 }} / {{ rssOverview.subscriptions || 0 }} 个订阅在运行；匹配率 {{ rssRate(rssOverview.matchRate) }}%，匹配成功的订阅优先把既有画廊归入合集。</footer>
      </article>
      <article class="panel">
        <header class="panel-heading"><div><h2>RSS 合集归位</h2><p>按订阅查看匹配、归入合集与待处理</p></div><span class="panel-chip">{{ rssPlacementTotal }} 个归位任务</span></header>
        <div v-show="viewMode === 'chart'" class="chart-wrap"><div ref="rssPlacementRef" class="chart rss-chart" /><div v-if="!rssPlacement.length && rssLoaded" class="chart-empty">暂无归位任务</div></div>
        <div v-if="viewMode === 'table'" class="table-wrap rss-table"><table><thead><tr><th>订阅</th><th>入库</th><th>匹配</th><th>归合集</th><th>待复核</th></tr></thead><tbody><tr v-for="row in rssSubscriptions" :key="row.id"><td><span class="rss-name">{{ row.name }}</span><em v-if="!row.enabled">已暂停</em></td><td>{{ formatCount(row.imported) }}</td><td>{{ formatCount(row.matched) }}</td><td>{{ formatCount(row.placed) }}</td><td>{{ formatCount(row.pendingReview) }}</td></tr><tr v-if="!rssSubscriptions.length"><td colspan="5" class="empty-cell">暂无订阅</td></tr></tbody></table></div>
        <footer class="panel-footer">切换上方“明细表”可对比各订阅的入库、匹配与归位进度；图表按归位状态汇总。</footer>
      </article>
    </section>

    <section class="novel-grid" aria-label="Pixiv 小说概览">
      <article class="panel novel-overview-panel">
        <header class="panel-heading"><div><h2>Pixiv 小说概览</h2><p>全部小说记录的当前入库状态，不受上方画廊筛选影响</p></div><button class="text-button" @click="router.push('/pixiv-library')">入库详情<el-icon><ArrowRight /></el-icon></button></header>
        <div v-if="novelError" class="service-error">{{ novelError }}</div>
        <div class="novel-metrics">
          <button v-for="metric in novelMetrics" :key="metric.label" :disabled="!novelLoaded || !metric.count" @click="router.push(metric.path)"><span>{{ metric.label }}</span><strong>{{ novelLoaded ? formatCount(metric.count) : '—' }}</strong><small>{{ metric.note }}</small></button>
        </div>
        <div class="novel-status-list">
          <div v-for="row in novelStatusRows" :key="row.label" class="novel-status-row"><span>{{ row.label }}</span><div class="novel-status-track"><i :style="{ width: novelRate(row.value) + '%', background: row.color }" /></div><strong>{{ novelLoaded ? formatCount(row.value) : '—' }}</strong></div>
        </div>
        <footer class="panel-footer">已归合集 {{ novelLoaded ? formatCount(novel.assigned) : '—' }} 部 · 小说合集 {{ novelLoaded ? formatCount(novel.collections) : '—' }} 个 · 启用订阅 {{ novelLoaded ? formatCount(novel.activeSubscriptions) : '—' }} / {{ novelLoaded ? formatCount(novel.subscriptions) : '—' }} 个</footer>
      </article>
      <article class="panel novel-recent-panel">
        <header class="panel-heading"><div><h2>最近更新的小说</h2><p>按小说记录更新时间排序</p></div><button class="text-button" @click="router.push('/pixiv-gallery')">已入库列表<el-icon><ArrowRight /></el-icon></button></header>
        <div v-if="novel.recent?.length" class="novel-recent-list"><div v-for="row in novel.recent" :key="row.novelId" class="novel-recent-row"><div><strong :title="row.title">{{ row.title || `Pixiv #${row.novelId}` }}</strong><span>{{ row.authorName || '未知作者' }} · #{{ row.novelId }}</span></div><div class="novel-recent-meta"><span :class="['novel-badge', row.status?.toLowerCase()]">{{ novelStatusLabel(row.status) }}</span><small>{{ formatNovelDate(row.updatedAt) }}</small></div></div></div>
        <div v-else class="novel-empty">{{ novelLoaded ? '暂无小说记录' : '正在读取小说信息' }}</div>
      </article>
    </section>

    <section class="operations-grid">
      <article class="panel downloads-panel">
        <header class="panel-heading"><div><h2>实时下载</h2><p>当前全局运行任务，不受上方内容范围限制</p></div><span class="live-badge"><i />{{ downloadLoaded ? downloads.length + ' 个进行中' : '等待运行状态' }}</span></header>
        <div v-if="servicesError" class="service-error">{{ servicesError }}</div>
        <div v-if="downloads.length" class="download-list"><button v-for="item in downloads" :key="item.gid" class="download-row" @click="openGalleries({ gid: String(item.gid) }, false)"><div class="download-name"><span>#{{ item.gid }}</span><strong>{{ item.title }}</strong><em>{{ Number(item.percent || 0).toFixed(1) }}%</em></div><div class="download-progress"><i :style="{ width: Math.max(0, Math.min(100, Number(item.percent || 0))) + '%' }" /></div><div class="download-size">{{ formatBytes(item.downloadedBytes) }} / {{ formatBytes(item.totalBytes) }}</div></button></div>
        <div v-else class="download-empty"><el-icon><CircleCheck /></el-icon><span>{{ downloadLoaded ? '当前没有进行中的下载' : '尚未获取到运行状态' }}</span><small>点击刷新可获取最新运行状态。</small></div>
      </article>
      <article class="panel service-panel">
        <header class="panel-heading"><div><h2>服务与数据存量</h2><p>数据库连通性与全局规模</p></div></header>
        <div class="database-status" :class="{ connected: dbStatus.connected, disconnected: dbStatus.connected === false }"><i /><span>{{ dbStatus.connected === true ? '数据库连接正常' : dbStatus.connected === false ? '数据库连接异常' : '等待服务状态' }}</span></div>
        <div class="service-metrics"><div><span>全局记录数</span><strong>{{ dbStatus.total == null ? '—' : formatCount(dbStatus.total) }}</strong></div><div><span>元数据容量</span><strong>{{ dbStatus.totalSizeGb == null ? '—' : formatCount(dbStatus.totalSizeGb, 2) }}<small>GB</small></strong></div></div>
        <button class="service-link" @click="router.push('/monitoring')"><span><el-icon><Monitor /></el-icon>进入服务监控</span><el-icon><ArrowRight /></el-icon></button>
      </article>
    </section>
  </div>
</template>

<script setup>
// 展示多维度画廊统计、服务状态和图表，支持按当前统计范围跳转到画廊列表。
import { computed, markRaw, nextTick, onMounted, onUnmounted, reactive, ref, watch } from 'vue'
import { useRouter } from 'vue-router'
import { ArrowRight, CircleCheck, Collection, DataAnalysis, DocumentChecked, Files, Filter, FolderChecked, FullScreen, InfoFilled, Link, List, Monitor, Refresh, StarFilled, Tickets, Warning } from '@element-plus/icons-vue'
import api from '../../../api'
import { STATUS_OPTIONS, getStatusMeta } from '../../../shared/constants/status'
import { useDashboardCharts } from '../composables/useDashboardCharts'
import { usePixivAnalytics } from '../composables/usePixivAnalytics'
import { useRssAnalytics } from '../composables/useRssAnalytics'
import { useServiceMonitor } from '../composables/useServiceMonitor'

const router = useRouter()
const dashboardRef = ref(null)
const fullscreen = ref(false)
const displayHint = ref('')
const defaults = { days: 30, from: '', to: '', status: '', dedupe: 'all', collectionScope: 'all', collectionId: '', grain: 'day' }
const draft = reactive({ ...defaults })
const applied = reactive({ ...defaults })
const presets = [{ days: 7, label: '近 7 天' }, { days: 30, label: '近 30 天' }, { days: 90, label: '近 90 天' }, { days: 0, label: '全部时间' }]
const dimensions = [{ key: 'rating', label: '评分' }, { key: 'pages', label: '页数' }, { key: 'size', label: '体积' }, { key: 'dedupe', label: '版本' }]
const analytics = ref({ overview: {}, status: [], timeline: [], rating: [], pages: [], size: [], dedupe: [], queries: [], collections: [], languages: [], quality: [] })
const collectionOptions = ref([])
const loading = ref(false)
const hasLoaded = ref(false)
const autoRefresh = ref(true)
const analyticsError = ref('')
const filterValidation = ref('')
const lastUpdated = ref('')
const dimension = ref('rating')
const trendMetric = ref('count')
const viewMode = ref('chart')
const timelineRef = ref(null), statusRef = ref(null), contentRef = ref(null), collectionRef = ref(null), languageRef = ref(null), queryRef = ref(null)
const rssFunnelRef = ref(null), rssPlacementRef = ref(null)
const { novel, novelLoaded, novelError, novelMetrics, novelStatusRows, novelRate, novelStatusLabel, formatNovelDate, loadNovels } = usePixivAnalytics()
const { rssOverview, rssFunnel, rssPlacement, rssSubscriptions, rssDaily, rssMetric, rssPlacementTotal, rssChartEmpty, rssEmptyText, rssError, rssLoaded, rssRate, loadRss } = useRssAnalytics(() => renderCharts())
const { downloads, downloadLoaded, dbStatus, servicesError, loadServices } = useServiceMonitor()
let analyticsController, collectionController, refreshTimer, disposed = false

const overview = computed(() => analytics.value.overview || {})
const total = computed(() => Number(overview.value.total || 0))
const timeline = computed(() => analytics.value.timeline || [])
const statusRows = computed(() => (analytics.value.status || []).filter(row => Number(row.value) > 0))
const contentRows = computed(() => analytics.value[dimension.value] || [])
const collectionRows = computed(() => analytics.value.collections || [])
const languageRows = computed(() => analytics.value.languages || [])
const queryRows = computed(() => analytics.value.queries || [])
const qualityRows = computed(() => analytics.value.quality || [])
const timelineTotal = computed(() => timeline.value.reduce((sum, row) => sum + Number(row.value || 0), 0))
const timelineSizeGb = computed(() => timeline.value.reduce((sum, row) => sum + Number(row.size_mb || 0), 0) / 1024)
const grainLabel = computed(() => ({ day: '按日', week: '按周', month: '按月' })[applied.grain] || '按日')
const hasPendingFilters = computed(() => Object.keys(defaults).some(key => String(draft[key] ?? '') !== String(applied[key] ?? '')))
const scopeDescription = computed(() => {
  const range = applied.from || applied.to ? (applied.from || '最早') + ' 至 ' + (applied.to || '今天') : applied.days ? '近 ' + applied.days + ' 天' : '全部时间'
  const parts = [range, applied.status ? getStatusMeta(applied.status).label : '全部状态', ({ all: '全部版本', preferred: '首选版本', duplicates: '重复版本' })[applied.dedupe]]
  if (applied.collectionId) parts.push(collectionOptions.value.find(item => String(item.id) === String(applied.collectionId))?.name || '指定合集')
  else if (applied.collectionScope !== 'all') parts.push(applied.collectionScope === 'assigned' ? '已归入合集' : '独立画廊')
  return parts.join(' · ')
})
const timelineRangeLabel = computed(() => {
  const range = analytics.value.timelineRange
  if (range?.from && range?.to) return range.from + ' — ' + range.to
  return timeline.value.length ? timeline.value[0].date + ' — ' + timeline.value[timeline.value.length - 1].date : '暂无周期'
})
const dimensionDescription = computed(() => ({ rating: '社区评分分层，未评分单独列出', pages: '按画廊记录的页数分层', size: '按元数据文件大小分层', dedupe: '按首选与重复版本归类' })[dimension.value])
const metrics = computed(() => [
  { label: '范围内画廊', value: hasLoaded.value ? formatCount(total.value) : '—', note: '点击浏览当前范围', icon: markRaw(Files), tone: 'blue', filter: {} },
  { label: '元数据容量', value: hasLoaded.value ? formatCount(Number(overview.value.size_mb || 0) / 1024, 1) + ' GB' : '—', note: '按文件体积排序查看', icon: markRaw(DataAnalysis), tone: 'violet', filter: { sort: 'fileSizeMb', order: 'desc' } },
  { label: '当前已入库', value: hasLoaded.value ? formatCount(overview.value.imported) : '—', note: '占当前范围 ' + percent(overview.value.imported) + '%', icon: markRaw(FolderChecked), tone: 'green', filter: { status: 'IMPORTED' } },
  { label: '已关联 Komga', value: hasLoaded.value ? formatCount(overview.value.linked) : '—', note: '占当前范围 ' + percent(overview.value.linked) + '%', icon: markRaw(Link), tone: 'cyan', filter: { komga: 'linked' } },
  { label: '已归入合集', value: hasLoaded.value ? formatCount(overview.value.assigned) : '—', note: '归组率 ' + percent(overview.value.assigned) + '%', icon: markRaw(Collection), tone: 'violet', filter: { collectionScope: 'assigned' } },
  { label: '重复版本', value: hasLoaded.value ? formatCount(overview.value.duplicates) : '—', note: '占当前范围 ' + percent(overview.value.duplicates) + '%', icon: markRaw(DocumentChecked), tone: 'amber', filter: { dedupe: 'duplicates' } },
  { label: '平均社区评分', value: Number(overview.value.avg_rating) > 0 ? Number(overview.value.avg_rating).toFixed(2) : '—', note: '按评分排序查看', icon: markRaw(StarFilled), tone: 'amber', filter: { sort: 'rating', order: 'desc' } },
  { label: '平均篇幅', value: Number(overview.value.avg_pages) > 0 ? formatCount(overview.value.avg_pages, 0) + ' 页' : '—', note: '按页数排序查看', icon: markRaw(Tickets), tone: 'cyan', filter: { sort: 'pageCount', order: 'desc' } }
])

function formatCount(value, digits = 0) { return new Intl.NumberFormat('zh-CN', { maximumFractionDigits: digits, minimumFractionDigits: digits }).format(Number(value) || 0) }
function percent(value) { return total.value ? (Number(value || 0) / total.value * 100).toFixed(1) : '0.0' }
function formatBytes(value) {
  const bytes = Number(value) || 0
  if (bytes < 1024) return bytes + ' B'
  if (bytes < 1048576) return (bytes / 1024).toFixed(1) + ' KB'
  return bytes < 1073741824 ? (bytes / 1048576).toFixed(1) + ' MB' : (bytes / 1073741824).toFixed(2) + ' GB'
}
function languageLabel(name) { return ({ chinese: '中文', japanese: '日文', english: '英文', korean: '韩文', french: '法文', spanish: '西班牙文', german: '德文', russian: '俄文', translated: '已翻译' })[String(name).replace(/^language:/, '')] || String(name).replace(/^language:/, '') }
function canDrill(row) { return !!row?.filter && Object.keys(row.filter).length > 0 }
function drill(row) { if (canDrill(row)) openGalleries(row.filter) }
function padDate(date) { return date.getFullYear() + '-' + String(date.getMonth() + 1).padStart(2, '0') + '-' + String(date.getDate()).padStart(2, '0') }
// 把当前统计范围转换成列表查询参数，保留时间、状态和合集限制。
function listScope() {
  const query = { page: '1', size: '20', dedupe: applied.dedupe }
  if (applied.status) query.status = applied.status
  if (applied.collectionScope !== 'all') query.collectionScope = applied.collectionScope
  if (applied.collectionId) query.collectionId = applied.collectionId
  const range = analytics.value.range
  if (range) {
    if (range.from) query.from = range.from
    if (range.to) query.to = range.to
  } else if (applied.from || applied.to) {
    if (applied.from) query.from = applied.from
    query.to = applied.to || padDate(new Date())
  } else if (Number(applied.days) > 0) {
    const start = new Date(); start.setDate(start.getDate() - Number(applied.days) + 1)
    query.from = padDate(start)
    query.to = padDate(new Date())
  }
  return query
}
// 合并图表选中的条件与统计范围，让钻取结果和当前图表对应。
function openGalleries(extra = {}, withScope = true) {
  const query = { ...(withScope ? listScope() : { page: '1', size: '20', dedupe: 'all' }), ...extra }
  Object.keys(query).forEach(key => { if (query[key] === undefined || query[key] === null || query[key] === '') delete query[key]; else query[key] = String(query[key]) })
  router.push({ path: '/galleries', query })
}
function selectPreset(days) { draft.days = days; draft.from = ''; draft.to = '' }
// 统一时间和合集字段的默认值，保证界面与请求使用相同条件。
function normalizeFilters(values) {
  return { days: Number(values.days) || 0, from: values.from || '', to: values.to || '', status: values.status || '', dedupe: values.dedupe || 'all', collectionScope: values.collectionScope || 'all', collectionId: values.collectionScope === 'unassigned' ? '' : String(values.collectionId || ''), grain: values.grain || 'day' }
}
// 校验时间范围后提交统计查询，编辑中的条件不会提前影响已有图表。
function applyFilters() {
  filterValidation.value = ''
  if (draft.from && draft.to && draft.from > draft.to) { filterValidation.value = '开始日期不能晚于结束日期'; return }
  void loadAnalytics(normalizeFilters(draft))
}
function resetFilters() { Object.assign(draft, defaults); filterValidation.value = ''; void loadAnalytics({ ...defaults }) }

// 读取数据库聚合结果；取消旧请求并核对请求身份，避免快速筛选后被旧数据覆盖。
async function loadAnalytics(values, background = false) {
  if (background && loading.value) return
  analyticsController?.abort()
  const request = new AbortController()
  analyticsController = request
  loading.value = true
  analyticsError.value = ''
  const params = Object.fromEntries(Object.entries(values).filter(([, value]) => value !== ''))
  try {
    const response = await api.get('/dashboard/analytics', { params, signal: request.signal })
    if (request !== analyticsController || disposed) return
    analytics.value = response.data || { overview: {} }
    Object.assign(applied, values)
    hasLoaded.value = true
    const timestamp = response.data?.generatedAt ? new Date(response.data.generatedAt) : new Date()
    lastUpdated.value = new Intl.DateTimeFormat('zh-CN', { hour: '2-digit', minute: '2-digit', second: '2-digit' }).format(Number.isNaN(timestamp.getTime()) ? new Date() : timestamp)
    await nextTick()
    renderCharts()
  } catch (failure) {
    if (request === analyticsController && failure.code !== 'ERR_CANCELED' && !disposed) analyticsError.value = '统计数据加载失败'
  } finally {
    if (request === analyticsController) loading.value = false
  }
}
function refresh() { void loadAnalytics({ ...applied }); void loadServices(); void loadRss(); void loadNovels() }
// 页面重新可见时按用户开关更新数据，后台隐藏期间不主动刷新统计。
function onVisibilityChange() { if (!document.hidden && autoRefresh.value) { void loadAnalytics({ ...applied }, true); void loadServices(); void loadRss(); void loadNovels() } }
// 切换浏览器全屏，并在浏览器拒绝时保留现有分析范围。
async function toggleFullscreen() {
  displayHint.value = ''
  try {
    if (document.fullscreenElement === dashboardRef.value) await document.exitFullscreen()
    else if (dashboardRef.value?.requestFullscreen) await dashboardRef.value.requestFullscreen()
    else displayHint.value = '当前浏览器不支持全屏，可以使用浏览器的全屏功能查看。'
  } catch { displayHint.value = '浏览器未能进入全屏，当前分析范围和数据保持不变。' }
}
function onFullscreenChange() { fullscreen.value = document.fullscreenElement === dashboardRef.value; nextTick(resizeCharts) }

const { renderCharts, resizeCharts, mountCharts, disposeCharts } = useDashboardCharts({
  trendMetric, timeline, statusRows, total, contentRows, dimension, collectionRows, languageRows, queryRows,
  rssMetric, rssDaily, rssFunnel, rssPlacement, languageLabel, formatCount
})
function onFontScaleChange() { nextTick(() => { renderCharts(); resizeCharts() }) }
watch([dimension, trendMetric, rssMetric], () => nextTick(renderCharts))
watch(viewMode, () => nextTick(() => { resizeCharts(); renderCharts() }))
onMounted(() => {
  const elements = { timeline: timelineRef, status: statusRef, content: contentRef, collections: collectionRef, languages: languageRef, queries: queryRef, rssFunnel: rssFunnelRef, rssPlacement: rssPlacementRef }
  mountCharts(elements, openGalleries)
  collectionController = new AbortController()
  api.get('/collections', { signal: collectionController.signal }).then(response => { if (!disposed) collectionOptions.value = response.data || [] }).catch(() => {})
  void loadAnalytics({ ...defaults })
  void loadServices()
  void loadRss()
  void loadNovels()
  refreshTimer = setInterval(() => { if (autoRefresh.value && !document.hidden) { void loadAnalytics({ ...applied }, true); void loadServices(); void loadRss(); void loadNovels() } }, 30000)
  document.addEventListener('visibilitychange', onVisibilityChange)
  document.addEventListener('fullscreenchange', onFullscreenChange)
  window.addEventListener('app-font-scale-change', onFontScaleChange)
})
onUnmounted(() => {
  disposed = true
  clearInterval(refreshTimer)
  analyticsController?.abort()
  collectionController?.abort()
  document.removeEventListener('visibilitychange', onVisibilityChange)
  document.removeEventListener('fullscreenchange', onFullscreenChange)
  window.removeEventListener('app-font-scale-change', onFontScaleChange)
  disposeCharts()
})
</script>

<style scoped src="../dashboard.css"></style>
