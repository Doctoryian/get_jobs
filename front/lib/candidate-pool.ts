import { reviewedSource } from './resume-identity.ts'
import {
  addJobs, createJob, extractJobFields, JD_SOURCES, normalizeLink, TRACE_KINDS,
  type DeliveryTrace, type Platform, type Workspace,
} from './workspace.ts'

export interface CandidateItem {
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
  updatedAt?: string
}

const domains = { boss: 'zhipin.com', liepin: 'liepin.com', '51job': '51job.com', zhilian: 'zhaopin.com' }
export const unscoredLabels: Record<string, string> = {
  SCORE_FAILED: '评分失败', NEEDS_REVIEW: '需人工核实', MISSING_INFO: '资料不足', NO_AI: '未开启评分',
}

export function candidateLink(item: CandidateItem) {
  const safe = normalizeLink(item.jobUrl ?? '')
  if (!safe || !Object.hasOwn(domains, item.platform)) return ''
  const host = new URL(safe).hostname
  return host.endsWith(`.${domains[item.platform]}`) ? safe : ''
}

export function canSelectCandidate(item: CandidateItem) {
  return item.decision === 'MATCH' && item.delivered === 0 && !!candidateLink(item)
}

export function scoreLabel(item: CandidateItem) {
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
