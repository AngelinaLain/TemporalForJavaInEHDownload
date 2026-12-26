<template>
  <section v-if="['v4.8','v4.9'].includes(quality?.qualityVersion)" class="assessment">
    <div class="metrics">
      <span>{{ metric.referenceMode?'人工标注命中':modern?'原文事件线索命中':'已核实事件覆盖' }} {{ metric.expectedEvents?metric.matchedEvents+'/'+metric.expectedEvents:'无样本' }}</span>
      <span>引文对应 {{ metric.linked }}/{{ metric.sentences }} 句</span>
      <span>隔离核验 {{ metric.invalidReviews }} 份 · 异常断言 {{ metric.invalidClaims }} 条</span>
    </div>
    <template v-if="modern">
      <p>{{ metric.assessmentMode==='full'?'完整交叉评测':'日常生产流程' }} · 有效权重 {{ metric.availablePoints }}/100 · 分项得分 {{ metric.earnedPoints }} · 可判定事实 {{ metric.evidenceCoverage==null?'无样本':metric.evidenceCoverage+'%' }}</p>
      <p>支持 {{ metric.backed }} · 明确错误 {{ metric.wrong }} · 未确定 {{ metric.undetermined }} · 事件可判定 {{ metric.measuredEvents }}/{{ metric.expectedEvents }}</p>
      <p>规则直验 {{ metric.localChecks }} · 命中缓存 {{ metric.cacheHits }} · 提交模型 {{ metric.submitted }} 条</p>
      <p v-if="metric.search">检索事件 {{ metric.search.events }} · 术语 {{ metric.search.terms }} · 人物 {{ metric.search.entities }} · 原文称呼召回 {{ metric.search.recall==null?'无样本':metric.search.recall+'%' }}
        <span v-if="metric.search.missing?.length"> · 未命中 {{ metric.search.missing.join('、') }}</span></p>
      <details v-if="quality.audit?.votes"><summary>核验投票 · {{ quality.audit.voters }} 份有效意见</summary>
        <p v-for="(counts,k) in quality.audit.votes" :key="k">{{ voteNames[k] }}　{{ Object.entries(counts).map(([name,n])=>(verdict[name]||name)+' '+n+' 票').join('、') }}</p>
      </details>
      <details v-if="story?.factChecks?.length"><summary>逐条引文和证据页</summary>
        <div v-for="(row,i) in story.factChecks" :key="i">
          <p>{{ verdict[row.verdict] }} · {{ row.claim }}　{{ row.reason }}</p>
          <small v-for="(r,j) in row.citations" :key="j">第 {{ r.page }} 页（{{ r.source }}）{{ r.quote }}　</small>
        </div>
      </details>
    </template>
    <p v-if="metric.disagreement" class="notice">核验模型意见不一致，请核对原页。</p>
    <div v-if="modern || quality.score!=null" class="metrics">
      <span v-for="(label,k) in labels" :key="k">{{ label[0] }} {{ metric.points[k]==null?'不可评估':metric.points[k]+'/'+label[1] }}</span>
    </div>
    <p v-if="quality.score==null">当前结果未计分，请查看核验记录与提示。</p>
    <div v-for="(item,i) in metric.referenceResults" :key="i">
      第 {{ item.page }} 页 · {{ (item.terms||references?.[i]?.terms||[]).join('、') }} · {{ item.status==='uncertain'?'证据不足':item.matched?'已命中':'未命中' }}
    </div>
    <details v-for="(item,index) in quality.reviews" :key="index">
      <summary>
        <strong :class="{notice:!item.valid}">{{ item.valid?(modern?'参与投票':item.modelVersion===quality.audit?.modelVersion?'用于评分':'对照意见'):'已隔离' }}</strong>
        · {{ item.modelVersion }} {{ item.selfReview?'（自评）':'' }}
      </summary>
      <p v-if="!item.valid">{{ item.invalidReasons?.map(k=>reasons[k]||k).join('、') || '缺少有效核验' }}，不计入评分。</p>
      <p v-else>事实 {{ verdict[item.facts] }} · 人物 {{ verdict[item.cast] }} · {{ item.omissions?'有遗漏':'未报告遗漏' }}</p>
      <p>核验模型原话　{{ item.original?.reason || item.reason || '无返回' }}</p>
    </details>
    <details v-if="story?.searchMetadata">
      <summary>清洗结果与检索字段 · 排除 {{ story.excludedEntities?.length || 0 }} 项</summary>
      <p v-for="(e,i) in story.excludedEntities" :key="i">{{ e.value }} · {{ e.reason }}</p>
      <p>原文分级标记　{{ story.contentLabels?.map(x=>x.label+'（第 '+x.page+' 页）').join('、') || '未发现' }} · 不计入事实分</p>
      <pre>{{ JSON.stringify(story.searchMetadata,null,2) }}</pre>
    </details>
    <details v-if="story?.rawAttempts?.length">
      <summary>成稿模型原始输出</summary>
      <pre>{{ JSON.stringify(story.rawAttempts,null,2) }}</pre>
    </details>
  </section>
</template>

<script setup>
import {computed} from 'vue'
const props=defineProps({quality:Object,story:Object,references:Array})
const modern=computed(()=>props.quality?.qualityVersion==='v4.9')
const voteNames={facts:'事实',cast:'人物',noisy:'噪声',omissions:'遗漏',mixedStories:'串篇',sceneOnly:'仅画面'}
const metric=computed(()=>props.quality?.independent || {})
const labels={facts:['事实',30],coverage:['事件',20],cast:['人物',20],sequence:['时序与因果',10],metadata:['元数据',10],citations:['引文',5],readability:['可读性',5]}
const verdict={true:'是',false:'否',supported:'支持',contradicted:'冲突',uncertain:'存疑',absent:'未涉及'}
const reasons={offTask:'偏离事实核验',inconsistentAudit:'理由与结论矛盾',invalidResponse:'返回格式或模型版本不符',unavailable:'核验不可用'}
</script>

<style scoped>
.assessment{margin:10px 0;padding:10px;border-left:3px solid var(--el-color-primary-light-5);background:var(--el-fill-color-lighter);overflow-wrap:anywhere}
.metrics{display:flex;flex-wrap:wrap;gap:4px 14px;margin:5px 0}
summary{cursor:pointer;margin:6px 0;color:var(--el-color-primary)}
.notice{color:var(--el-color-warning-dark-2)}
pre{max-height:300px;overflow:auto;white-space:pre-wrap}
</style>
