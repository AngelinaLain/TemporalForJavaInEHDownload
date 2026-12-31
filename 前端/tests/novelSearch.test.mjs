import test from 'node:test'
import assert from 'node:assert/strict'
import { fetchNovelPage, subscriptionDraft } from '../src/features/pixiv/novelSearch.js'

test('追加章节时保留总数与系列归属，游标重复时结束分页', async () => {
  const api = {
    lookupSeries: async () => ({
      data: { series_title: '续集', chapters: [{ novel_id: 8 }], next_last_order: 7, has_next: true, total_novels: 12 }
    }),
    importStatus: async (ids, series) => {
      assert.deepEqual(ids, [8])
      assert.deepEqual(series, [42])
      return { data: { mergedSeriesIds: [42] } }
    }
  }
  const request = { mode: 'series', id: 42 }
  const page = await fetchNovelPage(api, request, 7, 7)
  assert.equal(page.append, true)
  assert.equal(page.more, false)
  assert.equal(page.info, '已加载 8 章 / 共 12 章')
  assert.equal(page.items[0].series_id, 42)
  assert.deepEqual(subscriptionDraft(request, '', [8], 1), {
    name: '续集', scope: 'SERIES', seriesId: 42, seriesTitle: '续集', collectionId: 1
  })
})

test('检索订阅保留筛选条件、选中作品与目标合集', () => {
  const request = { mode: 'search', q: { tags: ['绘画'], options: { anyTag: true } } }
  const result = subscriptionDraft(request, '甲'.repeat(122), [9], 3)
  assert.deepEqual(result, {
    ...request.q, name: '甲'.repeat(120), scope: 'SEARCH', selectedNovelIds: [9], collectionId: 3
  })
})
