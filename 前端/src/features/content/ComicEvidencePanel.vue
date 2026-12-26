<template>
  <section v-if="quality" class="audit">
    <div class="bar">
      <strong>语义质量评估</strong>
      <el-tag :type="quality.requiresReview?'warning':'success'">{{ quality.requiresReview?'需人工复核':'未发现明显冲突' }}</el-tag>
      <strong>{{ quality.score==null ? '未评分' : quality.score+' / 100' }}</strong>
    </div>
    <div>原页证据 {{ quality.covered }} / {{ quality.selected }} 页，整本 {{ quality.totalPages }} 页 ·
      {{ quality.events }} 件事件 · {{ quality.blocks }} 个文字区域，存疑 {{ quality.uncertain }}，过滤 {{ quality.ignored }}，人工修订 {{ quality.manual }}</div>
    <div v-if="quality.claims" class="bar">
      <b>事实核验 {{ quality.qualityVersion }}</b>
      <span>有依据 {{ quality.claims.supported }} · 存疑 {{ quality.claims.uncertain }} · 冲突 {{ quality.claims.contradicted }} · 隔离 {{ quality.claims.suppressed }}</span>
      <span v-if="quality.claims.unavailable">其中核验不可用 {{ quality.claims.unavailable }}</span>
    </div>
    <div v-if="quality.independent" class="bar">
      <b>{{ ['v4.8','v4.9'].includes(quality.qualityVersion)?'综合证据评分':'独立规则检查' }} {{ quality.independent.score ?? '未评分' }}</b>
      <span>事件覆盖 {{ quality.independent.eventPages }} / {{ quality.independent.pages }} 页</span>
      <span>成稿有据 {{ quality.independent.backed }} / {{ quality.independent.sentences }} 句</span>
      <span>与原页文字或画面描述有重合 {{ quality.independent.anchors }} 句</span>
      <span>处理冲突 {{ quality.independent.conflicts }} 处 · 字段重复 {{ quality.independent.duplicates }} 处</span>
      <template v-if="['v4.7','v4.8','v4.9'].includes(quality.qualityVersion)">
        <span>方向颠倒 {{ quality.independent.reversed }} · 明确冲突 {{ quality.independent.contradictions }} · 证据不足 {{ quality.independent.insufficient }}</span>
        <span>{{ !quality.audit?'无有效核验':quality.independent.selfReview?'同模型自评':'独立模型核验' }} · 画面依据 {{ quality.independent.visualClaims }} 条</span>
        <span v-if="quality.independent.ceiling!=null">核验评分上限 {{ quality.independent.ceiling }}</span>
      </template>
      <span v-if="!['v4.8','v4.9'].includes(quality.qualityVersion)">模型原评分 {{ quality.independent.modelScore ?? '不可用' }}</span>
    </div>
    <ComicAssessment :quality="quality" :story="parse(book?.draft)" />
    <el-alert v-if="quality.finalFallback" type="warning" :closable="false"
      :title="'整本生成未通过校验（'+quality.fallbackReason+'），请核对草稿及原页，可能包含剧透。'"/>
    <div class="bar" v-if="quality.failedPages?.length">部分取证失败
      <el-button v-for="n in quality.failedPages" :key="n" link type="primary" @click="select(n)">第 {{ n }} 页</el-button>
    </div>
    <details v-if="quality.ocrLayers">
      <summary>OCR 语义分层 · 节拍 {{ quality.ocrLayers.rhythm || 0 }} 处，拟声 {{ quality.ocrLayers.sound || 0 }} 处</summary>
      <div class="bar"><span v-for="(count,key) in quality.ocrLayers" :key="key">{{ semanticNames[key] || key }} {{ count }}</span></div>
      <small>节拍与拟声仅在原页显示。框外和存疑文字供参考，人工修订优先。</small>
    </details>
    <details v-if="quality.purity">
      <summary>内容净化 · 未纳入剧情 {{ quality.purity.excludedPages.length }} 页，过滤 {{ quality.purity.filteredBlocks }} 个文字区域</summary>
      <div>定位二维码 {{ quality.purity.qrBoxes }} 个 · 移除生成内容 {{ quality.purity.filteredItems }} 项 · 质量重写 {{ quality.purity.qualityRetries }} 次</div>
      <div v-if="quality.purity.repaired" class="bar">
        <span>去除重复整句 {{ quality.purity.echoes }} 处</span>
        <span v-for="(count,field) in quality.purity.repaired" :key="field">
          {{ fields[field] || field }}修复 {{ count }} 次
          （重复 {{ quality.purity.issues?.[field+'/loop'] || 0 }}，清理后为空 {{ quality.purity.issues?.[field+'/empty'] || 0 }}）
        </span>
      </div>
      <div v-if="quality.purity.excludedPages.length">未纳入剧情
        <el-button v-for="n in quality.purity.excludedPages" :key="n" link type="primary" @click="select(n)">第 {{ n }} 页</el-button>
      </div>
      <div v-if="quality.purity.filteredPages.length">含过滤区域
        <el-button v-for="n in quality.purity.filteredPages" :key="n" link type="primary" @click="select(n)">第 {{ n }} 页</el-button>
      </div>
    </details>
    <p v-if="quality.audit">{{ quality.audit.reason }}</p>
    <div v-if="quality.audit" class="bar">
      <span>事实 {{ verdict[quality.audit.facts] }} · 人物关系 {{ verdict[quality.audit.cast] }}</span>
      <el-button v-for="n in quality.audit.evidencePages" :key="n" link type="primary" @click="select(n)">第 {{ n }} 页</el-button>
    </div>
    <details v-if="quality.checkedPages?.length">
      <summary>送交复核的原页（{{ quality.checkedPages.length }} 页）</summary>
      <el-button v-for="n in quality.checkedPages" :key="n" link type="primary" @click="select(n)">第 {{ n }} 页</el-button>
    </details>
    <details v-if="quality.relationshipChecks?.length">
      <summary>待核对的人物关系（{{ quality.relationshipChecks.length }} 组，包含剧透）</summary>
      <article v-for="(pair,i) in quality.relationshipChecks" :key="i">
        <b>{{ pair.source }} → {{ pair.target }}</b>
        <div v-for="(claim,j) in pair.claims" :key="j">
          {{ claim.relation }}
          <el-button v-for="n in claim.pages" :key="n" link type="primary" @click="select(n)">第 {{ n }} 页</el-button>
        </div>
      </article>
    </details>
    <ul v-if="quality.warnings.length"><li v-for="item in quality.warnings" :key="item">{{ item }}</li></ul>
    <small>有效复核覆盖 {{ quality.checkedPages.length }} 页的摘录。分数用于安排复核顺序，不能代表准确率。仅评估生成时的草稿。</small>
  </section>
  <ComicProfilePanel v-if="chapters.length && Number(book.algorithm_version)>=3 && ['FAILED','REVIEW'].includes(book.status)"
                     :book="book" @locate="select" />
  <el-collapse v-if="chapters.length || history.length || roles.length" class="records">
    <el-collapse-item v-if="roles.length" :title="'V4 页面用途与剧情证据 · '+roles.length+' 页，待核对 '+roles.filter(r=>r.review).length+' 页'">
      <p>CoSMo 仅供参考。附页单存保留原文，不进入剧情。点击页码可核对原图、文字及调整用途。</p>
      <el-checkbox v-model="onlyReview">只看待核对页</el-checkbox>
      <el-table :data="onlyReview?roles.filter(r=>r.review):roles" max-height="360" size="small" row-key="n">
        <el-table-column label="页码" width="68"><template #default="{row}">
          <el-button link type="primary" @click="select(row.n)">{{ row.n }}</el-button>
        </template></el-table-column>
        <el-table-column label="页面用途" min-width="100"><template #default="{row}">{{ categories[row.category] || '旧版记录' }}</template></el-table-column>
        <el-table-column label="V4 处理" min-width="126"><template #default="{row}">
          {{ actionLabel(row) }}{{ row.review?' · 待核对':'' }}
        </template></el-table-column>
        <el-table-column label="原因" min-width="185"><template #default="{row}">
          {{ row.isolation || row.signal || '—' }}{{ row.continuous?' · 邻页连续':'' }}
        </template></el-table-column>
        <el-table-column label="视觉复核" min-width="136"><template #default="{row}">
          {{ row.reviewUnavailable?'不可用':categories[row.visual] || '—' }}
          {{ row.narrative?(' · '+({present:'有剧情',absent:'无剧情',uncertain:'存疑'}[row.narrative] || '存疑')):'' }}
        </template></el-table-column>
        <el-table-column label="CoSMo 对照" min-width="130"><template #default="{row}">
          <span :class="{conflict:row.disagrees}">{{ row.cosmo ? categories[row.cosmo.label]+' '+Math.round(row.cosmo.confidence*100)+'%' : '不可用' }}</span>
        </template></el-table-column>
        <el-table-column label="分类设备" width="95"><template #default="{row}">
          {{ row.device==='cuda'?'GPU':row.device==='cpu'?'CPU':'—' }}{{ row.fallback?' 回退':row.cached?' 缓存':'' }}
        </template></el-table-column>
        <el-table-column label="相似作品 / DINO 确认" min-width="145"><template #default="{row}">{{ row.works }} / {{ row.dino }}</template></el-table-column>
      </el-table>
    </el-collapse-item>
    <el-collapse-item v-if="chapters.length" title="分段剧情与事件证据（包含剧透）">
      <article v-for="{chapter_no,pages:nums,story} in chapters" :key="chapter_no">
        <strong>第 {{ nums[0] }}–{{ nums.at(-1) }} 页</strong> <el-tag v-if="story.fallback" type="warning">分段降级 · {{ story.fallbackReason }} · 原页摘录</el-tag>　{{ story.summary }}
        <div v-for="start in story.storyStarts" :key="'start'+start.page">
          <el-button link type="primary" @click="select(start.page)">第 {{ start.page }} 页</el-button> 分篇线索 · {{ start.cue }}
        </div>
        <div v-for="(event,i) in story.events" :key="i">
          <el-button link type="primary" @click="select(event.page)">第 {{ event.page }} 页</el-button> {{ event.action }}
        </div>
        <div v-for="(facet,i) in story.facets" :key="'facet'+i">
          <el-button link type="primary" @click="select(facet.page)">第 {{ facet.page }} 页</el-button> {{ facet.kind }} · {{ facet.value }}
        </div>
        <div v-for="(link,i) in story.links" :key="'link'+i">
          <el-button link type="primary" @click="select(link.page)">第 {{ link.page }} 页</el-button> {{ link.source }} → {{ link.target }} · {{ link.relation }}
        </div>
        <div>{{ [...(story.characters||[]),...(story.relationships||[])].join(' · ') }}</div>
        <el-button v-for="n in story.evidencePages" :key="n" link type="primary" @click="select(n)">核对第 {{ n }} 页</el-button>
      </article>
    </el-collapse-item>
    <el-collapse-item v-if="history.length" title="之前的分析记录">
      <article v-for="item in history" :key="item.run_id">
        <strong>V{{ item.algorithm_version }} · 提示词 v{{ item.prompt_version }} · {{ item.mode }} · {{ item.created_at }}</strong>
        <div>{{ parse(item.draft)?.summary || '无草稿' }}</div>
        <small v-if="item.quality">语义评分 {{ parse(item.quality).score ?? '未评分' }} · {{ parse(item.quality).warnings.join('，') }}</small>
      </article>
    </el-collapse-item>
  </el-collapse>
  <section ref="viewer" v-if="pages.length">
    <div class="bar">
      <strong>逐页核对</strong>
      <el-select :model-value="current" @change="select" filterable placeholder="选择证据页" style="width:145px">
        <el-option v-for="n in pages" :key="n" :value="n" :label="'第 '+n+' 页'" />
      </el-select>
      <el-button link :disabled="index<=0" @click="select(pages[index-1])">上一页</el-button>
      <el-button link :disabled="index>=pages.length-1" @click="select(pages[index+1])">下一页</el-button>
      <span v-if="loading">读取原页中…</span>
    </div>
    <template v-if="detail">
      <div class="bar">
        <el-checkbox v-for="(label,k) in labels" :key="k" v-model="layers[k]">{{ label }}</el-checkbox>
        <small v-if="detail.backend">{{ detail.backend.toUpperCase() }} · {{ detail.pipeline }}</small>
        <small>{{ detail.direction==='rtl'?'从右向左':'从左向右' }} · {{ detail.elapsedMs }} ms {{ detail.degraded?' · 降级识别':'' }}</small>
      </div>
      <el-alert v-if="detail.unmatchedEdit" type="warning" title="部分历史文字修订无法匹配当前文字位置，请核对原页。" :closable="false"/>
      <div v-if="detail.v4?.category" class="bar">
        <small v-if="detail.pageDecisionRestored && detail.v4.manual">已沿用原图的人工选择</small>
        <small v-if="detail.v4.isolation">{{ detail.v4.isolation }}</small>
        <strong>{{ categories[detail.v4.category] }}</strong>
        <span>{{ actionLabel(roles.find(r=>r.n===current) || detail.v4) }} · {{ detail.v4.signal }}</span>
        <span v-if="detail.v4.cue">规则线索 · {{ categories[detail.v4.cue] }}</span>
      </div>
      <details v-if="detail.v4?.metadataText">
        <summary>附页或角色资料摘录</summary>
        <p style="white-space:pre-wrap">{{ detail.v4.metadataText }}</p>
      </details>
      <el-alert v-if="detail.nonStory && !detail.v4?.category" :title="(detail.excludeReason || '该页被归类为非正文')+'，未纳入剧情。'" :closable="false" />
      <div class="bar" v-if="detail.v4">
        <strong>页面用途</strong>
        <el-radio-group v-model="override" :disabled="!editable" size="small">
          <el-radio-button value="0">自动判断</el-radio-button>
          <el-radio-button value="1">保留整页</el-radio-button>
          <el-radio-button value="-1">排除本页</el-radio-button>
        </el-radio-group>
        <small>需要恢复的文字可在下方勾选。排除后仍保留原页证据。</small>
      </div>
      <div class="bar" v-if="book.algorithm_version===3 && (detail.nonStory || detail.manualInclude || detail.qrBoxes?.length)">
        <span v-if="detail.qrBoxes?.length">二维码 {{ detail.qrBoxes.length }} 个</span>
        <el-checkbox v-model="includePage" :disabled="!editable">保留整页和二维码区域</el-checkbox>
        <small>需要恢复的文字可在下方单独勾选。</small>
      </div>
      <div class="split">
        <div v-if="url" class="canvas">
          <img :src="url" alt="原页与版面识别框" />
          <svg viewBox="0 0 1 1" preserveAspectRatio="none" aria-hidden="true">
            <template v-for="r in detail.regions" :key="r.id">
              <polygon v-if="layers[r.kind]" :class="r.kind" :points="points(r)" vector-effect="non-scaling-stroke"/>
            </template>
            <template v-if="layers.text">
              <polygon v-for="(box,i) in detail.qrBoxes" :key="'qr'+i" class="removed" :points="points({box})" vector-effect="non-scaling-stroke"/>
              <polygon v-for="b in detail.blocks" :key="b.id" :class="b.filterReason?'removed':'text'" :points="points(b)" vector-effect="non-scaling-stroke"/>
            </template>
          </svg>
          <template v-for="b in detail.blocks" :key="b.id">
            <button v-if="layers.text || layers.order" type="button" :title="b.text"
              :class="['box',{selected:b.id===focus}]" :style="rect(b.box)" @click="locate(b)">
              <b v-if="layers.order">{{ b.order }}</b>
            </button>
          </template>
        </div>
        <div class="list">
          <p v-if="!detail.blocks.length">此页没有检测到文字。</p>
          <article v-for="b in detail.blocks" :key="b.id" :ref="el=>lines[b.id]=el" :class="{active:b.id===focus}" @focusin="focus=b.id" @click="focus=b.id">
            <div>#{{ b.order }} · {{ b.orientation==='vertical'?'竖排':b.orientation==='horizontal'?'横排':'方向未知' }}
              · {{ b.kind==='sfx'?'拟声词':(b.bubbleId || '框外') }} · {{ b.engine || 'OCR' }} · {{ b.scoreKind==='heuristic'?'文本估分':'综合分' }} {{ Math.round(100*b.score) }}
              <el-tag size="small" v-if="b.semanticLayer">{{ semanticNames[b.semanticLayer] || b.semanticLayer }}</el-tag>
              <el-tag size="small" v-else-if="b.manual">人工</el-tag>
              <el-tag size="small" v-else-if="!b.accepted || b.review" type="warning">{{ b.accepted?'存疑':'已过滤' }}</el-tag>
            </div>
            <div v-if="b.filterReason || ['rhythm','sound'].includes(b.semanticLayer)" class="bar">
              <small>{{ b.filterReason || "只保留在原页，未送入剧情" }}</small>
              <el-checkbox v-if="editable" v-model="restored[b.id]">恢复正文</el-checkbox>
            </div>
            <el-input type="textarea" autosize v-model="edits[b.id]" :readonly="!editable" maxlength="1000"/>
            <small v-if="b.original!=null || edits[b.id]!==b.text">原文 {{ b.original ?? b.text }}</small>
            <small v-if="b.raw && b.raw!==b.text">初识 {{ b.raw }}</small>
            <small v-if="b.alternatives?.length">备选 {{ b.alternatives.join(' / ') }}</small>
          </article>
        </div>
      </div>
      <details v-if="scene"><summary>关键画面说明</summary>{{ scene.scene }} {{ scene.events?.join(' · ') }}</details>
      <div v-if="editable" class="bar">
        <el-button type="primary" plain :loading="saving" :disabled="!dirty" @click="correct">保存本页修订并重新分析</el-button>
        <small>清空可排除误识别的文字。重新分析保留上一版草稿。</small>
      </div>
    </template>
  </section>
