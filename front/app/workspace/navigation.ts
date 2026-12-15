'use client'

import { useCallback, useSyncExternalStore } from 'react'
import { usePathname } from 'next/navigation'
import { CalendarDays, CalendarClock, FileText, Radar, Settings2 } from 'lucide-react'
import { jobAdviceHash, jobAttachmentHash, offerDecisionHash, readWorkspaceJobHash, workspaceJobHash } from '@/lib/job-advice'

const VIEW_CHANGE = 'getjobs:workspace-view'
export const RESUME_IMPORT_PATH = '/resume-import'
export const LOCAL_PREVIEW_PATH = '/run-preview'
export const DESKTOP_WORKSPACE = process.env.GETJOBS_DESKTOP_WORKSPACE === '1'

export const workspaceViews = {
  today: { label: '今天', description: '查看今天该做什么，再继续筛岗位、准备简历或跟进。', icon: CalendarDays, section: '个人求职' },
  radar: { label: '岗位雷达', description: '集中收录、筛选和比较，留下真正想申请的机会。', icon: Radar, section: '个人求职' },
  pipeline: { label: '求职进度', description: '按阶段回顾机会，优先处理到期和逾期的跟进。', icon: CalendarClock, section: '个人求职' },
  materials: { label: '简历材料', description: '整理可核实的经历，为目标岗位准备相应的简历版本。', icon: FileText, section: '个人求职' },
  channels: {
    label: DESKTOP_WORKSPACE ? '渠道与通知' : '全局策略与护号',
    description: DESKTOP_WORKSPACE
      ? '配置本机 AI 服务与微信/飞书消息通知，也可管理本机岗位历史导入。'
      : '统一管理四平台共享的绑定简历、AI 分数门槛、养号护号节奏与每日定时定量；各平台专属设置请从左侧导航直达。',
    icon: Settings2,
    section: '工作台设置',
  },
} as const

export type WorkspaceView = keyof typeof workspaceViews
export const workspaceViewOrder: readonly WorkspaceView[] = ['today', 'radar', 'pipeline', 'materials', 'channels']

export const platformTools = [
  { path: '/boss', label: 'BOSS 直聘', mark: 'BOSS', short: 'B' },
  { path: '/liepin', label: '猎聘', mark: '猎聘', short: '猎' },
  { path: '/51job', label: '前程无忧', mark: '51job', short: '51' },
  { path: '/zhilian', label: '智联招聘', mark: '智联', short: '智' },
] as const

type ToolPath = typeof platformTools[number]['path'] | '/env-config' | '/ai-config' | '/candidates' | '/assistant'

export function isWorkspaceView(value: string | null): value is WorkspaceView {
  return value !== null && Object.hasOwn(workspaceViews, value)
}

export function workspaceHref(view: WorkspaceView) {
  return view === 'today' ? '/' : '/#' + view
}

export const workspaceJobHref = (id: string) => `/${workspaceJobHash(id)}`
export const jobAdviceHref = (id: string, resumeId?: string) => LOCAL_PREVIEW_PATH + jobAdviceHash(id, resumeId)
export const jobAttachmentHref = (id: string, resumeId: string) => RESUME_IMPORT_PATH + jobAttachmentHash(id, resumeId)
export const offerDecisionHref = (id: string) => LOCAL_PREVIEW_PATH + offerDecisionHash(id)

export function toolHref(path: ToolPath, from: WorkspaceView) {
  return path + '?from=' + from
}

export function isToolPage(path: string) {
  return path === '/env-config' || path === '/ai-config' || path === '/candidates' || path === '/assistant' ||
    platformTools.some(tool => path === tool.path || path.startsWith(tool.path + '/'))
}

function subscribeToLocation(notify: () => void) {
  window.addEventListener('hashchange', notify)
  window.addEventListener('popstate', notify)
  window.addEventListener(VIEW_CHANGE, notify)
  return () => {
    window.removeEventListener('hashchange', notify)
    window.removeEventListener('popstate', notify)
    window.removeEventListener(VIEW_CHANGE, notify)
  }
}

export function useRouteHash(route: string) {
  const pathname = usePathname()
  const readHash = useCallback(() => pathname === route || pathname === `${route}/` ? window.location.hash : '', [pathname, route])
  return useSyncExternalStore(subscribeToLocation, readHash, () => '')
}

export function useWorkspaceView(): WorkspaceView {
  const hash = useRouteHash('/')
  const view = hash.slice(1)
  return isWorkspaceView(view) ? view : readWorkspaceJobHash(hash) ? 'radar' : 'today'
}

export function dismissWorkspaceJob() {
  if (!readWorkspaceJobHash(window.location.hash)) return
  window.history.replaceState(window.history.state, '', '#radar')
  window.dispatchEvent(new Event(VIEW_CHANGE))
}

export function selectWorkspaceView(view: WorkspaceView) {
  const hash = '#' + view
  if (window.location.hash === hash) return
  // Keep the current router state when adding a same-document history entry.
  window.history.pushState(window.history.state, '', hash)
  window.dispatchEvent(new Event(VIEW_CHANGE))
}
