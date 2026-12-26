<template>
  <div ref="box" class="px-cover" aria-hidden="true">
    <img v-if="src" :src="src" alt="" @error="clear" />
    <el-icon v-else :size="28"><Reading /></el-icon>
  </div>
</template>
<script setup>
import { ref, watch, onMounted, onBeforeUnmount } from 'vue'
import { Reading } from '@element-plus/icons-vue'
import { coverBlob } from '../api'
const props = defineProps({ url: String })
const box = ref(),
  src = ref(''),
  visible = ref(false)
let observer
function clear() {
  if (src.value) URL.revokeObjectURL(src.value)
  src.value = ''
}
onMounted(() => {
  observer = new IntersectionObserver(
    ([entry]) => {
      if (entry.isIntersecting) {
        visible.value = true
        observer.disconnect()
      }
    },
    { rootMargin: '150px' }
  )
  observer.observe(box.value)
})
watch([visible, () => props.url], async ([show, url], _, cleanup) => {
  clear()
  if (!show || !url) return
  const controller = new AbortController()
  cleanup(() => controller.abort())
  try {
    const result = await coverBlob(url, controller.signal)
    if (!controller.signal.aborted) src.value = URL.createObjectURL(result.data)
  } catch {
    /* Keep the fallback when an external cover is missing. */
  }
})
onBeforeUnmount(() => {
  observer?.disconnect()
  clear()
})
</script>
