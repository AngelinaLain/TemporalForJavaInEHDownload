<template>
  <section>
    <h4>批量模型评测 · V4.9</h4>
    <p>每行填写画廊 GID 和起始页，用空格分隔，最多 12 组。每组截取 5 页范围内已有的正文证据，跳过排除页。后台逐项执行，优先处理整本分析。离开页面后评测继续，草稿和索引保持不变。</p>
    <p>可在行尾添加人工标准答案。例如 <code>12345 2 | 3 小林+车站 | 6 列车+出发</code> 表示两件关键事件。每件用竖线分隔，同页同一句需命中全部关键词并有依据。标注仅用于计分。</p>
    <div class="line">
      <el-input v-model.trim="label" maxlength="80" placeholder="批次名" style="width:200px"/>
      <el-select v-model="models" multiple :multiple-limit="3" placeholder="选择 2 至 3 个模型" style="flex:1;min-width:235px">
        <el-option v-for="m in node.story.choices" :key="m.id" :value="m.id" :label="m.id"/>
      </el-select>
    </div>
    <div class="line">
      <el-radio-group v-model="mode" aria-label="核验模式">
        <el-radio-button value="full" label="full">完整交叉评测</el-radio-button>
        <el-radio-button value="production" label="production">日常生产流程</el-radio-button>
      </el-radio-group>
      <el-select v-if="mode==='full'" v-model="extraJudge" clearable placeholder="可选独立核验模型" style="flex:1;min-width:220px">
        <el-option v-for="m in node.story.choices" :key="m.id" :value="m.id" :label="m.id"/>
      </el-select>
    </div>
    <el-input v-model="source" type="textarea" :rows="3" placeholder="例如 1552874 16"/>
    <div class="line">
      <el-button type="primary" :disabled="blocked || !source.trim()" @click="submit(false)">保存测试集并评测</el-button>
      <el-button :disabled="blocked || !batch" @click="submit(true)">复用下方固定证据评测</el-button>
    </div>
    <small>复用会沿用历史证据和标注。完整模式由主核验模型、各候选及可选核验模型投票，同一权重的 CPU 和 GPU 预设只计一票。日常模式只用主核验模型，完全匹配的旁白和人工修订可直接验证。评分请结合有效权重查看。</small>
    <div class="line">
      <el-select v-model="id" placeholder="历史批次" style="flex:1;min-width:220px" @change="choose">
        <el-option v-for="b in history" :key="b.id" :value="b.id" :label="b.label+' · '+(b.total-b.pending)+'/'+b.total+' · '+String(b.created).slice(0,16)"/>
      </el-select>
      <el-button :disabled="!offset" @click="move(-50)">上一页</el-button>
      <el-button :disabled="history.length<50" @click="move(50)">下一页</el-button>
      <el-button @click="refresh(true)">刷新</el-button>
    </div>
    <p v-if="error" class="error">{{ error }}</p>
    <template v-if="batch">
      <div class="line">
        <b>主核验预设　{{ current?.judge }}</b>
        <el-button :disabled="!pending" @click="cancel">取消未执行项</el-button>
        <el-button @click="download">导出 JSON</el-button>
      </div>
      <div v-for="a in stats" :key="a.model">
        <b>{{ a.model }}</b>　有效生成 {{ a.valid }}/{{ a.total }} · 参考均分 {{ a.score }}（{{ a.scored }} 份可评分） · 平均耗时 {{ a.time }} 秒 · 人工平均 {{ a.rating }} 星（{{ a.votes }} 份）
      </div>
      <div v-for="(sample,i) in batch.samples" :key="i" class="sample">
        <details>
          <summary>画廊 {{ sample.gid }} · 第 {{ sample.page }} 页起 · 查看原始证据 {{ sample.evidence.fingerprint.slice(0,12) }}</summary>
          <p v-for="part in sample.evidence.parts" :key="part.pages[0]">第 {{ part.pages.join('、') }} 页　{{ part.text }}</p>
        </details>
        <div class="results">
          <article v-for="t in batch.trials.filter(t=>t.sample===i)" :key="t.id">
            <b>{{ t.model }}</b> {{ t.result?.version }}
            <p>{{ states[t.result?.status || t.state] || t.state }}　{{ t.error }}</p>
            <template v-if="t.result">
              <small>{{ t.result.modelVersion }} · 生成 {{ seconds(t.result.generationMs) }} 秒 · 含核验 {{ seconds(t.result.totalMs) }} 秒</small>
              <div class="line">
                <b>{{ t.result.metrics?.score == null ? '未评分' : t.result.metrics.score+' / 100' }}</b>
                <el-tag v-if="t.result.metrics?.selfReview" type="warning">同模型自评</el-tag>
                <el-tag v-if="t.result.possibleRefusal" type="warning">疑似回避</el-tag>
                <el-tag v-for="issue in t.result.issues" :key="issue" type="danger">{{ issues[issue] || issue }}</el-tag>
              </div>
              <small v-if="t.result.metrics?.singlePass">兼容接口仅做单次生成，不参与批量评分。</small>
              <ComicAssessment :quality="t.result.quality" :story="t.result.story" :references="sample.references"/>
              <template v-if="t.result.story">
                <small>事实 {{ verdict[t.result.audit?.facts] || '未核验' }} · 人物 {{ verdict[t.result.audit?.cast] || '未核验' }} · 详述与剧情相似度 {{ t.result.metrics.repeatPercent }}%</small>
                <p v-if="t.result.audit?.valid===false">核验意见已隔离，请查看原始记录。</p>
                <p v-else>{{ t.result.audit?.reason }}</p>
                <h5>简介</h5>{{ t.result.story.summary }}
                <h5>详述</h5>{{ t.result.story.detailedSummary }}
                <h5>剧情</h5>{{ t.result.story.plot }}
                <p>人物与主题　{{ [...(t.result.story.characters||[]),...(t.result.story.themes||[])].join('、') }}</p>
                <p>引用页　{{ t.result.story.evidencePages.join('、') }}</p>
              </template>
              <details><summary>模型原始输出及核验详情</summary><pre>{{ JSON.stringify(t.result,null,2) }}</pre></details>
              <el-rate v-model="edits[t.id].rating" aria-label="人工评分"/>
              <el-input v-model="edits[t.id].note" maxlength="1000" type="textarea" placeholder="人工评价，记录错误及原页依据"/>
              <el-button :disabled="!edits[t.id].rating" @click="save(t)">保存评价</el-button>
              <small v-if="t.reviewed">已保存 {{ t.reviewed }}</small>
            </template>
          </article>
        </div>
      </div>
    </template>
  </section>
