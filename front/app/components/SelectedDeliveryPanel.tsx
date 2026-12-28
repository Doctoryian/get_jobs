'use client'

import { useEffect, useRef, useState } from 'react'
import Link from 'next/link'
import { ArrowRight, ClipboardList, ShieldAlert } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { API_BASE } from '@/lib/api'
import { recoveryReview, type CandidateItem, type RecoveryReview } from '@/lib/candidate-pool'
import { beforeDeliveryAttempt, isDeliveryStatus, type BatchItem, type DeliveryStatus, type SelectedBatch } from '@/lib/delivery-status'
import { SOURCES, type Platform } from '@/lib/workspace'
import DeliveryReviewDialog from './DeliveryReviewDialog'

const refusals = {
  EXPERIENCE: '工作经历不符 · 核对任职时间、职责和年限',
  EDUCATION: '学历不符 · 核对学历和专业要求',
  QUALIFICATION: '资质不符 · 核对必要证书和任职资格',
} as const

const reviewReasons = {
  ENTRY_UNVERIFIED: ['已尝试沟通，未再发文字', '查本人消息'],
  TEXT_UNVERIFIED: ['已点击发送，文字未确认', '查聊天记录'],
  IMAGE_UNVERIFIED: ['已见文字，图片未确认', '查简历图片'],
  PLATFORM_NO_IMAGE: ['平台已代发，未补发图片', '查会话和附件'],
  PLATFORM_IMAGE_UNVERIFIED: ['平台已代发，图片上传未确认', '查简历图片'],
} as const

function reviewStage(item: BatchItem) {
  if (beforeDeliveryAttempt(item)) return '发送前未满足条件 · 未发送、不占投递额度'
  if (item.reason === 'ENTRY_UNVERIFIED' && item.attemptedAt == null) return '历史记录不足，无法确认是否已发送'
  const reason = reviewReasons[item.reason as keyof typeof reviewReasons]
  if (reason) return item.state === 'REVIEWED' ? reason[0] : reason.join(' · ')
  if (item.reason === 'PLATFORM_TEXT') return '平台已代发招呼'
  if (item.reason === 'PLATFORM_IMAGE') return '平台已代发 · 已在本次会话确认图片'
  if (item.reason === 'APPLICATION') return '平台提示申请成功'
  if (item.reason === 'TEXT') return '已点击文字发送'
  if (item.reason === 'IMAGE') return '已在本次会话确认图片'
  if (item.reason === 'ATTACHMENT_DECLINED') return '对方不接收图片简历'
  return '已进入操作流程，未确认送达'
}

function stage(item: BatchItem, busy: boolean) {
  switch (item.state) {
    case 'WAITING': return '未开始'
    case 'CHECKING': return busy ? '正在核对' : '核对中断 · 未发起，不自动重试'
    case 'UNCERTAIN': return busy ? '正在操作' : '结果待核实 · 勿重复提交'
    case 'TEXT_UNCERTAIN': return item.reason.startsWith('PLATFORM_') ? '平台已代发 · 核对图片结果' :
      busy ? '文字已点击 · 核对后续结果' : '文字已点击 · 后续结果待核实'
    case 'DEFERRED': return reviewStage(item)
    case 'REVIEWED': return `已人工核实 · ${reviewStage(item)} · 不自动重试`
    case 'INITIATED': return item.reason === 'PLATFORM_TEXT' ? '平台已代发 · 未重复发送文字' :
      item.reason === 'TEXT' ? '已点击文字发送 · 未确认收件' :
      item.platform === 'liepin' || item.platform === 'boss' ? '已发起沟通 · 未确认收件' : '已点击申请 · 未确认收件'
    case 'CONFIRMED': return reviewStage(item)
    case 'PARTIAL': return '已看到本次文字 · 对方不接收图片简历'
    case 'SKIPPED': return item.reason === 'CLOSED' ? '已关闭' : item.reason === 'ALREADY' ? '已有操作' : '已按规则过滤'
    case 'REJECTED': return item.reason in refusals ? refusals[item.reason as keyof typeof refusals] : '平台明确拒绝'
    case 'ENDED': return '已结束 · 未操作'
  }
}

function label(item: BatchItem) {
  return [item.companyName, item.jobName].filter(Boolean).join(' · ') || `岗位 #${item.candidateId}`
}

