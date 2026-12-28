import assert from 'node:assert/strict'
import test from 'node:test'
import { actionPreview, beforeDeliveryAttempt, bossDetailBlock, deliveryBlock, isDeliveryStatus, scheduleIssue, sameSchedule, taskReply } from '../lib/delivery-status.ts'
import { applicationWorklist, nextApplicationWorklistGroup } from '../lib/application-worklist.ts'
import {
  applyPreferences, readPreferences, parseMinutes, verifiedBenefits, clearPoolPrompt, clearPoolReceipt, candidateLink, canRetryCandidate, canReviewCandidate, canSelectCandidate, deliveryRequest, jdLabel, matchIssue, sameSelection, scoreLabel, transferCandidate, recoveryReview,
} from '../lib/candidate-pool.ts'
import { archiveSameCompanyRoleSiblings, indexCrossSourceApplications, indexRejectedCompanyRoles, roleFamily } from '../lib/cross-source.ts'
import {
  addInterviewFromReply, addJobs, attributeManualResumeVersion, buildPitch, createJob, emptyWorkspace, filterJobs,
  extractJobFields, interviewAgenda, isUnreviewedOpportunity, jobApplicationSignal, jobQueue, manualActionKey,
  manualApplicationSignals, manualDaily, manualDailySummary, manualReviewQueue, manualUnscheduledFollowUps, manualWeeklyReview,
  matchJob, mergeJobProgress, monthlySalary, normalizeLink, parseWorkspace, resetJobResumePrep, resolveManualAction, resumeEvidence, safeCopyText,
  removeWorkspaceResume, resumeText, sameResumeMaterial,
  saveInterview, saveManualAction, saveManualReply, setInterviewApplication, simulationLocalHolds, todayFollowUps, updateJobDetails, withBossClosures,
} from '../lib/workspace.ts'
import { localListUrl, readPlatformJobs } from '../lib/workspace-sources.ts'
import {
  jobAdviceHash, jobAttachmentHash, offerDecisionHash, readJobAdviceHash, readJobAttachmentHash, readOfferDecisionHash,
  readWorkspaceJobHash, workspaceJobHash,
} from '../lib/job-advice.ts'
import { applicationResume, applicationResumeText } from '../lib/resume-attachment.ts'
import { adoptReviewedVersion, attachReviewedVersionToJob, reviewedSource } from '../lib/resume-import.ts'
import { exampleWorkspace } from '../lib/workspace-demo.ts'
import { parseInterviewInvite } from '../lib/interview-parser.ts'
import { evaluateOffer, parseOfferSalaryHint } from '../lib/offer-calc.ts'
import { captureWorkspaceCheckpoint, clearWorkspace, replaceWorkspace, WorkspaceChangedError } from '../lib/workspace-store.ts'
import {
  analysisFilters, analysisQuery, analysisRow, analysisStatuses, csvText, filterIssue, percentage, statusSlices,
} from '../lib/delivery-analytics.ts'

test('投递分析按同一组已应用条件取统计、明细和导出，限制平台专属选项及无效薪资', () => {
  const filters = { ...analysisFilters, keyword: '  研发 & 产品 ', location: ' 北京 ', statuses: ['未投递', '已过滤'],
    filterHeadhunter: true, minK: '12.5', maxK: '30' }
  assert.deepEqual(Object.fromEntries(analysisQuery('boss', filters)), {
    keyword: '研发 & 产品', location: '北京', statuses: '未投递,已过滤', minK: '12.5', maxK: '30', filterHeadhunter: 'true',
  })
  for (const platform of ['51job', 'liepin']) {
    assert.deepEqual(analysisStatuses(platform), ['未投递', '已投递'])
    assert.equal(analysisQuery(platform, filters).get('statuses'), '未投递')
    assert.equal(analysisQuery(platform, filters).has('filterHeadhunter'), false)
  }
  assert.equal(analysisQuery('zhilian', filters).get('statuses'), '未投递,已过滤')
  assert.equal(filterIssue(filters), '')
  for (const minK of ['-1', '31', 'x', '1e2', 'Infinity']) assert.ok(filterIssue({ ...filters, minK }))
})

test('投递状态按互斥计数绘制，保留未归类，不补造空样本、矛盾计数和旧状态', () => {
  const kpi = { total: 500, delivered: 29, pending: 370, filtered: 100, failed: 0, avgMonthlyK: null }
  assert.deepEqual(statusSlices('boss', kpi).map(row => row.value), [29, 370, 100, 0, 1])
  assert.equal(percentage(29, 500), '5.8%')
  assert.equal(percentage(0, 0), '—')
  assert.equal(percentage(5, 3), '—')
  assert.equal(percentage(1, 3000), '<0.1%')
  assert.equal(statusSlices('boss', {}).length, 0)
  assert.equal(statusSlices('boss', { ...kpi, pending: 475 }).length, 0)
  assert.equal(statusSlices('boss', { ...kpi, failed: -1 }).length, 0)
  assert.equal(statusSlices('51job', { ...kpi, pending: 471, filtered: 0 }).length, 2)
})

test('各渠道列表字段与导出使用同一映射，猎头兜底和表格公式隔离', () => {
  const boss = { id: 4, jobName: '开发', companyName: '甲', hrPosition: '高级獵頭', hrActiveStatus: '刚刚活跃' }
  assert.equal(analysisRow('boss', boss, true), null)
  assert.equal(analysisRow('boss', boss, false).hrActivity, '刚刚活跃')
  const row = analysisRow('liepin', { jobId: 5, compName: '乙', jobTitle: '采购', jobSalaryText: '15-22K',
    jobArea: '杭州', jobExpReq: '3年', jobEduReq: '本科', delivered: 1, jobLink: 'https://example.test/a' }, false)
  assert.deepEqual([row.company, row.title, row.salary, row.location, row.status, row.url],
    ['乙', '采购', '15-22K', '杭州', '已投递', 'https://example.test/a'])
  assert.equal(analysisRow('51job', { jobName: '仓储', publishTime: '昨天' }, false).published, '昨天')
  assert.equal(analysisRow('zhilian', { jobTitle: '咨询', deliveryStatus: '已过滤' }, false).status, '已过滤')
  for (const value of [' =2+2', '\t@cmd', '+1', '-4', '\n=1']) assert.equal(csvText(value), "'" + value)
  assert.equal(csvText('12-16K'), '12-16K')
})

test('四平台共享可操作余量，预览不占投递额度，缺少状态、人工接管和待核实不误放行', () => {
  const status = { busy: false, running: false, deliverySlots: 2, previewBlockedReason: null, deliveryBlockedReason: null }
  assert.equal(deliveryBlock(status, 2), '')
  assert.match(deliveryBlock(status, 3), /最多.*2.*减少勾选/)
  assert.match(deliveryBlock({ ...status, busy: true }), /退出/)
  assert.match(deliveryBlock({ ...status, previewBlockedReason: '人工接管' }, 0), /人工接管/)
  assert.match(deliveryBlock({ ...status, previewBlockedReason: '人工接管' }, 1), /人工接管/)
  assert.equal(deliveryBlock({ ...status, deliverySlots: 0, deliveryBlockedReason: '上限' }, 0), '')
  assert.match(deliveryBlock({ ...status, deliverySlots: 0, pendingDelivery: { id: 'one' } }), /核实/)
  for (const invalid of [undefined, {}, { ...status, deliverySlots: -1 }, { ...status, deliverySlots: 2.5 },
    { ...status, deliverySlots: '6' }, { ...status, busy: undefined }]) {
    assert.notEqual(deliveryBlock(invalid), '')
  }
})

test('缺失或矛盾的额度、待核实岗位及状态字段不能冒充可执行快照', () => {
  const status = { busy: false, running: false, deliverySlots: 2, dailyLimit: 4, todayDeliveredCount: 2,
    deliveryBlockedReason: null, previewBlockedReason: null }
  assert.equal(isDeliveryStatus(status), true)
  assert.equal(isDeliveryStatus({ ...status, noAiKey: true }), true)
  assert.equal(isDeliveryStatus({ ...status, noAiKey: 'false' }), false)
  assert.equal(isDeliveryStatus({ ...status, aiConfigError: '服务商配置异常' }), true)
  for (const aiConfigError of [false, {}, ' ']) assert.equal(isDeliveryStatus({ ...status, aiConfigError }), false)
  assert.equal(isDeliveryStatus({ ...status, noAiKey: true, aiConfigError: '配置异常' }), false)
  assert.equal(isDeliveryStatus({ ...status, todayDeliveredCount: null, deliverySlots: 0, deliveryBlockedReason: '记录异常' }), true)
  const pending = { id: 'one', startedAt: '2026-12-20T10:02', platform: '51job', candidateIds: [1, 2] }
  const held = { ...status, pendingDelivery: pending, deliverySlots: 0 }
  assert.equal(isDeliveryStatus(held), true)
  for (const patch of [{ todayDeliveredCount: undefined }, { todayDeliveredCount: -1 }, { todayDeliveredCount: null },
    { deliverySlots: 3 }, { previewBlockedReason: undefined }, { deliveryBlockedReason: undefined },
    { pendingDelivery: pending }, { lastRunAt: {} }, { ...held, pendingDelivery: { ...pending, candidateIds: [1, 1] } }]) {
    assert.equal(isDeliveryStatus({ ...status, ...patch }), false, JSON.stringify(patch))
  }
})

test('批末核实与唯一在途占位独立校验，BOSS 代发、文字、图片阶段不能串台或伪装为已投', () => {
  const startedAt = '2026-12-24T11:15:01'
  const id = '00000000-0000-4000-8000-000000000001'
  const item = { candidateId: 1, platform: 'boss', state: 'DEFERRED', reason: 'ENTRY_UNVERIFIED', attemptedAt: startedAt }
  const status = { busy: false, running: false, dailyLimit: 10, todayDeliveredCount: 4, deliverySlots: 6,
    deliveryBlockedReason: null, previewBlockedReason: null }
  const check = (items, extra = {}) => isDeliveryStatus({ ...status, selectedBatch: { id, version: 5, startedAt, items }, ...extra })
  const deferred = ['ENTRY_UNVERIFIED', 'TEXT_UNVERIFIED', 'IMAGE_UNVERIFIED', 'PLATFORM_NO_IMAGE', 'PLATFORM_IMAGE_UNVERIFIED']
    .map((reason, index) => ({ ...item, reason, candidateId: index + 1 }))
  assert.equal(check(deferred), true)
  const preAttempt = { ...item, attemptedAt: null, beforeAttempt: true }
  assert.equal(check([preAttempt]), true)
  assert.equal(check([{ ...preAttempt, state: 'REVIEWED' }]), true)
  assert.equal(beforeDeliveryAttempt(preAttempt), true)
  const legacy = { ...item, state: 'REVIEWED', attemptedAt: null }
  for (const row of [legacy, { ...legacy, beforeAttempt: false }]) {
    assert.equal(check([row]), true)
    assert.equal(beforeDeliveryAttempt(row), false)
  }
  for (const row of [{ ...legacy, beforeAttempt: 'true' }, { ...legacy, reason: 'TEXT_UNVERIFIED' },
    { ...legacy, state: 'DEFERRED', beforeAttempt: false }, { ...item, beforeAttempt: true }]) {
    assert.equal(check([row]), false)
  }
  const waitingReview = { ...status, selectedBatch: { id, version: 5, startedAt, items: deferred } }
  assert.match(deliveryBlock(waitingReview), /集中核实/)
  assert.equal(deliveryBlock(waitingReview, 0), '')
  const mixed = { ...status, selectedBatch: { ...waitingReview.selectedBatch, items: [
    ...deferred, { candidateId: 8, platform: 'boss', state: 'WAITING', reason: 'NONE' },
  ] } }
  assert.match(deliveryBlock(mixed), /最近定向任务/)
  assert.equal(deliveryBlock(mixed, 1, 'resume'), '')
  assert.match(deliveryBlock({ ...mixed, deliverySlots: 0 }, 1, 'resume'), /额度/)
  assert.equal(check(deferred.map(row => ({ ...row, state: 'REVIEWED' }))), true)
  assert.equal(check([...deferred, { candidateId: 6, platform: 'boss', state: 'TEXT_UNCERTAIN', reason: 'PLATFORM_TEXT' }],
    { deliverySlots: 0, pendingDelivery: { id: 'hold', batchId: id, platform: 'boss', startedAt, candidateIds: [6] } }), true)
  assert.equal(check([{ candidateId: 1, platform: 'boss', state: 'CONFIRMED', reason: 'PLATFORM_IMAGE' }]), true)
  for (const patch of [{ platform: 'liepin' }, { attemptedAt: 343 }, { attemptedAt: 'bad' },
    { state: 'WAITING' }, { reason: 'IMAGE' }, { state: 'CONFIRMED', reason: 'PLATFORM_IMAGE' }]) {
    assert.equal(check([{ ...item, ...patch }]), false)
  }
  assert.equal(check([{ ...preAttempt, reason: 'TEXT_UNVERIFIED' }]), false)
  assert.equal(check([{ ...preAttempt, state: 'INITIATED' }]), false)
  assert.equal(check([item], { deliverySlots: 0, pendingDelivery: { id: 'hold', batchId: id,
    platform: 'boss', startedAt, candidateIds: [1] } }), false)
})

test('定向清单只允许同一批次、原平台、原顺序的未开始岗位进入确认', () => {
  const current = { id: '00000000-0000-4000-8000-000000000001', version: 5, startedAt: '2026-12-20T10:02',
    items: [1, 2, 3, 4].map(candidateId => ({ candidateId, platform: 'liepin', reason: 'NONE',
      state: candidateId === 1 ? 'REVIEWED' : 'WAITING' })) }
  const status = { busy: false, running: false, todayDeliveredCount: 1, dailyLimit: 5,
    deliverySlots: 4, previewBlockedReason: null, deliveryBlockedReason: null, selectedBatch: current }
  assert.equal(isDeliveryStatus(status), true)
  for (const patch of [{ id: '' }, { version: 1.5 }, { items: [] }, { items: [current.items[0], current.items[0]] },
    ...['REPLAY', 'UNCERTAIN', 'TEXT_UNCERTAIN', 'REJECTED'].map(state => ({ items: [{ ...current.items[0], state }] }))]) {
    assert.equal(isDeliveryStatus({ ...status, selectedBatch: { ...current, ...patch } }), false)
  }
  const pending = { id: 'hold', startedAt: current.startedAt, batchId: current.id, platform: 'liepin', candidateIds: [1] }
  const held = { ...status, deliverySlots: 0, pendingDelivery: pending, selectedBatch: { ...current, items: [
    { ...current.items[0], state: 'UNCERTAIN' }, ...current.items.slice(1)] } }
  assert.equal(isDeliveryStatus(held), true)
  assert.equal(isDeliveryStatus({ ...held, pendingDelivery: { ...pending, candidateIds: [3] } }), false)
  const row = id => ({ id, platform: 'liepin', jobUrl: `https://www.liepin.com/job/${id}.shtml`,
    decision: 'MATCH', delivered: 0, score: 92, deliveryReview: { revision: 'a'.repeat(64) } })
  const review = { batchId: current.id, version: 5, items: [row(2), row(4)], blockedIds: [3] }
  assert.deepEqual(recoveryReview(current, review, 70), review)
  const retry = { ...row(2), retryReview: 'd'.repeat(64) }
  assert.equal(recoveryReview(current, { ...review, items: [retry, row(4)] }, 70), null)
  const single = { ...review, items: [retry], blockedIds: [] }
  assert.deepEqual(recoveryReview({ ...current, items: [current.items[1]] }, single, 70), single)
  const interrupted = { ...current, items: current.items.map(item =>
    item.candidateId === 2 ? { ...item, state: 'CHECKING' } : item) }
  assert.equal(isDeliveryStatus({ ...status, selectedBatch: interrupted }), true)
  assert.equal(recoveryReview(interrupted, review, 70), null)
  const unstarted = { ...review, items: [row(4)] }
  assert.deepEqual(recoveryReview(interrupted, unstarted, 70), unstarted)
  for (const patch of [{ batchId: 'other' }, { version: 4 }, { blockedIds: [] }, { blockedIds: [3, 3] },
    { items: [row(1), row(4)] }, { items: [row(4), row(2)] }, { items: [row(2), row(2)] },
    { items: [{ ...row(2), delivered: 1 }, row(4)] }, { items: [row(2), { ...row(4), platform: 'boss' }] },
    { items: [{ ...row(2), deliveryReview: {} }, row(4)] }]) {
    assert.equal(recoveryReview(current, { ...review, ...patch }, 70), null)
  }
  assert.equal(recoveryReview(current, review, 93), null)
})

test('沟通和申请分项与共享余量、BOSS 详情独立核对，不把未知的首聊当成投简历', () => {
  const status = { busy: false, running: false, todayDeliveredCount: 6, dailyLimit: 10,
    deliverySlots: 2, hourlyRemaining: 2, perRunLimit: 12, previewBlockedReason: null, deliveryBlockedReason: null,
    actionUsage: { bossFirst: 1, bossRepeat: 2, liepinChat: 0, application: 1, unclassified: 2 } }
  assert.equal(isDeliveryStatus(status), true)
  for (const patch of [{ actionUsage: { ...status.actionUsage, unclassified: 1 } },
    { actionUsage: { ...status.actionUsage, bossFirst: -1, bossRepeat: 4 } }, { hourlyRemaining: 1 }, { perRunLimit: 1 }]) {
    assert.equal(isDeliveryStatus({ ...status, ...patch }), false)
  }
  assert.equal(bossDetailBlock(0, null), '')
  assert.match(bossDetailBlock(2, { remainingCardClicks: 1 }), /详情.*1.*减少勾选/)
  assert.match(bossDetailBlock(3, { remainingCardClicks: 9, maxCardClicksPerRun: 2 }), /详情.*2/)
  assert.equal(bossDetailBlock(2, { remainingCardClicks: 2 }), '')
  const summary = actionPreview(['boss', 'boss', 'liepin', '51job', 'zhilian'])
  assert.match(summary, /BOSS 沟通 2/)
  assert.match(summary, /猎聘沟通 1/)
  assert.match(summary, /申请职位 2/)
  assert.doesNotMatch(summary, /简历已送达/)
})

test('请求只有明确回执才算受理，断线和未知响应不报告未启动或发出成功', () => {
  assert.equal(taskReply(200, { success: true, message: '任务已受理' }, '提交').kind, 'accepted')
  assert.equal(taskReply(409, { success: false, message: '规则已变化' }, '提交').kind, 'rejected')
  for (const [code, data] of [[500, { success: false, message: '内部信息' }], [200, {}], [0], [400, null],
    [200, { success: 'true' }], [200, { success: true, status: false }], [200, { success: true, status: 'running' }]]) {
    const reply = taskReply(code, data, '提交')
    assert.equal(reply.kind, 'unknown')
    assert.match(reply.text, /核实/)
    assert.doesNotMatch(reply.text, /未启动|已发出|内部信息/)
  }
})

