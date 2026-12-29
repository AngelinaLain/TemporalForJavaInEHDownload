const repo = 'AngelinaLain/TemporalForJavaInEHDownload'
export const home = 'https://github.com/' + repo
const base = 'https://api.github.com/repos/' + repo
const pageSize = 20

// Public GitHub requests are deliberately separate from the administrator's JWT client.
async function github(path) {
  const response = await fetch(base + path, {
    credentials: 'omit', referrerPolicy: 'no-referrer', cache: 'no-cache',
    signal: AbortSignal.timeout(20000)
  })
  if ([403, 429].includes(response.status)) throw new Error('GitHub 请求受限，请稍后再试。')
  if (!response.ok) throw new Error('GitHub 请求失败（HTTP ' + response.status + '）')
  return response.json()
}

function revision(sha) {
  if (!/^[a-f0-9]{40}$/.test(sha)) throw new Error('无法确认 GitHub 提交编号。')
  return sha
}

export function version(item, releases) {
  if (releases) {
    const tag = item.tag_name
    return { id: tag, title: item.name || tag, date: item.published_at, preview: item.prerelease,
      notes: item.body?.trim() || '该版本没有填写发布说明。', url: home + '/releases/tag/' + encodeURIComponent(tag) }
  }
  const sha = revision(item.sha)
  const [title, ...lines] = item.commit.message.split('\n')
  return { id: sha.slice(0, 10), sha, title, notes: lines.join('\n').trim(),
    date: item.commit.committer.date, url: home + '/commit/' + sha }
}

export async function versions(releases, page) {
  const endpoint = releases ? '/releases?' : '/commits?sha=main&'
  const rows = await github(endpoint + 'per_page=' + pageSize + '&page=' + page)
  return { more: rows.length === pageSize, items: rows.filter(r => !r.draft).map(r => version(r, releases)) }
}

export async function resolveVersion(item) {
  if (item.sha) return revision(item.sha)
  const result = await github('/commits/' + encodeURIComponent('refs/tags/' + item.id))
  return revision(result.sha)
}
