import { ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import * as api from '../api'
import { available } from '../novels'

// 统一管理导入状态、分册与批量提交，保留逐条成功后的选择状态。
export function useNovelImports({ rows, selected, collectionId, busy }) {
  const importing = ref(false)
  const statuses = ref({})
  const merged = ref(new Set())
  async function refreshStatus() {
    busy.value = true
    try {
      const latest = {},
        series = new Set()
      for (let i = 0; i < rows.value.length; i += 200) {
        const batch = rows.value.slice(i, i + 200)
        const state = (
          await api.importStatus(
            batch.map((r) => r.novel_id),
            [...new Set(batch.map((r) => r.series_id).filter(Boolean))]
          )
        ).data
        Object.assign(latest, state.novels)
        for (const id of state.mergedSeriesIds || []) series.add(Number(id))
      }
      statuses.value = latest
      merged.value = series
      selected.value = selected.value.filter((id) => available(latest[id]))
    } finally {
      busy.value = false
    }
  }
  async function start(row, format) {
    const label = format === 'SPLIT' ? '整部按章节分册，全部成功后将移除旧合并版' : format ? '整部合并为一本' : '导入单篇'
    try {
      await ElMessageBox.confirm('“' + row.title + '” · ' + label + '？', '确认导入', { type: 'warning' })
    } catch {
      return
    }
    importing.value = true
    try {
      await api.importNovel(row.novel_id, format ? row.series_id : null, collectionId.value, format)
      const ids = rows.value.filter((r) => (format ? r.series_id === row.series_id : r === row)).map((r) => r.novel_id)
      ids.forEach((id) => (statuses.value[id] = 'SUBMITTED'))
      selected.value = selected.value.filter((id) => !ids.includes(id))
      ElMessage.success('已提交，请在导入任务查看进度')
    } finally {
      importing.value = false
    }
  }
  async function batch() {
    const ids = [...selected.value]
    try {
      await ElMessageBox.confirm('按单篇导入 ' + ids.length + ' 篇？', '批量导入')
    } catch {
      return
    }
    importing.value = true
    try {
      for (const id of ids) {
        await api.importNovel(id, null, collectionId.value)
        statuses.value[id] = 'SUBMITTED'
        selected.value = selected.value.filter((n) => n !== id)
      }
      ElMessage.success('已提交全部选中作品')
    } finally {
      importing.value = false
    }
  }

  return { importing, statuses, merged, refreshStatus, start, batch }
}
