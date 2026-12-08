import { useMemo, useRef, useState } from 'react'
import Link from 'next/link'
import { ArrowRight, Bot, BriefcaseBusiness, CalendarClock, FileText, PlayCircle, Radio, Radar, Settings2, type LucideIcon } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { applicationWorklist, nextApplicationWorklistGroup } from '@/lib/application-worklist'
import { interviewAgenda, jobQueue, manualUnscheduledFollowUps, todayFollowUps, type TodayFollowUpAction, type TodayFollowUpReason } from '@/lib/workspace'
import { ApplicationWorklist, type WorklistNavigation } from './ApplicationWorklist'
import { InterviewReminders } from './InterviewFollowUp'
import { ManualDailyReport, ManualReviewQueue } from './ManualActions'
import { ManualWeeklyReview } from './ManualWeeklyReview'
import { DESKTOP_WORKSPACE, LOCAL_PREVIEW_PATH, platformTools, selectWorkspaceView, toolHref, type WorkspaceView } from './navigation'
import type { Desk } from './ui'
import { OnboardingBanner } from './UsageGuide'

type Count = { icon: LucideIcon; label: string; value: number }

const FOLLOW_UP_PAGE_SIZE = 8

const worklistSteps = {
  ready: { title: '已有岗位待本人投递', action: '查看待本人投递', text: '材料已核对，去原渠道前再确认没有重复。' },
  verify: { title: '先核实已有投递线索', action: '查看待核实岗位', text: '这些岗位需要先查清原渠道的记录，不要重复投递。' },
  prepare: { title: '继续准备已收藏的岗位', action: '查看待准备岗位', text: '补齐简历、准备清单或原渠道信息，再决定是否投递。' },
}

const reasonTone = (reason: TodayFollowUpReason) => {
  if (reason.urgency === 0) return 'ws-pill-red'
  if (reason.kind === 'today_follow_up') return 'ws-pill-green'
  return 'ws-pill-warm'
}

const followUpActionLabel: Record<TodayFollowUpAction, string> = {
  schedule: '设置跟进日期',
  interview: '更新面试',
  'follow-up': '去跟进',
}

function Counts({ title, items, ready }: { title: string; items: Count[]; ready: boolean }) {
  return <section className="ws-panel ws-stack">
    <h2>{title}</h2>
    <dl className="ws-counts">
      {items.map(({ icon: Icon, label, value }) => <div key={label}>
        <dt><Icon size={16} aria-hidden="true" />{label}</dt>
        <dd>{ready ? value : '—'}</dd>
      </div>)}
    </dl>
  </section>
}

