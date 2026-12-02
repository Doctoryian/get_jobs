/** Static assets and API are served from the same origin; only Next dev proxies API requests. */
export const API_BASE = ''

/** 拼接后端接口地址，path 以 / 开头，例如 apiUrl('/api/boss/config') */
export function apiUrl(path: string): string {
  return `${API_BASE}${path}`
}
