'use client'

import Link from 'next/link'
import { usePathname } from 'next/navigation'
import { useEffect, useMemo, useRef, useState, useSyncExternalStore, type MouseEvent } from 'react'
import { useTheme } from 'next-themes'
import { Bot, BriefcaseBusiness, Layers, Menu, Moon, PanelLeftClose, PanelLeftOpen, Sparkles, Sun } from 'lucide-react'
import { API_BASE } from '@/lib/api'
import { localDateKey } from '@/lib/workspace'
import { todayInbox } from '@/lib/follow-up'
import { useBossWorkspace } from '@/lib/workspace-store'
import { DESKTOP_WORKSPACE, isToolPage, platformTools, RESUME_IMPORT_PATH, selectWorkspaceView, useWorkspaceView, workspaceHref, workspaceViews, type WorkspaceView } from '@/app/workspace/navigation'

const SIDEBAR_KEY = 'get-jobs:sidebar-collapsed:v1'
const SIDEBAR_EVENT = 'getjobs:sidebar-collapse'

const groups: ReadonlyArray<{ label: string; views: readonly WorkspaceView[] }> = [
  { label: '个人求职', views: ['today', 'radar', 'materials', 'pipeline'] },
  { label: '设置', views: ['channels'] },
]

const subscribeHydration = () => () => {}
const clientHydrated = () => true
const serverHydrated = () => false

function readSidebarCollapsed() {
  try {
    return window.localStorage.getItem(SIDEBAR_KEY) !== '0'
  } catch {
    return false
  }
}

function subscribeSidebar(callback: () => void) {
  const onStorage = (event: StorageEvent) => {
    if (!event.key || event.key === SIDEBAR_KEY) callback()
  }
  window.addEventListener('storage', onStorage)
  window.addEventListener(SIDEBAR_EVENT, callback)
  return () => {
    window.removeEventListener('storage', onStorage)
    window.removeEventListener(SIDEBAR_EVENT, callback)
  }
}

export function toggleSidebarCollapsed() {
  const next = !readSidebarCollapsed()
  try {
    window.localStorage.setItem(SIDEBAR_KEY, next ? '1' : '0')
  } catch {
    // Ignore restricted storage.
  }
  window.dispatchEvent(new Event(SIDEBAR_EVENT))
}

function HealthStatus({ collapsed }: { collapsed: boolean }) {
  const [health, setHealth] = useState('尚未连接平台服务')
  useEffect(() => {
    let active: AbortController | undefined
    async function check() {
      if (active) return
      const controller = new AbortController()
      active = controller
      const timeout = setTimeout(() => controller.abort('timeout'), 3000)
      try {
        const base = API_BASE
        let response = await fetch(base + '/api/health', { signal: controller.signal })
        if (response.status === 404) response = await fetch(base + '/actuator/health', { signal: controller.signal })
        if (!response.ok) throw new Error('Health HTTP ' + response.status)
        const data = await response.json()
        const status = String(data.status || data.state || '').toUpperCase()
        const isDesktop = String(data.mode || '').toLowerCase() === 'desktop'
        if (!controller.signal.aborted) setHealth(
          status === 'UP' || status === 'HEALTHY'
            ? (isDesktop ? '桌面服务已连接' : '平台服务已连接')
            : status === 'DEGRADED' || status === 'WARN' ? '平台服务已降级' : '平台服务异常',
        )
      } catch {
        if (controller.signal.reason !== 'unmount') setHealth('未连接平台服务')
      } finally {
        clearTimeout(timeout)
        if (active === controller) active = undefined
      }
    }
    void check()
    const timer = setInterval(check, 30_000)
    return () => { clearInterval(timer); active?.abort('unmount') }
  }, [])
  const tone = health === '平台服务已连接' || health === '桌面服务已连接' ? 'bg-emerald-500' : health === '平台服务已降级' ? 'bg-amber-500' : 'bg-muted-foreground/50'
  return (
    <span className="app-sidebar-note inline-flex items-center gap-1.5 text-xs" role="status" title={health}>
      <span aria-hidden="true" className={`inline-block size-2 shrink-0 rounded-full ${tone}`} />
      {!collapsed && <span className="truncate">{health}</span>}
    </span>
  )
}