export function TodayOverview({ desk, open, openFollowUp, openGuide }: {
  desk: Desk; open: (id: string) => void; openFollowUp?: (id: string) => void; openGuide?: () => void
}) {
  const { data, today } = desk
  const { jobs, resumes } = data
  const [followUpLimit, setFollowUpLimit] = useState(FOLLOW_UP_PAGE_SIZE)
  const board = useMemo(() => applicationWorklist(data, today), [data, today])
  const worklist = useRef<WorklistNavigation>(null)
  const suggested = nextApplicationWorklistGroup(board)
  const group = suggested === 'prepare' && !resumes.length ? undefined : suggested
  const due = jobQueue(jobs, today).length
  const agenda = interviewAgenda(jobs, today)
  const interviewCount = agenda.upcoming.length + agenda.awaiting.length + agenda.overdue.length
  const unscheduled = useMemo(() => manualUnscheduledFollowUps(data.manualActions ?? [], jobs, today).length,
    [data.manualActions, jobs, today])
  const followUps = useMemo(() => todayFollowUps(data, today), [data, today])
  const scheduleAgenda = useMemo(() => ({
    upcoming: agenda.upcoming,
    awaiting: agenda.awaiting.filter(({ round }) => !!round.followUp && round.followUp > today),
    overdue: [],
  }), [agenda.awaiting, agenda.upcoming, today])

  const breakdown = [
    due > 0 ? `${due} 条到期或逾期` : '',
    (agenda.overdue.length + agenda.awaiting.filter(({ round }) => !round.followUp || round.followUp <= today).length) > 0
      ? `${agenda.overdue.length + agenda.awaiting.filter(({ round }) => !round.followUp || round.followUp <= today).length} 项面试待更新或待回复` : '',
    unscheduled > 0 ? `${unscheduled} 条已投未设日期` : '',
  ].filter(Boolean)

  const next: WorkspaceView = due || interviewCount || (!group && unscheduled) ? 'pipeline' : resumes.length ? 'radar' : 'materials'
  const handoff = next === 'pipeline' ? undefined : group
  const nextCopy = handoff ? { ...worklistSteps[handoff], summary: `${board[handoff].length} 个岗位。${worklistSteps[handoff].text}` } : {
    pipeline: due
      ? {
          title: '先处理今日必跟进',
          summary: breakdown.length > 1
            ? `共 ${followUps.length} 个岗位需要跟进（${breakdown.join('，')}）。`
            : `本机有 ${due} 条到期或逾期的跟进。`,
          action: '查看待跟进',
        }
      : interviewCount
        ? {
            title: followUps.length > 0 ? '先处理今日必跟进与面试' : '先看看近期面试日程',
            summary: breakdown.length > 0
              ? `共 ${followUps.length} 个岗位需要跟进（${breakdown.join('，')}）；另有 ${agenda.upcoming.length} 场近期面试日程。`
              : `本机有 ${interviewCount} 项面试安排或待回复。`,
            action: '查看求职进度',
          }
        : {
            title: '有已投岗位还没安排跟进',
            summary: `有 ${unscheduled} 个本人确认投递的岗位未设跟进日期。`,
            action: '查看未安排跟进',
          },
    radar: { title: '找出值得申请的岗位', summary: '简历已保存在本机。按城市、薪资或技能筛选，还可以比较岗位。', action: '去岗位雷达' },
    materials: { title: '先准备一份可复用的简历', summary: '整理真实经历和项目证据。手头已有岗位，也可以先去收录。', action: '准备简历' },
  }[next]

  return <div className="ws-stack">
    {openGuide && <OnboardingBanner visible={desk.ready && !desk.demo} onOpenGuide={openGuide} />}
    <div className="ws-today-grid">
      <section className="ws-panel ws-next">
        <p className="ws-kicker">下一步</p>
        <h2>{desk.ready ? nextCopy.title : '正在读取本机工作台…'}</h2>
        {desk.ready && <>
          <p className="ws-muted">{nextCopy.summary}</p>
          <div className="ws-actions">
            <Button type="button" aria-controls={handoff ? 'today-application-worklist' : undefined}
              onClick={() => handoff ? worklist.current?.showAndFocus(handoff) : selectWorkspaceView(next)}>
              {nextCopy.action}<ArrowRight aria-hidden="true" />
            </Button>
            {!handoff && next === 'materials' && <Button variant="outline" type="button" onClick={() => selectWorkspaceView('radar')}>先看岗位</Button>}
          </div>
        </>}
      </section>
      <Counts ready={desk.ready} title={desk.demo ? '示例概览' : '本机概览'} items={[
        { icon: CalendarClock, label: '今日必跟进', value: followUps.length },
        { icon: Radar, label: '收录岗位', value: jobs.length },
        { icon: FileText, label: '简历版本', value: resumes.length },
      ]} />
    </div>

    {desk.ready && jobs.length > 0 && followUps.length === 0 && (
      <section className="ws-panel ws-all-clear" aria-label="今日必跟进状态">
        <svg viewBox="0 0 44 44" width="40" height="40" fill="none" aria-hidden="true" className="shrink-0">
          <circle cx="22" cy="22" r="20" fill="var(--ws-green-soft)" stroke="hsl(var(--primary) / 0.28)" strokeWidth="1.5" />
          <path d="M14.5 22.5L19.5 27.5L29.5 16.5" stroke="var(--ws-green)" strokeWidth="2.5" strokeLinecap="round" strokeLinejoin="round" />
        </svg>
        <div className="min-w-0">
          <h3>今日必跟进已全部清零</h3>
          <p className="ws-muted">当前没有逾期、今日到期、面试待回复或已投未设日期的事项，可以专心筛新岗位或准备材料。</p>
        </div>
      </section>
    )}

    {desk.ready && followUps.length > 0 && <section className="ws-panel ws-stack ws-followup-panel" aria-label="今日必跟进">
      <div className="ws-heading">
        <div>
          <h2><CalendarClock size={18} aria-hidden="true" />今日必跟进 <span className="ws-pill ws-pill-green">{followUps.length} 个岗位</span></h2>
          <p>合并展示已逾期、今日到期或面试待回复、以及已确认投递但未设日期的活跃岗位；未来面试单列下方日程。</p>
        </div>
        <Button type="button" size="sm" variant="outline" onClick={() => selectWorkspaceView('pipeline')}>
          打开求职进度<ArrowRight aria-hidden="true" />
        </Button>
      </div>
      <ul className="ws-lines" aria-label="今日必跟进岗位列表">
        {followUps.slice(0, followUpLimit).map(({ job, reasons, action }) => {
          const trigger = action === 'schedule' || action === 'follow-up' ? (openFollowUp ?? open) : open
          const details = reasons.map(r => r.detail).filter(Boolean)
          return <li key={job.id} className="ws-followup-row">
            <div className="ws-row-main ws-break">
              <button type="button" className="ws-title-button" onClick={() => open(job.id)}>
                {job.title} · {job.company}
              </button>
              <div className="ws-followup-reasons">
                {reasons.map((reason, idx) => (
                  <span key={`${reason.kind}-${idx}`} className={`ws-pill ${reasonTone(reason)}`}>{reason.label}</span>
                ))}
              </div>
              {details.length > 0 && <p className="ws-followup-sub">下一步：{details.join('；')}</p>}
            </div>
            <Button type="button" size="sm" variant={action === 'schedule' ? 'default' : 'outline'}
              aria-label={`${followUpActionLabel[action]}：${job.title} · ${job.company}`}
              onClick={() => trigger(job.id)}>
              {followUpActionLabel[action]}
            </Button>
          </li>
        })}
      </ul>
      {followUps.length > followUpLimit && <div>
        <Button type="button" size="sm" variant="outline" onClick={() => setFollowUpLimit(value => value + FOLLOW_UP_PAGE_SIZE)}>
          显示更多必跟进（剩余 {followUps.length - followUpLimit} 个）
        </Button>
      </div>}
    </section>}

    {desk.ready && <InterviewReminders agenda={scheduleAgenda} today={desk.today} open={open} />}
    {desk.ready && <ApplicationWorklist board={board} demo={desk.demo} open={open} navigation={worklist} />}
    {desk.ready && !desk.demo && <>
      <ManualReviewQueue desk={desk} open={open} />
      <ManualDailyReport desk={desk} open={open} />
      <ManualWeeklyReview desk={desk} open={open} />
    </>}
    {!desk.demo && <section className="ws-panel ws-heading">
      <div><h2>演练这一批怎么投</h2><p>选好岗位和已确认的简历，先预览动作与跳过原因。本机试跑不会向招聘平台发送任何内容。</p></div>
      <Button asChild variant="outline"><Link href={LOCAL_PREVIEW_PATH} prefetch={false}><PlayCircle aria-hidden="true" />打开本机试跑</Link></Button>
    </section>}
    <section className="ws-panel ws-heading">
      <div>
        <h2>{DESKTOP_WORKSPACE ? 'AI 与消息通知设置' : '准备好再配置渠道'}</h2>
        <p>{DESKTOP_WORKSPACE ? '整理简历和岗位不需要启用 AI。需要配置 AI 模型、微信 ClawBot 或飞书通知时，可在此进入设置。'
          : '整理简历和岗位不需要连接平台。只有需要平台工具、AI 或通知时，再打开设置。'}</p>
      </div>
      <Button variant="outline" type="button" onClick={() => selectWorkspaceView('channels')}><Settings2 aria-hidden="true" />查看渠道与通知</Button>
    </section>
  </div>
}

