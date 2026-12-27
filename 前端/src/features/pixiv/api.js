import api from '../../api'

const root = '/pixiv'
export const illustrationReport = params => api.get(root + '/illustrations', { params, silent: true })
export const controlIllustrations = (id, action) => api.post(root + '/illustrations/' + id + '/' + action)
export const startIllustrations = payload => api.post(root + '/illustrations', payload)
export const readProgress = id => api.get(root + '/shelf/' + id + '/progress', { silent: true })
export const searchShelf = filters => api.post(root + '/shelf', filters)
export const listTags = params => api.get(root + '/tags', { params })
export const updateTag = tag => api.put(root + '/tags', tag)
export const coverBlob = (url, signal) => api.get(root + '/cover', {
  params: { url }, signal, responseType: 'blob', silent: true, preserveSession: true
})
const crawlTimeout = 30 * 60 * 1000

export const listAccounts = () => api.get(`${root}/accounts`)
export const updateAccount = (id, payload) => api.put(`${root}/accounts/${id}`, payload)
export const deleteAccount = id => api.delete(`${root}/accounts/${id}`)
export const verifyAccount = id => api.post(`${root}/accounts/${id}/verify`, null, { timeout: crawlTimeout })
export const startAccountLogin = payload => api.post(`${root}/accounts/oauth/start`, payload)
export const completeAccountLogin = payload => api.post(`${root}/accounts/oauth/complete`, payload, { timeout: 45000 })
export const getTrafficSettings = () => api.get(`${root}/traffic-settings`)
export const updateTrafficSettings = settings => api.put(`${root}/traffic-settings`, settings)
export const getProxySettings = () => api.get(`${root}/proxy-settings`)
export const updateProxySettings = settings => api.put(`${root}/proxy-settings`, settings)

export const searchNovels = filters => api.post(`${root}/novels/search`, filters, { timeout: crawlTimeout })
export const lookupNovel = id => api.get(`${root}/novels/lookup/novel/${id}`, { timeout: crawlTimeout })
export const lookupSeries = (id, lastOrder) => api.get(`${root}/novels/lookup/series/${id}`, {
  params: lastOrder == null ? undefined : { lastOrder }, timeout: crawlTimeout
})
export const refreshMetadata = id => api.post(root + '/novels/' + id + '/refresh-metadata', null, { timeout: crawlTimeout })
export const listNovels = (limit = 100) => api.get(`${root}/novels`, { params: { limit } })
export const listGallery = (page = 1, size = 50, filters = {}) => api.get(`${root}/novels/gallery`, { params: { page, size, ...filters } })
export const importStatus = (novelIds, seriesIds) => api.post(`${root}/novels/import-status`, { novelIds, seriesIds })
export const novelEvents = id => api.get(`${root}/novels/${id}/events`)
export const importNovel = (novelId, seriesId, collectionId, seriesImportMode = 'MERGED') => api.post(`${root}/novels/${novelId}/import`, null, {
  params: { ...(seriesId ? { seriesId, seriesImportMode } : {}), ...(collectionId ? { collectionId } : {}) }
})

export const listCollections = () => api.get(`${root}/collections`)
export const createCollection = payload => api.post(`${root}/collections`, payload)
export const updateCollection = (id, payload) => api.put(`${root}/collections/${id}`, payload)
export const deleteCollection = id => api.delete(`${root}/collections/${id}`)
export const collectionBooks = id => api.get(`${root}/collections/${id}/books`)
export const addCollectionBooks = (id, novelIds) => api.post(`${root}/collections/${id}/books`, novelIds)
export const moveCollectionBooks = (id, novelIds) => api.put(`${root}/collections/${id}/books`, novelIds)

export const listSubscriptions = () => api.get(`${root}/subscriptions`)
export const createSubscription = payload => api.post(`${root}/subscriptions`, payload)
export const updateSubscription = (id, payload) => api.put(`${root}/subscriptions/${id}`, payload)
export const deleteSubscription = id => api.delete(`${root}/subscriptions/${id}`)
export const pollSubscription = id => api.post(`${root}/subscriptions/${id}/poll`, null, { timeout: crawlTimeout })
export const subscriptionItems = id => api.get(`${root}/subscriptions/${id}/items`)
