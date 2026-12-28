const deferredReasons = [
  'ENTRY_UNVERIFIED', 'TEXT_UNVERIFIED', 'IMAGE_UNVERIFIED', 'PLATFORM_NO_IMAGE', 'PLATFORM_IMAGE_UNVERIFIED',
] as const
const bossSignals = ['TEXT', 'IMAGE', 'PLATFORM_TEXT', 'PLATFORM_IMAGE', 'ATTACHMENT_DECLINED'] as const
const bossOnlyReasons: readonly string[] = [...bossSignals, ...deferredReasons]
const reasonsByStage = {
  WAITING: ['NONE'], CHECKING: ['NONE'], UNCERTAIN: ['NONE', 'APPLICATION'],
  TEXT_UNCERTAIN: bossSignals, DEFERRED: deferredReasons,
  REVIEWED: ['NONE', ...bossSignals, ...deferredReasons, 'APPLICATION'],
  INITIATED: ['NONE', 'TEXT', 'PLATFORM_TEXT'], CONFIRMED: ['IMAGE', 'PLATFORM_IMAGE', 'APPLICATION'], PARTIAL: ['ATTACHMENT_DECLINED'],
  SKIPPED: ['ALREADY', 'CLOSED', 'FILTERED'], REJECTED: ['EXPERIENCE', 'EDUCATION', 'QUALIFICATION'], ENDED: ['NONE'],
} as const

export interface BatchItem {
  candidateId: number
  platform: 'boss' | 'liepin' | '51job' | 'zhilian'
  state: keyof typeof reasonsByStage
  reason: (typeof reasonsByStage)[keyof typeof reasonsByStage][number]
  companyName?: string | null
  jobName?: string | null
  attemptedAt?: string | null
  /** 仅后端在有完整证据时返回；缺失表示历史未知。 */
  beforeAttempt?: boolean
}

export interface SelectedBatch {
  id: string
  version: number
  startedAt: string
  items: BatchItem[]
}

export function beforeDeliveryAttempt(item: BatchItem) {
  return item.beforeAttempt === true
}

export interface DeliveryStatus {
  busy: boolean
  running: boolean
  noAiKey?: boolean
  aiConfigError?: string
  deliverySlots: number
  hourlyRemaining?: number
  perRunLimit?: number
  actionUsage?: { bossFirst: number; bossRepeat: number; liepinChat: number; application: number; unclassified: number }
  deliveryBlockedReason: string | null
  previewBlockedReason: string | null
  pendingDelivery?: { id: string; platform: string; candidateIds: number[]; startedAt: string; batchId?: string | null } | null
  selectedBatch?: SelectedBatch | null
  activeQueueLabel?: string
  todayDeliveredCount: number | null
  dailyLimit: number
  lastRunAt?: string
  lastSummary?: string
  scheduleError?: string | null
  scheduleRevision?: string | null
}

function validBatch(batch: SelectedBatch | null | undefined, hold: DeliveryStatus['pendingDelivery']) {
  if (batch == null) return hold?.batchId == null
  if (typeof batch.id !== 'string' || !/^[a-f0-9]{8}(?:-[a-f0-9]{4}){3}-[a-f0-9]{12}$/.test(batch.id) ||
    !Number.isSafeInteger(batch.version) || batch.version < 1 || typeof batch.startedAt !== 'string' ||
    !/^\d{4}-\d\d-\d\dT\d\d:\d\d(:\d\d)?$/.test(batch.startedAt) ||
    !Array.isArray(batch.items) || batch.items.length < 1 || batch.items.length > 300) return false
  const ids = new Set<number>()
  let pending = 0
  for (const item of batch.items) {
    if (!item || !Number.isSafeInteger(item.candidateId) || item.candidateId < 1 || ids.has(item.candidateId) ||
      !['boss', 'liepin', '51job', 'zhilian'].includes(item.platform) ||
      [item.jobName, item.companyName].some(v => v != null && typeof v !== 'string') ||
      typeof item.state !== 'string' || !Object.hasOwn(reasonsByStage, item.state) ||
      !(reasonsByStage[item.state] as readonly string[]).includes(item.reason) ||
      (bossOnlyReasons.includes(item.reason) && item.platform !== 'boss') ||
      (item.reason === 'APPLICATION' && !['51job', 'zhilian'].includes(item.platform))) return false
    const isolated = (deferredReasons as readonly string[]).includes(item.reason)
    const validAttemptTime = typeof item.attemptedAt === 'string' &&
      /^\d{4}-\d\d-\d\dT\d\d:\d\d(:\d\d)?$/.test(item.attemptedAt)
    if (item.beforeAttempt !== undefined && typeof item.beforeAttempt !== 'boolean') return false
    // 旧记录或更早的回执不明：允许显示已核实的历史，但不能据此断言从未点击。
    if (item.reason === 'ENTRY_UNVERIFIED' && item.attemptedAt == null) {
      if (item.state !== 'REVIEWED' && !beforeDeliveryAttempt(item)) return false
    } else if (beforeDeliveryAttempt(item) || isolated !== (item.attemptedAt != null) || (isolated && !validAttemptTime)) return false
    ids.add(item.candidateId)
    if (item.state === 'UNCERTAIN' || item.state === 'TEXT_UNCERTAIN') {
      if (!hold || hold.batchId !== batch.id || hold.platform !== item.platform || !Array.isArray(hold.candidateIds) ||
        hold.candidateIds.length !== 1 || hold.candidateIds[0] !== item.candidateId) return false
      pending++
    }
  }
  return pending === (hold?.batchId == null ? 0 : 1)
}