test('定时规则保留空值，校验整组时间和上限，草稿有一项变化就不能直接运行', () => {
  const saved = { enabled: false, mode: 'deliver', timesText: '09:30, 15:10', weekdaysOnly: true, dailyLimit: 6, platforms: ['boss'] }
  assert.equal(scheduleIssue(saved), '')
  assert.equal(sameSchedule(saved, { ...saved, dailyLimit: '6' }), true)
  for (const change of [{ dailyLimit: '' }, { dailyLimit: '1.2' }, { dailyLimit: '1e1' }, { dailyLimit: 81 },
    { timesText: '09:30,25:01' }, { timesText: '09:30,' }, { platforms: [] }, { platforms: ['boss', 'other'] }]) {
    assert.notEqual(scheduleIssue({ ...saved, ...change }), '')
  }
  for (const change of [{ enabled: true }, { mode: 'scan' }, { weekdaysOnly: false }, { timesText: '10:10' },
    { dailyLimit: '7' }, { platforms: ['51job'] }]) assert.equal(sameSchedule(saved, { ...saved, ...change }), false)
})

const NOW = '2026-11-28T12:00:00.000Z'
const trace = {
  day: '2026-11-27', kind: 'APPLICATION_CLICK', resumeLabel: '数据版', resumeVersionId: 'v1',
  greetingDraft: '当时的草稿', jdSummary: '原始岗位说明', jdSource: 'CARD',
}

test('点击申请不是本人确认；更新岗位和恢复备份不丢失当时的材料', () => {
  const row = { ...job('example'), source: '51job', stage: 'saved', deliveryTrace: trace }
  assert.equal(jobApplicationSignal(row), 'review')
  assert.equal(jobApplicationSignal(row, 'confirmed'), 'confirmed')
  assert.equal(simulationLocalHolds({ jobs: [row] }).get(row.id), 'review')
  const jobs = updateJobDetails([row], row.id, { ...row, description: '新说明' })
  const restored = parseWorkspace(JSON.stringify({ ...emptyWorkspace(), jobs }))
  assert.deepEqual(restored.jobs[0].deliveryTrace, trace)
  assert.equal(restored.jobs[0].description, '新说明')
  assert.equal(restored.manualActions, undefined)
})

test('拒绝损坏的投递快照，不以更新时间补造日期', () => {
  const row = { ...job('example'), source: '51job' }
  for (const patch of [{ day: '2026-02-31' }, { day: '' }, { kind: 'invalid' }, { jdSummary: '长'.repeat(4001) }]) {
    const jobs = [{ ...row, deliveryTrace: { ...trace, ...patch } }]
    assert.throws(() => parseWorkspace(JSON.stringify({ ...emptyWorkspace(), jobs })), /格式不符/)
  }
})
const job = (id, details = {}) => createJob({ title: '后端工程师', company: '示例公司', ...details }, id, NOW)
const round = (id, extras = {}) => ({
  id, label: '技术一面', date: '2026-11-28', time: '14:30', state: 'scheduled',
  result: '', nextStep: '', followUp: '', reschedules: [], ...extras,
})
const manual = (extras = {}) => ({
  jobId: 'a', title: '示例岗位', company: '示例公司', day: '2026-11-28', channel: 'boss',
  kind: 'application', result: 'confirmed', resumeLabel: 'ERP 方向版', ...extras,
})

test('盲评按同批本人判断比较误推漏推，明确弃评与无样本，不保留输入正文', async () => {
  const { comparisonStats, makeComparison, saveComparison, ratio } = await import('../lib/blind-review.ts')
  const sample = (id, vote, score, corrected, extra = {}) => makeComparison({
    id, platform: 'boss', score, decision: score >= 85 ? 'MATCH' : 'SKIP_AI', jdSummary: '只在内存显示的岗位描述',
    resumeLabel: '个人简历名称', jobName: '岗位名称', delivered: 0, updatedAt: '2026-12-01T12:00:00', ...extra,
  }, 85, vote, 'skills', corrected, { score: 80, employment: 'direct' }, 3000)
  const rows = [sample(1, 'no', 92, 'no'), sample(2, 'yes', 84, 'yes'), sample(3, 'yes', 85, 'yes'),
    sample(4, 'abstain', 85, 'no'), sample(5, 'no', 50, 'abstain'), sample(6, 'yes', 94, 'yes', { decision: 'SKIP_BLACKLIST' })]
  const stats = comparisonStats(rows)
  assert.equal(stats.paired, 4)
  assert.equal(stats.unknown, 1)
  assert.equal(stats.blocked, 1)
  assert.equal(stats.original.falsePositive, '1/2 · 50%')
  assert.equal(stats.original.missed, '1/2 · 50%')
  assert.equal(stats.reviewed.falsePositive, '0/2 · 0%')
  assert.equal(stats.reviewed.missed, '0/2 · 0%')
  assert.equal(stats.reviewed.abstain, 1)
  assert.equal(stats.averageSeconds, 3)
  assert.equal(ratio(0, 0), '暂无样本')
  assert.equal(comparisonStats([]).original.falsePositive, '暂无样本')
  const saved = saveComparison(saveComparison(emptyWorkspace(), rows[0]), rows[0])
  assert.equal(saved.comparisons.length, 1)
  assert.doesNotMatch(JSON.stringify(saved), /只在内存显示|个人简历名称|岗位名称/)
  assert.deepEqual(parseWorkspace(JSON.stringify(saved)), saved)
  assert.throws(() => parseWorkspace(JSON.stringify({ ...saved, comparisons: [{ ...rows[0], jd: '私有信息' }] })), /盲评/)
  assert.throws(() => parseWorkspace(JSON.stringify({ ...saved, comparisons: [rows[0], rows[0]] })), /盲评/)
})

test('盲评只替换揭晓时读到的那条，跨窗口变更不覆盖也不误删', async () => {
  const { makeComparison, saveComparison, removeComparison } = await import('../lib/blind-review.ts')
  const brief = { id: 5, platform: 'boss', decision: 'MATCH', score: 88, updatedAt: '2026-12-12T09:00:00' }
  const a = makeComparison(brief, 85, 'no', 'skills', 'yes', null, 1800)
  const newer = { ...a, corrected: 'no' }
  const state = saveComparison(emptyWorkspace(), a)
  assert.throws(() => saveComparison(state, newer, undefined), /对照已变化/)
  const replaced = saveComparison(parseWorkspace(JSON.stringify(state)), newer, a)
  assert.throws(() => saveComparison(replaced, a, a), /对照已变化/)
  assert.throws(() => removeComparison(replaced, a), /对照已变化/)
  const other = saveComparison(replaced, { ...newer, platform: 'liepin' })
  const removed = removeComparison(parseWorkspace(JSON.stringify(other)), newer)
  assert.deepEqual(removed.comparisons, [{ ...newer, platform: 'liepin' }])
  assert.throws(() => saveComparison(removed, newer, a), /对照已变化/)
})

test('撤回误关联的消息要复核旧状态，独立保留投递、回复与面试，允许再更正首次回复', async () => {
  const { saveFeedback, handleFeedback, retractFeedback, observedOutcomes } = await import('../lib/follow-up.ts')
  const today = '2026-11-28'
  const row = manual({ day: '2026-11-20' })
  const key = manualActionKey(row)
  const msg = { day: '2026-11-21', category: 'offer', applicationKey: key, handled: false }
  const saved = saveFeedback({ ...emptyWorkspace(), jobs: [job('a'), job('b')], manualActions: [row] }, 'a', msg, today)
  const handled = handleFeedback(saved, 'a', msg, true)
  assert.throws(() => retractFeedback(handled, 'a', msg), /已变化/)
  assert.throws(() => retractFeedback(saved, 'b', msg), /已变化/)
  assert.throws(() => saveManualReply(saved, saved.manualActions[0], '', today), /招聘消息/)
  const linked = { ...saved, jobs: [{ ...saved.jobs[0], interviews: [round('round', { applicationKey: key })] }] }
  const kept = retractFeedback(linked, 'a', msg)
  assert.equal(kept.jobs[0].interviews[0].applicationKey, key)
  assert.throws(() => saveManualReply(kept, kept.manualActions[0], '', today), /面试/)
  const undone = retractFeedback(saved, 'a', msg)
  assert.equal(undone.manualActions[0].replyOn, msg.day)
  assert.equal(observedOutcomes(undone, today).offers, 0)
  assert.deepEqual(saveManualReply(undone, undone.manualActions[0], '', today).manualActions, [row])
  assert.deepEqual(parseWorkspace(JSON.stringify(undone)), undone)
})

test('面试回访和消息优先于待核实；一个岗位兼有面试和待核实仍只出现一次', async () => {
  const { todayInbox } = await import('../lib/follow-up.ts')
  const today = '2026-11-28'
  const jobs = [{ ...job('a'), source: '51job', deliveryTrace: trace },
    { ...job('b'), interviews: [round('r', { state: 'awaiting', followUp: today })] },
    { ...job('c'), messages: [{ day: today, category: 'resume', handled: false }] }]
  const inbox = todayInbox({ jobs, manualActions: [manual({ jobId: 'b', result: 'review' })] }, today)
  assert.deepEqual(inbox.map(item => [item.job.id, item.action]), [['c', 'reply'], ['b', 'interview'], ['a', 'verify']])
  assert.deepEqual(inbox[1].reasons.map(r => r.kind), ['today_reply', 'verify'])
  const meeting = todayInbox({ jobs: [{ ...jobs[0], sourceClosed: true, interviews: [round('now'), round('later', { date: '2026-11-29' })] }] }, today)
  assert.equal(meeting.length, 1)
  assert.equal(meeting[0].action, 'interview')
  assert.deepEqual(meeting[0].reasons.map(r => r.label), ['技术一面 · 今天 14:30'])
})

test('桌面待核实与本人标记待核实指向同一次操作，不叠加条数或覆盖既有版本说明', async () => {
  const { pendingTrace, todayInbox, verifyTrace } = await import('../lib/follow-up.ts')
  const today = '2026-11-28'
  const candidate = { ...job('a'), source: '51job', deliveryTrace: trace }
  const record = manual({ day: trace.day, channel: '51job', result: 'review' })
  const initial = { ...emptyWorkspace(), jobs: [candidate], manualActions: [record] }
  const pending = pendingTrace(candidate, initial.manualActions)
  assert.ok(pending)
  assert.deepEqual(todayInbox(initial, today)[0].reasons.map(r => r.label), ['结果待核实 · 1 项'])
  const resolved = verifyTrace(initial, pending, 'confirmed', today)
  assert.deepEqual(resolved.manualActions, [{ ...record, result: 'confirmed' }])
  assert.equal(pendingTrace(candidate, resolved.manualActions), null)
  assert.throws(() => verifyTrace(resolved, pending, 'failed', today), /已更新/)
  assert.equal(pendingTrace({ ...candidate, stage: 'closed' }, []), null)
})

test('完整观察后仅列仍需核实的岗位；按最近一次本人投递计时，不把无登记推断为拒绝', async () => {
  const { observedOutcomes } = await import('../lib/follow-up.ts')
  const today = '2026-12-05'
  const jobs = [
    job('a'), job('recent'), job('replied'), job('message'), job('review'), job('interview'),
    job('closed'), job('later'), job('done'), job('only-click'), job('trace'),
  ]
  jobs[3].messages = [{ day: '2026-12-01', category: 'question', handled: true }]
  jobs[5].interviews = [round('r1')]
  jobs[6].sourceClosed = true
  jobs[7].followUp = '2026-12-06'
  jobs[8].stage = 'rejected'
  jobs[10].source = 'boss'
  jobs[10].deliveryTrace = { kind: 'CONTACT_CLICK', day: '2026-12-02' }
  const manualActions = jobs.filter(j => j.id !== 'only-click').map(j => manual({ jobId: j.id }))
  manualActions[2].replyOn = today
  manualActions.push(manual({ channel: 'email' }), manual({ day: '2026-11-11' }),
    manual({ jobId: 'recent', day: '2026-11-29' }), manual({ jobId: 'review', channel: 'email', result: 'review' }),
    manual({ jobId: 'only-click', kind: 'greeting' }), manual({ jobId: 'missing' }))
  const result = observedOutcomes({ jobs, manualActions }, today)
  assert.deepEqual(result.checks.map(entry => [entry.job.id, entry.day]), [['a', '2026-11-28']])
  assert.equal(result.missingJob, 1)
  assert.equal(result.replies, 0, '第八日的回复不算入前七日，但不能继续提示待核实')
  assert.deepEqual(observedOutcomes({ jobs, manualActions }, '2026-12-04').checks, [])
})

test('消息只保存本人确认的分类和岗位，同岗多原因合并，不凭公司串联投递', async () => {
  const { classifyFeedback, saveFeedback, handleFeedback, todayInbox, observedOutcomes } = await import('../lib/follow-up.ts')
  const today = '2026-11-28'
  const day = '2026-11-20'
  const row = manual({ day })
  const key = manualActionKey(row)
  let data = { ...emptyWorkspace(), jobs: [
    { ...job('a'), stage: 'applied', followUp: '2026-11-26' }, job('b'),
    { ...job('c'), source: '51job', deliveryTrace: trace },
  ], manualActions: [row, manual({ jobId: 'b', day: today, result: 'review' })] }
  assert.equal(classifyFeedback('请发一份最新简历'), 'resume')
  assert.equal(classifyFeedback('方便来参加技术面试吗？'), 'invite')
  assert.equal(classifyFeedback('暂时不合适，谢谢您的简历'), 'reject')
  assert.equal(classifyFeedback('请问到岗时间？'), 'question')
  assert.equal(classifyFeedback('你好'), 'unknown')
  const message = { day: '2026-11-21', category: 'resume', applicationKey: key, handled: false }
  assert.throws(() => saveFeedback(data, 'b', message, today), /投递/)
  data = saveFeedback(data, 'a', message, today)
  assert.deepEqual(saveFeedback(data, 'a', message, today), data)
  data = saveFeedback(data, 'a', { ...message, day: '2026-11-22', category: 'invite' }, today)
  assert.equal(data.manualActions[0].replyOn, '2026-11-21')
  assert.equal(data.jobs[1].messages, undefined)
  assert.deepEqual(updateJobDetails(data.jobs, 'a', { ...data.jobs[0], title: '修改岗位' })[0].messages, data.jobs[0].messages)
  const inbox = todayInbox(data, today)
  assert.deepEqual(inbox.map(item => item.job.id), ['a', 'c', 'b'])
  assert.equal(inbox[0].reasons.length, 3)
  assert.equal(inbox[0].action, 'reply')
  assert.equal(inbox[1].action, 'verify')
  assert.throws(() => parseWorkspace(JSON.stringify({ ...data, jobs: [{ ...data.jobs[0], messages: [{ ...message, raw: '不应保存' }] }] })), /格式/)
  assert.deepEqual(parseWorkspace(JSON.stringify(data)), data)
  data = handleFeedback(data, 'a', message, true)
  assert.equal(todayInbox(data, today)[0].reasons.length, 2)
  data.jobs[0].interviews = [1, 2, 3].map(i => round('r' + i, { date: '2026-11-23', applicationKey: key }))
  data = saveFeedback(data, 'a', { ...message, day: '2026-11-27', category: 'offer', handled: true }, today)
  const review = observedOutcomes({ ...data, manualActions: [...data.manualActions, manual({ jobId: 'c' })] }, today)
  assert.equal(review.eligible, 1)
  assert.equal(review.waiting, 1)
  assert.equal(review.replies, 1)
  assert.equal(review.interviews, 1)
  assert.equal(review.offers, 0, '第 8 天收到的邀约不进入前 7 天观察窗')
  assert.equal(review.unknownVersion, 1)
  assert.equal(review.byChannel[0].base, 1)
  const closed = { ...data, jobs: [{ ...data.jobs[0], sourceClosed: true, followUp: today }] }
  assert.equal(todayInbox(closed, today)[0].reasons[0].kind, 'message')
  assert.deepEqual(todayInbox(closed, today)[0].reasons.map(r => r.kind), ['message', 'overdue_interview', 'overdue_interview', 'overdue_interview'])
  assert.deepEqual(todayInbox({ jobs: [{ ...data.jobs[2], sourceClosed: true }] }, today), [])
})

test('逐句出处只认完整原句，保留数字、单位、否定、同句多页及原段序号', async () => {
  const { resumeOrigins, movementDetails } = await import('../lib/resume-attachment.ts')
  const fields = { fullName: '合成姓名', phone: '本机号码', summary: '维护订单。效率提升2%。',
    experience: '任职2年。参与上线。', education: '示例学院', evidence: '解决 1,200 单异常；核对 12 项。' }
  const pages = [{ number: 1, method: 'pdf-text', text: '维护订单。效率提升12%。任职2月。未参与上线。\n项目经历：解决 1,200 单异常；核对 12 项。' },
    { number: 2, method: 'ocr', text: '教育经历：示例学院\n维护订单。' }]
  const facts = resumeOrigins(fields, pages)
  assert.deepEqual(facts.map(f => [f.text, f.sources.map(s => s.number)]), [
    ['维护订单。', [1, 2]], ['效率提升2%。', []], ['任职2年。', []], ['参与上线。', []],
    ['解决 1,200 单异常；', [1]], ['核对 12 项。', [1]], ['示例学院', [2]],
  ])
  assert.equal(facts[0].sources[1].method, 'ocr')
  assert.doesNotMatch(JSON.stringify(facts), /合成姓名|本机号码|未参与/)
  assert.equal(resumeOrigins({ evidence: '提升 2%' }, [{ number: 1, method: 'pdf-text', text: '提升 2% 仅为目标' }])[0].sources.length, 0)
  assert.deepEqual(movementDetails('skills', 'Java、SQL、Java', 'SQL、Java、Java').map(m => m.from), [2, 1, 3])
  assert.deepEqual(movementDetails('evidence', '甲\n说明\n\n乙', '乙\n\n甲\n说明').map(m => m.from), [2, 1])
  assert.deepEqual(movementDetails('evidence', '完成 2 单', '完成 20 单'), [])
})

