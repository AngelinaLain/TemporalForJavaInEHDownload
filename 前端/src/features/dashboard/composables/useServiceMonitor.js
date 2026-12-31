import { onUnmounted, ref } from 'vue'
import api from '../../../api'

// 并行获取下载与数据库状态，任一请求失败时保留其上次结果。
export function useServiceMonitor() {
  let disposed = false
  let serviceController
  const downloads = ref([])
  const downloadLoaded = ref(false)
  const dbStatus = ref({})
  const servicesError = ref('')
  let servicesBusy = false
  async function loadServices() {
    if (servicesBusy || disposed) return
    servicesBusy = true
    serviceController = new AbortController()
    const signal = serviceController.signal
    try {
      const results = await Promise.allSettled([api.get('/dashboard/download-progress', { signal }), api.get('/dashboard/db-status', { signal })])
      if (disposed || signal.aborted) return
      if (results[0].status === 'fulfilled') { downloads.value = results[0].value.data || []; downloadLoaded.value = true }
      if (results[1].status === 'fulfilled') dbStatus.value = results[1].value.data || {}
      servicesError.value = results.some(result => result.status === 'rejected') ? '部分实时服务状态更新失败，暂保留已有结果。' : ''
    } finally { servicesBusy = false }
  }

  onUnmounted(() => {
    disposed = true
    serviceController?.abort()
  })

  return { downloads, downloadLoaded, dbStatus, servicesError, loadServices }
}
