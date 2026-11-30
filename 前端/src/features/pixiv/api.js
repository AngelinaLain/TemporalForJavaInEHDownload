import api from '../../api'

const root = '/pixiv'

export const listAccounts = () => api.get(`${root}/accounts`)
export const updateAccount = (id, payload) => api.put(`${root}/accounts/${id}`, payload)
export const deleteAccount = id => api.delete(`${root}/accounts/${id}`)
export const verifyAccount = id => api.post(`${root}/accounts/${id}/verify`, null, { timeout: 180000 })
export const startAccountLogin = payload => api.post(`${root}/accounts/oauth/start`, payload)
export const completeAccountLogin = payload => api.post(`${root}/accounts/oauth/complete`, payload, { timeout: 45000 })

export const searchNovels = params => api.get(`${root}/novels/search`, { params, timeout: 180000 })
export const listNovels = (limit = 100) => api.get(`${root}/novels`, { params: { limit } })
export const importNovel = (novelId, seriesId) => api.post(`${root}/novels/${novelId}/import`, null, {
  params: seriesId ? { seriesId } : undefined
})
