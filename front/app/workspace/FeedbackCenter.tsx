'use client'

import { useEffect, useState } from 'react'
import { LocalHistoryGate } from '@/app/components/LocalAccessGate'
import { Button } from '@/components/ui/button'
import { classifyFeedback, handleFeedback, observedOutcomes, pendingTrace, retractFeedback, saveFeedback, verifyTrace } from '@/lib/follow-up'
import {
  ACTION_CHANNELS, FEEDBACK_KINDS, MANUAL_ACTION_KINDS, feedbackKey, isConfirmedManualApplication, manualActionKey,
  type Feedback, type Job,
} from '@/lib/workspace'
import { AreaField, Message, SelectField, TextField, errorText, type Desk } from './ui'

export function FeedbackCenter({ desk, job }: { desk: Desk; job: Job }) {
  const [text, setText] = useState('')
  const [category, setCategory] = useState<Feedback['category']>('unknown')
  const [day, setDay] = useState(desk.today)
  const [key, setKey] = useState('')
  const [removing, setRemoving] = useState<Feedback>()
  const [error, setError] = useState('')
  const records = desk.data.manualActions ?? []
  const choices = records.filter(row => row.jobId === job.id && isConfirmedManualApplication(row))
  const trace = pendingTrace(job, records)
  const messages = job.messages ?? []

  function retract(message: Feedback) {
    try {
      desk.change(before => retractFeedback(before, job.id, message))
      setRemoving(undefined)
      setError('')
      desk.notify(message.applicationKey ? '已撤回消息，投递和首次回复日期仍保留。如日期有误，请在原投递更正。' : '已撤回这条消息登记。')
    } catch (cause) { setError(errorText(cause)) }
  }

  function save() {
    try {
      const message = { category, day, handled: category === 'reject', ...(key ? { applicationKey: key } : {}) }
      desk.change(before => saveFeedback(before, job.id, message, desk.today))
      setText('')
      setKey('')
      setCategory('unknown')
      setError('')
      desk.notify('已核对消息分类。相同日期、分类和关联只保留一条，未保存原文。')
    } catch (cause) { setError(errorText(cause)) }
  }

  function verify(result: 'confirmed' | 'failed') {
    if (!trace) return
    try {
      desk.change(before => verifyTrace(before, trace, result, desk.today))
      setError('')
      desk.notify('已按原日期和渠道记录本次核实结果，未触发平台操作。')
    } catch (cause) { setError(errorText(cause)) }
  }

  return <div className="ws-stack">
    {trace && <div className="ws-job ws-stack">
      <strong>操作结果待核实 · {trace.day} · {ACTION_CHANNELS[trace.channel]} · {MANUAL_ACTION_KINDS[trace.kind]}</strong>
      <p className="ws-muted">请先查看平台记录。点击不代表成功，确认后可在下方补记实际使用的版本。</p>
      <div className="ws-actions">
        <Button type="button" size="sm" onClick={() => verify('confirmed')}>本人核实已发出</Button>
        <Button type="button" size="sm" variant="outline" onClick={() => verify('failed')}>核实未成功</Button>
      </div>
    </div>}
    <details className="ws-disclosure" open={messages.some(m => !m.handled) || undefined}>
      <summary>登记招聘方消息 · {messages.filter(m => !m.handled).length} 条未处理</summary>
      <div className="ws-stack pt-3">
        <p className="ws-muted ws-break">仅关联「{job.title} · {job.company}」这条岗位。可直接选分类，或粘贴脱敏短句在本机识别。不读邮箱、不保留原文、不代发。</p>
        <AreaField label="脱敏消息（可选）" maxLength={1200} rows={2} value={text} autoComplete="off"
          onChange={event => { setText(event.target.value); setCategory(classifyFeedback(event.target.value)) }} />
        <div className="ws-form-grid">
          <TextField label="收到消息日期" type="date" value={day} max={desk.today} onChange={event => setDay(event.target.value)} />
          <SelectField label="核对消息分类" options={FEEDBACK_KINDS} value={category}
            onChange={event => setCategory(event.target.value as Feedback['category'])} />
        </div>
        <SelectField label="对应本人确认的投递" value={key} onChange={event => setKey(event.target.value)}
          options={{ '': '只关联本岗位，不计投递回复', ...Object.fromEntries(choices.map(r => [
            manualActionKey(r), `${r.day} · ${ACTION_CHANNELS[r.channel]} · ${r.resumeLabel || '版本未记'}`,
          ])) }} />
        <p className="ws-muted">{key ? '保存后按此投递最早的回复日期统计。' : '不自动关联同公司或同名岗位。'}拒绝默认已处理，其他分类进入待办，不改变岗位阶段。</p>
        <div className="ws-actions">
          <Button type="button" size="sm" onClick={save}>确认关联消息</Button>
          <Button type="button" size="sm" variant="ghost" onClick={() => { setText(''); setCategory('unknown'); setKey('') }}>清空输入</Button>
        </div>
        {messages.length > 0 && <ul className="ws-lines" aria-label="招聘方消息记录">{messages.map(m => <li key={feedbackKey(m)}>
          <div className="ws-row-main ws-break"><strong>{m.day} · {FEEDBACK_KINDS[m.category]}</strong>
            <p className="ws-muted">{m.applicationKey ? '已关联投递' : '仅本岗位'} · {m.handled ? '已处理' : '待处理'}</p></div>
          {removing && feedbackKey(removing) === feedbackKey(m) ? <div className="ws-stack">
            <p className="ws-muted ws-break">仅撤回这条消息登记。{m.applicationKey && '投递、首次回复日期和面试保留，日期可在原投递更正。'}</p>
            <div className="ws-actions">
              <Button type="button" size="sm" variant="destructive" onClick={() => retract(removing)}>确认撤回消息</Button>
              <Button type="button" size="sm" variant="outline" onClick={() => { setRemoving(undefined); setError('') }}>保留消息</Button>
            </div>
          </div> : <div className="ws-actions">
          <Button type="button" size="sm" variant="outline" onClick={() => {
            try {
              desk.change(before => handleFeedback(before, job.id, m, !m.handled))
              setError('')
            } catch (cause) { setError(errorText(cause)) }
          }}>{m.handled ? '恢复待办' : '标为已处理'}</Button>
          <Button type="button" size="sm" variant="ghost" onClick={() => setRemoving(m)}>撤回登记</Button>
          </div>}
        </li>)}</ul>}
      </div>
    </details>
    {error && <Message error>{error}</Message>}
  </div>
}

