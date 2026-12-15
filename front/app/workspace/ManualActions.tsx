'use client'

import { useEffect, useId, useRef, useState, type FormEvent } from 'react'
import { ClipboardCheck, Plus } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { reviewedSource } from '@/lib/resume-identity'
import {
  ACTION_CHANNELS, INTERVIEW_LIMITS, INTERVIEW_STATES, MANUAL_ACTION_KINDS, MANUAL_ACTION_RESULTS, MANUAL_DAILY_TOTAL_LABELS, MANUAL_RESUME_LABEL_LIMIT,
  addInterviewFromReply, isConfirmedManualApplication, manualActionKey, manualDaily, manualDailySummary, manualReviewQueue,
  resolveManualAction, saveManualAction, saveManualReply, setInterviewApplication,
  type InterviewDraft, type Job, type ManualAction, type ManualActionDraft, type Resume,
} from '@/lib/workspace'
import { InterviewForm, newInterviewDraft } from './InterviewFollowUp'
import { FeedbackCenter } from './FeedbackCenter'
import { AreaField, CopyButton, Dialog, Message, SelectField, TextField, errorText, type Desk } from './ui'

type ActionEditor = { mode: 'action'; existing?: ManualAction; initialKind?: ManualActionDraft['kind']
  kind?: ManualActionDraft['kind'] | ''; result?: ManualActionDraft['result'] | ''; versionId?: string; labelText?: string }
type Editor = ActionEditor
  | { mode: 'reply' | 'interview'; row: ManualAction }
  | { mode: 'new-interview'; row: ManualAction; draft: InterviewDraft }
const PAGE_SIZE = 8

export type ManualActionHandoff = { resumeLabel: string }

export function reviewedResumeChoices(resumes: readonly Resume[]) {
  return Object.fromEntries(resumes.filter(row => reviewedSource(row.id)).map(row => [row.id, row.name]))
}