</template>

<script setup>
import ComicAssessment from '../../content/ComicAssessment.vue'
import {computed, onMounted, onUnmounted, reactive, ref} from 'vue'
import {listBatches, readBatch, createBatch, stopBatch, rateTrial} from '../api'

const props=defineProps({node:Object,disabled:Boolean})
const mode=ref('full'),extraJudge=ref('')
const source=ref(''),label=ref('模型对照 '+new Date().toLocaleDateString()),models=ref([])
const id=ref(''),history=ref([]),offset=ref(0),batch=ref(null),edits=reactive({})
const error=ref(''),sending=ref(false)
const current=computed(()=>history.value.find(b=>b.id===id.value))
const pending=computed(()=>batch.value?.trials.some(t=>['QUEUED','RUNNING'].includes(t.state)))
const blocked=computed(()=>props.disabled || sending.value || !label.value || models.value.length<2)
const states={RUNNING:'正在生成或核验',CANCELLED:'已取消',QUEUED:'等待执行',FAILED:'失败',ok:'已生成',invalid_json:'格式异常',validation:'内容校验失败',length:'输出截断',refusal:'明确拒答',content_filter:'内容过滤',timeout:'推理超时',unavailable:'模型不可用'}
const issues={quarantined:'核验已隔离',disagreement:'核验有分歧',roleReversal:'人物方向相反',ungroundedCast:'人物缺乏依据',invalidPlace:'地点类别错误',placeholder:'人物占位符',fieldCopy:'字段重复',inconsistentAudit:'核验结论矛盾'}
const verdict={supported:'支持',contradicted:'冲突',uncertain:'存疑',absent:'未涉及'}
const seconds=v=>Number.isFinite(v)?(v/1000).toFixed(1):'—'
function mean(list){
  const nums=list.filter(Number.isFinite)
  return nums.length?(nums.reduce((a,b)=>a+b,0)/nums.length).toFixed(1):'—'
}
const stats=computed(()=>{
  const trials=batch.value?.trials || []
  return Array.from(new Set(trials.map(t=>t.model)),model=>{
    const items=trials.filter(t=>t.model===model)
    const votes=items.map(t=>t.rating).filter(Boolean)
    return {model,total:items.length,scored:items.filter(t=>Number.isFinite(t.result?.metrics?.score)).length,votes:votes.length,rating:mean(votes),
      valid:items.filter(t=>t.result?.story && !t.result.possibleRefusal).length,
      score:mean(items.map(t=>t.result?.metrics?.score)),time:mean(items.map(t=>t.result?.totalMs/1000))}
  })
})

