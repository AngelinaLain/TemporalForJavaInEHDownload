import api from '../../api'

// 漫画正文提示词版本：列表同时带当前版本和内置默认文本，写操作由后端限制为管理员。
export const listPromptVersions = () => api.get('/comic-content/prompts')
export const createPromptVersion = payload => api.post('/comic-content/prompts', payload)
export const activatePromptVersion = version => api.post(`/comic-content/prompts/${version}/activate`)
