import test from 'node:test'
import assert from 'node:assert/strict'
import { retryDraft, retryParams, scanPages, shelfBook, tagsOf } from '../src/features/pixiv/novels.js'

test('retry preserves split, merged and single imports independently of chapter metadata', () => {
  const row = { novelId: 42, seriesId: 99, retryCollectionId: 7 }
  const collections = [{ id: 7, name: 'Books' }]
  for (const mode of ['SPLIT', 'MERGED']) {
    const draft = retryDraft({ ...row, retryMode: mode, retrySeriesId: 98 }, collections)
    assert.deepEqual(retryParams(draft), { novelId: 42, seriesId: 98, collectionId: 7, seriesImportMode: mode })
  }
  const single = retryDraft({ ...row, retryMode: 'SINGLE' }, collections)
  assert.deepEqual(retryParams(single), { novelId: 42, seriesId: null, collectionId: 7, seriesImportMode: null })
  const unassigned = retryDraft({ ...row, retryMode: 'SINGLE', retryCollectionId: null }, collections)
  assert.equal(retryParams(unassigned).collectionId, null)
})

test('no implicit merge or collection fallback for old or incomplete failures', () => {
  const row = { novelId: 42, seriesId: 99 }
  const legacy = retryDraft(row, [])
  assert.equal(retryParams(legacy), null)
  legacy.mode = 'SPLIT'
  assert.equal(retryParams(legacy), null)
  legacy.collectionId = 0
  assert.deepEqual(retryParams(legacy), { novelId: 42, seriesId: 99, collectionId: null, seriesImportMode: 'SPLIT' })
  const missing = retryDraft({ ...row, retryMode: 'SPLIT', retrySeriesId: 99, retryCollectionId: 8 }, [])
  assert.equal(missing.missingCollection, true)
  assert.equal(retryParams(missing), null)
  missing.collectionId = 9
  assert.equal(retryParams(missing).collectionId, 9)
  assert.equal(retryParams(retryDraft({ ...row, retryMode: 'MERGED' }, [])), null)
})

test('hydrate both legacy tag JSON and worker tag arrays without losing chapter matches', () => {
  const book = shelfBook({
    key: 'a',
    chapters: [
      { title: '1', seriesTitle: 'Book', matched: false, tags: '["A"]', textLength: 30 },
      { title: '2', tags: ['A', 'B'], matched: true, textLength: 20 }
    ]
  })
  assert.equal(book.title, 'Book')
  assert.equal(book.textLength, 50)
  assert.deepEqual(book.tags, ['A', 'B'])
  assert.ok(book.chapters[1].matched)
  assert.deepEqual(tagsOf('invalid JSON'), [])
})

test('advance empty filtered pages until a match and preserve the next remote cursor', async () => {
  const fetchPage = async ({ offset }) => ({
    data: { novels: offset === 30 ? [{ novel_id: 7 }] : [], has_next: true, next_offset: offset + 30, scanned: 30 }
  })
  const result = await scanPages(fetchPage, {}, 0)
  assert.equal(result.scanned, 60)
  assert.equal(result.rows[0].novel_id, 7)
  assert.equal(result.offset, 60)
  assert.equal(result.hasNext, true)
  const empty = await scanPages(fetchPage, {}, 60)
  assert.equal(empty.pages, 3)
  assert.equal(empty.offset, 150)
  assert.equal(empty.hasNext, true)
})

test('stops on repeated offset and never skips author candidates', async () => {
  const result = await scanPages(async () => ({ data: { novels: [], has_next: true, next_offset: 30 } }), {}, 30)
  assert.equal(result.hasNext, false)
  const users = await scanPages(
    async () => ({ data: { authors: [{ id: '7' }], has_next: true, next_offset: 30 } }),
    {},
    0
  )
  assert.equal(users.pages, 1)
  assert.equal(users.authors[0].id, '7')
})
