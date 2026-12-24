<template>
  <section v-loading="loading" class="profile">
    <el-alert v-if="failed" type="warning" title="元数据加载失败，请刷新后核对" :closable="false"/>
    <template v-if="doc">
      <div class="heading">
        <strong>{{ doc.partial?'分段元数据（整本生成未完成）':'检索元数据' }}</strong>
        <el-tag size="small">{{ doc.schemaVersion }}</el-tag>
        <small>{{ doc.status==='ACCEPTED'?'已采纳，可供检索':'未发布' }}</small>
        <el-tag v-if="doc.storyForm" size="small" type="info">{{ forms[doc.storyForm] || '篇章待核对' }}</el-tag>
        <small>{{ doc.facets.length }} 个特征 · {{ doc.chapters.length }} 个分段</small>
      </div>
      <div class="heading">
        <span v-if="doc.vectors.status==='READY'">
          {{ doc.vectors.modelVersion }} · {{ doc.vectors.count }} 个向量 · {{ doc.vectors.dimension }} 维
        </span>
        <span v-else>{{ doc.vectors.status==='RETRY'?'向量生成未完成':'待向量化' }} · 已保留检索文本</span>
        <el-button v-if="['DRAFT','ACCEPTED'].includes(doc.status)" link type="primary"
          :loading="working" @click="rebuild">重建语义向量</el-button>
      </div>
      <el-collapse>
        <el-collapse-item title="详细剧情、主题及人物关系（包含剧透）">
          <p v-if="doc.incompleteFields?.length" class="notice">请检查句尾完整性 · {{ doc.incompleteFields.map(k=>labels[k]||k).join('、') }}</p>
          <p v-if="doc.detailedSummary" class="detail">{{ doc.detailedSummary }}</p>
          <p v-for="k in fields" :key="k"><b>{{ labels[k] }}</b>　{{ doc[k] }}</p>
          <small>特征由模型推断。展开词条查看原页，核对后再采纳。</small>
          <div v-for="(items,key) in groups" :key="key" class="group">
            <strong>{{ labels[key] || key }}</strong>
            <div class="terms">
              <el-popover v-for="(item,i) in items" :key="i" trigger="click" width="260">
                <template #reference>
                  <button type="button"><small v-if="item.storyStartPage">第 {{ item.storyStartPage }} 页起 · </small>{{ item.source ? item.source+' → '+item.target+' · ' : '' }}{{ item.value }}</button>
                </template>
                <b>原页证据</b>
                <div class="refs"><el-button v-for="n in item.evidencePages" :key="n" link
                  type="primary" @click="$emit('locate',n)">第 {{ n }} 页</el-button></div>
              </el-popover>
            </div>
          </div>
          <small v-if="!doc.facets.length">未提取到有页码的特征，请核对分段证据。</small>
        </el-collapse-item>
      </el-collapse>
    </template>
  </section>
</template>

<script setup>
import {computed, onMounted, ref} from 'vue'
import {ElMessage} from 'element-plus'
import api from '../../api'
const props=defineProps({book:{type:Object,required:true}})
defineEmits(['locate'])
const root='/comic-content/'+props.book.gid+'/runs/'+props.book.run_id
const doc=ref(null), failed=ref(false), loading=ref(true), working=ref(false)
const forms={collection:'短篇合集',single:'单一故事',uncertain:'篇章待核对'}
const labels={summary:'无剧透简介',plot:'剧情',detailedSummary:'详细简介',theme:'主题',genre:'题材',setting:'场景',emotion:'情绪',trope:'情节类型',keyword:'关键词',
  character:'人物',relationship:'人物关系',pace:'节奏',perspective:'叙事视角',visualStyle:'视觉风格',
  turningPoint:'转折',background:'背景',mainConflict:'主要冲突',endingType:'结局类型'}
const fields=computed(()=>['background','mainConflict','endingType'].filter(k=>doc.value?.[k]))
const groups=computed(()=>{
  const items={}
  for(const f of doc.value?.facets || []) (items[f.kind]??=[]).push(f)
  return items
})
onMounted(async()=>{
  try {doc.value=(await api.get(root+'/metadata')).data}
  catch {failed.value=true}
  finally {loading.value=false}
})
async function rebuild(){
  working.value=true
  try {
    const result=await api.post(root+'/vectors',{}, {timeout:300000})
    doc.value.vectors=result.data
    ElMessage.success('语义向量已更新')
  } finally {working.value=false}
}
</script>

<style scoped>
.detail{white-space:pre-line}
.notice{color:var(--el-color-warning-dark-2)}
.profile{margin:16px 0;min-height:40px;line-height:1.65;overflow-wrap:anywhere}
.heading,.terms,.refs{display:flex;align-items:center;flex-wrap:wrap;gap:8px}
.heading{margin:8px 0}
.group{display:grid;grid-template-columns:76px minmax(0,1fr);margin:12px 0}
small{color:var(--el-text-color-secondary)}
button:not(.el-button){border:1px solid var(--el-border-color);border-radius:6px;cursor:pointer;background:var(--el-fill-color-light);padding:4px 9px;color:inherit}
button:not(.el-button):hover{color:var(--el-color-primary);border-color:currentColor}
.refs{max-height:200px;overflow:auto}
</style>
