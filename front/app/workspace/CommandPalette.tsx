'use client'

import { useEffect, useMemo, useRef, useState } from 'react'
import { ArrowRight, BriefcaseBusiness, CalendarClock, CalendarDays, Database, FileText, HelpCircle, PanelLeft, Plus, Radar, Search, Settings2, SlidersHorizontal, SunMoon, X } from 'lucide-react'
import { useTheme } from 'next-themes'
import { toggleSidebarCollapsed } from '@/app/components/Sidebar'
import { JOB_STAGES, type Job } from '@/lib/workspace'
import { DESKTOP_WORKSPACE, selectWorkspaceView, type WorkspaceView } from './navigation'

type CommandItem = {
  id: string
  group: '快捷操作' | '切换视图' | '本机岗位'
  label: string
  hint?: string
  keywords: string
  icon: typeof Search
  run: () => void
}

export function CommandPalette({
  jobs,
  demo,
  onClose,
  onOpenJob,
  onCreateJob,
  onOpenPreferences,
  onOpenData,
  onOpenGuide,
}: {
  jobs: Job[]
  demo: boolean
  onClose: () => void
  onOpenJob: (id: string) => void
  onCreateJob: () => void
  onOpenPreferences: () => void
  onOpenData: () => void
  onOpenGuide: () => void
}) {
  const [query, setQuery] = useState('')
  const [activeIndex, setActiveIndex] = useState(0)
  const dialogRef = useRef<HTMLDialogElement>(null)
  const inputRef = useRef<HTMLInputElement>(null)
  const { resolvedTheme, setTheme } = useTheme()

  useEffect(() => {
    const dialog = dialogRef.current
    if (dialog && !dialog.open) dialog.showModal()
    requestAnimationFrame(() => inputRef.current?.focus())
  }, [])

  const items = useMemo<CommandItem[]>(() => {
    const go = (view: WorkspaceView) => () => { selectWorkspaceView(view); onClose() }
    const base: CommandItem[] = [
      { id: 'act-add', group: '快捷操作', label: '录入新岗位', hint: '支持粘贴 JD 自动提取', keywords: '录入 新增 岗位 jd', icon: Plus, run: () => { onClose(); onCreateJob() } },
      { id: 'act-pref', group: '快捷操作', label: '设置求职偏好', hint: '目标岗位、地点、最低月薪、技能', keywords: '偏好 目标 薪资 技能', icon: SlidersHorizontal, run: () => { onClose(); onOpenPreferences() } },
      { id: 'act-guide', group: '快捷操作', label: '打开操作说明', hint: '5 个章节完整使用指南', keywords: '帮助 使用说明 教程 指南 新手', icon: HelpCircle, run: () => { onClose(); onOpenGuide() } },
      ...(!demo ? [{ id: 'act-data', group: '快捷操作' as const, label: '本机数据与 JSON 备份', hint: '导出备份、恢复或清空', keywords: '备份 导出 恢复 清空 json 数据', icon: Database, run: () => { onClose(); onOpenData() } }] : []),
      { id: 'act-sidebar', group: '快捷操作', label: '展开 / 收起左侧边栏', hint: 'Ctrl+B', keywords: '侧边栏 折叠 收起 展开 sidebar', icon: PanelLeft, run: () => { toggleSidebarCollapsed(); onClose() } },
      { id: 'act-theme', group: '快捷操作', label: resolvedTheme === 'dark' ? '切换为浅色主题' : '切换为深色主题', hint: '即时切换外观', keywords: '主题 深色 浅色 dark light theme', icon: SunMoon, run: () => { setTheme(resolvedTheme === 'dark' ? 'light' : 'dark'); onClose() } },
      { id: 'view-today', group: '切换视图', label: '今天（首页与今日必跟进）', keywords: '今天 首页 必跟进 日报 复盘', icon: CalendarDays, run: go('today') },
      { id: 'view-radar', group: '切换视图', label: '岗位雷达（筛选与对比）', keywords: '岗位 雷达 搜索 筛选 对比', icon: Radar, run: go('radar') },
      { id: 'view-pipeline', group: '切换视图', label: '求职进度（阶段与面试）', keywords: '求职 进度 跟进 面试 offer', icon: CalendarClock, run: go('pipeline') },
      { id: 'view-materials', group: '切换视图', label: '简历材料（版本与面试准备）', keywords: '简历 材料 版本 pdf 准备', icon: FileText, run: go('materials') },
      { id: 'view-channels', group: '切换视图', label: DESKTOP_WORKSPACE ? '渠道与通知（本机岗位渠道）' : '全局策略与护号（简历、AI门槛、养号节奏与定时）',
        keywords: DESKTOP_WORKSPACE ? '渠道 历史 投递' : '全局 策略 护号 养号 恢复 风控 定时 简历 ai 渠道 通知', icon: Settings2, run: go('channels') },
    ]
    const jobItems: CommandItem[] = jobs.map(job => ({
      id: `job-${job.id}`,
      group: '本机岗位',
      label: `${job.title} · ${job.company}`,
      hint: [job.salary || '薪资待确认', job.location, JOB_STAGES[job.stage]].filter(Boolean).join(' · '),
      keywords: [job.title, job.company, job.location, job.skills, job.salary].join(' ').toLowerCase(),
      icon: BriefcaseBusiness,
      run: () => { onClose(); onOpenJob(job.id) },
    }))
    return [...base, ...jobItems]
  }, [demo, jobs, onClose, onCreateJob, onOpenData, onOpenGuide, onOpenJob, onOpenPreferences, resolvedTheme, setTheme])

  const filtered = useMemo(() => {
    const terms = query.trim().toLowerCase().split(/\s+/).filter(Boolean)
    if (!terms.length) return items.slice(0, 14)
    return items.filter(item => {
      const hay = `${item.label} ${item.hint ?? ''} ${item.keywords}`.toLowerCase()
      return terms.every(term => hay.includes(term))
    }).slice(0, 20)
  }, [items, query])

  const safeIndex = filtered.length ? Math.min(activeIndex, filtered.length - 1) : 0

  function onKeyDown(event: React.KeyboardEvent) {
    if (event.key === 'ArrowDown') {
      event.preventDefault()
      setActiveIndex(i => (filtered.length ? (i + 1) % filtered.length : 0))
    } else if (event.key === 'ArrowUp') {
      event.preventDefault()
      setActiveIndex(i => (filtered.length ? (i - 1 + filtered.length) % filtered.length : 0))
    } else if (event.key === 'Enter' && filtered[safeIndex]) {
      event.preventDefault()
      filtered[safeIndex].run()
    }
  }

  return (
    <dialog
      ref={dialogRef}
      aria-label="快捷搜索与命令面板"
      className="ws-dialog workspace ws-command-dialog"
      onClose={onClose}
      onClick={event => { if (event.target === dialogRef.current) onClose() }}
    >
      <div className="ws-command-box" onKeyDown={onKeyDown}>
        <div className="ws-command-input-row">
          <Search size={18} className="shrink-0 text-muted-foreground" aria-hidden="true" />
          <input
            ref={inputRef}
            type="search"
            value={query}
            onChange={event => { setQuery(event.target.value); setActiveIndex(0) }}
            placeholder="搜索岗位、公司、视图或快捷命令…"
            aria-label="搜索岗位或快捷命令"
            className="ws-command-input"
          />
          <kbd className="ws-kbd">Esc</kbd>
          <button type="button" className="ws-command-close" aria-label="关闭命令面板" onClick={onClose}>
            <X size={16} aria-hidden="true" />
          </button>
        </div>

        <div className="ws-command-list" role="listbox" aria-label="匹配命令与岗位">
          {filtered.length === 0 ? (
            <p className="ws-muted py-8 text-center">没有找到匹配「{query}」的岗位或命令。</p>
          ) : (
            filtered.map((item, idx) => {
              const Icon = item.icon
              const active = idx === safeIndex
              return (
                <button
                  key={item.id}
                  type="button"
                  role="option"
                  aria-selected={active}
                  className={`ws-command-item${active ? ' is-active' : ''}`}
                  onMouseEnter={() => setActiveIndex(idx)}
                  onClick={item.run}
                >
                  <span className="ws-command-item-icon" aria-hidden="true">
                    <Icon size={16} />
                  </span>
                  <span className="ws-command-item-body">
                    <strong>{item.label}</strong>
                    {item.hint && <small>{item.hint}</small>}
                  </span>
                  <span className="ws-command-item-group">{item.group}</span>
                  <ArrowRight size={14} className="ws-command-arrow" aria-hidden="true" />
                </button>
              )
            })
          )}
        </div>

        <div className="ws-command-footer">
          <span><kbd className="ws-kbd">↑</kbd> <kbd className="ws-kbd">↓</kbd> 选择</span>
          <span><kbd className="ws-kbd">Enter</kbd> 执行</span>
          <span><kbd className="ws-kbd">Ctrl+K</kbd> 随时唤起</span>
        </div>
      </div>
    </dialog>
  )
}
