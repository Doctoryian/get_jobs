'use client'

import { useEffect, useRef, useState } from 'react'
import { Sparkles } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { API_BASE } from '@/lib/api'
import { candidateLink, canRetryCandidate, canReviewCandidate, isManualReviewCandidate, jdLabel, scoreLabel, type CandidateItem } from '@/lib/candidate-pool'
import { SOURCES } from '@/lib/workspace'
import { actionPreview } from '@/lib/delivery-status'
import { Dialog } from '../workspace/ui'

function filledDraft(before: CandidateItem, result: unknown, minimum: number | null): result is CandidateItem {
  const item = result as CandidateItem | null
  const draft = item?.greetingDraft
  return !!item && item.id === before.id && item.platform === 'boss' && item.jobUrl === before.jobUrl &&
    item.jobName === before.jobName && item.companyName === before.companyName && item.jdSummary === before.jdSummary &&
    item.score === before.score && item.resumeVersionId === before.resumeVersionId &&
    typeof draft === 'string' && draft.length <= 600 && !!draft.trim() && item.deliveryReview?.message === draft &&
    item.deliveryReview.revision !== before.deliveryReview?.revision &&
    item.deliveryReview.repeatMessage === before.deliveryReview?.repeatMessage &&
    item.deliveryReview.imageName === before.deliveryReview?.imageName && item.deliveryReview.imageSize === before.deliveryReview?.imageSize &&
    canReviewCandidate(item, minimum)
}

