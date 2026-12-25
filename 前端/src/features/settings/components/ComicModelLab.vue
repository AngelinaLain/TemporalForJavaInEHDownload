<template>
  <section>
    <p v-if="disabled">请先应用或撤销上方设置，再上传或进行对照。</p>
    <template v-if="node.story.uploads">
      <h4>上传本地文本模型</h4>
      <p>选择可信来源的单文件 GGUF，最大 32 GiB。传输中断可重新选择同一文件续传。安装会短暂重载路由，默认模型保持不变。</p>
      <div class="line">
        <input type="file" accept=".gguf" :disabled="blocked" @change="pick" />
        <el-button :disabled="blocked || !file" @click="upload">上传或续传</el-button>
        <el-button v-if="uploading && !finishing" @click="stop=true">暂停</el-button>
        <el-button v-if="resume" :disabled="blocked" @click="discard">丢弃未完成上传</el-button>
      </div>
      <el-progress v-if="uploading" :percentage="progress" />
      <small>{{ transfer }}</small>
    </template>
    <h4>模型质量对照</h4>
    <p>按起始页取连续 5 页内已保存的 V4 正文证据，跳过排除页。各模型使用相同材料、提示词和当前核验模型。只评测这段文本，不影响草稿和搜索索引。</p>
    <div class="line">
      <el-input v-model.trim="gid" aria-label="画廊编号" placeholder="画廊 GID" :disabled="blocked" style="width:165px"/>
      <span>起始页</span><el-input-number v-model="page" :min="1" :max="100000" :precision="0" :disabled="blocked"/>
      <el-select v-model="selected" multiple :multiple-limit="3" :disabled="blocked" placeholder="选择 2 至 3 个模型" style="flex:1;min-width:240px">
        <el-option v-for="m in node.story.choices" :key="m.id" :value="m.id" :label="m.id"/>
      </el-select>
      <el-button type="primary" :disabled="blocked || !valid" @click="run">开始对照</el-button>
      <el-button v-if="testing" @click="stop=true">本轮后停止</el-button>
      <el-button v-if="rows.length" :disabled="blocked" @click="download">导出 JSON</el-button>
    </div>
    <p v-if="testing">{{ testing }}</p>
    <el-alert v-if="error" type="warning" :title="error" :closable="false"/>
    <template v-if="rows.length">
      <p>画廊 {{ sample.gid }} · 第 {{ rows[0].pages.join('、') }} 页 · 核验模型 {{ rows[0].judge }} · 证据 {{ rows[0].fingerprint.slice(0,12) }}</p>
      <p>参考分由事实、人物、遗漏、串篇与噪声、原页字词重合及复读情况计算。自评可能偏向自身，缺少核验或疑似拒答时不评分。请核对原文后再决定是否启用。</p>
      <div class="results">
        <article v-for="r in rows" :key="r.model">
          <strong>{{ r.model }}</strong>
          <div class="line">
            <el-tag :type="r.metrics?.score==null?'warning':'info'">{{ r.possibleRefusal?'疑似回避':states[r.status] || r.status }}</el-tag>
            <b>{{ r.metrics?.score==null?'未评分':r.metrics.score+' / 100' }}</b>
            <el-tag v-if="r.metrics?.selfReview" type="warning">同模型自评</el-tag>
          </div>
          <div>生成 {{ (r.generationMs/1000).toFixed(1) }} 秒 · 含核验 {{ (r.totalMs/1000).toFixed(1) }} 秒</div>
          <template v-if="r.story">
            <div>字词重合 {{ r.metrics.anchors }}/{{ r.metrics.sentences }} 句 · 详述与剧情相似度 {{ r.metrics.repeatPercent }}%</div>
            <p>事实 {{ verdict[r.audit?.facts] || '未核验' }} · 人物 {{ verdict[r.audit?.cast] || '未核验' }}
              {{ r.audit?.omissions?' · 可能遗漏':'' }} {{ r.audit?.mixedStories?' · 可能串篇':'' }}</p>
            <small>{{ r.audit?.reason }}</small>
            <h5>简介</h5>{{ r.story.summary }}
            <h5>详述</h5>{{ r.story.detailedSummary }}
            <h5>剧情</h5>{{ r.story.plot || '—' }}
            <h5>人物与主题</h5>{{ [...r.story.characters,...r.story.themes].join('、') || '—' }}
            <p>引用页　{{ r.story.evidencePages.join('、') }}</p>
          </template>
        </article>
      </div>
    </template>
  </section>
</template>

