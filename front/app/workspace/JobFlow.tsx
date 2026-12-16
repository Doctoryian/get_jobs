'use client'

import Link from 'next/link'
import { useEffect, useMemo, useRef, useState, type FormEvent } from 'react'
import { ArrowLeft, ArrowUpRight, Bookmark, CalendarClock, CheckCircle2, ClipboardList, FileText, ListChecks, MapPin, Pencil, ShieldCheck, Trash2 } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { archiveSameCompanyRoleSiblings, findActiveSameCompanyRoleSiblings, indexCrossSourceApplications, indexRejectedCompanyRoles, type CrossSourceClue } from '@/lib/cross-source'
import { reviewedSource } from '@/lib/resume-import'
import { canSkipRejectedRole } from '@/lib/role-family'
import {
  ACTION_CHANNELS, APPLICATION_SIGNALS, EMPTY_JOB, JD_SOURCES, JOB_STAGES, PREP_STEPS, SOURCES, TRACE_KINDS, WORKPLACES, addJobs, buildPitch, createJob,
  extractJobFields, hasJobActivity, interviewAgenda, jobApplicationSignal, jobQueue, manualApplicationSignals, manualUnscheduledFollowUps, matchJob, mergeJobProgress, normalizeLink,
  resumeEvidence, resumeIndependentPrep, sameResumeMaterial, updateJobDetails,
  type Job, type JobDraft, type JobStage, type Preferences, type PrepStep,
} from '@/lib/workspace'
import { ApplicationSignalPill, FitPill } from './JobRadar'
import { ResumePreviewContent } from './CareerMaterials'
import { InterviewReminders, InterviewRounds } from './InterviewFollowUp'
import { OfferComparator } from './OfferComparator'
import { StoryLibrary } from './InterviewStories'
import { ManualActionLog, type ManualActionHandoff } from './ManualActions'
import { jobAdviceHref, jobAttachmentHref, offerDecisionHref, workspaceJobHref } from './navigation'
import { AreaField, Checkbox, CopyButton, Dialog, Empty, Message, SelectField, TextField, errorText, todayName, uuid, type Desk } from './ui'
import { PageHelpTip } from './UsageGuide'

const get = (form: FormData, name: string) => String(form.get(name) ?? '').trim()
const anyWorkplace = { any: '不限', onsite: WORKPLACES.onsite, hybrid: WORKPLACES.hybrid, remote: WORKPLACES.remote }

export function JobEditor({ desk, job, close, saved }: { desk: Desk; job?: Job; close: () => void; saved: (id: string) => void }) {
  const [error, setError] = useState('')
  const [fillMessage, setFillMessage] = useState('')
  const formRef = useRef<HTMLFormElement>(null)
  const values = job ?? EMPTY_JOB
  function fillFromText() {
    const form = formRef.current
    if (!form) return
    const data = new FormData(form)
    let filled = 0
    for (const [name, value] of Object.entries(extractJobFields(get(data, 'description')))) {
      const input = form.elements.namedItem(name)
      if (value && input instanceof HTMLInputElement && !input.value.trim()) { input.value = value; filled++ }
    }
    setFillMessage(filled ? '已填入 ' + filled + ' 个空白字段，请核对。' : '未找到可填的空白字段。支持「岗位：」「公司：」「地点：」等标签。')
  }
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    const row: JobDraft = {
      title: get(form, 'title'), company: get(form, 'company'), location: get(form, 'location'), salary: get(form, 'salary'),
      workplace: get(form, 'workplace') as JobDraft['workplace'], experience: get(form, 'experience'), degree: get(form, 'degree'),
      skills: get(form, 'skills'), description: get(form, 'description'), url: get(form, 'url'),
    }
    try {
      const id = job?.id ?? uuid()
      const created = createJob(row, id, new Date().toISOString())
      desk.change(before => {
        if (job) return { ...before, jobs: updateJobDetails(before.jobs, id, row) }
        const result = addJobs(before.jobs, [created])
        if (!result.added) throw new Error('此链接已经录入。可在岗位列表搜索公司或岗位名称。')
        return { ...before, jobs: result.jobs }
      })
      desk.notify(job ? '岗位资料已更新。' : '岗位已录入。')
      saved(id)
    } catch (e) { setError(errorText(e)) }
  }
  return <Dialog title={job ? '编辑岗位资料' : '录入岗位'} subtitle="只要岗位名称和公司就能保存；粘贴职位描述可改善搜索与匹配。" onClose={close}>
    <form className="ws-stack" ref={formRef} onSubmit={submit}>
      <div className="ws-form-grid">
        <TextField label="岗位名称" name="title" required maxLength={120} defaultValue={values.title} placeholder="如：数据平台工程师" />
        <TextField label="公司名称" name="company" required maxLength={120} defaultValue={values.company} />
        <TextField label="工作地点" name="location" maxLength={100} defaultValue={values.location} />
        <TextField label="薪资原文" name="salary" maxLength={100} defaultValue={values.salary} placeholder="如：18-25K·13薪，或面议" />
        <SelectField label="办公方式" options={WORKPLACES} name="workplace" defaultValue={values.workplace} />
        <TextField label="技能关键词" name="skills" maxLength={400} defaultValue={values.skills} placeholder="如：SQL、商品运营" />
        <TextField label="经验要求" name="experience" maxLength={100} defaultValue={values.experience} />
        <TextField label="学历要求" name="degree" maxLength={100} defaultValue={values.degree} />
      </div>
      <TextField label="原渠道链接" name="url" maxLength={1600} defaultValue={values.url} placeholder="https://…" tip="可不填。系统不抓取链接，也不会自动投递。" />
      <AreaField label="岗位描述（JD）" name="description" rows={5} maxLength={4000} defaultValue={values.description} placeholder="把岗位职责与要求粘贴到这里。" />
      <div className="ws-actions"><Button type="button" variant="outline" onClick={fillFromText}>从描述填入空白字段</Button><span className="ws-muted" aria-live="polite">{fillMessage}</span></div>
      {error && <Message error>{error}</Message>}
      <div className="ws-actions"><Button type="submit">保存岗位</Button><Button type="button" variant="ghost" onClick={close}>取消</Button></div>
    </form>
  </Dialog>
}

