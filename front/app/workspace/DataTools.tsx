'use client'

import { useRef, useState } from 'react'
import { Download, ShieldCheck } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { LIMITS, parseWorkspace, type Workspace } from '@/lib/workspace'
import { captureWorkspaceCheckpoint, clearWorkspace, replaceWorkspace, WorkspaceChangedError, type WorkspaceCheckpoint } from '@/lib/workspace-store'
import { Checkbox, Dialog, Field, Message, downloadLocal, errorText, type Desk } from './ui'

export function DataTools({ desk, close, damaged, resetView }: { desk: Desk; close: () => void; damaged: boolean; resetView: () => void }) {
  const [backup, setBackup] = useState<{ data: Workspace; checkpoint: WorkspaceCheckpoint }>()
  const [agree, setAgree] = useState(false)
  const [clearing, setClearing] = useState<WorkspaceCheckpoint>()
  const [error, setError] = useState('')
  const loadToken = useRef(0)
  const backupInput = useRef<HTMLInputElement>(null)
  const clearTrigger = useRef<HTMLButtonElement>(null)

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
      {backup && <div className="ws-panel ws-stack">
        <p>备份含 {backup.data.jobs.length} 个岗位、{backup.data.resumes.length} 份简历。</p>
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