test('面试故事只随明确选择的岗位轮次保存；可查找复用，改期保留，过期更正和异常备份被拒绝', async () => {
  const { setInterviewStory, interviewStories, storyText } = await import('../lib/workspace.ts')
  const original = { ...emptyWorkspace(), jobs: ['a', 'b'].map(id => ({ ...job(id), interviews: [round('same')] })) }
  const story = { question: '怎么查库存？', context: '多仓差异', action: '我逐单复核', result: '定位一处重复', learning: '下次提前对账' }
  const saved = setInterviewStory(original, 'a', 'same', story)
  assert.equal(original.jobs[0].interviews[0].story, undefined)
  assert.equal(saved.jobs[1].interviews[0].story, undefined)
  assert.deepEqual(parseWorkspace(JSON.stringify(saved)), saved)
  assert.deepEqual(interviewStories(saved.jobs, '多仓').map(x => x.job.id), ['a'])
  assert.equal(interviewStories(saved.jobs, '不存在').length, 0)
  assert.match(storyText(story), /本人行动：我逐单复核/)
  assert.doesNotMatch(storyText(story), /示例公司/)
  assert.deepEqual(saveInterview(saved.jobs[0], round('same', { date: '2026-12-02' })).interviews[0].story, story)
  assert.throws(() => setInterviewStory(saved, 'a', 'other', story), /轮次/)
  assert.throws(() => setInterviewStory(saved, 'a', 'same', null), /已变化/)
  for (const bad of [{ ...story, action: ' ' }, { ...story, meta: 'extra' }, { ...story, question: '问'.repeat(501) }]) {
    assert.throws(() => setInterviewStory(saved, 'a', 'same', bad, story), /故事/)
    const broken = structuredClone(saved)
    broken.jobs[0].interviews[0].story = bad
    assert.throws(() => parseWorkspace(JSON.stringify(broken)), /格式/)
  }
  assert.deepEqual(setInterviewStory(saved, 'a', 'same', null, story), original)
})

test('备份恢复和清空拒绝过期确认，也允许重新确认后恢复损坏的本机记录', () => {
  const key = 'get-jobs:workspace:v1'
  const current = JSON.stringify(emptyWorkspace())
  const newer = JSON.stringify({ ...emptyWorkspace(), jobs: [job('newer', { title: '另一页刚添加' })] })
  const values = new Map([[key, current], ['unrelated', 'keep']])
  const writes = []
  let unreadable = false
  const originalWindow = Object.getOwnPropertyDescriptor(globalThis, 'window')
  Object.defineProperty(globalThis, 'window', { configurable: true, value: {
    localStorage: {
      getItem(name) {
        if (unreadable) throw new Error('storage blocked fixture')
        return values.get(name) ?? null
      },
      setItem(name, value) { writes.push(['set', name]); values.set(name, value) },
      removeItem(name) { writes.push(['remove', name]); values.delete(name) },
    },
    dispatchEvent() { return true },
  } })
  try {
    const approved = captureWorkspaceCheckpoint()
    values.set(key, newer)
    assert.throws(() => replaceWorkspace(emptyWorkspace(), approved), WorkspaceChangedError)
    assert.throws(() => clearWorkspace(approved), WorkspaceChangedError)
    assert.equal(values.get(key), newer)
    assert.deepEqual(writes, [])

    values.set(key, '{损坏的旧记录')
    const beforeDamageChanged = captureWorkspaceCheckpoint()
    values.set(key, '{另一份损坏的记录')
    assert.throws(() => replaceWorkspace(emptyWorkspace(), beforeDamageChanged), WorkspaceChangedError)
    assert.equal(values.get(key), '{另一份损坏的记录')
    replaceWorkspace(emptyWorkspace(), captureWorkspaceCheckpoint())
    assert.equal(values.get(key), current)
    const beforeUnavailable = captureWorkspaceCheckpoint()
    unreadable = true
    assert.throws(() => clearWorkspace(beforeUnavailable), /无法读取浏览器存储/)
    unreadable = false
    clearWorkspace(captureWorkspaceCheckpoint())
    assert.equal(values.has(key), false)
    assert.equal(values.get('unrelated'), 'keep')
    assert.deepEqual(writes, [['set', key], ['remove', key]])
  } finally {
    if (originalWindow) Object.defineProperty(globalThis, 'window', originalWindow)
    else Reflect.deleteProperty(globalThis, 'window')
  }
})

test('投递待办只从本机准备与确切操作派生；相似、待核实和历史标记不能进待投或已确认', () => {
  const today = '2026-11-28'
  const resume = { id: 'draft-a', name: '已整理材料', target: '', summary: '', skills: '', evidence: '' }
  const saved = (id, patch = {}) => ({
    ...job(id, { title: id, location: '深圳', url: `https://example.invalid/${id}` }),
    stage: 'saved', prep: ['confirmed', 'tailored', 'reviewed'], resumeId: resume.id, ...patch,
  })
  const two = saved('similar', { title: '同名机会', source: 'liepin' })
  const related = saved('other-source', { title: two.title, source: 'boss', sourceApplied: true })
  const differentCity = saved('other-city', { title: two.title, location: '广州', source: '51job' })
  const latest = manual({ jobId: 'sent', channel: 'official' })
  const data = {
    ...emptyWorkspace(), resumes: [resume], jobs: [
      saved('ready'), saved('no-resume', { resumeId: '' }), saved('missing-material', { prep: ['confirmed'] }),
      saved('no-channel', { url: '' }), saved('closed', { stage: 'closed' }), saved('not-shortlisted', { stage: 'inbox' }),
      saved('interview-active', { interviews: [round('active')] }),
      saved('interview-cancelled', { interviews: [round('cancelled', { state: 'cancelled' })] }),
      saved('sent', { stage: 'interview' }), saved('pending'), saved('future'), saved('local-progress', { appliedOn: '2026-11-26' }),
      saved('unverified-import', { stage: 'applied', sourceApplied: true }), two, related, differentCity,
    ], manualActions: [
      manual({ jobId: 'sent', day: '2026-11-20' }), latest,
      manual({ jobId: 'sent', channel: 'email', result: 'review' }),
      manual({ jobId: 'pending', result: 'review' }), manual({ jobId: 'future', day: '2026-11-29' }),
      manual({ jobId: 'ready', kind: 'greeting' }), manual({ jobId: 'ready', result: 'failed' }), manual({ jobId: 'closed' }),
    ],
  }
  const before = JSON.stringify(data)
  const board = applicationWorklist(data, today)
  assert.deepEqual(board.ready.map(row => row.job.id), ['interview-cancelled', 'other-city', 'ready'])
  assert.deepEqual(board.prepare.map(row => [row.job.id, row.reason]), [
    ['missing-material', 'checklist'], ['no-channel', 'channel'], ['no-resume', 'resume'],
  ])
  assert.deepEqual(board.verify.map(row => [row.job.id, row.reason]), [
    ['future', 'date'], ['local-progress', 'progress'], ['other-source', 'imported'], ['pending', 'review'], ['similar', 'similar'],
  ])
  assert.deepEqual(board.confirmed.map(row => [row.job.id, row.record]), [['sent', latest]])
  assert.equal(nextApplicationWorklistGroup(board), 'ready')
  assert.equal(nextApplicationWorklistGroup({ ...board, ready: [] }), 'verify')
  assert.equal(nextApplicationWorklistGroup({ ...board, ready: [], verify: [] }), 'prepare')
  assert.equal(nextApplicationWorklistGroup({ ...board, ready: [], verify: [], prepare: [] }), undefined)
  const ids = Object.values(board).flat().map(row => row.job.id)
  assert.equal(ids.length, new Set(ids).size)
  assert.equal(JSON.stringify(data), before)
  assert.deepEqual(applicationWorklist(data, ''), { ready: [], prepare: [], verify: [], confirmed: [] })
})

test('HTTPS 原渠道链接拒绝脚本、协议相对地址与含凭证 URL', () => {
  for (const url of ['javascript:alert(1)', 'http://example.com/job', '//example.com/job', 'https://u:p@example.com/job', 'https:///job', 'https://example.com\\@other.test', 'https://example.com/\njob']) {
    assert.equal(normalizeLink(url), '', url)
  }
  assert.equal(normalizeLink(' https://EXAMPLE.com/open?id=123#/apply '), 'https://example.com/open?id=123#/apply')
  assert.throws(() => job('a', { url: 'data:text/html,test' }), /HTTPS/)
})

test('粘贴的 JD 只提取明确标签和有效渠道，不猜测职责或覆盖第一个值', () => {
  assert.deepEqual(extractJobFields('岗位：后端工程师\n公司:示例公司\n公司：不要覆盖\n薪资：18-22K\n投递链接：javascript:alert(1)\n职责：这是原文'), {
    title: '后端工程师', company: '示例公司', salary: '18-22K', url: '',
  })
  assert.deepEqual(extractJobFields('原渠道链接：https://example.com/job/1'), { url: 'https://example.com/job/1' })
  assert.deepEqual(extractJobFields('无明确标签的描述'), {})
})

test('仅解析已知的月薪单位；倒置、年薪、日薪、外币和面议不会当成月薪', () => {
  assert.deepEqual(monthlySalary('20-35K·14薪'), { minK: 20, maxK: 35, months: 14 })
  assert.deepEqual(monthlySalary('1.5-2.5万/月'), { minK: 15, maxK: 25, months: null })
  assert.deepEqual(monthlySalary('8000～12000元/月'), { minK: 8, maxK: 12, months: null })
  for (const value of ['35-20K','20-30K/年','20-35万/年','18-20美元K','250-450元/天','面议','0-0K']) {
    assert.equal(monthlySalary(value), null, value)
  }
})

test('多条件一起筛选，月薪按下限，未知值可明确纳入且不会排在前面', () => {
  const records = [
    job('known', { title: 'Java 后端工程师', location: '深圳南山', salary: '20-30K', workplace: 'hybrid' }),
    job('overlap', { title: 'Java 后端工程师', location: '深圳南山', salary: '12-30K', workplace: 'hybrid' }),
    job('unknown', { title: 'Java 后端工程师', location: '深圳南山', salary: '面议', workplace: 'hybrid' }),
    job('other', { title: '前端工程师', location: '深圳南山', salary: '35K', workplace: 'hybrid' }),
    job('far', { title: 'Java 后端工程师', location: '杭州', salary: '30K', workplace: 'hybrid' }),
  ]
  const filters = { ...emptyWorkspace().filters, query: 'java 后端', location: '深圳', minimumK: '18', workplace: 'hybrid', order: 'salary' }
  assert.deepEqual(filterJobs(records, filters, emptyWorkspace().preferences).map(x => x.id), ['known'])
  assert.deepEqual(filterJobs(records, { ...filters, includeUnknownSalary: true }, emptyWorkspace().preferences).map(x => x.id), ['known', 'unknown'])
})

test('偏好匹配独立显示符合、冲突、待核实，Java 不会命中 JavaScript', () => {
  const sample = job('match', { title: '后端工程师', salary: '面议', location: '广州', description: '使用 JavaScript 和 Redis；协助数据治理。' })
  const prefs = { roles: '后端、平台', location: '深圳', minimumK: '20', skills: 'Java, Redis, 数据治理', workplace: 'any' }
  const fit = matchJob(sample, prefs)
  assert.deepEqual(fit.checks.map(x => [x.label, x.state]), [
    ['目标岗位', 'met'], ['期望地点', 'miss'], ['最低月薪', 'unknown'],
    ['Java', 'miss'], ['Redis', 'met'], ['数据治理', 'met'],
  ])
  assert.deepEqual([fit.met, fit.missed, fit.unknown], [3, 2, 1])
  assert.deepEqual(matchJob(sample, { ...prefs, skills: '目标岗位、 JAVA、Java、Redis' }).checks.map(x => x.id), [
    'role', 'location', 'salary', 'skill:目标岗位', 'skill:java', 'skill:redis',
  ])
})

test('岗位雷达区分投递线索和待筛机会，不把招呼、失败或相似岗位当成已投', () => {
  const records = [
    manual({ jobId: 'a', result: 'review' }), manual({ jobId: 'a', channel: 'email' }),
    manual({ jobId: 'a', channel: 'other', result: 'review' }), manual({ jobId: 'pending', result: 'review' }),
    manual({ jobId: 'retry', result: 'failed' }), manual({ jobId: 'greeting', kind: 'greeting' }),
  ]
  const byJob = manualApplicationSignals(records)
  assert.deepEqual([...byJob], [['a', 'confirmed'], ['pending', 'review']])
  assert.deepEqual([...manualApplicationSignals([...records].reverse())].sort(), [...byJob].sort())
  const choices = [
    [job('a'), 'confirmed', false], [job('pending'), 'review', false],
    [{ ...job('imported'), sourceApplied: true }, 'imported', false],
    [{ ...job('progress'), stage: 'applied' }, 'progress', false],
    [{ ...job('past'), appliedOn: '2026-11-26' }, 'progress', false],
    [{ ...job('closed'), stage: 'closed' }, undefined, false],
    [{ ...job('offer'), stage: 'offer' }, undefined, false],
    [{ ...job('round'), interviews: [round('first')] }, undefined, false],
    [{ ...job('cancelled'), interviews: [round('first', { state: 'cancelled' })] }, undefined, true],
    [job('retry'), undefined, true], [job('greeting'), undefined, true], [job('similar-id'), undefined, true],
  ]
  for (const [entry, expected, fresh] of choices) {
    const signal = jobApplicationSignal(entry, byJob.get(entry.id))
    assert.equal(signal, expected, entry.id)
    assert.equal(isUnreviewedOpportunity(entry, signal), fresh, entry.id)
  }
})

test('导入按 ID 或确切链接去重，保留本地阶段与备注，不会合并不同职位 ID', () => {
  const saved = { ...job('kept', { url: 'https://example.com/jobs?id=42&utm_source=old' }), stage: 'interview', note: '已约二面' }
  const result = addJobs([saved], [
    job('different-id', { url: 'https://example.com/jobs?utm_medium=other&id=42' }),
    job('kept', { url: 'https://example.com/jobs?id=500' }),
    job('other-role', { url: 'https://example.com/jobs?id=43' }),
    job('other-location', { location: '深圳' }),
  ])
  assert.equal(result.duplicates, 2)
  assert.equal(result.added, 2)
  assert.equal(result.jobs.find(x => x.id === 'kept').note, '已约二面')
  assert.equal(result.jobs.find(x => x.id === 'kept').stage, 'interview')
})

test('试跑不纳入已有本人留痕或面试的岗位，也不把打招呼、失败或取消面试算成已投', () => {
  const saved = id => ({ ...job(id), stage: 'saved' })
  const jobs = [
    saved('confirmed'), saved('pending'), saved('failed'), saved('greeted'),
    { ...saved('interview'), interviews: [round('technical')] },
    { ...saved('cancelled'), interviews: [round('cancelled', { state: 'cancelled' })] },
    { ...saved('prior-date'), appliedOn: '2026-11-27' },
    { ...saved('source-only'), sourceApplied: true },
    { ...saved('already-applied'), stage: 'applied' },
  ]
  const manualActions = [
    manual({ jobId: 'confirmed' }), manual({ jobId: 'pending', result: 'review' }),
    manual({ jobId: 'failed', result: 'failed' }), manual({ jobId: 'greeted', kind: 'greeting' }),
  ]
  assert.deepEqual([...simulationLocalHolds({ jobs, manualActions })], [
    ['confirmed', 'confirmed'], ['pending', 'review'], ['interview', 'interview'], ['prior-date', 'progress'],
  ])
})

test('重新导入同来源同 ID 只补来源投递线索，不新增岗位或伪造本人确认', () => {
  const listing = { id: '42', title: '数据质量工程师', company: '合成公司', salary: '20-25K',
    url: 'https://example.invalid/jobs/42', sourceApplied: false }
  const imported = readPlatformJobs('boss', { available: true, items: [listing] }, NOW).jobs[0]
  const resume = { id: 'materials-42', name: '已准备简历', target: '', summary: '', skills: 'SQL', evidence: '' }
  const saved = { ...imported, stage: 'saved', prep: ['confirmed', 'tailored', 'reviewed'], resumeId: resume.id,
    followUp: '2026-11-30', note: '保留本人核对结果' }
  const urlOnly = job('manual-link', { url: 'https://example.invalid/jobs/90?utm_source=local' })
  const otherSource = { ...job('other-source'), source: 'liepin' }
  const today = '2026-11-28'
  const workspace = { ...emptyWorkspace(), jobs: [saved, urlOnly, otherSource], resumes: [resume] }
  assert.deepEqual(applicationWorklist(workspace, today).ready.map(row => row.job.id), [saved.id])
  const later = readPlatformJobs('boss', { available: true, items: [
    { ...listing, salary: '25-35K', sourceApplied: true },
    { ...listing, id: '90', url: 'https://example.invalid/jobs/90', sourceApplied: true },
  ] }, NOW).jobs
  const report = addJobs(workspace.jobs, [...later, { ...otherSource, source: 'zhilian', sourceApplied: true }])
  assert.deepEqual(report.jobs, [{ ...saved, sourceApplied: true }, urlOnly, otherSource])
  assert.deepEqual([report.added, report.duplicates, report.refreshedSources], [0, 3, 1])
  const updated = { ...workspace, jobs: report.jobs }
  const board = applicationWorklist(updated, today)
  assert.equal(board.ready.length, 0)
  assert.equal(board.confirmed.length, 0)
  assert.deepEqual(board.verify.map(row => [row.job.id, row.reason]), [[saved.id, 'imported']])
  const retry = addJobs(report.jobs, [imported, ...later])
  assert.deepEqual(retry.jobs, report.jobs)
  assert.equal(retry.refreshedSources, 0)
})

