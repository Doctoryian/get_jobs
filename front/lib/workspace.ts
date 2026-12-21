import { reviewedSource } from './resume-identity.ts'
import { validComparisons, type Comparison } from './blind-review.ts'
import { parseSalary } from './salary.ts'

export const SOURCES = { manual: '手动录入', boss: 'BOSS 直聘', liepin: '猎聘', '51job': '前程无忧', zhilian: '智联招聘' } as const
export const ACTION_CHANNELS = {
  boss: SOURCES.boss, liepin: SOURCES.liepin, '51job': SOURCES['51job'], zhilian: SOURCES.zhilian,
  official: '企业官网', email: '邮件', referral: '内推', other: '其他渠道',
} as const
export const MANUAL_ACTION_KINDS = { greeting: '打招呼', application: '投递' } as const
export const MANUAL_ACTION_RESULTS = { confirmed: '本人确认已发出', failed: '未成功', review: '待核实' } as const
export const APPLICATION_SIGNALS = {
  confirmed: '本人确认曾投递', review: '投递结果待核实', imported: '历史来源标为已投递', progress: '本机进度有投递记录',
} as const
export const MANUAL_DAILY_TOTAL_LABELS = {
  greetings: '本人确认打招呼', applications: '本人确认投递', failed: '未成功', review: '待核实',
} as const
export const MANUAL_RESUME_LABEL_LIMIT = 64
export const WORKPLACES = { unknown: '待确认', onsite: '现场办公', hybrid: '混合办公', remote: '远程办公' } as const
export const JOB_STAGES = { inbox: '待筛选', saved: '已收藏', applied: '已投递', interview: '面试中', offer: '已获录用邀约', rejected: '已拒绝', closed: '已归档' } as const
export const INTERVIEW_STATES = { scheduled: '已安排', awaiting: '待回复', completed: '已完成', cancelled: '已取消' } as const
export const INTERVIEW_LIMITS = { rounds: 24, reschedules: 12, label: 40, result: 1000, nextStep: 240 } as const
// These keys are kept only to read and round-trip existing V1 backups.
const OPENING_STAGES = { open: '招聘中', paused: '已暂停', closed: '已关闭' } as const
const CANDIDATE_STAGES = { new: '待查看', screening: '初筛', interview: '面试', offer: '发出邀约', hired: '已录用', closed: '流程结束' } as const
export const PREP_STEPS = { confirmed: '核对岗位信息与招聘方', tailored: '选好简历，检查真实项目证据', reviewed: '检查附件和投递文案' } as const
export const ORDER = { newest: '最近添加', fit: '偏好匹配', salary: '月薪下限' } as const

export type Source = keyof typeof SOURCES
export type Platform = Exclude<Source, 'manual'>
export type ActionChannel = keyof typeof ACTION_CHANNELS
type ManualApplicationSignal = 'confirmed' | 'review'
export type ApplicationSignal = keyof typeof APPLICATION_SIGNALS
export type ManualActionDraft = {
  day: string; channel: ActionChannel; kind: keyof typeof MANUAL_ACTION_KINDS
  result: keyof typeof MANUAL_ACTION_RESULTS; resumeLabel: string; resumeVersionId?: string
}
export type ManualAction = ManualActionDraft & { jobId: string; title: string; company: string; replyOn?: string }
export const FEEDBACK_KINDS = {
  resume: '索要简历', question: '招聘方追问', invite: '面试邀请', reject: '暂不合适', offer: '录用邀约', unknown: '待判断',
} as const
export type Feedback = { day: string; category: keyof typeof FEEDBACK_KINDS; handled: boolean; applicationKey?: string }
export type Workplace = keyof typeof WORKPLACES
export type JobStage = keyof typeof JOB_STAGES
export type InterviewState = keyof typeof INTERVIEW_STATES
type Appointment = { date: string; time: string }
export type InterviewDraft = Appointment & {
  id: string; label: string; state: InterviewState; result: string; nextStep: string; followUp: string
}
export const STORY_FIELDS = {
  question: '面试问题', context: '情境与任务', action: '本人行动', result: '实际结果', learning: '下次改进',
} as const
export type InterviewStory = Record<keyof typeof STORY_FIELDS, string>
export const STORY_LIMITS = { question: 500, context: 600, action: 1200, result: 600, learning: 500 } as const
export type InterviewRound = InterviewDraft & { reschedules: Appointment[]; applicationKey?: string; story?: InterviewStory }
type OpeningStage = keyof typeof OPENING_STAGES
type CandidateStage = keyof typeof CANDIDATE_STAGES
export type PrepStep = keyof typeof PREP_STEPS
export type JobDraft = {
  title: string; company: string; location: string; salary: string; workplace: Workplace
  experience: string; degree: string; skills: string; description: string; url: string
}
export const JD_SOURCES = {
  DETAIL: '岗位详情', CARD: '招聘卡片', SUMMARY: '平台摘要', TRUNCATED: '原文已截断',
  MISSING: '缺少岗位说明', LEGACY: '历史资料，完整度未知',
} as const
export const TRACE_KINDS = {
  CONTACT_CLICK: '已点击沟通 · 待核实', APPLICATION_CLICK: '已点击申请 · 待核实',
  BATCH_REPORTED: '平台报告整批成功',
} as const
export type DeliveryTrace = {
  day: string; kind: keyof typeof TRACE_KINDS; resumeVersionId: string; resumeLabel: string
  jdSummary: string; jdSource: keyof typeof JD_SOURCES; greetingDraft: string
}
export type Job = JobDraft & {
  id: string; source: Source; sourceApplied: boolean; createdAt: string; stage: JobStage
  appliedOn: string; followUp: string; note: string; resumeId: string; prep: PrepStep[]
  interviews?: InterviewRound[]
  messages?: Feedback[]
  deliveryTrace?: DeliveryTrace
  /** 本机平台状态的只读投影，不写入进度或备份。 */
  sourceClosed?: boolean
}
export type Filters = {
  query: string; exclude: string; location: string; source: Source | 'any'; stage: JobStage | 'any'
  workplace: Workplace | 'any'; minimumK: string; includeUnknownSalary: boolean; order: keyof typeof ORDER
}
export type Preferences = { roles: string; location: string; skills: string; minimumK: string; workplace: Workplace | 'any' }
export type Resume = { id: string; name: string; target: string; summary: string; skills: string; evidence: string }
type Opening = {
  id: string; title: string; team: string; location: string; salary: string; workplace: Workplace
  seats: number; stage: OpeningStage; description: string; criteria: string; updatedAt: string
}
type Candidate = {
  id: string; openingId: string; alias: string; source: string; stage: CandidateStage
  followUp: string; evidence: string; updatedAt: string
}
export type Workspace = {
  version: 1; jobs: Job[]; resumes: Resume[]; openings: Opening[]; candidates: Candidate[]
  filters: Filters; preferences: Preferences; searches: { id: string; name: string; filters: Filters }[]
  manualActions?: ManualAction[]
  comparisons?: Comparison[]
}

export const LIMITS = { jobs: 500, resumes: 16, openings: 100, candidates: 500, searches: 16, manualActions: 2_000, bytes: 2_500_000 }
export const RESUME_SECTION_LIMITS = { evidence: 3600, experience: 3600, education: 1000 } as const
const REVIEWED_EVIDENCE_MAX = RESUME_SECTION_LIMITS.evidence + RESUME_SECTION_LIMITS.experience +
  RESUME_SECTION_LIMITS.education + '项目：\n\n工作：\n\n教育：'.length
