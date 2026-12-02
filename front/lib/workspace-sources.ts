import { createJob, extractJobFields, isRecord, normalizeLink, type Job, type Platform } from './workspace.ts'

const HISTORY_SOURCES = new Set<Platform>(['boss', 'liepin', '51job', 'zhilian'])
export const IMPORT_SIZE = 60

export function localListUrl(base: string, platform: Platform, page = 1): string {
  if (!HISTORY_SOURCES.has(platform)) throw new Error('未知的岗位来源。')
  let url: URL
  try { url = new URL(base) } catch { throw new Error('岗位导入只连接本机 Get Jobs 服务。') }
  if (!['http:', 'https:'].includes(url.protocol) ||
      !['localhost', '127.0.0.1', '[::1]'].includes(url.hostname) ||
      url.username || url.password || url.pathname !== '/' || url.search || url.hash) {
    throw new Error('岗位导入只连接本机 Get Jobs 服务。')
  }
  if (!Number.isSafeInteger(page) || page < 1) throw new Error('岗位来源页码无效。')
  return `${url.origin}/api/workspace/history/${platform}?page=${page}&size=${IMPORT_SIZE}`
}

export function readPlatformJobs(source: Platform, data: unknown, now: string) {
  if (!isRecord(data) || typeof data.available !== 'boolean' || !Array.isArray(data.items) ||
      (!data.available && data.items.length > 0)) throw new Error('来源记录格式异常，未导入。')
  const jobs: Job[] = []
  const rows = data.items.slice(0, IMPORT_SIZE)
  let skipped = data.items.length - rows.length
  for (const row of rows) {
    if (!isRecord(row)) { skipped++; continue }
    const text = (name: string) => typeof row[name] === 'string' ? (row[name] as string).trim() : ''
    const rowId = text('id')
    const title = text('title')
    const company = text('company')
    if (!rowId || !/^[\w:-]{1,80}$/.test(rowId) || !title || !company) { skipped++; continue }
    const description = text('description')
    const job = createJob({
      title, company, location: text('location'), salary: text('salary'),
      experience: text('experience'), degree: text('degree'), description, url: normalizeLink(text('url')),
    }, `${source}:${rowId}`, now, source, row.sourceApplied === true)
    // Do not use details outside the retained JD or turn a cut-off keyword into a requirement.
    const nextChar = description[job.description.length]
    const completeLines = nextChar && nextChar !== '\r' && nextChar !== '\n'
      ? job.description.slice(0, job.description.lastIndexOf('\n') + 1) : job.description
    job.skills = extractJobFields(completeLines).skills ?? ''
    jobs.push(job)
  }
  const total = typeof data.total === 'number' && Number.isSafeInteger(data.total) && data.total >= 0 ? data.total : null
  return { jobs, skipped, total, available: data.available }
}

export async function fetchPlatformJobs(base: string, platform: Platform, page: number, signal: AbortSignal) {
  const response = await fetch(localListUrl(base, platform, page), {
    method: 'GET', credentials: 'same-origin', redirect: 'error', cache: 'no-store', signal,
  })
  if (response.status === 401) throw new Error('本地授权已失效，请关闭导入窗口，再打开并解锁。')
  if (!response.ok) throw new Error(`本机来源返回 HTTP ${response.status}，未导入。`)
  return readPlatformJobs(platform, await response.json(), new Date().toISOString())
}
