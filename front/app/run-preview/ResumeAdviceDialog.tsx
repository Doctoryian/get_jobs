'use client'

import { useRef, useState } from 'react'
import { AreaField, Checkbox, Dialog, Message, SelectField, TextField, errorText } from '@/app/workspace/ui'
import { Button } from '@/components/ui/button'
import type { Job } from '@/lib/workspace'
import { movementDetails } from '@/lib/resume-attachment'

export type ConfirmedReference = { sourceId: string; versionId: string; label: string; createdAt: number }
type TargetJob = Pick<Job, 'id' | 'title' | 'company' | 'skills' | 'description'>
type Input = { sourceId: string; versionId: string; requirements: string }
type Change = { field: 'skills' | 'evidence'; before: string; after: string }
type Clue = { field: keyof typeof fieldLabel; excerpt: string }
type Proposal = {
  mode: string; saveId: string; comparisons: { requirement: string; evidence: Clue[] }[]; changes: Change[]; omitted: number
}
type Saved = { mode: string; version: ConfirmedReference }
export type ResumeAdviceSubmit = <T extends { mode: string }>(path: string, payload: unknown) => Promise<T>
const fieldLabel = { skills: '技能', evidence: '项目证据', experience: '工作经历', summary: '个人简介', education: '教育经历' } as const
const REQUIREMENT_LIMIT = 4000

function jobWording(job: TargetJob | undefined) {
  return job ? [job.skills, job.description].filter(Boolean).join('\n').slice(0, REQUIREMENT_LIMIT) : ''
}

function versionName(job: TargetJob | undefined) {
  return job ? `${job.title.slice(0, 50)} · 岗位版` : '岗位版'
}

