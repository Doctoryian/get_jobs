import { useMemo, useRef, useState } from 'react'
import Link from 'next/link'
import { ArrowRight, Bot, BriefcaseBusiness, CalendarClock, FileText, PlayCircle, Radar, Settings2, type LucideIcon } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { applicationWorklist, nextApplicationWorklistGroup } from '@/lib/application-worklist'
import { interviewAgenda, type TodayFollowUpAction, type TodayFollowUpReason } from '@/lib/workspace'
import { todayInbox } from '@/lib/follow-up'
import { PendingActions } from './FeedbackCenter'
import { ApplicationWorklist, type WorklistNavigation } from './ApplicationWorklist'
import { GlobalStrategyCenter } from './GlobalStrategyCenter'
import { InterviewReminders } from './InterviewFollowUp'
import { ManualDailyReport, ManualReviewQueue } from './ManualActions'
import { ManualWeeklyReview } from './ManualWeeklyReview'
import { DESKTOP_WORKSPACE, LOCAL_PREVIEW_PATH, selectWorkspaceView, toolHref, type WorkspaceView } from './navigation'
import type { Desk } from './ui'
import { OnboardingBanner } from './UsageGuide'
import { SearchJourney } from './SearchJourney'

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
  reply: '处理消息',
  verify: '核实结果',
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

function WorkModes() {
  return <section aria-label="求职操作模式" className={DESKTOP_WORKSPACE ? 'ws-stack' : 'ws-today-grid'}>
    <div className="ws-panel ws-stack">
      <h2><Radar size={18} aria-hidden="true" />整理与跟进（手动）</h2>
      <p className="ws-muted">在本机整理岗位、简历和进度，不会联系招聘方。由你在原渠道沟通或申请，再回来登记结果。</p>
      <div className="ws-actions">
        <Button type="button" variant="outline" onClick={() => selectWorkspaceView('radar')}>整理本机岗位<ArrowRight aria-hidden="true" /></Button>
      </div>
    </div>
    {!DESKTOP_WORKSPACE && <div className="ws-panel ws-stack">
      <h2><BriefcaseBusiness size={18} aria-hidden="true" />平台任务（自动化）</h2>
      <p className="ws-muted">抓岗预览不发消息、不申请。启动对外任务后，BOSS、猎聘可能发起沟通，前程无忧、智联可能提交申请。沟通不等于简历送达。</p>
      <div className="ws-actions">
        <Button asChild variant="outline"><Link href="/candidates" prefetch={false}>去候选总池核对<ArrowRight aria-hidden="true" /></Link></Button>
      </div>
    </div>}
  </section>
}

