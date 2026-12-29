import test from 'node:test'
import assert from 'node:assert/strict'
import { versions, resolveVersion, version } from '../src/features/update/github.js'

const sha = 'a'.repeat(40)
test('main commit retains full notes and submitted revision', async () => {
  const item = version({ sha, commit: { message: 'title\n\nfirst\nsecond', committer: { date: 'now' } } }, false)
  assert.equal(item.title, 'title')
  assert.equal(item.notes, 'first\nsecond')
  assert.equal(await resolveVersion(item), sha)
  assert.throws(() => version({ sha: 'main' }, false))
})

test('release notes are plain text, tags resolve to immutable commits without the admin client', async (t) => {
  const calls = []
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    calls.push(url)
    assert.equal(options.credentials, 'omit')
    assert.equal(options.headers, undefined)
    return { ok: true, json: async () => url.includes('/releases?')
      ? [{ draft: true }, { tag_name: 'v1', body: '<b>notes</b>', prerelease: true }] : { sha } }
  })
  const result = await versions(true, 2)
  assert.equal(result.items.length, 1)
  assert.equal(result.items[0].notes, '<b>notes</b>')
  assert.equal(result.items[0].preview, true)
  assert.equal(await resolveVersion(result.items[0]), sha)
  assert.match(calls[0], /page=2$/)
  assert.match(calls[1], /refs%2Ftags%2Fv1$/)
})

test('rate limits never become an empty version catalog', async (t) => {
  t.mock.method(globalThis, 'fetch', async () => ({ status: 403, ok: false }))
  await assert.rejects(versions(false, 1), /受限/)
})