export function isDeliveryStatus(data: unknown): data is DeliveryStatus {
  const state = data as DeliveryStatus | null
  if (!state || typeof state.busy !== 'boolean' || typeof state.running !== 'boolean' ||
    (state.noAiKey !== undefined && typeof state.noAiKey !== 'boolean') ||
    (state.aiConfigError !== undefined && (typeof state.aiConfigError !== 'string' || !state.aiConfigError.trim() || state.noAiKey)) ||
    !Number.isSafeInteger(state.deliverySlots) || state.deliverySlots < 0 ||
    !Number.isSafeInteger(state.dailyLimit) || state.dailyLimit < 1 || state.dailyLimit > 80 ||
    (state.todayDeliveredCount !== null && (!Number.isSafeInteger(state.todayDeliveredCount) || state.todayDeliveredCount < 0)) ||
    state.deliverySlots > Math.max(0, state.dailyLimit - (state.todayDeliveredCount ?? state.dailyLimit)) ||
    [state.previewBlockedReason, state.deliveryBlockedReason].some(v => v !== null && typeof v !== 'string') ||
    [state.lastRunAt, state.lastSummary, state.scheduleError,
      state.activeQueueLabel, state.scheduleRevision].some(v => v != null && typeof v !== 'string')) return false
  if (state.hourlyRemaining !== undefined && (!Number.isSafeInteger(state.hourlyRemaining) ||
    state.hourlyRemaining < state.deliverySlots)) return false
  if (state.perRunLimit !== undefined && (!Number.isSafeInteger(state.perRunLimit) ||
    state.perRunLimit < Math.max(1, state.deliverySlots))) return false
  if (state.actionUsage !== undefined) {
    const usage = state.actionUsage
    if (!usage || state.todayDeliveredCount === null) return false
    const counts = [usage.bossFirst, usage.bossRepeat, usage.liepinChat, usage.application, usage.unclassified]
    if (counts.some(n => !Number.isSafeInteger(n) || n < 0) || counts.reduce((sum, n) => sum + n, 0) !== state.todayDeliveredCount) return false
  }
  const p = state.pendingDelivery
  if (!validBatch(state.selectedBatch, p)) return false
  return p == null || (state.deliverySlots === 0 && typeof p.id === 'string' && !!p.id.trim() && typeof p.startedAt === 'string' &&
    /^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}(:\d{2})?$/.test(p.startedAt) &&
    ['boss', 'liepin', '51job', 'zhilian'].includes(p.platform) && Array.isArray(p.candidateIds) &&
    p.candidateIds.length > 0 && p.candidateIds.length <= (p.platform === '51job' ? 5 : 1) &&
    new Set(p.candidateIds).size === p.candidateIds.length && p.candidateIds.every(id => Number.isSafeInteger(id) && id > 0))
}

// 0 只预览。详情预留是 BOSS 单独的限制，不影响其他平台。
export function deliveryBlock(status?: DeliveryStatus | null, count = 1, scope: 'new' | 'resume' = 'new') {
  if (!status || typeof status.busy !== 'boolean') return '未能核实任务状态，请刷新后再操作'
  if (status.busy || status.running) return '已有任务在运行，请等待退出'
  if (status.previewBlockedReason) return status.previewBlockedReason
  if (count === 0) return ''
  if (status.pendingDelivery) return '上次操作结果待核实，请到候选岗位核对'
  if (status.deliveryBlockedReason) return status.deliveryBlockedReason
  if (scope === 'new') {
    const items = status.selectedBatch?.items
    if (items?.some(item => item.state === 'WAITING' || item.state === 'CHECKING'))
      return '请先到候选岗位的「最近定向任务」继续或结束余项，再启动新任务'
    if (items?.some(item => item.state === 'DEFERRED'))
      return '上批还有待核实岗位，请先在「最近定向任务」中集中核实'
  }
  if (!Number.isSafeInteger(status.deliverySlots) || status.deliverySlots < 0) return '未能核实可用额度，请刷新'
  if (status.deliverySlots === 0) return '当前没有可用对外操作额度'
  return count > status.deliverySlots ? `本次最多可操作 ${status.deliverySlots} 个岗位，请减少勾选后重新核对` : ''
}