export default function Sidebar() {
  const pathname = usePathname()
  const view = useWorkspaceView()
  const { resolvedTheme, setTheme } = useTheme()
  const mounted = useSyncExternalStore(subscribeHydration, clientHydrated, serverHydrated)
  const collapsed = useSyncExternalStore(subscribeSidebar, readSidebarCollapsed, () => true)
  const snapshot = useBossWorkspace(!DESKTOP_WORKSPACE && pathname !== '/')
  const mobile = useRef<HTMLDetailsElement>(null)
  const dark = mounted && resolvedTheme === 'dark'
  const inWorkspace = pathname === '/'
  const cleanPath = pathname.replace(/\/$/, '')
  const section = cleanPath === RESUME_IMPORT_PATH
    ? 'materials'
    : cleanPath === '/run-preview'
      ? 'today'
      : cleanPath === '/env-config' || (DESKTOP_WORKSPACE && isToolPage(pathname))
        ? 'channels'
        : null
  const closeMenu = () => { if (mobile.current) mobile.current.open = false }

  const badges = useMemo<Partial<Record<WorkspaceView, { count: number; urgent?: boolean }>>>(() => {
    if (!snapshot.ready) return {}
    const today = localDateKey()
    const followUpCount = todayInbox(snapshot.data, today).length
    const trackedCount = snapshot.data.jobs.filter(j => j.stage !== 'inbox' && j.stage !== 'closed').length
    return {
      today: followUpCount > 0 ? { count: followUpCount, urgent: true } : undefined,
      radar: snapshot.data.jobs.length > 0 ? { count: snapshot.data.jobs.length } : undefined,
      materials: snapshot.data.resumes.length > 0 ? { count: snapshot.data.resumes.length } : undefined,
      pipeline: trackedCount > 0 ? { count: trackedCount } : undefined,
    }
  }, [snapshot.data, snapshot.ready])

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if ((event.ctrlKey || event.metaKey) && !event.altKey && !event.shiftKey && event.key.toLowerCase() === 'b') {
        const target = event.target as HTMLElement | null
        if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.tagName === 'SELECT' || target.isContentEditable)) return
        event.preventDefault()
        toggleSidebarCollapsed()
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [])

  function openView(event: MouseEvent<HTMLAnchorElement>, id: WorkspaceView) {
    if (event.button !== 0 || event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
    event.preventDefault()
    const wasOpen = mobile.current?.open
    closeMenu()
    selectWorkspaceView(id)
    if (wasOpen) document.getElementById('main-content')?.focus({ preventScroll: true })
  }

  function nav(label: string, className: string, compact = false) {
    return (
      <nav aria-label={label} className={'app-menu space-y-4 ' + className}>
        {groups.map((group, idx) => (
          <div key={group.label}>
            {compact ? (
              idx > 0 && <div className="mx-auto my-2 h-px w-7 bg-border" aria-hidden="true" />
            ) : (
              <p className="mb-1.5 px-2.5 text-[11px] font-semibold uppercase tracking-wider">{group.label}</p>
            )}
            <ul className="space-y-1">
              {group.views.map(id => {
                const { icon: Icon, label: itemLabel } = workspaceViews[id]
                const current = inWorkspace ? (view === id ? 'page' : undefined) : (id === section ? 'location' : undefined)
                const badge = badges[id]
                const linkClass = compact
                  ? 'app-nav-rail-item relative mx-auto flex size-10 items-center justify-center'
                  : 'flex min-h-10 items-center justify-between gap-2 px-2.5 py-2 text-sm'
                const content = <>
                  <span className="flex min-w-0 items-center gap-2.5">
                    <Icon size={compact ? 18 : 16} className="shrink-0" aria-hidden="true" />
                    <span className={compact ? 'sr-only' : 'truncate'}>{itemLabel}</span>
                  </span>
                  {badge && (!compact || badge.urgent) && (
                    <span aria-hidden="true" className={`app-nav-badge${badge.urgent ? ' is-urgent' : ''}`}>
                      {badge.count > 99 ? '99+' : badge.count}
                    </span>
                  )}
                </>
                const tooltip = compact ? (badge?.urgent ? `${itemLabel}（${badge.count} 项必跟进）` : itemLabel) : undefined
                return (
                  <li key={id}>
                    {inWorkspace ? (
                      <a
                        href={'#' + id}
                        aria-current={current}
                        title={tooltip}
                        className={linkClass}
                        onClick={event => openView(event, id)}
                      >
                        {content}
                      </a>
                    ) : (
                      <Link
                        href={workspaceHref(id)}
                        prefetch={false}
                        aria-current={current}
                        title={tooltip}
                        className={linkClass}
                        onClick={closeMenu}
                      >
                        {content}
                      </Link>
                    )}
                  </li>
                )
              })}
            </ul>
          </div>
        ))}
        {!DESKTOP_WORKSPACE && (
          <div className="[.app-shell:has(.ws-home[data-demo=true])_&]:hidden">
            {compact ? (
              <div className="mx-auto my-2 h-px w-7 bg-border" aria-hidden="true" />
            ) : (
              <p className="mb-1.5 px-2.5 text-[11px] font-semibold uppercase tracking-wider">自动投递与配置</p>
            )}
            <ul className="space-y-1">
              {[
                { path: '/candidates', label: '候选总池与漏斗' },
                { path: '/assistant', label: 'AI 求职助理' },
                ...platformTools,
                { path: '/ai-config', label: 'AI 与通知' },
              ].map(tool => {
                const isAi = tool.path === '/ai-config'
                const isPool = tool.path === '/candidates'
                const isAssistant = tool.path === '/assistant'
                const Icon = isAi ? Bot : isPool ? Layers : isAssistant ? Sparkles : BriefcaseBusiness
                const active = cleanPath === tool.path || cleanPath.startsWith(tool.path + '/')
                const linkClass = compact
                  ? 'app-nav-rail-item relative mx-auto flex size-10 items-center justify-center'
                  : 'flex min-h-9 items-center gap-2.5 px-2.5 py-1.5 text-sm'
                return (
                  <li key={tool.path}>
                    <Link
                      href={tool.path}
                      prefetch={false}
                      aria-current={active ? 'page' : undefined}
                      title={compact ? tool.label : undefined}
                      className={linkClass}
                      onClick={closeMenu}
                    >
                      {'short' in tool ? <span className="platform-mark" data-platform={tool.path.slice(1)} aria-hidden="true">
                        {tool.short}
                      </span> : <Icon size={compact ? 18 : 15} className="shrink-0" aria-hidden="true" />}
                      {!compact && <span className="truncate">{tool.label}</span>}
                      {compact && <span className="sr-only">{tool.label}</span>}
                    </Link>
                  </li>
                )
              })}
            </ul>
          </div>
        )}
      </nav>
    )
  }

  return (
    <header data-compact={collapsed}
      className={
        'app-sidebar z-20 flex shrink-0 flex-col gap-3 border-b px-3.5 py-3 transition-[width,padding] duration-200 ease-out ' +
        'md:sticky md:top-0 md:h-dvh md:gap-5 md:overflow-x-visible md:overflow-y-auto md:border-b-0 md:border-r md:py-5 ' +
        (collapsed ? 'md:w-[4.5rem] md:px-2.5' : 'md:w-60 md:px-4')
      }
    >
      <Link
        className="sr-only app-skip"
        href="#main-content"
        prefetch={false}
        onClick={event => {
          const main = document.getElementById('main-content')
          if (main) {
            event.preventDefault()
            main.focus({ preventScroll: true })
            main.scrollIntoView({ block: 'start' })
          }
        }}
      >
        跳到主要内容
      </Link>

      <div className={'flex items-center justify-between gap-2 ' + (collapsed ? 'md:flex-col md:justify-center' : '')}>
        <Link
          href={inWorkspace ? '#today' : '/'}
          prefetch={false}
          title={collapsed ? 'Get Job · 个人求职工作台' : undefined}
          className={'app-brand flex min-w-0 items-center gap-2.5 rounded-lg ' + (collapsed ? 'md:justify-center' : '')}
          onClick={inWorkspace ? event => openView(event, 'today') : closeMenu}
        >
          <span className="app-brand-mark grid size-9 shrink-0 place-items-center rounded-lg">
            <svg viewBox="0 0 32 32" width="30" height="30" fill="currentColor" aria-hidden="true">
              <path d="M16 3Q18 14 29 16Q18 18 16 29Q14 18 3 16Q14 14 16 3" />
            </svg>
          </span>
          <span className={collapsed ? 'min-w-0 md:sr-only' : 'min-w-0'}>
            <strong className="block truncate text-lg font-bold leading-tight tracking-tight">Get Job</strong>
            <small className="block truncate text-[11px]">个人求职工作台</small>
          </span>
        </Link>

        {/* Desktop collapse / expand button */}
        <button
          type="button"
          onClick={toggleSidebarCollapsed}
          aria-expanded={!collapsed}
          aria-label={collapsed ? '展开侧边栏' : '收起侧边栏'}
          title={collapsed ? '展开侧边栏 (Ctrl+B)' : '收起侧边栏 (Ctrl+B)'}
          className="app-nav-control hidden size-8 shrink-0 place-items-center md:grid"
        >
          {collapsed ? <PanelLeftOpen size={17} aria-hidden="true" /> : <PanelLeftClose size={17} aria-hidden="true" />}
        </button>

        {/* Mobile theme toggle */}
        <div className="flex items-center gap-1 pr-28 md:hidden">
          <button
            type="button"
            disabled={!mounted}
            aria-label={dark ? '切换浅色主题' : '切换深色主题'}
            className="app-nav-control grid size-11 place-items-center"
            onClick={() => setTheme(dark ? 'light' : 'dark')}
          >
            {dark ? <Sun size={18} aria-hidden="true" /> : <Moon size={18} aria-hidden="true" />}
          </button>
        </div>
      </div>

      <details className="app-mobile-menu md:hidden" ref={mobile}>
        <summary className="app-nav-control absolute right-3.5 top-3 flex min-h-11 items-center gap-2 px-2.5 text-sm font-semibold">
          <Menu size={18} aria-hidden="true" />应用菜单
        </summary>
        {nav('移动端应用导航', 'py-2', false)}
      </details>

      {nav('应用导航', 'hidden md:block', collapsed)}

      <div className={'mt-auto hidden space-y-2 border-t pt-3 md:block ' + (collapsed ? 'flex flex-col items-center' : '')}>
        <button
          type="button"
          disabled={!mounted}
          aria-label={dark ? '切换浅色主题' : '切换深色主题'}
          title={collapsed ? (dark ? '切换浅色主题' : '切换深色主题') : undefined}
          className={
            'app-nav-control flex items-center text-sm ' +
            (collapsed ? 'size-10 justify-center' : 'min-h-10 w-full gap-2.5 px-2.5')
          }
          onClick={() => setTheme(dark ? 'light' : 'dark')}
        >
          {dark ? <Sun size={17} aria-hidden="true" /> : <Moon size={17} aria-hidden="true" />}
          {!collapsed && <span>{dark ? '浅色主题' : '深色主题'}</span>}
        </button>
        <div className={collapsed ? 'flex justify-center py-1' : 'px-2.5'}>
          {inWorkspace ? (
            <span
              className="app-sidebar-note inline-flex items-center gap-1.5 text-xs"
              title="本机工作台 · 可离线使用"
            >
              <span aria-hidden="true" className="inline-block size-2 shrink-0 rounded-full bg-emerald-500" />
              {!collapsed && <span>本机工作台 · 可离线使用</span>}
            </span>
          ) : (
            <HealthStatus collapsed={collapsed} />
          )}
        </div>
      </div>
    </header>
  )
}