export function TodayOverview({ desk, open, openFollowUp, openGuide, preferences }: {
  desk: Desk; open: (id: string) => void; openFollowUp?: (id: string) => void; openGuide?: () => void; preferences: () => void
}) {
  const { data, today } = desk
  const { jobs, resumes } = data
  const [followUpLimit, setFollowUpLimit] = useState(FOLLOW_UP_PAGE_SIZE)
  const board = useMemo(() => applicationWorklist(data, today), [data, today])
  const worklist = useRef<WorklistNavigation>(null)
  const suggested = nextApplicationWorklistGroup(board)
  const group = suggested === 'prepare' && !resumes.length ? undefined : suggested
  const followUps = useMemo(() => todayInbox(data, today), [data, today])
  const countReason = (...kinds: TodayFollowUpReason['kind'][]) =>
    followUps.filter(item => item.reasons.some(reason => kinds.includes(reason.kind))).length
  const due = countReason('today_follow_up', 'overdue_follow_up')
  const unscheduled = countReason('unscheduled_application')
  const replies = countReason('message')
  const verify = countReason('verify')
  const agenda = interviewAgenda(jobs, today)
  const scheduleAgenda = {
    upcoming: agenda.upcoming.filter(({ round }) => round.date > today),
    awaiting: agenda.awaiting.filter(({ round }) => !!round.followUp && round.followUp > today),
    overdue: [],
  }
  const pendingRounds = followUps.reduce((count, item) => count + item.reasons.filter(r => r.roundId).length, 0)
  const futureRounds = scheduleAgenda.upcoming.length + scheduleAgenda.awaiting.length
  const interviewCount = pendingRounds + futureRounds

  const breakdown = [
    replies > 0 ? `${replies} 个岗位待回复` : '',
    verify > 0 ? `${verify} 个岗位结果待核实` : '',
    due > 0 ? `${due} 条到期或逾期` : '',
    pendingRounds > 0 ? `${pendingRounds} 项今日面试或待跟进轮次` : '',
    unscheduled > 0 ? `${unscheduled} 条已投未设日期` : '',
  ].filter(Boolean)

  const next: WorkspaceView = replies || verify || due || interviewCount || (!group && unscheduled) ? 'pipeline' : resumes.length ? 'radar' : 'materials'
  const handoff = next === 'pipeline' ? undefined : group
  const firstInterview = followUps[0]?.action === 'interview'
  const direct = replies > 0 || firstInterview || verify > 0
  const nextCopy = handoff ? { ...worklistSteps[handoff], summary: `${board[handoff].length} 个岗位。${worklistSteps[handoff].text}` } : {
    pipeline: direct ? {
      title: replies ? '先回复招聘方消息' : firstInterview ? '先看面试和回访' : '先核实平台操作结果',
      summary: `共 ${followUps.length} 个岗位需要跟进（${breakdown.join('，')}）。`,
      action: replies ? '处理首条消息' : firstInterview ? '查看首场面试或回访' : '核实首条结果',
    } : due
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
              ? `共 ${followUps.length} 个岗位需要跟进（${breakdown.join('，')}）。` +
                (futureRounds ? `另有 ${futureRounds} 项面试或回访日程。` : '')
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

  const compact = followUps.length > 0 || interviewCount > 0 || !!handoff
  const journey = !desk.demo && <>
    {!DESKTOP_WORKSPACE && <SearchJourney desk={desk} preferences={preferences} compact={compact} />}
    <WorkModes />
  </>

  return <div className="ws-stack">
    {!compact && journey}
    <div className="ws-today-grid">
      <section className="ws-panel ws-next">
        <p className="ws-kicker">下一步</p>
        <h2>{desk.ready ? nextCopy.title : '正在读取本机工作台…'}</h2>
        {desk.ready && <>
          <p className="ws-muted">{nextCopy.summary}</p>
          <div className="ws-actions">
            <Button type="button" aria-controls={handoff ? 'today-application-worklist' : undefined}
              onClick={() => direct ? open(followUps[0].job.id)
                : handoff ? worklist.current?.showAndFocus(handoff) : selectWorkspaceView(next)}>
              {nextCopy.action}<ArrowRight aria-hidden="true" />
            </Button>
            {!handoff && next === 'materials' && <Button variant="outline" type="button" onClick={() => selectWorkspaceView('radar')}>先看岗位</Button>}
            {direct && (due > 0 || unscheduled > 0) && <Button type="button" variant="outline"
              onClick={() => selectWorkspaceView('pipeline')}>{due ? '查看待跟进' : '查看未安排跟进'}</Button>}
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
          <p className="ws-muted">当前浏览器已收录的岗位暂无待办。不含未转入的候选操作，也不代表招聘平台没有新消息。</p>
        </div>
      </section>
    )}

    {desk.ready && followUps.length > 0 && <section className="ws-panel ws-stack ws-followup-panel" aria-label="今日必跟进">
      <div className="ws-heading">
        <div>
          <h2><CalendarClock size={18} aria-hidden="true" />今日必跟进 <span className="ws-pill ws-pill-green">{followUps.length} 个岗位</span></h2>
          <p>本浏览器按岗位合并待回复消息、操作核实、逾期与未排期跟进。未来面试单列下方日程。</p>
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
                {reasons.map((reason, index) => (
                  <span key={`${reason.kind}:${reason.roundId ?? index}`} className={`ws-pill ${reasonTone(reason)}`}>{reason.label}</span>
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
    {!DESKTOP_WORKSPACE && !desk.demo && desk.ready && <PendingActions desk={desk} open={open} />}
    {!DESKTOP_WORKSPACE && !desk.demo && desk.ready && <div className="ws-actions">
      <a className="text-sm font-medium text-primary hover:underline" href="/candidates?blind=1">独立判断新岗位 · 先盲标，再对照 Jev</a>
    </div>}
    {compact && journey}
    {desk.ready && <ApplicationWorklist board={board} demo={desk.demo} open={open} navigation={worklist} />}
    {openGuide && <OnboardingBanner visible={desk.ready && !desk.demo} onOpenGuide={openGuide} />}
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
        <h2>{DESKTOP_WORKSPACE ? 'AI 与消息通知设置' : '全局策略与护号中心'}</h2>
        <p>{DESKTOP_WORKSPACE ? '整理简历和岗位不需要启用 AI。需要配置 AI 模型、微信 ClawBot 或飞书通知时，可在此进入设置。'
          : '统一设置四平台共用的简历绑定、AI 分数门槛、养号恢复期/护号节奏与每日定时定量。'}</p>
      </div>
      <Button variant="outline" type="button" onClick={() => selectWorkspaceView('channels')}><Settings2 aria-hidden="true" />{DESKTOP_WORKSPACE ? '查看渠道与通知' : '打开全局策略与护号'}</Button>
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
        <div><h2><BriefcaseBusiness size={19} aria-hidden="true" />本机岗位渠道</h2><p>当前是便携版，只整理岗位、简历和进度，不会联系招聘方。可从岗位雷达导入本机历史。抓岗和申请需另用全功能安装版。</p></div>
      </div>
      <div>
        <Button type="button" variant="outline" onClick={() => selectWorkspaceView('radar')}><Radar aria-hidden="true" />去岗位雷达</Button>
      </div>
    </section>
  </div>

  return <GlobalStrategyCenter />
}