export function PreferenceEditor({ desk, close }: { desk: Desk; close: () => void }) {
  const [error, setError] = useState('')
  const p = desk.data.preferences
  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    try {
      const preferences: Preferences = { roles: get(form, 'roles'), location: get(form, 'location'), minimumK: get(form, 'minimumK'), skills: get(form, 'skills'), workplace: get(form, 'workplace') as Preferences['workplace'] }
      desk.change(before => ({ ...before, preferences }))
      desk.notify('偏好已保存。岗位详情会显示逐项判断。')
      close()
    } catch (e) { setError(errorText(e)) }
  }
  return <Dialog title="设置求职偏好" subtitle="这是你的选择标准，不是录用概率。岗位没写清楚的条件会标为待核实。" onClose={close}>
    <form className="ws-stack" onSubmit={submit}>
      <TextField label="目标岗位关键词" name="roles" defaultValue={p.roles} maxLength={160} placeholder="如：后端、平台研发" tip="使用顿号或逗号分开，标题匹配任意一项即可。" />
      <div className="ws-form-grid">
        <TextField label="期望地点" name="location" defaultValue={p.location} maxLength={100} placeholder="如：深圳" />
        <SelectField label="期望办公方式" name="workplace" options={anyWorkplace} defaultValue={p.workplace} />
      </div>
      <TextField label="期望最低月薪（K）" name="minimumK" type="number" min="0.1" max="99999" step="0.1" defaultValue={p.minimumK} />
      <AreaField label="想使用的技能" name="skills" defaultValue={p.skills} maxLength={400} rows={2} placeholder="如：Go、SQL、数据治理" tip="系统检查前 12 个不同关键词。字段缺失不是不符合。" />
      {error && <Message error>{error}</Message>}
      <div className="ws-actions"><Button type="submit">保存偏好</Button></div>
    </form>
  </Dialog>
}

const CROSS_SOURCE_PAGE = 4

function CrossSourceNotes({ clues, demo }: { clues: CrossSourceClue[]; demo: boolean }) {
  const [limit, setLimit] = useState(CROSS_SOURCE_PAGE)
  if (!clues.length) return null
  return <section className="ws-stack" aria-label="跨渠道投递线索">
    <p className="ws-muted">其他来源有同公司、同名的岗位；不能确认是同一岗位。请核对职责和原渠道记录，避免重复投递。</p>
    <details className="ws-disclosure">
      <summary>跨渠道投递线索 · {clues.length} 条</summary>
      <ul className="ws-lines">
        {clues.slice(0, limit).map(({ job, signal, locationMatched }) => <li key={job.id}>
          <div className="ws-row-main ws-break">
            <strong>{SOURCES[job.source]}</strong>
            <p>{job.title} · {job.location || '岗位未注明地点'}</p>
            {!locationMatched && <p className="ws-muted">地点需核对</p>}
            <div className="ws-actions"><ApplicationSignalPill signal={signal} /></div>
          </div>
          {!demo && <Button asChild size="sm" variant="outline">
            <Link href={workspaceJobHref(job.id)} target="_blank" rel="noopener noreferrer" prefetch={false}>核对本机记录<ArrowUpRight aria-hidden="true" /></Link>
          </Button>}
        </li>)}
      </ul>
      {clues.length > limit && <Button type="button" variant="outline" size="sm"
        onClick={() => setLimit(value => value + CROSS_SOURCE_PAGE)}>显示更多线索</Button>}
    </details>
  </section>
}

