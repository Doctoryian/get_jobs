'use client'

import type { ReactNode } from 'react'
import {
  ArrowUpRight, CalendarClock, CheckCircle2, ChevronDown, CircleHelp, Gift,
  MapPin, MessageCircle, Route, ShieldCheck, type LucideIcon,
} from 'lucide-react'
import { BossSignals } from '@/app/components/BossStatus'
import { companyStanceLabel } from '@/app/components/CompanyDossierDrawer'
import {
  actionLabel, cardDecision, conditionNames, confirmedConditions, isClosedCandidate, jdLabel, scoreLabel,
  type CandidateItem,
} from '@/lib/candidate-pool'
import { ObservationDetail } from './ObservationRadar'

function MatchScore({ item }: { item: CandidateItem }) {
  const label = scoreLabel(item)
  const scored = label.endsWith(' 分')
  const historical = isClosedCandidate(item)
  return <div role="img" className="relative grid size-[4.25rem] shrink-0 place-items-center rounded-full bg-background/65" aria-label={`简历匹配：${label}`}>
    <svg viewBox="0 0 72 72" aria-hidden className="absolute inset-0 size-full -rotate-90 fill-none stroke-[4]">
      <circle cx="36" cy="36" r="33" className="stroke-primary/10" />
      {scored && <circle cx="36" cy="36" r="33" pathLength="100" strokeLinecap="round"
        strokeDasharray={`${item.score} 100`} className={historical ? 'stroke-muted-foreground/60' : 'stroke-primary'} />}
    </svg>
    <span className="grid justify-items-center gap-0.5 leading-none">
      <strong className={scored && !historical ? 'text-lg font-bold tabular-nums text-primary' : 'text-[11px] text-muted-foreground'}>
        {label}
      </strong>
      <span className="text-[10px] text-muted-foreground">简历匹配</span>
    </span>
  </div>
}

function Signal({ icon: Icon, label, value, tone, onClick, name }: {
  icon: LucideIcon; label: string; value?: string | null; tone?: 'warn' | 'good'; onClick?: () => void; name?: string
}) {
  const text = !value ? 'text-muted-foreground' : tone === 'warn' ? 'text-amber-800 dark:text-amber-300'
    : tone === 'good' ? 'text-teal-800 dark:text-teal-300' : 'text-foreground'
  const content = <>
    <span className="flex flex-wrap items-center gap-1 text-[11px] leading-4 text-muted-foreground">
      <Icon aria-hidden className="size-3.5 shrink-0 text-primary/80" />{label}
      {onClick && <ArrowUpRight aria-hidden className="size-3 text-primary/70" />}
    </span>
    <span className={`mt-1 block text-[13px] font-semibold leading-5 ${text}`}>{value || '待核实'}</span>
  </>
  const layout = 'col-span-2 min-w-0 rounded-xl px-2.5 py-2 text-left nth-[n+4]:col-span-3 @2xl:col-span-1 @2xl:nth-[n+4]:col-span-1'
  return onClick ? <button type="button" aria-label={name} onClick={onClick}
    className={`${layout} transition-colors hover:bg-primary/[.08] focus-visible:outline-2 focus-visible:outline-primary`}>{content}</button>
    : <div className={layout}>{content}</div>
}

type Props = {
  item: CandidateItem; minimum: number | null; selectable: boolean; platform: { label: string; cls: string }
  sourceLabel: string; commuteMax: number | null; checkbox: ReactNode; children: ReactNode
  editCare: () => void; openCompany: () => void
}

