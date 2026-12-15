'use client'

import { useEffect, useState } from 'react'
import Link from 'next/link'
import { ArrowLeft, ArrowUp, CirclePlay, Database, HelpCircle, Search, Settings2, ShieldCheck, X } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Tabs, TabsContent, TabsList, TabsTrigger } from '@/components/ui/tabs'
import PageHeader from '@/app/components/PageHeader'
import { readWorkspaceJobHash } from '@/lib/job-advice'
import { exampleWorkspace } from '@/lib/workspace-demo'
import { parseWorkspace, type Workspace } from '@/lib/workspace'
import { commitWorkspace, useBossWorkspace } from '@/lib/workspace-store'
import { CareerMaterials } from './CareerMaterials'
import { CommandPalette } from './CommandPalette'
import { DataTools } from './DataTools'
import { DesktopSettingsSurfaces, readDesktopSettingsTab } from './DesktopApplicationSettings'
import { ImportJobs } from './ImportJobs'
import { JobDetails, JobEditor, Pipeline, PreferenceEditor } from './JobFlow'
import { CompareJobs, JobRadar } from './JobRadar'
import { UsageGuideDialog } from './UsageGuide'
import { ChannelDirectory, TodayOverview } from './WorkspaceOverview'
import { DESKTOP_WORKSPACE, dismissWorkspaceJob, isWorkspaceView, selectWorkspaceView, toolHref, useRouteHash, useWorkspaceView, workspaceViewOrder, workspaceViews } from './navigation'
import { Message, useCurrentDay, type Desk } from './ui'

type Modal = { kind: 'details'; id: string; focusFollowUp?: boolean } | { kind: 'edit'; id: string } |
  { kind: 'create' | 'preferences' | 'imports' | 'compare' | 'data' | 'guide' | 'command' } | null