export function bossDetailBlock(count: number, quota?: { remainingCardClicks?: number; maxCardClicksPerRun?: number } | null) {
  if (count === 0 || !quota || quota.remainingCardClicks == null) return ''
  const left = Math.min(quota.remainingCardClicks, quota.maxCardClicksPerRun ?? quota.remainingCardClicks)
  if (!Number.isSafeInteger(left) || left < 0) return '暂时无法核实 BOSS 详情额度，请刷新'
  return count > left ? `本轮 BOSS 详情最多复核 ${left} 个岗位，请减少勾选` : ''
}

export function platformAction(platform: string) {
  if (platform === 'boss' || platform === 'liepin') return '发起沟通'
  if (platform === '51job' || platform === 'zhilian') return '申请职位'
  return '沟通或申请'
}

export function selectedAction(platforms: string[]) {
  const actions = new Set(platforms.map(platformAction))
  return actions.size === 1 ? platformAction(platforms[0]) : '沟通或申请'
}

export function actionPreview(platforms: string[]) {
  const boss = platforms.filter(p => p === 'boss').length
  const liepin = platforms.filter(p => p === 'liepin').length
  const apply = platforms.filter(p => p === 'zhilian' || p === '51job').length
  return [boss && `BOSS 沟通 ${boss}`, liepin && `猎聘沟通 ${liepin}`, apply && `申请职位 ${apply}`].filter(Boolean).join(' · ')
}

export interface ScheduleFields {
  enabled: boolean
  timesText: string
  weekdaysOnly: boolean
  platforms: string[]
  dailyLimit: number | string
  mode: 'scan' | 'deliver'
}

export function scheduleIssue(draft: ScheduleFields) {
  if (!/^(?:[1-9]|[1-7]\d|80)$/.test(String(draft.dailyLimit))) return '每日上限须为 1–80 的整数'
  if (draft.timesText.split(/[,，;；]/).some(t => !/^([01]?\d|2[0-3]):[0-5]\d$/.test(t.trim()))) {
    return '请核对每个时间点，例如 09:30, 14:30'
  }
  if (!draft.platforms.length || draft.platforms.some(p => !['boss', 'liepin', '51job', 'zhilian'].includes(p))) {
    return '请至少选择一个有效的招聘平台'
  }
  return ''
}

export function sameSchedule(a: ScheduleFields, b: ScheduleFields) {
  return a.enabled === b.enabled && a.weekdaysOnly === b.weekdaysOnly && a.mode === b.mode &&
    a.platforms.join(',') === b.platforms.join(',') && a.timesText === b.timesText && String(a.dailyLimit) === String(b.dailyLimit)
}

export type TaskReply = { kind: 'accepted' | 'rejected' | 'unknown'; text: string; code: number }

export function taskReply(code: number, data: unknown, action: string): TaskReply {
  const body = data as { success?: unknown; message?: unknown; status?: unknown } | null
  const message = typeof body?.message === 'string' ? body.message.trim() : ''
  if (code >= 200 && code < 300 && body?.success === true && (body.status === undefined || body.status === 'accepted')) {
    return { kind: 'accepted', text: message || `${action}请求已受理，请核实结果`, code }
  }
  if (code === 401 || code === 403) return { kind: 'rejected', text: '请重新解锁本机工作台并核实状态', code }
  if ([400, 409, 422].includes(code) && body?.success === false) {
    return { kind: 'rejected', text: message || `${action}请求未受理，请刷新核对`, code }
  }
  return { kind: 'unknown', text: `未能确认${action}结果，请先刷新并核实原平台记录，勿重复提交。`, code }
}

// 只发起一次。连接中断不代表服务端没收到请求，也不应自动补发。
export async function postTask(url: string, action: string, body?: object): Promise<TaskReply> {
  try {
    const response = await fetch(url, {
      method: 'POST', signal: AbortSignal.timeout(30_000),
      ...(body ? { headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(body) } : {}),
    })
    if (response.status === 401 || response.status === 403) return taskReply(response.status, null, action)
    return taskReply(response.status, await response.json(), action)
  } catch {
    return taskReply(0, null, action)
  }
}