export default function CandidateDecision({ item, minimum, selectable, platform, sourceLabel, commuteMax,
  checkbox, children, editCare, openCompany }: Props) {
  const { care, companyBrief: company, radar, bossFacts: facts } = item
  const decision = cardDecision(item, minimum)
  const benefits = care ? confirmedConditions(care).map(key => conditionNames[key]) : []
  const minutes = care?.commuteMinutes
  const over = minutes != null && commuteMax != null && minutes > commuteMax
  const preference = care?.requested ? `符合 ${care.matched}/${care.requested}` : null
  const risk = company?.riskLevel === 'HIGH' ? '高风险' : company?.riskLevel === 'MEDIUM' ? '需核实'
    : company?.riskLevel === 'LOW' ? '低风险' : null
  const stance = companyStanceLabel(company?.stance)
  const observed = radar?.observedAt
  const observedDate = observed && Number.isFinite(Date.parse(observed)) ? observed.slice(0, 10) : null
  const status = isClosedCandidate(item) ? '已关闭' : care?.stale ? '超 30 天未见'
    : radar?.kind === 'UNKNOWN' || radar?.kind === 'ACTION_ONLY' ? null : observedDate
  const label = care?.archived && !care.excluded ? '查看与恢复' : '核实岗位条件'
  const brief = [company?.industry, company?.scale, company?.financingStage, company?.insuredCount && `参保 ${company.insuredCount}`].filter(Boolean)

  return <div className="@container min-w-0 [overflow-wrap:anywhere]">
    <div className="flex items-start gap-3 @xl:gap-4">
      <MatchScore item={item} />
      <div className="min-w-0 flex-1">
        <div className="flex flex-wrap items-baseline gap-x-3 gap-y-0.5">
          <h2 className="text-base font-semibold leading-6 tracking-tight text-foreground @xl:text-lg">{item.jobName}</h2>
          {item.salary && <span className="text-base font-semibold tabular-nums text-primary">{item.salary}</span>}
        </div>
        <div className="mt-1.5 flex flex-wrap items-center gap-x-2.5 gap-y-1 text-[13px] leading-5">
          <span className={`rounded-md px-1.5 py-0.5 text-[11px] font-medium leading-4 ${platform.cls}`}>{platform.label}</span>
          <span className="font-medium">{item.companyName}</span>
          {item.location && <span className="inline-flex min-w-0 items-start gap-1 text-muted-foreground">
            <MapPin aria-hidden className="mt-0.5 size-3.5 shrink-0" />{item.location}
          </span>}
        </div>
      </div>
      {checkbox}
    </div>
    <div className="my-3 flex flex-wrap items-center gap-x-2.5 gap-y-1 text-[13px] leading-5">
      <span className={`inline-flex items-center gap-1.5 rounded-full px-2.5 py-1 text-xs font-semibold ${selectable ? 'bg-primary/10 text-primary' : 'bg-muted text-foreground'}`}>
        {selectable ? <CheckCircle2 className="size-3.5" aria-hidden /> : <CircleHelp className="size-3.5" aria-hidden />}
        {decision.label}
      </span>
      <span className="min-w-0 basis-full text-muted-foreground @xl:flex-1">
        <span className="line-clamp-2 @xl:line-clamp-1" title={decision.hint}>{decision.hint}</span>
      </span>
    </div>
    <fieldset aria-label="岗位信号" className="grid grid-cols-6 gap-0.5 rounded-2xl border border-primary/[.08] bg-primary/[.035] p-1 @2xl:grid-cols-5">
      <Signal icon={Gift} label={preference ? '我的偏好' : '薪酬福利'} onClick={care && editCare}
        name={[label, preference, ...benefits].filter(Boolean).join(' · ')}
        value={preference || (benefits.length > 1 ? `${benefits[0]} 等${benefits.length}项` : benefits[0])}
        tone={care?.requested && care.matched < care.requested ? 'warn' : 'good'} />
      <Signal icon={Route} label="单程通勤" onClick={care && editCare} value={minutes == null ? null : `${minutes} 分钟${over ? ' · 超时' : ''}`}
        tone={over ? 'warn' : undefined} />
      <Signal icon={ShieldCheck} label="企业风险" name="企业档案与风险" onClick={item.companyName?.trim() ? openCompany : undefined}
        value={facts?.blacklistReason || company?.stance === 'BLOCKED' ? '已拉黑' : facts?.outsourcingReason ? '疑似外包' : risk}
        tone={facts?.blacklistReason || facts?.outsourcingReason || company?.stance === 'BLOCKED' || (risk && risk !== '低风险') ? 'warn' : undefined} />
      <Signal icon={MessageCircle} label="HR 采集时" value={item.platform === 'boss' ? facts?.activity : null} />
      <Signal icon={CalendarClock} label="最近观察" value={status} tone={isClosedCandidate(item) || care?.stale ? 'warn' : undefined} />
    </fieldset>
    <details className="group mt-2 text-xs leading-5">
      <summary className="flex min-h-8 cursor-pointer list-none flex-wrap items-center gap-x-2 rounded-lg text-primary focus-visible:outline-2">
        <ChevronDown aria-hidden className="size-4 transition-transform group-open:rotate-180" />
        <span className="font-medium group-open:hidden">展开依据</span><span className="hidden font-medium group-open:inline">收起依据</span>
        <span className="text-muted-foreground">{jdLabel(item)}{item.jdSource !== 'DETAIL' && ' · 建议核实原文'}</span>
        {item.resumeLabel && !item.delivered && <span className="text-muted-foreground">命中简历：{item.resumeLabel}</span>}
      </summary>
      <div className="my-2 space-y-3 rounded-xl border bg-background/60 p-3.5 text-muted-foreground">
        <div className="space-y-1.5">
          <p><strong className="text-foreground">{item.decision === 'NO_AI' ? '本人核对' : '匹配依据'}</strong> · {sourceLabel}
            {item.decision !== 'NO_AI' && ` · 当前门槛 ${minimum == null ? '待核实' : `${minimum} 分`}`}
            {item.keyword && ` · 搜索词：${item.keyword}`}</p>
          {item.matchedEvidence && <p><strong>匹配亮点：</strong>{item.matchedEvidence}</p>}
          {item.riskReason && item.riskReason !== '无' && <p><strong>{item.decision === 'NO_AI' ? '核对说明：' : '风险/拦截原因：'}</strong>{item.riskReason}</p>}
          {item.missingSkills && item.missingSkills !== '无' && <p><strong>简历待核对：</strong>{item.missingSkills}</p>}
          {item.redFlagTags && <p>风险信号：{item.redFlagTags}</p>}
          {item.deliveryReview?.blockedReason && <p className="text-amber-800 dark:text-amber-300">暂停定向操作：{item.deliveryReview.blockedReason}</p>}
          {item.deliveryTrace && <p>{actionLabel(item)} · 匹配简历：{item.deliveryTrace.resumeLabel || '未记录'}</p>}
        </div>
        <div className="space-y-1.5 border-t pt-2.5">
          <p><strong className="text-foreground">福利与通勤</strong> · {benefits.join('、') || (care ? '暂无明确福利' : item.benefitTags || '待核实')}
            {minutes != null ? ` · 本人填写单程 ${minutes} 分钟` : ' · 未填写通勤'}</p>
          {care && <button type="button" className="font-medium text-primary hover:underline" onClick={editCare}>逐项核实福利和通勤 →</button>}
        </div>
        <div className="space-y-1.5 border-t pt-2.5">
           <p><strong className="text-foreground">企业与招聘状态</strong>{stance && ` · ${stance}`}{brief.length > 0 && ` · ${brief.join(' / ')}`}</p>
           <p>{risk && company ? `本机风险分 ${company.riskScore} · ${risk}` : '本机风险待核实'}，不代表已完成工商核验。{company?.topAlert}</p>
          <BossSignals item={item} />
          <ObservationDetail item={item} />
        </div>
        <div className="border-t pt-2.5"><strong className="text-foreground">{jdLabel(item)}</strong>
          <p className="mt-1 max-h-48 overflow-y-auto whitespace-pre-wrap">{item.jdSummary || '可在求职进度中补充职位描述。'}</p>
        </div>
        {children}
      </div>
    </details>
  </div>
}
