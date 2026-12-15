'use client'

import { useEffect, useState } from 'react'
import { Scale } from 'lucide-react'
import { Button } from '@/components/ui/button'
import {
  BASIS, VOTES, comparisonFor, comparisonStats, makeComparison, offlineOnly, removeComparison, saveComparison,
  type Basis, type Comparison, type SecondOpinion, type Vote,
} from '@/lib/blind-review'
import { currentMinimum, scoreLabel, type CandidateItem } from '@/lib/candidate-pool'
import { commitWorkspace, useWorkspace } from '@/lib/workspace-store'
import PageHeader from '../components/PageHeader'
import JevReview from './JevReview'

type Card = Pick<CandidateItem, 'id' | 'platform' | 'companyName' | 'jobName' | 'location' | 'salary' | 'jdSummary'>
type Revealed = { item: CandidateItem; minimum: number; vote: Vote; started: number; previous?: Comparison }
type Sample = { items: Card[]; total: number; page: number }

async function readCard(card: Card) {
  const response = await fetch(`/api/match/candidates?candidateId=${card.id}&size=1`, { cache: 'no-store' })
  const json = response.ok ? await response.json() : null
  const item: CandidateItem | undefined = json?.items?.[0]
  const minimum = currentMinimum(json?.minScore)
  if (!json?.success || !item || minimum === null || (['id', 'platform', 'jobName', 'companyName', 'location', 'salary', 'jdSummary'] as const)
    .some(field => item[field] !== card[field])) throw new Error('岗位已变化或暂不可读，请重新载入后再判断。')
  return { item, minimum }
}

