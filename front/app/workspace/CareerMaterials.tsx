'use client'

import { useCallback, useEffect, useRef, useState, type FormEvent } from 'react'
import Link from 'next/link'
import { createPortal } from 'react-dom'
import { ClipboardList, Download, FileText, Pencil, Plus, Printer, RefreshCw, ScanText } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { LocalHistoryGate } from '@/app/components/LocalAccessGate'
import type { ConfirmedReference } from '@/app/run-preview/ResumeAdviceDialog'
import { isResumeId, reviewedId } from '@/lib/resume-identity'
import { LIMITS, removeWorkspaceResume, RESUME_SECTION_LIMITS, resetJobResumePrep, resumeText, sameResumeMaterial, type Job, type Resume } from '@/lib/workspace'
import { adoptReviewedVersion, LEGACY_SNAPSHOT_LENGTH, resumeRequest, reviewedSource, type ResumeImportDetail } from '@/lib/resume-import'
import { AreaField, CopyButton, Dialog, Empty, Message, SelectField, TextField, downloadLocal, errorText, uuid, type Desk, type Notice } from './ui'
import { PageHelpTip } from './UsageGuide'
import { RESUME_IMPORT_PATH } from './navigation'

const get = (form: FormData, key: string) => String(form.get(key) ?? '').trim()
type Modal = { kind: 'edit'; row?: Resume } | { kind: 'preview' | 'remove'; row: Resume } | { kind: 'sync' } | null

function interviewText(job: Job) {
  return [
    job.company + ' · ' + job.title + '｜面试准备',
    '1. 从岗位职责挑出最重要的两项，各准备一段真实的项目证据。',
    job.skills ? '2. 核对列出的技能：' + job.skills + '。准备说明你实际做过的部分和取舍。' : '2. 从岗位描述核对核心技能，没做过的内容列为待确认。',
    '3. 每段故事按「背景 → 任务 → 你采取的行动 → 可核实的结果」整理；没有记录的数字不要猜。',
    '4. 向招聘方确认成功标准、团队协作、实际办公方式、薪资口径与下一步安排。',
  ].join('\n\n')
}

function ReviewedVersionPicker({ desk, close }: { desk: Desk; close: () => void }) {
  const [versions, setVersions] = useState<ConfirmedReference[]>()
  const [error, setError] = useState('')
  const [syncingId, setSyncingId] = useState('')
  const request = useRef<AbortController | null>(null)

  const loadCatalog = useCallback(() => {
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    void resumeRequest<ConfirmedReference[]>('/versions/recent', {
      signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]),
    }).then(rows => {
      if (controller.signal.aborted) return
      if (!Array.isArray(rows) || rows.some(row => !isResumeId(row?.sourceId) || !isResumeId(row.versionId) ||
        typeof row.label !== 'string' || !row.label.trim())) throw new Error('本机核对版目录格式有误，请重试。')
      setVersions(rows)
    }).catch(cause => {
      if (!controller.signal.aborted) setError(errorText(cause))
    })
  }, [])

  useEffect(() => {
    loadCatalog()
    return () => request.current?.abort()
  }, [loadCatalog])

  async function syncDbVersion(ref: ConfirmedReference) {
    const signal = request.current?.signal
    if (!signal || signal.aborted || syncingId) return
    setError('')
    setSyncingId(ref.versionId)
    try {
      const detail = await resumeRequest<ResumeImportDetail>(`/${ref.sourceId}`, {
        signal: AbortSignal.any([signal, AbortSignal.timeout(8000)]),
      })
      if (signal.aborted) return
      const version = detail.versions.find(v => v.id === ref.versionId)
      if (detail.source.id !== ref.sourceId || !version || version.label !== ref.label) {
        throw new Error('核对版与目录不一致，未修改工作台。请重新打开目录核实。')
      }
      let message = `已将本机简历版本「${ref.label}」同步到工作台。`
      desk.change(before => {
        const next = adoptReviewedVersion(before, ref.sourceId, version)
        if (next === before) message = `「${ref.label}」与本机核对版一致，无需补全。`
        else if (next.resumes.length === before.resumes.length) message = `已补全「${ref.label}」的经历，请重新核对关联岗位的材料。`
        return next
      })
      desk.notify(message)
      close()
    } catch (e) {
      if (!signal.aborted) setError(errorText(e))
    } finally {
      if (!signal.aborted) setSyncingId('')
    }
  }

  const available = versions?.flatMap(v => {
    const current = desk.data.resumes.find(r => r.id === reviewedId(v.sourceId, v.versionId))
    return !current || current.evidence.length === LEGACY_SNAPSHOT_LENGTH ? [{ version: v, repair: !!current }] : []
  })
  return <div className="ws-stack">
    {error && <Message error>{error}</Message>}
    {!versions && (error ? <Button type="button" variant="outline" onClick={() => {
      setError(''); loadCatalog()
    }}>重新读取目录</Button> : <p role="status">正在读取本机核对版目录…</p>)}
    {available?.length === 0 && <p>{versions?.length ? '最近的核对版均已加入工作台。' : '尚无核对版，请先导入并核对简历。'}</p>}
    {available?.some(item => item.repair) && <p className="ws-muted">部分旧快照可能没有保存完整经历。可对照本机原版补全，不额外占用名额。</p>}
    {available?.map(({ version: v, repair }) => <Button key={v.versionId} type="button" variant="outline" disabled={!!syncingId}
      className="h-auto min-h-10 whitespace-normal [overflow-wrap:anywhere]" onClick={() => void syncDbVersion(v)}>
      <RefreshCw className={syncingId === v.versionId ? 'animate-spin' : ''} aria-hidden="true" />
      {repair ? `核对并补全「${v.label}」` : `同步「${v.label}」到工作台`}
    </Button>)}
  </div>
}