export function ResumeAdviceDialog({ base, jobs, submit, onClose, onSaved, onUse, useLabel = '选用新版准备下一轮' }: {
  base: ConfirmedReference; jobs: TargetJob[]; submit: ResumeAdviceSubmit; onClose: () => void
  onSaved: (version: ConfirmedReference) => void; onUse: (version: ConfirmedReference, jobId: string) => void | Promise<void>
  useLabel?: string
}) {
  const [jobId, setJobId] = useState(jobs[0]?.id ?? '')
  const [requirements, setRequirements] = useState(() => jobWording(jobs[0]))
  const [label, setLabel] = useState(() => versionName(jobs[0]))
  const [review, setReview] = useState<{ input: Input; proposal: Proposal }>()
  const [chosen, setChosen] = useState<Change['field'][]>([])
  const [confirmed, setConfirmed] = useState(false)
  const [saved, setSaved] = useState<ConfirmedReference>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState<'preview' | 'save' | 'use'>()
  const pending = useRef(false)

  function changeWording(value: string) {
    setRequirements(value)
    setReview(undefined)
    setChosen([])
    setConfirmed(false)
    setError('')
  }

  async function generate() {
    if (pending.current || !requirements.trim()) return
    pending.current = true
    setBusy('preview')
    setError('')
    setReview(undefined)
    setChosen([])
    setConfirmed(false)
    const input = { sourceId: base.sourceId, versionId: base.versionId, requirements }
    try {
      const proposal = await submit<Proposal>('/resume-advice/preview', input)
      if (proposal.changes.some(change => !movementDetails(change.field, change.before, change.after).length)) {
        throw new Error('无法把调整后的内容逐项对应到底稿，未采用本次建议。')
      }
      setReview({ input, proposal })
    } catch (cause) {
      setError(errorText(cause))
    } finally {
      pending.current = false
      setBusy(undefined)
    }
  }

  async function keepVersion() {
    if (pending.current || !review || !confirmed || !chosen.length || !label.trim()) return
    pending.current = true
    setBusy('save')
    setError('')
    try {
      const result = await submit<Saved>('/resume-advice/versions', {
        input: review.input, saveId: review.proposal.saveId, label, confirmed,
        changes: review.proposal.changes.filter(change => chosen.includes(change.field)),
      })
      setSaved(result.version)
      onSaved(result.version)
    } catch (cause) {
      setError(errorText(cause))
    } finally {
      pending.current = false
      setBusy(undefined)
    }
  }

  async function applySaved() {
    if (pending.current || !saved) return
    pending.current = true
    setBusy('use')
    setError('')
    try {
      await onUse(saved, jobId)
    } catch (cause) {
      setError(errorText(cause))
    } finally {
      pending.current = false
      setBusy(undefined)
    }
  }

  return <Dialog title="按岗位调整简历" subtitle="只核对本机已确认版本。建议可以调整顺序，不会新增经历、证书或成绩。"
    wide onClose={onClose}>
    <div className="ws-stack">
      {error && <Message error>{error}</Message>}
      {saved ? <section className="ws-panel ws-stack">
        <Message>已另存「{saved.label}」。原版本和原文件不变，尚未开始新的试跑。</Message>
        <div className="ws-actions">
          <Button type="button" disabled={!!busy} onClick={() => void applySaved()}>{busy === 'use' ? '正在选用…' : useLabel}</Button>
          <Button type="button" variant="outline" onClick={onClose}>稍后使用</Button>
        </div>
      </section> : <>
        <section className="ws-panel ws-stack">
          <div><h3>1. 对照这份岗位要求</h3><p className="ws-muted break-words">底稿：{base.label}</p></div>
          <SelectField label="目标岗位" value={jobId} disabled={!!busy}
            options={Object.fromEntries(jobs.map(job => [job.id, `${job.title} · ${job.company}`]))}
            onChange={event => {
              const next = jobs.find(job => job.id === event.target.value)
              setJobId(event.target.value)
              setLabel(versionName(next))
              changeWording(jobWording(next))
            }} />
          <AreaField label="岗位要求" tip="从已收录岗位带入；可删掉与岗位无关的部分，建议每行一条。"
            rows={5} value={requirements} maxLength={REQUIREMENT_LIMIT} disabled={!!busy}
            onChange={event => changeWording(event.target.value)} />
          <div><Button type="button" disabled={!!busy || !requirements.trim()} onClick={() => void generate()}>
            {busy === 'preview' ? '正在本机对照…' : '查看本机对照'}
          </Button></div>
        </section>
        {review && <>
          <section className="ws-panel ws-stack">
            <div><h3>2. 核对简历里有哪些原文线索</h3>
              <p className="ws-muted">这里只对照文字，不判断你是否满足年限、证书或录用条件。</p></div>
            {review.proposal.omitted > 0 && <Message>本次显示前 12 条；还有 {review.proposal.omitted} 条未对照，可缩小范围再看。</Message>}
            <ul className="ws-stack">
              {review.proposal.comparisons.map(row => <li className="ws-job ws-stack min-w-0 break-words" key={row.requirement}>
                <p>{row.requirement}</p>
                {row.evidence.length ? <>
                  <strong>简历有相关表述</strong>
                  <ul className="ws-stack">{row.evidence.map(clue =>
                    <li className="ws-muted whitespace-pre-wrap" key={clue.field}>{fieldLabel[clue.field]}：{clue.excerpt}</li>)}</ul>
                </> : <p className="ws-muted"><strong>待核实</strong>：没找到明确文字线索。若确实做过，请回到简历材料补充，不自动填写。</p>}
              </li>)}
            </ul>
          </section>
          <section className="ws-panel ws-stack">
            <h3>3. 审核并另存新版</h3>
            {review.proposal.changes.length === 0 ? <p className="ws-muted">当前没有适合自动重排的内容。保留原版；上面的待核实项可以手工补充真实经历。</p> : <>
              <p className="ws-muted">只会应用你勾选的调整。原文不增删，未选字段保持不变。</p>
              {review.proposal.changes.map(change => <div className="ws-job ws-stack" key={change.field}>
                <Checkbox checked={chosen.includes(change.field)} disabled={!!busy}
                  onChange={event => {
                    const checked = event.target.checked
                    setChosen(previous => checked ? [...previous, change.field] : previous.filter(field => field !== change.field))
                    setConfirmed(false)
                  }}>采用{fieldLabel[change.field]}顺序调整</Checkbox>
                <div className="ws-today-grid">
                  <div className="min-w-0"><strong>原顺序</strong><p className="ws-muted whitespace-pre-wrap break-words">{change.before}</p></div>
                  <div className="min-w-0"><strong>建议顺序</strong><p className="whitespace-pre-wrap break-words">{change.after}</p></div>
                </div>
                <details className="ws-disclosure">
                  <summary>核对每项来自底稿的哪一处</summary>
                  <ol className="ws-stack pt-2">
                    {movementDetails(change.field, change.before, change.after).map(({ from, to, text }) =>
                      <li key={to} className="min-w-0">
                        <span className="ws-pill">{from === to ? `第 ${from} 项未移动` : `底稿第 ${from} 项 → 新版第 ${to} 项`}</span>
                        <p className="ws-pre ws-break">{text}</p>
                      </li>)}
                  </ol>
                </details>
              </div>)}
              <TextField label="新版本名称" value={label} maxLength={64} disabled={!!busy} onChange={event => {
                setLabel(event.target.value)
                setConfirmed(false)
              }} />
              <Checkbox checked={confirmed} disabled={!!busy || !chosen.length}
                onChange={event => setConfirmed(event.target.checked)}>我已核对选中的调整，另存为独立版本</Checkbox>
              <div><Button type="button" disabled={!!busy || !confirmed || !chosen.length || !label.trim()} onClick={() => void keepVersion()}>
                {busy === 'save' ? '正在另存…' : '另存已核对版本'}
              </Button></div>
            </>}
          </section>
        </>}
      </>}
    </div>
  </Dialog>
}