export function ManualActionLog({ desk, job, handoff, dismissHandoff }: {
  desk: Desk; job: Job; handoff?: ManualActionHandoff; dismissHandoff: () => void;
}) {
  const [editor, setEditor] = useState<Editor>()
  const [feedback, setFeedback] = useState<{ text: string; error: boolean }>()
  const [limit, setLimit] = useState(PAGE_SIZE)
  const versionOptions = useId()
  const handoffTitle = useId()
  const records = (desk.data.manualActions ?? []).filter(row => row.jobId === job.id).sort((a, b) => b.day.localeCompare(a.day))
  const action = editor?.mode === 'action' ? editor : undefined
  const existing = action?.existing
  const replyingTo = editor?.mode === 'reply' ? editor.row : undefined
  const linkingTo = editor?.mode === 'interview' ? editor.row : undefined
  const initialKind = action?.initialKind
  const kind = action?.kind ?? existing?.kind ?? initialKind ?? ''
  const result = action?.result ?? existing?.result ?? ''
  const resumeLabel = action?.labelText ?? existing?.resumeLabel ?? ''
  const versionId = action?.versionId ?? existing?.resumeVersionId ?? ''
  const recordedId = existing?.resumeVersionId
  const versionChoices = reviewedResumeChoices(desk.data.resumes)
  const canBindVersion = kind === 'application' && result === 'confirmed' && (Object.keys(versionChoices).length > 0 || !!recordedId || !!versionId)
  if (recordedId && !Object.hasOwn(versionChoices, recordedId)) {
    versionChoices[recordedId] = `${existing.resumeLabel}（历史核对版）`
  }
  if (versionId && !Object.hasOwn(versionChoices, versionId)) {
    versionChoices[versionId] = '所选核对版已不在当前工作台'
  }
  const linkForm = useRef<HTMLFormElement>(null)
  const actionForm = useRef<HTMLFormElement>(null)
  const handoffHeading = useRef<HTMLHeadingElement>(null)
  const logHeading = useRef<HTMLHeadingElement>(null)
  const interviewTrigger = useRef<HTMLButtonElement | null>(null)
  const rounds = job.interviews ?? []
  const canCreateInterview = job.stage !== 'closed' && rounds.length < INTERVIEW_LIMITS.rounds
  const availableRounds = rounds.filter(round => !round.applicationKey)
  const replyLinked = replyingTo && rounds.some(round => round.applicationKey === manualActionKey(replyingTo))

  useEffect(() => {
    if (linkingTo) linkForm.current?.querySelector<HTMLElement>('select, [role="combobox"]')?.focus()
  }, [linkingTo])

  useEffect(() => {
    if (handoff) handoffHeading.current?.focus()
  }, [handoff])

  useEffect(() => {
    if (initialKind) actionForm.current?.querySelector<HTMLElement>('select[name="channel"], [role="combobox"][data-name="channel"]')?.focus()
  }, [initialKind])

  function begin(next: Editor) {
    setFeedback(undefined)
    setEditor(next)
  }

  function cancel() { setEditor(undefined); setFeedback(undefined) }

  function updateAction(fields: Partial<Pick<ActionEditor, 'kind' | 'result' | 'versionId' | 'labelText'>>) {
    setEditor(current => current?.mode === 'action' ? { ...current, ...fields } : current)
  }

  function useSuggestedResume() {
    const input = actionForm.current?.elements.namedItem('resumeLabel')
    if (handoff?.resumeLabel && input instanceof HTMLInputElement) {
      updateAction({ labelText: handoff.resumeLabel })
      input.focus()
    }
  }

  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const value = (key: string) => String(form.get(key) ?? '')
    const meta = existing?.replyOn ? { day: existing.day, channel: existing.channel, kind: existing.kind, result: existing.result } : {
      day: value('day'), channel: value('channel') as ManualActionDraft['channel'],
      kind: value('kind') as ManualActionDraft['kind'], result: value('result') as ManualActionDraft['result'],
    }
    const selectedId = value('resumeVersionId')
    const draft: ManualActionDraft = { ...meta, resumeLabel: value('resumeLabel'), ...(selectedId ? { resumeVersionId: selectedId } : {}) }
    try {
      desk.change(before => saveManualAction(before, job.id, draft, desk.today, existing ? manualActionKey(existing) : undefined, existing))
      setEditor(undefined)
      setFeedback({ text: '已保存人工操作记录。求职进度未改变。', error: false })
    } catch (cause) {
      setFeedback({ text: errorText(cause), error: true })
    }
  }

  function saveReply(event: FormEvent<HTMLFormElement>, row: ManualAction) {
    event.preventDefault()
    const replyOn = String(new FormData(event.currentTarget).get('replyOn') ?? '')
    try {
      desk.change(before => saveManualReply(before, row, replyOn, desk.today))
      setEditor(undefined)
      setFeedback({ text: replyOn ? '已保存回复日期。' : '已清除回复日期，原投递记录保留。', error: false })
    } catch (cause) {
      setFeedback({ text: errorText(cause), error: true })
    }
  }

  function linkInterview(event: FormEvent<HTMLFormElement>, row: ManualAction) {
    event.preventDefault()
    const roundId = String(new FormData(event.currentTarget).get('round') ?? '')
    try {
      desk.change(before => setInterviewApplication(before, job.id, roundId, manualActionKey(row)))
      setEditor(undefined)
      setFeedback({ text: '已关联已有面试轮次，原投递和面试安排未改变。', error: false })
    } catch (cause) {
      setFeedback({ text: errorText(cause), error: true })
    }
  }

  function finishNewInterview() {
    cancel()
    requestAnimationFrame(() => {
      if (interviewTrigger.current?.isConnected && !interviewTrigger.current.disabled) interviewTrigger.current.focus()
      else logHeading.current?.focus()
    })
  }

  function createInterview(row: ManualAction, draft: InterviewDraft) {
    desk.change(before => addInterviewFromReply(before, row, draft))
    finishNewInterview()
    setFeedback({ text: '已新增面试并关联这条投递。求职进度未改变。', error: false })
  }

  return <section className="ws-panel ws-stack" aria-label="人工操作留痕">
    <div className="ws-heading">
      <div><h3 ref={logHeading} tabIndex={-1}><ClipboardCheck size={18} aria-hidden="true" />人工操作留痕</h3>
        <p>在原渠道操作后再记；打开原站不记成功，记录也不等于平台回执。</p></div>
      <Button type="button" variant="outline" disabled={!!editor || !desk.today} onClick={() => begin({ mode: 'action' })}>
        <Plus aria-hidden="true" />记录实际操作
      </Button>
    </div>
    <FeedbackCenter key={job.id} desk={desk} job={job} />
    {handoff && <section className="ws-job ws-stack" aria-labelledby={handoffTitle}>
      <div className="ws-heading">
        <div>
          <h4 className="font-semibold" id={handoffTitle} ref={handoffHeading} tabIndex={-1}>回到工作台：登记原渠道结果</h4>
          <p>已请求打开原渠道，没有自动记录结果。实际操作后再登记；不确定是否发出，就选「待核实」。</p>
        </div>
        <Button type="button" variant="ghost" size="sm" onClick={dismissHandoff}>收起回站提示</Button>
      </div>
      <div className="ws-actions">
        <Button type="button" variant="outline" disabled={!!editor || !desk.today} onClick={() => begin({ mode: 'action', initialKind: 'greeting' })}>登记打招呼</Button>
        <Button type="button" variant="outline" disabled={!!editor || !desk.today} onClick={() => begin({ mode: 'action', initialKind: 'application' })}>登记投递</Button>
      </div>
    </section>}
    {feedback && <Message error={feedback.error}>{feedback.text}</Message>}
    {editor?.mode === 'action' && <form ref={actionForm} key={existing ? manualActionKey(existing) : 'new'} className="ws-job ws-stack"
      aria-label={existing ? '更正人工操作' : '新增人工操作'} onSubmit={save}>
      {existing?.replyOn ? <div>
        <strong>{reviewCaption(existing)}</strong>
        <p className="ws-muted">已有回复登记。要改日期、渠道、类型或结果，请先清除该条回复日期。</p>
      </div> : <div className="ws-form-grid">
        <TextField label="操作日期" type="date" name="day" required max={desk.today} defaultValue={existing?.day ?? desk.today} />
        <SelectField label="实际操作渠道" name="channel" required
          options={{ '': '请选择渠道', ...ACTION_CHANNELS }} defaultValue={existing?.channel ?? (job.source === 'manual' ? '' : job.source)} />
        <SelectField label="操作类型" name="kind" required
          options={{ '': '请选择类型', ...MANUAL_ACTION_KINDS }} value={kind}
          onChange={event => updateAction({ kind: event.target.value as ActionEditor['kind'] })} />
        <SelectField label="操作结果" name="result" required
          options={{ '': '请选择结果', ...MANUAL_ACTION_RESULTS }} value={result}
          onChange={event => updateAction({ result: event.target.value as ActionEditor['result'] })} />
      </div>}
      {canBindVersion && <div className="ws-stack">
        <SelectField label="关联实际投递的核对版（可选）" name="resumeVersionId" value={versionId}
          options={{ '': '不关联，可只填写名称', ...versionChoices }} onChange={event => updateAction({ versionId: event.target.value })} />
        <p className="ws-muted">只选当时确实发出的版本。打开渠道或准备附件不会自动关联。</p>
      </div>}
      {(!canBindVersion || !versionId) && <TextField label="当时使用的简历版本（可选）" name="resumeLabel" list={versionOptions}
        maxLength={MANUAL_RESUME_LABEL_LIMIT} value={resumeLabel} onChange={event => updateAction({ labelText: event.target.value })}
        tip="只填名称不会关联核对版，不保存简历原件、聊天内容或账号凭据。" />}
      {!existing && handoff?.resumeLabel && (!canBindVersion || !versionId) && <div className="ws-actions">
        <Button type="button" size="sm" variant="outline" onClick={useSuggestedResume}>填入本次所选版本</Button>
        <p className="ws-muted ws-break">本次在工作台选的是「{handoff.resumeLabel}」，确实使用了再填入。</p>
      </div>}
      <datalist id={versionOptions}>{desk.data.resumes.map(resume => <option key={resume.id} value={resume.name} />)}</datalist>
      <p className="ws-muted">同一岗位、同一天、同一渠道和同类操作只记一条。已经确认的记录，请在原记录点「更正」。</p>
      <div className="ws-actions">
        <Button type="submit">保存人工操作</Button>
        <Button type="button" variant="outline" onClick={cancel}>取消记录</Button>
      </div>
    </form>}
    {replyingTo && <form key={'reply:' + manualActionKey(replyingTo)} className="ws-job ws-stack"
      aria-label="登记投递回复" onSubmit={event => saveReply(event, replyingTo)}>
      <p>原投递：{reviewCaption(replyingTo)}</p>
      <TextField label="首次收到回复日期" name="replyOn" type="date" defaultValue={replyingTo.replyOn ?? ''}
        min={replyingTo.day} max={desk.today} required={!replyingTo.replyOn}
        tip={replyLinked ? '如需清除回复，须先在面试轮次解除关联。' : replyingTo.replyOn
          ? '改日期可更正；清空日期并保存可撤回，不影响原投递。' : '只记日期，不读取招聘平台或保存聊天正文。'} />
      <div className="ws-actions">
        <Button type="submit">保存回复记录</Button>
        <Button type="button" variant="outline" onClick={cancel}>取消登记回复</Button>
      </div>
    </form>}
    {linkingTo && <form ref={linkForm} className="ws-job ws-stack" aria-label="关联已有面试"
      onSubmit={event => linkInterview(event, linkingTo)}>
      <strong>{reviewCaption(linkingTo)} · 首次回复 {linkingTo.replyOn}</strong>
      <SelectField label="已有面试轮次" name="round" required defaultValue=""
        options={{ '': '请选择对应轮次', ...Object.fromEntries(availableRounds.map(round =>
          [round.id, [round.label, [round.date, round.time].filter(Boolean).join(' '), INTERVIEW_STATES[round.state]].join(' · ')])) }} />
      <p className="ws-muted">只有你确认是本次投递带来的邀约才关联。此操作不会新增面试或改动安排。</p>
      <div className="ws-actions">
        <Button type="submit" disabled={!availableRounds.length}>保存面试关联</Button>
        <Button type="button" variant="outline" onClick={cancel}>取消关联</Button>
      </div>
    </form>}
    {editor?.mode === 'new-interview' && <InterviewForm key={editor.draft.id} draft={editor.draft}
      sourceText={`原投递：${reviewCaption(editor.row)} · 首次回复 ${editor.row.replyOn}`}
      onSave={draft => createInterview(editor.row, draft)} onCancel={finishNewInterview} />}
    {!records.length && !editor && <p className="ws-muted">尚无人工操作记录。</p>}
    {records.length > 0 && <ul className="ws-lines">
      {records.slice(0, limit).map(row => {
        const key = manualActionKey(row)
        const linked = rounds.filter(round => round.applicationKey === key)
        return <li key={key}>
          <div className="ws-row-main min-w-0 break-words">
            <strong>{reviewCaption(row)}</strong>
            <p className="ws-muted">{MANUAL_ACTION_RESULTS[row.result]}{row.resumeLabel && ` · 简历：${row.resumeLabel}`}</p>
            {row.resumeVersionId && <p className="ws-muted">已关联实际提交的核对版</p>}
            {row.replyOn && <p className="ws-muted">首次收到回复：{row.replyOn}</p>}
            {linked.length > 0 && <p className="ws-muted">已关联面试：{linked.map(round => round.label).join('、')}</p>}
          </div>
          <div className="ws-actions">
            {row.replyOn && canCreateInterview && <Button type="button" size="sm" variant="outline" disabled={!!editor}
              aria-label={`新增并关联面试：${reviewCaption(row)}`} onClick={event => {
                interviewTrigger.current = event.currentTarget
                begin({ mode: 'new-interview', row, draft: newInterviewDraft(rounds.length) })
              }}>新增并关联面试</Button>}
            {!!row.replyOn && availableRounds.length > 0 && <Button type="button" size="sm" variant="outline" disabled={!!editor}
              aria-label={`关联面试：${reviewCaption(row)}`} onClick={() => begin({ mode: 'interview', row })}>关联面试</Button>}
            {isConfirmedManualApplication(row) && <Button type="button" size="sm" variant="outline" disabled={!!editor || !desk.today}
              aria-label={`${row.replyOn ? '更正回复' : '登记回复'}：${reviewCaption(row)}`}
              onClick={() => begin({ mode: 'reply', row })}>{row.replyOn ? '更正回复' : '登记回复'}</Button>}
            <Button type="button" size="sm" variant="outline" disabled={!!editor}
              aria-label={`更正操作：${row.day} ${ACTION_CHANNELS[row.channel]} ${MANUAL_ACTION_KINDS[row.kind]}`}
              onClick={() => begin({ mode: 'action', existing: row })}>更正</Button>
          </div>
        </li>
      })}
    </ul>}
    {records.length > limit && <div><Button type="button" variant="outline" onClick={() => setLimit(value => value + PAGE_SIZE)}>显示更多操作</Button></div>}
  </section>
}