export const DEFAULT_FILTERS: Filters = {
  query: '', exclude: '', location: '', source: 'any', stage: 'any', workplace: 'any', minimumK: '',
  includeUnknownSalary: false, order: 'newest',
}
export const DEFAULT_PREFERENCES: Preferences = { roles: '', location: '', skills: '', minimumK: '', workplace: 'any' }
export const EMPTY_JOB: JobDraft = { title: '', company: '', location: '', salary: '', workplace: 'unknown', experience: '', degree: '', skills: '', description: '', url: '' }

export function emptyWorkspace(): Workspace {
  return { version: 1, jobs: [], resumes: [], openings: [], candidates: [], filters: { ...DEFAULT_FILTERS }, preferences: { ...DEFAULT_PREFERENCES }, searches: [] }
}

export function normalizeLink(value: string): string {
  const raw = value.trim()
  if (raw.length > 1600 || !/^https:\/\/[^/\s]/i.test(raw) || /[\s\\]/.test(raw)) return ''
  try {
    const url = new URL(raw)
    return url.protocol === 'https:' && !url.username && !url.password && url.href.length <= 1600 ? url.href : ''
  } catch {
    return '' // Invalid or incomplete URLs are not actionable.
  }
}

export function bossPostingId(raw: string) {
  return /^https:\/\/www\.zhipin\.com\/job_detail\/([\w-]{1,128})\.html(?:[?#][^\s]*)?$/.exec(raw)?.[1]
}

export function withBossClosures(data: Workspace, closed: ReadonlySet<string>): Workspace {
  if (!closed.size) return data
  const jobs = data.jobs.map(job => {
    const id = job.source === 'boss' && bossPostingId(job.url)
    return id && closed.has(id) ? Object.defineProperty({ ...job }, 'sourceClosed', { value: true }) : job
  })
  return { ...data, jobs }
}

function linkKey(raw: string): string {
  const safe = normalizeLink(raw)
  if (!safe) return ''
  const url = new URL(safe)
  for (const param of [...url.searchParams.keys()]) {
    if (/^(utm_.+|gclid|fbclid)$/i.test(param)) url.searchParams.delete(param)
  }
  url.searchParams.sort()
  return url.href
}

export function createJob(input: Partial<JobDraft>, id: string, createdAt: string, source: Source = 'manual', sourceApplied = false): Job {
  const read = (name: keyof JobDraft, max: number) => (input[name] ?? '').trim().slice(0, max)
  const title = read('title', 120)
  const company = read('company', 120)
  const url = normalizeLink(input.url || '')
  if (!title || !company) throw new Error('请填写岗位名称和公司。')
  if (input.url?.trim() && !url) throw new Error('请填写有效的 HTTPS 岗位链接，不能带账号或密码。')
  return {
    id, title, company, url, source, sourceApplied, createdAt,
    location: read('location', 100), salary: read('salary', 100), experience: read('experience', 100),
    degree: read('degree', 100), skills: read('skills', 400), description: read('description', 4000),
    workplace: input.workplace ?? 'unknown', stage: sourceApplied ? 'applied' : 'inbox',
    appliedOn: '', followUp: '', note: '', resumeId: '', prep: [],
  }
}

export function addJobs(current: Job[], incoming: Job[]) {
  const byId = new Map(current.map(x => [x.id, x]))
  const links = new Set(current.map(x => linkKey(x.url)).filter(Boolean))
  const added: Job[] = []
  const refreshed = new Set<string>()
  let duplicates = 0
  for (const job of incoming) {
    const url = linkKey(job.url)
    const existing = byId.get(job.id)
    if (existing || (url && links.has(url))) {
      duplicates++
      // A link-only deduplication cannot establish which source record was marked as submitted.
      if (existing?.source === job.source && job.source !== 'manual' && job.sourceApplied && !existing.sourceApplied) {
        refreshed.add(job.id)
      }
      continue
    }
    added.push(job)
    byId.set(job.id, job)
    if (url) links.add(url)
  }
  if (current.length + added.length > LIMITS.jobs) throw new Error('岗位数量超过本机上限（500 条）。请先备份并整理旧记录。')
  const jobs = [...added, ...current].map(job => refreshed.has(job.id) ? { ...job, sourceApplied: true } : job)
  return { jobs, added: added.length, duplicates, refreshedSources: refreshed.size }
}

export function updateJobDetails(current: Job[], id: string, draft: JobDraft) {
  const before = current.find(x => x.id === id)
  if (!before) throw new Error('这条岗位记录已被移除。')
  const next = createJob(draft, id, before.createdAt, before.source, before.sourceApplied)
  const url = linkKey(next.url)
  if (url && current.some(x => x.id !== id && linkKey(x.url) === url)) throw new Error('此渠道链接已存在于另一条岗位记录。')
  return current.map(x => x.id === id ? {
    ...next, stage: x.stage, appliedOn: x.appliedOn, followUp: x.followUp, note: x.note, resumeId: x.resumeId, prep: x.prep,
    ...(x.deliveryTrace ? { deliveryTrace: x.deliveryTrace } : {}),
    ...(x.interviews ? { interviews: x.interviews } : {}),
    ...(x.messages ? { messages: x.messages } : {}),
  } : x)
}

const JD_LABELS = {
  职位: 'title', 岗位: 'title', 岗位名称: 'title', 职位名称: 'title', 招聘岗位: 'title',
  公司: 'company', 公司名称: 'company', 企业名称: 'company',
  地点: 'location', 工作地点: 'location', 城市: 'location',
  薪资: 'salary', 薪资范围: 'salary', 薪资待遇: 'salary',
  技能: 'skills', 技能关键词: 'skills', 经验要求: 'experience', 学历要求: 'degree',
  链接: 'url', 原渠道链接: 'url', 投递链接: 'url',
} as const

export function extractJobFields(text: string): Partial<JobDraft> {
  const fields: Partial<JobDraft> = {}
  for (const line of text.split(/\r?\n/)) {
    const match = line.trim().match(/^([\p{Script=Han}]{1,8})\s*[:：]\s*(\S.*)$/u)
    if (!match || !Object.hasOwn(JD_LABELS, match[1])) continue
    const field = JD_LABELS[match[1] as keyof typeof JD_LABELS]
    const limit = field === 'url' ? 1600 : field === 'skills' ? 400 : field === 'title' || field === 'company' ? 120 : 100
    if (!fields[field] && match[2].trim().length <= limit) fields[field] = field === 'url' ? normalizeLink(match[2]) : match[2].trim()
  }
  return fields
}

export function monthlySalary(raw: string): { minK: number; maxK: number; months: number | null } | null {
  const s = raw.normalize('NFKC').trim().replace(/\s/g, '').replace(/[～~—–至]/g, '-').toLowerCase()
  const k = s.match(/^(\d+(?:\.\d+)?)(?:-(\d+(?:\.\d+)?))?k(?:\/月)?(?:[·.]([1-9]\d?)薪)?$/)
  const rmb = s.match(/^(\d+(?:\.\d+)?)(?:-(\d+(?:\.\d+)?))?(万|千|元)\/月$/)
  const matched = k || rmb
  if (!matched) return null
  const factor = rmb ? ({ 万: 10, 千: 1, 元: 0.001 }[rmb[3]] ?? 1) : 1
  const parsed = k && /^\d+(?:-\d+)?k(?:·[1-9]\d?薪)?$/.test(s) ? parseSalary(s) : undefined
  const minK = parsed?.minK ?? Number(matched[1]) * factor
  const maxK = parsed?.maxK ?? Number(matched[2] ?? matched[1]) * factor
  if (!Number.isFinite(minK) || !Number.isFinite(maxK) || minK <= 0 || maxK < minK) return null
  return { minK, maxK, months: k?.[3] ? Number(k[3]) : null }
}

function normalized(value: string) { return value.normalize('NFKC').trim().toLowerCase() }
function terms(value: string, split = /[,，、；;\r\n]+/u) {
  return [...new Map(value.split(split).map(x => x.trim()).filter(Boolean).map(x => [normalized(x), x])).values()]
}
function includes(text: string, term: string) { return normalized(text).includes(normalized(term)) }
function mentions(text: string, term: string) {
  const needle = normalized(term)
  if (!/^[\x20-\x7E]+$/.test(needle)) return includes(text, term)
  const literal = needle.replace(/[.*+?^$(){}|[\]\\]/g, '\\$&')
  return new RegExp('(?:^|[^a-z0-9_])' + literal + '(?=$|[^a-z0-9_])', 'u').test(normalized(text))
}
function positiveK(value: string) { return /^\d+(?:\.\d+)?$/.test(value) && Number.isFinite(Number(value)) && Number(value) > 0 ? Number(value) : null }

type Check = { id: string; label: string; state: 'met' | 'miss' | 'unknown'; reason: string }
export function matchJob(job: Job, preferences: Preferences) {
  const checks: Check[] = []
  const compare = (id: string, label: string, known: boolean, match: boolean, reason: string, missing: string) =>
    checks.push({ id, label, state: known ? (match ? 'met' : 'miss') : 'unknown', reason: known ? reason : missing })

  const roles = terms(preferences.roles)
  if (roles.length) compare('role', '目标岗位', !!job.title, roles.some(x => includes(job.title, x)), job.title, '岗位名称未提供')
  if (preferences.location.trim()) compare('location', '期望地点', !!job.location, includes(job.location, preferences.location), job.location, '工作地点未提供')
  if (preferences.workplace !== 'any') compare('workplace', '办公方式', job.workplace !== 'unknown', job.workplace === preferences.workplace, WORKPLACES[job.workplace], '岗位未注明办公方式')
  const floor = positiveK(preferences.minimumK)
  if (floor) {
    const salary = monthlySalary(job.salary)
    compare('salary', '最低月薪', !!salary, !!salary && salary.minK >= floor, salary ? job.salary : '', '无可比月薪，需向招聘方确认')
  }
  const described = [job.skills, job.description].filter(Boolean).join('\n')
  for (const skill of terms(preferences.skills).slice(0, 12)) {
    const found = mentions(described, skill)
    compare(`skill:${normalized(skill)}`, skill, !!described, found, found ? '在技能或岗位描述中找到关键词' : '未在已记录的技能或描述中找到', '缺少岗位技能或描述')
  }
  return {
    checks, met: checks.filter(x => x.state === 'met').length,
    missed: checks.filter(x => x.state === 'miss').length, unknown: checks.filter(x => x.state === 'unknown').length,
  }
}

export function filterJobs(jobs: Job[], filters: Filters, preferences: Preferences): Job[] {
  const wanted = terms(filters.query, /[\s,，、；;]+/u)
  const excluded = terms(filters.exclude, /[\s,，、；;]+/u)
  const minimum = positiveK(filters.minimumK)
  return jobs.flatMap(job => {
    const corpus = normalized([job.title, job.company, job.location, job.skills, job.description].join(' '))
    if (!wanted.every(x => corpus.includes(normalized(x))) || excluded.some(x => corpus.includes(normalized(x)))) return []
    if (filters.location.trim() && !includes(job.location, filters.location)) return []
    if (filters.source !== 'any' && job.source !== filters.source) return []
    if (filters.stage !== 'any' && job.stage !== filters.stage) return []
    if (filters.workplace !== 'any' && job.workplace !== filters.workplace) return []
    const salary = monthlySalary(job.salary)
    if (minimum && (salary ? salary.minK < minimum : !filters.includeUnknownSalary)) return []
    const fit = filters.order === 'fit' ? matchJob(job, preferences) : null
    return [{ job, salary: salary?.minK ?? -1, match: fit ? fit.met - fit.missed : 0, met: fit?.met ?? 0, unknown: fit?.unknown ?? 0 }]
  }).sort((a, b) => (
    (filters.order === 'salary' ? b.salary - a.salary : 0) ||
    (filters.order === 'fit' ? b.match - a.match || b.met - a.met || a.unknown - b.unknown : 0) ||
    b.job.createdAt.localeCompare(a.job.createdAt)
  )).map(x => x.job)
}

export function localDateKey(date = new Date()) {
  return [date.getFullYear(), String(date.getMonth() + 1).padStart(2, '0'), String(date.getDate()).padStart(2, '0')].join('-')
}
function dueQueue<T extends { followUp: string; stage: string }>(records: T[], today: string, inactive: string[]): T[] {
  return records.filter(x => x.followUp && x.followUp <= today && !inactive.includes(x.stage)).sort((a, b) => a.followUp.localeCompare(b.followUp))
}
export function isInactiveJobStage(stage: JobStage) { return stage === 'closed' || stage === 'rejected' }
export function jobQueue(records: Job[], today: string) { return dueQueue(records.filter(job => !job.sourceClosed), today, ['closed', 'rejected']) }

export function manualActionKey(row: Pick<ManualAction, 'jobId' | 'day' | 'channel' | 'kind'>) {
  return JSON.stringify([row.jobId, row.day, row.channel, row.kind])
}

export function isConfirmedManualApplication(row: Pick<ManualAction, 'kind' | 'result'> | RecordValue) {
  return row.kind === 'application' && row.result === 'confirmed'
}

export function manualApplicationSignals(records: readonly ManualAction[]) {
  const byJob = new Map<string, ManualApplicationSignal>()
  for (const row of records) {
    if (row.kind !== 'application') continue
    if (row.result === 'confirmed' || (row.result === 'review' && !byJob.has(row.jobId))) byJob.set(row.jobId, row.result)
  }
  return byJob
}

export function jobApplicationSignal(job: Job, manual: ManualApplicationSignal | undefined): ApplicationSignal | undefined {
  if (manual) return manual
  if (job.sourceApplied) return 'imported'
  if (job.appliedOn || job.stage === 'applied') return 'progress'
  if (job.deliveryTrace) return 'review'
}

// A greeting can need follow-up without being evidence of an application.
export function hasJobActivity(job: Job, actions: Workspace['manualActions']) {
  return Boolean(job.followUp || job.interviews?.length || job.messages?.length || jobApplicationSignal(job, undefined) ||
    actions?.some(row => row.jobId === job.id && row.result !== 'failed'))
}

export function isUnreviewedOpportunity(job: Job, signal: ApplicationSignal | undefined) {
  return !job.sourceClosed && !signal && (job.stage === 'inbox' || job.stage === 'saved') &&
    !job.interviews?.some(round => round.state !== 'cancelled')
}

type SimulationHold = Exclude<ApplicationSignal, 'imported'> | 'interview'

export function simulationLocalHolds(data: Pick<Workspace, 'jobs' | 'manualActions'>) {
  const manual = manualApplicationSignals(data.manualActions ?? [])
  const held = new Map<string, SimulationHold>()
  for (const job of data.jobs) {
    if (job.stage !== 'saved' && job.stage !== 'inbox') continue
    const signal = jobApplicationSignal(job, manual.get(job.id))
    // The simulated service already knows about source flags and job stages.
    // The manual ledger, dates and interview details stay in this browser.
    if (signal && signal !== 'imported') held.set(job.id, signal)
    else if (!isUnreviewedOpportunity(job, undefined)) held.set(job.id, 'interview')
  }
  return held
}

function isInterviewApplication(row: ManualAction) {
  return !!row.replyOn && isConfirmedManualApplication(row)
}

export function saveManualAction(data: Workspace, jobId: string, draft: ManualActionDraft, today: string, originalKey?: string,
  expectedMaterial?: Pick<ManualAction, 'resumeLabel' | 'resumeVersionId'>): Workspace {
  const job = data.jobs.find(row => row.id === jobId)
  if (!job) throw new Error('这条岗位记录已被移除。')
  if (typeof draft.resumeLabel !== 'string') throw new Error('简历版本名称格式有误。')
  const next: ManualAction = { jobId, title: job.title, company: job.company, day: draft.day,
    channel: draft.channel, kind: draft.kind, result: draft.result, resumeLabel: draft.resumeLabel.trim() }
  if (!today || !date(today) || !validManualAction(next) || next.day > today) {
    throw new Error('请选择有效的渠道、操作和结果；日期不能晚于今天。')
  }
  const actions = data.manualActions ?? []
  const nextKey = manualActionKey(next)
  const target = actions.find(row => manualActionKey(row) === nextKey)
  const previous = originalKey === undefined ? target : actions.find(row => row.jobId === jobId && manualActionKey(row) === originalKey)
  if (originalKey !== undefined && !previous) throw new Error('原操作记录已不存在，请刷新后重试。')
  if (target && target !== previous) throw new Error('这个岗位同一天同渠道已有相同操作，请更正那条记录。')
  if (expectedMaterial && (previous?.resumeLabel !== expectedMaterial.resumeLabel || previous.resumeVersionId !== expectedMaterial.resumeVersionId)) {
    throw new Error('这条投递的简历版本已在别处更新，请关闭后重新核对。')
  }
  if (draft.resumeVersionId !== undefined) {
    if (!isConfirmedManualApplication(next) || !reviewedSource(draft.resumeVersionId)) {
      throw new Error('只有本人确认的投递可以关联有效的核对版。')
    }
    const name = previous?.resumeVersionId === draft.resumeVersionId ? previous.resumeLabel
      : data.resumes.find(row => row.id === draft.resumeVersionId)?.name
    if (!name?.trim() || name.length > MANUAL_RESUME_LABEL_LIMIT) throw new Error('所选核对版不在当前工作台，请重新选择。')
    next.resumeVersionId = draft.resumeVersionId
    next.resumeLabel = name
  }
  if (!previous) {
    if (actions.length >= LIMITS.manualActions) throw new Error('人工操作记录已达本机上限。请先备份。')
    return { ...data, manualActions: [next, ...actions] }
  }
  if (originalKey === undefined && previous.result === 'confirmed') {
    if (next.result !== 'confirmed' || (next.resumeLabel && next.resumeLabel !== previous.resumeLabel) ||
      (next.resumeVersionId && next.resumeVersionId !== previous.resumeVersionId)) {
      throw new Error('这条操作已经确认发出；如需改结果或版本，请在原记录点「更正」。')
    }
    return data
  }
  const sameAction = manualActionKey(previous) === nextKey
  if (previous.replyOn && (!sameAction || next.result !== previous.result)) {
    throw new Error('这条投递已有回复登记；如要更改日期、渠道、类型或结果，请先清除回复日期。')
  }
  if (sameAction && previous.result === next.result && previous.resumeLabel === next.resumeLabel && previous.resumeVersionId === next.resumeVersionId) return data
  const saved: ManualAction = { ...next, title: previous.title, company: previous.company }
  if (previous.replyOn) saved.replyOn = previous.replyOn
  return { ...data, manualActions: actions.map(row => row === previous ? saved : row) }
}

export function attributeManualResumeVersion(data: Workspace, original: Pick<ManualAction,
  'jobId' | 'day' | 'channel' | 'kind' | 'resumeLabel' | 'resumeVersionId'>, resumeVersionId: string, today: string): Workspace {
  const key = manualActionKey(original)
  const target = data.manualActions?.find(row => manualActionKey(row) === key)
  if (!target || !isConfirmedManualApplication(target) || target.resumeVersionId) {
    throw new Error('这条投递的状态或版本已变更，请关闭后查看最新记录。')
  }
  if (!resumeVersionId) throw new Error('请选择当时实际提交的核对版。')
  return saveManualAction(data, target.jobId, { ...target, resumeVersionId }, today, key, original)
}

export function saveManualReply(data: Workspace, original: Pick<ManualAction, 'jobId' | 'day' | 'channel' | 'kind' | 'replyOn'>,
  replyOn: string, today: string): Workspace {
  const actions = data.manualActions ?? []
  const signature = manualActionKey(original)
  const target = actions.find(row => manualActionKey(row) === signature)
  if (!target || !isConfirmedManualApplication(target) || !data.jobs.some(job => job.id === target.jobId)) {
    throw new Error('没有找到可登记回复的本人确认投递，请关闭后重试。')
  }
  if (!today || !date(today) || (replyOn !== '' && (!validReplyDate(target.day, replyOn) || replyOn > today))) {
    throw new Error('请选择不早于原投递且不晚于今天的有效回复日期。')
  }
  const { replyOn: current, ...application } = target
  if ((current ?? '') === replyOn) return data
  if (current !== original.replyOn) throw new Error('这条回复已在别处更新，请关闭后重新打开。')
  if (data.jobs.some(job => job.id === target.jobId &&
    job.messages?.some(m => m.applicationKey === signature && (!replyOn || replyOn > m.day)))) {
    throw new Error('这条投递已关联招聘消息，首次回复不能清空或晚于已登记的消息。')
  }
  if (!replyOn && data.jobs.some(job => job.id === target.jobId &&
    job.interviews?.some(round => round.applicationKey === signature))) {
    throw new Error('这条回复已关联面试。请先解除面试与投递的关联，再清除回复日期。')
  }
  const saved = replyOn ? { ...application, replyOn } : application
  return { ...data, manualActions: actions.map(row => row === target ? saved : row) }
}

export function manualReviewQueue(records: readonly ManualAction[], jobs: readonly Job[]) {
  const active = new Set(jobs.filter(job => !isInactiveJobStage(job.stage)).map(job => job.id))
  return records.filter(row => row.result === 'review' && active.has(row.jobId))
    .sort((a, b) => a.day.localeCompare(b.day))
}

export function resolveManualAction(data: Workspace, originalKey: string, result: string, today: string): Workspace {
  if (result !== 'confirmed' && result !== 'failed') throw new Error('请先选择核实后的结果。')
  const actions = data.manualActions ?? []
  const pending = actions.find(row => manualActionKey(row) === originalKey)
  if (pending?.result !== 'review' || !data.jobs.some(job => job.id === pending.jobId && !isInactiveJobStage(job.stage))) {
    throw new Error('这条操作已不在待核实队列，请关闭窗口查看最新状态。')
  }
  if (!today || !date(today) || pending.day > today) throw new Error('请先到岗位详情核对操作日期，日期不能晚于今天。')
  return { ...data, manualActions: actions.map(row => row === pending ? { ...row, result } : row) }
}

type ActionCounts = Record<keyof typeof MANUAL_DAILY_TOTAL_LABELS, number>
const emptyActionCounts = (): ActionCounts => ({ greetings: 0, applications: 0, failed: 0, review: 0 })

function summarizeManualActions(rows: ManualAction[]) {
  const total = emptyActionCounts()
  const counts = new Map<ActionChannel, ActionCounts>()
  for (const row of rows) {
    const channel = counts.get(row.channel) ?? emptyActionCounts()
    const field = row.result === 'confirmed' ? (row.kind === 'greeting' ? 'greetings' : 'applications') : row.result
    channel[field]++
    total[field]++
    counts.set(row.channel, channel)
  }
  const channels = [...counts].map(([channel, values]) => ({ channel, ...values }))
  return { rows, total, channels }
}

export function manualDaily(records: readonly ManualAction[], day: string) {
  return summarizeManualActions(records.filter(row => row.day === day))
}

export function manualDailySummary(day: string, { total, channels }: Pick<ReturnType<typeof manualDaily>, 'total' | 'channels'>) {
  if (!day || !date(day)) return ''
  const counts = (values: ActionCounts) => (Object.keys(MANUAL_DAILY_TOTAL_LABELS) as (keyof ActionCounts)[])
    .map(key => `${MANUAL_DAILY_TOTAL_LABELS[key]} ${values[key]}`).join(' · ')
  return [
    `Get Job 人工操作日报｜${day}`,
    `合计：${counts(total)}`,
    ...(channels.length ? channels.map(row => `${ACTION_CHANNELS[row.channel]}：${counts(row)}`) : ['当天没有人工操作记录。']),
  ].join('\n')
}

type ResumeOutcome = { row: ManualAction; replied: boolean; interviewed: boolean }
export type ResumeVersionOutcomes = {
  versionId: string; label: string; applications: ResumeOutcome[]; replyCount: number; interviewCount: number
}

function summarizeResumeOutcomes(rows: readonly ManualAction[], jobs: readonly Job[], today: string) {
  const jobsById = new Map(jobs.map(job => [job.id, job]))
  const groups = new Map<string, ResumeVersionOutcomes>()
  const unlinked: ManualAction[] = []
  const confirmed = rows.filter(isConfirmedManualApplication).sort((a, b) =>
    b.day.localeCompare(a.day) || manualActionKey(a).localeCompare(manualActionKey(b)))
  for (const row of confirmed) {
    const versionId = row.resumeVersionId
    if (!versionId) { unlinked.push(row); continue }
    const group = groups.get(versionId) ?? { versionId, label: row.resumeLabel, applications: [], replyCount: 0, interviewCount: 0 }
    const replied = !!row.replyOn && row.replyOn <= today
    const key = manualActionKey(row)
    const interviewed = replied && (jobsById.get(row.jobId)?.interviews?.some(round =>
      round.applicationKey === key && round.state !== 'cancelled') ?? false)
    group.applications.push({ row, replied, interviewed })
    group.replyCount += Number(replied)
    group.interviewCount += Number(interviewed)
    groups.set(versionId, group)
  }
  const versions = [...groups.values()].sort((a, b) => b.applications.length - a.applications.length ||
    a.label.localeCompare(b.label) || a.versionId.localeCompare(b.versionId))
  return { unlinked, versions }
}

export function manualFollowUpCandidates(records: readonly ManualAction[], jobs: readonly Job[], today: string) {
  const latest = new Map<string, { day: string; channels: Set<ActionChannel> }>()
  for (const row of records) {
    if (!isConfirmedManualApplication(row) || row.day > today) continue
    const prior = latest.get(row.jobId)
    if (!prior || row.day > prior.day) latest.set(row.jobId, { day: row.day, channels: new Set([row.channel]) })
    else if (row.day === prior.day) prior.channels.add(row.channel)
  }
  return jobs.flatMap(job => {
    const evidence = latest.get(job.id)
    if (!evidence || job.sourceClosed || isInactiveJobStage(job.stage) || job.stage === 'interview' || job.stage === 'offer' ||
      job.followUp > today || job.interviews?.some(round => round.state !== 'cancelled')) return []
    return [{ job, day: evidence.day, channels: [...evidence.channels].sort() }]
  }).sort((a, b) => Number(!a.job.followUp) - Number(!b.job.followUp) ||
    a.job.followUp.localeCompare(b.job.followUp) || a.day.localeCompare(b.day) || a.job.id.localeCompare(b.job.id))
}

export function manualUnscheduledFollowUps(records: readonly ManualAction[], jobs: readonly Job[], today: string) {
  if (!today || !date(today)) return []
  return manualFollowUpCandidates(records, jobs.filter(job => !job.followUp), today)
}

export function manualWeeklyReview(records: readonly ManualAction[], jobs: readonly Job[], today: string) {
  if (!today || !date(today)) return null
  // Shift a date key by calendar days without depending on the local day's length.
  const firstDay = new Date(`${today}T00:00:00.000Z`)
  firstDay.setUTCDate(firstDay.getUTCDate() - 6)
  const start = firstDay.toISOString().slice(0, 10)
  if (!date(start)) return null
  const { rows, total, channels } = summarizeManualActions(records.filter(row => row.day >= start && row.day <= today))
  const replies = records.filter((row): row is ManualAction & { replyOn: string } =>
    row.replyOn !== undefined && row.replyOn >= start && row.replyOn <= today && isConfirmedManualApplication(row))
    .sort((a, b) => b.replyOn.localeCompare(a.replyOn))
  const followUps = manualFollowUpCandidates(rows, jobs, today)
  return { start, total, channels, followUps, replies, resumeOutcomes: summarizeResumeOutcomes(rows, jobs, today) }
}

export function saveInterview(job: Job, draft: InterviewDraft): Job {
  const rounds = job.interviews ?? []
  const previous = rounds.find(row => row.id === draft.id)
  if (!previous && rounds.length >= INTERVIEW_LIMITS.rounds) throw new Error('这个岗位的面试轮次已达本机上限。')
  const reschedules = previous ? [...previous.reschedules] : []
  if (previous && (previous.date !== draft.date || previous.time !== draft.time)) {
    if (reschedules.length >= INTERVIEW_LIMITS.reschedules) throw new Error('本轮改期记录已达上限，请另记一轮并保留历史。')
    reschedules.push({ date: previous.date, time: previous.time })
  }
  const next: InterviewRound = {
    id: draft.id, date: draft.date, time: draft.time, state: draft.state, followUp: draft.followUp,
    label: draft.label.trim(), result: draft.result.trim(), nextStep: draft.nextStep.trim(), reschedules,
  }
  if (previous?.applicationKey) next.applicationKey = previous.applicationKey
  if (previous?.story) next.story = previous.story
  if (!validInterview(next)) throw new Error('请填写轮次名称和有效日期，并核对时间和内容长度。')
  return { ...job, interviews: previous ? rounds.map(row => row.id === draft.id ? next : row) : [...rounds, next] }
}

const storyKeys = Object.keys(STORY_FIELDS) as (keyof InterviewStory)[]

export function setInterviewStory(data: Workspace, jobId: string, roundId: string,
  story: InterviewStory | null, expected?: InterviewStory): Workspace {
  const job = data.jobs.find(row => row.id === jobId)
  const round = job?.interviews?.find(row => row.id === roundId)
  if (!job || !round) throw new Error('面试轮次已不存在，请重新打开岗位。')
  if (storyKeys.some(key => round.story?.[key] !== expected?.[key])) throw new Error('面试故事已变化，请重新打开并核对。')
  if (story !== null && !validStory(story)) throw new Error('请核对面试故事的必填项和字数。')
  const updated = { ...round }
  if (story) updated.story = { ...story }
  else delete updated.story
  return { ...data, jobs: data.jobs.map(row => row === job
    ? { ...job, interviews: job.interviews?.map(item => item === round ? updated : item) } : row) }
}

export function storyText(story: InterviewStory) {
  return storyKeys.filter(key => story[key]).map(key => STORY_FIELDS[key] + '：' + story[key]).join('\n')
}

export function interviewStories(jobs: readonly Job[], query: string) {
  const term = query.trim().toLowerCase()
  return jobs.flatMap(job => (job.interviews ?? []).flatMap(round => {
    if (!round.story) return []
    const text = storyText(round.story)
    return [job.company, job.title, round.label, text].some(part => part.toLowerCase().includes(term))
      ? [{ job, round, text }] : []
  })).sort((a, b) => b.round.date.localeCompare(a.round.date))
}

export function setInterviewApplication(data: Workspace, jobId: string, roundId: string, applicationKey: string, expectedKey = ''): Workspace {
  const job = data.jobs.find(entry => entry.id === jobId)
  const rounds = job?.interviews ?? []
  const round = rounds.find(entry => entry.id === roundId)
  if (!round) throw new Error('面试轮次已不存在，请重新打开岗位。')
  const { applicationKey: current = '', ...details } = round
  if (current === applicationKey) return data
  if (current !== expectedKey) throw new Error('这一轮的关联已改变，请核对后重试。')
  if (applicationKey && !data.manualActions?.some(row => row.jobId === jobId &&
    isInterviewApplication(row) && manualActionKey(row) === applicationKey)) {
    throw new Error('只能关联该岗位一条已有回复的人工投递。')
  }
  const linked = applicationKey ? { ...details, applicationKey } : details
  return { ...data, jobs: data.jobs.map(entry => entry === job
    ? { ...entry, interviews: rounds.map(row => row === round ? linked : row) } : entry) }
}

export function addInterviewFromReply(data: Workspace,
  original: Pick<ManualAction, 'jobId' | 'day' | 'channel' | 'kind' | 'replyOn'>, draft: InterviewDraft): Workspace {
  const job = data.jobs.find(entry => entry.id === original.jobId)
  if (!job || job.stage === 'closed') throw new Error('岗位已移除或归档，未新增面试。')
  if (job.stage === 'rejected') throw new Error('岗位已标记为已拒绝，未新增面试。')
  const applicationKey = manualActionKey(original)
  const application = data.manualActions?.find(row => manualActionKey(row) === applicationKey)
  if (!application || !isInterviewApplication(application) || application.replyOn !== original.replyOn) {
    throw new Error('原投递的回复已在别处更新或无法找到。请重新打开记录核对；本次未保存。')
  }
  const rounds = job.interviews ?? []
  if (rounds.some(round => round.id === draft.id)) throw new Error('该面试已存在，本次未重复保存。')
  const updated = saveInterview(job, draft)
  const comparable = (label: string) => label.normalize('NFKC').trim().toLowerCase()
  if (rounds.some(round => round.state !== 'cancelled' && round.date === draft.date && round.time === draft.time &&
    comparable(round.label) === comparable(draft.label))) {
    throw new Error('已有同名同时间的面试。可改用「关联面试」选择已有轮次，或核对新安排。')
  }
  return setInterviewApplication({ ...data, jobs: data.jobs.map(entry => entry === job ? updated : entry) },
    job.id, draft.id, applicationKey)
}

export type InterviewTask = { job: Job; round: InterviewRound }

export function interviewAgenda(jobs: Job[], today: string) {
  const tasks = today ? jobs.filter(job => !isInactiveJobStage(job.stage)).flatMap(job =>
    (job.interviews ?? []).map(round => ({ job, round }))) : []
  const scheduled = tasks.filter(({ round }) => round.state === 'scheduled').sort((a, b) =>
    a.round.date.localeCompare(b.round.date) || (a.round.time || '24:00').localeCompare(b.round.time || '24:00'))
  const awaiting = tasks.filter(({ round }) => round.state === 'awaiting').sort((a, b) =>
    (a.round.followUp || '9999-12-31').localeCompare(b.round.followUp || '9999-12-31'))
  return {
    upcoming: scheduled.filter(({ round }) => round.date >= today),
    overdue: scheduled.filter(({ round }) => round.date < today),
    awaiting,
  }
}

export type TodayFollowUpUrgency = 0 | 1 | 2
export type TodayFollowUpAction = 'schedule' | 'interview' | 'follow-up' | 'reply' | 'verify'
export type TodayFollowUpReason = {
  kind: 'overdue_follow_up' | 'today_follow_up' | 'today_interview' | 'overdue_interview' | 'overdue_reply' | 'today_reply' | 'awaiting_reply' | 'unscheduled_application' | 'message' | 'verify'
  roundId?: string
  urgency: TodayFollowUpUrgency
  label: string
  detail?: string
}
export type TodayFollowUpItem = {
  job: Job
  urgency: TodayFollowUpUrgency
  sortDate: string
  reasons: TodayFollowUpReason[]
  action: TodayFollowUpAction
}

/** Merge overdue/due follow-ups, actionable interview rounds, and unscheduled confirmed applications by exact job.id. */
export function todayFollowUps(data: Pick<Workspace, 'jobs' | 'manualActions'>, today: string): TodayFollowUpItem[] {
  if (!today || !date(today)) return []

  const byId = new Map<string, {
    job: Job; urgency: TodayFollowUpUrgency; sortDate: string; reasons: TodayFollowUpReason[]
    hasInterview: boolean; hasUnscheduled: boolean; hasDueDate: boolean
  }>()

  const record = (job: Job, reason: TodayFollowUpReason, sortDate: string, flags: { interview?: boolean; unscheduled?: boolean; due?: boolean }) => {
    const existing = byId.get(job.id)
    if (!existing) {
      byId.set(job.id, {
        job, urgency: reason.urgency, sortDate, reasons: [reason],
        hasInterview: !!flags.interview, hasUnscheduled: !!flags.unscheduled, hasDueDate: !!flags.due,
      })
      return
    }
    existing.reasons.push(reason)
    if (reason.urgency < existing.urgency || (reason.urgency === existing.urgency && sortDate < existing.sortDate)) {
      existing.urgency = reason.urgency
      existing.sortDate = sortDate
    }
    if (flags.interview) existing.hasInterview = true
    if (flags.unscheduled) existing.hasUnscheduled = true
    if (flags.due) existing.hasDueDate = true
  }

  for (const job of jobQueue(data.jobs, today)) {
    const overdue = job.followUp < today
    record(job, {
      kind: overdue ? 'overdue_follow_up' : 'today_follow_up',
      urgency: overdue ? 0 : 1,
      label: overdue ? `跟进已逾期 · ${job.followUp}` : '今日跟进',
    }, job.followUp, { due: true })
  }

  const agenda = interviewAgenda(data.jobs, today)
  for (const { job, round } of agenda.upcoming) {
    if (round.date !== today) break
    record(job, {
      kind: 'today_interview', roundId: round.id, urgency: 0,
      label: `${round.label} · 今天 ${round.time || '时间待定'}`,
      detail: round.nextStep || undefined,
    }, today + 'T' + (round.time || '24:00'), { interview: true })
  }
  for (const { job, round } of agenda.overdue) {
    record(job, {
      kind: 'overdue_interview', roundId: round.id,
      urgency: 0,
      label: `${round.label} · 面试已过期（${round.date}）`,
      detail: round.nextStep || undefined,
    }, round.date, { interview: true })
  }
  for (const { job, round } of agenda.awaiting) {
    if (round.followUp && round.followUp > today) continue
    if (round.followUp && round.followUp < today) {
      record(job, {
        kind: 'overdue_reply', roundId: round.id,
        urgency: 0,
        label: `${round.label} · 待回复已逾期（${round.followUp}）`,
        detail: round.nextStep || undefined,
      }, round.followUp, { interview: true })
    } else if (round.followUp === today) {
      record(job, {
        kind: 'today_reply', roundId: round.id,
        urgency: 1,
        label: `${round.label} · 今日待回复`,
        detail: round.nextStep || undefined,
      }, today, { interview: true })
    } else {
      record(job, {
        kind: 'awaiting_reply', roundId: round.id,
        urgency: 2,
        label: `${round.label} · 待回复（未设回访日）`,
        detail: round.nextStep || undefined,
      }, round.date || '9999-12-31', { interview: true })
    }
  }

  for (const candidate of manualUnscheduledFollowUps(data.manualActions ?? [], data.jobs, today)) {
    const channelText = candidate.channels.map(channel => ACTION_CHANNELS[channel]).join('、')
    record(candidate.job, {
      kind: 'unscheduled_application',
      urgency: 2,
      label: `已投未设跟进 · ${candidate.day}（${channelText}）`,
    }, candidate.day, { unscheduled: true })
  }

  return [...byId.values()]
    .map(entry => ({
      job: entry.job,
      urgency: entry.urgency,
      sortDate: entry.sortDate,
      reasons: entry.reasons.sort((a, b) => a.urgency - b.urgency),
      action: (entry.hasUnscheduled && !entry.hasDueDate && !entry.hasInterview
        ? 'schedule'
        : entry.hasInterview && !entry.hasDueDate
          ? 'interview'
          : 'follow-up') as TodayFollowUpAction,
    }))
    .sort((a, b) => a.urgency - b.urgency || a.sortDate.localeCompare(b.sortDate) || a.job.id.localeCompare(b.job.id))
}

export function setJobStage(job: Job, stage: JobStage, today: string): Job {
  return { ...job, stage, appliedOn: stage === 'applied' && !job.appliedOn ? today : job.appliedOn }
}

type JobProgress = Pick<Job, 'stage' | 'followUp' | 'note'>

export function mergeJobProgress(job: Job, opened: JobProgress, draft: JobProgress, today: string): Job {
  function merge<K extends keyof JobProgress>(key: K, label: string): JobProgress[K] {
    if (draft[key] === opened[key] || draft[key] === job[key]) return job[key]
    if (job[key] !== opened[key]) throw new Error(`「${label}」已在别处修改。本次未保存，请保留草稿并打开最新记录核对。`)
    return draft[key]
  }
  const stage = merge('stage', '求职进度')
  return { ...(stage === job.stage ? job : setJobStage(job, stage, today)),
    followUp: merge('followUp', '下一次跟进'), note: merge('note', '跟进备注') }
}

export function sameResumeMaterial(a: Resume | undefined, b: Resume | undefined) {
  if (!a || !b) return a === b
  return a.id === b.id && a.name === b.name && a.target === b.target && a.summary === b.summary &&
    a.skills === b.skills && a.evidence === b.evidence
}

export function resumeIndependentPrep(prep: readonly PrepStep[]) { return prep.filter(step => step === 'confirmed') }

export function resetJobResumePrep(job: Job, resumeId = job.resumeId): Job {
  return { ...job, resumeId, prep: resumeIndependentPrep(job.prep) }
}

export function removeWorkspaceResume(data: Workspace, row: Resume): Workspace {
  if (!sameResumeMaterial(data.resumes.find(r => r.id === row.id), row)) {
    throw new Error('这份简历已在别处修改或移除，请重新核对。')
  }
  return {
    ...data,
    resumes: data.resumes.filter(r => r.id !== row.id),
    jobs: data.jobs.map(job => job.resumeId === row.id ? resetJobResumePrep(job, '') : job),
  }
}

export function safeCopyText(text: string) { return text.trim() }

export function resumeEvidence(job: Job, resume: Resume) {
  const corpus = [resume.skills, resume.summary, resume.evidence].join('\n')
  return terms(job.skills).slice(0, 12).map(skill => ({ skill, found: mentions(corpus, skill) }))
}

export function buildPitch(job: Job, resume: Resume | undefined) {
  if (!resume || !(resume.evidence.trim() || resume.summary.trim() || resume.skills.trim())) return ''
  return [
    '您好，我想应聘' + job.company + '的' + job.title + '岗位。',
    resume.summary.trim(),
    resume.skills.trim() ? '我的相关技能：' + resume.skills.trim() + '。' : '',
    resume.evidence.trim() ? '可供参考的项目经历：\n' + resume.evidence.trim() : '',
    '如有机会，期待与您进一步沟通。谢谢！',
  ].filter(Boolean).join('\n\n')
}
export function resumeText(resume: Resume) {
  return [resume.name, resume.target ? '求职目标：' + resume.target : '', resume.summary && '简介\n' + resume.summary, resume.skills && '技能\n' + resume.skills, resume.evidence && '项目经历\n' + resume.evidence].filter(Boolean).join('\n\n')
}

type RecordValue = Record<string, unknown>
export const isRecord = (v: unknown): v is RecordValue => !!v && typeof v === 'object' && !Array.isArray(v)
const isText = (s: unknown, max: number) => typeof s === 'string' && s.length <= max
const fields = (v: RecordValue, names: Record<string, number>) => Object.entries(names).every(([k, max]) => isText(v[k], max))
const key = (v: unknown, options: object) => typeof v === 'string' && Object.hasOwn(options, v)
const orAny = (v: unknown, options: object) => v === 'any' || key(v, options)
export const isWorkspaceId = (v: unknown): v is string => typeof v === 'string' && /^[\w:-]{1,100}$/.test(v)
const required = (v: unknown) => typeof v === 'string' && !!v.trim()
const stamp = (v: unknown) => typeof v === 'string' && /^\d{4}-\d\d-\d\dT\d\d:\d\d:\d\d\.\d{3}Z$/.test(v) && Number.isFinite(Date.parse(v))
const date = (v: unknown) => {
  if (v === '') return true
  if (typeof v !== 'string' || !/^\d{4}-\d\d-\d\d$/.test(v)) return false
  const parsed = new Date(v + 'T00:00:00.000Z')
  return Number.isFinite(parsed.getTime()) && parsed.toISOString().slice(0, 10) === v
}
const floor = (v: unknown) => v === '' || (typeof v === 'string' && v.length <= 10 && positiveK(v) !== null)
const safeLink = (v: unknown) => v === '' || (typeof v === 'string' && normalizeLink(v) === v)
const validReplyDate = (day: string, replyOn: unknown) =>
  typeof replyOn === 'string' && replyOn !== '' && date(replyOn) && replyOn >= day

function validManualAction(row: unknown): row is ManualAction {
  return isRecord(row) && Object.keys(row).length === 8 + Number(Object.hasOwn(row, 'replyOn')) + Number(Object.hasOwn(row, 'resumeVersionId')) &&
    isWorkspaceId(row.jobId) &&
    required(row.title) && required(row.company) &&
    fields(row, { title: 120, company: 120, resumeLabel: MANUAL_RESUME_LABEL_LIMIT }) &&
    typeof row.day === 'string' && row.day !== '' && date(row.day) && key(row.channel, ACTION_CHANNELS) &&
    key(row.kind, MANUAL_ACTION_KINDS) && key(row.result, MANUAL_ACTION_RESULTS) &&
    (!Object.hasOwn(row, 'replyOn') || (isConfirmedManualApplication(row) && validReplyDate(row.day, row.replyOn))) &&
    (!Object.hasOwn(row, 'resumeVersionId') || (isConfirmedManualApplication(row) && required(row.resumeLabel) && !!reviewedSource(row.resumeVersionId)))
}

function validateManualActions(value: unknown) {
  if (!Array.isArray(value) || value.length > LIMITS.manualActions) throw new Error('人工操作记录格式不符或数量超出上限。')
  const seen = new Set<string>()
  for (const row of value) {
    if (!validManualAction(row)) throw new Error('人工操作记录格式不符。')
    const signature = manualActionKey(row)
    if (seen.has(signature)) throw new Error('备份含重复的人工操作记录。')
    seen.add(signature)
  }
}

function validAppointment(value: unknown) {
  return isRecord(value) && value.date !== '' && date(value.date) && typeof value.time === 'string' &&
    (value.time === '' || /^(?:[01][0-9]|2[0-3]):[0-5][0-9]$/.test(value.time))
}

function validStory(value: unknown): value is InterviewStory {
  return isRecord(value) && Object.keys(value).length === storyKeys.length && fields(value, STORY_LIMITS) &&
    required(value.question) && required(value.context) && required(value.action) && required(value.result)
}

function validInterview(row: RecordValue) {
  return isWorkspaceId(row.id) && required(row.label) && fields(row, {
    label: INTERVIEW_LIMITS.label, result: INTERVIEW_LIMITS.result, nextStep: INTERVIEW_LIMITS.nextStep,
  }) && key(row.state, INTERVIEW_STATES) && validAppointment(row) && date(row.followUp) &&
    Array.isArray(row.reschedules) && row.reschedules.length <= INTERVIEW_LIMITS.reschedules && row.reschedules.every(validAppointment) &&
    (!Object.hasOwn(row, 'story') || validStory(row.story)) &&
    (!Object.hasOwn(row, 'applicationKey') || (required(row.applicationKey) && isText(row.applicationKey, 180)))
}

function validInterviews(value: unknown) {
  if (!Array.isArray(value) || value.length > INTERVIEW_LIMITS.rounds) return false
  const identifiers = new Set<unknown>()
  for (const row of value) {
    if (!isRecord(row) || !validInterview(row) || identifiers.has(row.id)) return false
    identifiers.add(row.id)
  }
  return true
}

function validFilters(v: unknown) {
  return isRecord(v) && fields(v, { query: 160, exclude: 160, location: 100 }) && floor(v.minimumK) &&
    orAny(v.source, SOURCES) && orAny(v.stage, JOB_STAGES) && orAny(v.workplace, WORKPLACES) &&
    key(v.order, ORDER) && typeof v.includeUnknownSalary === 'boolean'
}
function validTrace(v: unknown) {
  return isRecord(v) && Object.keys(v).length === 7 && key(v.kind, TRACE_KINDS) && key(v.jdSource, JD_SOURCES) &&
    v.day !== '' && date(v.day) && fields(v, { resumeVersionId: 128, resumeLabel: 120, greetingDraft: 600, jdSummary: 4000 })
}
export function validFeedback(v: unknown): v is Feedback {
  return isRecord(v) && Object.keys(v).length === 3 + Number(Object.hasOwn(v, 'applicationKey')) &&
    v.day !== '' && date(v.day) && key(v.category, FEEDBACK_KINDS) && typeof v.handled === 'boolean' &&
    (!Object.hasOwn(v, 'applicationKey') || (required(v.applicationKey) && isText(v.applicationKey, 180)))
}
export function feedbackKey(row: Feedback) {
  return JSON.stringify([row.day, row.category, row.applicationKey ?? ''])
}
function validMessages(rows: unknown) {
  return Array.isArray(rows) && rows.length <= 50 && rows.every(validFeedback) && new Set(rows.map(feedbackKey)).size === rows.length
}
function validJob(v: RecordValue) {
  return fields(v, { title: 120, company: 120, location: 100, salary: 100, experience: 100, degree: 100, skills: 400, description: 4000, note: 1600 }) &&
    required(v.title) && required(v.company) && safeLink(v.url) && key(v.workplace, WORKPLACES) &&
    key(v.source, SOURCES) && key(v.stage, JOB_STAGES) && typeof v.sourceApplied === 'boolean' &&
    stamp(v.createdAt) && date(v.appliedOn) && date(v.followUp) && (v.resumeId === '' || isWorkspaceId(v.resumeId)) &&
    (!Object.hasOwn(v, 'deliveryTrace') || (v.source !== 'manual' && validTrace(v.deliveryTrace))) &&
    (!Object.hasOwn(v, 'messages') || validMessages(v.messages)) &&
    Array.isArray(v.prep) && v.prep.length <= Object.keys(PREP_STEPS).length &&
    v.prep.every(x => key(x, PREP_STEPS)) && new Set(v.prep).size === v.prep.length &&
    (!Object.hasOwn(v, 'interviews') || validInterviews(v.interviews))
}
function checkCollection(value: unknown, max: number, check: (v: RecordValue) => boolean) {
  if (!Array.isArray(value) || value.length > max) throw new Error('工作台记录格式不符或数量超出上限。')
  const ids = new Set<string>()
  for (const row of value) {
    if (!isRecord(row) || !isWorkspaceId(row.id) || !check(row)) throw new Error('工作台记录格式不符。')
    if (ids.has(row.id)) throw new Error('工作台存在重复记录编号。')
    ids.add(row.id)
  }
  return ids
}

export function parseWorkspace(raw: string): Workspace {
  if (raw.length > LIMITS.bytes) throw new Error('工作台内容过大，无法读取。')
  let value: unknown
  try { value = JSON.parse(raw) } catch { throw new Error('无法读取工作台数据：不是有效的 JSON。') }
  if (!isRecord(value) || value.version !== 1) throw new Error('不支持此工作台备份版本。')
  if (!validFilters(value.filters) || !isRecord(value.preferences) ||
      !fields(value.preferences, { roles: 160, location: 100, skills: 400 }) ||
      !floor(value.preferences.minimumK) || !orAny(value.preferences.workplace, WORKPLACES)) throw new Error('工作台筛选或偏好格式不符。')
  checkCollection(value.jobs, LIMITS.jobs, validJob)
  const resumes = checkCollection(value.resumes, LIMITS.resumes, v =>
    required(v.name) && fields(v, { name: 64, target: 120, summary: 1200, skills: 400,
      evidence: reviewedSource(v.id) ? REVIEWED_EVIDENCE_MAX : RESUME_SECTION_LIMITS.evidence }))
  const openings = checkCollection(value.openings, LIMITS.openings, v =>
    required(v.title) && fields(v, { title: 120, team: 100, location: 100, salary: 100, description: 4000, criteria: 2400 }) &&
    typeof v.seats === 'number' && Number.isInteger(v.seats) && v.seats >= 1 && v.seats <= 1000 &&
    key(v.stage, OPENING_STAGES) && key(v.workplace, WORKPLACES) && stamp(v.updatedAt))
  checkCollection(value.candidates, LIMITS.candidates, v =>
    required(v.alias) && fields(v, { alias: 80, source: 100, evidence: 2400 }) && key(v.stage, CANDIDATE_STAGES) &&
    isWorkspaceId(v.openingId) && date(v.followUp) && stamp(v.updatedAt))
  checkCollection(value.searches, LIMITS.searches, v => required(v.name) && isText(v.name, 60) && validFilters(v.filters))
  if (Object.hasOwn(value, 'manualActions')) validateManualActions(value.manualActions)
  if (Object.hasOwn(value, 'comparisons') && !validComparisons(value.comparisons)) throw new Error('本机盲评记录格式不符、重复或超出上限。')
  const state = value as Workspace
  for (const job of state.jobs) delete job.sourceClosed
  if (state.candidates.some(x => !openings.has(x.openingId)) || state.jobs.some(x => x.resumeId && !resumes.has(x.resumeId))) {
    throw new Error('备份引用了不存在的招聘职位或简历版本。')
  }
  const sources = new Map((state.manualActions ?? []).filter(isInterviewApplication).map(row => [manualActionKey(row), row.jobId]))
  const replies = new Map((state.manualActions ?? []).filter(isInterviewApplication).map(row => [manualActionKey(row), row.replyOn]))
  if (state.jobs.some(job => job.messages?.some(m => m.applicationKey &&
    (sources.get(m.applicationKey) !== job.id || (replies.get(m.applicationKey) ?? '') > m.day)))) {
    throw new Error('备份中的招聘消息与该岗位投递或首次回复日期不符。')
  }
  if (state.jobs.some(job => job.interviews?.some(round => round.applicationKey && sources.get(round.applicationKey) !== job.id))) {
    throw new Error('备份中的面试关联不是该岗位的一条已回复投递。')
  }
  return state
}