export function JobDetails({ job, desk, close, edit, focusFollowUp }: {
  job: Job; desk: Desk; close: () => void; edit: () => void; focusFollowUp?: boolean
}) {
  const [mode, setMode] = useState<'details' | 'resume' | 'external' | 'delete'>('details')
  const [error, setError] = useState('')
  const [handoff, setHandoff] = useState<ManualActionHandoff>()
  const [selection, setSelection] = useState(() => ({
    id: job.resumeId, originalResumeId: job.resumeId, material: desk.data.resumes.find(row => row.id === job.resumeId),
  }))
  const [openedProgress] = useState(() => ({ stage: job.stage, followUp: job.followUp, note: job.note }))
  const [prep, setPrep] = useState(job.prep)
  const promptRef = useRef<HTMLHeadingElement>(null)
  const launchRef = useRef<HTMLButtonElement>(null)
  const previewRef = useRef<HTMLButtonElement>(null)
  const followUpRef = useRef<HTMLInputElement>(null)
  const fit = matchJob(job, desk.data.preferences)
  const resume = desk.data.resumes.find(x => x.id === selection.id)
  const materialChanged = !!selection.id && !sameResumeMaterial(selection.material, resume)
  const associationChanged = job.resumeId !== selection.originalResumeId
  const canCheckMaterials = !!resume && !materialChanged && !associationChanged
  const canPrepareAttachment = !desk.demo && !job.sourceClosed && job.stage !== 'closed' && job.stage !== 'rejected' && canCheckMaterials && !!reviewedSource(resume.id)
  const evidence = resume ? resumeEvidence(job, resume) : []
  const pitch = buildPitch(job, resume)
  const url = desk.demo ? '' : normalizeLink(job.url)
  const host = url ? new URL(url).host : ''
  const attempts = useMemo(() => manualApplicationSignals(desk.data.manualActions ?? []), [desk.data.manualActions])
  const findCrossSource = useMemo(() => indexCrossSourceApplications(desk.data.jobs, attempts), [desk.data.jobs, attempts])
  const findRejectedRole = useMemo(() => indexRejectedCompanyRoles(desk.data.jobs), [desk.data.jobs])
  const signal = jobApplicationSignal(job, attempts.get(job.id))
  const latestConfirmedApp = useMemo(() => (desk.data.manualActions ?? [])
    .filter(row => row.jobId === job.id && row.kind === 'application' && row.result === 'confirmed' && row.resumeLabel)
    .sort((a, b) => b.day.localeCompare(a.day))[0], [desk.data.manualActions, job.id])
  const clues = findCrossSource(job)
  const rejectedRoleClues = findRejectedRole(job)
  const maySkipRejectedRole = canSkipRejectedRole(job, desk.data.manualActions)
  const activeSiblings = useMemo(() => job.stage === 'rejected' ? findActiveSameCompanyRoleSiblings(desk.data, job) : [], [desk.data, job])
  const answer = { met: '符合', miss: '未符合', unknown: '待核实' } as const
  const jumpTo = (id: string) => document.getElementById(id)?.scrollIntoView({ behavior: 'smooth', block: 'start' })
  useEffect(() => {
    if (mode !== 'details') promptRef.current?.focus()
  }, [mode])
  useEffect(() => {
    if (focusFollowUp) followUpRef.current?.focus()
  }, [focusFollowUp])

  function chooseResume(id: string) {
    setSelection({ id, originalResumeId: job.resumeId, material: desk.data.resumes.find(row => row.id === id) })
    setPrep(before => resumeIndependentPrep(associationChanged ? job.prep : before))
  }

  function requireSavedProgress() {
    const form = new FormData(followUpRef.current?.form ?? undefined)
    if (form.get('stage') !== openedProgress.stage || form.get('followUp') !== openedProgress.followUp ||
      form.get('note') !== openedProgress.note.replace(/\r\n?/g, '\n') || selection.id !== selection.originalResumeId ||
      prep.length !== job.prep.length || prep.some(step => !job.prep.includes(step))) {
      followUpRef.current?.focus()
      throw new Error('有尚未保存的修改，本次未归档。请先保存进度与准备，再核对是否需要跳过。')
    }
  }

  function submit(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    const draft = { stage: get(form, 'stage') as JobStage, followUp: get(form, 'followUp'), note: get(form, 'note') }
    try {
      let reviewAgain = false
      let retainAssociation = false
      desk.change(before => {
        const currentJob = before.jobs.find(x => x.id === job.id)
        if (!currentJob) throw new Error('这条岗位记录已被移除。')
        const progress = mergeJobProgress(currentJob, openedProgress,
          job.sourceClosed ? { ...draft, followUp: openedProgress.followUp } : draft, desk.today)
        if (job.sourceClosed) return { ...before, jobs: before.jobs.map(x => x.id === job.id ? progress : x) }
        const current = before.resumes.find(row => row.id === selection.id)
        reviewAgain = !!selection.id && !sameResumeMaterial(selection.material, current)
        retainAssociation = currentJob.resumeId !== selection.originalResumeId
        return { ...before, jobs: before.jobs.map(x => x.id === job.id ? {
          ...progress,
          resumeId: retainAssociation ? x.resumeId : current?.id ?? '',
          prep: retainAssociation ? x.prep : current && !reviewAgain ? prep : resumeIndependentPrep(prep),
        } : x) }
      })
      desk.notify(job.sourceClosed ? '已保存求职进度，保留原跟进日期和准备清单。'
        : retainAssociation ? '已保存求职进度，保留了在别处更新的关联简历和准备清单。'
        : reviewAgain ? '已保存求职进度；简历有变化，请重新核对材料。' : '求职进度与准备清单已保存。')
      close()
    } catch (e) { setError(errorText(e)) }
  }

  return <Dialog title={job.title} subtitle={job.company + ' · ' + SOURCES[job.source]} onClose={close} wide={mode === 'details' || mode === 'resume'}>
    {mode === 'resume' && <div className="ws-stack">
      <div className="ws-heading">
        <div><h3 ref={promptRef} tabIndex={-1}>所选简历预览</h3><p>这是工作台文本版本，可在浏览器另存为 PDF，不是你导入的原始附件。</p></div>
        <Button type="button" variant="outline" onClick={() => { setMode('details'); requestAnimationFrame(() => previewRef.current?.focus()) }}><ArrowLeft aria-hidden="true" />返回投递准备</Button>
      </div>
      {job.sourceClosed ? <Message>BOSS 已显示岗位关闭，已暂停投递准备。</Message>
        : resume ? <ResumePreviewContent row={resume} notify={desk.notify} /> : <p className="ws-muted">这份简历已被移除，请返回重新选择。</p>}
    </div>}
      {mode === 'external' && <div className="ws-stack">
      <h3 ref={promptRef} tabIndex={-1}>{job.sourceClosed ? '仅核实岗位状态，不建议投递' : '核对渠道，然后自行投递'}</h3>
      <p>将打开 <strong className="ws-break">{host}</strong>。Get Jobs 不会发送简历、填写表单或将此岗位标成已投递。</p>
      {job.sourceClosed ? <Message>本机最近一次确认该岗位已关闭。打开链接不会恢复跟进或投递准备。</Message> : <>
      {rejectedRoleClues.length > 0 && <Message error>同公司另一岗位「{rejectedRoleClues[0].job.title}」已被拒绝。
        {maySkipRejectedRole ? '建议先跳过，避免重复投递。' : '本岗位另有进展，请先核实原渠道的记录。'}</Message>}
      {signal && <p className="ws-muted">本机提示：{APPLICATION_SIGNALS[signal]}。请先核对原渠道记录，避免重复投递。</p>}
      <CrossSourceNotes clues={clues} demo={desk.demo} />
      {resume ? <p className="ws-muted">本次在工作台选择「{resume.name}」。{canCheckMaterials
        ? `准备清单已勾选 ${prep.length}/${Object.keys(PREP_STEPS).length} 项；请以你实际选择的附件为准。`
        : '简历有变化，建议先返回重新核对。'}</p>
        : <p className="ws-muted">当前未选简历。可以先打招呼或查看岗位；投递前请在原渠道核对实际附件。</p>}
      <p className="ws-muted">确认网站和公司一致；实际操作后，可回来记录打招呼或投递结果。</p>
      </>}
      <div className="ws-actions">
        <Button type="button" variant="outline" onClick={() => { setMode('details'); requestAnimationFrame(() => launchRef.current?.focus()) }}><ArrowLeft aria-hidden="true" />返回详情</Button>
        {url && <Button asChild><a href={url} target="_blank" rel="noopener noreferrer" onClick={() => {
          if (!job.sourceClosed) setHandoff({ resumeLabel: canCheckMaterials ? resume?.name ?? '' : '' })
          setMode('details')
        }}>确认打开原渠道<ArrowUpRight aria-hidden="true" /></a></Button>}
      </div>
    </div>}
    {mode === 'delete' && <div className="ws-stack">
      <h3 ref={promptRef} tabIndex={-1}>删除这条工作台记录？</h3>
      <p>同时移除该岗位的备注、准备清单、消息分类、面试记录与复盘故事、本地跟进。不会删除平台记录。</p>
      {desk.data.manualActions?.some(row => row.jobId === job.id) && <p className="ws-muted">人工操作历史仍会保留，可在日报查看。</p>}
      {error && <Message error>{error}</Message>}
      <div className="ws-actions">
        <Button type="button" variant="outline" onClick={() => { setMode('details'); setError('') }}>保留记录</Button>
        <Button type="button" variant="destructive" onClick={() => {
          try {
            desk.change(before => ({ ...before, jobs: before.jobs.filter(x => x.id !== job.id) }))
            desk.notify('已删除本地岗位。'); close()
          } catch (e) { setError(errorText(e)) }
        }}>确认删除</Button>
      </div>
    </div>}
    <div className="ws-stack" hidden={mode !== 'details'}>
      {job.sourceClosed && <Message>BOSS 已显示岗位关闭。已暂停投递准备和普通跟进提醒，保留操作记录、面试与邀约。</Message>}
      <div className="ws-heading ws-detail-heading">
        <div className="ws-actions"><span className="ws-pill ws-pill-green">{job.salary || '薪资未注明'}</span>
          <span className="ws-pill"><MapPin size={14} aria-hidden="true" />{job.location || '地点待确认'}</span>
          <span className={'ws-pill' + (job.stage === 'rejected' ? ' ws-pill-red' : '')}>{JOB_STAGES[job.stage]}</span><FitPill fit={fit} /><ApplicationSignalPill signal={signal} />
          {latestConfirmedApp && <span className="ws-pill ws-pill-green">实际已投版：{latestConfirmedApp.resumeLabel}（{latestConfirmedApp.day}）</span>}
        </div>
        <div className="ws-actions">
          <Button type="button" variant="outline" onClick={edit}><Pencil aria-hidden="true" />编辑资料</Button>
          {url && <Button type="button" ref={launchRef} onClick={() => setMode('external')}>{job.sourceClosed ? '核实原渠道状态' : '前往原渠道'}<ArrowUpRight aria-hidden="true" /></Button>}
        </div>
      </div>
      {job.stage !== 'closed' && job.stage !== 'rejected' && rejectedRoleClues.length > 0 && (
        <section className="ws-panel ws-heading" aria-label="同公司同类岗位已拒提醒">
          <div>
            <h3>同公司同类岗位已被拒{maySkipRejectedRole ? ' · 建议跳过' : ''}</h3>
            <p className="ws-muted">「{rejectedRoleClues[0].job.company}」的同类岗位「{rejectedRoleClues[0].job.title}」已标为已拒绝。
              {maySkipRejectedRole ? '建议避免重复投递。' : '本岗位已有操作或跟进安排，不会被一键跳过。'}</p>
          </div>
          {maySkipRejectedRole && <Button type="button" variant="outline" onClick={() => {
            try {
              requireSavedProgress()
              desk.change(before => {
                const result = archiveSameCompanyRoleSiblings(before, rejectedRoleClues[0].job.id, job.id)
                if (!result.archivedCount) throw new Error('岗位或拒绝记录已更新，本次未归档。请重新核对。')
                return { ...before, jobs: result.jobs }
              })
              desk.notify('已归档此岗位并停止跟踪。')
              close()
            } catch (e) { setError(errorText(e)) }
          }}>归档并跳过</Button>}
        </section>
      )}
      {job.stage === 'rejected' && activeSiblings.length > 0 && (
        <section className="ws-panel ws-heading" aria-label="同公司同类兄弟岗位清理">
          <div>
            <h3>同公司同类还有 {activeSiblings.length} 个岗位可跳过</h3>
            <p className="ws-muted">只归档尚未联系的待筛选或收藏岗位。有沟通、投递、待核实记录或跟进安排的岗位会保留。</p>
          </div>
          <Button type="button" variant="outline" onClick={() => {
            try {
              requireSavedProgress()
              let count = 0
              desk.change(before => {
                const res = archiveSameCompanyRoleSiblings(before, job.id)
                count = res.archivedCount
                return { ...before, jobs: res.jobs }
              })
              desk.notify(count > 0 ? `已一键跳过并归档 ${count} 个同公司同类岗位。` : '没有需要归档的同公司同类岗位。')
            } catch (e) { setError(errorText(e)) }
          }}>一键跳过同司同类 ({activeSiblings.length})</Button>
        </section>
      )}
      <nav className="ws-detail-jump" aria-label="岗位详情快捷定位">
        <button type="button" onClick={() => jumpTo('jd-sec-overview')}>岗位与匹配</button>
        {!job.sourceClosed && <button type="button" onClick={() => jumpTo('jd-sec-prep')}>投递准备</button>}
        <button type="button" onClick={() => jumpTo('jd-sec-followup')}>跟进记录</button>
        {!desk.demo && <button type="button" onClick={() => jumpTo('jd-sec-manual')}>人工留痕</button>}
        <button type="button" onClick={() => jumpTo('jd-sec-interviews')}>面试轮次</button>
      </nav>
      <div className="ws-detail-grid" id="jd-sec-overview">
        <section className="ws-panel ws-stack">
          <h3><FileText size={18} aria-hidden="true" />岗位信息</h3>
          <dl className="ws-compare-facts">
            <dt>办公方式</dt><dd>{WORKPLACES[job.workplace]}</dd>
            <dt>经验要求</dt><dd>{job.experience || '未注明'}</dd>
            <dt>学历要求</dt><dd>{job.degree || '未注明'}</dd>
            <dt>技能</dt><dd>{job.skills || '未注明'}</dd>
          </dl>
          <p className="ws-pre">{job.description || '暂无职位描述，可以通过「编辑资料」补充。'}</p>
          {job.deliveryTrace && (
            <details className="ws-panel">
              <summary className="cursor-pointer font-medium">
                {job.deliveryTrace.day} · {TRACE_KINDS[job.deliveryTrace.kind]} · 查看当时的材料
              </summary>
              <div className="ws-stack mt-3 break-words">
                <p>当时匹配的简历：{job.deliveryTrace.resumeLabel || '未记录'}</p>
                {job.deliveryTrace.resumeVersionId && <p className="ws-muted">版本编号：{job.deliveryTrace.resumeVersionId}</p>}
                <p className="ws-muted">匹配版本和沟通草稿不是平台收件证明。核实结果后，可在人工操作中登记。</p>
                {job.deliveryTrace.greetingDraft && <p className="ws-pre">沟通草稿：{job.deliveryTrace.greetingDraft}</p>}
                <strong>当时的岗位说明 · {JD_SOURCES[job.deliveryTrace.jdSource]}</strong>
                <p className="ws-pre">{job.deliveryTrace.jdSummary || '当时没有记录岗位说明。'}</p>
              </div>
            </details>
          )}
          <p className="ws-muted">{desk.demo ? '示例岗位不会打开外部网站。' : !url ? '未提供可打开的 HTTPS 渠道链接。可以补充，也可在原平台按公司和岗位搜索。' : '这条链接不会自动打开或发送数据。请在原渠道确认岗位是否仍在招聘。'}</p>
        </section>
        <section className="ws-panel ws-stack">
          <h3><ListChecks size={18} aria-hidden="true" />偏好核对</h3>
          {!!fit.checks.length ? <ul className="ws-check-results">
            {fit.checks.map(item => <li key={item.id}>
              <div><strong>{item.label}</strong><span>{item.reason}</span></div>
              <span className={'ws-pill ' + (item.state === 'met' ? 'ws-pill-green' : item.state === 'miss' ? 'ws-pill-warm' : '')}>{answer[item.state]}</span>
            </li>)}
          </ul> : <p className="ws-muted">还没有设置偏好。可回到岗位雷达添加期待的方向、地点、薪资和技能。</p>}
        </section>
      </div>
      {mode === 'details' && clues.length > 0 && <div className="ws-panel"><CrossSourceNotes clues={clues} demo={desk.demo} /></div>}
      <form className="ws-stack" onSubmit={submit}>
        <div className="ws-detail-grid">
          {!job.sourceClosed && <section className="ws-panel ws-stack" id="jd-sec-prep">
            <h3><ShieldCheck size={18} aria-hidden="true" />投递前准备</h3>
            <SelectField label="关联简历版本" options={{ '': '未选择简历', ...Object.fromEntries(desk.data.resumes.map(r => [r.id, r.name])) }}
              value={resume?.id ?? ''} onChange={e => chooseResume(e.target.value)} />
            <div className="ws-actions">
              {resume && <Button ref={previewRef} type="button" variant="outline" onClick={() => setMode('resume')}>预览所选简历</Button>}
              {canPrepareAttachment && <Button asChild variant="outline">
                <Link href={jobAttachmentHref(job.id, resume.id)} target="_blank" rel="noopener noreferrer" prefetch={false}>准备投递附件<ArrowUpRight aria-hidden="true" /></Link>
              </Button>}
              {!desk.demo && job.stage !== 'closed' && job.stage !== 'rejected' && <Button asChild variant="outline">
                <Link href={jobAdviceHref(job.id, canCheckMaterials ? resume.id : undefined)} target="_blank" rel="noopener noreferrer" prefetch={false}>按这个岗位调整简历<ArrowUpRight aria-hidden="true" /></Link>
              </Button>}
            </div>
            {!desk.data.resumes.length && <p className="ws-muted">在「简历材料」先创建一个版本，再回到岗位选用。</p>}
            {(associationChanged || materialChanged) ? <div className="ws-actions">
              <p className="ws-muted" role="status">{associationChanged ? '关联简历已在别处更新，请重新核对当前版本。' : '所选简历已在别处更新或移除，请重新核对。'}</p>
              <Button type="button" size="sm" variant="outline" onClick={() => chooseResume(associationChanged ? job.resumeId : resume?.id ?? '')}>重新核对当前版本</Button>
            </div> : resume && selection.id !== job.resumeId && <p className="ws-muted" role="status">更换简历后，请重新核对材料。</p>}
            {resume && <details className="ws-disclosure">
              <summary>逐项核对简历证据</summary>
              <p className="ws-muted">仅按关键词找线索，不代表证明满足岗位要求。缺少线索时请补充真实经历，或作为面试核实项。</p>
              {evidence.length ? <div className="ws-actions">{evidence.map(({ skill, found }) =>
                <span key={skill} className={'ws-pill ' + (found ? 'ws-pill-green' : 'ws-pill-warm')}>{skill} · {found ? '找到线索' : '待补证据'}</span>)}</div> :
                <p className="ws-muted">岗位没有结构化技能，请对照岗位描述与项目经历逐项核实。</p>}
            </details>}
            {(Object.entries(PREP_STEPS) as [PrepStep, string][]).map(([key, label]) => <Checkbox key={key}
              checked={(key === 'confirmed' || canCheckMaterials) && prep.includes(key)}
              disabled={key !== 'confirmed' && !canCheckMaterials}
              onChange={e => setPrep(e.target.checked ? [...prep, key] : prep.filter(x => x !== key))}>{label}</Checkbox>)}
            {pitch && <details className="ws-disclosure">
              <summary>预览与复制开场文案</summary><p className="ws-muted">只使用所选简历内容，发送前核对与本岗位的相关性。</p>
              <div className="ws-pre ws-document">{pitch}</div>
              <CopyButton text={pitch} label="复制投递文案" notify={desk.notify} />
            </details>}
          </section>}
          <section className="ws-panel ws-stack" id="jd-sec-followup">
            <h3><CalendarClock size={18} aria-hidden="true" />跟进记录</h3>
            {job.sourceApplied && <p className="ws-muted">历史来源已标为投递；此处进度由你维护。</p>}
            {job.appliedOn && <p className="ws-muted">本地投递记录日期：{job.appliedOn}</p>}
            <SelectField label="求职进度" name="stage" options={JOB_STAGES} defaultValue={openedProgress.stage} />
            <TextField ref={followUpRef} label={job.sourceClosed ? '原跟进日期（已暂停）' : '下一次跟进'}
              readOnly={!!job.sourceClosed} type="date" name="followUp" defaultValue={openedProgress.followUp} />
            <AreaField label="跟进备注" name="note" rows={3} maxLength={1600} defaultValue={openedProgress.note} placeholder="记录已确认的信息、准备要点或下一步要问的问题。" />
            <p className="ws-muted">在原渠道提交后再选择「已投递」。提醒显示在工作台，不会发送消息。</p>
          </section>
        </div>
        {error && <Message error>{error}</Message>}
        <div className="ws-heading">
          <Button type="submit"><CheckCircle2 aria-hidden="true" />保存进度与准备</Button>
          <Button type="button" variant="ghost" onClick={() => { setMode('delete'); setError('') }}><Trash2 aria-hidden="true" />删除本地记录</Button>
        </div>
      </form>
      {!desk.demo && <div id="jd-sec-manual"><ManualActionLog desk={desk} job={job} handoff={job.sourceClosed ? undefined : handoff} dismissHandoff={() => {
        setHandoff(undefined); requestAnimationFrame(() => launchRef.current?.focus())
      }} /></div>}
      <div id="jd-sec-interviews"><InterviewRounds job={job} desk={desk} /></div>
      {!desk.demo && job.stage === 'offer' && <section className="ws-panel ws-heading">
        <div><h3>录用邀约</h3><p>收到 Offer 不会暂停求职。只有你实际接受后，才到本机试跑确认。</p></div>
        <Button asChild variant="outline"><Link href={offerDecisionHref(job.id)} prefetch={false}>记录接受 Offer</Link></Button>
      </section>}
    </div>
  </Dialog>
}