function tally(items: BatchItem[]) {
  const count = (...states: BatchItem['state'][]) => items.filter(item => states.includes(item.state)).length
  const waiting = count('WAITING')
  const skipped = count('REJECTED', 'SKIPPED')
  const initiated = count('INITIATED', 'PARTIAL', 'CONFIRMED')
  const images = items.filter(item => item.state === 'CONFIRMED' && ['IMAGE', 'PLATFORM_IMAGE'].includes(item.reason)).length
  const deferred = items.filter(item => item.state === 'DEFERRED')
  const applications = items.filter(item => item.state === 'CONFIRMED' && item.reason === 'APPLICATION').length
  const reviewed = count('REVIEWED')
  const pending = count('UNCERTAIN', 'TEXT_UNCERTAIN')
  const ended = count('ENDED')
  const checking = count('CHECKING')
  return { waiting, skipped, initiated, images, applications, reviewed, pending, ended, checking, deferred }
}

// 平台配置和投递分析只显示相关岗位，不把批次进度混入历史收件统计。
export function SelectedBatchLink({ platform, status }: { platform: Platform; status?: DeliveryStatus | null }) {
  const items = status?.selectedBatch?.items.filter(item => item.platform === platform)
  if (!items?.length) return null
  const busy = status?.busy || status?.running
  const { waiting, skipped, initiated, pending, reviewed, ended, checking, deferred } = tally(items)
  return <Link href="/candidates#selected-delivery" prefetch={false}
    className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-primary/20 bg-primary/[.055] px-4 py-3 text-sm hover:border-primary/40">
    <span className="flex flex-wrap items-center gap-x-3 gap-y-1">
      <strong className="text-primary">最近定向任务 · {SOURCES[platform]}</strong>
      <span>{[pending && (busy ? '操作中' : '待核实'), checking && (busy ? '核对中' : '核对中断'),
        deferred.length && `集中核实 ${deferred.length}`,
        waiting && `未开始 ${waiting}`, initiated && `已发起 ${initiated}`, skipped && `已跳过 ${skipped}`,
        reviewed && `已核实 ${reviewed}`, ended && `已结束 ${ended}`].filter(Boolean).join(' · ')}</span>
    </span>
    <span className="inline-flex items-center gap-1 font-medium text-primary">查看本批 <ArrowRight size={15} aria-hidden /></span>
  </Link>
}

export function AnalysisBatchLink({ platform, refreshKey }: { platform: Platform; refreshKey: object }) {
  const [status, setStatus] = useState<DeliveryStatus | null>()
  useEffect(() => {
    const controller = new AbortController()
    let timer: ReturnType<typeof setTimeout> | undefined
    async function read() {
      try {
        const response = await fetch(`${API_BASE}/api/match/schedule`, { cache: 'no-store',
          signal: AbortSignal.any([controller.signal, AbortSignal.timeout(15_000)]) })
        const data = response.ok ? await response.json() : null
        if (controller.signal.aborted) return
        if (data?.success !== true || !isDeliveryStatus(data.data)) throw new Error('任务状态不完整')
        setStatus(data.data)
        if (data.data.busy || data.data.running) timer = setTimeout(read, 5000)
      } catch {
        if (!controller.signal.aborted) {
          setStatus(null)
          timer = setTimeout(read, 5000)
        }
      }
    }
    void read()
    return () => { controller.abort(); clearTimeout(timer) }
  }, [platform, refreshKey])
  if (status === null) return <Link className="text-sm text-primary underline" prefetch={false}
    href="/candidates">未能读取定向任务，去候选池核对</Link>
  return <SelectedBatchLink platform={platform} status={status} />
}

type Props = {
  batch: SelectedBatch
  status: DeliveryStatus
  minimum: number | null
  takeover?: boolean
  disabled: boolean
  blockFor: (items: CandidateItem[]) => string
  onVerify: (continueAfter?: boolean) => Promise<DeliveryStatus | null | undefined>
  onAction: (action: 'resume' | 'end' | 'acknowledge', batch: SelectedBatch, chosen: CandidateItem[], sameAccount?: boolean, confirmedRetry?: string) => Promise<void>
  refresh: () => void
}

