'use client'

import { useEffect, useRef, useState, type FormEvent } from 'react'
import { CalendarClock, Plus, Sparkles } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { parseInterviewInvite } from '@/lib/interview-parser'
import { ACTION_CHANNELS, INTERVIEW_LIMITS, INTERVIEW_STATES, manualActionKey, saveInterview, setInterviewApplication,
  type InterviewDraft, type InterviewRound, type InterviewState, type InterviewTask, type Job, type interviewAgenda } from '@/lib/workspace'
import { AreaField, Message, SelectField, TextField, errorText, todayName, uuid, type Desk } from './ui'
import { StoryEditor } from './InterviewStories'

const appointment = ({ date, time }: { date: string; time: string }) => time ? `${date} ${time}` : date

export function newInterviewDraft(count: number, date = ''): InterviewDraft {
  return { id: uuid(), label: `第 ${count + 1} 轮`, date, time: '', state: 'scheduled', result: '', nextStep: '', followUp: '' }
}

export function InterviewForm({ draft, sourceText, onSave, onCancel }: {
  draft: InterviewDraft; sourceText?: string; onSave: (row: InterviewDraft) => void; onCancel: () => void;
}) {
  const ref = useRef<HTMLFormElement>(null)
  const [error, setError] = useState('')
  useEffect(() => { ref.current?.querySelector<HTMLInputElement>('input[name="label"]')?.focus() }, [])

  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const value = (field: string) => String(form.get(field) ?? '')
    try {
      onSave({ id: draft.id, label: value('label'), date: value('date'), time: value('time'),
        state: value('state') as InterviewState, result: value('result'), nextStep: value('nextStep'), followUp: value('followUp') })
    } catch (cause) {
      setError(errorText(cause))
    }
  }

  return <form ref={ref} className="ws-job ws-stack" onSubmit={save} aria-label={sourceText ? '新增并关联面试' : '编辑面试记录'}>
    {sourceText && <div><strong className="ws-break">{sourceText}</strong>
      <p className="ws-muted">只登记你实际收到的面试安排，保存后会关联原投递。</p></div>}
    {error && <Message error>{error}</Message>}
    <div className="ws-form-grid">
      <TextField label="轮次名称" name="label" required maxLength={INTERVIEW_LIMITS.label} defaultValue={draft.label} />
      <SelectField label="本轮状态" name="state" options={INTERVIEW_STATES} defaultValue={draft.state} />
      <TextField label="面试日期" type="date" name="date" required defaultValue={draft.date} />
      <TextField label="面试时间" type="time" name="time" tip="按本机时间填写；不确定可留空。" defaultValue={draft.time} />
      <TextField label="本轮回访日期" type="date" name="followUp" defaultValue={draft.followUp} />
      <TextField label="面试下一步" name="nextStep" maxLength={INTERVIEW_LIMITS.nextStep} defaultValue={draft.nextStep} />
    </div>
    <AreaField label="面试结果和要点" name="result" maxLength={INTERVIEW_LIMITS.result} rows={3} defaultValue={draft.result} />
    <div className="ws-actions">
      <Button type="submit">保存面试记录</Button>
      <Button type="button" variant="outline" onClick={onCancel}>取消编辑</Button>
    </div>
  </form>
}

