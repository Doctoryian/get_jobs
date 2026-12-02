'use client'

import { useEffect, useState, useSyncExternalStore } from 'react'
import { ArrowRight, BookOpen, CalendarClock, CheckCircle2, FileText, HelpCircle, Radar, ShieldCheck, X } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { DESKTOP_WORKSPACE, selectWorkspaceView, type WorkspaceView } from './navigation'
import { Dialog } from './ui'

const ONBOARDING_KEY = 'get-jobs:onboarding:v1'
const ONBOARDING_EVENT = 'getjobs:onboarding-change'

function readOnboardingDismissed() {
  try {
    return window.localStorage.getItem(ONBOARDING_KEY) === 'dismissed'
  } catch {
    return true
  }
}

function subscribeOnboarding(callback: () => void) {
  const onStorage = (event: StorageEvent) => {
    if (!event.key || event.key === ONBOARDING_KEY) callback()
  }
  window.addEventListener('storage', onStorage)
  window.addEventListener(ONBOARDING_EVENT, callback)
  return () => {
    window.removeEventListener('storage', onStorage)
    window.removeEventListener(ONBOARDING_EVENT, callback)
  }
}

export function dismissOnboardingOnce() {
  try {
    window.localStorage.setItem(ONBOARDING_KEY, 'dismissed')
  } catch {
    // Ignore storage quota or private-mode restriction; UI still dismisses for this session.
  }
  window.dispatchEvent(new Event(ONBOARDING_EVENT))
}

export function resetOnboardingGuide() {
  try {
    window.localStorage.removeItem(ONBOARDING_KEY)
  } catch {
    // Ignore restricted storage.
  }
  window.dispatchEvent(new Event(ONBOARDING_EVENT))
}

const ONBOARDING_STEPS: ReadonlyArray<{
  step: string
  title: string
  detail: string
  view: WorkspaceView
  action: string
}> = [
  {
    step: '01',
    title: '收录并筛选岗位',
    detail: '手动粘贴 JD 自动提取字段，或导入本机历史；按城市、排除词和月薪下限快速去噪。',
    view: 'radar',
    action: '打开岗位雷达',
  },
  {
    step: '02',
    title: '准备多版本简历',
    detail: '按不同方向整理真实经历，可打印另存 A4 PDF，或导入 PDF／图片原件核对。',
    view: 'materials',
    action: '打开简历材料',
  },
  {
    step: '03',
    title: '原渠道投递并留痕',
    detail: '点开岗位核对匹配后，自行去招聘网站投递；回来登记实际提交的简历版本，方便日后溯源。',
    view: 'radar',
    action: '挑选岗位核对',
  },
  {
    step: '04',
    title: '每天看今日必跟进',
    detail: '逾期、今日到期、面试待回复和已投未设日期会自动收口到首页，不再漏跟进。',
    view: 'pipeline',
    action: '打开求职进度',
  },
]

export function OnboardingBanner({ visible, onOpenGuide }: { visible: boolean; onOpenGuide: () => void }) {
  const persistedDismissed = useSyncExternalStore(subscribeOnboarding, readOnboardingDismissed, () => true)
  const [fallbackDismissed, setFallbackDismissed] = useState(false)

  useEffect(() => {
    const onChange = () => {
      if (!readOnboardingDismissed()) setFallbackDismissed(false)
    }
    window.addEventListener(ONBOARDING_EVENT, onChange)
    return () => window.removeEventListener(ONBOARDING_EVENT, onChange)
  }, [])

  if (!visible || persistedDismissed || fallbackDismissed) return null

  function dismiss() {
    dismissOnboardingOnce()
    if (!readOnboardingDismissed()) {
      setFallbackDismissed(true)
    }
  }

  return (
    <section className="ws-panel ws-stack ws-onboarding" aria-label="新手引导">
      <div className="ws-heading">
        <div>
          <p className="ws-kicker">首次使用提示 · 仅显示一次</p>
          <h2>4 步用好 Get Jobs 个人求职工作台</h2>
          <p>工作台只在本机帮你筛选、准备和跟进，绝不代发消息或自动投递。关闭后不再重复弹出，随时可在右上角「使用说明」重看。</p>
        </div>
        <div className="ws-actions">
          <Button type="button" size="sm" variant="outline" onClick={onOpenGuide}>
            <BookOpen aria-hidden="true" />查看操作说明
          </Button>
          <Button type="button" size="sm" onClick={dismiss}>
            <CheckCircle2 aria-hidden="true" />知道了，不再提示
          </Button>
          <Button type="button" size="icon" variant="ghost" aria-label="关闭新手引导" onClick={dismiss}>
            <X aria-hidden="true" />
          </Button>
        </div>
      </div>
      <ol className="ws-onboarding-grid">
        {ONBOARDING_STEPS.map(item => (
          <li key={item.step} className="ws-onboarding-step">
            <span className="ws-step-num" aria-hidden="true">{item.step}</span>
            <div className="ws-stack" style={{ gap: '.3rem' }}>
              <strong>{item.title}</strong>
              <p className="ws-muted">{item.detail}</p>
            </div>
            <button type="button" className="ws-step-link" onClick={() => selectWorkspaceView(item.view)}>
              {item.action}<ArrowRight size={14} aria-hidden="true" />
            </button>
          </li>
        ))}
      </ol>
    </section>
  )
}