export function CareerMaterials({ desk, goRadar }: { desk: Desk; goRadar: () => void }) {
  const [modal, setModal] = useState<Modal>(null)
  const [jobId, setJobId] = useState('')
  const selected = desk.data.jobs.find(x => x.id === jobId)
  return <div className="ws-stack">
    <section className="ws-panel ws-stack">
      <div className="ws-heading"><div><h2>简历材料</h2><p>工作台简历 {desk.data.resumes.length} / {LIMITS.resumes} 份。移除快照不影响本机原件和投递历史。</p></div>
        <div className="ws-actions">
          {!desk.demo && <Button asChild variant="outline"><Link href={RESUME_IMPORT_PATH} prefetch={false}><ScanText aria-hidden="true" />导入 PDF／图片简历</Link></Button>}
          {!desk.demo && <Button type="button" variant="outline" aria-haspopup="dialog" onClick={() => setModal({ kind: 'sync' })}>
            <RefreshCw aria-hidden="true" />同步本机核对版
          </Button>}
          <Button type="button" onClick={() => setModal({ kind: 'edit' })}><Plus aria-hidden="true" />新建简历版本</Button>
        </div></div>
      <PageHelpTip title="本页操作说明：如何管理多版本简历与面试准备" items={[
        '建议按目标方向建立不同版本（如后端版、数据版），点「预览简历」可下载纯文本或用浏览器打印面板另存为单栏 A4 PDF。',
        '有现成 PDF 或图片简历时，点「导入 PDF／图片简历」在本机识别并核对确认，再加入工作台使用（不会上传至任何招聘网站）。',
        '修改已关联岗位的简历正文后，对应岗位会提示重新核对材料，防止误用旧稿。',
      ]} />
      {desk.data.resumes.length ? <div className="ws-job-grid">
        {desk.data.resumes.map(row => {
          const review = reviewedSource(row.id)
          return <article className="ws-job" key={row.id}>
          <div className="ws-job-top"><span className="ws-job-logo"><FileText size={20} aria-hidden="true" /></span><span className="ws-pill">{review ? '已核对快照' : '本机版本'}</span></div>
          <h3 className="ws-break">{row.name}</h3><p className="ws-muted ws-break">{row.target || '未指定求职方向'}</p>
          {row.summary && <p className="ws-clamp ws-muted">{row.summary}</p>}
          <div className="ws-actions ws-job-footer">
            {review
              ? <Button asChild size="sm" variant="ghost"><Link prefetch={false} href={{ pathname: RESUME_IMPORT_PATH, query: { source: review.sourceId, version: review.versionId } }}>查看核对来源</Link></Button>
              : <Button type="button" size="sm" variant="ghost" onClick={() => setModal({ kind: 'edit', row })}><Pencil aria-hidden="true" />编辑版本</Button>}
            <Button type="button" size="sm" variant="outline" onClick={() => setModal({ kind: 'preview', row })}><ScanText aria-hidden="true" />预览简历</Button>
            {review && <Button type="button" size="sm" variant="ghost" aria-haspopup="dialog"
              onClick={() => setModal({ kind: 'remove', row })}>移除快照</Button>}
          </div>
        </article>})}
      </div> : <Empty icon={FileText} title="存一份可复用的真实履历" text="只收录你确认过的技能和项目证据。可以手动新建，也可以先导入原件，再把核对后的版本带回工作台。" />}
    </section>
    <section className="ws-panel ws-stack">
      <div className="ws-heading"><div><h2>面试准备</h2><p>按岗位整理要验证的经历与反问。不会替你作答或猜测面试流程。</p></div></div>
      {desk.data.jobs.length ? <>
        <SelectField label="选择准备面试的岗位" value={selected?.id ?? ''} onChange={e => setJobId(e.target.value)}
          options={{ '': '请选择岗位', ...Object.fromEntries(desk.data.jobs.map(x => [x.id, x.title + ' · ' + x.company])) }} />
        {selected && <><div className="ws-document ws-pre">{interviewText(selected)}</div>
          <div className="ws-actions"><CopyButton text={interviewText(selected)} label="复制准备清单" notify={desk.notify} /></div></>}
      </> : <Empty icon={ClipboardList} title="还没有可准备的岗位" text="录入一个岗位后，按岗位职责准备面试证据。">
        <Button type="button" variant="outline" onClick={goRadar}>去岗位雷达</Button>
      </Empty>}
    </section>
    {!desk.demo && modal?.kind === 'sync' && <Dialog title="同步本机核对版" onClose={() => setModal(null)}
      subtitle="从最近 100 份核对版中选择要同步或补全的版本。不复制姓名、电话或邮箱字段。">
      <LocalHistoryGate><ReviewedVersionPicker desk={desk} close={() => setModal(null)} /></LocalHistoryGate>
    </Dialog>}
    {modal?.kind === 'edit' && <ResumeForm desk={desk} row={modal.row} close={() => setModal(null)} />}
    {modal?.kind === 'remove' && <Dialog title="移除工作台快照" onClose={() => setModal(null)}>
      <RemoveResume desk={desk} row={modal.row} cancel={() => setModal(null)} close={() => setModal(null)} />
    </Dialog>}
    {modal?.kind === 'preview' && <ResumePreview row={modal.row} desk={desk} close={() => setModal(null)} />}
  </div>
}

