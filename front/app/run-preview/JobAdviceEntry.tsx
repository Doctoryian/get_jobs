'use client'

import { useEffect, useRef, useState } from 'react'
import Link from 'next/link'
import { useRouter } from 'next/navigation'
import { FilePenLine } from 'lucide-react'
import PageHeader from '@/app/components/PageHeader'
import { RESUME_IMPORT_PATH, workspaceHref, workspaceJobHref } from '@/app/workspace/navigation'
import { Message, SelectField, errorText } from '@/app/workspace/ui'
import { Button } from '@/components/ui/button'
import type { JobAdviceRoute } from '@/lib/job-advice'
import { ResumeRequestError, attachReviewedVersionToJob, isResumeId, resumeRequest, reviewedSource, type ResumeImportDetail } from '@/lib/resume-import'
import type { Job, Workspace } from '@/lib/workspace'
import { commitWorkspace } from '@/lib/workspace-store'
import { ResumeAdviceDialog, type ConfirmedReference, type ResumeAdviceSubmit } from './ResumeAdviceDialog'

type ReferenceLookup = { key: string; reference?: ConfirmedReference; error?: string }

export function JobAdviceEntry({ entry, data, ready, workspaceError, versions, loadError, onRetry, submit, onSaved }: {
  entry: JobAdviceRoute; data: Workspace; ready: boolean; workspaceError: string; versions?: ConfirmedReference[]
  loadError: string; onRetry: () => void; submit: ResumeAdviceSubmit; onSaved: (version: ConfirmedReference) => void
}) {
  const router = useRouter()
  const [selectedId, setSelectedId] = useState<string>()
  const [advice, setAdvice] = useState<{ job: Job; base: ConfirmedReference }>()
  const [lookup, setLookup] = useState<ReferenceLookup>()
  const [lookupAttempt, setLookupAttempt] = useState(0)
  const applying = useRef<AbortController | null>(null)
  const job = entry.kind === 'job' && !workspaceError ? data.jobs.find(row => row.id === entry.jobId) : undefined
  const requestedVersion = entry.kind === 'job' ? entry.resumeId : ''
  const carried = data.resumes.some(row => row.id === requestedVersion) ? reviewedSource(requestedVersion) : null
  const recent = carried && versions?.find(item => item.sourceId === carried.sourceId && item.versionId === carried.versionId)
  const older = ready && versions && !loadError && job && job.stage !== 'closed' && !recent ? carried : null
  const { sourceId, versionId } = older ?? {}
  const lookupKey = sourceId && versionId ? `${sourceId}/${versionId}:${lookupAttempt}` : ''
  const result = lookup?.key === lookupKey ? lookup : undefined
  const waiting = lookupKey !== '' && !result
  const carry = recent ?? result?.reference
  const options = result?.reference ? [result.reference, ...(versions ?? [])] : versions ?? []
  const base = selectedId === undefined ? carry : options.find(item => item.versionId === selectedId)
  const baseTip = carry ? (carry === base ? '已带入上一步指定的核对版本，你也可以换一份。' : '已找到原版，保留了你手动选择的底稿。')
    : requestedVersion && !waiting && !result?.error ? '带入的核对版本在本机不可用。若要继续，请手动选择底稿。'
      : '先选择底稿；不会替你选用其他版本。'

  useEffect(() => {
    if (!lookupKey || !sourceId || !versionId) return
    const controller = new AbortController()
    void resumeRequest<ConfirmedReference>(`/${sourceId}/versions/${versionId}/reference`, {
      signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]),
    }).then(reference => {
      if (controller.signal.aborted) return
      if (!reference || reference.sourceId !== sourceId || reference.versionId !== versionId ||
        typeof reference.label !== 'string' || !reference.label.trim() || !Number.isSafeInteger(reference.createdAt)) {
        throw new Error('本机返回的核对版信息不匹配。')
      }
      setLookup({ key: lookupKey, reference })
    }).catch((cause: unknown) => {
      if (controller.signal.aborted) return
      if (cause instanceof ResumeRequestError && cause.status === 404) setLookup({ key: lookupKey })
      else setLookup({ key: lookupKey, error: errorText(cause) })
    })
    return () => controller.abort()
  }, [lookupKey, sourceId, versionId])

  useEffect(() => () => { applying.current?.abort() }, [])

  function closeAdvice() {
    applying.current?.abort()
    setAdvice(undefined)
  }

  async function applyVersion(saved: ConfirmedReference, target: Job) {
    if (!isResumeId(saved.sourceId) || !isResumeId(saved.versionId)) throw new Error('无法确认新简历的来源，未关联岗位。')
    const controller = new AbortController()
    applying.current = controller
    try {
      const detail = await resumeRequest<ResumeImportDetail>(`/${encodeURIComponent(saved.sourceId)}`, {
        signal: AbortSignal.any([controller.signal, AbortSignal.timeout(8000)]),
      })
      if (controller.signal.aborted) return
      const version = detail.versions.find(row => row.id === saved.versionId)
      if (detail.source.id !== saved.sourceId || !version || version.label !== saved.label) {
        throw new Error('未找到刚保存的核对版本，未改动岗位。请在本机简历库核对后重试。')
      }
      commitWorkspace(data => attachReviewedVersionToJob(data, target, saved.sourceId, version))
      setAdvice(undefined)
      router.push(workspaceJobHref(target.id))
    } catch (cause) {
      if (controller.signal.aborted) return
      if (cause instanceof DOMException && cause.name === 'TimeoutError') throw new Error('读取新版简历超时，尚未关联岗位。可稍后重试。')
      throw cause
    } finally {
      if (applying.current === controller) applying.current = null
    }
  }

  return <div className="workspace ws-stack">
    <PageHeader icon={<FilePenLine aria-hidden="true" />} title="按岗位调整简历"
      subtitle="对照这条岗位的要求与真实履历，核对后再决定是否把新版用于投递准备。"
      workspaceSection="个人求职 / 简历材料"
      actions={<Button asChild variant="outline"><Link href={job ? workspaceJobHref(job.id) : workspaceHref('radar')} prefetch={false}>
        {job ? '返回岗位详情' : '返回岗位雷达'}</Link></Button>} />
    {workspaceError ? <Message error>{workspaceError}</Message>
      : entry.kind === 'invalid' ? <Message error>岗位链接无效。请从岗位详情重新打开简历对照。</Message>
        : !ready ? <p className="ws-muted" role="status">正在读取当前浏览器的工作台…</p>
          : !job || job.stage === 'closed' ? <Message error>找不到可调整的岗位。它可能已归档、被删除或不在当前浏览器。</Message>
            : <section className="ws-panel ws-stack" aria-label="岗位简历调整">
              <div><h2 className="ws-break">{job.title}</h2><p className="ws-muted ws-break">{job.company}</p></div>
              <Message>只在本机对照，不连接招聘网站。保存新版不会关联岗位；选用后也不会打招呼、投递或修改求职进度。</Message>
              {loadError ? <div className="ws-stack"><Message error>{loadError}</Message>
                <div><Button type="button" variant="outline" onClick={onRetry}>重新读取简历版本</Button></div>
              </div> : !versions ? <p className="ws-muted" role="status">正在读取本机核对版本…</p> : <>
                {waiting && <p className="ws-muted" role="status">正在从本机简历库核实原版本…</p>}
                {result?.error && <div className="ws-stack">
                  <Message error>读取原版本未完成。{result.error}</Message>
                  <div><Button type="button" variant="outline" onClick={() => setLookupAttempt(attempt => attempt + 1)}>
                    重试读取原版本
                  </Button></div>
                </div>}
                {options.length > 0 ? <>
                  <SelectField
                    label="已确认的简历版本"
                    tip={baseTip}
                    value={base?.versionId ?? ''}
                    options={{ '': '请选择版本', ...Object.fromEntries(options.map(item => [item.versionId, `${item.label} · ${item.versionId.slice(0, 8)}`])) }}
                    onChange={event => setSelectedId(event.target.value)}
                  />
                  <div><Button type="button" disabled={!base} onClick={() => { if (base) setAdvice({ job, base }) }}>打开简历对照</Button></div>
                </> : !waiting && !result?.error && <div className="ws-stack">
                  <p>还没有本机已确认版本。请先导入并核对，再打开对照。</p>
                  <div><Button asChild variant="outline"><Link href={RESUME_IMPORT_PATH} prefetch={false}>导入并核对简历</Link></Button></div>
                </div>}
              </>}
            </section>}
    {advice && <ResumeAdviceDialog base={advice.base} jobs={[advice.job]} submit={submit} onClose={closeAdvice} onSaved={onSaved}
      onUse={saved => applyVersion(saved, advice.job)} useLabel="关联新版并返回岗位" />}
  </div>
}