export function Pipeline({ desk, open, openFollowUp, goRadar }: {
  desk: Desk; open: (id: string) => void; openFollowUp: (id: string) => void; goRadar: () => void
}) {
  const [stage, setStage] = useState<JobStage | 'any'>('any')
  const [query, setQuery] = useState('')
  const [followUpLimit, setFollowUpLimit] = useState(8)
  const { data, today } = desk
  const unscheduled = useMemo(() => manualUnscheduledFollowUps(data.manualActions ?? [], data.jobs, today),
    [data.manualActions, data.jobs, today])
  const options = { any: '所有跟进状态', saved: JOB_STAGES.saved, applied: JOB_STAGES.applied, interview: JOB_STAGES.interview, offer: JOB_STAGES.offer, rejected: JOB_STAGES.rejected, closed: JOB_STAGES.closed, inbox: JOB_STAGES.inbox }
  const tracked = data.jobs.filter(job => job.stage !== 'inbox' || hasJobActivity(job, data.manualActions))
  const due = jobQueue(tracked, desk.today)
  const jobs = tracked.filter(job => (stage === 'any' || job.stage === stage) && (job.title + ' ' + job.company).toLowerCase().includes(query.trim().toLowerCase()))
    .sort((a, b) => (a.followUp || '9999').localeCompare(b.followUp || '9999'))
  return <div className="ws-stack">
    <section className="ws-panel ws-stack">
      <div className="ws-heading"><div><h2>求职进度</h2><p>收藏、投递、约面与录用邀约，统一看自己下一步该做什么。</p></div>
        <Button type="button" variant="outline" onClick={goRadar}><Bookmark aria-hidden="true" />返回岗位雷达</Button></div>
      <div className="ws-stage-strip">
        {Object.entries(options).slice(1).map(([key, name]) => <button type="button" aria-pressed={stage === key} key={key} onClick={() => setStage(stage === key ? 'any' : key as JobStage)}><strong>{tracked.filter(x => x.stage === key).length}</strong><span>{name}</span></button>)}
      </div>
      <PageHelpTip title="本页操作说明：如何高效推进跟进与面试" items={[
        '点击上方阶段卡片按状态筛选，再次点击即可取消。「待筛选」只列出已有操作或跟进安排的岗位。',
        '「今天与逾期」和「已投未安排跟进」会同步汇总到首页「今日必跟进」，点「设置跟进日期」可直接定位到日期输入框。',
        '收到 HR 回复后，点开岗位详情在「人工操作留痕」登记回复日，即可一键「从回复新增面试」或关联已有轮次。',
      ]} />
    </section>
    <InterviewReminders agenda={interviewAgenda(tracked, desk.today)} today={desk.today} open={open} />
    <OfferComparator jobs={data.jobs} />
    <StoryLibrary desk={desk} open={open} />
    <section className="ws-panel ws-stack">
      <h3><CalendarClock size={19} aria-hidden="true" />今天与逾期 <span className="ws-pill">{due.length} 项</span></h3>
      {due.length ? <ul className="ws-lines">
        {due.map(job => <li key={job.id}><button type="button" className="ws-title-button" onClick={() => open(job.id)}>{job.title} · {job.company}</button><span className={'ws-pill ' + (job.followUp < desk.today ? 'ws-pill-warm' : 'ws-pill-green')}>{todayName(job.followUp, desk.today)}</span></li>)}
      </ul> : <p className="ws-muted">没有到期跟进。在岗位详情可设置下一次跟进日期。</p>}
      {unscheduled.length > 0 && <section className="ws-stack" aria-label="已投未安排跟进">
        <div className="ws-heading">
          <div><h4 className="font-semibold">已投未安排跟进</h4>
            <p>只看本人确认投递且未设日期的岗位。超过七天仍保留，不计为逾期。</p></div>
          <span className="ws-pill">{unscheduled.length} 项</span>
        </div>
        <ul className="ws-lines">
          {unscheduled.slice(0, followUpLimit).map(({ job, day, channels }) => <li key={job.id}>
            <div className="ws-row-main ws-break">
              <strong>{job.title} · {job.company}</strong>
              <p className="ws-muted">最近确认投递：{day} · {channels.map(channel => ACTION_CHANNELS[channel]).join('、')}</p>
            </div>
            <Button type="button" variant="outline" size="sm" aria-label={`设置跟进日期：${job.title} · ${job.company}`}
              onClick={() => openFollowUp(job.id)}>设置跟进日期</Button>
          </li>)}
        </ul>
        {unscheduled.length > followUpLimit && <div><Button type="button" variant="outline" size="sm"
          onClick={() => setFollowUpLimit(value => value + 8)}>显示更多未安排跟进</Button></div>}
      </section>}
    </section>
    <section className="ws-panel ws-stack">
      <div className="ws-heading"><div><h3>跟进清单</h3><p aria-live="polite">{jobs.length} 条记录</p></div></div>
      <div className="ws-form-grid">
        <TextField label="找一条跟进记录" type="search" value={query} maxLength={160} onChange={e => setQuery(e.target.value)} placeholder="搜索岗位或公司" />
        <SelectField label="筛选状态" options={options} value={stage} onChange={e => setStage(e.target.value as JobStage | 'any')} />
      </div>
      {jobs.length ? <ul className="ws-lines">
        {jobs.map(job => <li key={job.id}>
          <div className="ws-row-main"><button type="button" className="ws-title-button" onClick={() => open(job.id)}>{job.title}</button><span className="ws-muted">{job.company}</span></div>
          <div className="ws-actions"><span className="ws-pill">{JOB_STAGES[job.stage]}</span><span className="ws-muted">{job.sourceClosed ? '平台已关闭 · 暂停跟进' : job.followUp ? todayName(job.followUp, desk.today) : '未设跟进'}</span>
            <Button type="button" size="sm" variant="outline" onClick={() => open(job.id)}>更新进度</Button></div>
        </li>)}
      </ul> : <Empty icon={ClipboardList} title={tracked.length ? '没有符合条件的记录' : '还没有跟进记录'}
        text={tracked.length ? '试试其他关键词或状态。' : '收藏感兴趣的岗位，或在岗位详情记录实际投递，之后就能在这里跟进。'} />}
    </section>
  </div>
}
