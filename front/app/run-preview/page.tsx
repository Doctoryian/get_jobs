'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import Link from 'next/link'
import { CalendarDays, PlayCircle } from 'lucide-react'
import PageHeader from '@/app/components/PageHeader'
import { LOCAL_PREVIEW_PATH, RESUME_IMPORT_PATH, useRouteHash, workspaceHref } from '@/app/workspace/navigation'
import { Checkbox, Message, SelectField, TextField, errorText } from '@/app/workspace/ui'
import { PageHelpTip } from '@/app/workspace/UsageGuide'
import { Button } from '@/components/ui/button'
import { readJobAdviceHash, readOfferDecisionHash } from '@/lib/job-advice'
import { APPLICATION_SIGNALS, JOB_STAGES, SOURCES, simulationLocalHolds, type Job, type Source } from '@/lib/workspace'
import { readWorkspaceSnapshot, useWorkspace } from '@/lib/workspace-store'
import { JobAdviceEntry } from './JobAdviceEntry'
import { ResumeAdviceDialog, type ConfirmedReference } from './ResumeAdviceDialog'
import { SearchCyclePanel, type CycleInput, type SearchCycle } from './SearchCyclePanel'

const API = '/api/local-preview'
const MAX_JOBS = 12
const STALE_PLAN = '工作台记录有变化，请重新预览这批岗位。'
const holdLabels = { ...APPLICATION_SIGNALS, interview: '本机已有面试记录' }
const RUN_STATES = {
  PREPARED: '待开始', RUNNING: '试跑中', COMPLETED: '试跑结束',
  CANCELLED: '已停止', INTERRUPTED: '中断待核对', FAILED: '本机执行失败',
} as const
const ACTIONS = { GREETING: '模拟打招呼', APPLICATION: '模拟投递' } as const
const OUTCOMES = {
  QUEUED: '待模拟', SIMULATED: '模拟完成', SKIPPED: '已跳过',
  NEEDS_REVIEW: '待核实', CANCELLED: '已取消', FAILED: '本机失败',
} as const
const reportStates = ['SIMULATED', 'SKIPPED', 'NEEDS_REVIEW', 'CANCELLED', 'FAILED'] as const
type ActionKind = keyof typeof ACTIONS
type Outcome = keyof typeof OUTCOMES
type Run = { id: string; state: keyof typeof RUN_STATES; versionLabel: string; createdAt: number }
type Action = { ordinal: number; jobId: string; title: string; company: string; source: Source; kind: ActionKind; state: Outcome; reason: string }
type Overview = { mode: string; day: string; timeZone: string; versions: ConfirmedReference[]; runs: Run[]; cycle: SearchCycle }
type RunView = { mode: string; run: Run; actions: Action[] }
type CycleChange = { mode: string; cycle: SearchCycle; stoppedRun: RunView | null }
type Report = { mode: string; day: string; timeZone: string; totals: Record<ActionKind, Partial<Record<Outcome, number>>> }

function hasStaleQueue(run: RunView, jobs: Job[], held: ReturnType<typeof simulationLocalHolds>) {
  const byId = new Map(jobs.map(job => [job.id, job]))
  return run.actions.some(action => {
    if (action.state !== 'QUEUED') return false
    const job = byId.get(action.jobId)
    return job?.stage !== 'saved' || job.sourceApplied || held.has(job.id)
  })
}

async function request<T extends { mode: string }>(path: string, init?: RequestInit): Promise<T> {
  const response = await fetch(API + path, { cache: 'no-store', redirect: 'error', ...init,
    signal: init?.signal ? AbortSignal.any([init.signal, AbortSignal.timeout(8000)]) : AbortSignal.timeout(8000),
  }).catch(() => { throw new Error('未收到本机回复。先刷新已保存的记录，核对结果后再重试。') })
  if (response.status === 401) throw new Error('本地授权已失效，请刷新并重新解锁。')
  if (path === '/workspace' && response.status === 404) throw new Error('当前不是本机试跑服务。请使用专用启动方式后再打开。')
  if (!response.ok) {
    const body: unknown = await response.json().catch(() => null)
    const message = body && typeof body === 'object' && 'message' in body ? body.message : null
    throw new Error(typeof message === 'string' ? message : '本机试跑未能完成此操作。')
  }
  const result = await response.json() as T
  if (result.mode !== 'SIMULATION') throw new Error('无法确认本机模拟模式，未继续。')
  return result
}

const route = (id: string, suffix = '') => `/runs/${encodeURIComponent(id)}${suffix}`
const post = (data: unknown): RequestInit =>
  ({ method: 'POST', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(data) })

