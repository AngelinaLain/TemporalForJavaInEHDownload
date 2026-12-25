<template>
  <el-card shadow="hover" class="runtime" v-loading="loading">
    <template #header>
      <div class="headline">
        <div><h3>内网 Image AI</h3><p>控制漫画页面分类、视觉特征和本地推理服务。</p></div>
        <el-button :disabled="busy || saving || loading" @click="refresh">刷新状态</el-button>
      </div>
    </template>
    <el-alert v-if="error" :title="error" type="warning" :closable="false" />
    <template v-if="node && form">
      <div class="status">
        <el-tag :type="node.gpuAvailable?'success':'info'">{{ node.backend }}</el-tag>
        <strong>{{ node.gpuName || 'CPU 节点' }}</strong>
        <span v-if="node.memory.gpu_utilization_percent!=null">GPU 负载 {{ node.memory.gpu_utilization_percent }}%</span>
        <span v-if="node.memory.gpu_memory_used_mb!=null">GPU 内存 {{ gib(node.memory.gpu_memory_used_mb) }} / {{ gib(node.memory.gpu_memory_total_mb) }} GiB</span>
      </div>
      <el-form label-position="top" :disabled="busy || saving">
        <section>
          <div class="subhead"><b>CoSMo · V4 页面分类</b>
            <el-tag v-if="!node.pageStream.weightsReady" type="warning">缺少权重</el-tag>
            <el-tag v-else-if="node.config.cosmo.model==='off'" type="info">已停用</el-tag>
            <el-tag v-else :type="node.pageStream.fallbackReason?'warning':'success'">
              {{ node.pageStream.activeDevice ? '实际运行于 '+device(node.pageStream.activeDevice) : '待加载 · '+device(node.pageStream.device) }}
            </el-tag>
          </div>
          <p v-if="node.pageStream.fallbackReason" class="warning">最近 GPU 推理异常 · {{ node.pageStream.fallbackReason }}，请核对运行设备。</p>
          <div class="grid">
            <el-form-item label="分类模型">
              <el-select v-model="form.cosmo.model">
                <el-option label="CoSMo v4 · 图文九分类" value="cosmo-v4" :disabled="!node.pageStream.weightsReady"/>
                <el-option label="关闭分类对照" value="off"/>
              </el-select>
            </el-form-item>
            <el-form-item label="推理设备">
              <el-radio-group v-model="form.cosmo.device" :disabled="off">
                <el-radio-button v-for="d in devices" :key="d.key" :value="d.key" :disabled="d.disabled">{{ d.title }}</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item label="GPU 失败时回退到 CPU">
              <el-switch v-model="form.cosmo.fallback" :disabled="off || form.cosmo.device==='cpu'" />
            </el-form-item>
            <el-form-item label="每批编码页数">
              <el-input-number v-model="form.cosmo.batchSize" :min="1" :max="4" :precision="0" :disabled="off" />
            </el-form-item>
            <el-form-item label="空闲释放时间（秒）">
              <el-input-number v-model="form.cosmo.idleSeconds" :min="15" :max="1800" :step="15" :precision="0" :disabled="off"/>
            </el-form-item>
          </div>
          <p>自动模式优先使用 GPU。分类按需加载，批量越大占用内存越多。已有匹配缓存的页面会复用结果。</p>
        </section>
        <section>
          <div class="subhead"><b>视觉特征 · 去重与识别</b><el-tag type="info">当前 {{ device(node.visualDevice) }}</el-tag></div>
          <div class="grid">
            <el-form-item label="共用设备">
              <el-radio-group v-model="form.visual.device">
                <el-radio-button v-for="d in devices" :key="d.key" :value="d.key" :disabled="d.disabled">{{ d.title }}</el-radio-button>
              </el-radio-group>
            </el-form-item>
            <el-form-item v-for="k in ['dinov2','clip']" :key="k" :label="k==='clip'?'CLIP 语义识别':'DINOv2 去重'">
              <el-select v-model="form.visual[k]">
                <el-option :label="node.visualDefaults[k]" value="default"/>
                <el-option v-for="id in node.visualModels[k]" :key="id" :label="id" :value="id"/>
              </el-select>
            </el-form-item>
          </div>
          <p>这里只列出节点已安装的兼容权重。更换模型或精度会改变向量版本，旧版本与新版本不能混用。</p>
        </section>
        <section v-if="node.story">
          <div class="subhead">
            <b>{{ node.story.split?'漫画理解 V4.6 · 模型分工':'剧情摘要与画面描述 · Qwen3-VL' }}</b>
            <el-tag :type="node.story.loaded?'success':'info'">
              {{ activeStory ? '已载入 · '+modelTitle(activeStory.model)+' · '+storyDevice(activeStory.device) : '按需加载' }}
            </el-tag>
          </div>
          <el-alert v-if="!storyChoices.length" type="warning" :closable="false" title="无法读取本地多模态模型，请检查 llama 服务后刷新。" />
          <template v-else-if="node.story.split">
            <div class="grid">
              <el-form-item v-for="(title,key) in roles" :key="key" :label="title">
                <el-select v-model="form.models[key]" filterable>
                  <el-option value="" :label="key==='verify'?'跟随剧情模型':'部署默认 · '+node.models[key].default" />
                  <el-option v-for="m in storyChoices.filter(x=>key!=='vlm'||x.vision)" :key="m.id"
                    :value="m.id" :label="modelTitle(m.model)+' · '+storyDevice(m.device)+(m.device==='gpu' && m.gpuLayers && +m.gpuLayers<99?' · '+m.gpuLayers+' 层':'')" />
                </el-select>
                <small>已应用　{{ node.story.roles[key] }}</small>
              </el-form-item>
            </div>
            <p>画面取证、剧情生成、事实核验按阶段切换。共享内存节点每次只驻留一个模型，首次加载可能较慢。</p>
          </template>
          <template v-else>
            <div class="grid">
              <el-form-item label="多模态模型">
                <el-select aria-label="剧情模型" :model-value="selectedStory?.model" @change="pickStoryModel">
                  <el-option v-for="name in storyModels" :key="name" :label="modelTitle(name)" :value="name"/>
                </el-select>
              </el-form-item>
              <el-form-item label="剧情模型设备">
                <el-radio-group aria-label="剧情模型设备" :model-value="selectedStory?.device" @change="pickStoryDevice">
                  <el-radio-button v-for="d in ['gpu','cpu']" :key="d" :value="d"
                    :disabled="!storyChoices.some(x=>x.model===selectedStory?.model && x.device===d)">
                    {{ storyDevice(d) }}
                  </el-radio-button>
                </el-radio-group>
              </el-form-item>
            </div>
            <p v-if="!selectedStory" class="warning">原配置已不可用，请重新选择模型。</p>
            <p v-else-if="selectedStory.model.endsWith('Q8_0')">Q8 权重较大，使用核显时会占用更多系统内存。</p>
            <p>文字和图像共用一套模型。切换时先卸载旧模型，再验证新模型，可能需要几十秒。不会更改 CoSMo 的设备。</p>
          </template>
        </section>
        <section>
          <div class="subhead"><b>{{ node.story?'检索服务':'本地模型服务' }}</b></div>
          <div class="grid">
            <el-form-item v-for="(title,k) in otherModels" :key="k" :label="title">
              <el-select v-model="form.models[k]" :disabled="!node.models[k].choices.length && !form.models[k]">
                <el-option :label="node.models[k].default ? '默认 · '+node.models[k].default : '未配置'" value=""/>
                <el-option v-for="id in node.models[k].choices" :key="id" :label="id" :value="id"/>
              </el-select>
              <small v-if="!node.models[k].choices.length && node.models[k].default">暂时无法获取候选模型</small>
              <small v-else-if="!form.models[k] && node.models[k].revision">{{ node.models[k].revision }}</small>
            </el-form-item>
          </div>
          <p>只列出内网服务提供的模型，选择后不会下载权重。</p>
        </section>
      </el-form>
      <div class="actions">
        <el-button :disabled="busy || saving" @click="form=clone(node.defaults)">填入部署默认值</el-button>
        <el-button :disabled="busy || !dirty || saving" @click="form=clone(node.config)">撤销修改</el-button>
        <el-button type="primary" :loading="saving" :disabled="busy || !dirty || !form.cosmo.batchSize || !form.cosmo.idleSeconds" @click="save">应用到内网节点</el-button>
      </div>
      <ComicModelLab v-if="node.story?.split" :node="node" :disabled="dirty || saving"
        @busy="busy=$event" @installed="refresh" />
    </template>
  </el-card>
