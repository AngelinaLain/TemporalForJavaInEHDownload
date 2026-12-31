import { computed, onUnmounted, ref } from 'vue'
import api from '../../../api'

// 管理小说概览与最近入库记录，独立保留上次成功的数据。
export function usePixivAnalytics() {
  let disposed = false
  let novelController
  const novel = ref({ recent: [] })
  const novelLoaded = ref(false)
  const novelError = ref('')
  const novelMetrics = computed(() => [
    { label: '小说记录', count: novel.value.total, note: '全部记录', path: '/pixiv-library' },
    { label: '已入库', count: novel.value.imported, note: '查看我的书架', path: '/pixiv-gallery' },
    { label: '入库中', count: novel.value.inProgress, note: '查看入库状态', path: '/pixiv-library' },
    { label: '入库失败', count: novel.value.failed, note: '查看失败详情', path: '/pixiv-library' }
  ])
  const novelStatusRows = computed(() => [
    { label: '已入库', value: novel.value.imported, color: '#61b49a' },
    { label: '入库中', value: novel.value.inProgress, color: '#7397e3' },
    { label: '失败', value: novel.value.failed, color: '#da8277' },
    { label: '待处理', value: novel.value.discovered, color: '#bdadca' }
  ])
  function novelRate(value) { return novel.value.total ? Math.min(100, Number(value || 0) / novel.value.total * 100) : 0 }
  function novelStatusLabel(status) { return ({ IMPORTED: '已入库', FETCHING: '抓取中', PACKAGING: '打包中', WAITING_KOMGA: '等待 Komga', FAILED: '失败', DISCOVERED: '待处理' })[status] || status || '未知' }
  function formatNovelDate(value) { const date = new Date(value); return Number.isNaN(date.getTime()) ? '—' : new Intl.DateTimeFormat('zh-CN', { month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit' }).format(date) }
  async function loadNovels() {
    if (disposed) return
    novelController?.abort()
    const request = new AbortController()
    novelController = request
    try {
      const response = await api.get('/pixiv/dashboard', { signal: request.signal, silent: true })
      if (request !== novelController || disposed) return
      novel.value = response.data || { recent: [] }
      novelLoaded.value = true
      novelError.value = ''
    } catch (failure) {
      if (request === novelController && failure.code !== 'ERR_CANCELED' && !disposed) novelError.value = 'Pixiv 小说统计暂时不可用，稍后自动重试。'
    }
  }

  onUnmounted(() => {
    disposed = true
    novelController?.abort()
  })

  return { novel, novelLoaded, novelError, novelMetrics, novelStatusRows, novelRate, novelStatusLabel, formatNovelDate, loadNovels }
}
