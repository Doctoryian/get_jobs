'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import Link from 'next/link'
import { ArrowLeft, Download, FileCheck2, Printer } from 'lucide-react'
import PageHeader from '@/app/components/PageHeader'
import { DESKTOP_WORKSPACE, workspaceHref, workspaceJobHref } from '@/app/workspace/navigation'
import { Checkbox, Message, downloadLocal, errorText } from '@/app/workspace/ui'
import { Button } from '@/components/ui/button'
import type { JobAdviceRoute } from '@/lib/job-advice'
import { applicationResume, applicationResumeText, attachmentContactFields, type ApplicationResume, type AttachmentContactField } from '@/lib/resume-attachment'
import { resumeFields, resumeRequest, reviewedSource, type ResumeImportDetail, type ResumeVersion } from '@/lib/resume-import'
import { bossPostingId } from '@/lib/workspace'
import { useBossWorkspace } from '@/lib/workspace-store'
import { ExportVerification, SentenceSources } from './ResumeVerification'

export function ResumeAttachmentEntry({ entry }: { entry: JobAdviceRoute }) {
  const { data, ready, error, statusPending } = useBossWorkspace(false)
  const job = entry.kind === 'job' ? data.jobs.find(row => row.id === entry.jobId) : undefined
  const checking = !DESKTOP_WORKSPACE && job?.source === 'boss' && bossPostingId(job.url) && statusPending
  const snapshot = entry.kind === 'job' ? data.resumes.find(row => row.id === entry.resumeId) : undefined
  const review = snapshot ? reviewedSource(snapshot.id) : null

  return <div className="workspace ws-stack">
    <PageHeader title="准备投递附件" icon={<FileCheck2 aria-hidden="true" />} workspaceSection="个人求职 / 简历材料"
      subtitle={job?.sourceClosed || checking ? '先核对本机记录中的岗位状态。' : '预览当前核对版，选择要带的联系方式，再另存文件并自行投递。'}
      actions={<Button asChild variant="outline"><Link href={job ? workspaceJobHref(job.id) : workspaceHref('radar')} prefetch={false}>
        <ArrowLeft aria-hidden="true" />{job ? '返回岗位详情' : '返回岗位雷达'}</Link></Button>} />
    {error ? <Message error>{error}</Message> : entry.kind === 'invalid' ? <Message error>投递附件链接无效。请从岗位详情重新打开。</Message>
      : !ready ? <p className="ws-muted" role="status">正在读取当前浏览器的工作台…</p>
        : checking ? <p role="status">正在核对本机岗位状态…</p>
        : job?.sourceClosed ? <Message>该岗位已关闭，已暂停准备投递附件。</Message>
        : !job || job.stage === 'closed' || job.stage === 'rejected' ? <Message error>找不到可准备附件的岗位。它可能已归档、已拒绝、被移除或不在当前浏览器。</Message>
          : !snapshot || !review ? <Message error>所选核对版不在当前工作台。请返回岗位重新选择；不会自动换用其他版本。</Message>
            : <section className="ws-panel ws-stack" aria-label="当前投递材料">
              <div><p className="ws-kicker">用于这个岗位</p><h2 className="ws-break">{job.title}</h2>
                <p className="ws-muted ws-break">{job.company} · 核对版：{snapshot.name}</p></div>
              <ReviewedAttachment key={snapshot.id + ':' + snapshot.name} sourceId={review.sourceId} versionId={review.versionId} label={snapshot.name} />
            </section>}
  </div>
}

type VersionLoad = { version: ResumeVersion; pages: ResumeImportDetail['recognition']['pages']; error?: never } | { error: string; version?: never }

