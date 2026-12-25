<template>
  <div class="comic">
    <PageHeading eyebrow="COMIC CONTENT" title="漫画内容理解" description="从对白与画面提取剧情和检索特征，核对证据页后再采纳。">
      <template #actions><el-button @click="refresh">刷新</el-button></template>
    </PageHeading>
    <el-card shadow="never">
      <div class="line">
        <strong>本地模型</strong>
        <el-tag v-for="(label,k) in capabilities" :key="k" :type="(k==='cpu'?workerReady:caps[k]?.available) ? 'success' : 'info'"
                :title="caps[k]?.version">{{ label }} · {{ (k==='cpu'?workerReady:caps[k]?.available) ? '可用' : '未就绪' }}</el-tag>
      </div>
      <el-alert v-if="!ready" type="warning" :closable="false" title="请确认本地摘要模型和所选版本的识别服务已就绪。" />
      <div class="line">
        <el-radio-group v-model="algorithm" @change="switchAlgorithm" aria-label="理解算法">
          <el-radio-button :value="1">V1</el-radio-button>
          <el-radio-button :value="2">V2 版面与剧情</el-radio-button>
          <el-radio-button :value="3">V3 结构化元数据</el-radio-button>
          <el-radio-button :value="4">V4 页面分类与证据</el-radio-button>
        </el-radio-group>
        <el-radio-group v-model="mode">
          <el-radio-button value="FAST">快速抽样</el-radio-button>
          <el-radio-button value="STANDARD">标准</el-radio-button>
          <el-radio-button value="DEEP">深度分析</el-radio-button>
        </el-radio-group>
        <el-select v-model="lang" style="width:150px" aria-label="文字语言">
          <el-option v-for="(label,k) in languages" :key="k" :value="k" :label="label"/>
        </el-select>
        <el-select v-if="algorithm>=2" v-model="orientation" style="width:150px" aria-label="文字排版">
          <el-option v-for="(name,key) in orientations" :key="key" :label="name" :value="key"/>
        </el-select>
        <el-select v-model="direction" style="width:140px" aria-label="阅读方向">
          <el-option v-if="algorithm>=2" label="自动阅读顺序" value="auto"/>
          <el-option label="从右向左" value="rtl"/><el-option label="从左向右" value="ltr"/>
        </el-select>
        <el-select v-model="promptVersion" style="width:190px" aria-label="提示词版本" placeholder="提示词版本"
                   :disabled="!promptVersions.length" @change="promptTouched = true">
          <el-option v-for="item in promptVersions" :key="item.version" :value="item.version"
                     :label="'提示词 v' + item.version + (item.active ? '（当前）' : '')"/>
        </el-select>
      </div>
      <el-alert v-if="algorithm===4" :closable="false" :type="caps.pageStream?.available?'info':'warning'"
        :title="caps.pageStream?.available ? 'CoSMo 提供分类线索。可疑页面结合本地视觉复核，依据不足时保留待核对。' : 'CoSMo 暂不可用，仍可比对模板并保存原页证据。'"/>
      <el-alert v-if="algorithm>=3" :closable="false" :type="profileReady?'info':'warning'"
        :title="!profileReady ? '需升级内网 Image AI 以支持 V3 内容净化' :
          caps.semantic?.available ? '提取分段事件、人物关系和语义向量。采纳后可供检索。' :
          '语义模型未就绪。保留结构化特征与分段文本，可稍后补算向量。'"/>
      <small v-if="algorithm>=2 && workerReady">{{ caps.cpu.acceleratorConfigured ? '优先使用内网 GPU 进行分镜与识别，故障时自动切回 CPU' : '本机 CPU · CTD + MangaLens + PP-OCRv6 Medium' }}</small>
      <el-alert v-if="algorithm>=2 && (!workerReady || !caps.auditVersion)" type="warning" :closable="false"
                :title="[!workerReady && '请启动新版漫画版面识别服务', !caps.auditVersion && '当前服务无法复核剧情'].filter(Boolean).join(' · ')"/>
      <p>{{ hints[mode] }}</p>
      <p class="prompt-note">每次提交会固定所选提示词版本；<router-link to="/ai-settings">在 AI 设置中管理版本</router-link>。</p>
      <div class="line">
        <el-input v-model="input" clearable placeholder="输入 GID，多个用逗号或空格分隔" style="max-width:380px"/>
        <el-button type="primary" :disabled="!ready || busy" @click="submit()">生成草稿</el-button>
        <el-input-number v-model="count" :min="1" :max="500" :precision="0" aria-label="补全数量"/>
        <el-button :disabled="!ready || busy" @click="submit(null,true)">补全历史库存</el-button>
      </div>
    </el-card>
    <el-card shadow="never">
      <div class="line">
        <strong>分析任务</strong>
        <el-input clearable v-model="filter" placeholder="按 GID 查找" style="max-width:190px" @clear="search" @keyup.enter="search"/>
        <el-button @click="search">查询</el-button>
        <el-button :disabled="!page" @click="page--;load()">上一页</el-button>
        <span>{{ page+1 }}</span>
        <el-button :disabled="rows.length<=20" @click="page++;load()">下一页</el-button>
      </div>
      <el-table :data="rows.slice(0,20)" row-key="gid" empty-text="还没有任务，可以先选择一本试跑">
        <el-table-column label="漫画" min-width="205" show-overflow-tooltip>
          <template #default="{row}">{{ row.title }}<p>GID {{ row.gid }} · V{{ row.algorithm_version }} · {{ row.mode }} · {{ row.lang }} · 提示词 v{{ row.prompt_version }}</p></template>
        </el-table-column>
        <el-table-column label="分析进度" min-width="195">
          <template #default="{row}"><el-tag :type="tone(row.status)">{{ state(row.status) }}</el-tag> {{ progress(row) }}
            <p v-if="row.last_error">{{ row.last_error }}</p></template>
        </el-table-column>
        <el-table-column label="简介来源" width="128">
          <template #default="{row}">{{ row.source || '—' }}
            <div v-if="row.quality"><el-tag :type="parse(row.quality).requiresReview?'warning':'success'">
              {{ parse(row.quality).requiresReview?'需复核':'已评估' }} · {{ parse(row.quality).score ?? '未评分' }}
            </el-tag></div><p v-if="row.duration_ms">{{ (row.duration_ms/1000).toFixed(1) }} 秒</p></template>
        </el-table-column>
        <el-table-column label="写回状态" min-width="165">
          <template #default="{row}">
            <div v-for="(label,k) in targets" :key="k">{{ label }} · {{ state(row[k+'_status']) }}
              <el-button v-if="['FAILED','LOCKED','CONFLICT'].includes(row[k+'_status'])" link type="primary" @click="retrySync(row,k)">重试</el-button>
            </div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{row}">
            <el-button link type="primary" @click="show(row)">{{ row.status==='DRAFT' ? '审核' : '详情' }}</el-button>
            <el-button v-if="row.status==='FAILED' && Number(row.algorithm_version)>=3" link type="primary"
                       :disabled="busy || !workerReady || !profileReady || !caps.llm?.available" @click="resume(row)">继续生成</el-button>
            <el-button v-if="['REVIEW','FAILED','DRAFT','REVOKED'].includes(row.status)" link :disabled="!ready||busy" @click="submit(row)">重新分析</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-card>
    <el-drawer v-model="open" title="核对正文简介" size="min(950px, 96vw)" destroy-on-close @closed="clearPreview">
      <template v-if="book">
        <h3>{{ book.title }}</h3>
        <p>GID {{ book.gid }} · {{ state(book.status) }} {{ progress(book) }} · 提示词 v{{ book.prompt_version }}</p>
        <el-alert v-if="book.last_error" :title="book.last_error" type="warning" :closable="false"/>
        <p v-if="failed.length">未完整分析的页码 {{ failed.join('、') }}</p>
        <p v-if="book.models">模型版本 {{ Object.entries(parse(book.models)).filter(([,m])=>m?.available).map(([k,m])=>k+' '+m.version).join(' · ') }}</p>
        <h4>数据库当前简介 · {{ ({SUMMARY:'标题标签推测',MANUAL:'人工编辑',COMIC_CONTENT_UNDERSTANDING:'正文分析'})[book.summary_source] || '来源未记录' }}</h4><div>{{ book.existing_summary || '暂无简介' }}</div>
        <ComicEvidencePanel v-if="open" ref="panel" :book="book" :quality="quality" :key="book.run_id"
                            @queued="open=false;load()" />
        <template v-if="draft">
          <ComicProfilePanel v-if="book.algorithm_version>=3" :key="book.run_id" :book="book" @locate="n=>panel?.select(n)" />
          <h4>无剧透简介草稿 · {{ draft.contentType }} {{ draft.language }}</h4>
          <el-input type="textarea" v-model="summary" :rows="5" maxlength="1000" show-word-limit :readonly="book.status!=='DRAFT'"/>
          <div class="line"><el-tag v-for="tag in draft.themes" :key="tag">{{ tag }}</el-tag></div>
          <strong>证据页</strong>
          <div class="line"><el-button v-for="n in draft.evidencePages" :key="n" :loading="loadingPage===n" @click="book.algorithm_version>=2 ? panel?.select(n) : preview(n)">第 {{ n }} 页</el-button></div>
          <img v-if="image" :src="image" alt="正文证据页" style="max-width:100%"/>
          <el-collapse>
            <el-collapse-item title="完整剧情与人物关系（包含剧透）">
              <div>{{ draft.plot }}</div><p v-for="k in ['characters','relationships','locations','uncertain']" :key="k">{{ draft[k]?.join(' · ') }}</p>
            </el-collapse-item>
          </el-collapse>
        </template>
        <p v-if="book.timing">耗时（毫秒） {{ book.timing }}</p>
        <template v-if="book.status==='DRAFT'">
          <h4>采纳后写入数据库，可选同步目标</h4>
          <el-checkbox v-model="archive">CBZ 中的 ComicInfo.xml</el-checkbox>
          <el-checkbox v-model="komga">Komga（跳过已锁定简介）</el-checkbox>
          <p>目标已有其他简介时停止覆盖。同步不修改标签。</p>
          <div v-if="quality?.requiresReview"><el-checkbox v-model="reviewed">已核对原页、人物关系及提示的风险</el-checkbox></div>
          <el-button type="primary" :loading="busy" :disabled="!summary.trim() || (quality?.requiresReview && !reviewed)" @click="decide(false)">{{ book.algorithm_version>=3?'采纳简介与元数据':'采纳简介' }}</el-button>
        </template>
        <el-button v-if="book.status==='ACCEPTED'" type="warning" plain :loading="busy" @click="decide(true)">撤回并恢复原简介</el-button>
      </template>
    </el-drawer>
  </div>
