'use client'

import { useEffect, useRef, useState } from 'react'
import { ArrowDownToLine, Database, LoaderCircle } from 'lucide-react'
import { LocalHistoryGate } from '@/app/components/LocalAccessGate'
import { Button } from '@/components/ui/button'
import { SOURCES, addJobs, type Platform } from '@/lib/workspace'
import { IMPORT_SIZE, fetchPlatformJobs } from '@/lib/workspace-sources'
import { Checkbox, Dialog, Message, SelectField, errorText, type Desk } from './ui'

const options = { boss: SOURCES.boss, liepin: SOURCES.liepin, '51job': SOURCES['51job'], zhilian: SOURCES.zhilian }

export function ImportJobs({ desk, close }: { desk: Desk; close: () => void }) {
  return <Dialog title="导入本机岗位记录" subtitle="只读取当前数据库的岗位历史，不登录招聘平台，不运行采集，也不投递。" onClose={close}>
    <LocalHistoryGate><HistoryPicker desk={desk} /></LocalHistoryGate>
  </Dialog>
}

function HistoryPicker({ desk }: { desk: Desk }) {
  const [source, setSource] = useState<Platform>('boss')
  const [page, setPage] = useState(1)
  const [rows, setRows] = useState<Awaited<ReturnType<typeof fetchPlatformJobs>>>()
  const [picked, setPicked] = useState<string[]>([])
  const [loading, setLoading] = useState(false)
  const [error, setError] = useState('')
  const [report, setReport] = useState('')
  const request = useRef<AbortController | null>(null)
  useEffect(() => () => request.current?.abort(), [])

  async function load(next: number) {
    request.current?.abort()
    const controller = new AbortController()
    request.current = controller
    setLoading(true); setError(''); setReport(''); setRows(undefined); setPicked([])
    try {
      const result = await fetchPlatformJobs(window.location.origin, source, next, AbortSignal.any([controller.signal, AbortSignal.timeout(7500)]))
      setPage(next); setRows(result)
    } catch (e) {
      if (!controller.signal.aborted) {
        setError(e instanceof TypeError || (e instanceof DOMException && e.name === 'TimeoutError')
          ? '无法读取本机服务。请检查后端是否运行，也可以先手动录入。' : errorText(e))
      }
    } finally {
      if (request.current === controller && !controller.signal.aborted) setLoading(false)
    }
  }

  function ingest() {
    if (!rows) return
    try {
      let result = ''
      desk.change(before => {
        const next = addJobs(before.jobs, rows.jobs.filter(x => picked.includes(x.id)))
        result = `导入 ${next.added} 条，跳过 ${next.duplicates} 条重复记录。`
        if (next.refreshedSources) result += ` 已补充 ${next.refreshedSources} 条来源投递线索，未改变本人记录。`
        return { ...before, jobs: next.jobs }
      })
      setError(''); setReport(result); setPicked([])
    } catch (e) { setError(errorText(e)) }
  }

  return <div className="ws-stack">
      <div className="ws-heading ws-inline-filter">
        <SelectField label="选择来源" options={options} value={source} disabled={loading} onChange={e => {
          setSource(e.target.value as Platform); setRows(undefined); setPage(1); setPicked([]); setError(''); setReport('')
        }} />
        <Button type="button" variant="outline" disabled={loading} onClick={() => load(1)}>
          {loading ? <LoaderCircle aria-hidden="true" className="animate-spin" /> : <Database aria-hidden="true" />}{loading ? '读取中…' : '预览本机记录'}
        </Button>
      </div>
      {error && <Message error>{error}</Message>}
      {report && <Message>{report}</Message>}
      {rows && <>
        <div className="ws-heading"><div><h3>第 {page} 页 · {rows.jobs.length} 条可选</h3><p>{rows.skipped ? '已跳过 ' + rows.skipped + ' 条缺少必要字段的记录。' : '选择需要纳入工作台的岗位。'}</p></div>
          {!!rows.jobs.length && <Checkbox checked={picked.length === rows.jobs.length} onChange={e => setPicked(e.target.checked ? rows.jobs.map(x => x.id) : [])}>选择本页全部</Checkbox>}</div>
        {rows.jobs.length ? <ul className="ws-lines ws-import-list">
          {rows.jobs.map(row => <li key={row.id}>
            <Checkbox checked={picked.includes(row.id)} onChange={e => setPicked(e.target.checked ? [...picked, row.id] : picked.filter(x => x !== row.id))}>
              <span><strong>{row.title}</strong><span className="ws-import-company">{row.company}{row.location ? ' · ' + row.location : ''}</span></span>
            </Checkbox>
            <div className="ws-actions">
              {row.sourceApplied && <span className="ws-pill ws-pill-warm">来源标记已投递</span>}
              <span className="ws-pill">{row.salary || '未注明薪资'}</span>
            </div>
          </li>)}
        </ul> : <p className="ws-muted">{rows.available ? '这一页没有可用岗位，可以换一个来源，或返回手动录入。'
          : '当前数据库未保存这个来源的岗位历史。可换一个来源或返回手动录入。'}</p>}
        <div className="ws-heading">
          <div className="ws-actions">
            <Button type="button" size="sm" variant="outline" disabled={page < 2 || loading} onClick={() => load(page - 1)}>上一页</Button>
            <Button type="button" size="sm" variant="outline" disabled={loading || (rows.total !== null ? page * IMPORT_SIZE >= rows.total : rows.jobs.length + rows.skipped < IMPORT_SIZE)} onClick={() => load(page + 1)}>下一页</Button>
          </div>
          <Button type="button" disabled={!picked.length || loading} onClick={ingest}><ArrowDownToLine aria-hidden="true" />导入所选（{picked.length}）</Button>
        </div>
      </>}
  </div>
}
