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
        <el-collapse-item v-if="doc.factChecks" :title="'事实核验 · '+doc.factChecks.length+' 条，待核对 '+pending.length+' 条'">
          <p>“有依据”表示本页材料支持该项。点击页码核对原图，候选页不能单独证明断言。</p>
          <el-checkbox v-model="onlyPending">只看存疑和冲突</el-checkbox>
          <el-table :data="onlyPending?pending:doc.factChecks" max-height="420" size="small">
            <el-table-column label="原页" width="62"><template #default="{row}">
              <el-button v-if="row.page" link type="primary" @click="$emit('locate',row.page)">{{ row.page }}</el-button>
              <span v-else>—</span>
            </template></el-table-column>
            <el-table-column label="类别" width="66"><template #default="{row}">{{ kinds[row.kind] || row.kind }}</template></el-table-column>
            <el-table-column label="核验结果" width="95"><template #default="{row}">
              <el-tag size="small" :type="row.verdict==='supported'?'success':row.verdict==='contradicted'?'danger':'warning'">
                {{ verdicts[row.verdict] || '存疑' }}
              </el-tag>
            </template></el-table-column>
            <el-table-column label="断言" prop="claim" min-width="178"/>
            <el-table-column label="方向与依据" min-width="175"><template #default="{row}">
              <div v-if="row.roles">{{ [row.roles.subject,row.roles.predicate,row.roles.target].filter(Boolean).join(' → ') }}</div>
              <b v-if="row.reversed">方向相反</b> {{ row.source }} {{ row.reason }}
            </template></el-table-column>
            <el-table-column label="证据摘录" min-width="168"><template #default="{row}">
              <div v-for="(q,i) in row.citations" :key="i"><el-button link type="primary" @click="$emit('locate',q.page)">第 {{ q.page }} 页</el-button> {{ q.quote }}</div>
              <span v-if="!row.citations?.length">{{ row.quote || '未找到可核实摘录' }}</span>
            </template></el-table-column>
          </el-table>
        </el-collapse-item>
        <el-collapse-item v-if="doc.identities" :title="'人物与事件时间线 · '+doc.identities.length+' 人，'+doc.timeline.length+' 件事件'">
          <div class="heading" v-for="person in doc.identities" :key="person.storyStartPage+'-'+person.name">
            <b>{{ person.name }}</b><span v-if="person.aliases?.length">称呼或别名　{{ person.aliases.join("、") }}</span><small v-if="person.storyStartPage">第 {{ person.storyStartPage }} 页起</small>
            <el-button v-for="n in person.evidencePages" :key="n" link type="primary" @click="$emit('locate',n)">第 {{ n }} 页</el-button>
          </div>
          <div v-for="(event,index) in doc.timeline" :key="index">
            <el-button link type="primary" @click="$emit('locate',event.page)">第 {{ event.page }} 页</el-button> {{ event.action }} <small v-if="event.visualOnly">仅画面线索</small>
          </div>
          <small v-if="!doc.timeline.length">没有通过逐条核验的事件，请检查原页证据。</small>
        </el-collapse-item>
        <el-collapse-item v-if="doc.entityMentions" :title="'原文实体与跨页线索 · '+doc.entityMentions.length+' 处提及，'+doc.visualTracks.length+' 条外观线索'">
          <p>提及姓名不代表本人在场。跨页外观与状态只供比对，不能据此确定身份或因果。</p>
          <div v-for="(m,i) in doc.entityMentions" :key="'mention'+i">
            <el-button link type="primary" @click="$emit('locate',m.page)">第 {{ m.page }} 页</el-button>
            {{ kinds[m.kind] }} · {{ m.value }} {{ m.alias }}
          </div>
          <div v-for="track in doc.visualTracks" :key="track.label" class="heading">
            <b>{{ track.label }}</b>
            <el-button v-for="o in track.observations" :key="o.page" link type="primary" @click="$emit('locate',o.page)">
              第 {{ o.page }} 页 · {{ o.appearance }} {{ o.state }} {{ o.feature }}
            </el-button>
          </div>
          <div v-for="(change,i) in doc.changes" :key="'change'+i" class="heading">
            <b>{{ kinds[change.kind] }} · {{ change.subject }}</b>
            <el-button v-if="change.fromPage" link type="primary" @click="$emit('locate',change.fromPage)">
              第 {{ change.fromPage }} 页 {{ change.before }}
            </el-button> →
            <el-button link type="primary" @click="$emit('locate',change.page)">第 {{ change.page }} 页 {{ change.after }}</el-button>
          </div>
        </el-collapse-item>
        <el-collapse-item v-if="doc.repairs?.length" :title="'成稿修订记录 · '+doc.repairs.length+' 条'">
          <div v-for="(fix,i) in doc.repairs" :key="i">
            <b>{{ labels[fix.field] }} · {{ fix.reason==='conflict'?'原页冲突':'字段重复' }}</b>
            <el-button v-if="fix.page" link type="primary" @click="$emit('locate',fix.page)">第 {{ fix.page }} 页</el-button>
            <div><small>原文　{{ fix.original }}</small></div>
            <p>{{ fix.unresolved?'缺少独立依据，已保留待复核':fix.replacement || '已移除' }}</p>
          </div>
        </el-collapse-item>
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
const onlyPending=ref(false)
const pending=computed(()=>(doc.value?.factChecks||[]).filter(item=>item.verdict!=='supported'))
const kinds={organization:'组织',visual:'状态线索',alias:'别名',term:'术语',character:'人物',location:'地点',statement:'剧情',event:'事件',relationship:'关系'}
const verdicts={supported:'有依据',uncertain:'存疑',contradicted:'冲突'}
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