</template>

<script setup>
import ComicAssessment from './ComicAssessment.vue'
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { ElMessageBox, ElMessage } from 'element-plus'
import api from '../../api'
import ComicProfilePanel from './ComicProfilePanel.vue'
const props=defineProps({book:Object,quality:Object})
const emit=defineEmits(['queued'])
const root='/comic-content/'+props.book.gid
const run=root+'/runs/'+props.book.run_id
const pages=ref([]), history=ref([]), chapters=ref([]), detail=ref(null), current=ref(null)
const roles=ref([]), onlyReview=ref(false), override=ref('0')
const categories={mixed:'正文含宣传',silent:'无对白剧情',afterword:'作者后记',characters:'角色介绍',notice:'汉化声明',recruitment:'招募',unknown:'用途存疑',story:'正文',textstory:'文字故事','first-page':'故事首页',advertisement:'广告',credits:'制作信息',cover:'封面',back_cover:'封底',art:'插画',text:'文字页'}
function actionLabel(row){
  if(row.manual) return row.excluded?'人工排除':'人工保留'
  if(row.action==='supplement') return '附页单存'
  if(row.excluded) return '自动排除'
  if(row.included===false || row.included===0) return '保留 · 缺证据'
  return row.action==='clean'?'局部净化':'保留'
}
const manualValue=d=>d?.manualExclude?'-1':d?.manualInclude?'1':'0'
const restored=ref({}), includePage=ref(false)
const edits=ref({}), saving=ref(false), loading=ref(false), focus=ref(''), viewer=ref(null), url=ref('')
const lines={}, labels={panel:'分镜',bubble:'气泡',text:'文字',order:'顺序'}
const semanticNames={dialogue:'对白',narration:'旁白',unplaced:'框外参考',uncertain:'存疑',manual:'人工修订',filtered:'已过滤',rhythm:'节拍',sound:'拟声'}
const fields={summary:'简介或分段',detailedSummary:'详细剧情',plot:'情节',background:'背景',mainConflict:'主要冲突',endingType:'结局',contentType:'类型',language:'语言'}
const verdict={supported:'有依据',contradicted:'有冲突',uncertain:'不确定',absent:'未涉及'}
const layers=ref({panel:true,bubble:true,text:true,order:true})
const index=computed(()=>pages.value.indexOf(current.value))
const editable=computed(()=>detail.value?.evidenceKey && ['DRAFT','REVIEW','FAILED'].includes(props.book.status))
const changes=computed(()=>{
  const out=Object.fromEntries((detail.value?.blocks||[]).filter(b=>restored.value[b.id] || edits.value[b.id]!==b.text).map(b=>[b.id,edits.value[b.id]]))
  if(detail.value?.v4 && override.value!==manualValue(detail.value)) out['@includePage']=override.value
  if(includePage.value!==!!detail.value?.manualInclude) out['@includePage']=includePage.value?'1':'0'
  return out
})
const dirty=computed(()=>Object.keys(changes.value).length>0)
const parse=v=>typeof v==='string'?JSON.parse(v):v
const scene=computed(()=>parse(detail.value?.scene))
function points(r){
  const [x,y,a,b]=r.box
  return (r.polygon?.length ? r.polygon : [[x,y],[a,y],[a,b],[x,b]]).map(p=>p.join(',')).join(' ')
}
const rect=([x,y,r,b])=>({left:x*100+'%',top:y*100+'%',width:(r-x)*100+'%',height:(b-y)*100+'%'})
function locate(b){
  focus.value=b.id
  lines[b.id]?.scrollIntoView({block:'nearest'})
}
let seq=0
function release(){
  if(url.value) URL.revokeObjectURL(url.value)
  url.value=''
}
async function select(n){
  if(!n || saving.value) return
  viewer.value?.scrollIntoView({block:'start'})
  if(current.value===n && detail.value) return
  if(dirty.value) await ElMessageBox.confirm('切换页面会丢失本页未保存的修订。','切换证据页')
  const id=++seq
  current.value=n;detail.value=null;loading.value=true;focus.value=''
  release()
  try{
    const [data,image]=await Promise.all([api.get(run+'/pages/'+n),api.get(root+'/preview/'+n,{responseType:'blob',timeout:180000})])
    if(seq!==id) return
    detail.value=data.data
    restored.value={}
    override.value=manualValue(detail.value)
    includePage.value=!!detail.value.manualInclude
    edits.value=Object.fromEntries(detail.value.blocks.map(b=>[b.id,b.text]))
    url.value=URL.createObjectURL(image.data)
  }finally{if(seq===id) loading.value=false}
}
async function correct(){
  await ElMessageBox.confirm('将用修订后的证据重新生成草稿，当前未采纳的手工简介不会写入。','确认修订')
  saving.value=true
  try{
    await api.post(root+'/corrections',{runId:props.book.run_id,page:current.value,changes:changes.value})
    ElMessage.success('修订已保存，重新分析已排队')
    emit('queued')
  }finally{saving.value=false}
}
onMounted(async()=>{
  const {data}=await api.get(run)
  roles.value=(data.roles||[]).map(r=>({n:r.page_no,included:r.included,...parse(r.assessment)}))
  pages.value=data.pages
  history.value=data.history
  chapters.value=data.chapters.map(c=>({...c,pages:parse(c.pages),story:parse(c.story)}))
})
onBeforeUnmount(()=>{seq++;release()})
defineExpose({select})
</script>