function ReviewedAttachment({ sourceId, versionId, label }: { sourceId: string; versionId: string; label: string }) {
  const [result, setResult] = useState<VersionLoad>()
  const [included, setIncluded] = useState<AttachmentContactField[]>([])
  const activeRead = useRef<AbortController | null>(null)

  const readVersion = useCallback(() => {
    activeRead.current?.abort()
    const controller = new AbortController()
    activeRead.current = controller
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(8000)])
    void resumeRequest<ResumeImportDetail>(`/${encodeURIComponent(sourceId)}`, { signal }).then(detail => {
      if (controller.signal.aborted) return
      const version = detail.source.id === sourceId ? detail.versions.find(row => row.id === versionId && row.label === label) : undefined
      if (!version) throw new Error('本机简历库没有这份确切的核对版。请回岗位重新选择，不会改用别的版本。')
      setResult({ version, pages: detail.recognition?.pages ?? [] })
    }).catch(cause => {
      if (controller.signal.aborted) return
      const message = cause instanceof TypeError || (cause instanceof DOMException && cause.name === 'TimeoutError')
        ? '未能读取本机核对版。请检查本机服务后重试。' : errorText(cause)
      setResult({ error: message })
    })
  }, [sourceId, versionId, label])

  useEffect(() => {
    readVersion()
    return () => { activeRead.current?.abort() }
  }, [readVersion])

  if (!result) return <p className="ws-muted" role="status">正在读取当前核对版…</p>
  if (!result.version) return <>
    <Message error>{result.error}</Message>
    <div><Button type="button" variant="outline" onClick={() => { setResult(undefined); readVersion() }}>重新读取核对版</Button></div>
  </>

  const fields = result.version.fields
  const paper = applicationResume(fields, included)
  if (!paper.sections.length) return <Message error>这份核对版没有可打印的经历或岗位方向。请先在简历材料补充内容并另存。</Message>
  const available = attachmentContactFields.filter(field => !!fields[field]?.trim())

  return <>
    <fieldset className="ws-stack min-w-0">
      <legend className="font-semibold">这次要带的个人信息</legend>
      {available.length ? <div className="ws-actions">
        {available.map(field => <Checkbox key={field} checked={included.includes(field)} onChange={event => {
          const checked = event.target.checked
          setIncluded(previous => checked ? [...previous, field] : previous.filter(key => key !== field))
        }}>在附件中包含{resumeFields[field].label}</Checkbox>)}
      </div> : <p className="ws-muted">这份核对版没有填写姓名、电话或邮箱。</p>}
      <p className="ws-muted">个人信息默认不选；只控制上面列出的独立字段。请也检查简介或经历正文是否有你不想分享的内容。</p>
    </fieldset>
    <SentenceSources version={result.version} pages={result.pages} />
    <section className="ws-stack" aria-label="投递附件文件">
      <div className="ws-actions">
        <Button type="button" onClick={() => window.print()}><Printer aria-hidden="true" />打印 / 另存 PDF</Button>
        <Button type="button" variant="outline" onClick={() => downloadLocal(applicationResumeText(paper), 'get-jobs-application-resume.txt')}>
          <Download aria-hidden="true" />下载同内容文本</Button>
      </div>
      <p className="ws-muted">保存前核对下方预览。在打印面板选「另存为 PDF」，建议关闭页眉和页脚。只生成文件，不上传或改变求职进度。</p>
      <ExportVerification key={included.join(',')} sourceId={sourceId} versionId={versionId} included={included} />
      <article className="ws-document ws-stack ws-attachment-preview" aria-label="投递附件预览"><PaperContents resume={paper} /></article>
    </section>
    {createPortal(<article className="ws-resume-print ws-attachment-print" aria-hidden="true"><PaperContents resume={paper} print /></article>, document.body)}
  </>
}

function PaperContents({ resume, print = false }: { resume: ApplicationResume; print?: boolean }) {
  const Heading = print ? 'h1' : 'h3'
  const Subheading = print ? 'h2' : 'h4'
  return <>
    <header className="ws-attachment-heading">
      <Heading className="ws-pre ws-break">{resume.heading}</Heading>
      {resume.contacts.map(row => <p className="ws-pre ws-break" key={row.field}>{row.label}：{row.value}</p>)}
    </header>
    {resume.sections.map(row => <section key={row.field}>
      <Subheading>{row.label}</Subheading><p className="ws-pre ws-break">{row.value}</p>
    </section>)}
  </>
}