test('跨来源同名岗位只返回可核实线索：区分本人、待核实、导入和本机进度', () => {
  const sampled = (id, source, fields = {}) => ({ ...job(id, { title: 'ERP实施顾问', company: '模拟交付', location: '深圳' }), source, ...fields })
  const current = sampled('current', 'boss', { title: 'ＥＲＰ 实施顾问', workplace: 'hybrid' })
  const original = sampled('confirmed', 'liepin', { company: '模拟 交付', location: '深圳市', stage: 'closed' })
  const pending = sampled('pending', 'zhilian', { location: '地点待确认' })
  const historical = sampled('historical', '51job', { sourceApplied: true })
  const progress = sampled('progress', 'manual', { stage: 'applied' })
  const records = [current, pending, original, historical, progress,
    sampled('same-source', 'boss', { stage: 'applied' }),
    sampled('different-city', 'liepin', { location: '苏州', stage: 'applied' }),
    sampled('in-office', 'liepin', { workplace: 'onsite', stage: 'applied' }),
    sampled('different-company', 'liepin', { company: '模拟交付集团', stage: 'applied' }),
    sampled('different-title', 'liepin', { title: 'ERP实施顾问（采购）', stage: 'applied' }),
    sampled('failed', 'liepin'), sampled('greeted', 'liepin'), sampled('no-evidence', 'liepin'),
  ]
  const attempts = manualApplicationSignals([
    manual({ jobId: 'confirmed', result: 'confirmed' }), manual({ jobId: 'pending', result: 'review' }),
    manual({ jobId: 'failed', result: 'failed' }), manual({ jobId: 'greeted', kind: 'greeting' }),
    manual({ jobId: 'removed', result: 'confirmed' }),
  ])
  const before = JSON.stringify(records)
  const find = indexCrossSourceApplications(records, attempts)
  assert.deepEqual(find(current).map(clue => [clue.job.id, clue.signal, clue.locationMatched]), [
    ['confirmed', 'confirmed', true], ['pending', 'review', false], ['historical', 'imported', true], ['progress', 'progress', true],
  ])
  assert.equal(JSON.stringify(records), before)
  assert.equal(jobApplicationSignal(current, attempts.get(current.id)), undefined)
  assert.equal(isUnreviewedOpportunity(current, undefined), true)
  assert.deepEqual(find(sampled('none', 'boss', { title: 'ERP 实施顾问（不同岗位）' })), [])
})

test('提醒包含今天与逾期，不把已归档岗位重新列为待办', () => {
  const today = '2026-11-28'
  const work = [
    { ...job('today'), stage: 'interview', followUp: today },
    { ...job('future'), stage: 'applied', followUp: '2026-11-29' },
    { ...job('late'), stage: 'saved', followUp: '2026-11-25' },
    { ...job('closed'), stage: 'closed', followUp: '2026-11-26' },
  ]
  assert.deepEqual(jobQueue(work, today).map(x => x.id), ['late', 'today'])
  assert.deepEqual(jobQueue([{ ...job('inbox'), followUp: today }], today).map(x => x.id), ['inbox'])
})

test('示例保留可筛选的岗位和简历，不生成招聘方记录', () => {
  const demo = exampleWorkspace(new Date(NOW))
  assert.equal(demo.jobs.length, 5)
  assert.equal(demo.resumes.length, 1)
  assert.deepEqual(demo.openings, [])
  assert.deepEqual(demo.candidates, [])
})

test('简历文案只复用用户填写的经历，未填写则提示，不编造匹配', () => {
  assert.equal(buildPitch(job('a'), undefined), '')
  const text = buildPitch(job('a'), { name: '平台版', target: '平台研发', skills: 'Go, SQL', summary: '参与内部服务开发', evidence: '在本地验证一条 SQL 报表链路', id: 'r' })
  assert.match(text, /示例公司.*后端工程师/)
  assert.match(text, /在本地验证一条 SQL 报表链路/)
  assert.doesNotMatch(text, /\d+年|提升|精通/)
  assert.equal(safeCopyText('  \n '), '')
})

test('简历证据对照去重，分开标记存在和缺少关键字线索', () => {
  const role = job('skills', { skills: 'SQL、java、Java、Redis' })
  const resume = { id: 'r', skills: 'JavaScript', summary: '用 SQL 整理报表', evidence: '维护 Redis 缓存' }
  assert.deepEqual(resumeEvidence(role, resume), [
    { skill: 'SQL', found: true }, { skill: 'Java', found: false }, { skill: 'Redis', found: true },
  ])
  assert.deepEqual(resumeEvidence(job('unknown'), resume), [])
})

test('简历核对按实际版本内容，不清除已核对岗位和既有跟进', () => {
  const resume = { id: 'sample', name: '材料版', target: '实施', summary: '负责实施', skills: 'SQL', evidence: '核对数据' }
  assert.equal(sameResumeMaterial(resume, { ...resume }), true)
  assert.equal(sameResumeMaterial(resume, undefined), false)
  assert.equal(sameResumeMaterial(undefined, undefined), true)
  for (const key of Object.keys(resume)) assert.equal(sameResumeMaterial(resume, { ...resume, [key]: '已改' }), false, key)
  const original = { ...job('a'), resumeId: resume.id, prep: ['confirmed', 'reviewed', 'tailored'],
    stage: 'interview', note: '既有跟进', interviews: [round('a1')] }
  assert.deepEqual(resetJobResumePrep(original), { ...original, prep: ['confirmed'] })
  assert.deepEqual(resetJobResumePrep(original, ''), { ...original, resumeId: '', prep: ['confirmed'] })
})

test('备份可往返；损坏、未来版本、重复 ID、非法地址及悬挂招聘关系被拒绝', () => {
  const state = { ...emptyWorkspace(), jobs: [job('a')] }
  assert.deepEqual(parseWorkspace(JSON.stringify(state)), state)
  assert.throws(() => parseWorkspace('{invalid'), /读取/)
  assert.throws(() => parseWorkspace(JSON.stringify({ ...state, version: 2 })), /版本/)
  assert.throws(() => parseWorkspace(JSON.stringify({ ...state, jobs: [job('a'), job('a')] })), /重复/)
  assert.throws(() => parseWorkspace(JSON.stringify({ ...state, jobs: [{ ...job('a'), url: 'javascript:1' }] })), /格式/)
  assert.throws(() => parseWorkspace(JSON.stringify({ ...state, jobs: [{ ...job('a'), followUp: '2026-02-30' }] })), /格式/)
  assert.throws(() => parseWorkspace(JSON.stringify({ ...state, candidates: [
    { id: 'person', openingId: 'absent', alias: '候选人 A', source: '', stage: 'new', followUp: '', evidence: '', updatedAt: NOW },
  ] })), /不存在/)
})

test('旧备份不丢备注，新面试记录往返并拒绝无效日期、时间和重复轮次', () => {
  const old = { ...emptyWorkspace(), jobs: [{ ...job('old'), note: '已有投递备注' }] }
  assert.deepEqual(parseWorkspace(JSON.stringify(old)), old)
  const read = interviews => parseWorkspace(JSON.stringify({ ...old, jobs: [{ ...old.jobs[0], interviews }] }))
  const records = [round('a'), round('b', { reschedules: [{ date: '2026-11-27', time: '15:30' }] })]
  assert.deepEqual(read(records).jobs[0].interviews, records)
  for (const bad of [null, [round('a', { date: '2026-02-30' })], [round('a', { time: '24:00' })],
    [round('a'), round('a')], [round('a', { reschedules: [{ date: '', time: '' }] })]]) {
    assert.throws(() => read(bad), /格式/)
  }
})

test('人工留痕允许旧备份和已删除岗位的历史，但拒绝重复、假回执和非法日期', () => {
  const old = { ...emptyWorkspace(), jobs: [{ ...job('a'), sourceApplied: true }] }
  assert.deepEqual(parseWorkspace(JSON.stringify(old)), old)
  const archivedHistory = { ...old, jobs: [], manualActions: [manual()] }
  assert.deepEqual(parseWorkspace(JSON.stringify(archivedHistory)), archivedHistory)
  for (const invalid of [null, [manual(), manual({ result: 'review' })], [manual({ day: '2026-02-30' })],
    [manual({ channel: 'unknown' })], [manual({ result: 'platform_success' })], [manual({ arbitrary: 'extra field' })]]) {
    assert.throws(() => parseWorkspace(JSON.stringify({ ...old, manualActions: invalid })), /格式|重复/)
  }
})

test('V1 旧备份仍可读，只允许在已确认投递上保留有效回复日期', () => {
  const legacy = { ...emptyWorkspace(), jobs: [job('a')], manualActions: [manual()] }
  assert.deepEqual(parseWorkspace(JSON.stringify(legacy)), legacy)
  const read = manualActions => parseWorkspace(JSON.stringify({ ...legacy, manualActions }))
  const replied = manual({ replyOn: '2026-11-29' })
  assert.deepEqual(read([replied]).manualActions, [replied])
  for (const invalid of [
    manual({ replyOn: '' }), manual({ replyOn: null }), manual({ replyOn: '2026-11-27' }),
    manual({ day: '2026-02-21', replyOn: '2026-02-30' }),
    { ...replied, kind: 'greeting' }, { ...replied, result: 'review' }, { ...replied, result: 'failed' },
    { ...replied, replyText: '不应导入聊天正文' },
  ]) assert.throws(() => read([invalid]), /格式/)
  assert.throws(() => read([replied, manual()]), /重复/)
})

test('回复仅关联指定的本人确认投递，可更正和清除，不覆盖其他窗口的结果', () => {
  const today = '2026-12-01'
  const target = manual()
  const other = manual({ channel: 'official' })
  const data = { ...emptyWorkspace(), jobs: [job('a')], manualActions: [target, other] }
  for (const invalid of ['2026-11-27', '2026-11-31', '2026-12-02']) {
    assert.throws(() => saveManualReply(data, target, invalid, today), /回复日期/)
  }
  for (const excluded of [manual({ result: 'review' }), manual({ result: 'failed' }), manual({ kind: 'greeting' })]) {
    assert.throws(() => saveManualReply({ ...data, manualActions: [excluded] }, excluded, today, today), /本人确认投递/)
  }
  assert.throws(() => saveManualReply({ ...data, jobs: [] }, target, today, today), /本人确认投递/)
  const added = saveManualReply(data, target, target.day, today)
  assert.equal(added.jobs, data.jobs)
  assert.deepEqual(added.manualActions, [{ ...target, replyOn: target.day }, other])
  assert.equal(saveManualReply(added, target, target.day, today), added)
  assert.throws(() => saveManualReply(added, target, today, today), /已在别处更新/)
  const corrected = saveManualReply(added, added.manualActions[0], today, today)
  assert.deepEqual(corrected.manualActions, [{ ...target, replyOn: today }, other])
  assert.deepEqual(saveManualReply(corrected, corrected.manualActions[0], '', today), data)
})

test('已关联回复的投递不会被移到其他日期、渠道或类型，更新版本标签时保留回复', () => {
  const today = '2026-11-29'
  const target = manual({ replyOn: today })
  const data = { ...emptyWorkspace(), jobs: [job('a')], manualActions: [target] }
  const signature = manualActionKey(target)
  for (const change of [{ day: today }, { channel: 'email' }, { kind: 'greeting' }, { result: 'failed' }]) {
    assert.throws(() => saveManualAction(data, 'a', { ...target, ...change }, today, signature), /先清除回复日期/)
  }
  const updated = saveManualAction(data, 'a', { ...target, resumeLabel: '新标签' }, today, signature)
  assert.deepEqual(updated.manualActions, [{ ...target, resumeLabel: '新标签' }])
  assert.deepEqual(parseWorkspace(JSON.stringify(updated)), updated)
})

test('备份中的面试来源必须是同一岗位的一条已登记回复的投递', () => {
  const replied = manual({ replyOn: '2026-11-28' })
  const link = manualActionKey(replied)
  const read = (applicationKey, actions = [replied]) => parseWorkspace(JSON.stringify({
    ...emptyWorkspace(), jobs: [{ ...job('a'), interviews: [round('a1', { applicationKey })] }], manualActions: actions,
  }))
  assert.equal(read(undefined).jobs[0].interviews[0].applicationKey, undefined)
  assert.equal(read(link).jobs[0].interviews[0].applicationKey, link)
  for (const invalid of ['', null, manualActionKey(manual({ channel: 'other' }))]) {
    assert.throws(() => read(invalid), /格式|关联/)
  }
  for (const actions of [[], [manual()], [manual({ result: 'review' })]]) assert.throws(() => read(link, actions), /关联/)
  const different = manual({ jobId: 'other', replyOn: '2026-11-28' })
  assert.throws(() => read(manualActionKey(different), [different]), /关联/)
})

test('关联已有轮次不新增面试、不改岗位状态，改期保留关联，解除不删原记录', () => {
  const today = '2026-11-29'
  const sent = manual({ replyOn: today })
  const another = manual({ channel: 'official', replyOn: today })
  const first = round('first', { result: '原面试结果' })
  const second = round('second')
  const data = { ...emptyWorkspace(), jobs: [{ ...job('a'), stage: 'saved', note: '原岗位备注', interviews: [first, second] }],
    manualActions: [sent, another] }
  const key = manualActionKey(sent)
  const bound = setInterviewApplication(data, 'a', 'second', key)
  assert.deepEqual(bound.jobs[0], { ...data.jobs[0], interviews: [first, { ...second, applicationKey: key }] })
  assert.equal(bound.manualActions, data.manualActions)
  assert.equal(setInterviewApplication(bound, 'a', 'second', key), bound)
  assert.throws(() => setInterviewApplication(bound, 'a', 'second', manualActionKey(another)), /关联已改变/)
  assert.throws(() => setInterviewApplication(data, 'a', 'missing', key), /轮次/)
  assert.throws(() => setInterviewApplication({ ...data, manualActions: [manual()] }, 'a', 'second', key), /已有回复/)
  assert.throws(() => saveManualReply(bound, sent, '', today), /先解除/)
  const moved = saveInterview(bound.jobs[0], { ...second, date: today, time: '15:30' })
  assert.equal(moved.interviews[1].applicationKey, key)
  assert.deepEqual(moved.interviews[1].reschedules, [{ date: second.date, time: second.time }])
  const unlinked = setInterviewApplication(bound, 'a', 'second', '', key)
  assert.deepEqual(unlinked, data)
  assert.deepEqual(saveManualReply(unlinked, sent, '', today).manualActions, [manual(), another])
})

test('重复提交只保留一条，允许核实后更正，不改投递进度或岗位备注', () => {
  const today = '2026-11-28'
  const initial = { ...emptyWorkspace(), jobs: [{ ...job('a'), note: '原有备注' }] }
  const pending = saveManualAction(initial, 'a', manual({ result: 'review' }), today)
  assert.equal(manualDaily(pending.manualActions, today).total.applications, 0)
  const saved = saveManualAction(pending, 'a', manual(), today)
  assert.equal(saved.manualActions.length, 1)
  assert.equal(saveManualAction(saved, 'a', manual(), today), saved)
  assert.deepEqual(saved.jobs, initial.jobs)
  assert.equal(manualDaily(saved.manualActions, today).total.applications, 1)
  const corrected = saveManualAction(saved, 'a', manual({ day: '2026-11-27' }), today, manualActionKey(saved.manualActions[0]))
  assert.equal(manualDaily(corrected.manualActions, today).total.applications, 0)
  assert.equal(manualDaily(corrected.manualActions, '2026-11-27').total.applications, 1)
  assert.throws(() => saveManualAction(saved, 'a', manual({ day: '2026-11-29' }), today), /晚于/)
})

test('快捷登记不会替换已确认的操作或抹掉使用过的版本，手动更正仍可撤回', () => {
  const today = '2026-11-28'
  const jobEntry = { ...job('a'), note: '已有投递准备' }
  const original = saveManualAction({ ...emptyWorkspace(), jobs: [jobEntry] }, 'a', manual(), today)
  const existing = original.manualActions[0]
  assert.equal(saveManualAction(original, 'a', manual({ resumeLabel: '' }), today), original)
  for (const updates of [{ result: 'review' }, { result: 'failed' }, { resumeLabel: '另一份简历' }]) {
    assert.throws(() => saveManualAction(original, 'a', manual(updates), today), /原记录.*更正/)
  }
  const corrected = saveManualAction(original, 'a', manual({ result: 'review' }), today, manualActionKey(existing))
  assert.deepEqual(corrected.manualActions, [{ ...existing, result: 'review' }])
  assert.equal(corrected.jobs, original.jobs)
  assert.deepEqual(manualDaily(corrected.manualActions, today).total, { greetings: 0, applications: 0, failed: 0, review: 1 })
})

const versionA = 'rv_abcdef01-0000-4000-8000-000000000001_abcdef01-0000-4000-8000-000000000002'
const versionB = 'rv_abcdef01-0000-4000-8000-000000000001_abcdef01-0000-4000-8000-000000000003'
const versionSnapshot = (id, name) => ({ id, name, target: '', summary: '', skills: '', evidence: '' })

const candidate = {
  id: 402, platform: '51job', jobName: '数据分析', companyName: '演示公司', score: 85, decision: 'MATCH',
  jobUrl: 'https://jobs.51job.com/shanghai/402.html', jdSummary: '重扫后的内容', jdSource: 'CARD',
  benefitTags: '双休,五险一金', delivered: 1, resumeVersionId: reviewedSource(versionB).versionId,
  deliveryTrace: { ...trace, resumeVersionId: reviewedSource(versionA).versionId },
}

test('过久未观察和手动归档保留记录，但旧页面核对版本不能再勾选', () => {
  const row = { ...candidate, id: 401, score: 81, delivered: 0, deliveryTrace: null, deliveryReview: { revision: 'a'.repeat(64) } }
  for (const care of [{ archived: true }, { stale: true }]) {
    assert.equal(canSelectCandidate({ ...row, care }, 75), false)
    assert.equal(canReviewCandidate({ ...row, care }, 75), false)
    assert.match(matchIssue({ ...row, care }, 75), /归档|未观察/)
    assert.equal(matchIssue({ ...row, care, decision: 'SKIP_CLOSED' }, 75), '岗位已关闭')
  }
  assert.equal(canReviewCandidate({ ...row, care: { archived: false, stale: false } }, 75), true)
})

test('不投此岗独立于普通归档和评分，旧核对版本也不能勾选或误报已恢复', async () => {
  const row = { ...candidate, delivered: 0, deliveryTrace: null, deliveryReview: { revision: 'a'.repeat(64) },
    care: { revision: 6, archived: false, excluded: true, canExclude: true } }
  assert.equal(matchIssue(row, 75), '不再投递')
  assert.equal(canReviewCandidate(row, 75), false)
  assert.equal(canReviewCandidate({ ...row, care: {}, radar: { actionPending: true } }, 75), false)
  assert.match(clearPoolPrompt('本机'), /不再投递.*保留/)
  const { exclusionReceipt } = await import('../lib/candidate-pool.ts')
  const reply = { success: true, care: { revision: 7, excluded: false, archived: true } }
  assert.equal(exclusionReceipt(reply, 6, false), true, '恢复前的普通归档不应被抹掉')
  for (const invalid of [{}, null, { ...reply, success: false }, { ...reply, care: { revision: 6, excluded: false } }]) {
    assert.throws(() => exclusionReceipt(invalid, 6, false))
  }
  assert.throws(() => exclusionReceipt(reply, 6, true))
  assert.throws(() => exclusionReceipt({ success: true, care: { revision: 7, excluded: true, archived: false } }, 6, true))
})

