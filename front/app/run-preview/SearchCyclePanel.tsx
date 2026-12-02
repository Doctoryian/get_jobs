'use client'

import { useEffect, useRef, useState } from 'react'
import { Button } from '@/components/ui/button'
import { Checkbox, Message, SelectField, errorText, uuid } from '@/app/workspace/ui'
import { OFFER_DECISION_SECTION, type OfferDecisionRoute } from '@/lib/job-advice'
import type { Job } from '@/lib/workspace'

type Offer = { id: string; jobId: string; title: string; company: string; acceptedAt: number; resumedAt: number | null }
export type SearchCycle = { paused: boolean; offer: Offer | null }
export type CycleInput =
  { id: string; confirmed: true } |
  { id: string; jobId: string; title: string; company: string; confirmed: true }

export function SearchCyclePanel({ cycle, offers, entry, busy, submit }: {
  cycle: SearchCycle; offers: Job[]; entry: OfferDecisionRoute | null; busy: boolean
  submit: (action: 'accept' | 'resume', input: CycleInput) => Promise<void>
}) {
  const linkedId = entry?.kind === 'job' ? entry.jobId : ''
  const [selected, setSelected] = useState(linkedId)
  const [confirmedFor, setConfirmedFor] = useState('')
  const [error, setError] = useState('')
  const attempt = useRef<{ id: string; jobId: string } | null>(null)
  const region = useRef<HTMLElement>(null)
  const targeted = entry !== null
  const target = offers.find(job => job.id === selected)
  const offer = cycle.offer
  const key = cycle.paused && offer ? `resume:${offer.id}` : target && !cycle.paused ? `accept:${target.id}` : ''
  const confirmed = key !== '' && confirmedFor === key

  useEffect(() => {
    if (targeted) region.current?.focus()
  }, [targeted])

  async function accept() {
    if (!target || !confirmed || busy) return
    setError('')
    try {
      if (attempt.current?.jobId !== target.id) attempt.current = { id: uuid(), jobId: target.id }
      await submit('accept', { id: attempt.current.id, jobId: target.id, title: target.title, company: target.company, confirmed: true })
      setConfirmedFor('')
      attempt.current = null
    } catch (cause) {
      setError(errorText(cause))
    }
  }

  async function resume() {
    if (!cycle.paused || !offer || !confirmed || busy) return
    setError('')
    try {
      await submit('resume', { id: offer.id, confirmed: true })
      setConfirmedFor('')
    } catch (cause) {
      setError(errorText(cause))
    }
  }

  if (!targeted && !offers.length && !offer && !cycle.paused) return null
  return <section id={OFFER_DECISION_SECTION} ref={region} tabIndex={targeted ? -1 : undefined} aria-label="Offer 与试跑状态"
    className="ws-panel ws-stack scroll-mt-6 focus-visible:outline focus-visible:outline-2 focus-visible:outline-offset-2 focus-visible:outline-[var(--ws-bright)]">
    <div><h2>Offer 与试跑状态</h2><p>这里只记录你已经作出的决定，不会联系招聘方或操作原平台。</p></div>
    {error && <Message error>{error}</Message>}
    {cycle.paused && offer ? <>
      <Message>已确认接受 {offer.company} · {offer.title}。本机试跑已暂停，未执行的模拟动作已取消。</Message>
      <p className="ws-muted">仍可查看历史或预览。恢复后也不会自动启动或补跑。</p>
      <Checkbox checked={confirmed} disabled={busy} onChange={event => setConfirmedFor(event.target.checked ? key : '')}>
        我确认恢复本机求职，之后仍由我手动启动
      </Checkbox>
      <div><Button type="button" variant="outline" disabled={!confirmed || busy} onClick={() => void resume()}>
        恢复本机求职
      </Button></div>
    </> : <>
      {offer && <Message>本机试跑已恢复。上一份已接受的 Offer 记录仍保留：{offer.company} · {offer.title}。</Message>}
      {targeted && !target && !offers.some(job => job.id === linkedId) &&
        <Message error>这个链接没有对应的录用邀约。请回到求职进度核对。</Message>}
      {offers.length > 0 && <>
        <p className="ws-muted">收到 Offer 不会中断其他机会。实际接受后再确认，当前批次剩余的模拟动作会取消。</p>
        <SelectField label="要确认已接受的 Offer" value={target?.id ?? ''} disabled={busy}
          options={{ '': '请选择一条录用邀约', ...Object.fromEntries(offers.map(job => [job.id, `${job.title} · ${job.company}`])) }}
          onChange={event => { setSelected(event.target.value); setConfirmedFor(''); setError('') }} />
        <Checkbox checked={confirmed} disabled={busy || !target} onChange={event => setConfirmedFor(event.target.checked ? key : '')}>
          我已实际接受这份 Offer，并同意暂停本机试跑
        </Checkbox>
        <div><Button type="button" variant="outline" disabled={busy || !confirmed || !target} onClick={() => void accept()}>
          确认接受并暂停试跑
        </Button></div>
      </>}
    </>}
  </section>
}