function SampleReview({ card, next }: { card: Card; next?: () => void }) {
  const [revealed, setRevealed] = useState<Revealed>()
  const [opinion, setOpinion] = useState<SecondOpinion | null>(null)
  const [basis, setBasis] = useState<Basis>('unknown')
  const [corrected, setCorrected] = useState<Vote>()
  const [busy, setBusy] = useState(false)
  const [saved, setSaved] = useState<Comparison>()
  const [reviewing, setReviewing] = useState(false)
  const snapshot = useWorkspace()
  const current = comparisonFor(snapshot.data, card)
  const [error, setError] = useState('')
  const item = revealed?.item
  async function reveal(vote: Vote) {
    if (busy || revealed) return
    setBusy(true)
    setError('')
    try {
      const result = await readCard(card)
      setRevealed({ ...result, vote, started: performance.now(), previous: current })
    } catch { setError('岗位或政策已变化，或无法读取，请刷新后重新判断。') }
    finally { setBusy(false) }
  }

  async function save() {
    if (!revealed || !corrected || busy || reviewing || saved) return
    setBusy(true)
    setError('')
    try {
      const { item: now, minimum } = await readCard(card)
      const original = revealed.item
      if (now.updatedAt !== original.updatedAt || now.score !== original.score || now.decision !== original.decision
        || now.resumeVersionId !== original.resumeVersionId || offlineOnly(now) !== offlineOnly(original) || minimum !== revealed.minimum) {
        throw new Error('材料或门槛已变化，请重新开始。')
      }
      const entry = makeComparison(now, minimum, revealed.vote, basis, corrected, opinion, performance.now() - revealed.started)
      commitWorkspace(data => saveComparison(data, entry, revealed.previous))
      setSaved(entry)
    } catch (cause) {
      setError(cause instanceof Error && !(cause instanceof TypeError || cause instanceof SyntaxError)
        ? cause.message : '未保存。请检查本机服务和浏览器存储。')
    } finally { setBusy(false) }
  }

  return <section aria-label="独立判断" className="min-w-0 space-y-4 rounded-2xl border bg-card p-4 text-sm shadow-sm sm:p-6 [overflow-wrap:anywhere]">
    <div><h2 className="text-lg font-semibold">{card.jobName} <span className="text-primary">{card.salary}</span></h2>
      <p className="mt-1 text-muted-foreground">{card.companyName} · {card.location || '地点未提供'}</p></div>
    <p className="max-h-80 overflow-auto whitespace-pre-wrap rounded-xl bg-muted/60 p-4 leading-6">{card.jdSummary || '没有岗位描述，请按资料不足处理。'}</p>
    {!revealed && <fieldset disabled={busy} className="space-y-2"><legend className="font-medium">先不看分数，你会联系吗？</legend>
      <div className="flex flex-wrap gap-2">{(Object.keys(VOTES) as Vote[]).map(v =>
        <Button type="button" variant="outline" key={v} onClick={() => void reveal(v)}>{VOTES[v]}</Button>)}</div>
      <p className="text-xs text-muted-foreground">选择后只在页面展示原判断。不会联系招聘方，也不会调用 Jev。</p>
    </fieldset>}
    {revealed && item && <div className="space-y-3">
      <div className="rounded-xl bg-primary/5 p-3 leading-6">
        <strong>你的盲标：{VOTES[revealed.vote]}</strong><p>原 AI：{scoreLabel(item)} · 当下门槛 {revealed.minimum} 分</p>
        <p>原依据：{item.matchedEvidence || '没有可核对的依据'}</p>
        {item.riskReason && <p>风险或限制：{item.riskReason}</p>}
        {offlineOnly(item) && <p>规则拦截 · 仅本机分析，不发送 Jev，也不进入投递。</p>}
      </div>
      {!saved && <fieldset disabled={busy} className="min-w-0 space-y-3">
        <JevReview item={item} threshold={revealed.minimum} onBusy={setReviewing}
          onResult={value => { setOpinion(value); setCorrected(undefined) }} />
        <label className="flex flex-wrap items-center gap-2">主要判断依据
          <select className="rounded-lg border bg-background p-2" value={basis} onChange={e => setBasis(e.target.value as Basis)}>
            {Object.entries(BASIS).map(([value, label]) => <option value={value} key={value}>{label}</option>)}
          </select>
        </label>
        <p className="font-medium">看完依据后的建议（不改原盲标）</p>
        <div className="flex flex-wrap gap-2">{(Object.keys(VOTES) as Vote[]).map(v =>
          <Button type="button" key={v} variant={corrected === v ? 'default' : 'outline'} aria-pressed={corrected === v}
            onClick={() => setCorrected(v)}>{VOTES[v]}</Button>)}</div>
        <p className="text-xs leading-5 text-muted-foreground">自愿保存至本浏览器工作台和备份。只记候选编号、平台、版本时间、分数、判断标签、依据类型及耗时。同一岗位仅保留最近一次，不保存岗位正文、目标技能或简历。{!opinion && '未取得 Jev 结果，不计入成对比较。'}</p>
        {revealed.previous && <p className="text-xs text-muted-foreground">此岗位已有一条对照，保存将替换原记录。</p>}
        <Button type="button" disabled={!corrected || reviewing || !!snapshot.error} onClick={() => void save()}>仅在本机保存这条对照</Button>
      </fieldset>}
      {saved && <p role="status">{JSON.stringify(saved) === JSON.stringify(current)
        ? '已保存本机对照 · ' + (opinion ? '已含 Jev 结果' : '仅本机判断') : '本条对照已移除或更新。'}</p>}
    </div>}
    {error && <p role="alert" className="text-destructive">{error}</p>}
    {next && <Button type="button" disabled={busy || reviewing} variant="ghost" onClick={next}>{saved ? '下一条' : '不保存，看下一条'}</Button>}
  </section>
}

