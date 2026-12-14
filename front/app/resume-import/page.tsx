'use client'

import { Suspense, useEffect, useState, type FormEvent } from 'react'
import Link from 'next/link'
import { useSearchParams } from 'next/navigation'
import { ArrowLeft, Download, FileCheck2, FileText, ScanText } from 'lucide-react'
import PageHeader from '@/app/components/PageHeader'
import { RESUME_IMPORT_PATH, useRouteHash, workspaceHref } from '@/app/workspace/navigation'
import { AreaField, Checkbox, Empty, Message, TextField, downloadLocal, errorText } from '@/app/workspace/ui'
import { PageHelpTip } from '@/app/workspace/UsageGuide'
import { Button } from '@/components/ui/button'
import { readJobAttachmentHash } from '@/lib/job-advice'
import {
  adoptReviewedVersion, isResumeId, MAX_RESUME_BYTES, RESUME_API, resumeFields, resumeRequest, ResumeRequestError,
  type DraftFields, type ResumeField, type ResumeImportDetail, type ResumeSource, type ResumeVersion,
} from '@/lib/resume-import'
import { commitWorkspace } from '@/lib/workspace-store'
import { ResumeAttachmentEntry } from './ResumeAttachmentEntry'

const choices = Object.entries(resumeFields) as [ResumeField, typeof resumeFields[ResumeField]][]
const methodLabel = { 'pdf-text': 'PDF 文字层', ocr: '本机 OCR', manual: '待手动补录' }
const warnings: Record<string, string> = {
  OCR_UNAVAILABLE: '部分页面没有可用的本机 OCR。你仍可看原件并手动填入。',
  OCR_EMPTY: '部分页面未识别到文字。请对照原件手动填入。',
  OCR_TIME_LIMIT: '部分页面超过识别时间，未继续处理。请手动补全。',
  TEXT_TRUNCATED: '部分识别文本达到长度限制，内容可能不完整。',
  MULTI_COLUMN: '同一行发现多个字段，可能为多栏排版，请重点检查字段归属。',
  CONFLICTING_FIELDS: '找到不一致的候选值，系统已留空，不替你选择。',
  REVIEW_FIELDS: '有候选值格式异常或太长，已留空等待你核对。',
}

