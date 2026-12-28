import { Clock3, ExternalLink, ShieldAlert } from 'lucide-react'
import { beforeDeliveryAttempt, type DeliveryStatus } from '@/lib/delivery-status'
import { isClosedCandidate, type CandidateItem } from '@/lib/candidate-pool'

export type BossQuota = {
  remainingCardClicks?: number; remainingDeliveries?: number
  cardRetryAt?: number; deliveryRetryAt?: number; activeAlert?: boolean
  healthLevel?: string; healthSummary?: string
  cardQuotaError?: string
  maxCardsPerKeyword?: number; maxCardClicksPerRun?: number; maxDeliveriesPerRun?: number
}

export type BossReport = {
  mode: 'scan' | 'selected' | 'auto'; finishedAt: number
  inspected: number; details: number; filtered: number; eligible: number; initiated: number
  imageConfirmed: number; reasons: Record<string, number>; stopReason?: string; unscoredPreview?: string | null
}

function timestamp(time: number) {
  return new Date(time).toLocaleString('zh-CN', {
    year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', second: '2-digit', hour12: false,
  })
}

export function bossBlock(quota: BossQuota | null | undefined, preview = false, reserve = 0) {
  if (quota?.activeAlert) return '请先处理人工接管提醒'
  if (typeof quota?.cardQuotaError === 'string' && quota.cardQuotaError) return quota.cardQuotaError
  if (preview && reserve > 0 && quota?.remainingCardClicks && quota.remainingCardClicks <= reserve) {
    return '已到投递复核预留次数，暂停预览'
  }
  const cards = quota?.remainingCardClicks === 0
  const messages = !preview && quota?.remainingDeliveries === 0
  if (!cards && !messages) return ''
  // 结果待核实或本机记录异常也会使可操作数归零。只有实际触及日/小时限额才有恢复时间。
  const deliveryLimit = messages && !!quota.deliveryRetryAt && quota.deliveryRetryAt > 0
  if (!cards && !deliveryLimit) {
    return quota?.healthLevel === 'caution' && quota.healthSummary
      ? quota.healthSummary : '沟通暂不可用，请核对任务状态和额度明细'
  }
  const time = Math.max(cards ? quota?.cardRetryAt || 0 : 0, deliveryLimit ? quota.deliveryRetryAt || 0 : 0)
  const reason = cards && deliveryLimit ? '详情和对外操作额度已用完' : cards ? '详情额度已用完' : '对外操作额度已用完'
  return time ? `${reason}，预计 ${timestamp(time)} 可重试` : reason
}

export function OperationUsage({ status }: { status?: DeliveryStatus | null }) {
  const usage = status?.actionUsage
  if (!status) return null
  const held = (status.busy || status.running ? 0 : status.pendingDelivery?.candidateIds.length ?? 0) +
    (status.selectedBatch?.items.filter(item => item.state === 'DEFERRED' && !beforeDeliveryAttempt(item)).length ?? 0)
  return <details className="min-w-0 text-xs leading-5">
    <summary className="cursor-pointer font-medium">今日对外操作已用 {status.todayDeliveredCount ?? '—'}/{status.dailyLimit}
      {held > 0 && ` · 待核实保留 ${held} 次`}
      {' · '}本轮可操作 {status.deliverySlots} 个岗位 · 额度明细</summary>
    <div className="mt-1.5 space-y-1 rounded-lg border bg-card/85 p-3 text-foreground">
      <p>四平台共用本机操作上限。每岗一次，BOSS 文字和同次附图不重复扣；预览不占操作额度。</p>
      {usage ? <p className="font-medium">BOSS 首聊 {usage.bossFirst} · 再次沟通 {usage.bossRepeat} · 猎聘沟通 {usage.liepinChat} · 申请职位 {usage.application}
        {usage.unclassified > 0 && ` · 未分类 ${usage.unclassified}`}</p>
        : <p>这份记录暂无操作分项。</p>}
      {status.hourlyRemaining != null && status.perRunLimit != null &&
        <p>近一小时剩余 {status.hourlyRemaining} 次 · 每轮上限 {status.perRunLimit} 次 · 同时受每日余额限制。</p>}
      <p>已发起但结果待核实的操作保留额度，不重复加计。沟通不等于申请，点击不代表简历送达。平台自身限制以原站为准。</p>
    </div>
  </details>
}