function submitAdvice<T extends { mode: string }>(path: string, data: unknown) {
  return request<T>(path, post(data))
}

function time(value: number, timeZone: string) {
  return new Intl.DateTimeFormat('zh-CN', { dateStyle: 'short', timeStyle: 'short', timeZone }).format(value)
}

export default function RunPreviewPage() {
  const { data, ready, error: workspaceError } = useWorkspace()
  const hash = useRouteHash(LOCAL_PREVIEW_PATH)
  const adviceEntry = readJobAdviceHash(hash)
  const offerEntry = readOfferDecisionHash(hash)
  const targeted = adviceEntry !== null
  const [overview, setOverview] = useState<Overview>()
  const [report, setReport] = useState<Report>()
  const [run, setRun] = useState<RunView>()
  const [selectedVersion, setSelectedVersion] = useState('')
  const [selectedJobs, setSelectedJobs] = useState<string[]>([])
  const [query, setQuery] = useState('')
  const [limit, setLimit] = useState(10)
  const [reportRequest, setReportRequest] = useState({ day: '' })
  const [edited, setEdited] = useState(false)
  const [error, setError] = useState('')
  const [reportError, setReportError] = useState('')
  const [working, setWorking] = useState(false)
  const [advice, setAdvice] = useState<{ base: ConfirmedReference; jobs: Job[] }>()
  const [nextVersion, setNextVersion] = useState('')
  const overviewLoad = useRef<AbortController | null>(null)
  const inFlight = useRef(false)
  const runRequest = useRef(0)
  const runId = run?.run.id
  const runState = run?.run.state
  const day = reportRequest.day

  const loadOverview = useCallback(() => {
    overviewLoad.current?.abort()
    const controller = new AbortController()
    overviewLoad.current = controller
    void request<Overview>('/workspace', { signal: controller.signal }).then(value => {
      if (controller.signal.aborted) return
      if (typeof value.cycle?.paused !== 'boolean') throw new Error('本机试跑服务需要更新，才能识别 Offer 暂停状态。')
      setOverview(value)
      setReportRequest(previous => previous.day ? previous : { day: value.day })
    }).catch(cause => { if (!controller.signal.aborted) setError(errorText(cause)) })
  }, [])

  useEffect(() => {
    loadOverview()
    return () => { overviewLoad.current?.abort() }
  }, [loadOverview])

  // A manual refresh requests the same date again and cancels any superseded read.
  const refreshReport = useCallback(() => setReportRequest(previous => ({ day: previous.day })), [])

  useEffect(() => {
    if (targeted || !reportRequest.day) return
    const controller = new AbortController()
    void request<Report>(`/report?day=${encodeURIComponent(reportRequest.day)}`, { signal: controller.signal }).then(value => {
      if (controller.signal.aborted) return
      setReport(value)
      setReportError('')
    }).catch(cause => { if (!controller.signal.aborted) setReportError(errorText(cause)) })
    return () => controller.abort()
  }, [reportRequest, targeted])

  useEffect(() => {
    if (targeted || !runId || runState !== 'RUNNING') return
    const controller = new AbortController()
    let timer: ReturnType<typeof setTimeout>
    const update = async () => {
      if (inFlight.current) { timer = setTimeout(update, 850); return }
      const revision = runRequest.current
      try {
        const value = await request<RunView>(route(runId), { signal: controller.signal })
        if (controller.signal.aborted) return
        if (revision !== runRequest.current) { timer = setTimeout(update, 850); return }
        setRun(value)
        if (value.run.state === 'RUNNING') timer = setTimeout(update, 850)
        else {
          setOverview(before => withRun(before, value.run))
          refreshReport()
        }
      } catch (cause) {
        if (!controller.signal.aborted && revision === runRequest.current) setError(errorText(cause))
      }
    }
    timer = setTimeout(update, 850)
    return () => { controller.abort(); clearTimeout(timer) }
  }, [refreshReport, runId, runState, targeted])

  const version = overview?.versions.find(item => item.versionId === selectedVersion)
  const chosen = data.jobs.filter(job => selectedJobs.includes(job.id))
  const held = simulationLocalHolds(data)
  const heldSelection = chosen.filter(job => held.has(job.id)).length
  const needle = query.trim().toLowerCase()
  const jobs = data.jobs.filter(job => `${job.title} ${job.company}`.toLowerCase().includes(needle))
    .sort((left, right) => Number(right.stage === 'saved') - Number(left.stage === 'saved'))
  const queueSize = run?.actions.filter(action => action.state === 'QUEUED').length ?? 0
  const staleQueue = run?.run.state === 'PREPARED' && hasStaleQueue(run, data.jobs, held)
  const active = overview?.runs.find(item => item.state === 'RUNNING')

  async function show(path: string, init?: RequestInit) {
    if (inFlight.current) return
    inFlight.current = true
    runRequest.current++
    setWorking(true)
    setError('')
    try {
      const value = await request<RunView>(path, init)
      setRun(value)
      setOverview(before => withRun(before, value.run))
      setEdited(false)
      refreshReport()
    } catch (cause) {
      setError(errorText(cause))
    } finally {
      inFlight.current = false
      setWorking(false)
    }
  }

  function prepare() {
    if (!version || chosen.length === 0) return
    const latest = readWorkspaceSnapshot()
    if (latest.error) { setError(latest.error); return }
    const excluded = simulationLocalHolds(latest.data)
    const eligible = latest.data.jobs.filter(job => selectedJobs.includes(job.id) && !excluded.has(job.id))
    if (!eligible.length) { setError('所选岗位不进入试跑，请核对本机记录后重新选择。'); return }
    setNextVersion('')
    // Only the allowed job metadata and IDs stay local in the plan; no JD, links, or resume text.
    const jobs = eligible.map(({ id, title, company, source, stage, sourceApplied }) => ({ id, title, company, source, stage, sourceApplied }))
    void show('/runs', post({ sourceId: version.sourceId, versionId: version.versionId, jobs }))
  }

  function start() {
    if (!run || runState !== 'PREPARED' || !queueSize || edited || overview?.cycle.paused) return
    const latest = readWorkspaceSnapshot()
    if (latest.error) { setError(latest.error); return }
    if (hasStaleQueue(run, latest.data.jobs, simulationLocalHolds(latest.data))) { setError(STALE_PLAN); return }
    void show(route(run.run.id, '/start'), post({}))
  }

  function retainVersion(saved: ConfirmedReference) {
    overviewLoad.current?.abort()
    setOverview(before => before ? {
      ...before, versions: [saved, ...before.versions.filter(item => item.versionId !== saved.versionId)].slice(0, 100),
    } : before)
  }

  function useRevision(saved: ConfirmedReference, jobId: string) {
    setSelectedVersion(saved.versionId)
    setSelectedJobs([jobId])
    setNextVersion(saved.versionId)
    setQuery('')
    setLimit(10)
    setEdited(true)
    setAdvice(undefined)
  }

  async function changeCycle(action: 'accept' | 'resume', input: CycleInput) {
    if (inFlight.current) throw new Error('正在更新批次，请稍等。')
    inFlight.current = true
    runRequest.current++
    setWorking(true)
    setError('')
    try {
      const value = await request<CycleChange>(`/search-cycle/${action}`, post(input))
      overviewLoad.current?.abort()
      const stopped = value.stoppedRun
      setOverview(before => {
        const updated = stopped ? withRun(before, stopped.run) : before
        return updated ? { ...updated, cycle: value.cycle } : updated
      })
      if (stopped) setRun(before => before?.run.id === stopped.run.id ? stopped : before)
      refreshReport()
    } finally {
      inFlight.current = false
      setWorking(false)
    }
  }

  if (adviceEntry) return <JobAdviceEntry key={hash} entry={adviceEntry} data={data} ready={ready} workspaceError={workspaceError}
    versions={overview?.versions} loadError={error} onRetry={() => { setError(''); loadOverview() }} submit={submitAdvice} onSaved={retainVersion} />

  return <div className="workspace ws-stack">
    <PageHeader icon={<PlayCircle aria-hidden="true" />} title="本机试跑" subtitle="选好简历和岗位，先看计划，再逐项演练。"
      workspaceSection="个人求职 / 今天"
      actions={<Button asChild variant="outline"><Link href={workspaceHref(offerEntry ? 'pipeline' : 'today')} prefetch={false}>
        {offerEntry ? '返回求职进度' : '返回今天'}
      </Link></Button>} />
    <Message>仅本机模拟。不联系招聘平台、不发消息、不投递，也不改求职进度。</Message>
    <PageHelpTip title="本页操作说明：如何安全演练一批投递计划" items={[
      '先选定一份「已确认的简历版本」，再勾选最多 12 个本机收录的岗位（仅已收藏且无重复投递线索的岗位会进入模拟队列）。',
      '点击「预览本批」先看系统给出的可执行与跳过原因，确认无误后再手动启动试跑；随时可点停止，中断项会在下次标为待核实。',
      '若已实际接受某份 Offer，可在「Offer 与试跑状态」确认暂停；暂停状态保存在本机 SQLite，恢复需再次手动确认。',
    ]} />
    {error && <Message error>{error}</Message>}
    {!overview && <section className="ws-panel ws-stack">
      <h2>{error ? '未连接本机试跑服务' : '正在读取本机试跑'}</h2>
      {error && <>
        <p className="ws-muted">准备好前端静态构建后，从项目根目录运行 <code className="break-words">gradlew.bat --offline runLocalPreview</code>。不要用旧的投递入口代替。</p>
        <div><Button type="button" variant="outline" onClick={() => { setError(''); loadOverview() }}>重新检查</Button></div>
      </>}
    </section>}
    {overview && <>
      {(!offerEntry || ready) && <SearchCyclePanel key={offerEntry ? hash : 'offer'} entry={offerEntry}
        cycle={overview.cycle} offers={data.jobs.filter(job => job.stage === 'offer')} submit={changeCycle} busy={working} />}
      <section className="ws-panel ws-stack">
        <div><p className="ws-kicker">第 1 步</p><h2>选择简历和岗位</h2>
          <p className="ws-muted">最多选择 12 个岗位。已收藏的岗位可试跑，未筛选或已有投递记录的岗位会说明原因。</p></div>
        {overview.versions.length ? <SelectField
          label="已确认的简历版本"
          value={selectedVersion}
          disabled={working}
          options={{ '': '请选择版本', ...Object.fromEntries(overview.versions.map(item => [item.versionId, `${item.label} · ${time(item.createdAt, overview.timeZone)} · ${item.versionId.slice(0, 8)}`])) }}
          onChange={event => { setSelectedVersion(event.target.value); setEdited(true) }}
        /> : <Message>还没有已确认的简历版本。请先导入并核对简历。</Message>}
        {!overview.versions.length && <div><Button asChild variant="outline"><Link href={RESUME_IMPORT_PATH} prefetch={false}>去确认简历</Link></Button></div>}
        {workspaceError && <Message error>{workspaceError}</Message>}
        {ready && !workspaceError && data.jobs.length === 0 && <div className="ws-stack">
          <p className="ws-muted">这个浏览器还没有收录岗位。</p>
          <div><Button asChild variant="outline"><Link href={workspaceHref('radar')} prefetch={false}>去岗位雷达</Link></Button></div>
        </div>}
        {ready && !workspaceError && data.jobs.length > 0 && <fieldset className="ws-stack min-w-0" disabled={working}>
          <legend className="font-semibold">本机已收录岗位</legend>
          <TextField label="搜索岗位或公司" value={query} onChange={event => { setQuery(event.target.value); setLimit(10) }} />
          {!jobs.length && <p className="ws-muted">没有匹配的岗位。</p>}
          {jobs.slice(0, limit).map(job => {
            const hold = held.get(job.id)
            return <Checkbox key={job.id} checked={selectedJobs.includes(job.id)}
              disabled={!selectedJobs.includes(job.id) && chosen.length >= MAX_JOBS}
              onChange={event => { const checked = event.target.checked; setSelectedJobs(before =>
                checked ? [...before, job.id] : before.filter(id => id !== job.id)); setEdited(true) }}>
              <span className="min-w-0 break-words">{job.title} · {job.company} <span className="ws-muted">（{JOB_STAGES[job.stage]}）</span>
                {hold && <span className="block ws-muted">{holdLabels[hold]} · 不进入试跑</span>}
              </span>
            </Checkbox>
          })}
          {jobs.length > limit && <div><Button type="button" variant="outline" onClick={() => setLimit(value => value + 10)}>显示更多岗位</Button></div>}
        </fieldset>}
        <div className="ws-actions">
          <Button type="button" disabled={working || !version || chosen.length === heldSelection} onClick={prepare}>预览本批</Button>
          <Button type="button" variant="outline" disabled={working || !version || chosen.length === 0}
            onClick={() => { if (version) setAdvice({ base: version, jobs: chosen }) }}>按岗位调整简历</Button>
          <span className="ws-muted" aria-live="polite">已选 {chosen.length} / {MAX_JOBS} 个{heldSelection > 0 && `，其中 ${heldSelection} 个不进入试跑`}</span>
        </div>
        {nextVersion && nextVersion === selectedVersion &&
          <Message>{heldSelection === chosen.length && heldSelection > 0 ? '已选用新版。当前所选岗位只用于简历对照，不进入试跑。'
            : '已选用新版。点击「预览本批」核对下一轮；不会自动启动。'}</Message>}
      </section>
      <section className="ws-panel ws-stack">
        <div><p className="ws-kicker">第 2 步</p><h2>预览与结果</h2></div>
        {active && active.id !== runId && <div className="ws-actions">
          <span>有一批正在试跑。</span>
          <Button type="button" variant="outline" disabled={working} onClick={() => void show(route(active.id))}>查看运行中的批次</Button>
        </div>}
        {!run && <p className="ws-muted">先预览一批岗位，或打开下面的历史记录。</p>}
        {run && <>
          <p role="status" className="break-words">{RUN_STATES[run.run.state]} · 简历：{run.run.versionLabel} · {run.actions.length} 项模拟动作</p>
          {runState === 'PREPARED' && <div className="ws-actions">
            <Button type="button" disabled={working || !ready || !!workspaceError || queueSize === 0 || edited || staleQueue || overview.cycle.paused}
              onClick={start}>启动本机试跑</Button>
            {overview.cycle.paused ? <span className="ws-muted">已暂停。恢复本机求职后才可启动。</span>
              : staleQueue ? <span className="ws-muted">{STALE_PLAN}</span>
                : edited ? <span className="ws-muted">选择已更改，请重新预览。</span>
              : queueSize === 0 ? <span className="ws-muted">没有可试跑的动作，请先核对岗位。</span>
                : <span className="ws-muted">启动后只演练这份已保存的计划。</span>}
          </div>}
          {runState === 'RUNNING' && <div>
            <Button type="button" variant="outline" disabled={working} onClick={() => void show(route(run.run.id, '/stop'), post({}))}>停止试跑</Button>
          </div>}
          <ol className="ws-job-grid">
            {run.actions.map(action => <li className="ws-job ws-stack min-w-0 break-words" key={action.ordinal}>
              <h3>{action.title}</h3><p className="ws-muted">{action.company} · {SOURCES[action.source]}</p>
              <strong>{ACTIONS[action.kind]} · {OUTCOMES[action.state]}</strong><p className="ws-muted">{action.reason}</p>
            </li>)}
          </ol>
        </>}
      </section>
      <section className="ws-panel ws-stack">
        <div className="ws-heading"><div><p className="ws-kicker">第 3 步</p><h2>日报预览</h2>
          <p className="ws-muted">按结果记录日期统计，时区：{overview.timeZone}。未启动的计划不计入；日报不发送。</p></div>
          <Button type="button" variant="outline" onClick={refreshReport}><CalendarDays aria-hidden="true" />刷新日报</Button>
        </div>
        <TextField label="日报日期" type="date" max={overview.day} value={day}
          onChange={event => { setReportRequest({ day: event.target.value }); setReportError('') }} />
        {reportError && <Message error>{reportError}</Message>}
        {report?.day === day && <div className="ws-today-grid">
          {(Object.keys(ACTIONS) as ActionKind[]).map(kind => <article className="ws-job ws-stack" key={kind}>
            <h3>{ACTIONS[kind]}</h3><dl className="ws-counts">
              {reportStates.map(state => <div key={state}><dt>{OUTCOMES[state]}</dt><dd>{report.totals[kind]?.[state] ?? 0}</dd></div>)}
            </dl>
          </article>)}
        </div>}
      </section>
      <section className="ws-panel ws-stack">
        <div className="ws-heading"><div><h2>最近试跑</h2><p className="ws-muted">显示最近 16 批，刷新页面后仍可查看。</p></div>
          <Button type="button" variant="outline" disabled={working} onClick={() => { setError(''); loadOverview() }}>刷新试跑记录</Button></div>
        {overview.runs.length ? <ul className="ws-stack">
          {overview.runs.map(row => <li className="ws-heading break-words" key={row.id}>
            <span>{time(row.createdAt, overview.timeZone)} · {row.versionLabel} · {RUN_STATES[row.state]}</span>
            <Button type="button" variant="outline" disabled={working} onClick={() => void show(route(row.id))}>查看批次</Button>
          </li>)}
        </ul> : <p className="ws-muted">还没有试跑记录。</p>}
      </section>
    </>}
    {advice && <ResumeAdviceDialog base={advice.base} jobs={advice.jobs} submit={submitAdvice}
      onClose={() => setAdvice(undefined)} onSaved={retainVersion} onUse={useRevision} />}
  </div>
}

function withRun(overview: Overview | undefined, run: Run) {
  if (!overview) return overview
  const runs = [run, ...overview.runs.filter(item => item.id !== run.id)]
    .sort((left, right) => right.createdAt - left.createdAt).slice(0, 16)
  return { ...overview, runs }
}