type GuideSection = 'radar' | 'materials' | 'apply' | 'followup' | 'data'

const GUIDE_SECTIONS: ReadonlyArray<{
  id: GuideSection
  label: string
  title: string
  intro: string
  steps: ReadonlyArray<{ heading: string; detail: string }>
  tip: string
}> = [
  {
    id: 'radar',
    label: '1. 筛岗位',
    title: '找岗位、精准筛选与对比（岗位雷达）',
    intro: '先把不合适的岗位快速淘汰，只把真正值得投的机会留下来深看。',
    steps: [
      {
        heading: '录入或导入岗位',
        detail: '点「录入岗位」粘贴整段 JD，点击「从描述填入空白字段」会自动识别岗位、公司、地点、薪资与链接（不覆盖手填内容）；也可点「导入本机记录」从四平台已有分析记录里勾选导入，系统按编号与链接自动去重。',
      },
      {
        heading: '多条件筛选规则',
        detail: '搜索框多个关键词用空格分隔（需全部命中）；展开「更多筛选与排序」可填排除关键词（支持空格或顿号分隔，如“外包 实习”）、城市、来源、进度与月薪下限。月薪按区间下限比较，年薪/日薪/面议默认不混算，需纳入时手动勾选即可。',
      },
      {
        heading: '保存常用视图与并排对比',
        detail: '设置好常用筛选后点「保存当前筛选」可一键复用；在岗位卡片左下角勾选「对比」（最多 3 个），可把薪资、地点、技能与进度放一屏横向比较。',
      },
    ],
    tip: '建议先点「求职偏好」填好目标岗位、城市、最低月薪和核心技能，每张岗位卡都会自动标出符合与待核实项。',
  },
  {
    id: 'materials',
    label: '2. 整简历',
    title: '准备多方向简历与核对原件（简历材料）',
    intro: '针对不同岗位方向维护清晰版本，避免一份简历海投所有岗位。',
    steps: [
      {
        heading: '新建与预览文本简历',
        detail: '在「简历材料」点「新建简历版本」，填写真实简介、技能和可核实的项目证据；点「预览简历」可一键下载纯文本、复制文字，或在浏览器打印面板选择「另存为 PDF」。',
      },
      {
        heading: '导入 PDF／图片简历原件',
        detail: '如需管理原件，点「导入 PDF／图片简历」解锁本机访问码后上传（≤ 8 MB、最多 8 页）。核对识别出的字段并确认版本，再按需加入工作台；编辑工作台文本副本不会改写已确认的原件版本。',
      },
      {
        heading: '按岗位准备面试故事',
        detail: '在「简历材料」下方的「面试准备」下拉框选中具体岗位，系统会按该岗位技能生成可复制的 STAR 准备清单，方便提前梳理项目证据和反问。',
      },
    ],
    tip: '修改已关联到岗位的简历内容后，系统会提示重新核对材料，确保投出前看到的永远是最新内容。',
  },
  {
    id: 'apply',
    label: '3. 去投递',
    title: '原渠道自行投递与人工留痕（版本溯源）',
    intro: 'Get Jobs 不会替你发消息或传简历；投递由你在原招聘渠道亲自完成，再回工作台留痕。',
    steps: [
      {
        heading: '投递前最后核对',
        detail: '点开目标岗位，在「投递准备」选好本次要用的简历版本，查看关键词命中/缺失证据、勾选准备清单并可一键复制开场文案；如其他渠道存在同名岗位线索，系统会给出防重提醒。',
      },
      {
        heading: '打开原渠道自行提交',
        detail: '点「去原渠道投递」确认域名一致后在新窗口完成投递。仅仅打开链接不会自动标为已投递。',
      },
      {
        heading: '回来登记人工留痕与实际版本',
        detail: '提交完成后，回到该岗位详情的「人工操作留痕」，选择日期、渠道、投递、本人确认已发出，并显式选择当时实际提交的简历版本。即使后续改了草稿版，收到 HR 回复也能 1 秒回查当时投的是哪一版。',
      },
    ],
    tip: '同一岗位、同一天、同一渠道、同一类型只保留一条留痕；若当时不确定是否发出，可先记「待核实」，后续核实后再更正。',
  },
  {
    id: 'followup',
    label: '4. 做跟进',
    title: '每日跟进、回复关联与面试记录（今天 & 求职进度）',
    intro: '每天打开首页先清掉「今日必跟进」，把遗漏率降到最低。',
    steps: [
      {
        heading: '看懂首页「今日必跟进」',
        detail: '首页自动按岗位合并三类必须立刻处理的事项：已逾期/今日到期的跟进、过期或今日待回复的面试、以及已本人确认投递但从未设跟进日期的岗位（超过 7 天仍保留）。未来尚未到期的面试单列在下方日程，不混入必跟进计数。',
      },
      {
        heading: '区分「今日必跟进」与「投递待办」',
        detail: '「今日必跟进」是你已经推进或投出、今天必须处理的事；下方的「投递待办」专管投递前准备、线索核实与留痕登记，两者职责分开，不会混算。',
      },
      {
        heading: '收到回复直连面试与改期留档',
        detail: '在岗位详情的「人工操作留痕」里登记收到回复的日期后，可直接「从回复新增面试」或关联已有轮次；面试改期会自动保留原时间历史，多轮面试互不覆盖。',
      },
    ],
    tip: '若同时在看多个机会并收到 Offer，不会影响其他岗位；只有确认接受后，才需到「本机试跑」手动暂停。',
  },
  {
    id: 'data',
    label: '5. 数据与安全',
    title: '本机数据存储、JSON 备份与安全边界',
    intro: '所有工作台数据默认只存在你自己的浏览器本机，不上传云端。',
    steps: [
      {
        heading: '定期导出 JSON 备份',
        detail: '点击顶部「本机数据 → 下载工作台备份」可保存明文 JSON 备份（含岗位、简历文本、留痕与面试）。换浏览器、换端口或清理浏览器缓存前请先备份；恢复时预览数量并二次确认才会覆盖。',
      },
      {
        heading: '离线可用与本机后端分工',
        detail: DESKTOP_WORKSPACE ? '手动整理岗位、简历和进度不需要访问码；导入本机岗位历史、导入简历和本机试跑需要解锁。桌面版不连接招聘平台、云端 AI 或站外通知。'
          : '「今天」「岗位雷达」「求职进度」「简历材料」全部支持纯静态离线使用；只有「导入 PDF／图片简历」「本机试跑」及「渠道与通知」里的四平台工具需要启动本机后端并输入访问码。',
      },
      {
        heading: '随时体验与不留脏数据',
        detail: '点右上角「体验示例」可随时用虚构岗位练手，退出示例或刷新页面即自动丢弃示例编辑，不会污染你的真实工作台记录。',
      },
    ],
    tip: '备份文件为明文 JSON，可能包含简历正文与求职备注，请妥善保存在个人设备，不要公开上传。',
  },
]