export function ChannelDirectory({ demo }: { demo: boolean }) {
  if (demo) return <section className="ws-panel ws-stack">
    <h2>示例模式不连接招聘平台</h2>
    <p className="ws-muted">{DESKTOP_WORKSPACE ? '退出示例后，可从岗位雷达导入本机岗位历史。' : '退出示例后，再打开真实的渠道、AI 或通知设置。'}</p>
  </section>

  if (DESKTOP_WORKSPACE) return <div className="ws-today-grid">
    <section className="ws-panel ws-stack">
      <div className="ws-heading">
        <div><h2><Bot size={19} aria-hidden="true" />AI 与通知配置</h2><p>支持配置 AI 模型供应商与生成策略，以及微信 ClawBot、飞书应用机器人、飞书群与企业微信群通知，配置保存在本机数据库。</p></div>
      </div>
      <ul className="ws-tool-list">
        <li><Link href={toolHref('/ai-config', 'channels')} prefetch={false}>
          <span><Bot size={17} aria-hidden="true" />AI 与通知</span><ArrowRight size={17} aria-hidden="true" />
        </Link></li>
      </ul>
    </section>
    <section className="ws-panel ws-stack">
      <div className="ws-heading">
        <div><h2><BriefcaseBusiness size={19} aria-hidden="true" />本机岗位渠道</h2><p>可从岗位雷达导入已有的本机历史；投递由本人在原渠道完成。桌面版不包含平台自动登录或自动投递任务。</p></div>
      </div>
      <div>
        <Button type="button" variant="outline" onClick={() => selectWorkspaceView('radar')}><Radar aria-hidden="true" />去岗位雷达</Button>
      </div>
    </section>
  </div>

  return <div className="ws-today-grid">
    <section className="ws-panel ws-stack">
      <div className="ws-heading">
        <div><h2><BriefcaseBusiness size={19} aria-hidden="true" />招聘平台</h2><p>按平台打开原有设置与投递分析。打开页面不会替你启动投递。</p></div>
      </div>
      <ul className="ws-tool-list">
        {platformTools.map(tool => <li key={tool.path}>
          <Link href={toolHref(tool.path, 'channels')} prefetch={false}>
            <span>{tool.label}</span><ArrowRight size={17} aria-hidden="true" />
          </Link>
        </li>)}
      </ul>
    </section>
    <section className="ws-panel ws-stack">
      <div className="ws-heading">
        <div><h2><Settings2 size={19} aria-hidden="true" />配置工具</h2><p>连接状态在对应设置页查看；这里不会读取账号或配置。</p></div>
      </div>
      <ul className="ws-tool-list">
        <li><Link href={toolHref('/ai-config', 'channels')} prefetch={false}>
          <span><Bot size={17} aria-hidden="true" />AI 与通知（推荐统一入口）</span><ArrowRight size={17} aria-hidden="true" />
        </Link></li>
        <li><Link href={toolHref('/env-config', 'channels')} prefetch={false}>
          <span><Radio size={17} aria-hidden="true" />环境配置（旧版兼容）</span><ArrowRight size={17} aria-hidden="true" />
        </Link></li>
      </ul>
    </section>
  </div>
}