function ResumePreview({ row, desk, close }: { row: Resume; desk: Desk; close: () => void }) {
  return <Dialog title="简历预览" subtitle="这是单栏纯文本排版。可下载文本，或在浏览器打印面板选择另存为 PDF。" onClose={close}>
    <ResumePreviewContent row={row} notify={desk.notify} />
  </Dialog>
}

export function ResumePreviewContent({ row, notify }: { row: Resume; notify: Notice }) {
  const text = resumeText(row)
  return <div className="ws-stack">
    <div className="ws-document ws-pre">{text}</div>
    <div className="ws-actions">
      <Button type="button" variant="outline" onClick={() => downloadLocal(text, 'get-jobs-resume.txt')}><Download aria-hidden="true" />下载文本</Button>
      <Button type="button" onClick={() => window.print()}><Printer aria-hidden="true" />打印 / 另存 PDF</Button>
      <CopyButton key={text} label="复制文字" text={text} notify={notify} />
    </div>
    {createPortal(<article className="ws-resume-print" aria-hidden="true">
      <h1>{row.name}</h1>
      {row.target && <p>求职目标：{row.target}</p>}
      {([['简介', row.summary], ['技能', row.skills], ['项目经历', row.evidence]]).map(([label, value]) =>
        value && <section key={label}><h2>{label}</h2><p>{value}</p></section>)}
    </article>, document.body)}
  </div>
}

