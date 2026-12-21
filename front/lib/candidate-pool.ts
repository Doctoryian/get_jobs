import { reviewedSource } from './resume-identity.ts'
import {
  addJobs, bossPostingId, createJob, extractJobFields, JD_SOURCES, normalizeLink, TRACE_KINDS,
  type DeliveryTrace, type Platform, type Workspace,
} from './workspace.ts'

export const conditionNames = {
  rest: '周末双休', month13: '至少 13 薪', month14: '至少 14 薪', bonus: '年终奖',
  lunch: '午休', annual: '年假', insurance: '社保 / 五险', fund: '住房公积金', fullFund: '足额公积金',
  overtime: '不加班', travel: '不出差', direct: '非外包 / 直签', remote: '可远程办公', meals: '工作餐 / 餐补', medical: '补充医疗',
} as const
export type ConditionKey = keyof typeof conditionNames
export type Preferences = { keys: ConditionKey[]; strict: boolean; commuteMax: number | null }
export const emptyPreferences: Preferences = { keys: [], strict: false, commuteMax: null }
export const preferenceKey = 'getjob.candidate-preferences.v1'
export type CandidateCare = {
  revision: number; archived: boolean; stale: boolean; commuteMinutes: number | null
  answers: Partial<Record<ConditionKey, boolean>>
  conditions: Partial<Record<ConditionKey, {
    state: 'YES' | 'NO' | 'VERIFY' | 'CONFLICT'; source: keyof typeof JD_SOURCES | 'JD' | 'SALARY' | 'TITLE' | 'AI' | 'USER' | 'MIXED'; evidence: string
  }>>
  matched: number; requested: number
}

export function confirmedConditions(care: CandidateCare) {
  const facts = care.conditions
  return (Object.keys(conditionNames) as ConditionKey[]).filter(key => facts[key]?.state === 'YES' &&
    !(key === 'month13' && facts.month14?.state === 'YES') && !(key === 'fund' && facts.fullFund?.state === 'YES'))
}

export function verifiedBenefits(item: CandidateItem) {
  if (!item.care) return item.benefitTags || ''
  return confirmedConditions(item.care).map(key => conditionNames[key]).join('、')
}

export function clearPoolPrompt(scope: string) {
  return '清空' + scope + '所有未操作的候选、归档及核实信息？不限于本页或筛选结果，不能撤销。已有操作及求职进度保留。'
}

export function clearPoolReceipt(scope: string, result: { success?: boolean; removed?: number } | null) {
  const removed = result?.removed
  if (result?.success !== true || removed == null || !Number.isSafeInteger(removed) || removed < 0) {
    throw new Error('未收到有效清空回执')
  }
  return scope + '已清空 ' + removed + ' 条未操作的候选记录，已有操作保留。'
}

export function parseMinutes(text: string) {
  if (text === '') return null
  return /^\d{1,3}$/.test(text) && Number(text) <= 360 ? Number(text) : undefined
}

export function readPreferences(raw: string | null): Preferences | null {
  if (!raw) return null
  try {
    const value = JSON.parse(raw)
    if (!value || typeof value !== 'object' || Object.keys(value).length !== 3) return null
    const { keys, strict, commuteMax } = value
    if (!Array.isArray(keys) || !keys.every(k => typeof k === 'string' && Object.hasOwn(conditionNames, k)) ||
        keys.length !== new Set(keys).size || typeof strict !== 'boolean' ||
        !(commuteMax === null || Number.isInteger(commuteMax) && commuteMax >= 0 && commuteMax <= 360)) return null
    return { keys, strict, commuteMax }
  } catch {
    return null // 已损坏或旧格式不应误筛掉岗位
  }
}

export function applyPreferences(params: URLSearchParams, prefs: Preferences) {
  if (prefs.keys.length) params.set('prefer', prefs.keys.join(','))
  if (prefs.commuteMax !== null) params.set('commuteMax', String(prefs.commuteMax))
  if (prefs.strict && (prefs.keys.length || prefs.commuteMax !== null)) params.set('strict', 'true')
}