function ComparisonReport() {
  const snapshot = useWorkspace()
  const rows = snapshot.data.comparisons ?? []
  const stats = comparisonStats(rows)
  const [error, setError] = useState('')
  if (!snapshot.ready || snapshot.error) return <p>{snapshot.error || '读取本机对照中…'}</p>
  return <section aria-label="本机对照结果" className="space-y-3 rounded-2xl border bg-card p-4 text-sm">
    <h2 className="font-semibold">本机对照 · {stats.paired} 条成对样本</h2>
    <p className="text-xs leading-5 text-muted-foreground">已保留 {stats.count} 条 · 规则拦截 {stats.blocked} · 本人资料不足 {stats.unknown} · 未用 Jev {stats.noOpinion}（可重叠）。配对中 Jev 未给分 {stats.insufficient}，平均复核时间 {stats.averageSeconds === null ? '暂无样本' : stats.averageSeconds + ' 秒'}。</p>
    <div className="grid gap-2 sm:grid-cols-2">{([['原 AI', stats.original], ['结合 Jev 后的本人建议', stats.reviewed]] as const).map(([title, metrics]) =>
      <div className="space-y-1 rounded-xl bg-muted/60 p-3" key={title}><strong>{title}</strong>
        <p>误推 {metrics.falsePositive}</p><p>漏推 {metrics.missed}</p><p>弃评 {metrics.abstain}</p></div>)}</div>
    <p className="text-xs leading-5 text-muted-foreground">只比本人盲标明确、未被规则拦截且有 Jev 结果的同一批岗位。误推＝推荐中本人否定；漏推＝本人肯定中未获推荐（含弃评）。两种分数不取平均，不自动调整门槛；小样本不能证明更准。</p>
    {!!rows.length && <details><summary className="cursor-pointer text-primary">核对或移除本机记录</summary>
      <ul>{rows.map(row => <li key={row.platform + row.id} className="flex flex-wrap items-center justify-between gap-2 border-b py-2 text-xs">
        <span>{row.platform} #{row.id} · 盲标 {VOTES[row.vote]} · 原分 {row.score ?? '无'} · Jev {row.second?.score ?? '无'} · 复核 {VOTES[row.corrected]} · {BASIS[row.basis]}</span>
        <Button type="button" size="sm" variant="ghost" onClick={() => {
          try {
            commitWorkspace(data => removeComparison(data, row))
            setError('')
          } catch (cause) { setError(cause instanceof Error ? cause.message : '未移除，请确认工作台可保存。') }
        }}>移除这条对照</Button></li>)}</ul></details>}
    {error && <p role="alert">{error}</p>}
  </section>
}

export default function BlindComparison() {
  const [sample, setSample] = useState<Sample>()
  const [page, setPage] = useState(1)
  const [index, setIndex] = useState(0)
  const [error, setError] = useState('')
  useEffect(() => {
    const controller = new AbortController()
    fetch(`/api/match/blind-sample?page=${page}`, { cache: 'no-store', signal: controller.signal })
      .then(response => response.ok ? response.json() : null).then(body => {
        if (!body?.success || !Array.isArray(body.items) || !Number.isInteger(body.total)) throw new Error('无可用样本')
        if (!controller.signal.aborted) { setSample(body); setIndex(0); setError('') }
      }).catch(() => { if (!controller.signal.aborted) setError('本机样本暂不可读，请刷新重试。') })
    return () => controller.abort()
  }, [page])
  const card = sample?.items[index]
  const position = sample ? (sample.page - 1) * 20 + index + 1 : 0
  function next() {
    if (sample && index + 1 < sample.items.length) setIndex(index + 1)
    else { setSample(undefined); setPage(page + 1) }
  }
  return <div className="mx-auto max-w-4xl space-y-4">
    <PageHeader title="先判断，再看分" icon={<Scale />} workspaceSection="个人求职 / 盲评对照"
      subtitle="全池按收录编号取样，包括低分和被拦截的岗位。建议从没看过原分的岗位开始。"
      actions={<a className="text-sm text-primary" href="/candidates">回到候选岗位</a>} />
    {error ? <p role="alert">{error}</p> : !sample ? <p>正在读取本机样本…</p> : !card ? <p>候选池还没有岗位。</p> :
      <><p className="text-sm text-muted-foreground">第 {position} / {sample.total} 条</p>
        <SampleReview key={card.id} card={card} next={position < sample.total ? next : undefined} /></>}
    <ComparisonReport />
  </div>
}
