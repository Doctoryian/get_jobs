import { reviewedSource } from './resume-identity.ts'
import type { SelectedBatch } from './delivery-status'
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
  excluded?: boolean; canExclude?: boolean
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
  return '清空' + scope + '未操作的候选、普通归档及核实信息？不限于本页或筛选结果，不能撤销。已有操作记录、求职进度及「不再投递」的岗位保留。回执不明且未留下操作记录的岗位如被删除，防重保护也会移除，重抓后可能再次入选。'
}

export function clearPoolReceipt(scope: string, result: { success?: boolean; removed?: number } | null) {
  const removed = result?.removed
  if (result?.success !== true || removed == null || !Number.isSafeInteger(removed) || removed < 0) {
    throw new Error('未收到有效清空回执')
  }
  return scope + '已清空 ' + removed + ' 条未操作的候选记录，已有操作保留。「不再投递」的岗位不会清空。'
}

export function exclusionReceipt(reply: { success?: boolean; care?: Partial<CandidateCare> } | null, revision: number, excluded: boolean) {
  const care = reply?.care
  if (reply?.success !== true || care?.revision !== revision + 1 || care.excluded !== excluded ||
      typeof care.archived !== 'boolean' || (excluded && !care.archived)) {
    throw new Error('未收到有效的单岗选择回执')
  }
  return care.archived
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
  retryReview?: string | null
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
  SCORE_FAILED: '评分失败', NEEDS_REVIEW: '需人工核实', MISSING_INFO: '资料不足', NO_AI: '未启用 AI 评分',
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
  if (item.care?.excluded) return '不再投递'
  if (isClosedCandidate(item)) return '岗位已关闭'
  if (item.radar?.actionPending) return '操作结果待核实'
  if (item.care?.archived) return '已手动归档'
  if (item.care?.stale) return '超过 30 天未观察'
  if (item.decision !== 'MATCH') return ''
  if (!validScore(item.score)) return '分数待核实'
  const threshold = currentMinimum(minimum)
  if (threshold === null) return '门槛待核实'
  return item.score < threshold ? '低于当前门槛' : ''
}

export function isManualReviewCandidate(item: CandidateItem) {
  return item.decision === 'NO_AI' && item.delivered === 0 && !item.deliveryTrace
}

function eligibleForSelection(item: CandidateItem, minimum: number | null, manual: boolean) {
  const decisionReady = manual ? isManualReviewCandidate(item) : item.decision === 'MATCH'
  return decisionReady && item.delivered === 0 && !item.deliveryTrace && !matchIssue(item, minimum) &&
    !item.bossFacts?.blacklistReason && !item.bossFacts?.outsourcingReason && !!candidateLink(item)
}

export function canSelectCandidate(item: CandidateItem, minimum: number | null, manual = false) {
  return item.retryReview == null && eligibleForSelection(item, minimum, manual)
}

function hasReviewMaterials(item: CandidateItem) {
  const review = item.deliveryReview
  return Number.isSafeInteger(item.id) && item.id > 0 &&
    !review?.blockedReason && /^[a-f0-9]{64}$/.test(review?.revision ?? '') &&
    (item.platform !== 'boss' || !!review?.message?.trim())
}

export function canReviewCandidate(item: CandidateItem, minimum: number | null, manual = false) {
  return canSelectCandidate(item, minimum, manual) && hasReviewMaterials(item)
}

export function canRetryCandidate(item: CandidateItem, minimum: number | null) {
  return typeof item.retryReview === 'string' && /^[a-f0-9]{64}$/.test(item.retryReview) &&
    eligibleForSelection(item, minimum, isManualReviewCandidate(item)) && hasReviewMaterials(item)
}

export interface RecoveryReview {
  batchId: string
  version: number
  items: CandidateItem[]
  blockedIds: number[]
}

