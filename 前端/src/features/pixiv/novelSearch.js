import { scanPages } from './novels.js'

export const scopes = {
  keyword: 'Pixiv 综合关键词',
  partial_match_for_tags: '标签部分匹配',
  exact_match_for_tags: '标签完全匹配',
  text: '正文'
}

export function description(q) {
  return [
    q.authorId && '作者 #' + q.authorId,
    q.keyword && (q.authorId ? '标题与简介' : scopes[q.searchTarget]) + '「' + q.keyword + '」',
    q.tags.join(q.options.anyTag ? ' 或 ' : ' 且 '),
    q.authorName && '作者名含 ' + q.authorName,
    q.options.excludeTags?.length ? '排除 ' + q.options.excludeTags.join('、') : '',
    { series: '系列章节', single: '单篇' }[q.options.kind],
    q.options.minLength != null || q.options.maxLength != null
      ? (q.options.minLength ?? 0) + ' 至 ' + (q.options.maxLength ?? '不限') + ' 字'
      : '',
    q.options.minBookmarks != null ? '收藏 ≥ ' + q.options.minBookmarks : ''
  ]
    .filter(Boolean)
    .join(' · ')
}

// 系列分页使用章节顺序追加，普通检索与作者检索按页替换。
export async function fetchNovelPage(api, request, offset, loadedCount) {
  let items = [],
    candidates = [],
    more = false,
    next = null,
    title = '',
    info = ''
  const append = request.mode === 'series' && offset != null
  if (request.mode === 'series') {
    const result = (await api.lookupSeries(request.id, offset)).data
    request.title = result.series_title || result.seriesTitle || '系列 #' + request.id
    title = request.title
    items = (result.chapters || []).map((c) => ({ ...c, series_id: request.id }))
    next = result.next_last_order ?? result.nextLastOrder
    more = Boolean(result.has_next ?? result.hasNext) && next != null && next !== offset
    const total = result.total_novels || result.totalNovels
    info =
      '已加载 ' + ((append ? loadedCount : 0) + items.length) + ' 章' + (total ? ' / 共 ' + total + ' 章' : '')
  } else if (request.mode === 'novel') {
    const novel = (await api.lookupNovel(request.id)).data
    if (novel) items = [novel]
    title = '单篇 #' + request.id
  } else {
    const result = await scanPages(api.searchNovels, request.q, offset)
    items = result.rows
    candidates = result.authors
    more = result.hasNext
    next = result.offset
    title = request.mode === 'author' ? '作者候选 · ' + request.q.authorName : description(request.q)
    info = '检查 ' + result.pages + ' 页 · ' + result.scanned + ' 篇中匹配 ' + items.length + ' 篇'
  }
  const seriesIds = [...new Set(items.map((r) => r.series_id).filter(Boolean))]
  const state = items.length
    ? (
        await api.importStatus(
          items.map((r) => r.novel_id),
          seriesIds
        )
      ).data
    : {}
  return { items, candidates, more, next, title, info, append, state }
}

// 系列订阅只跟踪指定系列，普通订阅保留检索条件和已选作品。
export function subscriptionDraft(request, heading, selected, collectionId) {
  const sub = request.mode === 'series'
    ? { name: request.title.slice(0, 120), scope: 'SERIES', seriesId: request.id, seriesTitle: request.title }
    : { ...request.q, name: heading.slice(0, 120), scope: 'SEARCH', selectedNovelIds: selected }
  return { ...sub, collectionId }
}