test('卡片优先说明真实阻断，再按证据提示改简历或核对，不生成新分数', async () => {
  const { cardDecision } = await import('../lib/candidate-pool.ts')
  const row = { ...candidate, delivered: 0, deliveryTrace: null, deliveryReview: { revision: 'a'.repeat(64) },
    missingSkills: '项目交付经验', matchedEvidence: '自动化报表' }
  assert.equal(cardDecision(row, 75).label, '可核对投递')
  assert.match(cardDecision(row, 75).hint, /简历.*项目交付经验/)
  assert.equal(cardDecision(row, 90).label, '低于当前门槛')
  assert.match(cardDecision({ ...row, deliveryReview: { blockedReason: '材料有变' } }, 75).hint, /材料有变/)
  assert.equal(cardDecision({ ...row, care: { excluded: true, archived: true } }, 75).label, '不再投递')
  assert.equal(cardDecision({ ...row, decision: 'SKIP_CLOSED' }, 75).label, '岗位已关闭')
  assert.equal(cardDecision({ ...row, decision: 'NO_AI', score: 0 }, 75).label, '待本人核对')
  assert.equal(cardDecision({ ...row, delivered: 1 }, 75).label, '已有操作')
  assert.match(cardDecision({ ...row, companyBrief: { riskLevel: 'HIGH' } }, 75).hint, /企业/)
  assert.match(cardDecision({ ...row, missingSkills: '无', riskReason: '无' }, 75).hint, /自动化报表/)
})

test('候选导出使用核实后的福利，不回填被本人否认的原标签或通勤', () => {
  const row = { benefitTags: '双休,年终奖', care: { commuteMinutes: 28, conditions: {
    rest: { state: 'NO', source: 'USER' }, bonus: { state: 'VERIFY', source: 'AI' },
    month13: { state: 'YES', source: 'SALARY' }, month14: { state: 'YES', source: 'SALARY' },
    fund: { state: 'YES', source: 'USER' }, fullFund: { state: 'YES', source: 'USER' },
  } } }
  assert.equal(verifiedBenefits(row), '至少 14 薪、足额公积金')
  assert.equal(verifiedBenefits({ ...row, care: { conditions: {} } }), '')
  assert.equal(verifiedBenefits({ benefitTags: '双休' }), '双休')
})

test('平台和总池清空明确归档和保留范围，缺少移除数量不能当成功', () => {
  assert.match(clearPoolPrompt('猎聘'), /猎聘.*未操作.*归档.*核实.*不能撤销.*已有操作.*保留/)
  assert.match(clearPoolReceipt('猎聘', { success: true, removed: 0 }), /0 条.*已有操作保留/)
  for (const value of [null, {}, { success: true }, { success: false, removed: 1 }, { success: true, removed: -1 }]) {
    assert.throws(() => clearPoolReceipt('猎聘', value))
  }
})

test('偏好本机读取只接受枚举和整数，不把住宅地址或未知字段放进请求', () => {
  const example = { keys: ['rest', 'bonus'], strict: true, commuteMax: 40 }
  assert.deepEqual(readPreferences(JSON.stringify(example)), example)
  for (const patch of [{ keys: ['rest', 'bad'] }, { keys: ['rest', 'rest'] }, { strict: 'true' }, { commuteMax: 2.5 },
    { commuteMax: -1 }, { commuteMax: 361 }, { address: '不应存储此信息' }]) {
    assert.equal(readPreferences(JSON.stringify({ ...example, ...patch })), null)
  }
  assert.equal(readPreferences('not json'), null)
  assert.equal(readPreferences(null), null)
  const params = new URLSearchParams()
  applyPreferences(params, example)
  assert.equal(params.toString(), 'prefer=rest%2Cbonus&commuteMax=40&strict=true')
  assert.equal(parseMinutes('0'), 0)
  assert.equal(parseMinutes(''), null)
  assert.equal(parseMinutes('04'), 4)
  for (const bad of ['-1', '1.5', '361', '距离5公里', '1e2']) assert.equal(parseMinutes(bad), undefined)
})

test('手选和全选都按当前门槛判断，不拿历史 MATCH 代替资格', () => {
  const row = { ...candidate, delivered: 0, deliveryTrace: null, score: 75 }
  assert.equal(matchIssue(row, 75), '')
  assert.equal(matchIssue(row, 85), '低于当前门槛')
  assert.equal(matchIssue({ ...row, bossFacts: { closed: true } }, 75), '岗位已关闭')
  assert.equal(canSelectCandidate(row, 85), false)
  assert.equal(canSelectCandidate(row, 75), true)
  assert.equal(canSelectCandidate(row, 70), true)
  assert.equal(canSelectCandidate({ ...row, decision: 'SKIP_AI' }, 70), false)
  for (const value of [null, undefined, NaN, '70', 101]) {
    assert.equal(canSelectCandidate(row, value), false)
    assert.equal(matchIssue(row, value), '门槛待核实')
    assert.equal(canSelectCandidate({ ...row, score: value }, 70), false)
    assert.equal(scoreLabel({ ...row, score: value }), '未评分')
  }
})

test('定向请求只包含已核对的整批编号、草稿和版本；材料缺失、刷新变化或错岗不能沿用确认', () => {
  const row = { ...candidate, id: 401, score: 75, delivered: 0, deliveryTrace: null, greetingDraft: '原稿', deliveryReview: { revision: 'a'.repeat(64) } }
  assert.equal(canReviewCandidate(row, 75), true)
  assert.equal(canReviewCandidate(row, 76), false)
  for (const review of [null, {}, { revision: 'short' }, { ...row.deliveryReview, blockedReason: '已操作' }]) {
    assert.equal(canReviewCandidate({ ...row, deliveryReview: review }, 75), false)
  }
  assert.equal(sameSelection(row, { ...row }), true)
  assert.equal(sameSelection(row, { ...row, greetingDraft: '新稿' }), false)
  assert.equal(sameSelection(row, { ...row, deliveryReview: { revision: 'b'.repeat(64) } }), false)
  assert.equal(sameSelection(row, { ...row, id: 402 }), false)
  assert.deepEqual(deliveryRequest([row]), {
    candidateIds: [401], expectedGreetings: { 401: '原稿' }, expectedReviews: { 401: 'a'.repeat(64) },
  })
})

test('回执不明不能普通勾选或自动带回确认；单岗重试仍核对材料、门槛和防重版本', () => {
  const proof = 'd'.repeat(64)
  for (const manual of [true, false]) {
    const row = { ...candidate, decision: manual ? 'NO_AI' : 'MATCH', score: manual ? 0 : 90,
      delivered: 0, deliveryTrace: null, retryReview: proof, deliveryReview: { revision: 'a'.repeat(64) } }
    assert.equal(canSelectCandidate(row, 75, manual), false)
    assert.equal(canReviewCandidate(row, 75, manual), false)
    assert.equal(canRetryCandidate(row, 75), true)
    assert.equal(canRetryCandidate(row, 95), manual)
    assert.equal(sameSelection(row, { ...row, retryReview: null }), false)
    assert.equal(sameSelection(row, { ...row, retryReview: 'e'.repeat(64) }), false)
    assert.equal(deliveryRequest([row], manual).confirmedRetry, undefined)
    assert.equal(deliveryRequest([row], manual, proof).confirmedRetry, proof)
    for (const change of [{ retryReview: 'not-valid' }, { deliveryTrace: trace }, { radar: { actionPending: true } },
      { decision: 'SKIP_CLOSED' }, { care: { excluded: true } }, { deliveryReview: null }, { delivered: 1 }]) {
      assert.equal(canRetryCandidate({ ...row, ...change }, 75), false)
    }
    assert.equal(canReviewCandidate({ ...row, retryReview: null, deliveryTrace: trace }, 75, manual), false)
  }
  assert.match(clearPoolPrompt('本机'), /防重保护.*重抓后可能再次入选/)
})

test('无 AI 仅在本人核对模式可选，不能借此跳过失效、过滤、材料或上次操作核查', () => {
  const row = { ...candidate, id: 7, score: 0, decision: 'NO_AI', delivered: 0, deliveryTrace: null,
    deliveryReview: { revision: 'b'.repeat(64) } }
  assert.equal(canReviewCandidate(row, 95), false)
  assert.equal(canReviewCandidate(row, 95, true), true)
  assert.equal(scoreLabel(row), '未评分')
  assert.equal(deliveryRequest([row], true).manual, true)
  for (const decision of ['MATCH', 'SKIP_AI', 'SCORE_FAILED', 'NEEDS_REVIEW', 'MISSING_INFO', 'SKIP_CLOSED', 'SKIP_BLACKLIST']) {
    assert.equal(canReviewCandidate({ ...row, decision, score: 98 }, 70, true), false, decision)
  }
  for (const change of [{ delivered: 1 }, { deliveryTrace: {} }, { care: { excluded: true } }, { care: { stale: true } },
    { radar: { actionPending: true } }, { deliveryReview: null }, { jobUrl: 'https://invalid.example/job' }]) {
    assert.equal(canReviewCandidate({ ...row, ...change }, 70, true), false)
  }
})

test('BOSS 关闭、外包、黑名单或错误详情地址不允许勾选，关闭也不能新建投递待办', () => {
  const live = { ...candidate, platform: 'boss', delivered: 0, deliveryTrace: null,
    jobUrl: 'https://www.zhipin.com/job_detail/e_84.html?ref=test' }
  assert.equal(canSelectCandidate(live, 70), true)
  for (const bossFacts of [{ closed: true }, { blacklistReason: '同公司同类拒投' }, { outsourcingReason: '明确驻场' }]) {
    assert.equal(canSelectCandidate({ ...live, bossFacts }, 70), false)
  }
  for (const url of ['https://www.zhipin.com/chat', 'https://www.zhipin.com/job_detail/../x.html', 'https://x.zhipin.com/job_detail/e_84.html']) {
    assert.equal(canSelectCandidate({ ...live, jobUrl: url }, 70), false)
  }
  assert.throws(() => transferCandidate(emptyWorkspace(), { ...live, decision: 'SKIP_CLOSED' }, NOW), /关闭/)
  assert.equal(scoreLabel({ ...live, decision: 'SKIP_CLOSED', score: 91 }), '历史 91 分')
  assert.equal(scoreLabel({ ...live, decision: 'SKIP_CLOSED', score: 0 }), '不再评分')
})

test('平台明确闭岗只暂停普通跟进和投递准备，不丢本人记录、约面及待回复面试', () => {
  const today = '2026-11-28'
  const saved = { ...job('s'), stage: 'saved', sourceClosed: true }
  const applied = { ...saved, id: 'applied', stage: 'applied', followUp: today }
  const interviewing = { ...applied, id: 'interviewing', stage: 'interview', interviews: [
    round('r1', { state: 'awaiting', followUp: today }), round('r2', { state: 'scheduled', date: '2026-12-02' }),
  ] }
  const jobs = [saved, applied, interviewing, { ...saved, id: 'no-date' }]
  const manualActions = [manual({ jobId: 'no-date', day: today, kind: 'application', result: 'confirmed' })]
  assert.deepEqual(jobQueue(jobs, today), [])
  assert.deepEqual(manualUnscheduledFollowUps(manualActions, jobs, today), [])
  const board = applicationWorklist({ jobs, manualActions, resumes: [] }, today)
  assert.deepEqual([board.ready.length, board.prepare.length, board.verify.length, board.confirmed.length], [0, 0, 0, 1])
  assert.equal(interviewAgenda(jobs, today).upcoming.length, 1)
  assert.deepEqual(todayFollowUps({ jobs, manualActions }, today).map(x => x.reasons.map(r => r.kind)), [['today_reply']])
})

test('按 BOSS 站点编号精确关联闭岗，不能按同名岗位或候选本地编号猜测，备份不带临时标记', () => {
  const one = { ...job('candidate-boss-42'), source: 'boss', url: 'https://www.zhipin.com/job_detail/p0.html?q=1' }
  const other = { ...one, id: 'other', url: 'https://www.zhipin.com/job_detail/another.html' }
  const data = { ...emptyWorkspace(), jobs: [one, other, { ...one, id: 'manual', source: 'manual' }] }
  const projected = withBossClosures(data, new Set(['p0']))
  assert.deepEqual(projected.jobs.map(j => !!j.sourceClosed), [true, false, false])
  assert.equal(JSON.stringify(projected), JSON.stringify(data))
  assert.equal(withBossClosures(data, new Set(['42'])).jobs[0].sourceClosed, undefined)
  assert.equal(withBossClosures(data, new Set()).jobs[0].sourceClosed, undefined)
})

test('候选岗位只从完整明确的技能行取值，不从福利、标签或半截要求推测', () => {
  const item = { ...candidate, jdSource: 'DETAIL', jdSummary: '技能：SQL、Python\n福利：双休' }
  assert.equal(transferCandidate(emptyWorkspace(), item, NOW).jobs[0].skills, 'SQL、Python')
  const cut = { ...item, jdSource: 'TRUNCATED', jdSummary: '五险一金\n技能：Pyth' }
  assert.equal(transferCandidate(emptyWorkspace(), cut, NOW).jobs[0].skills, '')
  const card = { ...item, jdSource: 'CARD', jdSummary: '技能：五险一金 双休' }
  assert.equal(transferCandidate(emptyWorkspace(), card, NOW).jobs[0].skills, '')
})

test('候选转入只关联当时的唯一核对版本，福利不变成技能，旧数据不猜时间或材料', () => {
  const data = { ...emptyWorkspace(), resumes: [versionSnapshot(versionA, '同名'), versionSnapshot(versionB, '同名')] }
  const [row] = transferCandidate(data, candidate, NOW).jobs
  assert.equal(row.resumeId, versionA)
  assert.equal(row.skills, '')
  assert.match(row.note, /福利：双休,五险一金/)
  assert.equal(row.stage, 'saved')
  assert.equal(row.appliedOn, '')
  assert.equal(jobApplicationSignal(row), 'review')
  const absent = { ...data, resumes: [data.resumes[1]] }
  assert.equal(transferCandidate(absent, candidate, NOW).jobs[0].resumeId, '')
  const duplicate = versionSnapshot(versionA.replace('000000000001_', '000000000009_'), '同名')
  const ambiguous = { ...data, resumes: [...data.resumes, duplicate] }
  assert.equal(transferCandidate(ambiguous, candidate, NOW).jobs[0].resumeId, '')
  const legacy = { ...candidate, updatedAt: '2026-11-29', deliveryTrace: null }
  const [old] = transferCandidate(data, legacy, NOW).jobs
  assert.equal(old.appliedOn, '')
  assert.equal(old.resumeId, '')
  assert.equal(old.sourceApplied, true)
  const [fresh] = transferCandidate(data, { ...legacy, delivered: 0 }, NOW).jobs
  assert.equal(fresh.resumeId, versionB)
})

test('完整批次回执可以补充同一操作，不能覆盖用户编辑或通过相同链接串岗', () => {
  const data = emptyWorkspace()
  const [row] = transferCandidate(data, candidate, NOW).jobs
  const reported = { ...candidate, deliveryTrace: { ...candidate.deliveryTrace, kind: 'BATCH_REPORTED' } }
  const [applied] = transferCandidate({ ...data, jobs: [row] }, reported, NOW).jobs
  assert.equal(applied.stage, 'applied')
  assert.equal(applied.appliedOn, trace.day)
  assert.equal(applied.sourceApplied, true)
  const prior = { ...row, stage: 'interview', appliedOn: '2026-11-26', note: '手动备注', interviews: [round('i')] }
  const saved = transferCandidate({ ...data, jobs: [prior] }, reported, NOW)
  assert.deepEqual(saved.jobs, [{ ...prior, sourceApplied: true, deliveryTrace: reported.deliveryTrace }])
  assert.deepEqual(transferCandidate({ ...data, jobs: saved.jobs }, reported, NOW).jobs, saved.jobs)
  const conflict = { ...reported, deliveryTrace: { ...reported.deliveryTrace, day: '2026-11-25' } }
  assert.deepEqual(transferCandidate({ ...data, jobs: [prior] }, conflict, NOW).jobs, [prior])
  const other = job('independent', { url: reported.jobUrl })
  assert.deepEqual(transferCandidate({ ...data, jobs: [other] }, reported, NOW).jobs, [other])
})

test('评分异常或非本平台链接不可选，不把未知资料或失败记为真实零分', () => {
  const pending = { ...candidate, delivered: 0, deliveryTrace: null }
  assert.equal(canSelectCandidate(pending, 70), true)
  for (const decision of ['SCORE_FAILED', 'NEEDS_REVIEW', 'MISSING_INFO', 'NO_AI', 'SKIP_AI_REJECT']) {
    const row = { ...pending, score: 0, decision }
    assert.equal(canSelectCandidate(row, 70), false)
    assert.equal(scoreLabel(row), '未评分')
  }
  assert.equal(scoreLabel({ ...pending, decision: 'SKIP_AI', score: 0 }), '0 分')
  assert.equal(jdLabel({ ...pending, jdSource: undefined }), '历史资料，完整度未知')
  assert.equal(jdLabel({ ...pending, jdSummary: ' ' }), '缺少岗位说明')
  for (const jobUrl of ['http://jobs.51job.com/1.html', 'https://jobs.51job.com.invalid/1', 'https://user@jobs.51job.com/1']) {
    assert.equal(candidateLink({ ...pending, jobUrl }), '')
    assert.equal(canSelectCandidate({ ...pending, jobUrl }, 70), false)
  }
})