<style scoped>
.conflict{color:var(--el-color-warning-dark-2);font-weight:600}
.audit details{margin:6px 0}.audit summary{cursor:pointer}
section,.records{margin:16px 0;line-height:1.65;overflow-wrap:anywhere}
.audit{background:var(--el-fill-color-light);padding:12px 16px;border-radius:8px}
.bar{display:flex;gap:12px;flex-wrap:wrap;align-items:center;margin:8px 0}
.bar :deep(.el-checkbox),.bar :deep(.el-button){margin:0}
small{display:block;color:var(--el-text-color-secondary)}
.split{display:grid;grid-template-columns:minmax(0,1.4fr) minmax(0,1fr);align-items:start;gap:12px}
.canvas{position:relative}
.canvas img{width:100%;display:block}
.box{position:absolute;box-sizing:border-box;border:0;background:transparent;pointer-events:none;padding:0}
button.box{cursor:pointer;pointer-events:auto}
.canvas svg{position:absolute;inset:0;width:100%;height:100%;pointer-events:none;fill:none;stroke-width:2px}
.panel{stroke:#2387e6}
.bubble{stroke:#029c71;stroke-dasharray:5 3}
.removed{stroke:#bc3542;fill:#bc354222;stroke-dasharray:4 2}
.text{stroke:#f38324;stroke-width:1px}
.selected{outline:3px solid #e23159;background:#ee315625}
.box b{position:absolute;top:0;left:0;color:white;background:#993a04;font:11px/14px sans-serif;padding:0 2px}
.list{max-height:65vh;overflow:auto}
article{padding:8px;border-bottom:1px solid var(--el-border-color)}
article.active{background:var(--el-color-primary-light-9)}
@media(max-width:680px){.split{grid-template-columns:1fr}.list{max-height:40vh}}
</style>