export function OutcomeReview({ desk, open }: { desk: Desk; open: (id: string) => void }) {
  const [limit, setLimit] = useState(5)
  useEffect(() => {
    function visit() {
      if (window.location.hash !== '#outcomes') return
      const panel = document.getElementById('outcomes')
      if (panel instanceof HTMLDetailsElement) {
        panel.open = true
        panel.scrollIntoView({ block: 'start' })
      }
    }
    visit()
    window.addEventListener('hashchange', visit)
    return () => window.removeEventListener('hashchange', visit)
  }, [])
  const [dimension, setDimension] = useState<'byChannel' | 'byVersion' | 'byDirection'>('byChannel')
  const stats = observedOutcomes(desk.data, desk.today)
  return <details id="outcomes" className="ws-disclosure scroll-mt-6">
    <summary>投递效果 · 完整观察 7 天 · {stats.eligible} 次</summary>
    <p className="ws-muted">本浏览器全部本人确认投递，含投递日的前 7 个完整自然日。仅计明确关联的结果，同次投递多轮面试只计一次。尚未满窗 {stats.waiting}，未关联版本 {stats.unknownVersion}，岗位已移除 {stats.missingJob}。未登记不等于未收到，不据此排名。</p>
    {stats.eligible ? <>
      <dl className="grid grid-cols-3 gap-2" aria-label="首七日已登记结果">
        {([['回复', stats.replies], ['有面试', stats.interviews], ['录用邀约', stats.offers]] as const).map(([label, count]) =>
          <div key={label} className="min-w-0 rounded-xl border border-primary/15 bg-primary/[.06] p-3">
            <dt className="text-xs text-muted-foreground">{label}</dt>
            <dd className="mt-1 font-semibold tabular-nums text-primary">{count} / {stats.eligible}</dd>
          </div>)}
      </dl>
      <SelectField label="观察维度" value={dimension} options={{ byChannel: '按渠道', byDirection: '按岗位方向（原职位名）', byVersion: '按实际版本' }}
        onChange={event => setDimension(event.target.value as typeof dimension)} />
      <ul className="ws-lines" aria-label="等窗口投递结果">{stats[dimension].map((g, i) =>
        <li key={i} className="ws-break"><strong>{g.label}</strong>
          <span>回复 {g.replies}/{g.base} · 有面试 {g.interviews}/{g.base} · 录用邀约 {g.offers}/{g.base}</span></li>)}</ul>
      {stats.checks.length > 0 && <div className="ws-stack">
        <h3 className="text-sm font-semibold">满 7 天未登记反馈 · {stats.checks.length} 个岗位</h3>
        <p className="ws-muted">从最近一次本人确认投递算起。先核对原平台，再决定是否跟进；不自动发消息，也不判定拒绝。</p>
        <ul className="ws-lines" aria-label="尚未登记反馈的岗位">{stats.checks.slice(0, limit).map(({ job, day }) =>
          <li key={job.id}>
            <div className="ws-row-main ws-break"><strong>{job.company} · {job.title}</strong><p className="ws-muted">最近投递 {day}</p></div>
            <Button size="sm" variant="outline" onClick={() => open(job.id)}>查看投递记录</Button>
          </li>)}</ul>
        {limit < stats.checks.length && <Button size="sm" variant="outline" onClick={() => setLimit(limit + 5)}>再看 5 个岗位</Button>}
      </div>}
    </> : <p className="ws-muted">暂无完整观察样本。</p>}
  </details>
}

