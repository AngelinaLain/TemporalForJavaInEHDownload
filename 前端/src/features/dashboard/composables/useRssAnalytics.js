import { computed, nextTick, onUnmounted, ref } from 'vue'
import api from '../../../api'

// 订阅数据更新后再通知页面重绘图表。
export function useRssAnalytics(renderCharts) {
  let disposed = false
  let rssController
  const rss = ref({ overview: {}, funnel: [], placement: [], subscriptions: [], daily: [] })
  const rssLoaded = ref(false)
  const rssError = ref('')
  const rssOverview = computed(() => rss.value.overview || {})
  const rssFunnel = computed(() => (rss.value.funnel || []).filter(row => Number(row.value) > 0))
  const rssPlacement = computed(() => rss.value.placement || [])
  const rssSubscriptions = computed(() => rss.value.subscriptions || [])
  const rssDaily = computed(() => rss.value.daily || [])
  const rssMetric = ref('funnel')
  const rssPlacementTotal = computed(() => rssPlacement.value.reduce((sum, row) => sum + Number(row.value || 0), 0))
  const rssChartEmpty = computed(() => rssLoaded.value && (rssMetric.value === 'trend' ? !rssDaily.value.length : !rssFunnel.value.length))
  const rssEmptyText = computed(() => rssMetric.value === 'trend' ? '暂无趋势数据' : '暂无 RSS 订阅数据')
  // RSS 的比率由后端返回 0–1，展示时统一换算成百分比。
  function rssRate(value) { return (Number(value || 0) * 100).toFixed(1) }
  // RSS 统计是独立维度：失败时保留上一次结果，不影响主统计与实时服务状态。
  async function loadRss() {
    if (disposed) return
    rssController?.abort()
    const request = new AbortController()
    rssController = request
    try {
      const response = await api.get('/rss/analytics', { signal: request.signal, silent: true })
      if (request !== rssController || disposed) return
      rss.value = response.data || { overview: {} }
      rssLoaded.value = true
      rssError.value = ''
      await nextTick()
      renderCharts()
    } catch (failure) {
      if (request === rssController && failure.code !== 'ERR_CANCELED' && !disposed) rssError.value = 'RSS 统计暂时不可用，稍后自动重试。'
    }
  }

  onUnmounted(() => {
    disposed = true
    rssController?.abort()
  })

  return { rssOverview, rssFunnel, rssPlacement, rssSubscriptions, rssDaily, rssMetric, rssPlacementTotal, rssChartEmpty, rssEmptyText, rssError, rssLoaded, rssRate, loadRss }
}
