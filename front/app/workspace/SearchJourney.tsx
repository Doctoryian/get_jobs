import Link from 'next/link'
import { ArrowUpRight, BriefcaseBusiness, Check, ChevronRight, Coins, MapPin, Monitor, SlidersHorizontal, Sparkles } from 'lucide-react'
import { WORKPLACES } from '@/lib/workspace'
import { platformTools, RESUME_IMPORT_PATH } from './navigation'
import type { Desk } from './ui'
import { FlowArt, LightTrail } from './FlowArt'

export function SearchJourney({ desk, preferences, compact }: {
  desk: Desk; preferences: () => void; compact: boolean
}) {
  const { jobs, preferences: pref } = desk.data
  const fields = [
    [BriefcaseBusiness, '目标岗位', pref.roles || '设置岗位'],
    [MapPin, '意向城市', pref.location || '不限城市'],
    [Coins, '月薪下限', pref.minimumK ? pref.minimumK + 'K' : '不限薪资'],
    [Monitor, '工作方式', pref.workplace === 'any' ? '不限方式' : WORKPLACES[pref.workplace]],
  ] as const

  return <section className="journey" aria-label="求职流程" data-compact={compact}>
    <div className="journey-flow">
      <LightTrail />
      <Link prefetch={false} href={RESUME_IMPORT_PATH} aria-label="导入简历：导入本机简历">
        <FlowArt kind="file" />
        <span>导入简历<ArrowUpRight aria-hidden="true" /></span>
      </Link>
      <Link prefetch={false} href="/assistant" aria-label="AI 匹配与优化（可选）：打开 AI 求职助理">
        <FlowArt kind="core" />
        <span>AI 匹配（可选）<ArrowUpRight aria-hidden="true" /></span>
      </Link>
      <Link prefetch={false} href="/candidates" aria-label="核对候选与投递">
        <FlowArt kind="result" />
        <span>核对候选与投递<ArrowUpRight aria-hidden="true" /></span>
      </Link>
    </div>
    <button className="journey-preferences" type="button" disabled={!desk.ready} onClick={preferences}>
      <span className="journey-pref-orb" aria-hidden="true"><Sparkles /></span>
      {fields.map(([Icon, label, value]) => <span className="journey-pref" key={label}>
        <Icon aria-hidden="true" /><span>{label}<strong title={value}>{desk.ready ? value : '—'}</strong></span>
      </span>)}
      <span className="journey-edit"><SlidersHorizontal aria-hidden="true" />编辑求职偏好</span>
    </button>
    <nav className="journey-platforms" aria-label="招聘平台设置">
      {platformTools.map(({ path, label, mark }) => {
        const platform = path.slice(1)
        const count = jobs.filter(job => job.source === platform).length
        const hasJobs = desk.ready && count > 0
        return <Link key={path} href={path} prefetch={false} title={label + '设置'}>
          <span className="platform-mark-wrap" data-platform={platform} aria-hidden="true">
            <span className="platform-mark" data-platform={platform}>{mark}</span>
            <span className={'platform-badge' + (hasJobs ? ' is-active' : '')}>
              {hasJobs ? <Check /> : <span className="platform-badge-dot" />}
            </span>
          </span>
          <span><strong>{label}</strong><small>已收录 {desk.ready ? count : '—'} 个岗位</small></span>
          <ChevronRight aria-hidden="true" />
        </Link>
      })}
    </nav>
  </section>
}