function reviewCaption(row: ManualAction) {
  return `${row.day} · ${ACTION_CHANNELS[row.channel]} · ${MANUAL_ACTION_KINDS[row.kind]}`
}

function ManualReviewDialog({ desk, row, close }: { desk: Desk; row: ManualAction; close: () => void }) {
  const [error, setError] = useState('')

  function save(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const result = String(new FormData(event.currentTarget).get('result') ?? '')
    try {
      desk.change(before => resolveManualAction(before, manualActionKey(row), result, desk.today))
      close()
      desk.notify('核实结果已保存，岗位进度未改变。')
    } catch (cause) {
      setError(errorText(cause))
    }
  }

  return <Dialog title="更正待核实操作" subtitle="只更新这条留痕的结果，保留原操作日期、渠道和类型。" onClose={close}>
    <form className="ws-stack" onSubmit={save}>
      <div className="ws-document ws-break">
        <strong>{row.title} · {row.company}</strong>
        <p className="ws-muted">{reviewCaption(row)}</p>
        {row.resumeLabel && <p className="ws-muted">简历：{row.resumeLabel}</p>}
      </div>
      <SelectField label="核实结果" name="result" required defaultValue=""
        options={{ '': '请选择在原渠道核实的结果', confirmed: MANUAL_ACTION_RESULTS.confirmed, failed: MANUAL_ACTION_RESULTS.failed }} />
      {error && <Message error>{error}</Message>}
      <div className="ws-actions">
        <Button type="submit">保存核实结果</Button>
        <Button type="button" variant="outline" onClick={close}>取消核实</Button>
      </div>
    </form>
  </Dialog>
}

