import { API_BASE } from '@/lib/api'
import {
  analysisCsv, analysisQuery, analysisRow, isCount, statusSlices,
  type AnalysisFilters, type AnalysisPlatform, type AnalysisRow, type AnalysisStats,
} from '@/lib/delivery-analytics'
import { exportCsvFile, safeHttpUrl } from '@/lib/utils'

export type Selection = { platform: AnalysisPlatform; filters: AnalysisFilters }
export type JobPage = { rows: AnalysisRow[]; total: number; page: number; size: number; rawCount: number }

async function request({ platform, filters }: Selection, signal: AbortSignal, paging?: { page: number; size: number }) {
  const params = analysisQuery(platform, filters)
  if (paging) {
    params.set('page', String(paging.page))
    params.set('size', String(paging.size))
  }
  const endpoint = API_BASE + '/api/' + platform + (paging ? '/list?' : '/stats?')
  const response = await fetch(endpoint + params, { signal, cache: 'no-store' })
  if (!response.ok) throw new Error('请求失败（HTTP ' + response.status + '），请刷新重试。')
  return response.json()
}

export async function getPage(scope: Selection, page: number, size: number, signal: AbortSignal): Promise<JobPage> {
  const data = await request(scope, signal, { page, size })
  if (!Array.isArray(data?.items) || !isCount(data.total) || data.page !== page || data.size !== size ||
      data.items.length > size || data.items.length > data.total) throw new Error('岗位列表格式异常，请刷新重试。')
  const rows: AnalysisRow[] = []
  for (const raw of data.items) {
    if (!raw || typeof raw !== 'object') throw new Error('岗位明细不完整，请刷新重试。')
    const row = analysisRow(scope.platform, raw, scope.filters.filterHeadhunter)
    if (row) rows.push({ ...row, url: safeHttpUrl(row.url) ?? '' })
  }
  return { rows, total: data.total, page, size, rawCount: data.items.length }
}

// 导出要求一份完整、无重复且数量一致的筛选结果。
async function allPages(scope: Selection, expected: number, signal: AbortSignal, collect: (row: AnalysisRow) => void) {
  const size = 1000
  const ids = new Set<string>()
  for (let offset = 0; offset < expected; offset += size) {
    const chunk = await getPage(scope, offset / size + 1, size, signal)
    if (chunk.total !== expected || chunk.rawCount !== Math.min(size, expected - offset)) {
      throw new Error('岗位数量发生变化或分页不完整，请刷新后重试。')
    }
    for (const row of chunk.rows) {
      if (row.id && ids.has(row.id)) throw new Error('岗位分页有重复，请刷新后重试。')
      if (row.id) ids.add(row.id)
      collect(row)
    }
  }
}

export async function getStats(scope: Selection, signal: AbortSignal): Promise<AnalysisStats> {
  const stats: AnalysisStats = await request(scope, signal)
  const charts = stats?.charts
  if (!statusSlices(scope.platform, stats?.kpi).length || !charts ||
    !Array.isArray(charts.salaryBuckets) || charts.salaryBuckets.some(row => !isCount(row?.value) || typeof row?.bucket !== 'string') ||
    charts.salaryBuckets.reduce((n, item) => n + item.value, 0) > stats.kpi.total ||
    [charts.byCity, charts.byCompany, charts.byIndustry ?? [], charts.byExperience, charts.byDegree, charts.hrActivity ?? []]
      .some(rows => !Array.isArray(rows) || rows.some(row => !isCount(row?.value) || (row.name != null && typeof row.name !== 'string')))) {
    throw new Error('统计数据不完整或计数不一致，请刷新重试。')
  }
  return stats
}

export async function exportAnalysis(scope: Selection, expected: number, signal: AbortSignal) {
  const rows: AnalysisRow[] = []
  await allPages(scope, expected, signal, row => rows.push(row))
  signal.throwIfAborted()
  if (!rows.length) throw new Error('当前范围没有可导出的岗位。')
  const { headers, values } = analysisCsv(scope.platform, rows)
  const prefix = scope.platform === '51job' ? 'job51' : scope.platform
  exportCsvFile(prefix + '_jobs_' + new Date().toISOString().slice(0, 10) + '.csv', headers, values)
  return rows.length
}