test('实际投递显式关联核对版：不按名称猜、不复制正文、不覆盖已有选择', () => {
  const today = '2026-11-28'
  const version = { ...versionSnapshot(versionA, '真实的核对版'), summary: '不应写进投递操作的简历正文' }
  const other = versionSnapshot(versionB, '另一个核对版')
  const initial = { ...emptyWorkspace(), jobs: [job('a')], resumes: [version, other, versionSnapshot('manual', version.name)] }
  const named = saveManualAction(initial, 'a', manual({ resumeLabel: version.name }), today)
  assert.equal(Object.hasOwn(named.manualActions[0], 'resumeVersionId'), false)
  const bound = saveManualAction(initial, 'a', manual({ resumeLabel: '无权替换绑定名称', resumeVersionId: version.id }), today)
  assert.equal(bound.manualActions[0].resumeVersionId, version.id)
  assert.equal(bound.manualActions[0].resumeLabel, version.name)
  assert.doesNotMatch(JSON.stringify(bound.manualActions), /不应写进投递|无权替换/)
  assert.equal(bound.jobs, initial.jobs)
  assert.deepEqual(parseWorkspace(JSON.stringify(bound)), bound)
  const original = bound.manualActions[0]
  const actionKey = manualActionKey(original)
  assert.equal(saveManualAction(bound, 'a', manual({ resumeLabel: '' }), today), bound)
  assert.throws(() => saveManualAction(bound, 'a', manual({ resumeVersionId: other.id }), today), /原记录.*更正/)
  assert.throws(() => saveManualAction(named, 'a', manual({ resumeVersionId: version.id }), today), /原记录.*更正/)
  assert.throws(() => saveManualAction(bound, 'a', manual({ resumeVersionId: other.id }), today, actionKey, named.manualActions[0]), /别处.*更新/)
  const withReply = saveManualReply(bound, original, today, today)
  const savedReply = withReply.manualActions[0]
  const changed = saveManualAction(withReply, 'a', manual({ resumeVersionId: other.id }), today, actionKey, savedReply)
  assert.equal(changed.manualActions[0].resumeVersionId, other.id)
  assert.equal(changed.manualActions[0].replyOn, today)
  const withoutSnapshots = { ...changed, resumes: [] }
  assert.deepEqual(parseWorkspace(JSON.stringify(withoutSnapshots)), withoutSnapshots)
  assert.equal(saveManualAction(withoutSnapshots, 'a', manual({ resumeVersionId: other.id }), today, actionKey), withoutSnapshots)
  const unbound = saveManualAction(changed, 'a', manual({ resumeLabel: other.name }), today, actionKey, changed.manualActions[0])
  assert.equal(unbound.manualActions[0].resumeLabel, other.name)
  assert.equal(Object.hasOwn(unbound.manualActions[0], 'resumeVersionId'), false)
  assert.equal(unbound.manualActions[0].replyOn, today)
  for (const change of [{ resumeVersionId: 'manual' }, { resumeVersionId: `${versionA}x` }, { resumeVersionId: null },
    { resumeVersionId: versionA, kind: 'greeting' }, { resumeVersionId: versionA, result: 'review' }]) {
    assert.throws(() => saveManualAction(initial, 'a', manual(change), today), /核对版/)
    assert.throws(() => parseWorkspace(JSON.stringify({ ...initial, manualActions: [manual(change)] })), /人工操作记录格式/)
  }
  assert.throws(() => saveManualAction({ ...initial, resumes: [] }, 'a', manual({ resumeVersionId: versionA }), today), /不在当前工作台/)
})

test('从复盘补记只更新指定投递的版本，不动历史标题、回复和面试', () => {
  const today = '2026-11-28'
  const target = manual({ day: '2026-11-27', channel: 'email', resumeLabel: '旧手填名称' })
  const other = manual({ day: target.day, channel: 'boss', resumeLabel: target.resumeLabel })
  const key = manualActionKey(target)
  const sameRowWithReply = { ...target, replyOn: today }
  const original = { ...emptyWorkspace(), jobs: [{ ...job('a', { title: '更新后的岗位名' }), stage: 'closed', interviews: [
    round('one', { applicationKey: key }),
  ] }], resumes: [versionSnapshot(versionA, '核对 A'), versionSnapshot(versionB, '核对 B')], manualActions: [other, sameRowWithReply] }
  const finished = attributeManualResumeVersion(original, target, versionB, today)
  const expected = { ...sameRowWithReply, resumeLabel: '核对 B', resumeVersionId: versionB }
  assert.deepEqual(finished, { ...original, manualActions: [other, expected] })
  assert.equal(finished.jobs, original.jobs)
  assert.equal(manualActionKey(finished.manualActions[1]), key)
  assert.deepEqual(parseWorkspace(JSON.stringify(finished)), finished)
  const recap = manualWeeklyReview(finished.manualActions, finished.jobs, today)
  assert.deepEqual(recap.resumeOutcomes.unlinked, [other])
  assert.deepEqual(recap.resumeOutcomes.versions[0].applications, [{ row: expected, replied: true, interviewed: true }])
  assert.throws(() => attributeManualResumeVersion(finished, target, versionA, today), /已变更/)
  for (const changed of [[other], [other, { ...target, result: 'review' }], [other, { ...target, kind: 'greeting' }]]) {
    assert.throws(() => attributeManualResumeVersion({ ...original, manualActions: changed }, target, versionA, today), /已变更/)
  }
  assert.throws(() => attributeManualResumeVersion({ ...original, manualActions: [{ ...target, resumeLabel: '已在别处更正' }] },
    target, versionA, today), /别处.*更新/)
  assert.throws(() => attributeManualResumeVersion({ ...original, jobs: [] }, target, versionA, today), /已被移除/)
  assert.throws(() => attributeManualResumeVersion({ ...original, resumes: [] }, target, versionA, today), /不在当前工作台/)
  assert.throws(() => attributeManualResumeVersion(original, target, '', today), /选择/)
  assert.throws(() => attributeManualResumeVersion(original, target, 'manual', today), /核对版/)
})

test('日报只统计当天本人确认的打招呼和投递，分开渠道及待核实、失败状态', () => {
  const today = '2026-11-28'
  const imported = [{ ...job('a'), stage: 'applied', sourceApplied: true, appliedOn: today }]
  assert.equal(manualDaily([], today).total.applications, 0)
  let data = { ...emptyWorkspace(), jobs: imported }
  for (const entry of [
    manual(), manual({ kind: 'greeting' }), manual({ channel: 'official', resumeLabel: '' }),
    manual({ channel: 'liepin', result: 'failed' }), manual({ channel: 'email', result: 'review' }),
    manual({ day: '2026-11-27', channel: 'email' }),
  ]) data = saveManualAction(data, 'a', entry, today)
  const report = manualDaily(data.manualActions, today)
  assert.deepEqual(report.total, { greetings: 1, applications: 2, failed: 1, review: 1 })
  assert.deepEqual(report.channels.find(row => row.channel === 'boss'), {
    channel: 'boss', greetings: 1, applications: 1, failed: 0, review: 0,
  })
  assert.equal(report.rows.length, 5)
  assert.equal(manualDaily(data.manualActions, '2026-11-27').total.applications, 1)
  const first = data.manualActions.find(row => row.day === today && row.channel === 'official')
  assert.throws(() => saveManualAction(data, 'a', manual(), today, manualActionKey(first)), /已有/)
})

test('日报摘要只含选定日期和渠道计数，与岗位资料、其他日期隔离', () => {
  const day = '2026-11-28'
  const records = [
    manual({ title: '个人岗位记录', company: '联络人 candidate@example.invalid', resumeLabel: '个人简历版本' }),
    manual({ kind: 'greeting' }), manual({ channel: 'official', result: 'review' }), manual({ channel: 'email', result: 'failed' }),
    manual({ day: '2026-11-27', channel: 'referral' }),
  ]
  assert.equal(manualDailySummary(day, manualDaily(records, day)), [
    'Get Job 人工操作日报｜2026-11-28',
    '合计：本人确认打招呼 1 · 本人确认投递 1 · 未成功 1 · 待核实 1',
    'BOSS 直聘：本人确认打招呼 1 · 本人确认投递 1 · 未成功 0 · 待核实 0',
    '企业官网：本人确认打招呼 0 · 本人确认投递 0 · 未成功 0 · 待核实 1',
    '邮件：本人确认打招呼 0 · 本人确认投递 0 · 未成功 1 · 待核实 0',
  ].join('\n'))
})

test('日报摘要明确标出无记录，不把无效日期当作可分享内容', () => {
  const day = '2026-11-28'
  const report = manualDaily([], day)
  assert.equal(manualDailySummary(day, report), [
    'Get Job 人工操作日报｜2026-11-28',
    '合计：本人确认打招呼 0 · 本人确认投递 0 · 未成功 0 · 待核实 0',
    '当天没有人工操作记录。',
  ].join('\n'))
  for (const invalid of ['', '2026-02-30', '2026-11-28\nhttps://example.invalid']) {
    assert.equal(manualDailySummary(invalid, report), '')
  }
})

test('待核实队列跨日期从早到晚，不收录已处理、归档或移除的记录', () => {
  const recent = manual({ result: 'review' })
  const older = manual({ result: 'review', day: '2026-11-25', channel: 'email' })
  const archived = manual({ result: 'review', jobId: 'archived', day: '2026-11-25' })
  const removed = manual({ result: 'review', jobId: 'removed', day: '2026-11-25' })
  const finished = manual({ result: 'failed', channel: 'official' })
  const records = [recent, archived, older, finished, removed]
  assert.deepEqual(manualReviewQueue(records, [job('a'), { ...job('archived'), stage: 'closed' }]), [older, recent])
  assert.deepEqual(manualDaily(records, older.day).rows, [archived, older, removed])
})

test('核实只更新精确的一条留痕，保留原日期、简历标签和岗位进度', () => {
  const today = '2026-11-28'
  const target = manual({ day: '2026-11-27', result: 'review', resumeLabel: '  旧版标签  ' })
  const sameJob = { ...target, channel: 'official' }
  const data = { ...emptyWorkspace(), jobs: [{ ...job('a'), stage: 'saved', note: '原进度' }], manualActions: [target, sameJob] }
  const updated = resolveManualAction(data, manualActionKey(target), 'confirmed', today)
  assert.equal(updated.jobs, data.jobs)
  assert.deepEqual(updated.manualActions, [{ ...target, result: 'confirmed' }, sameJob])
  assert.deepEqual(manualReviewQueue(updated.manualActions, updated.jobs), [sameJob])
  assert.equal(manualDaily(updated.manualActions, target.day).total.applications, 1)
  assert.equal(manualDaily(updated.manualActions, today).total.applications, 0)
  assert.deepEqual(parseWorkspace(JSON.stringify(updated)), updated)
})

test('拒绝无明确结果以及已更正、改期、归档、移除或未来日期的操作', () => {
  const today = '2026-11-28'
  const target = manual({ result: 'review' })
  const data = { ...emptyWorkspace(), jobs: [job('a')], manualActions: [target] }
  const signature = manualActionKey(target)
  for (const invalid of ['', 'review', 'platform_success']) {
    assert.throws(() => resolveManualAction(data, signature, invalid, today), /选择/)
  }
  for (const stale of [
    resolveManualAction(data, signature, 'failed', today),
    { ...data, manualActions: [manual({ result: 'review', day: '2026-11-27' })] },
    { ...data, jobs: [{ ...job('a'), stage: 'closed' }] },
    { ...data, jobs: [] },
  ]) assert.throws(() => resolveManualAction(stale, signature, 'confirmed', today), /已不在/)
  assert.throws(() => resolveManualAction(data, signature, 'failed', '2026-11-27'), /日期/)
})

test('近 7 天复盘含两端日期、可跨年和闰月，沿用日报的结果与渠道口径', () => {
  const today = '2027-01-02'
  const records = [
    manual({ day: '2026-12-26' }), manual({ day: '2026-12-27', kind: 'greeting' }),
    manual({ day: '2026-12-30', result: 'failed' }), manual({ day: today, channel: 'official' }),
    manual({ day: today, result: 'review' }), manual({ day: '2027-01-03', channel: 'email' }),
  ]
  const review = manualWeeklyReview(records, [job('a')], today)
  assert.equal(review.start, '2026-12-27')
  assert.deepEqual(review.total, { greetings: 1, applications: 1, failed: 1, review: 1 })
  assert.deepEqual(review.channels, [
    { channel: 'boss', greetings: 1, applications: 0, failed: 1, review: 1 },
    { channel: 'official', greetings: 0, applications: 1, failed: 0, review: 0 },
  ])
  const empty = manualWeeklyReview([], [], '2024-03-01')
  assert.deepEqual(empty, {
    start: '2024-02-24', total: { greetings: 0, applications: 0, failed: 0, review: 0 }, channels: [], followUps: [], replies: [],
    resumeOutcomes: { unlinked: [], versions: [] },
  })
  for (const invalid of ['', '2026-02-30']) assert.equal(manualWeeklyReview(records, [], invalid), null)
})

test('回复按首次收到日期进入复盘，和原投递的日期、渠道计数分开', () => {
  const today = '2026-11-28'
  const older = manual({ jobId: 'removed', day: '2026-11-17', replyOn: '2026-11-22', channel: 'email' })
  const todayReply = manual({ day: '2026-11-26', replyOn: today })
  const expired = manual({ day: '2026-11-16', replyOn: '2026-11-21' })
  const future = manual({ day: '2026-11-25', replyOn: '2026-11-29', channel: 'official' })
  const result = manualWeeklyReview([older, todayReply, expired, future], [job('a')], today)
  assert.equal(result.total.applications, 2)
  assert.deepEqual(result.replies, [todayReply, older])
  assert.deepEqual(result.followUps.map(row => row.job.id), ['a'])
})

test('核对版复盘只按本期本人确认投递分组；同名分开，回复和未取消面试不重复计数', () => {
  const today = '2026-11-28'
  const sent = manual({ resumeVersionId: versionA, resumeLabel: '同名版', day: '2026-11-22', replyOn: '2026-11-23' })
  const b = manual({ resumeVersionId: versionB, resumeLabel: '同名版', channel: 'email', replyOn: today })
  const noReplyYet = manual({ resumeVersionId: versionA, resumeLabel: '同名版', channel: 'official', replyOn: '2026-11-30' })
  const older = manual({ resumeVersionId: versionA, day: '2026-11-21', replyOn: '2026-11-22' })
  const unlinked = manual({ resumeLabel: '同名版', channel: 'referral' })
  const removed = manual({ jobId: 'removed', day: '2026-11-27', channel: 'email', resumeLabel: '' })
  const selected = manualWeeklyReview([removed, sent, b, noReplyYet, older, unlinked,
    manual({ day: '2026-11-21', channel: 'other' }), manual({ day: '2026-11-29', channel: 'other' }),
    manual({ channel: 'other', kind: 'greeting' }), manual({ channel: 'other', result: 'failed' })], [{ ...job('a'), interviews: [
    round('one', { date: '2026-12-02', applicationKey: manualActionKey(sent) }),
    round('two', { state: 'completed', applicationKey: manualActionKey(sent) }),
    round('cancelled', { state: 'cancelled', applicationKey: manualActionKey(b) }),
  ] }], today)
  assert.equal(selected.total.applications, 5)
  assert.equal(selected.replies.includes(older), true)
  assert.deepEqual(selected.resumeOutcomes.unlinked, [unlinked, removed])
  assert.deepEqual(selected.resumeOutcomes.versions.map(entry => [entry.versionId, entry.label, entry.applications.length, entry.replyCount, entry.interviewCount]), [
    [versionA, '同名版', 2, 1, 1], [versionB, '同名版', 1, 1, 0],
  ])
  assert.deepEqual(selected.resumeOutcomes.versions[0].applications.map(item => [item.row, item.replied, item.interviewed]), [
    [noReplyYet, false, false], [sent, true, true],
  ])
})

test('复盘只为本人确认投递的岗位推荐跟进，到期优先且每个岗位只列一次', () => {
  const today = '2026-11-28'
  const jobs = [
    job('no-plan'), { ...job('today'), followUp: today }, { ...job('overdue'), followUp: '2026-11-26' },
    { ...job('cancelled'), interviews: [round('cancelled', { state: 'cancelled' })] },
    { ...job('scheduled'), interviews: [round('scheduled')] },
    { ...job('future'), followUp: '2026-11-29' }, { ...job('interview'), stage: 'interview' },
    { ...job('offer'), stage: 'offer' }, { ...job('archived'), stage: 'closed' },
    { ...job('legacy'), sourceApplied: true, stage: 'applied', appliedOn: today },
    job('greeted'), job('pending'), job('failed'),
  ]
  const attempt = (jobId, extras = {}) => manual({ jobId, ...extras })
  const records = [
    attempt('no-plan', { day: '2026-11-27', channel: 'official' }),
    attempt('no-plan', { day: '2026-11-24' }), attempt('no-plan', { day: '2026-11-27', channel: 'email' }),
    attempt('cancelled', { day: '2026-11-22' }), attempt('today'), attempt('overdue', { day: '2026-11-24' }),
    ...['scheduled', 'future', 'interview', 'offer', 'archived', 'removed'].map(id => attempt(id)),
    attempt('greeted', { kind: 'greeting' }), attempt('pending', { result: 'review' }), attempt('failed', { result: 'failed' }),
  ]
  const review = manualWeeklyReview(records, jobs, today)
  assert.deepEqual(review.followUps.map(item => [item.job.id, item.day, item.channels]), [
    ['overdue', '2026-11-24', ['boss']], ['today', today, ['boss']],
    ['cancelled', '2026-11-22', ['boss']], ['no-plan', '2026-11-27', ['email', 'official']],
  ])
  assert.deepEqual(review.total, { greetings: 1, applications: 12, failed: 1, review: 1 })
})

test('已投未安排跟进跨越七天，聚合最近真实投递且排除已有日期或后续进度', () => {
  const today = '2026-11-28'
  const ready = job('older')
  const jobs = [ready, job('recent'), job('future-record'), job('pending'), job('greeted'),
    { ...job('source-only'), sourceApplied: true }, { ...job('dated'), followUp: '2026-11-21' },
    { ...job('future-plan'), followUp: '2026-12-01' }, { ...job('archive'), stage: 'closed' },
    { ...job('offered'), stage: 'offer' }, { ...job('interview'), stage: 'interview' },
    { ...job('round'), interviews: [round('scheduled')] }]
  const records = [
    manual({ jobId: ready.id, day: '2026-11-12', channel: 'liepin' }),
    manual({ jobId: ready.id, day: '2026-11-16', channel: 'official' }),
    manual({ jobId: ready.id, day: '2026-11-16', channel: 'email' }),
    manual({ jobId: ready.id, result: 'failed' }), manual({ jobId: 'future-record', day: '2026-11-29' }),
    manual({ jobId: 'pending', result: 'review' }), manual({ jobId: 'greeted', kind: 'greeting' }),
    ...['recent', 'dated', 'future-plan', 'archive', 'offered', 'interview', 'round', 'missing'].map(jobId => manual({ jobId })),
  ]
  const backlog = manualUnscheduledFollowUps(records, jobs, today)
  assert.deepEqual(backlog.map(({ job: candidate, day, channels }) => [candidate.id, day, channels]), [
    [ready.id, '2026-11-16', ['email', 'official']], ['recent', today, ['boss']],
  ])
  assert.deepEqual(manualWeeklyReview(records, jobs, today).followUps.map(item => item.job.id), ['dated', 'recent'])
  assert.deepEqual(manualUnscheduledFollowUps(records, [{ ...ready, followUp: today }, ...jobs.slice(1)], today)
    .map(item => item.job.id), ['recent'])
  assert.deepEqual(manualUnscheduledFollowUps(records, jobs, ''), [])
})