export function InterviewRounds({ job, desk }: { job: Job; desk: Desk }) {
  const [edit, setEdit] = useState<InterviewDraft>()
  const [error, setError] = useState('')
  const [saved, setSaved] = useState(false)
  const [inviteText, setInviteText] = useState('')
  const [parseHint, setParseHint] = useState('')
  const rounds = job.interviews ?? []
  const applications = new Map((desk.data.manualActions ?? []).filter(row => row.jobId === job.id && row.replyOn)
    .map(row => [manualActionKey(row), row]))

  function begin(row: InterviewDraft) {
    setEdit(row)
    setError('')
    setSaved(false)
  }

  function parseInviteIntoForm() {
    const parsed = parseInterviewInvite(inviteText, desk.today)
    if (parsed.matchedFields === 0) {
      setParseHint('未识别到明确的日期、时间或轮次。可直接点上方「新增面试记录」手动填写。')
      return
    }
    const draft = newInterviewDraft(rounds.length, parsed.date || desk.today)
    draft.time = parsed.time
    if (parsed.label) draft.label = parsed.label
    if (parsed.nextStep) draft.nextStep = parsed.nextStep
    setParseHint(`已识别 ${parsed.matchedFields} 项信息并预填下方表单，请核对后保存。`)
    setInviteText('')
    begin(draft)
  }

  function save(row: InterviewDraft) {
    desk.change(before => {
      if (!before.jobs.some(entry => entry.id === job.id)) throw new Error('这条岗位记录已被移除。')
      return { ...before, jobs: before.jobs.map(entry => entry.id === job.id ? saveInterview(entry, row) : entry) }
    })
    setSaved(true)
    setError('')
    setEdit(undefined)
  }

  function unlink(round: InterviewRound) {
    try {
      desk.change(before => setInterviewApplication(before, job.id, round.id, '', round.applicationKey))
      setError('')
      desk.notify('已解除关联，原投递、回复和面试均保留。')
    } catch (cause) {
      setError(errorText(cause))
    }
  }

  return <section className="ws-panel ws-stack" aria-label="面试轮次">
    <div className="ws-heading">
      <div><h3><CalendarClock size={18} aria-hidden="true" />面试轮次</h3>
        <p>记录实际安排、结果和下一步；不会改写岗位备注或投递状态。</p></div>
      <Button type="button" variant="outline" disabled={!!edit || rounds.length >= INTERVIEW_LIMITS.rounds}
        onClick={() => begin(newInterviewDraft(rounds.length, desk.today))}><Plus aria-hidden="true" />新增面试记录</Button>
    </div>
    {saved && <Message>面试记录已保存。</Message>}
    {error && <Message error>{error}</Message>}
    {parseHint && <Message>{parseHint}</Message>}
    {!edit && rounds.length < INTERVIEW_LIMITS.rounds && (
      <details className="ws-disclosure">
        <summary><Sparkles size={14} className="mr-1 inline-block" aria-hidden="true" />粘贴 HR 约面消息一键解析（0 Token）</summary>
        <div className="ws-stack">
          <textarea
            rows={2}
            value={inviteText}
            onChange={e => setInviteText(e.target.value)}
            placeholder="例如：您好，约明天下午 2 点半技术一面，腾讯会议号 123-456-789"
            className="ws-control min-h-[4rem] w-full py-2 text-xs"
            aria-label="HR 约面消息原文"
          />
          <div className="ws-actions">
            <Button type="button" size="sm" variant="outline" disabled={!inviteText.trim()} onClick={parseInviteIntoForm}>
              解析并预填表单
            </Button>
            <span className="ws-muted text-xs">纯本机正则解析，不会自动保存，预填后由你核对确认。</span>
          </div>
        </div>
      </details>
    )}
    {edit && <InterviewForm key={edit.id} draft={edit} onSave={save} onCancel={() => { setEdit(undefined); setError('') }} />}
    {!rounds.length && !edit && <p className="ws-muted">暂无面试记录。收到通知后，可以先记一条。</p>}
    {rounds.length > 0 && <ul className="ws-stack">
      {rounds.map(round => {
        const source = round.applicationKey ? applications.get(round.applicationKey) : undefined
        return <li className="ws-job ws-stack min-w-0 break-words" key={round.id}>
          <div className="ws-heading">
            <div><strong>{round.label}</strong><p className="ws-muted">{appointment(round)} · {INTERVIEW_STATES[round.state]}</p></div>
            <Button type="button" size="sm" variant="outline" disabled={!!edit}
              aria-label={`编辑面试：${round.label}`} onClick={() => begin(round)}>编辑本轮</Button>
          </div>
          {source && <div className="ws-heading">
            <p>关联投递：{source.day} · {ACTION_CHANNELS[source.channel]} · 首次回复 {source.replyOn}</p>
            <Button type="button" size="sm" variant="outline" disabled={!!edit}
              aria-label={`解除投递关联：${round.label}`} onClick={() => unlink(round)}>解除关联</Button>
          </div>}
          {round.result && <p className="whitespace-pre-wrap">{round.result}</p>}
          {round.nextStep && <p>下一步：{round.nextStep}</p>}
          {round.followUp && <p className="ws-muted">回访日期：{round.followUp}</p>}
          {round.reschedules.length > 0 && <details className="ws-disclosure">
            <summary>改期历史 · {round.reschedules.length} 次</summary>
            <p className="ws-muted">原安排：{round.reschedules.map(appointment).join(' → ')}</p>
          </details>}
          <StoryEditor desk={desk} jobId={job.id} round={round} />
        </li>
      })}
    </ul>}
  </section>
}

export function InterviewReminders({ agenda, today, open }: {
  agenda: ReturnType<typeof interviewAgenda>; today: string; open?: (jobId: string) => void
}) {
  const groups: { key: string; title: string; entries: InterviewTask[]; dateHint: (task: InterviewTask) => string }[] = [
    { key: 'upcoming', title: '近期面试', entries: agenda.upcoming, dateHint: ({ round }) => appointment(round) },
    { key: 'awaiting', title: '待回复', entries: agenda.awaiting,
      dateHint: ({ round }) => round.followUp ? todayName(round.followUp, today) : '未设回访日期' },
    { key: 'overdue', title: '已过期的面试安排', entries: agenda.overdue,
      dateHint: ({ round }) => `需更新 · ${appointment(round)}` },
  ]
  if (!groups.some(group => group.entries.length > 0)) return null
  return <section className="ws-panel ws-stack" aria-label="面试与回复提醒">
    <div><h3><CalendarClock size={18} aria-hidden="true" />面试与回复</h3>
      <p className="ws-muted">按本机日期提示，只显示在工作台。</p></div>
    <div className="ws-job-grid">
      {groups.filter(group => group.entries.length > 0).map(group => <div className="ws-job ws-stack min-w-0" key={group.key}>
        <h3>{group.title} <span className="ws-pill">{group.entries.length} 项</span></h3>
        <ul className="ws-stack">{group.entries.slice(0, 4).map(task => <li key={`${task.job.id}/${task.round.id}`} className="break-words">
          {open ? <button type="button" className="ws-title-button" onClick={() => open(task.job.id)}>
            {task.job.title} · {task.round.label}
          </button> : <strong>{task.job.title} · {task.round.label}</strong>}
          <p className="ws-muted">{task.job.company} · {group.dateHint(task)}</p>
        </li>)}</ul>
        {group.entries.length > 4 && <p className="ws-muted">其余记录可从相应岗位详情查看。</p>}
      </div>)}
    </div>
  </section>
}