export function ManualReviewQueue({ desk, open }: { desk: Desk; open: (id: string) => void }) {
  const [selected, setSelected] = useState<ManualAction>()
  const [limit, setLimit] = useState(PAGE_SIZE)
  const rows = manualReviewQueue(desk.data.manualActions ?? [], desk.data.jobs)
  return <section className="ws-panel ws-stack" aria-label="待核实的人工操作">
    <div className="ws-heading">
      <div><h2><ClipboardCheck size={19} aria-hidden="true" />待核实的人工操作</h2>
        <p>最早的记录排在前面。点岗位名可查看详情，去原渠道确认后再更正结果。</p></div>
      <span className="ws-pill">{rows.length} 项</span>
    </div>
    {rows.length ? <ul className="ws-lines">{rows.slice(0, limit).map(row => <li key={manualActionKey(row)}>
      <div className="ws-row-main min-w-0 break-words">
        <button className="ws-title-button" type="button" onClick={() => open(row.jobId)}>{row.title} · {row.company}</button>
        <p className="ws-muted">{reviewCaption(row)}</p>
      </div>
      <Button type="button" size="sm" variant="outline"
        aria-label={`去核实：${row.title} · ${row.company} · ${reviewCaption(row)}`}
        onClick={() => setSelected(row)}>去核实</Button>
    </li>)}</ul> : <p className="ws-muted">没有待核实的人工操作。</p>}
    {rows.length > limit &&
      <div><Button type="button" variant="outline" onClick={() => setLimit(value => value + PAGE_SIZE)}>显示更多待核实操作</Button></div>}
    {selected && <ManualReviewDialog desk={desk} row={selected} close={() => setSelected(undefined)} />}
  </section>
}

