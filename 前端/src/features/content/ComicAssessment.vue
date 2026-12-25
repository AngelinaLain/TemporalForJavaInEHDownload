<template>
  <section v-if="quality?.qualityVersion==='v4.8'" class="assessment">
    <div class="metrics">
      <span>{{ metric.referenceMode?'人工标注命中':'已核实事件覆盖' }} {{ metric.matchedEvents }}/{{ metric.expectedEvents }}</span>
      <span>引文对应 {{ metric.linked }}/{{ metric.sentences }} 句</span>
      <span>隔离核验 {{ metric.invalidReviews }} 份 · 异常断言 {{ metric.invalidClaims }} 条</span>
    </div>
    <p v-if="metric.disagreement" class="notice">核验模型意见不一致，请核对原页。</p>
    <div v-if="quality.score!=null" class="metrics">
      <span v-for="(label,k) in labels" :key="k">{{ label[0] }} {{ metric.points[k] }}/{{ label[1] }}</span>
    </div>
    <p v-else>当前结果未计分，请查看核验记录与提示。</p>
    <div v-for="(item,i) in metric.referenceResults" :key="i">
      第 {{ item.page }} 页 · {{ references?.[i]?.terms.join('、') }} · {{ item.matched?'已命中':'未命中' }}
    </div>
    <details v-for="(item,index) in quality.reviews" :key="index">
      <summary>
        <strong :class="{notice:!item.valid}">{{ item.valid?(item.modelVersion===quality.audit?.modelVersion?'用于评分':'对照意见'):'已隔离' }}</strong>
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
const metric=computed(()=>props.quality?.independent || {})
const labels={facts:['事实',30],coverage:['事件',20],cast:['人物',20],sequence:['时序与因果',10],metadata:['元数据',10],citations:['引文',5],readability:['可读性',5]}
const verdict={supported:'支持',contradicted:'冲突',uncertain:'存疑',absent:'未涉及'}
const reasons={offTask:'偏离事实核验',inconsistentAudit:'理由与结论矛盾',invalidResponse:'返回格式或模型版本不符',unavailable:'核验不可用'}
</script>

<style scoped>
.assessment{margin:10px 0;padding:10px;border-left:3px solid var(--el-color-primary-light-5);background:var(--el-fill-color-lighter);overflow-wrap:anywhere}
.metrics{display:flex;flex-wrap:wrap;gap:4px 14px;margin:5px 0}
summary{cursor:pointer;margin:6px 0;color:var(--el-color-primary)}
.notice{color:var(--el-color-warning-dark-2)}
pre{max-height:300px;overflow:auto;white-space:pre-wrap}
</style>