export default function DeliveryReviewDialog({ items, minimum, disabled, onCancel, onConfirm, onFilled, recovery }: {
  items: CandidateItem[]
  minimum: number | null
  disabled: boolean
  onCancel: () => void
  onConfirm: (chosen: CandidateItem[], sameAccount: boolean, confirmedRetry?: string) => void
  onFilled?: (updated: CandidateItem) => void
  recovery?: { blocked: string[]; blockFor: (chosen: CandidateItem[]) => string }
}) {
  const [omitted, setOmitted] = useState(new Set<number>())
  const [sameAccount, setSameAccount] = useState(false)
  const [confirmedRetry, setConfirmedRetry] = useState<string>()
  const [keepDefault, setKeepDefault] = useState(new Set<number>())
  const [progress, setProgress] = useState('')
  const [failure, setFailure] = useState('')
  const [filling, setFilling] = useState(false)
  const request = useRef<AbortController | null>(null)
  const chosen = items.filter(item => !omitted.has(item.id))
  const issue = recovery && chosen.length ? recovery.blockFor(chosen) : ''
  const actionBlocked = disabled || filling || !!failure || !!issue || !chosen.length
  const retry = items.some(item => item.retryReview != null)
  const locked = actionBlocked || !sameAccount || (retry && (items.length !== 1 ||
    !canRetryCandidate(items[0], minimum) || confirmedRetry !== items[0].retryReview))
  const boss = chosen.filter(item => item.platform === 'boss')
  const empty = boss.filter(item => !item.greetingDraft)
  const manual = items.some(isManualReviewCandidate)
  const available = manual || retry ? [] : empty.filter(item => item.jdSummary?.trim() && item.deliveryReview?.revision)
  const targets = available.filter(item => !keepDefault.has(item.id))

  useEffect(() => () => request.current?.abort(), [])
  useEffect(() => {
    if (disabled) request.current?.abort()
  }, [disabled])

  async function fillGreetings() {
    if (!onFilled || actionBlocked || recovery || !targets.length || request.current) return
    const controller = new AbortController()
    request.current = controller
    setSameAccount(false)
    setFilling(true)
    let saved = 0
    try {
      for (const item of targets) {
        controller.signal.throwIfAborted()
        setProgress(`正在生成 ${saved + 1}/${targets.length} · ${item.companyName} · ${item.jobName}`)
        const response = await fetch(`${API_BASE}/api/match/candidates/${item.id}/greeting/fill`, {
          method: 'POST', headers: { 'Content-Type': 'application/json' },
          signal: AbortSignal.any([controller.signal, AbortSignal.timeout(90_000)]),
          body: JSON.stringify({ confirmed: true, revision: item.deliveryReview?.revision }),
        })
        const reply = await response.json()
        controller.signal.throwIfAborted()
        if (!response.ok || reply?.success !== true || !filledDraft(item, reply.data, minimum)) {
          const reason = response.status === 400 ? '请检查 BOSS 的 AI 开关、模型、简历和岗位正文' : '请刷新核对岗位和材料'
          setFailure(`已保存 ${saved} 条；${item.companyName} 的补稿未确认。已停止，未投递。${reason}。`)
          return
        }
        onFilled(reply.data)
        saved++
      }
    } catch {
      setFailure(`已保存 ${saved} 条；本次请求结果不明，已停止后续补稿。未投递，请返回刷新核实。`)
    } finally {
      request.current = null
      setProgress(saved === targets.length ? `已保存 ${saved} 条岗位开场白，请核对后再启动。` : '')
      setFilling(false)
    }
  }

  return (
    <Dialog title={retry ? '单独核对这一岗' : recovery ? '核对剩余岗位' : '核对定向操作'} onClose={onCancel} wide
      subtitle={retry ? '上次操作可能已发出。先查看原平台的沟通或申请记录，已有记录时请返回，不要重复发送。'
        : recovery ? '仅处理本批未开始的岗位。取消勾选可留到下次，关闭窗口不会投递。'
        : manual ? `共 ${items.length} 个岗位，未使用 AI 评分。请自行判断匹配度；点击不代表对方已收件。`
          : `共 ${items.length} 个岗位。评分简历不等于发送附件，点击不代表对方已收件。`}>
      {recovery && recovery.blocked.length > 0 && <div className="mb-3 rounded-xl border border-amber-500/40 p-3 text-sm">
        <strong>本次已排除 {recovery.blocked.length} 岗</strong>
        <p>岗位、材料、门槛或操作记录已变化，或岗位不存在。请重新核对，不会按旧版投递。</p>
        <p className="mt-1 text-xs text-muted-foreground [overflow-wrap:anywhere]">{recovery.blocked.join('、')}</p>
      </div>}
      <p className="mb-3 rounded-xl bg-primary/[.07] px-3 py-2 text-sm font-medium text-primary">
        {chosen.length ? actionPreview(chosen.map(item => item.platform)) : '未选择岗位'} · 最多占用 {chosen.length} 次共享额度
      </p>
      {boss.length > 0 && <section aria-label="BOSS 本批材料" className="mb-3 space-y-2 rounded-xl border border-primary/20 bg-card/80 p-3 text-sm">
        <div className="flex flex-wrap items-center justify-between gap-2">
          <dl className="grid w-full grid-cols-3 divide-x text-center text-xs text-muted-foreground sm:w-auto sm:min-w-80">
            <div><dt>专属开场白</dt><dd className="text-lg font-semibold text-primary">{boss.length - empty.length}</dd></div>
            <div><dt>默认问候</dt><dd className="text-lg font-semibold text-foreground">{empty.length}</dd></div>
            <div><dt>尝试附图</dt><dd className="text-lg font-semibold text-foreground">{boss.filter(item => item.deliveryReview?.imageName).length}</dd></div>
          </dl>
          {!recovery && onFilled && available.length > 0 && !failure && <Button type="button" variant="outline" size="sm"
            disabled={actionBlocked || !targets.length} onClick={() => void fillGreetings()}>
            <Sparkles className="size-4" aria-hidden />{filling ? '正在补稿…' : `按 JD 补齐并保存 ${targets.length} 条`}
          </Button>}
        </div>
        {!recovery && !!available.length && <p className="text-xs leading-5 text-muted-foreground">
          补稿会把岗位和简历摘要发给已配置的 AI，每岗一次，可能计费。仅补空稿（含手动清空），可在下方取消；不会自动投递。
        </p>}
        <p className="text-xs leading-5 text-muted-foreground">整批只确认一次。平台代发后不重复发文字，核实本岗会话后才按设置发图。单岗回执不足留到批末核实；验证、限额或材料变化仍会暂停。</p>
        {progress && <p role="status" className="text-xs font-medium text-primary">{progress}</p>}
        {failure && <p role="alert" className="text-sm text-destructive">{failure}</p>}
      </section>}
      <ol className="space-y-3 text-sm sm:max-h-[42dvh] sm:overflow-y-auto sm:pr-1" aria-label="所选岗位与材料">
        {items.map(item => {
          const review = item.deliveryReview
          return (
            <li key={item.id} className="space-y-2 rounded-xl border p-3 [overflow-wrap:anywhere]">
              <div className="flex flex-wrap items-center justify-between gap-2">
                {recovery && !retry ? <label className="flex min-w-0 items-start gap-2">
                  <input type="checkbox" className="mt-1 shrink-0 accent-primary" checked={!omitted.has(item.id)}
                    onChange={event => {
                      const next = new Set(omitted)
                      if (event.target.checked) next.delete(item.id)
                      else next.add(item.id)
                      setOmitted(next)
                      setSameAccount(false)
                    }} />
                  <strong>{item.companyName} · {item.jobName}</strong>
                </label> : <strong>{item.companyName} · {item.jobName}</strong>}
                <a className="text-xs text-primary underline" href={candidateLink(item)} target="_blank" rel="noopener noreferrer">
                  {SOURCES[item.platform]} · 核对原岗
                </a>
              </div>
              <p className="text-xs text-muted-foreground">
                {[item.location, item.salary, scoreLabel(item)].filter(Boolean).join(' · ')}
                {!manual && ` · 评分参考：${item.resumeLabel || '未记录版本'}`}
              </p>
              <details className="text-xs text-muted-foreground">
                <summary className="cursor-pointer">查看岗位依据 · {jdLabel(item)}</summary>
                {!manual && item.resumeVersionId && <p className="mt-2">评分版本：{item.resumeVersionId}</p>}
                <p className="mt-2 whitespace-pre-wrap">{item.jdSummary || '未保留岗位正文，请核对原岗。'}</p>
              </details>
              {item.platform === 'boss' ? (
                <div className="space-y-1.5 rounded-lg bg-muted/60 p-3 text-sm">
                  <p className="whitespace-pre-wrap"><strong>首次沟通 · {item.greetingDraft ? '专属' : '默认'}：</strong>{review?.message}</p>
                  {!recovery && available.includes(item) && <label className="flex w-fit items-center gap-2 text-xs text-primary">
                    <input type="checkbox" disabled={filling || disabled} className="accent-primary" checked={!keepDefault.has(item.id)}
                      onChange={event => {
                        const next = new Set(keepDefault)
                        if (event.target.checked) next.delete(item.id)
                        else next.add(item.id)
                        setKeepDefault(next)
                      }} />
                    加入 AI 补稿 · {item.companyName}
                  </label>}
                  <p className="whitespace-pre-wrap"><strong>已沟通过：</strong>{review?.repeatMessage || '跳过，不再发送'}</p>
                  {review?.imageName ? (
                    <p>按当前设置尝试附图：
                      <a className="text-primary underline" href={`${API_BASE}/api/match/candidates/${item.id}/review-image?revision=${review.revision}`}
                        target="_blank" rel="noopener noreferrer">查看 {review.imageName}（{review.imageSize} 字节）</a>
                      。若节奏限制发图则只发送文字。
                    </p>
                  ) : <p>不发送图片</p>}
                </div>
              ) : (
                <p className="rounded-lg bg-muted/60 p-3">
                  仅点击原站的「{item.platform === 'liepin' ? '发起沟通' : '申请职位'}」。不发送本机简历或开场白，原站使用的材料请在平台核实。
                </p>
              )}
            </li>
          )
        })}
      </ol>
      {retry && <label className="mt-3 flex items-start gap-2 rounded-xl border border-amber-500/40 bg-amber-500/10 p-3 text-sm">
        <input type="checkbox" checked={!!confirmedRetry && confirmedRetry === items[0].retryReview}
          disabled={actionBlocked} className="mt-1 shrink-0 accent-primary"
          onChange={e => setConfirmedRetry(e.target.checked ? items[0].retryReview ?? undefined : undefined)} />
        <span>我已在原平台核对，仍要再次尝试这一岗。我知道这可能重复沟通或申请，并再次占用额度。</span>
      </label>}
      <label className="mt-4 flex items-start gap-2 rounded-xl bg-muted/60 p-3 text-sm">
        <input type="checkbox" checked={sameAccount} className="mt-1 shrink-0 accent-primary"
          disabled={!chosen.length || actionBlocked} onChange={e => setSameAccount(e.target.checked)} />
        <span>我已核对所选平台仍是原登录账号，并确认本次岗位和实际使用的材料。系统只能检查登录状态，不能识别是否换号。</span>
      </label>
      {issue && <p role="alert" className="mt-2 text-sm text-destructive">{issue}</p>}
      {disabled && <p role="status" className="mt-3 text-sm">正在更新或所选内容已变化，请返回列表核对后再启动。</p>}
      <div className="sticky bottom-0 z-[1] -mx-3 mt-3 flex flex-wrap justify-end gap-2 border-t bg-card px-3 py-3">
        <Button type="button" variant="outline" onClick={onCancel}>{recovery ? '稍后处理' : filling ? '停止后续补稿并返回' : '返回列表'}</Button>
        <Button type="button" disabled={locked} onClick={() => { if (!locked && !request.current) onConfirm(chosen, sameAccount, confirmedRetry) }}>
          {retry ? '确认再次尝试' : recovery ? '确认继续' : '确认启动'}（{chosen.length}）
        </Button>
      </div>
    </Dialog>
  )
}