</template>

<script setup>
import ComicModelLab from './ComicModelLab.vue'
import { computed, onMounted, ref } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import { readImageRuntime, saveImageRuntime } from '../api'

const roles={vlm:'画面描述 · 视觉模型',llm:'剧情与元数据 · 文本模型',verify:'事实与语义复核 · 核验模型'}
const busy=ref(false)
const names={verify:'核验模型',llm:'剧情摘要 · LLM',vlm:'画面描述 · VLM',semantic:'检索向量'}
const node=ref(null), form=ref(null), loading=ref(false), saving=ref(false), error=ref('')
const otherModels=computed(()=>node.value?.story?{semantic:names.semantic}:Object.fromEntries(Object.entries(names).filter(([k])=>node.value?.models[k])))
const storyChoices=computed(()=>node.value?.story?.choices || [])
const storyModels=computed(()=>[...new Set(storyChoices.value.map(item=>item.model))])
const selectedStory=computed(()=>storyChoices.value.find(item=>item.id===(form.value?.models.llm || node.value?.models.llm.default)))
const activeStory=computed(()=>storyChoices.value.find(item=>item.id===node.value?.story?.loaded))
const storyDevice=d=>d==='gpu'?'GPU · '+node.value.story.backend:'CPU'
const modelTitle=name=>name.replace('Qwen3VL-','Qwen3-VL ').replace('-Instruct-', ' Instruct · ')
function chooseStory(item){
  if(!item) return
  form.value.models.llm=item.id
  form.value.models.vlm=item.id
}
function pickStoryModel(model){
  const options=storyChoices.value.filter(item=>item.model===model)
  chooseStory(options.find(item=>item.device===selectedStory.value?.device) || options[0])
}
function pickStoryDevice(device){
  chooseStory(storyChoices.value.find(item=>item.model===selectedStory.value?.model && item.device===device))
}
const clone=value=>JSON.parse(JSON.stringify(value))
const gib=n=>(n/1024).toFixed(1)
const device=value=>value==='cuda'?'GPU':value==='cpu'?'CPU':'未就绪'
const devices=computed(()=>[{key:'auto',title:'自动'},{key:'gpu',title:'GPU',disabled:!node.value?.gpuAvailable},{key:'cpu',title:'CPU'}])
const off=computed(()=>form.value?.cosmo.model==='off')
const dirty=computed(()=>!!node.value && JSON.stringify(form.value)!==JSON.stringify(node.value.config))
function display(data){
  node.value=data
  form.value=clone(data.config)
  error.value=''
}
async function refresh(){
  if(dirty.value && !await ElMessageBox.confirm('刷新会丢弃尚未应用的设置。','刷新运行状态').catch(()=>false)) return
  loading.value=true
  try { display((await readImageRuntime()).data) }
  catch(e){ error.value=e.message || '无法读取内网 Image AI 配置' }
  finally { loading.value=false }
}
async function save(){
  if(!await ElMessageBox.confirm('设置对该节点的所有调用生效。切换模型期间会暂停接收推理请求，验证完成后再保存。','应用推理设置',{confirmButtonText:'应用'}).catch(()=>false)) return
  saving.value=true
  try {
    const result=await saveImageRuntime({revision:node.value.revision,config:form.value})
    display(result.data)
    ElMessage.success('内网节点已保存并应用设置')
  } catch(e){error.value=e.message || '无法确认设置结果，请刷新状态'}
  finally {saving.value=false}
}
onMounted(refresh)
</script>

<style scoped>
.runtime{margin:16px 0}
.headline,.status,.subhead,.actions{display:flex;align-items:center;flex-wrap:wrap;gap:10px}
.headline{justify-content:space-between}
h3,p{margin:0}
p,small,.status span{color:var(--el-text-color-secondary);font-size:13px;line-height:1.65}
.status{margin-bottom:16px}
section{padding:16px 0;border-top:1px solid var(--el-border-color-lighter)}
.subhead{margin-bottom:14px}
.grid{display:grid;grid-template-columns:repeat(auto-fit,minmax(min(100%,240px),1fr));gap:12px 22px;margin-bottom:10px}
.grid :deep(.el-form-item){margin-bottom:0;min-width:0}
.grid :deep(.el-select){width:100%}
small{overflow-wrap:anywhere}
.actions{justify-content:flex-end}
.actions :deep(.el-button){margin:0}
.warning{color:var(--el-color-warning-dark-2)}
</style>
