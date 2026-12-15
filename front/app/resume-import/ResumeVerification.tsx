'use client'

import { useEffect, useRef, useState } from 'react'
import { Message, errorText } from '@/app/workspace/ui'
import { Button } from '@/components/ui/button'
import { resumeOrigins, type AttachmentContactField } from '@/lib/resume-attachment'
import { MAX_RESUME_BYTES, resumeRequest, type ResumeImportDetail, type ResumeVersion } from '@/lib/resume-import'

export function SentenceSources({ version, pages }: {
  version: ResumeVersion; pages: ResumeImportDetail['recognition']['pages']
}) {
  const [limit, setLimit] = useState(10)
  const facts = resumeOrigins(version.fields, pages)
  if (!facts.length) return null
  const unmatched = facts.filter(row => !row.sources.length).length
  return <details className="ws-disclosure">
    <summary>逐句核对出处 · {facts.length} 句 · {unmatched} 句需本人核实</summary>
    <div className="ws-stack pt-3">
      <p className="ws-muted ws-break">核对版「{version.label}」。仅比对原件识别出的完整句子，不证明经历属实。换行、手工补充或识别误差都可能找不到原句。</p>
      <ul className="ws-stack" aria-label="核对版逐句出处">
        {facts.slice(0, limit).map(fact => <li className="ws-job ws-stack min-w-0" key={fact.label + fact.index}>
          <p className="text-sm font-medium">{fact.label} · 第 {fact.index} 句</p>
          <p className="ws-pre ws-break">{fact.text}</p>
          {fact.sources.length ? <div className="ws-actions">{fact.sources.map(source =>
            <span className="ws-pill" key={source.number}>原件第 {source.number} 页 · {source.method === 'ocr' ? '本机 OCR，需复核' : 'PDF 文字层'}</span>)}</div>
            : <p className="ws-muted">仅见于核对版 · 原件未找到完整句，请本人核实</p>}
        </li>)}
      </ul>
      {facts.length > limit && <Button type="button" size="sm" variant="outline" onClick={() => setLimit(n => n + 10)}>继续核对后面的句子</Button>}
    </div>
  </details>
}

const segments = { experience: '工作经历', evidence: '项目经历', education: '教育经历' } as const
const verdicts = { matched: '文字一致', different: '内容有差异', missing: '未找到该段', unrecorded: '核对版未填写', unreadable: '无法核实' } as const
type ExportCheck = {
  readable: boolean; complete: boolean; pages: number; headerMatches: boolean
  sections: Record<keyof typeof segments, keyof typeof verdicts>
}

export function ExportVerification({ sourceId, versionId, included }: {
  sourceId: string; versionId: string; included: readonly AttachmentContactField[]
}) {
  const active = useRef<AbortController | null>(null)
  const [file, setFile] = useState<File>()
  const [result, setResult] = useState<ExportCheck>()
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  useEffect(() => () => active.current?.abort(), [])

  async function verify() {
    if (!file || active.current) return
    if (!/\.pdf$/i.test(file.name) || file.size === 0 || file.size > MAX_RESUME_BYTES) {
      setError('请选择不超过 8 MB 的非空 PDF。')
      return
    }
    const controller = new AbortController()
    active.current = controller
    setBusy(true)
    setResult(undefined)
    setError('')
    try {
      const form = new FormData()
      form.append('file', file, 'attachment.pdf')
      for (const key of included) form.append('include', key)
      const check = await resumeRequest<ExportCheck>(`/${sourceId}/versions/${versionId}/verify-export`, {
        method: 'POST', body: form, signal: AbortSignal.any([controller.signal, AbortSignal.timeout(45000)]),
      })
      if (controller.signal.aborted) return
      if (!check || !Number.isInteger(check.pages) || check.pages < 1 || check.pages > 8 ||
          [check.readable, check.headerMatches, check.complete].some(value => typeof value !== 'boolean') ||
          !Object.keys(segments).every(key => {
            const value = check.sections?.[key as keyof typeof segments]
            return Object.hasOwn(verdicts, value) && (!check.complete || value === 'matched')
          }) || (check.complete && (!check.headerMatches || !check.readable))) throw new Error('回读结果不完整，请重新核对。')
      setResult(check)
    } catch (cause) {
      if (!controller.signal.aborted) setError(cause instanceof TypeError || cause instanceof DOMException
        ? '本机回读未完成，请检查服务后重试。' : errorText(cause))
    } finally {
      active.current = null
      if (!controller.signal.aborted) setBusy(false)
    }
  }

  return <section className="ws-job ws-stack" aria-label="核对导出的 PDF">
    <div><h3>核对导出的 PDF</h3>
      <p className="ws-muted">选中刚另存的文件，再点本机回读。只在本机比对该版本、当前勾选的个人信息和三段经历，不新增简历记录，不调用 AI。限 8 MB、8 页。</p></div>
    <div className="ws-actions">
      <input className="w-full min-w-0 max-w-full text-sm sm:w-auto" type="file" accept=".pdf,application/pdf" aria-label="选择已导出的 PDF"
        disabled={busy} onChange={event => { setFile(event.target.files?.[0]); setError(''); setResult(undefined) }} />
      <Button type="button" size="sm" variant="outline" disabled={!file || busy} onClick={() => void verify()}>
        {busy ? '正在本机核对…' : '本机回读并核对'}
      </Button>
    </div>
    {error && <Message error>{error}</Message>}
    {result && <div className="ws-stack" role="status">
      <strong>{result.complete ? '三段经历与当前成稿文字一致' : result.readable ? '未通过完整核对，请检查原文和页眉页脚' : '无法可靠核对，请另存带文字层的 PDF'} · {result.pages} 页</strong>
      <div className="ws-actions">{(Object.keys(segments) as (keyof typeof segments)[]).map(key =>
        <span key={key} className={'ws-pill ' + (result.sections[key] === 'matched' ? 'ws-pill-green' : 'ws-pill-warm')}>
          {segments[key]} · {verdicts[result.sections[key]]}
        </span>)}</div>
      <p className="ws-muted">个人信息栏：{!result.readable ? '无法核实' : result.headerMatches ? '与当前选择一致' : '与当前选择不同'}。文字核对不能识别排版遮挡、图片内容或正文中另写的联系方式，发送前请再打开文件查看。</p>
    </div>}
  </section>
}