export function ManualActionTotals({ total, label }: { total: ReturnType<typeof manualDaily>['total']; label: string }) {
  return <dl className="grid grid-cols-2 gap-2 sm:grid-cols-4" aria-label={label}>
    {(Object.keys(MANUAL_DAILY_TOTAL_LABELS) as (keyof typeof MANUAL_DAILY_TOTAL_LABELS)[]).map(key => <div key={key} className="ws-job min-w-0">
      <dt className="ws-muted break-words">{MANUAL_DAILY_TOTAL_LABELS[key]}</dt><dd className="text-xl font-semibold">{total[key]}</dd>
    </div>)}
  </dl>
}

export function ManualChannelCounts({ channels }: { channels: ReturnType<typeof manualDaily>['channels'] }) {
  return <ul className="ws-lines">{channels.map(summary => <li key={summary.channel}>
    <strong>{ACTION_CHANNELS[summary.channel]}</strong>
    <div className="ws-actions">
      <span className="ws-pill">确认打招呼 {summary.greetings}</span>
      <span className="ws-pill">确认投递 {summary.applications}</span>
      <span className="ws-pill">未成功 {summary.failed}</span>
      <span className="ws-pill">待核实 {summary.review}</span>
    </div>
  </li>)}</ul>
}

export function ManualDailyReport({ desk, open }: { desk: Desk; open: (id: string) => void }) {
  const [chosenDay, setChosenDay] = useState('')
  const [limit, setLimit] = useState(PAGE_SIZE)
  const selectedDay = chosenDay || desk.today
  const report = manualDaily(desk.data.manualActions ?? [], selectedDay)
  const summaryText = manualDailySummary(selectedDay, report)
  const jobs = new Map(desk.data.jobs.map(job => [job.id, job]))
  return <section className="ws-panel ws-stack" aria-label="人工操作日报">
    <div className="ws-heading">
      <div><h2><ClipboardCheck size={19} aria-hidden="true" />人工操作日报</h2>
        <p>只统计你在岗位详情登记的操作。打开原站、历史导入和本机试跑不计入。</p></div>
      <TextField label="人工日报日期" type="date" max={desk.today} value={selectedDay}
        onChange={event => { setChosenDay(event.target.value); setLimit(PAGE_SIZE) }} />
    </div>
    <ManualActionTotals total={report.total} label="人工操作合计" />
    {summaryText && <details className="ws-disclosure">
      <summary>预览摘要</summary>
      <AreaField label="日报摘要文本" value={summaryText} readOnly rows={Math.max(4, report.channels.length + 2)}
        tip="只含选定日期、渠道和各状态数量。也可选中文字手动复制；工作台不会发送消息。" />
      <CopyButton key={summaryText} text={summaryText} label="复制摘要" notify={desk.notify} />
    </details>}
    {!report.rows.length ? <p className="ws-muted">这天没有人工操作记录。可从岗位详情记录在原渠道完成的操作。</p> : <>
      <div><h3>按渠道汇总</h3><ManualChannelCounts channels={report.channels} /></div>
      <div className="ws-stack"><h3>操作明细与下一步</h3>
        <ul className="ws-lines">{report.rows.slice(0, limit).map(row => {
          const job = jobs.get(row.jobId)
          const followUp = !job ? '岗位已移除，操作历史仍保留。' : job.stage === 'closed' ? '岗位已归档。'
            : job.followUp ? `下一次跟进：${job.followUp}` : '尚未设置跟进日期。'
          return <li key={manualActionKey(row)}>
            <div className="ws-row-main min-w-0 break-words">
              <strong>{row.title} · {row.company}</strong>
              <p className="ws-muted">{ACTION_CHANNELS[row.channel]} · {MANUAL_ACTION_KINDS[row.kind]} · {MANUAL_ACTION_RESULTS[row.result]}</p>
              {row.resumeLabel && <p className="ws-muted">简历：{row.resumeLabel}</p>}
              <p className="ws-muted">{followUp}</p>
            </div>
            {job && <Button type="button" size="sm" variant="outline" onClick={() => open(job.id)}>查看岗位</Button>}
          </li>
        })}</ul>
        {report.rows.length > limit &&
          <div><Button type="button" variant="outline" onClick={() => setLimit(value => value + PAGE_SIZE)}>显示更多明细</Button></div>}
      </div>
    </>}
  </section>
}
