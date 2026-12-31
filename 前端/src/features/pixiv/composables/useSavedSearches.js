import { ref } from 'vue'
import { ElMessage } from 'element-plus'

// 保存常用检索条件，浏览器禁用本地存储时仍可正常搜索。
export function useSavedSearches(active) {
  const saved = ref([])
  const storeKey = 'pixiv-saved-searches-v1'
  try {
    const list = JSON.parse(localStorage.getItem(storeKey) || '[]')
    if (Array.isArray(list))
      saved.value = list.filter((s) => s?.options && Array.isArray(s.options.excludeTags) && Array.isArray(s.tags))
  } catch {
    /* 浏览器可能禁用了本地存储。 */
  }
  function persist(list) {
    try {
      localStorage.setItem(storeKey, JSON.stringify(list))
      saved.value = list
      return true
    } catch {
      ElMessage.warning('浏览器未允许写入本机存储')
    }
  }
  function remember() {
    const q = active.value.q
    const other = saved.value.filter((s) => JSON.stringify(s) !== JSON.stringify(q))
    if (other.length >= 20) return ElMessage.warning('最多保存 20 组常用检索，请先移除一组')
    if (persist([q, ...other])) ElMessage.success('检索条件已保存到本机')
  }

  return { saved, persist, remember }
}