export function UsageGuideDialog({ onClose }: { onClose: () => void }) {
  const [section, setSection] = useState<GuideSection>('radar')
  const active = GUIDE_SECTIONS.find(item => item.id === section) ?? GUIDE_SECTIONS[0]

  return (
    <Dialog
      title="Get Jobs 操作说明"
      subtitle="按真实求职步骤整理的具体用法，随时可查。所有操作都在本机完成，工作台不会替你自动投递。"
      onClose={onClose}
      wide
    >
      <div className="ws-stack">
        <div className="ws-guide-nav" role="tablist" aria-label="操作说明章节">
          {GUIDE_SECTIONS.map(item => (
            <button
              key={item.id}
              type="button"
              role="tab"
              aria-selected={item.id === active.id}
              className={`ws-guide-tab${item.id === active.id ? ' is-active' : ''}`}
              onClick={() => setSection(item.id)}
            >
              {item.label}
            </button>
          ))}
        </div>

        <section className="ws-panel ws-stack" aria-label={active.title}>
          <div>
            <h3>{active.title}</h3>
            <p className="ws-muted">{active.intro}</p>
          </div>
          <ol className="ws-guide-steps">
            {active.steps.map((step, index) => (
              <li key={step.heading} className="ws-guide-step">
                <span className="ws-step-num" aria-hidden="true">{String(index + 1).padStart(2, '0')}</span>
                <div className="ws-stack" style={{ gap: '.2rem' }}>
                  <strong>{step.heading}</strong>
                  <p className="ws-muted">{step.detail}</p>
                </div>
              </li>
            ))}
          </ol>
          <div className="ws-message">
            <ShieldCheck size={17} aria-hidden="true" />
            <span>{active.tip}</span>
          </div>
        </section>

        <div className="ws-heading">
          <div className="ws-actions">
            <Button type="button" size="sm" variant="outline" onClick={() => { selectWorkspaceView('radar'); onClose() }}>
              <Radar aria-hidden="true" />去岗位雷达
            </Button>
            <Button type="button" size="sm" variant="outline" onClick={() => { selectWorkspaceView('materials'); onClose() }}>
              <FileText aria-hidden="true" />去简历材料
            </Button>
            <Button type="button" size="sm" variant="outline" onClick={() => { selectWorkspaceView('pipeline'); onClose() }}>
              <CalendarClock aria-hidden="true" />去求职进度
            </Button>
            <Button type="button" size="sm" variant="ghost" onClick={() => { resetOnboardingGuide(); selectWorkspaceView('today'); onClose() }}>
              重新显示首页引导
            </Button>
          </div>
          <Button type="button" onClick={onClose}>我知道了</Button>
        </div>
      </div>
    </Dialog>
  )
}

export function PageHelpTip({ title, items }: { title: string; items: ReadonlyArray<string> }) {
  return (
    <details className="ws-help-tip">
      <summary>
        <HelpCircle size={15} aria-hidden="true" />
        <span>{title}</span>
      </summary>
      <ul className="ws-help-list">
        {items.map(text => <li key={text}>{text}</li>)}
      </ul>
    </details>
  )
}