export function BossCapacity({ quota, reserve = 0 }: { quota?: BossQuota | null; reserve?: number }) {
  if (quota?.remainingCardClicks == null || quota.remainingDeliveries == null) {
    return <span className="text-xs text-muted-foreground">暂时无法显示 BOSS 余量，启动前由本机服务核实。</span>
  }
  const reason = bossBlock(quota)
  return <section className="flex min-w-0 flex-wrap items-center gap-x-4 gap-y-1 text-xs leading-5" aria-label="BOSS 可用额度">
    <span>近 1 小时详情剩余 <strong className="text-sm tabular-nums">{quota.remainingCardClicks}</strong> 次</span>
    <span>BOSS 预览和投递复核共用详情额度 · 已预留 {reserve} 次复核，预览最多再用 {Math.max(0, Math.min(quota.maxCardClicksPerRun ?? Infinity, quota.remainingCardClicks - reserve))} 次</span>
    {reason && <span className="inline-flex items-center gap-1 font-medium text-amber-800 dark:text-amber-300">
      <Clock3 className="size-3.5 shrink-0" aria-hidden />{reason}
    </span>}
  </section>
}

export function BossLastRun({ report }: { report?: BossReport | null }) {
  if (!report) return null
  const labels = { scan: '仅预览 · 未发送', selected: '勾选沟通', auto: '按规则沟通' }
  const reasons = Object.entries(report.reasons ?? {})
  return <div className="space-y-1 border-t pt-3 text-xs leading-5 [overflow-wrap:anywhere]">
    <div className="flex flex-wrap items-center gap-x-3 gap-y-1">
      <strong>上次 BOSS 任务 · {labels[report.mode]}</strong>
      <span className="text-muted-foreground">{timestamp(report.finishedAt)}</span>
      <span>检查 {report.inspected} · 详情 {report.details} · 过滤 {report.filtered} · {report.mode === 'scan'
        ? report.unscoredPreview || `AI 达标 ${report.eligible}` : `可处理 ${report.eligible}`}</span>
      {report.mode !== 'scan' && <strong>发起沟通 {report.initiated} · 图片确认 {report.imageConfirmed}</strong>}
    </div>
    {report.stopReason && <p className="font-medium text-amber-800 dark:text-amber-300">{report.stopReason}</p>}
    {reasons.length > 0 && <p className="text-muted-foreground">{reasons.map(([label, n]) => `${label} ${n}`).join(' · ')}</p>}
    {report.initiated > 0 && <p>发起沟通不等于简历送达，请在 BOSS 对话中核实。</p>}
  </div>
}

export function BossSignals({ item }: { item: CandidateItem }) {
  if (item.platform !== 'boss') {
    return <p className="text-xs text-muted-foreground">HR 活跃未知
      {(item.decision === 'SKIP_BLACKLIST' || item.bossFacts?.blacklistReason) && ' · 已命中本机黑名单'}
      {(item.decision === 'SKIP_OUTSOURCING' || item.bossFacts?.outsourcingReason) && ' · 疑似外包，需核实'}
      {item.companyName?.trim() && <a className="ml-2 text-primary hover:underline" target="_blank" rel="noopener noreferrer"
        referrerPolicy="no-referrer" href={`https://www.qcc.com/web/search?key=${encodeURIComponent(item.companyName.trim())}`}>去企查查核实</a>}
    </p>
  }
  const facts = item.bossFacts
  const observed = facts?.observedAt ? Date.parse(facts.observedAt) : NaN
  const company = item.companyName?.trim()
  const alerts = [facts?.blacklistReason && `本机规则：${facts.blacklistReason}`,
    facts?.outsourcingReason && `公司、岗位或 JD 线索：${facts.outsourcingReason}`].filter(Boolean)
  return <div className="space-y-1 text-xs leading-5 [overflow-wrap:anywhere]">
    <div className="flex flex-wrap items-baseline gap-x-3 gap-y-0.5">
      <span className="font-medium text-foreground">HR {facts?.activity ? `采集时：${facts.activity}` : '活跃度未知'}</span>
      <span className="text-muted-foreground">{Number.isFinite(observed) ? `记录于 ${timestamp(observed)}` : '采集时间未知'}</span>
      {facts && !facts.blacklistReason && <span className="text-muted-foreground">本机黑名单未命中</span>}
      {company && <a className="inline-flex items-center gap-1 font-medium text-primary hover:underline"
        href={`https://www.qcc.com/web/search?key=${encodeURIComponent(company)}`}
        target="_blank" rel="noopener noreferrer" referrerPolicy="no-referrer"
        title="仅在点击时将公司名交给企查查搜索；未自动查询工商资料">
        去企查查核实<ExternalLink aria-hidden className="size-3" />
      </a>}
    </div>
    {isClosedCandidate(item) && <p className="font-medium text-amber-800 dark:text-amber-300">平台已关闭 · 不再投递或普通跟进，保留面试和历史。</p>}
    {alerts.length > 0 && <p className="flex items-start gap-1.5 font-medium text-rose-700 dark:text-rose-300">
      <ShieldAlert className="mt-0.5 size-3.5 shrink-0" aria-hidden />{alerts.join(' · ')}
    </p>}
  </div>
}