function RemoveResume({ desk, row, cancel, close }: { desk: Desk; row: Resume; cancel: () => void; close: () => void }) {
  const [error, setError] = useState('')
  const snapshot = !!reviewedSource(row.id)
  const linked = desk.data.jobs.filter(job => job.resumeId === row.id).length
  return <div className="ws-stack">
    <p className="ws-break">{snapshot ? `仅移除「${row.name}」在当前工作台的快照，不删除本机原件、核对版本或历史投递记录。`
      : '删除此简历版本，并取消岗位上的关联和材料核对？岗位和跟进进度仍然保留。'}</p>
    {snapshot && linked > 0 && <p>将解除 {linked} 个岗位的当前简历关联和材料核对，岗位、面试与跟进进度保留。</p>}
    {error && <Message error>{error}</Message>}
    <div className="ws-actions"><Button type="button" variant="outline" onClick={cancel}>{snapshot ? '保留快照' : '保留简历'}</Button>
      <Button type="button" variant="destructive" onClick={() => {
        try {
          desk.change(before => removeWorkspaceResume(before, row))
          desk.notify(snapshot ? '已移除工作台快照，本机核对版和投递历史仍保留。' : '已删除简历版本。')
          close()
        } catch (e) { setError(errorText(e)) }
      }}>{snapshot ? '确认移除快照' : '确认删除简历'}</Button></div>
  </div>
}

function ResumeForm({ desk, row, close }: { desk: Desk; row?: Resume; close: () => void }) {
  const [error, setError] = useState('')
  const [confirm, setConfirm] = useState(false)
  function save(e: FormEvent<HTMLFormElement>) {
    e.preventDefault()
    const form = new FormData(e.currentTarget)
    try {
      const copy = e.nativeEvent instanceof SubmitEvent && (e.nativeEvent.submitter as HTMLButtonElement | null)?.value === 'copy'
      const id = copy ? uuid() : row?.id ?? uuid()
      const next: Resume = { id, name: get(form, 'name'), target: get(form, 'target'), summary: get(form, 'summary'), skills: get(form, 'skills'), evidence: get(form, 'evidence') }
      if (!next.name) throw new Error('请填写简历版本名称。')
      let recheck = false
      desk.change(before => {
        const current = row && !copy ? before.resumes.find(x => x.id === row.id) : undefined
        if (row && !copy && !current) throw new Error('这份简历已被移除。')
        if (current && !sameResumeMaterial(current, row)) throw new Error('这份简历已在别处修改，请重新打开后编辑。')
        if (before.resumes.some(x => x.id !== next.id && x.name === next.name)) throw new Error('简历版本名称已存在，请换个名字。')
        if (!current && before.resumes.length >= LIMITS.resumes) throw new Error('简历版本已达上限。请先导出并整理。')
        recheck = !!current && !sameResumeMaterial(current, next) && before.jobs.some(job => job.resumeId === id)
        return {
          ...before,
          resumes: current ? before.resumes.map(x => x.id === id ? next : x) : [next, ...before.resumes],
          jobs: recheck ? before.jobs.map(job => job.resumeId === id ? resetJobResumePrep(job) : job) : before.jobs,
        }
      })
      desk.notify(recheck ? '简历已保存；关联岗位请重新核对材料。' : '简历版本已保存。'); close()
    } catch (e) { setError(errorText(e)) }
  }
  return <Dialog title={row ? '编辑简历版本' : '新建简历版本'} subtitle="仅保存在当前浏览器。不要录入证件号、密码或其他不需要的敏感信息。" onClose={close}>
    {confirm && row ? <RemoveResume desk={desk} row={row} cancel={() => setConfirm(false)} close={close} /> : <form className="ws-stack" onSubmit={save}>
      <div className="ws-form-grid">
        <TextField label="版本名称" name="name" required maxLength={64} defaultValue={row?.name} placeholder="如：业务系统研发版" />
        <TextField label="目标方向" name="target" maxLength={120} defaultValue={row?.target} />
      </div>
      <AreaField label="个人简介" name="summary" rows={3} maxLength={1200} defaultValue={row?.summary} placeholder="擅长解决哪些问题？最近做过什么？" />
      <TextField label="可证实的技能" name="skills" maxLength={400} defaultValue={row?.skills} placeholder="如：Java、SQL、ERP 业务流程" />
      <AreaField label="项目证据" name="evidence" rows={5} maxLength={RESUME_SECTION_LIMITS.evidence} defaultValue={row?.evidence} placeholder="写清背景、你负责的动作、可核实结果；一段一条。" />
      {error && <Message error>{error}</Message>}
      <div className="ws-heading">
        <div className="ws-actions"><Button type="submit">保存简历版本</Button>
          {row && <Button type="submit" value="copy" variant="outline">另存为新版本</Button>}</div>
        {row && <Button type="button" variant="ghost" onClick={() => { setError(''); setConfirm(true) }}>删除版本</Button>}
      </div>
    </form>}
  </Dialog>
}