export default function SelectedDeliveryPanel({ batch, status, minimum, disabled, takeover, blockFor, onVerify, onAction, refresh }: Props) {
  const [review, setReview] = useState<RecoveryReview | null>(null)
  const [checkedHold, setCheckedHold] = useState<{ id: string; seen: boolean } | null>(null)
  const [message, setMessage] = useState('')
  const [working, setWorking] = useState(false)
  const locked = useRef(false)
  const panel = useRef<HTMLElement>(null)
  const busy = status.busy || status.running
  const pendingAction = !busy && status.pendingDelivery?.batchId === batch.id ? status.pendingDelivery : null
  const held = !!pendingAction
  const current = batch.items.find(item => item.state === 'UNCERTAIN' || item.state === 'TEXT_UNCERTAIN')
  const { waiting, skipped, initiated, images, applications, reviewed, ended, checking, pending, deferred } = tally(batch.items)
  const preAttemptDeferred = deferred.filter(beforeDeliveryAttempt).length
  const attemptedDeferred = deferred.length - preAttemptDeferred
  const unfinished = waiting + checking
  const inactive = disabled || busy || working || (!!status.pendingDelivery && !held)
  const verified = !held || checkedHold?.id === pendingAction.id
  const canContinue = !inactive && !takeover && verified && waiting > 0
  const stale = review?.batchId !== batch.id || review?.version !== batch.version

  useEffect(() => {
    if (window.location.hash === '#selected-delivery') panel.current?.focus()
  }, [])

  async function reviewRemaining() {
    if (!canContinue || locked.current) return
    locked.current = true
    setWorking(true)
    setMessage('')
    try {
      let snapshot = batch
      if (held) {
        const next = await onVerify(true)
        if (!next) return
        if (next.busy || next.running || next.pendingDelivery || next.selectedBatch?.id !== batch.id ||
          next.selectedBatch.version !== batch.version + 1) throw new Error('状态已变化')
        snapshot = next.selectedBatch
      }
      const response = await fetch(`${API_BASE}/api/match/selected-batch/review`, {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, signal: AbortSignal.timeout(15_000),
        body: JSON.stringify({ batchId: snapshot.id, version: snapshot.version }),
      })
      const result = response.ok ? await response.json() : null
      const checked = result?.success === true && recoveryReview(snapshot, result.data, minimum)
      if (!checked) throw new Error('核对信息不完整')
      setReview(checked)
    } catch {
      setMessage('未能核对剩余清单，可能已有变化。未启动续投，请刷新后重新核对。')
      refresh()
    } finally {
      locked.current = false
      setWorking(false)
    }
  }

  async function act(action: 'resume' | 'end' | 'acknowledge', chosen: CandidateItem[] = [], sameAccount = false, confirmedRetry?: string) {
    if (inactive || held || locked.current || (action === 'acknowledge' ? !deferred.length : !unfinished)) return
    if (action === 'acknowledge' && !window.confirm(`已核对下面 ${deferred.length} 岗的执行情况？其中 ${preAttemptDeferred} 岗未进入发送步骤、${attemptedDeferred} 岗已开始操作或结果待核实。仅标记已核实，不自动重试；已占用投递额度不返还。`)) return
    if (action === 'resume' && (!sameAccount || !canContinue || stale || !chosen.length || blockFor(chosen))) return
    if (action === 'end' && !window.confirm(`结束本批剩余 ${unfinished} 个岗位？不会删除岗位、撤回已发出的操作或退还额度。`)) return
    locked.current = true
    setWorking(true)
    setMessage('')
    setReview(null)
    try {
      await onAction(action, batch, chosen, sameAccount, confirmedRetry)
    } finally {
      locked.current = false
      setWorking(false)
    }
  }

  return <section id="selected-delivery" ref={panel} tabIndex={-1} aria-label="最近定向任务"
    className="scroll-mt-4 space-y-3 rounded-2xl border border-primary/20 bg-card/90 p-4 shadow-sm focus-visible:outline-primary sm:p-5">
    <div className="flex flex-wrap items-center justify-between gap-3">
      <div className="flex items-center gap-3">
        <span className="rounded-xl bg-primary/10 p-2 text-primary"><ClipboardList size={20} aria-hidden /></span>
        <div>
          <h2 className="text-sm font-semibold">最近定向任务 · {batch.items.length} 岗</h2>
          <p className="text-xs text-muted-foreground">本批开始 <time dateTime={batch.startedAt}>{batch.startedAt.replace('T', ' ')}</time> · {busy ? '有任务在运行' :
            held ? '等待本人核实' : waiting ? '已保留剩余清单' : checking ? '有岗位核对中断' : '没有未开始的岗位'}</p>
        </div>
      </div>
      <div className="flex flex-wrap gap-2 text-xs font-medium">
        <span className="rounded-lg bg-primary/10 px-2.5 py-1.5 text-primary">未开始 {waiting}</span>
        {!!pending && <span className="rounded-lg bg-amber-500/10 px-2.5 py-1.5 text-amber-800 dark:text-amber-300">{busy ? '操作中' : '待核实'} {pending}</span>}
        {!!checking && <span className="rounded-lg bg-muted px-2.5 py-1.5">{busy ? '核对中' : '核对中断'} {checking}</span>}
        <span className="rounded-lg bg-muted px-2.5 py-1.5">已发起 {initiated}</span>
        {!!images && <span className="rounded-lg bg-muted px-2.5 py-1.5">同会话已见图片 {images}</span>}
        {!!applications && <span className="rounded-lg bg-muted px-2.5 py-1.5">平台提示申请成功 {applications}</span>}
        <span className="rounded-lg bg-muted px-2.5 py-1.5">已跳过 {skipped}</span>
        {!!reviewed && <span className="rounded-lg bg-muted px-2.5 py-1.5">已核实 {reviewed}</span>}
        {!!ended && <span className="rounded-lg bg-muted px-2.5 py-1.5">已结束 {ended}</span>}
      </div>
    </div>
    {pendingAction && current && <div role="alert" className="space-y-1 rounded-xl border border-amber-500/35 bg-amber-500/[.07] p-3 text-sm [overflow-wrap:anywhere]">
      <strong className="flex items-start gap-1.5"><ShieldAlert size={17} className="mt-0.5 shrink-0" aria-hidden />
        结果待核实 · {SOURCES[current.platform]} · {label(current)}</strong>
      <p className="text-xs tabular-nums">本次操作 <time dateTime={pendingAction.startedAt}>{pendingAction.startedAt.replace('T', ' ')}</time></p>
      <p>{current.reason.startsWith('PLATFORM_') ? '平台已代发招呼，后续结果不明。请核对本次会话和图片。' :
        current.state === 'TEXT_UNCERTAIN' ? '文字已点击，后续结果不明。请核对聊天记录；如开启发图，请另查图片。' :
        current.platform === 'boss' ? '请到 BOSS 核对本人消息，包括平台可能自动发出的招呼。' :
          '请查看原平台的沟通或申请记录。'}已保留额度，本岗不会随本批续投。</p>
      <a className="inline-flex min-h-9 items-center underline underline-offset-2" href={`/candidates?candidateId=${current.candidateId}`}
        target="_blank" rel="noopener noreferrer">1 · 核对岗位 #{current.candidateId}，从原 JD 查看平台记录</a>
      <fieldset disabled={inactive} className="flex flex-wrap gap-x-5 gap-y-1">
        <legend className="mb-1 font-medium">2 · 核对结果</legend>
        {[true, false].map(seen => <label key={String(seen)} className="inline-flex min-h-8 items-center gap-2">
          <input type="radio" name="review-outcome" className="accent-primary"
            checked={checkedHold?.id === pendingAction.id && checkedHold.seen === seen}
            onChange={() => setCheckedHold({ id: pendingAction.id, seen })} />
          {seen ? '已看到本次操作' : '核对后未发现本次操作'}
        </label>)}
      </fieldset>
      <p className="text-xs leading-5">仅记录已核实，不认定送达，不返还额度。仍不确定时可稍后再处理。</p>
    </div>}
    {!!deferred.length && <section className="space-y-2 rounded-xl border border-amber-500/30 bg-amber-500/[.06] p-3 text-sm" aria-label="批末核实清单">
      <div className="flex flex-wrap items-center justify-between gap-2">
        <strong>集中核实 {deferred.length} 岗</strong>
        {!busy && !held && <Button size="sm" variant="outline" disabled={inactive} onClick={() => void act('acknowledge')}>
          我已核实这 {deferred.length} 岗
        </Button>}
      </div>
      <p className="text-xs text-muted-foreground">{busy ? '不必逐岗确认，任务会继续处理其余岗位。' :
        held ? '请先处理上方暂停项，再集中核实。' : '一次核对下面各岗位的执行情况即可。'}
        {preAttemptDeferred > 0 && ` ${preAttemptDeferred} 岗未进入发送步骤，未占投递额度。`}
        {attemptedDeferred > 0 && ` ${attemptedDeferred} 岗已开始操作或结果不明，已占额度不会因核实而返还。`}
        {' '}均不会自动重发。</p>
      <ol className="max-h-56 divide-y overflow-auto">
        {deferred.map(item => <li key={item.candidateId} className="flex flex-wrap items-baseline justify-between gap-x-3 gap-y-1 py-2 [overflow-wrap:anywhere]">
          <a className="font-medium hover:underline" href={`/candidates?candidateId=${item.candidateId}`}
            target="_blank" rel="noopener noreferrer">{label(item)}</a>
          <span className="text-xs">{stage(item, busy)}</span>
          <time className="text-xs tabular-nums text-muted-foreground" dateTime={item.attemptedAt ?? undefined}>
            {item.attemptedAt?.replace('T', ' ')}
          </time>
        </li>)}
      </ol>
    </section>}
    {!busy && !!checking && <p className="text-sm text-muted-foreground">{checking} 岗在核对时中断，未发起，不随本批续投。如仍想投递，可结束本批后重新勾选。</p>}
    {batch.items.some(item => item.state === 'REVIEWED' && !beforeDeliveryAttempt(item)) &&
      <p className="text-xs leading-5 text-muted-foreground">回执不明的岗位不会再被全选。确需再次尝试，请展开逐岗结果，点击岗位名称单独核对。</p>}
    <details className="text-sm">
      <summary className="w-fit cursor-pointer rounded font-medium text-primary focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-primary">查看逐岗结果与原因</summary>
      <ol className="mt-2 max-h-72 divide-y overflow-y-auto pr-1">
        {batch.items.map(item => <li key={item.candidateId} className="flex flex-wrap items-start justify-between gap-x-4 gap-y-1 py-2 [overflow-wrap:anywhere]">
          <a className="min-w-0 text-sm hover:underline" href={`/candidates?candidateId=${item.candidateId}`}
            target="_blank" rel="noopener noreferrer">{SOURCES[item.platform]} · {label(item)}</a>
          <span className={item.state === 'REJECTED' ? 'text-amber-800 dark:text-amber-300' : 'text-muted-foreground'}>{stage(item, busy)}</span>
          {item.attemptedAt && <time className="text-xs tabular-nums text-muted-foreground" dateTime={item.attemptedAt}>
            本次操作 {item.attemptedAt.replace('T', ' ')}
          </time>}
        </li>)}
      </ol>
    </details>
    {!busy && (held || unfinished > 0) && <div className="flex flex-wrap items-center gap-2 border-t pt-3">
      {takeover && waiting > 0 && <p role="status" className="w-full text-sm text-amber-800 dark:text-amber-300">
        先在原平台处理验证或限制，再<a href="#takeover-alert" className="underline">解除接管提醒</a>。处理提醒不会启动任务。
      </p>}
      {waiting > 0 && <Button size="sm" type="button" disabled={!canContinue} onClick={() => void reviewRemaining()}>
        {working ? '正在核对…' : held ? `3 · 已核对，继续未开始的 ${waiting} 岗` : `核对剩余 ${waiting} 岗`}
      </Button>}
      {held && waiting > 0 && <details className="text-sm">
        <summary className="cursor-pointer py-2 text-muted-foreground">其他操作</summary>
        <Button size="sm" type="button" variant="outline" disabled={inactive || !verified} onClick={() => void onVerify()}>
          只解除暂停，暂不继续
        </Button>
      </details>}
      {held && !waiting && <Button size="sm" type="button" disabled={inactive || !verified} onClick={() => void onVerify()}>
        3 · 已核对，解除暂停
      </Button>}
      {!held && <Button size="sm" type="button" variant="outline" disabled={inactive} onClick={() => void act('end')}>结束本批</Button>}
      <p className="w-full text-xs text-muted-foreground">{waiting ? '继续前会再次核对账号、岗位和材料，确认后才启动。' : ''}
        {held ? '仅解除暂停不会启动任务，也不会退还额度。' :
          waiting ? '未开始的岗位会保留，重启不会自动续投。' : '结束本批不会删除候选记录。'}</p>
    </div>}
    {message && <p role="alert" className="text-sm text-destructive">{message}</p>}
    {review && <DeliveryReviewDialog items={review.items} minimum={minimum} disabled={inactive || stale || held || !!takeover}
      recovery={{ blocked: batch.items.filter(item => review.blockedIds.includes(item.candidateId)).map(label), blockFor }}
      onCancel={() => setReview(null)} onConfirm={(chosen, sameAccount, retry) => void act('resume', chosen, sameAccount, retry)} />}
  </section>
}