export interface CandidateItem {
  care?: CandidateCare
  id: number
  platform: Platform
  keyword?: string
  companyName: string
  jobName: string
  salary?: string
  location?: string
  jobUrl?: string
  jdSummary?: string
  jdSource?: keyof typeof JD_SOURCES
  score: number
  decision: string
  matchedEvidence?: string
  riskReason?: string
  greetingDraft?: string
  resumeVersionId?: string
  resumeLabel?: string
  missingSkills?: string
  interviewTips?: string
  benefitTags?: string
  redFlagTags?: string
  delivered: number
  deliveryTrace?: DeliveryTrace | null
  createdAt?: string
  radar?: {
    roundId: number; observedAt: string; lastOpenAt?: string
    kind: 'NEW' | 'CHANGED' | 'REOPENED' | 'CLOSED' | 'REPEAT' | 'UNKNOWN' | 'ACTION_ONLY'
    previousSalary?: string; previousJd?: string; recordedSalary?: string; recordedJd?: string
    repostOf?: number; actionPending?: boolean
  } | null
  updatedAt?: string
  encryptId?: string
  deliveryReview?: {
    revision?: string | null
    message?: string | null
    repeatMessage?: string | null
    imageName?: string | null
    imageSize?: number
    blockedReason?: string | null
  } | null
  bossFacts?: {
    activity?: string | null; observedAt?: string | null; status?: string | null; closed: boolean
    blacklistReason?: string | null; outsourcingReason?: string | null
  }
  companyBrief?: {
    industry?: string
    scale?: string
    financingStage?: string
    riskLevel: 'LOW' | 'MEDIUM' | 'HIGH'
    riskScore: number
    stance: 'NONE' | 'FAVORITE' | 'WATCH' | 'CAUTION' | 'BLOCKED'
    insuredCount?: string
    postingCount: number
    repostCount: number
    topAlert?: string
    aiReviewed?: boolean
  } | null
}

const domains = { boss: 'zhipin.com', liepin: 'liepin.com', '51job': '51job.com', zhilian: 'zhaopin.com' }
export const unscoredLabels: Record<string, string> = {
  SCORE_FAILED: '评分失败', NEEDS_REVIEW: '需人工核实', MISSING_INFO: '资料不足', NO_AI: '未开启评分',
}

export function candidateLink(item: CandidateItem) {
  if (item.platform === 'boss') {
    const id = bossPostingId(item.jobUrl ?? '')
    if (!id || (item.encryptId && id !== item.encryptId)) return ''
  }
  const safe = normalizeLink(item.jobUrl ?? '')
  if (!safe || !Object.hasOwn(domains, item.platform)) return ''
  const host = new URL(safe).hostname
  return host.endsWith(`.${domains[item.platform]}`) ? safe : ''
}

export function isClosedCandidate(item: CandidateItem) {
  return item.decision === 'SKIP_CLOSED' || item.bossFacts?.closed === true
}

export function currentMinimum(value: unknown) {
  return typeof value === 'number' && Number.isInteger(value) && value >= 40 && value <= 95 ? value : null
}

function validScore(score: number) {
  return Number.isInteger(score) && score >= 0 && score <= 100
}

// 历史 MATCH 不随设置改写，展示、导出和勾选都要再用本次查询的门槛判断。
export function matchIssue(item: CandidateItem, minimum: number | null) {
  if (isClosedCandidate(item)) return '岗位已关闭'
  if (item.care?.archived) return '已手动归档'
  if (item.care?.stale) return '超过 30 天未观察'
  if (item.decision !== 'MATCH') return ''
  if (!validScore(item.score)) return '分数待核实'
  const threshold = currentMinimum(minimum)
  if (threshold === null) return '门槛待核实'
  return item.score < threshold ? '低于当前门槛' : ''
}

export function canSelectCandidate(item: CandidateItem, minimum: number | null) {
  return item.decision === 'MATCH' && item.delivered === 0 && !matchIssue(item, minimum) &&
    !item.bossFacts?.blacklistReason && !item.bossFacts?.outsourcingReason && !!candidateLink(item)
}

export function canReviewCandidate(item: CandidateItem, minimum: number | null) {
  const review = item.deliveryReview
  return canSelectCandidate(item, minimum) && Number.isSafeInteger(item.id) && item.id > 0 &&
    !review?.blockedReason && /^[a-f0-9]{64}$/.test(review?.revision ?? '') &&
    (item.platform !== 'boss' || !!review?.message?.trim())
}

export function sameSelection(item: CandidateItem, selected?: CandidateItem) {
  return selected?.id === item.id && (selected.greetingDraft ?? '') === (item.greetingDraft ?? '') &&
    !!item.deliveryReview?.revision && selected.deliveryReview?.revision === item.deliveryReview.revision
}

export function deliveryRequest(items: CandidateItem[]) {
  return {
    candidateIds: items.map(item => item.id),
    expectedGreetings: Object.fromEntries(items.map(item => [item.id, item.greetingDraft ?? ''])),
    expectedReviews: Object.fromEntries(items.map(item => [item.id, item.deliveryReview?.revision])),
  }
}

export function scoreLabel(item: CandidateItem) {
  if (!validScore(item.score)) return '未评分'
  if (isClosedCandidate(item)) return item.score > 0 ? `历史 ${item.score} 分` : '不再评分'
  return item.decision === 'MATCH' || item.decision === 'SKIP_AI' ? `${item.score} 分` : '未评分'
}