test('改期保留旧时间，两轮面试不覆盖岗位进度，编辑岗位也保留记录', () => {
  const original = { ...job('a'), stage: 'interview', note: '旧备注', followUp: '2026-12-01' }
  const first = saveInterview(original, round('earlier'))
  const feedback = saveInterview(first, round('second', { date: '2026-12-02', time: '' }))
  const moved = saveInterview(feedback, round('earlier', { date: '2026-11-30', time: '09:00', result: '已另约' }))
  assert.equal(moved.stage, original.stage)
  assert.equal(moved.note, original.note)
  assert.equal(moved.followUp, original.followUp)
  assert.deepEqual(moved.interviews[0].reschedules, [{ date: '2026-11-28', time: '14:30' }])
  assert.equal(moved.interviews[1].id, 'second')
  assert.deepEqual(updateJobDetails([moved], 'a', { ...moved, title: '新标题' })[0].interviews, moved.interviews)
  assert.equal(saveInterview(moved, round('earlier', {
    date: '2026-11-30', time: '09:00', state: 'awaiting', result: '已结束',
  })).interviews[0].reschedules.length, 1)
})

test('从回复新建面试只追加一轮并关联精确投递，不改进度、备注、原面试或其他岗位', () => {
  const previous = round('old', { label: '原安排', date: '2026-11-27' })
  const target = { ...job('a'), stage: 'saved', note: '原岗位备注', followUp: '2026-12-03', interviews: [previous] }
  const source = manual({ replyOn: '2026-11-28' })
  const other = job('b')
  const input = { ...emptyWorkspace(), jobs: [target, other], manualActions: [source, manual({ jobId: 'b', channel: 'email' })] }
  const newRound = round('from-reply', { label: '业务一面', date: '2026-12-02', time: '15:00' })
  const updated = addInterviewFromReply(input, source, newRound)
  const expected = { ...target, interviews: [previous, { ...newRound, applicationKey: manualActionKey(source) }] }
  assert.deepEqual(updated, { ...input, jobs: [expected, other] })
  assert.deepEqual(parseWorkspace(JSON.stringify(updated)), updated)
  assert.deepEqual(interviewAgenda(updated.jobs, '2026-11-28').upcoming.map(item => item.round.id), ['from-reply'])
  assert.throws(() => addInterviewFromReply(updated, source, newRound), /未重复保存/)
  assert.throws(() => addInterviewFromReply(updated, source, { ...newRound, id: 'duplicate', label: ' 业务一面 ' }), /已有同名同时间/)
  assert.equal(updated.jobs[0].interviews.length, 2)
})

test('从回复新建面试拒绝撤销、改期过的来源、跨岗位、归档和无日期，不留下半条面试', () => {
  const target = job('a')
  const source = manual({ replyOn: '2026-11-28' })
  const next = round('new')
  const input = { ...emptyWorkspace(), jobs: [target, job('b')], manualActions: [source] }
  for (const row of [{ ...source, replyOn: undefined }, { ...source, replyOn: '2026-11-29' },
    { ...source, result: 'review' }, { ...source, jobId: 'b' }]) {
    assert.throws(() => addInterviewFromReply({ ...input, manualActions: [row] }, source, next), /回复已在别处更新或无法找到/)
  }
  for (const jobs of [[], [{ ...target, stage: 'closed' }]]) {
    assert.throws(() => addInterviewFromReply({ ...input, jobs }, source, next), /移除或归档/)
  }
  assert.throws(() => addInterviewFromReply(input, source, { ...next, date: '' }), /有效日期/)
  assert.deepEqual(input.jobs, [target, job('b')])
  assert.deepEqual(input.manualActions, [source])
})

test('面试提醒分开近期、超期未更新和待回复，不推断取消或归档的面试', () => {
  let tracked = job('tracked')
  for (const item of [
    round('today', { time: '09:00' }), round('late-day', { time: '18:00' }),
    round('missed', { date: '2026-11-26' }), round('reply', { state: 'awaiting', followUp: '2026-11-27' }),
    round('done', { state: 'completed' }), round('cancelled', { state: 'cancelled' }),
  ]) tracked = saveInterview(tracked, item)
  const agenda = interviewAgenda([tracked, { ...tracked, id: 'archive', stage: 'closed' }], '2026-11-28')
  assert.deepEqual(agenda.upcoming.map(item => item.round.id), ['today', 'late-day'])
  assert.deepEqual(agenda.overdue.map(item => item.round.id), ['missed'])
  assert.deepEqual(agenda.awaiting.map(item => item.round.id), ['reply'])
})

test('本机导入只构造回环地址和专用只读历史入口', () => {
  assert.equal(localListUrl('http://127.0.0.1:9527', 'boss'), 'http://127.0.0.1:9527/api/workspace/history/boss?page=1&size=60')
  assert.throws(() => localListUrl('http://localhost.example.com', 'boss'), /本机/)
  assert.throws(() => localListUrl('https://example.com', 'liepin'), /本机/)
  assert.throws(() => localListUrl('http://localhost/other', 'boss'), /本机/)
})

test('四个平台历史按统一字段导入，保留长 ID 与来源线索，不复制联系人', () => {
  const samples = {
    boss: { id: '23', title: '岗位 A', company: '甲公司', description: '负责数据质量', sourceApplied: false, hrName: '不应复制' },
    liepin: { id: '9007199254740993', title: '岗位 B', company: '乙公司', salary: '20-30K', sourceApplied: true, hrName: '不应复制' },
    '51job': { id: '23', title: '岗位 C', company: '丙公司', url: 'javascript:1', sourceApplied: true },
    zhilian: { id: '23', title: '岗位 D', company: '丁公司', sourceApplied: 'true' },
  }
  for (const [source, row] of Object.entries(samples)) {
    const result = readPlatformJobs(source, { available: true, items: [row, { id: null }], total: 88 }, NOW)
    assert.equal(result.jobs.length, 1)
    assert.equal(result.skipped, 1)
    assert.equal(result.total, 88)
    assert.equal(result.jobs[0].id, `${source}:${row.id}`)
    assert.equal(result.jobs[0].stage, ['liepin','51job'].includes(source) ? 'applied' : 'inbox')
    assert.equal(result.jobs[0].appliedOn, '')
    assert.equal(result.jobs[0].url, '')
    assert.equal(JSON.stringify(result.jobs).includes('不应复制'), false)
  }
  assert.deepEqual(readPlatformJobs('boss', { available: false, items: [], total: 0 }, NOW),
    { available: false, jobs: [], skipped: 0, total: 0 })
  assert.throws(() => readPlatformJobs('boss', { available: false, items: [samples.boss] }, NOW), /格式/)
  assert.throws(() => readPlatformJobs('boss', { error: 'offline' }, NOW), /格式/)
})

test('来源岗位只提取可查看的显式技能，准备材料时区分已有与缺失线索', () => {
  const row = { title: '数据质量工程师', company: '示例公司', location: '深圳', salary: '22-30K' }
  const description = '岗位：不能覆盖标题\n薪资：99K\n技能关键词：Java、SQL、Airflow\n技能：不能替换首个标签'
  const { jobs: [explicit, prose, clipped] } = readPlatformJobs('boss', { available: true, items: [
    { ...row, id: '31', description },
    { ...row, id: '32', description: '维护使用 Java 和 SQL 编写的检查。' },
    { ...row, id: '33', description: `${'甲'.repeat(3990)}\n技能：Java、SQL` },
  ] }, NOW)
  assert.equal(explicit.description, description)
  assert.equal(explicit.title, row.title)
  assert.equal(explicit.salary, row.salary)
  assert.equal(explicit.skills, 'Java、SQL、Airflow')
  assert.deepEqual(resumeEvidence(explicit, { skills: 'Java、SQL', summary: '', evidence: '' }), [
    { skill: 'Java', found: true }, { skill: 'SQL', found: true }, { skill: 'Airflow', found: false },
  ])
  assert.equal(prose.skills, '')
  assert.equal(clipped.skills, '')
})

test('采用核对版本保留来源身份，不复制原件和联系字段', () => {
  const sourceId = 'abcdef01-0000-4000-8000-000000000001'
  const versionId = 'abcdef01-0000-4000-8000-000000000002'
  const input = {
    id: versionId, label: '合成岗位版', createdAt: Date.parse(NOW),
    fields: { fullName: '合成姓名', email: 'fixture@example.invalid', phone: '012345678', target: '后端工程师', skills: 'SQL', evidence: '验证示例接口' },
  }
  const written = adoptReviewedVersion(emptyWorkspace(), sourceId, input)
  assert.deepEqual(reviewedSource(written.resumes[0].id), { sourceId, versionId })
  assert.deepEqual(parseWorkspace(JSON.stringify(written)), written)
  assert.doesNotMatch(JSON.stringify(written), /fixture@example|012345678|合成姓名|original/)
  assert.equal(written.resumes[0].evidence, '项目：验证示例接口')
  assert.equal(adoptReviewedVersion(written, sourceId, input), written)
  assert.throws(() => adoptReviewedVersion(written, 'bad-source', input), /来源/)
  assert.throws(() => adoptReviewedVersion(written, sourceId, { ...input, id: sourceId }), /同名/)
})

test('核对快照保留三段经历各自的上限、换行与表情；手写稿仍限制为 3600', () => {
  const { sourceId, versionId } = reviewedSource(versionA)
  const fields = { evidence: '项'.repeat(3598) + '🌱', experience: '工'.repeat(3596) + '工作结尾',
    education: '校'.repeat(996) + '教育结尾', email: 'fixture@example.invalid' }
  const input = { id: versionId, label: '完整经历', fields }
  const state = adoptReviewedVersion(emptyWorkspace(), sourceId, input)
  const [row] = state.resumes
  const expected = ['项目：' + fields.evidence, '工作：' + fields.experience, '教育：' + fields.education].join('\n\n')
  assert.equal(row.evidence.length, expected.length)
  assert.equal(row.evidence, expected)
  assert.ok(resumeText(row).endsWith(expected))
  assert.deepEqual(parseWorkspace(JSON.stringify(state)), state)
  assert.doesNotMatch(JSON.stringify(state), /fixture@example/)
  for (const key of ['experience', 'education', 'evidence']) {
    assert.throws(() => adoptReviewedVersion(emptyWorkspace(), sourceId,
      { ...input, fields: { [key]: fields[key] + '多' } }), /上限|格式/)
  }
  for (const invalid of [{ ...row, id: 'manual' }, { ...row, evidence: expected + '多' }]) {
    assert.throws(() => parseWorkspace(JSON.stringify({ ...state, resumes: [invalid] })), /格式/)
  }
})

test('旧版截断快照可在满额时原位补全，失效的仅是关联岗位材料核对，不改投递历史', () => {
  const { sourceId, versionId } = reviewedSource(versionA)
  const input = { id: versionId, label: '历史版本', fields: { evidence: '甲'.repeat(2200), experience: '乙'.repeat(1810), education: '教育结尾' } }
  const whole = ['项目：' + input.fields.evidence, '工作：' + input.fields.experience, '教育：教育结尾'].join('\n\n')
  const old = { ...versionSnapshot(versionA, input.label), evidence: whole.slice(0, 3600) }
  const linked = { ...job('a'), source: '51job', stage: 'applied', resumeId: versionA, deliveryTrace: trace, followUp: '2026-12-08',
    prep: ['confirmed', 'tailored', 'reviewed'] }
  const state = { ...emptyWorkspace(), jobs: [linked, job('b')], manualActions: [manual({ resumeVersionId: versionA })],
    resumes: [old, ...Array.from({ length: 15 }, (_, i) => versionSnapshot('v' + i, '版' + i))] }
  assert.deepEqual(parseWorkspace(JSON.stringify(state)), state)
  const repaired = adoptReviewedVersion(state, sourceId, input)
  assert.equal(repaired.resumes.length, 16)
  assert.ok(repaired.resumes[0].evidence.endsWith('教育结尾'))
  assert.deepEqual(repaired.jobs, [{ ...linked, prep: ['confirmed'] }, state.jobs[1]])
  assert.deepEqual(repaired.manualActions, state.manualActions)
  assert.deepEqual(parseWorkspace(JSON.stringify(repaired)), repaired)
  assert.equal(adoptReviewedVersion(repaired, sourceId, input), repaired)
  assert.throws(() => adoptReviewedVersion(state, sourceId, { ...input, fields: { evidence: '不同正文' } }), /不一致/)
  assert.throws(() => adoptReviewedVersion(state, sourceId, { ...input, id: reviewedSource(versionB).versionId }), /上限/)
})

test('移除工作台快照只解除当前关联，保留跟进、面试和两类历史投递材料', () => {
  const snapshot = versionSnapshot(versionA, '曾使用的核对版')
  const linked = { ...job('a'), source: '51job', resumeId: versionA, stage: 'interview', followUp: '2026-12-05',
    prep: ['confirmed', 'tailored', 'reviewed'], deliveryTrace: trace, interviews: [round('one')] }
  const other = { ...job('b'), resumeId: versionB, prep: ['tailored'] }
  const state = { ...emptyWorkspace(), resumes: [snapshot, versionSnapshot(versionB, '另一份')],
    jobs: [linked, other], manualActions: [manual({ resumeVersionId: versionA, resumeLabel: snapshot.name })] }
  assert.deepEqual(parseWorkspace(JSON.stringify(state)), state)
  const next = removeWorkspaceResume(state, snapshot)
  assert.deepEqual(next.resumes, state.resumes.slice(1))
  assert.deepEqual(next.jobs, [{ ...linked, resumeId: '', prep: ['confirmed'] }, other])
  assert.deepEqual(next.manualActions, state.manualActions)
  assert.deepEqual(parseWorkspace(JSON.stringify(next)), next)
  assert.throws(() => removeWorkspaceResume(next, snapshot), /移除/)
  assert.throws(() => removeWorkspaceResume(state, { ...snapshot, evidence: '旧快照' }), /修改/)
  assert.equal(state.resumes.length, 2)
})

test('岗位简历对照链接只带本机岗位与可核对简历 ID，不接收重复、无效或多余参数', () => {
  const jobId = 'boss:123-erp'
  const resumeId = 'rv_abcdef01-0000-4000-8000-000000000001_abcdef01-0000-4000-8000-000000000002'
  assert.equal(jobAdviceHash(jobId, resumeId), `#job-advice?job=boss%3A123-erp&resume=${resumeId}`)
  assert.deepEqual(readJobAdviceHash(jobAdviceHash(jobId, resumeId)), { kind: 'job', jobId, resumeId })
  assert.deepEqual(readJobAdviceHash(jobAdviceHash(jobId, 'hand-edited')), { kind: 'job', jobId, resumeId: '' })
  assert.equal(jobAdviceHash('x&job=y'), '')
  assert.equal(readJobAdviceHash('#offer-decision'), null)
  for (const hash of ['#job-advice', '#job-advice?job=', `#job-advice?resume=${resumeId}`, '#job-advice?job=x&job=y',
    '#job-advice?job=x&redirect=https%3A%2F%2Fexample.invalid', '#job-advice?job=x&resume=hand-edited',
    `#job-advice?job=x&resume=${resumeId}&resume=${resumeId}`, `#job-advice?job=${'x'.repeat(530)}`]) {
    assert.deepEqual(readJobAdviceHash(hash), { kind: 'invalid' }, hash)
  }
  assert.equal(readWorkspaceJobHash(workspaceJobHash(jobId)), jobId)
  assert.equal(workspaceJobHash('external?job=x'), '#radar')
  for (const hash of ['#radar', '#radar?job=x&job=y', '#radar?job=x&title=y', '#radar?job=%2Fother', '#today?job=x']) {
    assert.equal(readWorkspaceJobHash(hash), '', hash)
  }
})

test('Offer 链接只接收一个确切的本机岗位，不把通用入口或任何参数当作确认', () => {
  const jobId = 'boss:offer-012'
  const fragment = offerDecisionHash(jobId)
  assert.equal(fragment, '#offer-decision?job=boss%3Aoffer-012')
  assert.deepEqual(readOfferDecisionHash(fragment), { kind: 'job', jobId })
  assert.equal(offerDecisionHash('x&job=other'), '#offer-decision')
  for (const hash of ['', '#offer-decision', '#radar?job=x', jobAdviceHash(jobId)]) {
    assert.equal(readOfferDecisionHash(hash), null, hash)
  }
  for (const hash of ['#offer-decision?', '#offer-decision?job=', '#offer-decision?job=%2Fother',
    `${fragment}&job=other`, `${fragment}&confirmed=true`, `${fragment}&title=other`,
    `#offer-decision?job=${'x'.repeat(101)}`, `#offer-decision?job=${'%41'.repeat(190)}`]) {
    assert.deepEqual(readOfferDecisionHash(hash), { kind: 'invalid' }, hash)
  }
})

test('显式关联核对新版只更新目标岗位的材料，保护原版本、跟进与人工记录', () => {
  const source = 'abcdef01-0000-4000-8000-000000000001'
  const version = { id: 'abcdef01-0000-4000-8000-000000000002', label: 'ERP 核对版', createdAt: Date.parse(NOW),
    fields: { skills: 'ERP、SQL', fullName: '合成人名', email: 'fixture@example.invalid' } }
  const original = { id: 'baseline', name: '手工底稿', target: '', summary: '', skills: 'SQL', evidence: '' }
  const target = { ...job('a', { description: '需要 ERP' }), stage: 'interview', note: '等待反馈', followUp: '2026-12-05',
    resumeId: original.id, prep: ['confirmed', 'tailored', 'reviewed'], interviews: [round('first')] }
  const state = { ...emptyWorkspace(), jobs: [target, job('b')], resumes: [original], manualActions: [manual()] }
  const next = attachReviewedVersionToJob(state, target, source, version)
  const id = next.resumes[0].id
  assert.deepEqual(reviewedSource(id), { sourceId: source, versionId: version.id })
  assert.deepEqual(next.jobs, [{ ...target, resumeId: id, prep: ['confirmed'] }, state.jobs[1]])
  assert.deepEqual(next.manualActions, state.manualActions)
  assert.deepEqual(next.resumes[1], original)
  assert.doesNotMatch(JSON.stringify(next), /合成人名|fixture@example/)
  assert.deepEqual(parseWorkspace(JSON.stringify(next)), next)
  assert.equal(attachReviewedVersionToJob(next, next.jobs[0], source, version), next)
  for (const observed of [{ ...target, title: '改了标题' }, { ...target, description: '改了岗位要求' },
    { ...target, resumeId: 'another-resume' }]) {
    assert.throws(() => attachReviewedVersionToJob({ ...state, jobs: [observed] }, target, source, version), /在别处变更/)
  }
  for (const jobs of [[], [{ ...target, stage: 'closed' }]]) {
    assert.throws(() => attachReviewedVersionToJob({ ...state, jobs }, target, source, version), /移除或归档/)
  }
})

