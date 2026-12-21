import {
  ACTION_CHANNELS, FEEDBACK_KINDS, feedbackKey, isConfirmedManualApplication, isInactiveJobStage, manualActionKey, manualFollowUpCandidates,
  resolveManualAction, saveManualAction, saveManualReply, todayFollowUps, validFeedback, type Feedback, type Job, type ManualAction, type TodayFollowUpItem,
  type Workspace,
} from './workspace.ts'

// 不保留原话，不用公司名称推断岗位，也不自动改求职阶段。
export function classifyFeedback(text: string): Feedback['category'] {
  if (/不合适|不匹配|未通过|暂不考虑|无法推进|不再推进|遗憾|婉拒/.test(text)) return 'reject'
  if (/录用通知|录用邀约|发放.{0,4}offer|正式.offer/i.test(text)) return 'offer'
  if (/面试|一面|二面|复试|约个时间|约您聊/.test(text)) return 'invite'
  if (/(?:发|传|提供|补|需要|要).{0,14}简历|简历.{0,10}(?:发|传|一份)/.test(text)) return 'resume'
  if (/请问|能否|方便|到岗|期望薪资|[？?]/.test(text)) return 'question'
  return 'unknown'
}

export function saveFeedback(data: Workspace, jobId: string, message: Feedback, today: string): Workspace {
  const job = data.jobs.find(row => row.id === jobId)
  if (!job || isInactiveJobStage(job.stage)) throw new Error('请选择仍在跟进的确切岗位。')
  if (!validFeedback(message) || !today || message.day > today) throw new Error('请核对回复日期和分类，不能晚于今天。')
  if (job.messages?.some(row => feedbackKey(message) === feedbackKey(row))) return data
  if ((job.messages?.length ?? 0) >= 50) throw new Error('该岗位最多保留 50 条消息分类。')
  let next = data
  if (message.applicationKey) {
    const row = data.manualActions?.find(item => item.jobId === jobId && manualActionKey(item) === message.applicationKey)
    if (!row || !isConfirmedManualApplication(row) || row.day > message.day) throw new Error('请重新核对同一岗位的本人确认投递和日期。')
    if (!row.replyOn || message.day < row.replyOn) next = saveManualReply(data, row, message.day, today)
  }
  return { ...next, jobs: next.jobs.map(row => row.id === jobId ? { ...row, messages: [message, ...(row.messages ?? [])] } : row) }
}

function currentFeedback(data: Workspace, jobId: string, original: Feedback) {
  const job = data.jobs.find(row => row.id === jobId)
  const entry = job?.messages?.find(row => feedbackKey(row) === feedbackKey(original))
  if (!job || !entry || entry.handled !== original.handled) throw new Error('消息状态已变化，请重新核对。')
  return { job, entry }
}

export function handleFeedback(data: Workspace, jobId: string, original: Feedback, handled: boolean): Workspace {
  const { job, entry } = currentFeedback(data, jobId, original)
  return { ...data, jobs: data.jobs.map(row => row !== job ? row : {
    ...row, messages: row.messages?.map(m => m === entry ? { ...m, handled } : m),
  }) }
}

// 消息可能登记在本人已填回复日期或已关联面试之后，不能据此反向删除原记录。
export function retractFeedback(data: Workspace, jobId: string, original: Feedback): Workspace {
  const { job, entry } = currentFeedback(data, jobId, original)
  return { ...data, jobs: data.jobs.map(row => row === job
    ? { ...row, messages: row.messages?.filter(m => m !== entry) } : row) }
}

export function pendingTrace(job: Job, actions: readonly ManualAction[]) {
  const trace = job.deliveryTrace
  if (!trace || job.source === 'manual' || isInactiveJobStage(job.stage)) return null
  const kind = trace.kind === 'CONTACT_CLICK' ? 'greeting' : 'application'
  const draft = { jobId: job.id, kind, channel: job.source, day: trace.day } as const
  const key = manualActionKey(draft)
  return actions.some(row => row.result !== 'review' && manualActionKey(row) === key) ? null : draft
}

export function verifyTrace(data: Workspace, draft: NonNullable<ReturnType<typeof pendingTrace>>,
  result: 'confirmed' | 'failed', today: string): Workspace {
  const job = data.jobs.find(row => row.id === draft.jobId)
  const actions = data.manualActions ?? []
  const current = job && pendingTrace(job, actions)
  const key = manualActionKey(draft)
  if (!current || manualActionKey(current) !== key) throw new Error('操作已更新，请重新核实。')
  // 本人可能已手工登记过这次操作；只改结果，保留当时的岗位和版本说明。
  if (actions.some(row => manualActionKey(row) === key)) return resolveManualAction(data, key, result, today)
  return saveManualAction(data, current.jobId, { ...current, result, resumeLabel: '' }, today)
}

