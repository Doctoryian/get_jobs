'use client'

import { useRef, useState } from 'react'
import { Database, Download, Loader2, RefreshCw, ShieldCheck, Upload } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { LIMITS, parseWorkspace, type Workspace } from '@/lib/workspace'
import {
  captureWorkspaceCheckpoint,
  clearWorkspace,
  fetchWorkspaceMirror,
  isWorkspaceMirrorEnabled,
  replaceWorkspace,
  setWorkspaceMirrorEnabled,
  syncWorkspaceMirrorNow,
  WorkspaceChangedError,
  type WorkspaceCheckpoint,
} from '@/lib/workspace-store'
import { Checkbox, Dialog, Field, Message, downloadLocal, errorText, type Desk } from './ui'

export function DataTools({ desk, close, damaged, resetView }: { desk: Desk; close: () => void; damaged: boolean; resetView: () => void }) {
  const [backup, setBackup] = useState<{ data: Workspace; checkpoint: WorkspaceCheckpoint; sourceLabel?: string }>()
  const [agree, setAgree] = useState(false)
  const [clearing, setClearing] = useState<WorkspaceCheckpoint>()
  const [error, setError] = useState('')
  const [mirrorStatus, setMirrorStatus] = useState('')
  const [mirrorBusy, setMirrorBusy] = useState<'save' | 'load' | null>(null)
  const [autoMirror, setAutoMirror] = useState(() => isWorkspaceMirrorEnabled())
  const loadToken = useRef(0)
  const backupInput = useRef<HTMLInputElement>(null)
  const clearTrigger = useRef<HTMLButtonElement>(null)

  async function saveToLocalDb() {
    setError('')
    setMirrorStatus('')
    setMirrorBusy('save')
    try {
      const res = await syncWorkspaceMirrorNow(desk.data)
      setMirrorStatus(`已镜像到本机 SQLite 数据库（${res.jobsCount} 个岗位、${res.resumesCount} 份简历，更新于 ${res.updatedAt || '刚刚'}）。`)
    } catch (cause) {
      setError(errorText(cause))
    } finally {
      setMirrorBusy(null)
    }
  }

  async function loadFromLocalDb() {
    const token = ++loadToken.current
    setAgree(false); setBackup(undefined); setError(''); setMirrorStatus('')
    setClearing(undefined)
    setMirrorBusy('load')
    try {
      const checkpoint = captureWorkspaceCheckpoint()
      const res = await fetchWorkspaceMirror()
      if (loadToken.current !== token) return
      if (!res.exists || !res.rawJson) {
        setMirrorStatus('本机 SQLite 数据库中尚无工作台镜像。点击左侧「同步到本机数据库」即可创建。')
        return
      }
      const data = parseWorkspace(res.rawJson)
      setBackup({
        data,
        checkpoint,
        sourceLabel: res.updatedAt ? `本机数据库镜像（更新于 ${res.updatedAt}）` : '本机数据库镜像',
      })
    } catch (cause) {
      if (loadToken.current === token) setError(errorText(cause))
    } finally {
      if (loadToken.current === token) setMirrorBusy(null)
    }
  }

  function toggleAutoMirror(checked: boolean) {
    setAutoMirror(checked)
    setWorkspaceMirrorEnabled(checked)
    setMirrorStatus(checked ? '已开启自动镜像：后续工作台变动会在 1.5 秒后静默同步至本机 SQLite。' : '已关闭自动镜像，你仍可随时手动点击同步。')
    if (checked && !damaged) {
      void syncWorkspaceMirrorNow(desk.data).then(res => {
        setMirrorStatus(`已开启自动镜像并完成首次同步（${res.jobsCount} 个岗位、${res.resumesCount} 份简历）。`)
      }).catch(() => { /* ignore if server offline */ })
    }
  }

  async function readFile(file?: File) {
    const token = ++loadToken.current
    setAgree(false); setBackup(undefined); setError('')
    setClearing(undefined)
    if (!file) return
    try {
      if (file.size > LIMITS.bytes * 3) throw new Error('备份文件过大。')
      const checkpoint = captureWorkspaceCheckpoint()
      const data = parseWorkspace(await file.text())
      if (loadToken.current === token) setBackup({ data, checkpoint })
    } catch (e) {
      if (loadToken.current === token) setError(errorText(e))
    }
  }

  function resetBackup() {
    loadToken.current++
    setBackup(undefined); setAgree(false)
    if (backupInput.current) backupInput.current.value = ''
  }

  function startClear() {
    try {
      const checkpoint = captureWorkspaceCheckpoint()
      resetBackup()
      setError('')
      setClearing(checkpoint)
    } catch (cause) {
      setError(errorText(cause))
    }
  }

  function cancelClear() {
    setClearing(undefined)
    requestAnimationFrame(() => clearTrigger.current?.focus())
  }

  function writeFailed(cause: unknown, recover: () => void, instruction: string) {
    if (cause instanceof WorkspaceChangedError) {
      recover()
      setError(`${cause.message}${instruction}`)
    } else setError(errorText(cause))
  }

  return <Dialog title="本机数据管理" subtitle="工作台数据与 Get Jobs 平台数据库独立。换浏览器、换端口或清理浏览数据后，原记录不会自动出现。" onClose={close}>
    <div className="ws-stack">
      <div className="ws-message"><ShieldCheck size={17} aria-hidden="true" /><span>备份是明文，可能包含简历和个人信息。仅在自己的设备上保存或恢复，不要公开分享。</span></div>
      {!damaged && <div className="ws-actions"><Button type="button" variant="outline" onClick={() => {
        try { downloadLocal(JSON.stringify(desk.data), 'get-jobs-workspace-' + desk.today + '.json', 'application/json;charset=utf-8') }
        catch (e) { setError(errorText(e)) }
      }}><Download aria-hidden="true" />下载工作台备份</Button></div>}
      <Field label="选择本机备份（JSON）" tip="预览并确认覆盖之前，不会更改任何记录。">
        {binding => <input {...binding} ref={backupInput} className="ws-control ws-file" type="file" accept=".json,application/json" onChange={e => readFile(e.target.files?.[0])} />}
      </Field>
      <section className="ws-panel ws-stack" aria-label="本机数据库镜像备份">
        <div className="ws-heading">
          <div>
            <h3><Database size={16} aria-hidden="true" />本机数据库镜像（SQLite 防丢同步）</h3>
            <p className="ws-muted">将浏览器工作台同步到本机 SQLite，换浏览器、换端口或清理缓存后可随时一键找回，不上传云端。</p>
          </div>
        </div>
        <div className="ws-actions">
          {!damaged && (
            <Button type="button" variant="outline" disabled={mirrorBusy !== null} onClick={() => void saveToLocalDb()}>
              {mirrorBusy === 'save' ? <Loader2 className="animate-spin" aria-hidden="true" /> : <Upload aria-hidden="true" />}
              同步到本机数据库
            </Button>
          )}
          <Button type="button" variant="outline" disabled={mirrorBusy !== null} onClick={() => void loadFromLocalDb()}>
            {mirrorBusy === 'load' ? <Loader2 className="animate-spin" aria-hidden="true" /> : <RefreshCw aria-hidden="true" />}
            从本机数据库读取预览
          </Button>
        </div>
        <Checkbox checked={autoMirror} onChange={e => toggleAutoMirror(e.target.checked)}>
          每次修改工作台后自动镜像到本机 SQLite 数据库（仅本机存储）
        </Checkbox>
        {mirrorStatus && <Message>{mirrorStatus}</Message>}
      </section>
      {backup && <div className="ws-panel ws-stack">
        <p>{backup.sourceLabel ? `${backup.sourceLabel}：` : ''}备份含 {backup.data.jobs.length} 个岗位、{backup.data.resumes.length} 份简历。</p>
        {(backup.data.openings.length > 0 || backup.data.candidates.length > 0) && <p className="ws-muted">旧版历史记录会随备份一起恢复，不在求职工作台中展示。</p>}
        <Checkbox checked={agree} onChange={e => setAgree(e.target.checked)}>我确认使用这份备份覆盖当前工作台。</Checkbox>
        <Button type="button" disabled={!agree} onClick={() => {
          try { replaceWorkspace(backup.data, backup.checkpoint); resetView(); desk.notify('已从备份恢复工作台。'); close() }
          catch (cause) {
            writeFailed(cause, () => { resetBackup(); backupInput.current?.focus() }, '请重新选择备份文件，再核对和确认。')
          }
        }}>恢复备份</Button>
      </div>}
      {error && <Message error>{error}</Message>}
      <div className="ws-separator" />
      {clearing ? <div className="ws-stack">
        <p>确认清空此浏览器的工作台记录和筛选（含旧版保留记录）？不会删除平台配置、登录状态或本机数据库中的简历原件和核对版本。</p>
        <div className="ws-actions"><Button type="button" variant="outline" onClick={cancelClear}>取消</Button>
          <Button type="button" variant="destructive" onClick={() => {
            try { clearWorkspace(clearing); resetView(); desk.notify('本机工作台已清空。'); close() }
            catch (cause) { writeFailed(cause, cancelClear, '若仍要清空，请重新确认。') }
          }}>确认清空工作台</Button></div>
      </div> : <div className="ws-actions"><Button ref={clearTrigger} type="button" variant="ghost" onClick={startClear}>清空本机工作台</Button></div>}
    </div>
  </Dialog>
}
