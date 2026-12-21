'use client'

import { useRef, useState, type FormEvent } from 'react'
import Link from 'next/link'
import { ArrowUpRight, CalendarClock } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { ACTION_CHANNELS, attributeManualResumeVersion, manualActionKey, manualWeeklyReview, type Job, type ManualAction, type ResumeVersionOutcomes } from '@/lib/workspace'
import { ManualActionTotals, ManualChannelCounts, reviewedResumeChoices } from './ManualActions'
import { jobAdviceHref } from './navigation'
import { OutcomeReview } from './FeedbackCenter'
import { Dialog, Message, SelectField, errorText, todayName, type Desk } from './ui'

const PAGE_SIZE = 8

function AttributionDialog({ desk, row, choices, close }: {
  desk: Desk; row: ManualAction; choices: Readonly<Record<string, string>>; close: () => void
}) {
  const [versionId, setVersionId] = useState('')
  const [error, setError] = useState('')
  const hasChoices = Object.keys(choices).length > 0
  const available = Object.hasOwn(choices, versionId)

  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    try {
      desk.change(before => attributeManualResumeVersion(before, row, versionId, desk.today))
      close()
      desk.notify('已补记实际投递版本。原投递结果、回复和面试未改变。')
    } catch (cause) {
      setError(errorText(cause))
    }
  }

  return <Dialog title="补记实际投递版本" subtitle="只改这条投递的版本，不重新投递。记不清实际用的是哪版，可以取消。" onClose={close}>
    <form className="ws-stack" onSubmit={save}>
      <div className="ws-document ws-break">
        <strong>{row.title} · {row.company}</strong>
        <p className="ws-muted">投递：{row.day} · {ACTION_CHANNELS[row.channel]}</p>
        {row.resumeLabel && <p className="ws-muted">原留痕名称：{row.resumeLabel}</p>}
      </div>
      {hasChoices ? <SelectField label="实际提交的核对版" name="version" required value={available ? versionId : ''}
        options={{ '': '请选择当时确实提交的版本', ...choices }} onChange={event => { setVersionId(event.target.value); setError('') }} />
        : <p className="ws-muted">当前没有可选核对版。可先在「简历材料」加入核对版。</p>}
      {hasChoices && versionId && !available && <Message error>选中的核对版已不在工作台，请重新选择。</Message>}
      {error && <Message error>{error}</Message>}
      <div className="ws-actions">
        <Button type="submit" disabled={!available}>保存版本关联</Button>
        <Button type="button" variant="outline" onClick={close}>取消补记</Button>
      </div>
    </form>
  </Dialog>
}

function VersionOutcomeCard({ entry, available, jobs, open }: {
  entry: ResumeVersionOutcomes; available: boolean; jobs: ReadonlyMap<string, Job>; open: (id: string) => void
}) {
  const [limit, setLimit] = useState(PAGE_SIZE)
  return <li className="ws-job ws-stack min-w-0">
    <strong className="ws-break">{entry.label}</strong>
    {!available && <p className="ws-muted">历史核对版：当前工作台没有这份版本，投递记录仍保留。</p>}
    <div className="ws-actions">
      <span className="ws-pill">本人确认投递 {entry.applications.length}</span>
      <span className="ws-pill">已登记回复 {entry.replyCount}</span>
      <span className="ws-pill">有未取消面试 {entry.interviewCount}</span>
    </div>
    <details className="ws-disclosure">
      <summary>查看投递明细</summary>
      <ul className="ws-lines" aria-label="这版对应的投递">
        {entry.applications.slice(0, limit).map(({ row, replied, interviewed }) => {
          const job = jobs.get(row.jobId)
          return <li key={manualActionKey(row)}>
            <div className="ws-row-main min-w-0 break-words">
              <strong>{row.title} · {row.company}</strong>
              <p className="ws-muted">投递：{row.day} · {ACTION_CHANNELS[row.channel]}</p>
              <p className="ws-muted">{replied ? `首次回复：${row.replyOn}` : '尚无已登记回复'} · {interviewed ? '已关联未取消面试' : '无未取消的关联面试'}</p>
            </div>
            {job ? <div className="ws-actions">
              <Button type="button" size="sm" variant="outline" onClick={() => open(job.id)}>查看岗位</Button>
              {available && job.stage !== 'closed' && <Button asChild size="sm" variant="outline">
                <Link href={jobAdviceHref(job.id, entry.versionId)} target="_blank" rel="noopener noreferrer" prefetch={false}
                  aria-label={`用投递版对照岗位：${row.title} · ${row.company} · ${row.day} · ${ACTION_CHANNELS[row.channel]}`}>
                  用投递版对照岗位<ArrowUpRight aria-hidden="true" />
                </Link>
              </Button>}
            </div> : <p className="ws-muted">岗位已移除</p>}
          </li>
        })}
      </ul>
      {entry.applications.length > limit && <Button type="button" variant="outline" size="sm"
        onClick={() => setLimit(value => value + PAGE_SIZE)}>显示更多投递</Button>}
    </details>
  </li>
}