export function jdLabel(item: CandidateItem) {
  return item.jdSummary?.trim() ? JD_SOURCES[item.jdSource ?? 'LEGACY'] : JD_SOURCES.MISSING
}

export function actionLabel(item: CandidateItem) {
  const trace = item.deliveryTrace
  return trace ? `${trace.day} · ${TRACE_KINDS[trace.kind]}` : '历史标记已投 · 日期未知'
}

function sameMaterials(previous: DeliveryTrace, next: DeliveryTrace) {
  return previous.day === next.day && previous.resumeVersionId === next.resumeVersionId &&
    previous.resumeLabel === next.resumeLabel && previous.greetingDraft === next.greetingDraft &&
    previous.jdSource === next.jdSource && previous.jdSummary === next.jdSummary
}

export function transferCandidate(data: Workspace, item: CandidateItem, now: string) {
  if (isClosedCandidate(item) && item.delivered !== 1) throw new Error('岗位已关闭，不再加入投递待办。')
  if (!Object.hasOwn(domains, item.platform) || !Number.isSafeInteger(item.id) || item.id < 1) {
    throw new Error('岗位来源或编号无效，未转入进度。')
  }
  const trace = item.delivered === 1 ? item.deliveryTrace : undefined
  const reported = item.delivered === 1 && (!trace || trace.kind === 'BATCH_REPORTED')
  const id = `candidate-${item.platform}-${item.id}`
  const job = createJob({
    title: item.jobName, company: item.companyName, location: item.location, salary: item.salary,
    description: item.jdSummary, url: candidateLink(item),
  }, id, now, item.platform, reported)
  // 只从可见的完整技能行取值，卡片福利、平台标签和截断的最后一行不能当技能。
  const body = job.description
  const complete = item.jdSource === 'TRUNCATED' || (item.jdSummary?.trim().length ?? 0) > body.length
    ? body.slice(0, body.lastIndexOf('\n') + 1) : body
  if (item.jdSource === 'DETAIL' || item.jdSource === 'TRUNCATED') {
    job.skills = extractJobFields(complete).skills ?? ''
  }
  job.stage = reported ? 'applied' : 'saved'
  if (trace) job.deliveryTrace = trace
  if (trace?.kind === 'BATCH_REPORTED') job.appliedOn = trace.day

  const versionId = item.delivered === 1 ? trace?.resumeVersionId : item.resumeVersionId
  const matches = versionId ? data.resumes.filter(r => reviewedSource(r.id)?.versionId === versionId) : []
  if (matches.length === 1) job.resumeId = matches[0].id
  const notes = [unscoredLabels[item.decision] ?? scoreLabel(item), jdLabel(item)]
  if (item.resumeLabel) notes.push(`当前匹配简历：${item.resumeLabel}`)
  if (item.matchedEvidence) notes.push(`亮点：${item.matchedEvidence}`)
  if (item.benefitTags) notes.push(`福利：${item.benefitTags}`)
  if (item.redFlagTags) notes.push(`风险：${item.redFlagTags}`)
  job.note = notes.join('；').slice(0, 1600)

  // 只有源记录完全一致才能补充快照。仅链接相同不能证明是同一次操作。
  const before = data.jobs.find(row => row.id === id && row.source === item.platform)
  const prior = before?.deliveryTrace
  if (prior && (!trace || !sameMaterials(prior, trace))) {
    return { jobs: data.jobs, jobId: id, message: '当前来源与已有操作记录不一致，已保留原记录' }
  }
  const result = addJobs(data.jobs, [job])
  if (result.added) return { jobs: result.jobs, jobId: id, message: '已转入求职进度' }
  const batchConfirmed = prior?.kind === 'APPLICATION_CLICK' && trace?.kind === 'BATCH_REPORTED'
  if (before && trace && (!prior || batchConfirmed)) {
    const jobs = result.jobs.map(row => row.id === id ? {
      ...row, deliveryTrace: trace, appliedOn: row.appliedOn || job.appliedOn,
      resumeId: row.resumeId || job.resumeId,
      stage: reported && (row.stage === 'saved' || row.stage === 'inbox') ? job.stage : row.stage,
    } : row)
    return { jobs, jobId: id, message: '已补充操作记录，保留你的跟进进度' }
  }
  if (!before) return { jobs: data.jobs, jobId: '', message: '已有相同链接，未合并不同来源的操作记录' }
  return { jobs: result.jobs, jobId: id, message: result.refreshedSources ? '已更新来源状态' : '已在求职进度中' }
}