</template>

<script setup>
import { ref, computed, onMounted, onBeforeUnmount } from 'vue'
import { ElMessage, ElMessageBox } from 'element-plus'
import api from '../../api'
import PageHeading from '../../shared/components/PageHeading.vue'
import ComicEvidencePanel from './ComicEvidencePanel.vue'
import ComicProfilePanel from './ComicProfilePanel.vue'
import { listPromptVersions } from './api'
const root='/comic-content'
const rows=ref([]), page=ref(0), input=ref(''), filter=ref(''), gid=ref(0), count=ref(10)
const mode=ref('FAST'), lang=ref('auto'), direction=ref('auto'), busy=ref(false), caps=ref({})
const promptVersions=ref([]), promptVersion=ref(null), activePromptVersion=ref(null), promptTouched=ref(false)
const open=ref(false), book=ref(null), draft=ref(null), failed=ref([]), summary=ref('')
const archive=ref(false), komga=ref(false), image=ref(''), loadingPage=ref(0)
const panel=ref(null), algorithm=ref(2), orientation=ref('auto'), reviewed=ref(false)
const quality=computed(()=>parse(book.value?.quality))
const orientations={auto:'自动排版',mixed:'横竖混排',vertical:'仅竖排',horizontal:'仅横排'}
function switchAlgorithm(){
  direction.value=algorithm.value>=2?'auto':'rtl'
  orientation.value='auto'
  lang.value=lang.value.replace('-vert','')
}
const capabilities={cpu:'版面识别',ocr:'V1 OCR',vlm:'画面',llm:'摘要',semantic:'语义向量',pageStream:'CoSMo'}
const targets={archive:'归档',komga:'Komga'}
const languages=computed(()=>algorithm.value>=2 ? {auto:'自动语言',ja:'日文',zh:'中文',en:'英文'} : {auto:'中日英混合',ja:'日文', 'ja-vert':'日文竖排',zh:'中文','zh-vert':'中文竖排',en:'英文'})
const hints={FAST:'均匀抽取最多 24 页，适合先试跑。',STANDARD:'逐页提取对白，选取少量关键画面。',DEEP:'逐页提取对白，结合分镜顺序和更多关键画面。'}
const workerReady=computed(()=>caps.value.cpu?.available && caps.value.cpu.stack>=2)
const profileReady=computed(()=>caps.value.profileVersion==='comic-v3.1' && caps.value.qualityVersion==='narrative-3' && !!caps.value.auditVersion)
const ready=computed(()=>caps.value.llm?.available && (algorithm.value<3 || profileReady.value) && (algorithm.value>=2 ? workerReady.value : caps.value.ocr?.available || caps.value.vlm?.available))
const state=k=>({QUEUED:'排队',STARTING:'启动中',RUNNING:'处理中',DRAFT:'待审核',ACCEPTED:'已采纳',REVOKED:'已撤回',FAILED:'失败',REVIEW:'待确认',OFF:'未同步',PENDING:'待同步',DONE:'已同步',LOCKED:'已锁定',CONFLICT:'内容冲突'})[k] || k
const stages={PREPARE:'准备中',PAGES:'页面取证',TEMPLATES:'跨作品模板比对',ROLES:'页面分类对照',EVIDENCE:'保存原页证据',CLEAN:'净化与画面识别',CHAPTERS:'分段剧情',VERIFY:'逐条核验',MERGE:'合并分段',FINAL:'整本简介',AUDIT:'语义核对',FEATURES:'结构化特征',VECTORS:'语义向量',SAVE:'保存草稿'}
function progress(row){
  const pages=row.total ? '页面 '+row.processed+' / '+row.total : ''
  const stage=stages[row.stage]
  if(!stage) return pages
  const count=row.stage_total>1 ? ' '+row.stage_done+' / '+row.stage_total : ''
  const retry=row.stage_attempt>1 ? '（第 '+row.stage_attempt+' 次尝试）' : ''
  return stage+count+retry
}
const tone=k=>k==='FAILED'?'danger':k==='DRAFT'?'warning':k==='ACCEPTED'?'success':'info'
const parse=v=>typeof v==='string'?JSON.parse(v):v
let timer, sequence=0, previewSeq=0
async function load(){
  const seq=++sequence
  const r=await api.get(root+'/jobs',{params:{page:page.value,gid:gid.value}})
  if(seq===sequence) rows.value=r.data
}
function applyPromptOverview(data){
  promptVersions.value=Array.isArray(data.versions)?data.versions:[]
  activePromptVersion.value=data.active ?? promptVersions.value.find(item=>item.active)?.version ?? null
  const stillExists=promptVersions.value.some(item=>item.version===promptVersion.value)
  if(!promptTouched.value || !stillExists){
    promptVersion.value=activePromptVersion.value
    promptTouched.value=false
  }
}
async function refresh(){
  await load()
  const [capResult,promptResult]=await Promise.allSettled([
    api.get(root+'/capabilities'),
    listPromptVersions(),
  ])
  if(capResult.status==='fulfilled') caps.value=capResult.value.data||{}
  if(promptResult.status==='fulfilled') applyPromptOverview(promptResult.value.data||{})
}
function search(){
  const value=Number(filter.value)
  if(!Number.isSafeInteger(value)||value<0) return ElMessage.warning('请输入有效 GID')
  gid.value=value; page.value=0; load()
}
async function resume(row){
  await ElMessageBox.confirm('按原任务的 '+row.mode+' 模式和提示词 v'+row.prompt_version+' 继续生成。复用匹配的页面与分段，补算缺失或变化的证据。','继续生成 V'+row.algorithm_version)
  busy.value=true
  try{
    await api.post(root+'/'+row.gid+'/runs/'+row.run_id+'/resume')
    ElMessage.success('已按原参数加入队列')
    await load()
  }finally{busy.value=false}
}
async function submit(row=null,history=false){
  const gids=history?[]:row?[row.gid]:[...new Set(input.value.trim().split(/[,，\s]+/).map(Number))]
  if(gids.length>100 || gids.some(id=>!Number.isSafeInteger(id)||id<=0)) return ElMessage.warning('请输入 1–100 个有效 GID')
  if(history || row) await ElMessageBox.confirm(history?'将按 GID 顺序补全最多 '+count.value+' 本尚无任务的归档。':'按当前选择的 V'+algorithm.value+' 重新分析，旧草稿保留在历史记录中。','确认分析')
  busy.value=true
  try{
    const r=await api.post(root+'/jobs',{gids,algorithm:algorithm.value,orientation:orientation.value,history:history?count.value:null,mode:mode.value,lang:lang.value,direction:direction.value,retry:!!row,promptVersion:promptVersion.value ?? activePromptVersion.value})
    ElMessage.success('已提交 '+r.data+' 本，已存在或不可用的任务会跳过')
    page.value=0;gid.value=0;filter.value='';await load()
  }finally{busy.value=false}
}
function show(row){
  reviewed.value=false;book.value=row;draft.value=parse(row.draft);summary.value=draft.value?.summary||''
  failed.value=parse(row.failures)||[];archive.value=false;komga.value=false;open.value=true
}
function clearPreview(){
  previewSeq++;loadingPage.value=0
  if(image.value) URL.revokeObjectURL(image.value)
  image.value=''
}
async function preview(n){
  clearPreview()
  const seq=previewSeq
  loadingPage.value=n
  try{
    const r=await api.get(root+'/'+book.value.gid+'/preview/'+n,{responseType:'blob',timeout:180000})
    if(seq===previewSeq) image.value=URL.createObjectURL(r.data)
  }finally{if(seq===previewSeq) loadingPage.value=0}
}
async function decide(undo){
  const v3=book.value.algorithm_version>=3
  const message=undo
    ? '恢复采纳前的简介，并向已同步的目标提交恢复任务。'+(v3?'同时撤回检索元数据。':'')
    : '确认用当前编辑内容更新数据库简介？'+(v3?'采纳后，含剧透的结构化数据将可供检索。归档和 Komga 只同步简介。':'')
  await ElMessageBox.confirm(message,'确认写入')
  busy.value=true
  try{
    await api.post(root+'/'+book.value.gid+(undo?'/revoke':'/accept'),{runId:book.value.run_id,reviewed:reviewed.value,summary:summary.value,archive:archive.value,komga:komga.value})
    open.value=false;await load()
  }finally{busy.value=false}
}
async function retrySync(row,k){
  await api.post(root+'/'+row.gid+'/sync/'+k)
  await load()
}
onMounted(()=>{ refresh();timer=setInterval(()=>{ if(!open.value && !document.hidden) load().catch(()=>{}) },12000) })
onBeforeUnmount(()=>{ clearInterval(timer);clearPreview() })
</script>

<style scoped>
.comic {display:grid;gap:16px;min-width:0;grid-template-columns:minmax(0,1fr)}
.line {display:flex;align-items:center;flex-wrap:wrap;gap:10px;margin:12px 0}
.line :deep(.el-button+.el-button){margin-left:0}
.comic p {color:var(--el-text-color-secondary);font-size:13px;overflow-wrap:anywhere;line-height:1.6}
.prompt-note a {color:var(--el-color-primary);text-decoration:none;margin-left:4px}
h3,h4{margin:18px 0 10px;overflow-wrap:anywhere}
</style>
