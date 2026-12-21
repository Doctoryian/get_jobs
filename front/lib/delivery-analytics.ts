export type AnalysisPlatform = 'boss' | '51job' | 'liepin' | 'zhilian'

export type AnalysisFilters = {
  keyword: string; statuses: string[]; location: string; degree: string; experience: string
  minK: string; maxK: string; filterHeadhunter: boolean
}

export const analysisFilters: AnalysisFilters = {
  keyword: '', statuses: [], location: '', experience: '', degree: '', minK: '', maxK: '', filterHeadhunter: false,
}

export function analysisStatuses(platform: AnalysisPlatform) {
  return platform === '51job' || platform === 'liepin'
    ? ['未投递', '已投递'] : ['未投递', '已投递', '已过滤', '投递失败']
}

export function filterIssue(filters: AnalysisFilters) {
  const min = filters.minK.trim(), max = filters.maxK.trim()
  if ([min, max].some(value => value && (!/^\d+(?:\.\d+)?$/.test(value) || !Number.isFinite(Number(value))))) {
    return '月薪请填写非负数字，单位为千元。'
  }
  return min && max && Number(min) > Number(max) ? '最低月薪不能高于最高月薪。' : ''
}

export function analysisQuery(platform: AnalysisPlatform, filters: AnalysisFilters) {
  const params = new URLSearchParams()
  const statuses = analysisStatuses(platform).filter(status => filters.statuses.includes(status))
  if (statuses.length) params.set('statuses', statuses.join(','))
  for (const key of ['location', 'experience', 'degree', 'minK', 'maxK', 'keyword'] as const) {
    if (filters[key].trim()) params.set(key, filters[key].trim())
  }
  if (platform === 'boss' && filters.filterHeadhunter) params.set('filterHeadhunter', 'true')
  return params
}

export type AnalysisKpi = {
  total: number; delivered: number; pending: number; filtered: number; failed: number; avgMonthlyK?: number | null
}
export type Distribution = { name: string; value: number }
export type AnalysisStats = {
  kpi: AnalysisKpi
  charts: {
    byCity: Distribution[]; byCompany: Distribution[]; byIndustry?: Distribution[]
    byExperience: Distribution[]; byDegree: Distribution[]; hrActivity?: Distribution[]
    salaryBuckets: { bucket: string; value: number }[]
  }
}

export function isCount(value: unknown): value is number {
  return typeof value === 'number' && Number.isSafeInteger(value) && value >= 0
}

export function percentage(value: number, total: number) {
  if (!isCount(value) || !isCount(total) || !total || value > total) return '—'
  const rate = value / total * 100
  if (rate > 0 && rate < .1) return '<0.1%'
  if (rate > 99.9 && rate < 100) return '>99.9%'
  return Number(rate.toFixed(1)) + '%'
}

export function statusSlices(platform: AnalysisPlatform, kpi: AnalysisKpi) {
  if (!kpi || !isCount(kpi.total)) return []
  const rows = [
    { name: '已投递', value: kpi.delivered, color: 'var(--analysis-done)' },
    { name: '未投递', value: kpi.pending, color: 'var(--analysis-open)' },
    { name: '已过滤', value: kpi.filtered, color: 'var(--analysis-skip)' },
    { name: '投递失败', value: kpi.failed, color: 'var(--analysis-fail)' },
  ]
  if (rows.some(row => !isCount(row.value))) return []
  const rest = kpi.total - rows.reduce((sum, row) => sum + row.value, 0)
  if (rest < 0) return []
  const result = rows.filter(row => row.value || analysisStatuses(platform).includes(row.name))
  if (rest) result.push({ name: '其他状态', value: rest, color: 'var(--analysis-other)' })
  return result
}

// Normalize the four local list DTOs once for the table, detail view and CSV.
export function analysisRow(platform: AnalysisPlatform, raw: Record<string, unknown>, hideHeadhunters: boolean) {
  function text(key: string) {
    const value = raw[key]
    return typeof value === 'string' || typeof value === 'number' ? String(value) : ''
  }
  const liepin = platform === 'liepin'
  if (platform === 'boss' && hideHeadhunters && /猎头|獵頭/.test(text('hrPosition'))) return null
  return {
    id: text('jobId') || text('id'), company: text(liepin ? 'compName' : 'companyName'),
    title: text(liepin || platform === 'zhilian' ? 'jobTitle' : 'jobName'),
    salary: text(liepin ? 'jobSalaryText' : 'salary'), location: text(liepin ? 'jobArea' : 'location'),
    experience: text(liepin ? 'jobExpReq' : 'experience'), degree: text(liepin ? 'jobEduReq' : 'degree'),
    hr: text('hrName'), hrTitle: text(liepin ? 'hrTitle' : 'hrPosition'), hrActivity: text('hrActiveStatus'),
    status: liepin ? (raw.delivered === 1 ? '已投递' : !raw.delivered ? '未投递' : '其他状态') : text('deliveryStatus'),
    url: text(liepin || platform === 'zhilian' ? 'jobLink' : 'jobUrl'), recruiting: text('recruitmentStatus'),
    industry: text(liepin ? 'compIndustry' : 'industry'), scale: text(liepin ? 'compScale' : 'companyScale'),
    financing: text('financingStage'), address: text('companyAddress'), about: text('introduce'),
    description: text('jobDescription'), published: text(liepin ? 'jobPublishTime' : 'publishTime'),
    created: text(liepin || platform === 'zhilian' ? 'createTime' : 'createdAt'),
  }
}
export type AnalysisRow = NonNullable<ReturnType<typeof analysisRow>>

export function csvText(text: string) {
  return /^\s*[=+@-]/.test(text) || /^[\t\r\n]/.test(text) ? "'" + text : text
}

export function analysisCsv(platform: AnalysisPlatform, rows: AnalysisRow[]) {
  const fields: [string, keyof AnalysisRow][] = [
    ['公司名称', 'company'], ['岗位名称', 'title'], ['薪资', 'salary'], [platform === '51job' ? '地点' : '工作地点', 'location'],
    ['经验', 'experience'], ['学历', 'degree'],
  ]
  if (platform !== 'zhilian') fields.push(['HR', 'hr'])
  fields.push(['投递状态', 'status'], ['链接', 'url'])
  if (platform === '51job') fields.push(['行业', 'industry'], ['公司规模', 'scale'], ['发布时间', 'published'])
  fields.push(['创建时间', 'created'])
  return {
    headers: fields.map(([name]) => name),
    values: rows.map(row => fields.map(([, key]) => csvText(row[key]))),
  }
}
