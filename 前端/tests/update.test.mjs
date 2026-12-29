import test from 'node:test'
import assert from 'node:assert/strict'
import { currentRelease, newer, releaseCatalog, resolveVersion } from '../src/features/update/github.js'

const sha = 'a'.repeat(40)
const other = 'b'.repeat(40)
const stable = { tag_name: 'v1.0.0', body: '<b>notes</b>', target_commitish: 'main' }
const preview = { tag_name: 'v2.0.0', prerelease: true }

function mockGithub(t, releases, latest, tags) {
  const calls = []
  t.mock.method(globalThis, 'fetch', async (url, options) => {
    calls.push(url)
    assert.equal(options.credentials, 'omit')
    assert.equal(options.headers, undefined)
    if (url.endsWith('/releases/latest')) return latest ? { ok: true, json: async () => latest } : { status: 404 }
    if (url.includes('/releases?')) return { ok: true, json: async () => releases }
    if (url.includes('/tags?')) return { ok: true, json: async () => tags }
    if (url.endsWith('/commits/refs%2Ftags%2Fv1.0.0')) return { ok: true, json: async () => ({ sha }) }
    throw new Error('Unexpected request ' + url)
  })
  return calls
}

test('shows only published releases and maps an annotated tag to the running revision', async t => {
  const calls = mockGithub(t, [preview, { tag_name: 'v3.0.0', draft: true }, stable], stable, [
    { name: 'v1.0.0', commit: { sha } }, { name: 'unreleased', commit: { sha: other } }
  ])
  const { items, latest } = await releaseCatalog()
  assert.deepEqual(items.map(r => r.id), ['v1.0.0'])
  assert.equal(items[0].notes, '<b>notes</b>')
  assert.equal(currentRelease(items, sha), 'v1.0.0')
  assert.equal(currentRelease(items, other), '')
  assert.equal(newer(latest, currentRelease(items, sha)), false)
  assert.equal(newer(latest, currentRelease(items, other)), false)
  assert.equal(calls.some(url => url.includes('/commits')), false)
  assert.equal(await resolveVersion(items[0]), sha)
  await assert.rejects(resolveVersion({ ...items[0], sha: other }), /标签已变化/)
})

test('uses GitHub latest instead of the first row and compares versions numerically', async t => {
  const newest = { tag_name: 'v1.10.0', target_commitish: other }
  mockGithub(t, [stable, newest], newest, [{ name: 'v1.0.0', commit: { sha } }])
  const { items, latest } = await releaseCatalog()
  assert.equal(latest, 'v1.10.0')
  assert.equal(items[0].id, latest)
  assert.equal(newer(latest, currentRelease(items, sha)), true)
  assert.equal(newer(latest, 'v1.9.9'), true)
  assert.equal(newer('v1.0.0', latest), false)
})

test('never falls back to main when there are no stable releases', async t => {
  mockGithub(t, [preview], null, [])
  assert.deepEqual(await releaseCatalog(), { items: [], latest: '' })
})

test('offline version labels apply only to the verified build revision', () => {
  const build = { VITE_RELEASE_SHA: sha, VITE_RELEASE_TAG: 'v1.0.0' }
  assert.equal(currentRelease([], sha, build), 'v1.0.0')
  assert.equal(currentRelease([], other, build), '')
})

test('rate limits never become an empty version catalog', async t => {
  t.mock.method(globalThis, 'fetch', async () => ({ status: 403, ok: false }))
  await assert.rejects(releaseCatalog(), /受限/)
})