export function ManualWeeklyReview({ desk, open }: { desk: Desk; open: (id: string) => void }) {
  const [limit, setLimit] = useState(PAGE_SIZE)
  const [replyLimit, setReplyLimit] = useState(PAGE_SIZE)
  const [versionLimit, setVersionLimit] = useState(PAGE_SIZE)
  const [unlinkedLimit, setUnlinkedLimit] = useState(PAGE_SIZE)
  const [attribution, setAttribution] = useState<ManualAction>()
  const heading = useRef<HTMLHeadingElement>(null)
  const versionSummary = useRef<HTMLElement>(null)
  const unlinkedSummary = useRef<HTMLElement>(null)
  const attributionTrigger = useRef<HTMLButtonElement>(null)
  const review = manualWeeklyReview(desk.data.manualActions ?? [], desk.data.jobs, desk.today)
  if (!review) return null
  const jobs = new Map(desk.data.jobs.map(job => [job.id, job]))
  const choices = reviewedResumeChoices(desk.data.resumes)
  const hasChoices = Object.keys(choices).length > 0
  const unlinked = review.resumeOutcomes.unlinked

  function closeAttribution() {
    const trigger = attributionTrigger.current
    setAttribution(undefined)
    requestAnimationFrame(() => {
      if (trigger?.isConnected) trigger.focus()
      else (unlinkedSummary.current ?? versionSummary.current ?? heading.current)?.focus()
    })
  }

  return <section className="ws-panel ws-stack" aria-label="近 7 天求职复盘">
    <div className="ws-heading">
      <div><h2 ref={heading} tabIndex={-1}><CalendarClock size={19} aria-hidden="true" />近 7 天求职复盘</h2>
        <p>{review.start} 至 {desk.today}（含今天）</p></div>
    </div>
    <p className="ws-muted">这里统计本人登记的操作次数；同一岗位不同渠道分开计次，不代表招聘方回复。</p>
    <ManualActionTotals total={review.total} label="近 7 天人工操作合计" />
    <OutcomeReview desk={desk} open={open} />
    {review.channels.length ? <details className="ws-disclosure">
      <summary>按渠道查看</summary>
      <ManualChannelCounts channels={review.channels} />
    </details> : <p className="ws-muted">近 7 天没有人工操作记录。</p>}
    {review.total.applications > 0 && <details className="ws-disclosure">
      <summary ref={versionSummary}>按核对版回看本期投递</summary>
      <p className="ws-muted">只看近 7 天发出的本人确认投递。回复和面试按截至今天的登记统计；同一次投递的多轮面试只计一次，这不是回复率。</p>
      {unlinked.length > 0 && <details className="ws-disclosure">
        <summary ref={unlinkedSummary}>未关联核对版 · {unlinked.length} 条</summary>
        <p className="ws-muted">只填写名称不算关联。确定当时用的是哪一版再补记，记不清可以跳过。</p>
        {!hasChoices && <p className="ws-muted">工作台还没有可选的核对版，可在「简历材料」加入。</p>}
        <ul className="ws-lines" aria-label="本期未关联核对版的投递">
          {unlinked.slice(0, unlinkedLimit).map(row => {
            const job = jobs.get(row.jobId)
            const title = `${row.title} · ${row.company}`
            const sent = `${row.day} · ${ACTION_CHANNELS[row.channel]}`
            return <li key={manualActionKey(row)}>
              <div className="ws-row-main ws-break">
                {job ? <button type="button" className="ws-title-button" aria-label={`查看岗位：${title}`} onClick={() => open(row.jobId)}>{title}</button>
                  : <strong>{title}</strong>}
                <p className="ws-muted">投递：{sent}</p>
                {row.resumeLabel && <p className="ws-muted">原留痕名称：{row.resumeLabel}</p>}
              </div>
              {!job ? <p className="ws-muted">岗位已移除，保留投递历史。</p>
                : hasChoices && <Button type="button" variant="outline" size="sm" aria-label={`补记版本：${title} · ${sent}`}
                  onClick={event => { attributionTrigger.current = event.currentTarget; setAttribution(row) }}>补记版本</Button>}
            </li>
          })}
        </ul>
        {unlinked.length > unlinkedLimit && <Button type="button" variant="outline" size="sm"
          onClick={() => setUnlinkedLimit(value => value + PAGE_SIZE)}>显示更多未关联投递</Button>}
      </details>}
      {review.resumeOutcomes.versions.length ? <ul className="ws-stack" aria-label="本期核对版结果">
        {review.resumeOutcomes.versions.slice(0, versionLimit).map(entry => <VersionOutcomeCard key={entry.versionId}
          entry={entry} available={Object.hasOwn(choices, entry.versionId)} jobs={jobs} open={open} />)}
      </ul> : <p className="ws-muted">本期还没有明确关联核对版的投递。</p>}
      {review.resumeOutcomes.versions.length > versionLimit && <Button type="button" variant="outline"
        onClick={() => setVersionLimit(value => value + PAGE_SIZE)}>显示更多版本</Button>}
    </details>}
    <details className="ws-disclosure">
      <summary>本期收到的回复 · {review.replies.length} 条</summary>
      <p className="ws-muted">按本人登记的首次收到日期计数，可来自更早的投递。没登记不代表没人回复，这也不是回复率。</p>
      {review.replies.length ? <ul className="ws-lines" aria-label="本期收到的回复">
        {review.replies.slice(0, replyLimit).map(row => {
          const key = manualActionKey(row)
          const job = jobs.get(row.jobId)
          const linked = job?.interviews?.filter(round => round.applicationKey === key) ?? []
          return <li key={key}>
            <div className="ws-row-main min-w-0 break-words">
              <strong>{row.title} · {row.company}</strong>
              <p className="ws-muted">首次回复：{row.replyOn} · {ACTION_CHANNELS[row.channel]} · 原投递：{row.day}</p>
              {linked.length > 0 && <p className="ws-muted">已关联面试：{linked.map(round => round.label).join('、')}</p>}
            </div>
            {job && <Button type="button" size="sm" variant="outline" onClick={() => open(job.id)}>查看岗位</Button>}
          </li>
        })}
      </ul> : <p className="ws-muted">本期没有登记的回复。</p>}
      {review.replies.length > replyLimit &&
        <Button type="button" variant="outline" onClick={() => setReplyLimit(value => value + PAGE_SIZE)}>显示更多回复</Button>}
    </details>
    <div className="ws-stack">
      <div className="ws-heading">
        <div><h3>建议跟进的岗位</h3>
          <p>仅看本人确认投递的岗位，每个岗位只列一次。已到期的优先，没安排的可先设置日期。</p></div>
        <span className="ws-pill">{review.followUps.length} 项</span>
      </div>
      {review.followUps.length ? <ul className="ws-lines" aria-label="建议跟进的岗位">
        {review.followUps.slice(0, limit).map(({ job, day, channels }) => <li key={job.id}>
          <div className="ws-row-main min-w-0 break-words">
            <strong>{job.title} · {job.company}</strong>
            <p className="ws-muted">最近确认投递：{day} · {channels.map(channel => ACTION_CHANNELS[channel]).join('、')}</p>
          </div>
          <div className="ws-actions">
            <span className={job.followUp ? 'ws-pill ws-pill-warm' : 'ws-pill'}>
              {job.followUp ? `跟进：${todayName(job.followUp, desk.today)}` : '未设跟进日期'}
            </span>
            <Button type="button" size="sm" variant="outline" aria-label={`查看跟进：${job.title} · ${job.company}`}
              onClick={() => open(job.id)}>查看跟进</Button>
          </div>
        </li>)}
      </ul> : <p className="ws-muted">近 7 天没有到期或尚未安排跟进的已确认投递。</p>}
      {review.followUps.length > limit &&
        <div><Button type="button" variant="outline" onClick={() => setLimit(value => value + PAGE_SIZE)}>显示更多跟进</Button></div>}
    </div>
    {attribution && <AttributionDialog desk={desk} row={attribution} choices={choices} close={closeAttribution} />}
  </section>
}