<script setup>
import { computed, ref } from 'vue'
import { compareComicModel, uploadComicModel } from '../api'
const props=defineProps({node:Object, disabled:Boolean})
const emit=defineEmits(['busy','installed'])
const states={ok:'已生成',invalid_json:'格式异常',validation:'未通过内容校验',length:'输出截断',refusal:'明确拒答',content_filter:'内容过滤',timeout:'推理超时',unavailable:'模型不可用'}
const verdict={supported:'支持',contradicted:'冲突',uncertain:'存疑',absent:'未涉及'}
const file=ref(), resume=ref(), transfer=ref(''), progress=ref(0), error=ref(''), uploading=ref(false), finishing=ref(false)
const gid=ref(''), page=ref(1), selected=ref([]), testing=ref(''), rows=ref([]), sample=ref({})
const blocked=computed(()=>props.disabled || uploading.value || !!testing.value)
const valid=computed(()=>/^[1-9]\d{0,15}$/.test(gid.value) && page.value && selected.value.length>=2)
const stop=ref(false)
function pick(e){ file.value=e.target.files[0]; transfer.value=''; error.value='' }
async function discard(){
  try { await uploadComicModel({...resume.value,op:'cancel'}); resume.value=null; transfer.value='已取消上传' }
  catch(e){ error.value=e.message }
}
async function upload(){
  const src=file.value
  if(!/^[A-Za-z0-9][A-Za-z0-9._-]{0,85}\.gguf$/.test(src.name) || src.size<1024 || src.size>32*1024**3){
    error.value='文件名须以英文或数字开头，只含英文、数字、点、短横线和下划线，扩展名为 .gguf，最多 32 GiB'
    return
  }
  emit('busy',true); error.value=''; stop.value=false; uploading.value=true; progress.value=0
  try {
    transfer.value='正在本地计算 SHA-256'
    const {createSHA256}=await import('hash-wasm')
    const sha=await createSHA256()
    for(let pos=0;pos<src.size;pos+=4*1024**2){
      if(stop.value){transfer.value='已暂停';return}
      sha.update(new Uint8Array(await src.slice(pos,pos+4*1024**2).arrayBuffer()))
      progress.value=Math.floor(100*pos/src.size)
    }
    const info={name:src.name,size:src.size,sha256:sha.digest()}
    const {offset:start,chunkSize}=(await uploadComicModel({...info,op:'begin'})).data
    resume.value=info
    transfer.value='分片上传中'
    let offset=start
    while(offset<src.size){
      if(stop.value){transfer.value='已暂停，可续传';return}
      progress.value=Math.floor(100*offset/src.size)
      const data=await new Promise((resolve,reject)=>{
        const reader=new FileReader()
        reader.onload=()=>resolve(reader.result.split(',')[1])
        reader.onerror=()=>reject(reader.error)
        reader.readAsDataURL(src.slice(offset,offset+chunkSize))
      })
      const next=(await uploadComicModel({...info,op:'chunk',offset,data})).data.offset
      if(!(next>offset && next<=src.size)) throw new Error('分片响应异常')
      offset=next
    }
    finishing.value=true; transfer.value='正在校验文件并更新模型列表'; progress.value=100
    const result=(await uploadComicModel({...info,op:'finish',offset})).data
    resume.value=null
    transfer.value=(result.installed?'已安装，可在上方选择':'已保存，路由未就绪，请稍后刷新')+' · SHA-256 '+result.sha256
    emit('installed')
  }catch(e){error.value=e.message;transfer.value='上传未确认，请检查模型列表或续传'}
  finally {uploading.value=false;finishing.value=false;emit('busy',false)}
}
async function run(){
  emit('busy',true); stop.value=false; error.value=''; rows.value=[]
  sample.value={gid:gid.value,page:page.value}
  try {
    for(const model of selected.value){
      if(stop.value) break
      testing.value='评测中 · '+model
      const first=rows.value[0]
      const res=await compareComicModel({...sample.value,model,fingerprint:first?.fingerprint,judge:first?.judge})
      rows.value.push(res.data)
    }
  }catch(e){error.value=e.message}
  finally{testing.value='';emit('busy',false)}
}
function download(){
  const url=URL.createObjectURL(new Blob([JSON.stringify({...sample.value,results:rows.value},null,2)],{type:'application/json'}))
  const a=document.createElement('a');a.href=url;a.download='V46-'+sample.value.gid+'-'+sample.value.page+'.json';a.click()
  setTimeout(()=>URL.revokeObjectURL(url),1000)
}
</script>

<style scoped>
section{margin-top:18px;border-top:1px solid var(--el-border-color);overflow-wrap:anywhere}
.line{display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin:12px 0}
.results{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:14px}
article{border:1px solid var(--el-border-color);padding:14px;border-radius:8px;line-height:1.7}
h4{margin:18px 0 6px}h5{margin:10px 0 2px}
p,small{color:var(--el-text-color-secondary);font-size:13px;line-height:1.7}
</style>