function ResumeImportContent() {
  const params = useSearchParams()
  const linkedSource = params.get('source') ?? ''
  const linkedVersion = params.get('version') ?? ''
  const [sources, setSources] = useState<ResumeSource[]>([])
  const [detail, setDetail] = useState<ResumeImportDetail | null>(null)
  const [selected, setSelected] = useState<string>('')
  const [fields, setFields] = useState<DraftFields>({})
  const [file, setFile] = useState<File | null>(null)
  const [uploadKey, setUploadKey] = useState(0)
  const [label, setLabel] = useState('')
  const [confirmed, setConfirmed] = useState(false)
  const [busy, setBusy] = useState('')
  const [loading, setLoading] = useState(true)
  const [feedback, setFeedback] = useState<{ text: string; error: boolean; pdfDiagnostic?: string } | null>(null)

  useEffect(() => {
    const controller = new AbortController()
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(7000)])
    async function load() {
      try {
        const list = await resumeRequest<ResumeSource[]>('', { signal })
        if (controller.signal.aborted) return
        setSources(list)
        const targetSourceId = isResumeId(linkedSource) ? linkedSource : (list[0]?.id ?? '')
        if (targetSourceId) {
          const result = await resumeRequest<ResumeImportDetail>('/' + targetSourceId, { signal })
          if (controller.signal.aborted) return
          setDetail(result)
          setFields(result.draft)
          setLabel('')
          setConfirmed(false)
          const defaultVersion = result.versions.some(version => version.id === linkedVersion)
            ? linkedVersion
            : (result.versions[0]?.id ?? '')
          setSelected(defaultVersion)
        }
      } catch (error) {
        if (!controller.signal.aborted) setFeedback({ text: errorText(error), error: true })
      } finally {
        if (!controller.signal.aborted) setLoading(false)
      }
    }
    void load()
    return () => controller.abort()
  }, [linkedSource, linkedVersion])

  function updateDetail(result: ResumeImportDetail) {
    setDetail(result)
    setFields(result.draft)
    setLabel('')
    setSelected('')
    setConfirmed(false)
  }

  async function run(message: string, action: () => Promise<void>) {
    setBusy(message)
    setFeedback(null)
    try {
      await action()
    } catch (error) {
      setFeedback({ text: errorText(error), error: true })
    } finally {
      setBusy('')
    }
  }

  function upload(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!file) return
    if (!/\.(pdf|png|jpe?g)$/i.test(file.name) || file.size === 0 || file.size > MAX_RESUME_BYTES) {
      setFeedback({ text: '请选择非空的 PDF、PNG 或 JPG 文件，大小不超过 8 MB。', error: true })
      return
    }
    void run('正在本机识别…', async () => {
      const form = new FormData()
      form.set('file', file)
      let result: ResumeImportDetail
      try {
        result = await resumeRequest<ResumeImportDetail>('', { method: 'POST', body: form })
      } catch (error) {
        if (!/\.pdf$/i.test(file.name) || !(error instanceof ResumeRequestError) || error.status !== 503) throw error
        setFeedback({
          text: '本机暂时无法识别 PDF。可在下方改选 PNG 或 JPG，或不上传原件，先手工新建简历版本。',
          error: true,
          pdfDiagnostic: error.message,
        })
        return
      }
      updateDetail(result)
      setSources(list => [result.source, ...list].slice(0, 100))
      setFile(null)
      setUploadKey(key => key + 1)
      setFeedback({ text: '原件已保存。请对照来源核对和补全，再生成简历版本。', error: false })
    })
  }

  function open(id: string) {
    if (!isResumeId(id)) return
    void run('正在打开简历…', async () => updateDetail(await resumeRequest<ResumeImportDetail>('/' + id)))
  }

  function saveDraft() {
    if (!detail) return
    void run('正在保存待核稿…', async () => {
      const fieldsSaved = await resumeRequest<DraftFields>('/' + detail.source.id + '/draft', {
        method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ fields }),
      })
      setFields(fieldsSaved)
      setDetail({ ...detail, draft: fieldsSaved })
      setConfirmed(false)
      setFeedback({ text: '已保存待核稿；岗位工作台还不能选择它。', error: false })
    })
  }

  function confirmVersion(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!detail || !confirmed) return
    void run('正在保存核对版本…', async () => {
      const version = await resumeRequest<ResumeVersion>('/' + detail.source.id + '/versions', {
        method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ label, confirmed, fields }),
      })
      setDetail({ ...detail, versions: [version, ...detail.versions] })
      setSelected(version.id)
      setConfirmed(false)
      setLabel('')
      setFeedback({ text: '已生成只读版本。需要时再把它添加到岗位工作台。', error: false })
    })
  }

  function applyVersion(version: ResumeVersion) {
    if (!detail) return
    try {
      let message = '已在岗位工作台添加核对快照，可在岗位详情中选择它。'
      commitWorkspace(data => {
        const next = adoptReviewedVersion(data, detail.source.id, version)
        if (next === data) message = '工作台已保存相同的核对快照。'
        else if (next.resumes.length === data.resumes.length) message = '已补全工作台快照，请重新核对关联岗位的材料。'
        return next
      })
      setFeedback({ text: message, error: false })
    } catch (error) {
      setFeedback({ text: errorText(error), error: true })
    }
  }

  function downloadOriginal() {
    if (!detail) return
    const source = detail.source
    void run('正在读取原件…', async () => {
      const response = await fetch(RESUME_API + '/' + source.id + '/original', {
        cache: 'no-store', redirect: 'error', signal: AbortSignal.timeout(15_000),
      })
      if (response.status === 401) throw new Error('本地授权已失效。请刷新并重新授权后，再下载原件。')
      if (!response.ok) throw new Error('本机原件未下载，请检查服务后重试。')
      downloadLocal(await response.blob(), source.name)
    })
  }

  const version = detail?.versions.find(item => item.id === selected)
  const disabled = !!busy || loading

  return <div className="workspace ws-stack">
    <PageHeader title="导入与核对简历" icon={<ScanText aria-hidden="true" />}
      workspaceSection="个人求职 / 简历材料"
      subtitle="导入原件，检查自动填写的内容，再保存可用于岗位准备的版本。不需要 AI，也不会向招聘平台发送文件。"
      actions={<Button asChild variant="outline"><Link href={workspaceHref('materials')} prefetch={false}><ArrowLeft aria-hidden="true" />返回简历材料</Link></Button>} />
    <ol aria-label="导入步骤" className="ws-actions text-sm">
      <li className="ws-pill" aria-current={!detail ? 'step' : undefined}>1 · 导入原件</li>
      <li className="ws-pill" aria-current={detail && !version ? 'step' : undefined}>2 · 核对文字</li>
      <li className="ws-pill" aria-current={version ? 'step' : undefined}>3 · 保存版本</li>
    </ol>
    <PageHelpTip title="本页操作说明：3 步导入并确认本机简历原件" items={[
      '第 1 步：选择不超过 8 MB（PDF 最多 8 页）的原件文件并点「识别并保存原件」，文字型 PDF 与图片均在本机解析，不依赖外部 AI。',
      '第 2 步：对照原件逐项核对自动填入的建议字段，缺失或识别偏差可直接手工修改。',
      '第 3 步：填写版本名并勾选确认后保存，再按需点「加入工作台」；之后在工作台编辑文本副本不会改写已确认的原件版本。',
    ]} />
    {loading && <p role="status" className="ws-muted">正在读取本机简历库…</p>}
    {busy && <p role="status" className="ws-muted">{busy}</p>}
    {feedback && <Message error={feedback.error}>{feedback.text}</Message>}
    {feedback?.pdfDiagnostic && <div className="ws-stack">
      <div className="ws-actions">
        <Button asChild variant="outline"><Link href={workspaceHref('materials')} prefetch={false}>去手工录入简历</Link></Button>
      </div>
      <details className="ws-disclosure">
        <summary>查看本机诊断</summary>
        <p className="ws-muted ws-break">{feedback.pdfDiagnostic}</p>
      </details>
    </div>}

    <section className="ws-panel ws-stack">
      <div className="ws-heading"><div><h2>选择简历原件</h2><p>PDF、PNG 或 JPG；文件不超过 8 MB，PDF 不超过 8 页。</p></div></div>
      <form className="ws-actions items-end" onSubmit={upload}>
        <TextField key={uploadKey} label="简历文件" type="file" accept=".pdf,.png,.jpg,.jpeg" disabled={disabled}
          onChange={event => { setFile(event.target.files?.[0] ?? null); setFeedback(null) }} />
        <Button type="submit" disabled={disabled || !file}><ScanText aria-hidden="true" />识别并保存原件</Button>
      </form>
      <p className="ws-muted text-sm">原件与版本保存在本机数据库，不随浏览器工作台备份导出。只上传你希望在本机保留的资料。</p>
      {sources.length > 0 && <details open className="space-y-3">
        <summary className="cursor-pointer font-medium">最近导入的原件（{sources.length}）</summary>
        <ul className="ws-lines">
          {sources.map(source => <li key={source.id} className="flex flex-wrap items-center justify-between gap-3">
            <span className="ws-break">{source.name}</span>
            <Button type="button" size="sm" variant="outline" disabled={disabled} onClick={() => open(source.id)}
              aria-label={'打开 ' + source.name}>打开记录</Button>
          </li>)}
        </ul>
      </details>}
    </section>

    {!detail && <Empty icon={FileText} title="导入后在这里核对" text="自动填写的是建议，不是已验证的经历。没有识别到的内容可以手动填入。" />}
    {detail && <section className="ws-panel ws-stack">
      <div className="ws-heading">
        <div className="min-w-0"><h2>核对识别内容</h2><p className="ws-break">{detail.source.name}</p></div>
        <Button type="button" size="sm" variant="outline" disabled={disabled} onClick={downloadOriginal}><Download aria-hidden="true" />下载本机原件</Button>
      </div>
      {detail.recognition.warnings.map(warning => <p className="ws-muted text-sm" key={warning}>{warnings[warning] ?? '有内容需要你手动核对。'}</p>)}
      <details className="space-y-3">
        <summary className="cursor-pointer font-medium">查看识别原文与页码</summary>
        {detail.recognition.pages.map(page => <div key={page.number} className="ws-document min-w-0">
          <h3 className="mb-2">第 {page.number} 页 · {methodLabel[page.method]}</h3>
          <p className="ws-pre ws-break">{page.text || '未读取到文字，请查看原件。'}</p>
        </div>)}
      </details>
      <form className="ws-stack" onSubmit={confirmVersion}>
        <div className="ws-form-grid">
          {choices.map(([key, spec]) => {
            const suggestion = detail.recognition.suggestions[key]
            const value = fields[key] ?? ''
            const origin = suggestion ? '第 ' + suggestion.page + ' 页 · ' + methodLabel[suggestion.method] : ''
            const tip = suggestion
              ? (value === suggestion.value ? '识别自' + origin + '，请核对' : '已偏离识别值，原始建议来自' + origin)
              : (value ? '人工填写，保存版本前请核对' : '可选，尚未自动填写')
            const field = {
              label: spec.label, tip, maxLength: spec.max, value, disabled,
              onChange: (event: React.ChangeEvent<HTMLInputElement | HTMLTextAreaElement>) => {
                setFields(now => ({ ...now, [key]: event.target.value }))
                setConfirmed(false)
              },
            }
            return spec.rows > 1 ? <AreaField key={key} {...field} rows={spec.rows} /> : <TextField key={key} {...field} />
          })}
        </div>
        <TextField label="核对版本名称" maxLength={64} value={label} disabled={disabled}
          onChange={event => setLabel(event.target.value)} placeholder="例如：数据质量工程师版" />
        <Checkbox checked={confirmed} disabled={disabled} onChange={event => setConfirmed(event.target.checked)}>
          我已对照原件核对这份资料，自动识别错误和缺漏已处理。
        </Checkbox>
        <div className="ws-actions">
          <Button type="button" variant="outline" onClick={saveDraft} disabled={disabled}>保存待核稿</Button>
          <Button type="submit" disabled={disabled || !confirmed || !label.trim() || !Object.values(fields).some(value => value.trim())}>
            <FileCheck2 aria-hidden="true" />保存核对版本
          </Button>
        </div>
      </form>
    </section>}

    {!!detail?.versions.length && <section className="ws-panel ws-stack">
      <div className="ws-heading"><div><h2>已核对版本</h2><p>已保存的版本只读；修订会生成新版本。</p></div></div>
      <div className="ws-actions">
        {detail.versions.map(item => <Button type="button" key={item.id} size="sm" variant="outline" disabled={disabled}
          aria-pressed={selected === item.id} onClick={() => setSelected(item.id)}>{item.label}</Button>)}
      </div>
      {version && <>
        <dl className="ws-document space-y-3" aria-label="只读核对版本">
          <div><dt className="ws-muted">版本名称</dt><dd className="ws-break font-medium">{version.label}</dd></div>
          {choices.map(([key, spec]) => version.fields[key] && <div key={key}><dt className="ws-muted">{spec.label}</dt>
            <dd className="ws-pre ws-break">{version.fields[key]}</dd></div>)}
        </dl>
        <p className="ws-muted text-sm">加入工作台会保留目标、简介、技能和完整的项目、工作、教育经历，不复制原件、姓名、手机号或邮箱字段。再次添加可补全旧版截断的经历。</p>
        <div className="ws-actions">
          <Button type="button" onClick={() => applyVersion(version)} disabled={disabled}>添加到岗位工作台</Button>
          <Button type="button" variant="outline" disabled={disabled} onClick={() => {
            setFields({ ...version.fields })
            setConfirmed(false)
            setLabel('')
            setFeedback({ text: '已用该版本填入待核稿，不会修改已保存的版本。', error: false })
          }}>用此版作修订草稿</Button>
        </div>
      </>}
    </section>}
  </div>
}

export default function ResumeImportPage() {
  const hash = useRouteHash(RESUME_IMPORT_PATH)
  const attachment = readJobAttachmentHash(hash)
  if (attachment) return <ResumeAttachmentEntry key={hash} entry={attachment} />
  return <Suspense fallback={<p role="status" className="text-sm">正在打开简历导入…</p>}><ResumeImportContent /></Suspense>
}