// 只接受对当前未开始清单的完整划分，不让旧响应、漏项、重复或跨平台的候选混入确认。
export function recoveryReview(batch: SelectedBatch, data: unknown, minimum: number | null): RecoveryReview | null {
  const review = data as RecoveryReview | null
  if (!review || review.batchId !== batch.id || review.version !== batch.version ||
    !Array.isArray(review.items) || !Array.isArray(review.blockedIds)) return null
  const waiting = batch.items.filter(item => item.state === 'WAITING')
  const blocked = new Set(review.blockedIds)
  if (blocked.size !== review.blockedIds.length || waiting.length !== blocked.size + review.items.length) return null
  let index = 0
  for (const entry of waiting) {
    if (blocked.delete(entry.candidateId)) continue
    const row = review.items[index++]
    if (!row || row.id !== entry.candidateId || row.platform !== entry.platform ||
      [row.jobUrl, row.companyName, row.jobName, row.greetingDraft, row.jdSummary, row.location, row.salary,
        row.resumeLabel, row.resumeVersionId, row.deliveryReview?.message, row.deliveryReview?.repeatMessage,
        row.deliveryReview?.imageName].some(value => value != null && typeof value !== 'string') ||
      !(canReviewCandidate(row, minimum, isManualReviewCandidate(row)) ||
        (waiting.length === 1 && canRetryCandidate(row, minimum)))) return null
  }
  return blocked.size === 0 && index === review.items.length ? review : null
}

export function sameSelection(item: CandidateItem, selected?: CandidateItem) {
  return selected?.id === item.id && (selected.greetingDraft ?? '') === (item.greetingDraft ?? '') &&
    (selected.retryReview ?? null) === (item.retryReview ?? null) &&
    !!item.deliveryReview?.revision && selected.deliveryReview?.revision === item.deliveryReview.revision
}

export function deliveryRequest(items: CandidateItem[], manual = false, confirmedRetry?: string) {
  return {
    ...(manual ? { manual: true } : {}),
    ...(confirmedRetry ? { confirmedRetry } : {}),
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

// 只解释现有证据。材料可核对不等于额度足够，也不把企业、活跃度或偏好折算成新的匹配分。
export function cardDecision(item: CandidateItem, minimum: number | null) {
  const issue = matchIssue(item, minimum)
  if (item.care?.excluded) return { label: issue, hint: '已跳过这个岗位编号。恢复后才会重新采集和核对。' }
  if (item.radar?.actionPending) return { label: '操作结果待核实', hint: '请先到原平台核实上次操作，不要重复提交。' }
  if (item.delivered === 1) return { label: '已有操作', hint: actionLabel(item) + '。到原平台核实结果。' }
  if (isClosedCandidate(item)) return { label: issue, hint: '暂停投递和跟进，等待平台明确恢复招聘。' }
  if (item.care?.archived) return { label: issue, hint: '仍会更新岗位变化。可在岗位条件中恢复。' }
  if (item.care?.stale) return { label: issue, hint: '重新抓岗核实在招情况，未观察不等于已关闭。' }
  if (item.retryReview != null) return {
    label: '上次回执不明',
    hint: '已排除在普通勾选和全选之外。先查看原平台记录，确需再次尝试时单独核对。',
  }
  const blocked = item.bossFacts?.blacklistReason || item.bossFacts?.outsourcingReason || item.deliveryReview?.blockedReason
  const evidence = (text?: string) => text?.trim().replace(/^(无|暂无|无明显风险|无明显缺口|无明显不足|无缺失技能)[。.]?$/, '')
  const risk = evidence(item.riskReason)
  const missing = evidence(item.missingSkills)
  const next = missing ? '核对简历是否体现：' + missing : risk ? '重点核实：' + risk : ''
  if (issue) return { label: issue, hint: blocked || next || (issue === '低于当前门槛'
    ? '当前门槛为 ' + minimum + ' 分，先对照岗位要求检查简历。' : '刷新后重新核对当前评分与门槛。') }
  if (isManualReviewCandidate(item)) return {
    label: blocked ? '暂停操作' : '待本人核对',
    hint: blocked || (canReviewCandidate(item, minimum, true)
      ? '未使用 AI 评分。请核对岗位原文和实际材料，再勾选。' : '进入「无 AI · 本人核对」查看可选岗位和材料。'),
  }
  if (item.decision !== 'MATCH') return {
    label: unscoredLabels[item.decision] || (item.decision === 'SKIP_AI' ? 'AI 未达标' : '暂不可投递'),
    hint: blocked || next || '查看岗位原文和匹配依据，核实后再决定。',
  }
  if (!canReviewCandidate(item, minimum)) return { label: '暂停投递', hint: blocked || '岗位或材料尚未核对，请刷新并核实原岗位。' }
  const caution = item.companyBrief?.riskLevel === 'HIGH' || item.companyBrief?.stance === 'BLOCKED'
  const hit = evidence(item.matchedEvidence)
  return { label: '可核对投递', hint: caution ? '先核实企业风险：' + (item.companyBrief?.topAlert || '打开企业档案查看本机线索。')
    : next || (hit ? '匹配亮点：' + hit : '核对岗位原文和实际使用的材料，再决定是否投递。') }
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
