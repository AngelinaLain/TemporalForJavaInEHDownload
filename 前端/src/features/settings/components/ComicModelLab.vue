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
    <p v-if="error" class="error">{{ error }}</p>
    <ComicBenchmarks :node="node" :disabled="blocked" />
  </section>
</template>

<script setup>
import { computed, ref } from 'vue'
import ComicBenchmarks from './ComicBenchmarks.vue'
import { uploadComicModel } from '../api'
const props=defineProps({node:Object, disabled:Boolean})
const emit=defineEmits(['busy','installed'])
const file=ref(), resume=ref(), transfer=ref(''), progress=ref(0), error=ref(''), uploading=ref(false), finishing=ref(false)
const blocked=computed(()=>props.disabled || uploading.value)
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
</script>

<style scoped>
section{margin-top:18px;border-top:1px solid var(--el-border-color);overflow-wrap:anywhere}
.line{display:flex;gap:10px;align-items:center;flex-wrap:wrap;margin:12px 0}
.results{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,280px),1fr));gap:14px}
article{border:1px solid var(--el-border-color);padding:14px;border-radius:8px;line-height:1.7}
h4{margin:18px 0 6px}h5{margin:10px 0 2px}
p,small{color:var(--el-text-color-secondary);font-size:13px;line-height:1.7}
</style>
