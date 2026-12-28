'use client'

import { usePathname } from 'next/navigation'
import Link from 'next/link'
import { useEffect, useState, type FormEvent, type ReactNode } from 'react'
import { LockKeyhole } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { isToolPage, LOCAL_PREVIEW_PATH, RESUME_IMPORT_PATH, useRouteHash, workspaceHref, workspaceJobHref } from '@/app/workspace/navigation'
import { readJobAdviceHash, readJobAttachmentHash } from '@/lib/job-advice'
import PageHeader from './PageHeader'

type Stage = 'checking' | 'unavailable' | 'setup' | 'locked' | 'authorized'
const SESSION = '/api/local-access/session'

async function readSession(signal?: AbortSignal): Promise<Stage> {
  const response = await fetch(SESSION, { cache: 'no-store', redirect: 'error', signal })
  if (!response.ok) return 'unavailable'
  const result = await response.json()
  if (result?.configured !== true) return result?.configured === false ? 'setup' : 'unavailable'
  return result.authorized === true ? 'authorized' : 'locked'
}

type Target = 'resume' | 'preview' | 'settings' | 'history' | 'desktop'

function GuardedTool({ children, target }: { children: ReactNode; target: Target }) {
  const [stage, setStage] = useState<Stage>('checking')
  const [code, setCode] = useState('')
  const [error, setError] = useState('')
  const [busy, setBusy] = useState(false)
  const forResume = target === 'resume'
  const forPreview = target === 'preview'
  const forHistory = target === 'history'
  const forDesktop = target === 'desktop'
  const hash = useRouteHash(forResume ? RESUME_IMPORT_PATH : forHistory ? '/' : LOCAL_PREVIEW_PATH)
  const jobRoute = forResume ? readJobAttachmentHash(hash) : forPreview ? readJobAdviceHash(hash) : null
  const jobId = jobRoute?.kind === 'job' ? jobRoute.jobId : ''

  useEffect(() => {
    const controller = new AbortController()
    const check = () => {
      const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(6000)])
      void readSession(signal).then((result) => {
        if (!controller.signal.aborted) setStage(result)
      }).catch(() => {
        if (!controller.signal.aborted) setStage('unavailable')
      })
    }
    check()
    window.addEventListener('focus', check)
    return () => {
      controller.abort()
      window.removeEventListener('focus', check)
    }
  }, [])

  async function authorize(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    setBusy(true)
    setError('')
    try {
      const response = await fetch(SESSION, {
        method: 'POST', cache: 'no-store', redirect: 'error', signal: AbortSignal.timeout(6000),
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ code }),
      })
      if (response.status === 503) {
        setStage('setup')
      } else if (response.ok && (await response.json()).authorized === true) {
        setStage('authorized')
      } else {
        setError(response.status === 401 ? '访问码不正确。' : '无法完成授权，请检查本机服务。')
      }
    } catch {
      setError('无法连接本机服务，请检查后重试。')
    } finally {
      setCode('')
      setBusy(false)
    }
  }

  async function retry() {
    setStage('checking')
    setError('')
    try {
      setStage(await readSession(AbortSignal.timeout(6000)))
    } catch {
      setStage('unavailable')
    }
  }

  if (stage === 'authorized') return children

  return <div className={forHistory || forDesktop ? 'ws-stack' : 'space-y-6'}>
    {forDesktop ? <p className="ws-muted">解锁后即可管理这台电脑的应用设置。</p>
      : forHistory ? <p className="ws-muted">解锁后才能查看本机保存的记录，不会登录招聘平台。</p>
      : <PageHeader icon={<LockKeyhole aria-hidden="true" />} title="本地授权"
      workspaceSection={forResume || jobId ? '个人求职 / 简历材料' : forPreview ? '个人求职 / 本机试跑' : undefined}
      actions={target !== 'settings' ? <Button asChild variant="outline">
        <Link href={jobId ? workspaceJobHref(jobId) : workspaceHref(forResume ? 'materials' : 'today')}
          prefetch={false}>{jobId ? '返回岗位详情' : forResume ? '返回简历材料' : '返回今天'}</Link>
      </Button> : undefined}
      subtitle={forResume ? jobId ? '解锁后可预览核对版并另存附件，不会连接招聘网站。'
        : '导入和查看简历原件需要验证本机会话。手工编辑简历版本不受影响。'
        : forPreview ? jobId ? '岗位与已核对简历只在本机对照，解锁后再选择版本，不会连接招聘网站。'
          : '试跑和简历版本保存在这台电脑上。解锁后可以查看记录，不会连接招聘网站。'
          : '仅解锁这台电脑上的渠道和设置。手工整理岗位、简历和进度不需要授权。'} />}
    <Card className="max-w-lg">
      <CardContent className="space-y-4 pt-6">
        {stage === 'checking' && <p role="status" className="text-sm text-muted-foreground">正在检查本机授权…</p>}
        {stage === 'unavailable' && <>
          <p role="status" className="text-sm">未连接到本机 Get Jobs 服务，请确认后端已启动，并从后端提供的本机地址打开。</p>
          <Button type="button" variant="outline" onClick={retry}>重新检查</Button>
        </>}
        {stage === 'setup' && <>
          <p role="status" className="text-sm">尚未设置本地访问码。在后端启动环境中设置 <code className="break-all">GETJOBS_LOCAL_ACCESS_CODE</code>（32–128 个可见 ASCII 字符，建议用随机串），重启后返回此处。</p>
          <Button type="button" variant="outline" onClick={retry}>重新检查</Button>
        </>}
        {stage === 'locked' && <form className="space-y-4" onSubmit={authorize} autoComplete="off">
          <div className="space-y-2">
            <Label htmlFor="local-access-code">本地访问码</Label>
            <Input id="local-access-code" type="password" autoComplete="new-password" required
              aria-describedby="local-access-help"
              minLength={32} maxLength={128} value={code} disabled={busy}
              onChange={(event) => setCode(event.target.value)} />
            <p id="local-access-help" className="text-sm text-muted-foreground">
              在 Get Job 桌面窗口点「复制访问码」，提示成功后按 Ctrl+V 粘贴。复制失败时，检查剪贴板权限后再点一次，也可以手动输入本机访问码。不要把访问码发给他人。
            </p>
          </div>
          {error && <p role="alert" className="text-sm text-destructive">{error}</p>}
          <Button type="submit" disabled={busy}>{busy ? '正在授权…' : '解锁此浏览器'}</Button>
        </form>}
      </CardContent>
    </Card>
  </div>
}

export function LocalHistoryGate({ children }: { children: ReactNode }) {
  return <GuardedTool target="history">{children}</GuardedTool>
}

export function LocalDesktopSettingsGate({ children }: { children: ReactNode }) {
  return <GuardedTool target="desktop">{children}</GuardedTool>
}

export default function LocalAccessGate({ children }: { children: ReactNode }) {
  const path = usePathname().replace(/\/$/, '')
  const target = path === RESUME_IMPORT_PATH ? 'resume' : path === LOCAL_PREVIEW_PATH ? 'preview' : isToolPage(path) ? 'settings' : null
  return target ? <GuardedTool key={target} target={target}>{children}</GuardedTool> : children
}