export function todayInbox(data: Pick<Workspace, 'jobs' | 'manualActions'>, today: string) {
  const items = new Map(todayFollowUps(data, today).map(item => [item.job.id, item]))
  const byJob = new Map<string, ManualAction[]>()
  for (const row of data.manualActions ?? []) {
    const group = byJob.get(row.jobId)
    if (group) group.push(row)
    else byJob.set(row.jobId, [row])
  }
  const priority = (item: TodayFollowUpItem) => item.action === 'reply' ? -3 : item.action === 'interview' ? -2
    : item.action === 'verify' ? -1 : item.urgency
  for (const job of data.jobs) {
    if (isInactiveJobStage(job.stage)) continue
    const messages = (job.messages ?? []).filter(m => !m.handled && (!job.sourceClosed || ['invite', 'offer'].includes(m.category)))
    const actions = byJob.get(job.id) ?? []
    const pending = actions.filter(row => row.result === 'review')
    // 闭岗不再催办历史点击。快照仍保留在“候选操作核对”和岗位详情中。
    const snapshot = job.sourceClosed ? null : pendingTrace(job, actions)
    const trace = snapshot && !pending.some(row => manualActionKey(row) === manualActionKey(snapshot)) ? snapshot : null
    const existing = items.get(job.id)
    const interview = existing?.reasons.some(reason => reason.roundId) ? existing : undefined
    if (!messages.length && !trace && !pending.length) {
      if (interview) interview.action = 'interview'
      continue
    }
    const days = [...pending.map(p => p.day), ...messages.map(m => m.day), ...(trace ? [trace.day] : [])].sort()
    const reasons: TodayFollowUpItem['reasons'] = messages.map(m => ({
      kind: 'message', label: `待回复 · ${FEEDBACK_KINDS[m.category]} · ${m.day}`, urgency: 0,
    }))
    if (interview) reasons.push(...interview.reasons.filter(r => r.roundId))
    if (pending.length || trace) reasons.push({ kind: 'verify', urgency: 1,
      label: `结果待核实 · ${pending.length + Number(!!trace)} 项` })
    reasons.push(...(existing?.reasons.filter(r => !r.roundId) ?? []))
    items.set(job.id, { job, reasons, urgency: messages.length ? 0 : existing?.urgency ?? 1,
      sortDate: !messages.length && interview ? interview.sortDate : days[0],
      action: messages.length ? 'reply' : interview ? 'interview' : 'verify' })
  }
  return [...items.values()].sort((a, b) => priority(a) - priority(b) || a.sortDate.localeCompare(b.sortDate) || a.job.id.localeCompare(b.job.id))
}

type Group = { label: string; base: number; replies: number; interviews: number; offers: number }
const group = (label: string): Group => ({ label, base: 0, replies: 0, interviews: 0, offers: 0 })
const dayNumber = (iso: string) => Date.parse(iso + 'T00:00:00Z') / 86400000

/** 投递日为第 1 天，满 7 个完整自然日才入组。只有明确关联且发生在窗内的结果才计数。 */
export function observedOutcomes(data: Pick<Workspace, 'jobs' | 'manualActions'>, today: string) {
  const all = group('全部')
  const channels = new Map<string, Group>(), versions = new Map<string, Group>(), directions = new Map<string, Group>()
  let waiting = 0, unknownVersion = 0, missingJob = 0
  const jobs = new Map(data.jobs.map(job => [job.id, job]))
  const selected = (map: Map<string, Group>, id: string, label: string) => {
    if (!map.has(id)) map.set(id, group(label))
    return map.get(id)!
  }
  const seen = new Set<string>()
  const actions = new Map<string, ManualAction[]>()
  for (const row of data.manualActions ?? []) {
    const history = actions.get(row.jobId)
    if (history) history.push(row)
    else actions.set(row.jobId, [row])
    if (!isConfirmedManualApplication(row)) continue
    const key = manualActionKey(row)
    if (seen.has(key)) continue
    seen.add(key)
    const start = dayNumber(row.day)
    if (!(dayNumber(today) - start >= 7)) { waiting++; continue }
    const inside = (day: string) => dayNumber(day) >= start && dayNumber(day) < start + 7
    const job = jobs.get(row.jobId)
    if (!job) missingJob++
    if (!row.resumeVersionId) unknownVersion++
    const reply = !!row.replyOn && inside(row.replyOn)
    const interview = job?.interviews?.some(r => r.applicationKey === key && r.state !== 'cancelled' && inside(r.date))
    const offer = job?.messages?.some(m => m.applicationKey === key && m.category === 'offer' && inside(m.day))
    for (const entry of [all, selected(channels, row.channel, ACTION_CHANNELS[row.channel]),
      selected(directions, row.title, row.title), selected(versions, row.resumeVersionId || '', row.resumeVersionId ? row.resumeLabel : '未关联版本')]) {
      entry.base++
      if (reply) entry.replies++
      if (interview) entry.interviews++
      if (offer) entry.offers++
    }
  }
  // 七日统计按次数；行动建议按岗位去重，只看最近投递。窗外收到的反馈也会结束提醒。
  const checks = manualFollowUpCandidates(data.manualActions ?? [], data.jobs, today).filter(({ job, day }) => {
    const history = actions.get(job.id) ?? []
    return dayNumber(today) - dayNumber(day) >= 7 && !pendingTrace(job, history) &&
      !history.some(row => row.result === 'review' || row.replyOn && row.replyOn >= day) &&
      !job.messages?.some(message => message.day >= day)
  })
  return { ...all, eligible: all.base, waiting, unknownVersion, missingJob, checks, byChannel: [...channels.values()],
    byVersion: [...versions.values()], byDirection: [...directions.values()] }
}
