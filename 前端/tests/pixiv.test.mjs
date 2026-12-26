import test from 'node:test'
import assert from 'node:assert/strict'
import { scanPages, shelfBook, tagsOf } from '../src/features/pixiv/novels.js'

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