export default function WorkspaceHome() {
  const today = useCurrentDay()
  const [demo, setDemo] = useState<Workspace | null>(null)
  const snapshot = useBossWorkspace(!DESKTOP_WORKSPACE && !demo)
  const view = useWorkspaceView()
  const routeHash = useRouteHash('/')
  const desktopTab = DESKTOP_WORKSPACE ? readDesktopSettingsTab(routeHash) : null
  const requestedJob = readWorkspaceJobHash(routeHash)
  const { label, description, icon: ViewIcon, section } = workspaceViews[view]
  const [version, setVersion] = useState(0)
  const [localModal, setModal] = useState<Modal>(null)
  const [compare, setCompare] = useState<string[]>([])
  const [feedback, setFeedback] = useState<{ text: string; error: boolean; id: number } | null>(null)
  const [showTop, setShowTop] = useState(false)
  const data = demo ?? snapshot.data
  const linkedJob = !demo && snapshot.ready && !snapshot.error && requestedJob ? data.jobs.find(job => job.id === requestedJob) : undefined
  const modal: Modal = localModal ?? (linkedJob ? { kind: 'details', id: linkedJob.id } : null)

  useEffect(() => {
    const onMessage = (event: MessageEvent) => {
      if (event.origin !== window.location.origin || event.data?.type !== 'getjobs:resume-adopted' || demo) return
      try {
        const raw = window.localStorage.getItem('get-jobs:workspace:v1')
        if (raw) parseWorkspace(raw)
      } catch {
        return
      }
      setFeedback({ text: '已将核对版本加入工作台。', error: false, id: Date.now() })
    }
    window.addEventListener('message', onMessage)
    return () => window.removeEventListener('message', onMessage)
  }, [demo])

  useEffect(() => {
    if (desktopTab) return
    const onKeyDown = (event: KeyboardEvent) => {
      if ((event.ctrlKey || event.metaKey) && !event.altKey && !event.shiftKey && event.key.toLowerCase() === 'k') {
        event.preventDefault()
        setModal(before => before?.kind === 'command' ? null : { kind: 'command' })
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [desktopTab])

  useEffect(() => {
    if (!feedback || feedback.error) return
    const timer = setTimeout(() => setFeedback(current => current?.id === feedback.id ? null : current), 4500)
    return () => clearTimeout(timer)
  }, [feedback])

  useEffect(() => {
    const onScroll = () => setShowTop(window.scrollY > 360)
    window.addEventListener('scroll', onScroll, { passive: true })
    return () => window.removeEventListener('scroll', onScroll)
  }, [])

  const desk: Desk = {
    data, demo: !!demo, ready: !!demo || snapshot.ready, today,
    change: fn => {
      if (demo) {
        const next = fn(demo)
        parseWorkspace(JSON.stringify(next))
        setDemo(next)
      } else commitWorkspace(fn)
    },
    notify: (text, error = false) => setFeedback({ text, error, id: Date.now() }),
  }
  const clearView = () => { setVersion(v => v + 1); setCompare([]) }
  const close = () => { dismissWorkspaceJob(); setModal(null) }
  const toggleDemo = () => { setDemo(demo ? null : exampleWorkspace()); close(); clearView(); setFeedback(null) }
  const showJob = (id: string, focusFollowUp = false) => {
    dismissWorkspaceJob()
    setModal({ kind: 'details', id, focusFollowUp })
  }
  const currentJob = modal && 'id' in modal ? data.jobs.find(job => job.id === modal.id) : undefined
  const compared = compare.flatMap(id => data.jobs.filter(job => job.id === id))
  const goRadar = () => selectWorkspaceView('radar')

  const tools = (
      <>
        <Button type="button" variant="outline" className="ws-cmd-trigger" onClick={() => setModal({ kind: 'command' })} title="快捷搜索与命令 (Ctrl+K)">
          <Search aria-hidden="true" /><span>快捷搜索</span><kbd className="ws-kbd">Ctrl K</kbd>
        </Button>
        <Button type="button" variant="ghost" title="使用说明" onClick={() => setModal({ kind: 'guide' })}><HelpCircle aria-hidden="true" /><span>使用说明</span></Button>
        <Button type="button" variant={demo ? 'outline' : 'ghost'} title={demo ? '退出示例' : '体验示例'} onClick={toggleDemo}><CirclePlay aria-hidden="true" /><span>{demo ? '退出示例' : '体验示例'}</span></Button>
        {!demo && <Button type="button" variant="outline" title="本机数据" disabled={!snapshot.ready} onClick={() => setModal({ kind: 'data' })}><Database aria-hidden="true" /><span>本机数据</span></Button>}
        {DESKTOP_WORKSPACE && <Button type="button" variant="outline" title="应用设置" onClick={() => { window.location.hash = '#settings' }}>
          <Settings2 aria-hidden="true" /><span>应用设置</span>
        </Button>}
      </>
  )
  const tabs = <TabsList className="ws-tabs grid w-full" aria-label="切换工作台视图">
    {workspaceViewOrder.map(id => {
      const { icon: Icon, label: viewLabel } = workspaceViews[id]
      return <TabsTrigger value={id} key={id}>
        <Icon size={16} className="shrink-0" aria-hidden="true" /><span>{viewLabel}</span>
      </TabsTrigger>
    })}
  </TabsList>

  return <div className="workspace ws-home" data-demo={!!demo} data-view={view}>
    {desktopTab ? <PageHeader icon={<Settings2 />} title="应用设置" workspaceSection="本机 Get Job"
      subtitle="管理桌面启动器的关闭行为、版本和更新提醒。"
      actions={<Button type="button" variant="outline" onClick={() => selectWorkspaceView('today')}>
        <ArrowLeft aria-hidden="true" />返回工作台
      </Button>} /> : view !== 'today' && <PageHeader icon={<ViewIcon />} title={label} subtitle={description}
        workspaceSection={section} actions={tools} />}
    {DESKTOP_WORKSPACE && <DesktopSettingsSurfaces tab={desktopTab} />}
    {!desktopTab && <>
    {demo && <Message>当前为示例模式：所有内容均为虚构，改动只保留在当前页面，不会写入本机工作台。</Message>}
    {!demo && snapshot.error && <Message error>{snapshot.error}</Message>}
    {snapshot.statusFailed && <Message error>BOSS 岗位状态未能刷新，{snapshot.statusKnown ? '保留上次结果' : '暂时无法判断是否在招'}。操作前请在原平台核实。</Message>}
    {!demo && snapshot.ready && !snapshot.error && requestedJob && !linkedJob && <Message error>这个岗位不在当前浏览器的工作台。可在岗位雷达搜索或重新录入。</Message>}
    <Tabs value={view} onValueChange={value => { if (isWorkspaceView(value)) selectWorkspaceView(value) }} className="ws-stack">
      <div className={view === 'today' ? 'app-page-header ws-masthead' : undefined}>
        {view === 'today' && <div className="ws-wordmark"><span>Get Job</span><h1>今天</h1></div>}
        {tabs}
        {view === 'today' && <div className="ws-quick-tools">{tools}</div>}
      </div>
      <div key={`${version}-${view}`} className="ws-view-enter">
        <TabsContent value="today" className="ws-tab-content mt-0">
          {!demo && snapshot.error ? <section className="ws-panel ws-heading">
            <div><h2>本机记录暂不可用</h2><p>无法核实收录数和跟进日程。可以从本机备份恢复，或先体验示例。</p></div>
            <Button type="button" onClick={() => setModal({ kind: 'data' })}>管理本机数据</Button>
          </section> : <TodayOverview desk={desk} open={showJob} openFollowUp={id => showJob(id, true)}
            openGuide={() => setModal({ kind: 'guide' })} preferences={() => setModal({ kind: 'preferences' })} />}
        </TabsContent>
        <TabsContent value="radar" className="ws-tab-content mt-0">
          {snapshot.ready ? <JobRadar desk={desk} compare={compared.map(x => x.id)} onCompare={id => {
            setCompare(before => before.includes(id) ? before.filter(x => x !== id) : [...before.filter(x => data.jobs.some(job => job.id === x)).slice(0, 2), id])
          }} onCompareView={() => setModal({ kind: 'compare' })} open={showJob}
            add={() => setModal({ kind: 'create' })} importJobs={() => setModal({ kind: 'imports' })}
            preferences={() => setModal({ kind: 'preferences' })} startDemo={toggleDemo} /> :
            <div className="ws-panel ws-muted" role="status">正在读取当前浏览器的工作台…</div>}
        </TabsContent>
        <TabsContent value="pipeline" className="ws-tab-content mt-0">
          <Pipeline desk={desk} open={showJob} openFollowUp={id => showJob(id, true)} goRadar={goRadar} />
        </TabsContent>
        <TabsContent value="materials" className="ws-tab-content mt-0">
          <div className="ws-stack">
            <CareerMaterials desk={desk} goRadar={goRadar} />
            {!demo && <section className="ws-panel ws-heading">
              <div><h2>可选设置</h2><p>整理简历不需要启用 AI。先保存当前版本，配置后可回到简历材料。</p></div>
              <Button asChild variant="outline"><Link href={toolHref('/ai-config', 'materials')} prefetch={false}><Settings2 aria-hidden="true" />AI 与通知</Link></Button>
            </section>}
          </div>
        </TabsContent>
        <TabsContent value="channels" className="ws-tab-content mt-0"><ChannelDirectory demo={!!demo} /></TabsContent>
      </div>
    </Tabs>
    <div className="ws-footer">
      <span><ShieldCheck size={15} aria-hidden="true" />工作台记录保存在当前浏览器；仅限本地个人非商业用途。</span>
    </div>
    {feedback && (
      <div className="ws-toast ws-toast-enter" key={feedback.id}>
        <div className={'ws-message ws-toast-inner ' + (feedback.error ? 'ws-error' : '')} role={feedback.error ? 'alert' : 'status'}>
          <span>{feedback.text}</span>
          <button type="button" className="ws-toast-close" aria-label="关闭提示" onClick={() => setFeedback(null)}>
            <X size={14} aria-hidden="true" />
          </button>
        </div>
        {!feedback.error && <div className="ws-toast-bar" aria-hidden="true" />}
      </div>
    )}
    {showTop && (
      <button
        type="button"
        className="ws-back-top"
        aria-label="返回页面顶部"
        title="返回顶部"
        onClick={() => window.scrollTo({ top: 0, behavior: 'smooth' })}
      >
        <ArrowUp size={17} aria-hidden="true" />
      </button>
    )}
    {modal?.kind === 'preferences' && <PreferenceEditor desk={desk} close={close} />}
    {modal?.kind === 'imports' && !demo && <ImportJobs desk={desk} close={close} />}
    {modal?.kind === 'create' && <JobEditor desk={desk} close={close} saved={showJob} />}
    {modal?.kind === 'edit' && currentJob && <JobEditor key={currentJob.id} desk={desk} job={currentJob} close={() => showJob(currentJob.id)} saved={showJob} />}
    {modal?.kind === 'details' && currentJob && <JobDetails key={currentJob.id} desk={desk} job={currentJob} close={close}
      focusFollowUp={modal.focusFollowUp} edit={() => setModal({ kind: 'edit', id: currentJob.id })} />}
    {modal?.kind === 'compare' && <CompareJobs desk={desk} jobs={compared} open={showJob} remove={id => setCompare(list => list.filter(x => x !== id))} close={close} />}
    {modal?.kind === 'data' && !demo && <DataTools desk={desk} close={close} damaged={!!snapshot.error} resetView={clearView} />}
    {modal?.kind === 'guide' && <UsageGuideDialog onClose={close} />}
    {modal?.kind === 'command' && (
      <CommandPalette
        jobs={data.jobs}
        demo={!!demo}
        onClose={close}
        onOpenJob={showJob}
        onCreateJob={() => setModal({ kind: 'create' })}
        onOpenPreferences={() => setModal({ kind: 'preferences' })}
        onOpenData={() => setModal({ kind: 'data' })}
        onOpenGuide={() => setModal({ kind: 'guide' })}
      />
    )}
    </>}
    <noscript><p className="ws-panel">工作台需要浏览器启用 JavaScript 才能操作和保存。</p></noscript>
  </div>
}
