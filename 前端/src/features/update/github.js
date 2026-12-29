const repo = 'AngelinaLain/TemporalForJavaInEHDownload'
export const home = 'https://github.com/' + repo
const base = 'https://api.github.com/repos/' + repo
const digest = /^[a-f0-9]{40}$/

// Public GitHub requests are deliberately separate from the administrator's JWT client.
async function github(path, optional = false) {
  const response = await fetch(base + path, {
    credentials: 'omit', referrerPolicy: 'no-referrer', cache: 'no-cache',
    signal: AbortSignal.timeout(20000)
  })
  if (optional && response.status === 404) return null
  if ([403, 429].includes(response.status)) throw new Error('GitHub 请求受限，请稍后再试。')
  if (!response.ok) throw new Error('GitHub 请求失败（HTTP ' + response.status + '）')
  return response.json()
}

async function allPages(path) {
  const result = []
  for (let page = 1; ; page++) {
    const rows = await github(path + '?per_page=100&page=' + page)
    result.push(...rows)
    if (rows.length < 100) return result
  }
}

const published = (r) => r?.tag_name && !r.draft && !r.prerelease

export async function releaseCatalog() {
  const [rows, latest] = await Promise.all([allPages('/releases'), github('/releases/latest', true)])
  const stable = rows.filter(published)
  if (published(latest) && !stable.some(r => r.tag_name === latest.tag_name)) stable.unshift(latest)
  if (!stable.length) return { items: [], latest: '' }
  // GitHub tags resolve annotated tags to commits. A branch name in target_commitish is never a version.
  const tags = new Map((await allPages('/tags')).map(t => [t.name, t.commit?.sha]))
  const items = stable.map(r => {
    const id = r.tag_name
    const sha = tags.get(id) || r.target_commitish
    return { id, sha: digest.test(sha) ? sha : null, title: r.name || id, date: r.published_at,
      notes: r.body?.trim() || '该版本没有填写发布说明。', url: home + '/releases/tag/' + encodeURIComponent(id) }
  })
  const newest = published(latest) ? latest.tag_name : ''
  items.sort((a, b) => Number(b.id === newest) - Number(a.id === newest) || Date.parse(b.date) - Date.parse(a.date))
  return { items, latest: newest }
}

export function currentRelease(items, revision, build = import.meta.env) {
  if (!revision) return ''
  const release = items.find(item => item.sha === revision || item.id === revision)
  if (release) return release.id
  // An offline installation can supply a verified tag/commit pair at build time.
  return build?.VITE_RELEASE_SHA === revision ? build.VITE_RELEASE_TAG || '' : ''
}

export function newer(candidate, installed) {
  const parts = tag => /^v?(\d+)\.(\d+)\.(\d+)$/.exec(tag)?.slice(1).map(Number)
  const a = parts(candidate), b = parts(installed)
  if (!a || !b) return false
  const i = a.findIndex((value, index) => value !== b[index])
  return i >= 0 && a[i] > b[i]
}

export async function resolveVersion(item) {
  const result = await github('/commits/' + encodeURIComponent('refs/tags/' + item.id))
  if (!digest.test(result.sha) || (item.sha && item.sha !== result.sha))
    throw new Error('发布标签已变化，请重新检查更新。')
  return result.sha
}