test('跨标签页保存独立的跟进改动，拒绝覆盖同一字段，保留已登记的阶段日期', () => {
  const opened = { ...job('a'), stage: 'saved', note: '最初的备注' }
  const current = { ...opened, stage: 'applied', appliedOn: '2026-11-27', followUp: '2026-12-07', resumeId: 'new' }
  const draft = { ...opened, note: '当前标签页的新备注' }
  assert.deepEqual(mergeJobProgress(current, opened, draft, '2026-11-28'), { ...current, note: draft.note })
  assert.deepEqual(mergeJobProgress(opened, opened, { ...opened, stage: 'applied' }, '2026-11-28'),
    { ...opened, stage: 'applied', appliedOn: '2026-11-28' })
  assert.deepEqual(mergeJobProgress(current, opened, { ...draft, stage: 'applied' }, '2026-11-28'), { ...current, note: draft.note })
  assert.throws(() => mergeJobProgress({ ...current, note: '另一页改了同一字段' }, opened, draft, '2026-11-28'), /跟进备注.*未保存/)
  assert.throws(() => mergeJobProgress(current, opened, { ...draft, stage: 'closed' }, '2026-11-28'), /求职进度.*未保存/)
})

test('投递附件链接必须绑定确切的已核对版本，不从普通简历或其他页面猜测底稿', () => {
  const jobId = 'boss:attachment-test'
  const resumeId = 'rv_abcdef01-0000-4000-8000-000000000001_abcdef01-0000-4000-8000-000000000002'
  const fragment = jobAttachmentHash(jobId, resumeId)
  assert.equal(fragment, `#resume-attachment?job=boss%3Aattachment-test&resume=${resumeId}`)
  assert.deepEqual(readJobAttachmentHash(fragment), { kind: 'job', jobId, resumeId })
  assert.equal(jobAttachmentHash(jobId, 'typed-resume'), '')
  assert.equal(jobAttachmentHash('invalid?job=other', resumeId), '')
  assert.equal(readJobAdviceHash(fragment), null)
  assert.equal(readJobAttachmentHash(jobAdviceHash(jobId, resumeId)), null)
  for (const hash of ['#resume-attachment', '#resume-attachment?job=a', '#resume-attachment?job=a&resume=typed-resume',
    `${fragment}&resume=${resumeId}`, `${fragment}&job=b`, `${fragment}&email=fixture@example.invalid`]) {
    assert.deepEqual(readJobAttachmentHash(hash), { kind: 'invalid' }, hash)
  }
})

test('投递成稿保留完整核对正文，只包含明确选中的独立个人字段', () => {
  const longExperience = `第一份记录\n${'核实单据与账目。\n'.repeat(450)}最后一份记录`
  const fields = { fullName: '合成样本用户', phone: '000-0000-0000', email: 'attachment@example.invalid', target: '业务系统实施',
    experience: longExperience, skills: 'ERP、SQL', education: '  ', evidence: '实施上线\n跟进反馈', note: '岗位跟进备注不应出现' }
  const anonymous = applicationResume(fields)
  assert.equal(anonymous.heading, '个人简历')
  assert.deepEqual(anonymous.contacts, [])
  assert.deepEqual(anonymous.sections.map(row => row.field), ['target', 'skills', 'experience', 'evidence'])
  assert.equal(anonymous.sections.find(row => row.field === 'experience').value, longExperience)
  assert.doesNotMatch(applicationResumeText(anonymous), /合成样本用户|000-0000|example\.invalid|跟进备注/)
  const withEmail = applicationResume(fields, ['email', 'email'])
  assert.deepEqual(withEmail.sections, anonymous.sections)
  assert.deepEqual(withEmail.contacts, [{ field: 'email', label: '邮箱', value: fields.email }])
  assert.match(applicationResumeText(withEmail), /邮箱：attachment@example\.invalid/)
  assert.doesNotMatch(applicationResumeText(withEmail), /合成样本用户|000-0000/)
  assert.equal(applicationResume(fields, ['fullName']).heading, fields.fullName)
  assert.equal(applicationResume({ fullName: '  ' }, ['fullName']).heading, '个人简历')
  assert.deepEqual(applicationResume({ phone: fields.phone }, ['phone']).sections, [])
})

test('今日必跟进按岗位ID合并三类事项，保留多轮面试，按逾期到待安排排序且排除未来日程与未投岗位', () => {
  const today = '2026-11-30'
  const overdueCombined = {
    ...job('job-overdue', { title: '平台后端', company: '沧溟科技' }),
    stage: 'interview',
    followUp: '2026-11-29',
    interviews: [
      round('r1', { label: '技术一面', date: '2026-11-27', state: 'awaiting', followUp: '2026-11-28', nextStep: '催一面结果' }),
      round('r2', { label: '技术二面', date: '2026-11-28', state: 'scheduled', followUp: '' }),
    ],
  }
  const sameTitleOtherId = {
    ...job('job-today-reply', { title: '平台后端', company: '沧溟科技' }),
    stage: 'interview',
    followUp: '2026-12-05',
    interviews: [round('r3', { label: '一面', date: '2026-11-28', state: 'awaiting', followUp: today })],
  }
  const unscheduledOld = { ...job('job-unscheduled', { title: '服务研发', company: '远山物联' }), stage: 'applied', followUp: '' }
  const futureInterviewOnly = {
    ...job('job-future-interview', { title: '未来面试岗', company: '明日科技' }),
    stage: 'interview',
    interviews: [round('r4', { label: '复试', date: '2026-12-02', state: 'scheduled' })],
  }
  const failedUnsubmitted = { ...job('job-failed', { title: '失败投递岗', company: '澄澜云' }), stage: 'inbox' }
  const closedStale = { ...job('job-closed', { title: '已归档岗', company: '素问医疗' }), stage: 'closed', followUp: '2026-11-20' }
  const records = [
    manual({ jobId: unscheduledOld.id, day: '2026-11-18', channel: 'zhilian', kind: 'application', result: 'confirmed' }),
    manual({ jobId: failedUnsubmitted.id, day: '2026-11-28', channel: 'boss', kind: 'application', result: 'failed' }),
  ]

  const items = todayFollowUps({
    jobs: [unscheduledOld, futureInterviewOnly, failedUnsubmitted, closedStale, sameTitleOtherId, overdueCombined],
    manualActions: records,
  }, today)

  assert.deepEqual(items.map(i => i.job.id), ['job-overdue', 'job-today-reply', 'job-unscheduled'])
  assert.equal(items[0].reasons.length, 3)
  assert.deepEqual(items[0].reasons.map(r => r.kind), ['overdue_follow_up', 'overdue_interview', 'overdue_reply'])
  assert.deepEqual(items[0].reasons.map(r => r.roundId), [undefined, 'r2', 'r1'])
  assert.equal(items[1].action, 'interview')
  assert.equal(items[2].action, 'schedule')
})

test('岗位筛选排除关键词同时支持空格和顿号逗号分隔', () => {
  const jobs = [
    job('keep', { title: '数据质量工程师', location: '深圳', salary: '24-32K' }),
    job('outsource', { title: '数据质量工程师（外包）', location: '深圳', salary: '24-32K' }),
    job('intern', { title: '数据质量实习生', location: '深圳', salary: '24-32K' }),
  ]
  const base = { query: '数据质量', exclude: '外包 实习', location: '深圳', source: 'any', stage: 'any', workplace: 'any', minimumK: '22', includeUnknownSalary: false, order: 'newest' }
  const pref = { roles: '', location: '', skills: '', minimumK: '', workplace: 'any' }
  assert.deepEqual(filterJobs(jobs, base, pref).map(x => x.id), ['keep'])
})

test('同司同类被拒后不再建议重复投递，手动跳过不误伤其他方向或公司', () => {
  const today = '2026-11-30'
  assert.equal(roleFamily('高级Java开发工程师（深圳·急招）'), 'java后端')
  assert.equal(roleFamily('Java后端研发工程师 20-35K'), 'java后端')
  assert.notEqual(roleFamily('高级Java开发工程师'), roleFamily('高级产品经理'))

  const rejectedHrA = { ...job('hr-a', { title: '高级Java开发工程师（深圳）', company: '星辰科技' }), stage: 'rejected', followUp: '2026-11-29' }
  const siblingHrB = { ...job('hr-b', { title: 'Java后端研发工程师 20-30K', company: '星辰科技', url: 'https://example.invalid/hr-b' }), stage: 'saved', resumeId: 'r1', prep: ['confirmed', 'tailored', 'reviewed'] }
  const diffRoleSameComp = { ...job('pm-same', { title: '高级产品经理', company: '星辰科技', url: 'https://example.invalid/pm' }), stage: 'saved', followUp: '2026-11-30', resumeId: 'r1', prep: ['confirmed', 'tailored', 'reviewed'] }
  const sameRoleDiffComp = { ...job('java-other', { title: 'Java后端开发', company: '银河科技', url: 'https://example.invalid/other' }), stage: 'saved', followUp: '2026-11-30', resumeId: 'r1', prep: ['confirmed', 'tailored', 'reviewed'] }
  const resume = { id: 'r1', name: '后端主简历', target: 'Java', summary: 's', skills: 'Java', evidence: 'e' }

  const jobs = [rejectedHrA, siblingHrB, diffRoleSameComp, sameRoleDiffComp]
  const findRejected = indexRejectedCompanyRoles(jobs)
  assert.equal(findRejected(siblingHrB).length, 1)
  assert.equal(findRejected(diffRoleSameComp).length, 0)
  assert.equal(findRejected(sameRoleDiffComp).length, 0)

  const board = applicationWorklist({ jobs, resumes: [resume], manualActions: [] }, today)
  assert.deepEqual(board.ready.map(x => x.job.id).sort(), ['java-other', 'pm-same'])

  const followUps = todayFollowUps({ jobs, manualActions: [] }, today)
  assert.deepEqual(followUps.map(x => x.job.id).sort(), ['java-other', 'pm-same'])

  const archived = archiveSameCompanyRoleSiblings({ jobs }, 'hr-a')
  assert.equal(archived.archivedCount, 1)
  assert.equal(archived.jobs.find(x => x.id === 'hr-b')?.stage, 'closed')
  assert.equal(archived.jobs.find(x => x.id === 'hr-b')?.followUp, '')
  assert.equal(archived.jobs.find(x => x.id === 'pm-same')?.stage, 'saved')
})

test('同司另一岗位被拒不隐藏明确跟进或活跃面试，也不能将它们归档', () => {
  const today = '2026-11-30'
  const make = (id, details) => ({ ...job(id, { title: 'Java后端开发', company: '合成科技' }), ...details })
  const declined = make('declined', { stage: 'rejected' })
  const due = make('due', { stage: 'saved', followUp: today, note: '已约定回访' })
  const scheduled = make('meeting', { stage: 'applied', interviews: [round('s', { date: '2026-12-02' })] })
  const awaiting = make('reply', { stage: 'applied', interviews: [round('r', { state: 'awaiting', followUp: today })] })
  const cold = make('cold', { stage: 'saved' })
  const jobs = [declined, due, scheduled, awaiting, cold]

  assert.deepEqual(todayFollowUps({ jobs, manualActions: [] }, today).map(item => item.job.id), ['due', 'reply'])
  assert.deepEqual(interviewAgenda(jobs, today).upcoming.map(item => item.job.id), ['meeting'])

  const archived = archiveSameCompanyRoleSiblings({ jobs }, declined.id)
  assert.equal(archived.archivedCount, 1)
  assert.deepEqual(archived.jobs.slice(0, -1), jobs.slice(0, -1))
  assert.equal(archived.jobs.at(-1).stage, 'closed')
  assert.deepEqual(archiveSameCompanyRoleSiblings({ jobs }, declined.id, awaiting.id), { jobs, archivedCount: 0 })
  assert.equal(archiveSameCompanyRoleSiblings({ jobs }, declined.id, cold.id).archivedCount, 1)
})

test('另一位 HR 拒绝不吞掉本人投递的跟进、待核实的点击或人工沟通', () => {
  const today = '2026-11-28'
  const make = (id, fields = {}) => ({ ...job(id), source: 'boss', stage: 'saved', ...fields })
  const jobs = [
    make('rejected', { stage: 'rejected' }), make('confirmed', { stage: 'inbox' }),
    make('review'), make('greeting'), make('review-greeting'), make('click', { deliveryTrace: trace }),
    make('contact', { deliveryTrace: { ...trace, kind: 'CONTACT_CLICK' } }),
    make('import', { sourceApplied: true }), make('applied', { stage: 'applied' }),
    make('date', { appliedOn: today }), make('completed', { interviews: [round('first', { state: 'completed' })] }),
    make('failed'), make('untouched'),
  ]
  const manualActions = [
    manual({ jobId: 'confirmed', day: '2026-11-01' }), manual({ jobId: 'review', result: 'review' }),
    manual({ jobId: 'greeting', kind: 'greeting' }),
    manual({ jobId: 'review-greeting', kind: 'greeting', result: 'review' }),
    manual({ jobId: 'failed', result: 'failed' }),
  ]
  const data = parseWorkspace(JSON.stringify({ ...emptyWorkspace(), jobs, manualActions }))
  const follow = current => todayFollowUps(current, today).map(item => [item.job.id, item.action])
  assert.deepEqual(follow(data), [['confirmed', 'schedule']])
  const board = applicationWorklist(data, today)
  assert.deepEqual(board.verify.map(item => item.job.id).sort(), ['click', 'contact', 'date', 'import', 'review'])
  assert.deepEqual(board.confirmed.map(item => item.job.id), ['confirmed'])
  assert.deepEqual([board.prepare, board.ready], [[], []])
  const archived = archiveSameCompanyRoleSiblings(data, 'rejected')
  assert.equal(archived.archivedCount, 2)
  assert.deepEqual(archived.jobs.filter(row => row.stage === 'closed').map(row => row.id), ['failed', 'untouched'])
  assert.deepEqual(archived.jobs.slice(0, -2), jobs.slice(0, -2))
  const after = parseWorkspace(JSON.stringify({ ...data, jobs: archived.jobs }))
  assert.deepEqual(follow(after), follow(data))
  assert.deepEqual(manualReviewQueue(after.manualActions, after.jobs).map(row => row.jobId), ['review', 'review-greeting'])
  assert.deepEqual(after.manualActions, manualActions)
  assert.deepEqual(manualDaily(after.manualActions, today), manualDaily(manualActions, today))
  assert.equal(archiveSameCompanyRoleSiblings(after, 'rejected').archivedCount, 0)
})

test('同类归档须按提交时的最新操作重算，不得覆盖刚核实或已有操作的岗位', () => {
  const jobs = [{ ...job('a'), stage: 'rejected' }, { ...job('b'), stage: 'saved', sourceApplied: true }, job('c')]
  assert.equal(archiveSameCompanyRoleSiblings({ jobs }, 'a', 'b').archivedCount, 0)
  const current = { jobs, manualActions: [manual({ jobId: 'c', kind: 'greeting' })] }
  assert.deepEqual(archiveSameCompanyRoleSiblings(current, 'a', 'c'), { jobs, archivedCount: 0 })
})

test('归档同类岗位保留原备注，空间不足时不截断原文或追加半条原因', () => {
  const jobs = [{ ...job('a'), stage: 'rejected' }, { ...job('b'), note: '  原笔记  ' }, { ...job('c'), note: '长'.repeat(1599) }]
  const result = archiveSameCompanyRoleSiblings({ jobs }, 'a')
  assert.equal(result.archivedCount, 2)
  assert.ok(result.jobs[1].note.startsWith(jobs[1].note + '\n同公司同类岗位已被拒'))
  assert.equal(result.jobs[2].note, jobs[2].note)
})

test('0-Token HR 约面消息解析正确识别相对/绝对日期、中英文时间、轮次和会议信息', () => {
  // 2026-12-16 是周三
  const r1 = parseInterviewInvite('您好，约明天下午 2 点半技术一面，腾讯会议号 123-456-789', '2026-12-16')
  assert.equal(r1.date, '2026-12-17')
  assert.equal(r1.time, '14:30')
  assert.equal(r1.label, '技术一面')
  assert.ok(r1.nextStep.includes('腾讯会议'))
  assert.ok(r1.nextStep.includes('123-456-789'))
  assert.equal(r1.matchedFields, 4)

  const r2 = parseInterviewInvite('邀请您参加下周一上午10:15的HR面（飞书视频）', '2026-12-16')
  assert.equal(r2.date, '2026-12-21')
  assert.equal(r2.time, '10:15')
  assert.equal(r2.label, 'HR 面')
  assert.ok(r2.nextStep.includes('飞书会议'))

  const r3 = parseInterviewInvite('12月28日 晚上7点 终面，现场面试地址：科兴科学园B4栋', '2026-12-16')
  assert.equal(r3.date, '2026-12-28')
  assert.equal(r3.time, '19:00')
  assert.equal(r3.label, '终面')
  assert.ok(r3.nextStep.includes('现场面试'))
  assert.ok(r3.nextStep.includes('科兴科学园'))

  const r4 = parseInterviewInvite('你好，收到您的简历了，稍后同步', '2026-12-16')
  assert.equal(r4.matchedFields, 0)
})

test('Offer 对比器准确计算税前年包、双边公积金与含通勤折算的等效时薪', () => {
  const m = evaluateOffer({
    id: 'o1', company: '甲公司', role: '后端', monthlyK: 25, months: 14,
    annualBonusW: 3, equityAnnualW: 2, housingFundPct: 12,
    commuteMinutesOneWay: 30, workHoursPerDay: 9, workDaysPerYear: 250,
    riskLevel: 'LOW', note: '',
  })
  assert.equal(m.annualBaseW, 35)
  assert.equal(m.annualCashW, 38)
  assert.equal(m.annualPreFundW, 40)
  // 25K * 12 * 12% * 2 / 10 = 7.2 万
  assert.equal(m.annualHousingFundW, 7.2)
  assert.equal(m.annualComprehensiveW, 47.2)
  assert.equal(m.dailyTotalHours, 10)
  // 472000 / (250 * 10) = 188.8 -> 189
  assert.equal(m.effectiveHourlyYuan, 189)

  assert.deepEqual(parseOfferSalaryHint('20-30K·14薪'), { monthlyK: 25, months: 14 })
  assert.deepEqual(parseOfferSalaryHint('18-24k'), { monthlyK: 21, months: 12 })
  assert.deepEqual(parseOfferSalaryHint('25000-35000元'), { monthlyK: 30, months: 12 })
})