let serial=0,timer
async function refresh(force=false){
  const key=++serial
  try {
    const rows=(await listBatches(offset.value)).data
    if(key!==serial) return
    history.value=rows
    if(!id.value) id.value=rows[0]?.id || ''
    if(!id.value || (!force && batch.value && pending.value && current.value?.pending===batch.value.trials.filter(t=>['QUEUED','RUNNING'].includes(t.state)).length && batch.value.trials.some(t=>t.state==='RUNNING'))) return
    const data=(await readBatch(id.value)).data
    if(key!==serial) return
    for(const t of data.trials) edits[t.id]??={rating:t.rating,note:t.note||''}
    batch.value=data
  } catch(e){ if(key===serial) error.value=e.message }
}
function choose(){ batch.value=null;error.value='';refresh(true) }
function move(step){ offset.value+=step;id.value='';choose() }
async function submit(reuse){
  const targets=[]
  if(!reuse) for(const line of source.value.trim().split(/\r?\n/)){
    const [head,...annotations]=line.split('|').map(x=>x.trim())
    const match=head.match(/^([1-9]\d{0,17})[\s,，]+([1-9]\d{0,5})$/)
    if(!match){error.value='请每行输入一组正整数 GID 和起始页';return}
    const references=[]
    for(const annotation of annotations){
      const parts=annotation.match(/^([1-9]\d{0,5})\s+(.+)$/)
      if(!parts){error.value='标注格式为「页码 关键词+关键词」，用竖线分隔事件';return}
      references.push({page:Number(parts[1]),terms:parts[2].split('+').map(s=>s.trim())})
    }
    targets.push({gid:match[1],page:Number(match[2]),references})
  }
  error.value='';sending.value=true
  try {
    const res=await createBatch({mode:mode.value,extraJudge:mode.value==='full'?extraJudge.value:null,label:label.value,models:models.value,targets,reuse:reuse?id.value:null})
    offset.value=0;id.value=res.data;choose()
  } catch(e){error.value=e.message}
  finally {sending.value=false}
}
async function save(t){
  error.value=''
  try{await rateTrial(id.value,t.id,edits[t.id]);await refresh(true)}
  catch(e){error.value=e.message}
}
async function cancel(){
  error.value=''
  try{await stopBatch(id.value);await refresh(true)}
  catch(e){error.value=e.message}
}
function download(){
  const url=URL.createObjectURL(new Blob([JSON.stringify({...current.value,...batch.value},null,2)],{type:'application/json'}))
  const a=document.createElement('a')
  a.href=url;a.download='comic-evaluation-'+id.value+'.json';a.click()
  setTimeout(()=>URL.revokeObjectURL(url),1000)
}
onMounted(()=>{refresh(true);timer=setInterval(()=>{if(pending.value) refresh()},8000)})
onUnmounted(()=>{serial++;clearInterval(timer)})
</script>

<style scoped>
section{overflow-wrap:anywhere}
.line{display:flex;flex-wrap:wrap;gap:10px;margin:12px 0;align-items:center}
.results{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(290px,100%),1fr));gap:12px;margin:10px 0}
article{min-width:0;border:1px solid var(--el-border-color);border-radius:8px;padding:14px;line-height:1.65}
.sample{border-top:1px solid var(--el-border-color);padding-top:12px;margin-top:16px}
summary{cursor:pointer;color:var(--el-color-primary)}
pre,details p{white-space:pre-wrap;max-height:300px;overflow:auto}
small{color:var(--el-text-color-secondary)}
h5{margin:10px 0 3px}
.error{color:var(--el-color-danger)}
</style>
