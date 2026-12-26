export function parsed(raw, fallback = {}) {
  try {
    return (typeof raw === 'string' ? JSON.parse(raw) : raw) ?? fallback
  } catch {
    return fallback
  }
}

export function tagsOf(raw) {
  const tags = parsed(raw, [])
  return Array.isArray(tags) ? [...new Set(tags.filter((t) => typeof t === 'string' && t.trim()))] : []
}
export const plain = (value) =>
  String(value || '')
    .replace(/<[^>]*>/g, ' ')
    .replace(/&nbsp;/g, ' ')
    .replace(/&amp;/g, '&')
    .trim()
export const dateOnly = (v) => (v ? String(v).slice(0, 10) : '')
export const options = () => ({
  kind: '',
  anyTag: false,
  excludeTags: [],
  minLength: null,
  maxLength: null,
  minBookmarks: null
})
export const statusText = (status) =>
  ({
    IMPORTED: '已入库',
    FAILED: '导入失败',
    DISCOVERED: '已发现',
    FETCHING: '抓取中',
    PACKAGING: '打包中',
    WAITING_KOMGA: '等待索引',
    SUBMITTED: '已提交'
  })[status] || status
export const available = (status) => !status || ['FAILED', 'DISCOVERED'].includes(status)
export const tagLabel = (tag) => [tag.name, tag.alias || tag.translation].filter(Boolean).join(' · ')

export function shelfBook(book) {
  const chapters = book.chapters
  const first = chapters[0]
  const merged = chapters.length > 1
  return {
    ...first,
    key: book.key,
    chapters,
    merged,
    title: merged ? first.seriesTitle || '系列 #' + first.seriesId : first.title,
    tags: [...new Set(chapters.flatMap((c) => tagsOf(c.tags)))],
    collectionNames: [...new Set(chapters.flatMap((c) => c.collectionNames || []))],
    textLength: chapters.reduce((sum, c) => sum + (c.textLength || 0), 0),
    details: parsed(first.details),
    coverUrl: chapters.find((c) => c.coverUrl)?.coverUrl,
    updatedAt: chapters
      .map((c) => c.updatedAt)
      .sort()
      .at(-1)
  }
}

// A short, bounded scan avoids presenting a filtered empty page as the end of Pixiv results.
export async function scanPages(search, query, offset) {
  const found = new Map()
  let pages = 0,
    scanned = 0,
    hasNext = false,
    authors = []
  do {
    const result = (await search({ ...query, offset })).data || {}
    pages++
    authors = result.authors || []
    for (const row of result.novels || []) found.set(row.novel_id, row)
    scanned += result.scanned ?? (result.novels || []).length
    const next = Number(result.next_offset ?? result.nextOffset ?? 0)
    hasNext = Boolean(result.has_next ?? result.hasNext) && next > offset
    offset = next
  } while (hasNext && !found.size && !authors.length && pages < 3)
  return { rows: [...found.values()], authors, pages, scanned, hasNext, offset }
}