type Pending = { id: number; platform: string; companyName: string; jobName: string; day: string; kind: string }
type PendingProps = { desk: Desk; open: (id: string) => void }
export function PendingActions({ desk, open }: PendingProps) {
  const [expanded, setExpanded] = useState(false)
  useEffect(() => {
    const visit = () => {
      if (window.location.hash === '#verify') {
        setExpanded(true)
        document.getElementById('verify')?.scrollIntoView()
      }
    }
    visit()
    window.addEventListener('hashchange', visit)
    return () => window.removeEventListener('hashchange', visit)
  }, [])
  return <section id="verify" className="ws-panel ws-stack" aria-label="候选操作核对">
    <div className="ws-heading"><div><h2>候选操作核对</h2>
      <p>今日清单仅含本浏览器记录。按需核对本机四平台快照；未转入的岗位不会自动写入进度。</p></div>
      <Button size="sm" type="button" variant="outline" aria-expanded={expanded}
        onClick={() => setExpanded(!expanded)}>{expanded ? '收起待核实' : '打开待核实'}</Button></div>
    {expanded && <LocalHistoryGate><PendingRows desk={desk} open={open} /></LocalHistoryGate>}
  </section>
}

function PendingRows({ desk, open }: PendingProps) {
  const [items, setItems] = useState<Pending[] | null>(null)
  const [failed, setFailed] = useState(false)
  const [limit, setLimit] = useState(8)
  useEffect(() => {
    const controller = new AbortController()
    const read = async () => {
      try {
        const response = await fetch('/api/match/pending-actions', { cache: 'no-store', signal: controller.signal })
        const body = response.ok ? await response.json() : null
        if (!body?.success || !Array.isArray(body.items)) throw new Error('操作记录不可用')
        if (!controller.signal.aborted) { setItems(body.items); setFailed(false) }
      } catch {
        if (!controller.signal.aborted) setFailed(true)
      }
    }
    void read()
    window.addEventListener('focus', read)
    return () => { controller.abort(); window.removeEventListener('focus', read) }
  }, [])
  const jobs = new Map(desk.data.jobs.map(job => [job.id, job]))
  const rows = (items ?? []).flatMap(row => {
    const job = jobs.get(`candidate-${row.platform}-${row.id}`)
    const linked = job?.source === row.platform && job.deliveryTrace?.day === row.day && job.deliveryTrace?.kind === row.kind
    if (linked && !pendingTrace(job, desk.data.manualActions ?? [])) return []
    return [{ ...row, linked: linked ? job : undefined }]
  })
  return failed ? <Message error>无法读取本机操作记录，收起后可重试。</Message> : !items ? <p>正在读取…</p> :
      rows.length ? <><ul className="ws-lines">{rows.slice(0, limit).map(row => <li key={row.id}>
        <div className="ws-row-main ws-break"><strong>{row.jobName} · {row.companyName}</strong>
          <p className="ws-muted">{row.day} · {row.linked ? '已转入，待本人核实' : '请核对来源后转入进度'}</p></div>
        {row.linked ? <Button type="button" size="sm" onClick={() => open(row.linked!.id)}>核实操作</Button>
          : <a className="text-primary" href={`/candidates?candidateId=${row.id}`}>查看该候选</a>}
      </li>)}</ul>{rows.length > limit && <Button type="button" variant="outline" onClick={() => setLimit(n => n + 8)}>再看 8 条</Button>}</>
      : <p className="ws-muted">没有尚需核对的带日期操作快照。旧版无日期的记录请在候选池查看。</p>
}
