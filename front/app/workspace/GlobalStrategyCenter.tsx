'use client'

import { useCallback, useEffect, useState } from 'react'
import Link from 'next/link'
import {
  AlertTriangle,
  ArrowRight,
  Bot,
  CheckCircle2,
  ChevronDown,
  ChevronUp,
  Clock,
  FileText,
  Layers,
  Play,
  Radio,
  RefreshCw,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { API_BASE } from '@/lib/api'
import { toolHref } from './navigation'

type PlatformKey = 'boss' | 'liepin' | '51job' | 'zhilian'
type PacePreset = 'recovery' | 'conservative' | 'balanced' | 'fast'

interface ResumeVersionItem {
  id: string
  sourceId: string
  label: string
  createdAt: number
  summaryPreview?: string
  skillsPreview?: string
}

interface MatchProfile {
  boundVersionId: string
  minScore: number
  pacePreset: PacePreset
  paceLabel?: string
  autoRouteResume: boolean
  crossPlatformDedup: boolean
  versions: ResumeVersionItem[]
  resumePreview: string
}

interface RiskStatus {
  healthLevel: 'healthy' | 'caution' | 'alert'
  healthLabel: string
  healthSummary: string
  activeHoursEnabled: boolean
  activeStart: string
  activeEnd: string
  withinActiveHours: boolean
  hourlyCount: number
  hourlyLimit: number
  hourlyCardClicks?: number
  hourlyCardClickLimit?: number
  maxSessionMinutes?: number
  maxCardsPerKeyword?: number
  todayDelivered: number
  dailyLimit: number
  pendingHighScoreCount: number
  pacePreset: PacePreset
  paceLabel?: string
  aiFailClosed: boolean
  activeAlert: boolean
  alertId: number
  alertPlatform?: string
  alertReason?: string
  alertAt?: string
}

interface ScheduleState {
  enabled: boolean
  times: string[]
  timesText: string
  weekdaysOnly: boolean
  platforms: string[]
  dailyLimit: number
  mode: 'scan' | 'deliver'
  todayDate: string
  todayDeliveredCount: number
  remainingToday: number
  running: boolean
  lastRunAt: string
  lastSummary: string
}

interface RecommendedTrack {
  name: string
  reason: string
  keywords: string[]
}

interface RecommendationResult {
  tracks: RecommendedTrack[]
  keywords: string[]
  blackJobs: string[]
  suggestedSalaryMin: number
  suggestedSalaryMax: number
  sayHi: string
}

const PLATFORM_LABELS: Record<PlatformKey, string> = {
  boss: 'BOSS直聘',
  liepin: '猎聘',
  '51job': '前程无忧',
  zhilian: '智联招聘',
}

const PACE_OPTIONS: Array<{
  value: PacePreset
  label: string
  badge?: string
  summary: string
  detail: string
}> = [
  {
    value: 'recovery',
    label: '养号恢复期',
    badge: '触发验证后首选',
    summary: '25–55s · 详情≤25次/时 · 每日≤6投',
    detail: '单次最长 12 分钟自动收尾 · 自动暂停首句发图片简历',
  },
  {
    value: 'conservative',
    label: '保守护号',
    badge: '日常推荐',
    summary: '14–28s · 详情≤45次/时 · 投递≤12/时',
    detail: '单次最长 20 分钟自动休整 · 连续异常 2 次立即熔断',
  },
  {
    value: 'balanced',
    label: '标准均衡',
    summary: '8–18s · 详情≤70次/时 · 投递≤20/时',
    detail: '单次最长 25 分钟自动休整 · 连续异常 3 次熔断',
  },
  {
    value: 'fast',
    label: '高效冲刺',
    summary: '4–10s · 详情≤110次/时 · 投递≤35/时',
    detail: '单次最长 35 分钟 · 仅建议老号短时冲刺使用',
  },
]

export function GlobalStrategyCenter() {
  const [loading, setLoading] = useState(true)
  const [offline, setOffline] = useState(false)
  const [notice, setNotice] = useState<{ text: string; error?: boolean } | null>(null)
  const [showWarmupGuide, setShowWarmupGuide] = useState(false)

  const [profile, setProfile] = useState<MatchProfile>({
    boundVersionId: '',
    minScore: 70,
    pacePreset: 'conservative',
    autoRouteResume: true,
    crossPlatformDedup: true,
    versions: [],
    resumePreview: '',
  })
  const [risk, setRisk] = useState<RiskStatus | null>(null)
  const [activeHoursEnabled, setActiveHoursEnabled] = useState(true)
  const [activeStart, setActiveStart] = useState('08:30')
  const [activeEnd, setActiveEnd] = useState('22:30')
  const [aiFailClosed, setAiFailClosed] = useState(true)

  const [schedule, setSchedule] = useState<ScheduleState>({
    enabled: false,
    times: ['09:30'],
    timesText: '09:30',
    weekdaysOnly: true,
    platforms: ['boss', 'liepin', '51job', 'zhilian'],
    dailyLimit: 15,
    mode: 'scan',
    todayDate: '',
    todayDeliveredCount: 0,
    remainingToday: 15,
    running: false,
    lastRunAt: '',
    lastSummary: '',
  })

  const [savingProfile, setSavingProfile] = useState(false)
  const [savingRisk, setSavingRisk] = useState(false)
  const [ackBusy, setAckBusy] = useState(false)
  const [recommending, setRecommending] = useState(false)
  const [applyingRec, setApplyingRec] = useState(false)
  const [recommendation, setRecommendation] = useState<RecommendationResult | null>(null)
  const [savingSchedule, setSavingSchedule] = useState(false)
  const [runningScheduleNow, setRunningScheduleNow] = useState(false)

  const showMessage = useCallback((text: string, error = false) => {
    setNotice({ text, error })
  }, [])

  const loadAll = useCallback(async () => {
    setLoading(true)
    try {
      const [profRes, riskRes, schedRes] = await Promise.all([
        fetch(`${API_BASE}/api/match/profile`, { cache: 'no-store' }),
        fetch(`${API_BASE}/api/risk/status`, { cache: 'no-store' }),
        fetch(`${API_BASE}/api/match/schedule`, { cache: 'no-store' }),
      ])
      if (!profRes.ok && !riskRes.ok && !schedRes.ok) {
        setOffline(true)
        return
      }
      setOffline(false)
      if (profRes.ok) {
        const pj = await profRes.json()
        if (pj?.success && pj.data) {
          setProfile({
            boundVersionId: pj.data.boundVersionId ?? '',
            minScore: pj.data.minScore ?? 70,
            pacePreset: (pj.data.pacePreset || 'balanced') as PacePreset,
            paceLabel: pj.data.paceLabel,
            autoRouteResume: pj.data.autoRouteResume !== false,
            crossPlatformDedup: pj.data.crossPlatformDedup !== false,
            versions: pj.data.versions || [],
            resumePreview: pj.data.resumePreview || '',
          })
        }
      }
      if (riskRes.ok) {
        const rj = await riskRes.json()
        if (rj?.success && rj.data) {
          setRisk(rj.data)
          setActiveHoursEnabled(rj.data.activeHoursEnabled !== false)
          setActiveStart(rj.data.activeStart || '08:30')
          setActiveEnd(rj.data.activeEnd || '22:30')
          setAiFailClosed(rj.data.aiFailClosed !== false)
        }
      }
      if (schedRes.ok) {
        const sj = await schedRes.json()
        if (sj?.success && sj.data) {
          setSchedule(sj.data)
        }
      }
    } catch {
      setOffline(true)
    } finally {
      setLoading(false)
    }
  }, [])

  useEffect(() => {
    void loadAll()
  }, [loadAll])

  const updateProfileSettings = async (patch: Partial<MatchProfile>, successText?: string) => {
    setSavingProfile(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/match/profile`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(patch),
      })
      const json = await res.json()
      if (res.ok && json?.success && json.data) {
        setProfile({
          boundVersionId: json.data.boundVersionId ?? '',
          minScore: json.data.minScore ?? 70,
          pacePreset: (json.data.pacePreset || 'balanced') as PacePreset,
          paceLabel: json.data.paceLabel,
          autoRouteResume: json.data.autoRouteResume !== false,
          crossPlatformDedup: json.data.crossPlatformDedup !== false,
          versions: json.data.versions || [],
          resumePreview: json.data.resumePreview || '',
        })
        showMessage(successText || '全局策略已保存，立即对四个招聘平台统一生效。')
        void loadAll()
      } else {
        showMessage(json?.message || '保存全局策略失败', true)
      }
    } catch {
      showMessage('保存全局策略失败，请确认本机 Get Job 服务运行中。', true)
    } finally {
      setSavingProfile(false)
    }
  }

  const saveRiskConfig = async () => {
    setSavingRisk(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/risk/config`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          activeHoursEnabled,
          activeStart,
          activeEnd,
          aiFailClosed,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        if (json.data) setRisk(json.data)
        showMessage(json.message || '安全工作时段与护号护栏已保存。')
      } else {
        showMessage(json?.message || '保存护号护栏失败', true)
      }
    } catch {
      showMessage('保存护号护栏失败，请检查后端连接。', true)
    } finally {
      setSavingRisk(false)
    }
  }

  const handleAckAlert = async () => {
    setAckBusy(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/risk/ack-alert`, { method: 'POST' })
      const json = await res.json()
      if (res.ok && json?.success) {
        if (json.data) setRisk(json.data)
        showMessage(json.message || '已解除人工接管告警。建议切换「养号恢复期」并冷却 24–48 小时后再开启自动投递。')
      } else {
        showMessage(json?.message || '解除告警失败', true)
      }
    } catch {
      showMessage('解除告警请求失败。', true)
    } finally {
      setAckBusy(false)
    }
  }

  const handleRecommend = async () => {
    setRecommending(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/match/recommend-filters`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ versionId: profile.boundVersionId || null }),
      })
      const json = await res.json()
      if (res.ok && json?.success && json.data) {
        setRecommendation(json.data)
        showMessage('已根据你的真实简历生成高精准搜索词与避坑屏蔽词（窄词高命中可显著降低无效详情点击）。')
      } else {
        showMessage(json?.message || 'AI 推荐生成失败，请先在「AI 与通知」配置模型。', true)
      }
    } catch {
      showMessage('AI 推荐请求异常，请稍后重试。', true)
    } finally {
      setRecommending(false)
    }
  }

  const handleApplyRecommendation = async (scope: 'all' | PlatformKey) => {
    if (!recommendation) return
    setApplyingRec(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/match/apply-recommendations`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          scope,
          keywords: recommendation.keywords,
          blackJobs: recommendation.blackJobs,
          suggestedSalaryMin: recommendation.suggestedSalaryMin,
          suggestedSalaryMax: recommendation.suggestedSalaryMax,
          sayHi: recommendation.sayHi,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        const d = json.data
        showMessage(
          `已回填至 ${(d.updatedPlatforms || []).join(' / ')}（${d.keywordCount} 个精准关键词，新增 ${d.addedBlackJobs} 个职位屏蔽词）。`
        )
      } else {
        showMessage(json?.message || '应用推荐配置失败', true)
      }
    } catch {
      showMessage('应用推荐配置失败，请检查服务状态。', true)
    } finally {
      setApplyingRec(false)
    }
  }

  const handleSaveSchedule = async () => {
    setSavingSchedule(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/match/schedule`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          enabled: schedule.enabled,
          timesText: schedule.timesText,
          weekdaysOnly: schedule.weekdaysOnly,
          platforms: schedule.platforms,
          dailyLimit: Number(schedule.dailyLimit) || 15,
          mode: schedule.mode,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        setSchedule(json.data)
        showMessage(
          json.data.enabled
            ? `每日定时定量已开启：每天 ${json.data.timesText}（叠加 0–12 分钟去规律随机偏移），全渠道每日上限 ${json.data.dailyLimit} 条。`
            : '每日定时定量配置已保存（当前为暂停状态）。'
        )
      } else {
        showMessage(json?.message || '保存定时任务失败', true)
      }
    } catch {
      showMessage('保存定时任务失败，请检查服务。', true)
    } finally {
      setSavingSchedule(false)
    }
  }

  const handleRunScheduleNow = async () => {
    setRunningScheduleNow(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/match/schedule/run-now`, { method: 'POST' })
      const json = await res.json()
      if (res.ok && json?.success) {
        showMessage(json.message || '已按定时定量规则立即执行一次。')
        void loadAll()
      } else {
        showMessage(json?.message || '立即执行失败', true)
      }
    } catch {
      showMessage('立即执行请求失败。', true)
    } finally {
      setRunningScheduleNow(false)
    }
  }

  const toggleSchedulePlatform = (key: PlatformKey) => {
    setSchedule((prev) => {
      const exists = prev.platforms.includes(key)
      const next = exists ? prev.platforms.filter((p) => p !== key) : [...prev.platforms, key]
      return { ...prev, platforms: next.length ? next : [key] }
    })
  }

  const scoreLevelLabel =
    profile.minScore >= 80 ? '严选高匹配（少而精）' : profile.minScore >= 65 ? '均衡精准（推荐）' : '宽松探索（扩大候选池）'

  return (
    <div className="ws-stack">
      <section className="ws-panel ws-stack">
        <div className="ws-heading">
          <div>
            <h2>
              <ShieldCheck size={19} aria-hidden="true" />
              账号防风控与养号护栏（四平台统一生效）
            </h2>
            <p>
              各招聘平台页的筛选条件在左侧导航对应平台独立设置；这里集中管理四平台共用的护号节奏、详情点击上限、绑定简历与定时定量，不再多处重复配置。
            </p>
          </div>
          <Button type="button" size="sm" variant="outline" onClick={() => void loadAll()} disabled={loading}>
            <RefreshCw size={14} className={loading ? 'animate-spin' : ''} aria-hidden="true" />
            刷新状态
          </Button>
        </div>

        {offline && (
          <div className="rounded-lg border border-amber-300 bg-amber-50 px-3.5 py-2.5 text-xs text-amber-900 dark:border-amber-900 dark:bg-amber-950/40 dark:text-amber-200">
            尚未连接到本机 Get Job 后端服务（{API_BASE}）。请先启动本地桌面端或后端服务后再调整全局策略。
          </div>
        )}

        {notice && (
          <div
            className={`rounded-lg border px-3.5 py-2.5 text-xs font-medium ${
              notice.error
                ? 'border-rose-300 bg-rose-50 text-rose-800 dark:border-rose-900 dark:bg-rose-950/40 dark:text-rose-200'
                : 'border-emerald-300 bg-emerald-50 text-emerald-900 dark:border-emerald-900 dark:bg-emerald-950/40 dark:text-emerald-200'
            }`}
          >
            {notice.text}
          </div>
        )}

        {risk && (
          <div
            className={`flex flex-wrap items-center justify-between gap-3 rounded-xl border px-4 py-3 text-xs ${
              risk.healthLevel === 'alert'
                ? 'border-rose-300 bg-rose-50 text-rose-900 dark:border-rose-900 dark:bg-rose-950/40 dark:text-rose-200'
                : risk.healthLevel === 'caution'
                  ? 'border-amber-300 bg-amber-50 text-amber-900 dark:border-amber-900 dark:bg-amber-950/40 dark:text-amber-200'
                  : 'border-emerald-300 bg-emerald-50/70 text-emerald-900 dark:border-emerald-900 dark:bg-emerald-950/30 dark:text-emerald-200'
            }`}
          >
            <div className="flex flex-wrap items-center gap-2">
              {risk.healthLevel === 'alert' ? (
                <ShieldAlert className="h-4 w-4 shrink-0 text-rose-600" />
              ) : risk.healthLevel === 'caution' ? (
                <AlertTriangle className="h-4 w-4 shrink-0 text-amber-600" />
              ) : (
                <CheckCircle2 className="h-4 w-4 shrink-0 text-emerald-600" />
              )}
              <strong className="font-semibold">{risk.healthLabel}</strong>
              <span>{risk.healthSummary}</span>
              <span className="rounded-full border bg-background/85 px-2 py-0.5 text-[11px] font-medium text-foreground">
                本小时投递 {risk.hourlyCount ?? '—'}/{risk.hourlyLimit ?? '—'}
              </span>
              <span className="rounded-full border bg-background/85 px-2 py-0.5 text-[11px] font-medium text-foreground">
                本小时详情点击 {risk.hourlyCardClicks ?? '—'}/{risk.hourlyCardClickLimit ?? '—'}
              </span>
              <span className="rounded-full border bg-background/85 px-2 py-0.5 text-[11px] font-medium text-foreground">
                单次上限 {risk.maxSessionMinutes ?? '—'} 分钟
              </span>
              <span className="rounded-full border bg-background/85 px-2 py-0.5 text-[11px] font-medium text-foreground">
                今日总投 {risk.todayDelivered ?? '—'}/{risk.dailyLimit ?? '—'}
              </span>
            </div>
            {risk.activeAlert && (
              <Button type="button" size="sm" variant="destructive" disabled={ackBusy} onClick={() => void handleAckAlert()}>
                {ackBusy ? '处理中…' : '我已手动完成验证，解除暂停'}
              </Button>
            )}
          </div>
        )}

        <div className="space-y-2">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <Label className="text-xs font-semibold">护号节奏预设（点击即生效，全平台共用）</Label>
            <button
              type="button"
              onClick={() => setShowWarmupGuide((prev) => !prev)}
              className="inline-flex items-center gap-1 text-xs font-medium text-primary hover:underline"
            >
              日常合规养号与验证恢复清单
              {showWarmupGuide ? <ChevronUp className="h-3.5 w-3.5" /> : <ChevronDown className="h-3.5 w-3.5" />}
            </button>
          </div>
          <div className="grid gap-2.5 md:grid-cols-2 lg:grid-cols-4">
            {PACE_OPTIONS.map((opt) => {
              const active = profile.pacePreset === opt.value
              return (
                <button
                  key={opt.value}
                  type="button"
                  disabled={savingProfile}
                  onClick={() =>
                    void updateProfileSettings(
                      { pacePreset: opt.value },
                      `护号节奏已切换为「${opt.label}」（${opt.summary}）。`
                    )
                  }
                  className={`rounded-xl border p-3 text-left transition ${
                    active
                      ? 'border-primary bg-primary/8 ring-1 ring-primary/40'
                      : 'border-border bg-background hover:border-primary/40'
                  }`}
                >
                  <div className="flex items-center justify-between gap-1.5">
                    <span className="text-sm font-semibold text-foreground">{opt.label}</span>
                    {opt.badge && (
                      <span
                        className={`rounded-full px-1.5 py-0.5 text-[10px] font-medium ${
                          opt.value === 'recovery'
                            ? 'bg-amber-100 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300'
                            : 'bg-emerald-100 text-emerald-800 dark:bg-emerald-950/60 dark:text-emerald-300'
                        }`}
                      >
                        {opt.badge}
                      </span>
                    )}
                  </div>
                  <div className="mt-1 text-xs font-medium text-primary">{opt.summary}</div>
                  <div className="mt-1 text-[11px] leading-relaxed text-muted-foreground">{opt.detail}</div>
                </button>
              )
            })}
          </div>
        </div>

        {showWarmupGuide && (
          <div className="rounded-xl border border-amber-200 bg-amber-50/70 p-3.5 text-xs leading-relaxed text-amber-950 dark:border-amber-900/60 dark:bg-amber-950/30 dark:text-amber-100 space-y-2">
            <div className="font-semibold">触发人机验证后的合规冷却与 7 天养号建议（绝不绕过验证码）</div>
            <ul className="list-disc space-y-1 pl-4">
              <li><strong>第 1–2 天（冷却期）</strong>：先手动完成验证，48 小时内暂停该平台自动抓岗/投递；每天用手机 App 真人浏览 5–10 分钟、收藏 2–3 个岗位，并<strong>及时回复已有 HR 消息</strong>提升真实权重。</li>
              <li><strong>第 3–4 天（恢复期）</strong>：切到上方<strong>「养号恢复期」</strong>档位，每天只跑 1 轮（单轮 ≤ 12 分钟、详情点击 ≤ 25 次、每日 ≤ 6 投，系统自动暂停首句发图）。</li>
              <li><strong>第 5–7 天及日常</strong>：改用<strong>「保守护号」</strong>，关键词宁窄勿宽（如用 <code>Python FastAPI</code> / <code>医疗信息化</code> 替代超泛词），并拆分为上午/下午两小轮，单次不超过 20 分钟。</li>
            </ul>
          </div>
        )}

        <div className="grid gap-3 rounded-xl border bg-muted/25 p-3.5 text-xs md:grid-cols-3 md:items-end">
          <div className="space-y-1.5">
            <label className="flex cursor-pointer items-center gap-2 font-medium text-foreground">
              <input
                type="checkbox"
                checked={activeHoursEnabled}
                onChange={(e) => setActiveHoursEnabled(e.target.checked)}
                className="h-4 w-4 accent-primary"
              />
              启用安全工作时段（非活跃时段定时自动避让）
            </label>
            <div className="flex items-center gap-2">
              <Input
                value={activeStart}
                onChange={(e) => setActiveStart(e.target.value)}
                placeholder="08:30"
                className="h-8 w-24 text-xs"
              />
              <span className="text-muted-foreground">至</span>
              <Input
                value={activeEnd}
                onChange={(e) => setActiveEnd(e.target.value)}
                placeholder="22:30"
                className="h-8 w-24 text-xs"
              />
            </div>
          </div>

          <label className="flex cursor-pointer items-start gap-2 rounded-lg border bg-background/80 p-2.5">
            <input
              type="checkbox"
              checked={aiFailClosed}
              onChange={(e) => setAiFailClosed(e.target.checked)}
              className="mt-0.5 h-4 w-4 accent-primary"
            />
            <span>
              <strong className="block text-foreground">AI 异常保守跳过（推荐开启）</strong>
              <span className="text-muted-foreground">模型超时或欠费时宁可跳过，绝不盲投无关岗位。</span>
            </span>
          </label>

          <div className="flex justify-start md:justify-end">
            <Button type="button" size="sm" disabled={savingRisk} onClick={() => void saveRiskConfig()}>
              {savingRisk ? '保存中…' : '保存护号时段与异常护栏'}
            </Button>
          </div>
        </div>
      </section>

      <section className="ws-panel ws-stack">
        <div className="ws-heading">
          <div>
            <h2>
              <Sparkles size={19} aria-hidden="true" />
              全局简历联动与 AI 评分基准（四平台共享）
            </h2>
            <p>所有招聘平台自动共用此处绑定的简历版本与 0–100 匹配门槛；修改一次，四平台同步生效。</p>
          </div>
          <Link
            href="/candidates"
            prefetch={false}
            className="inline-flex h-8 items-center gap-1.5 rounded-md border px-2.5 text-xs font-medium text-primary hover:bg-primary/5"
          >
            <Layers className="h-3.5 w-3.5" />
            打开跨平台候选总池 ↗
          </Link>
        </div>

        <div className="grid gap-4 md:grid-cols-2">
          <div className="space-y-1.5">
            <div className="flex items-center justify-between">
              <Label htmlFor="global-resume-bind" className="flex items-center gap-1.5 text-xs font-medium">
                <FileText className="h-3.5 w-3.5 text-primary" />
                当前关联已核对简历版本
              </Label>
              <Link href="/resume-import" prefetch={false} className="text-xs text-primary hover:underline">
                管理简历原件 →
              </Link>
            </div>
            <select
              id="global-resume-bind"
              className="w-full rounded-md border border-input bg-background px-3 py-2 text-sm"
              value={profile.boundVersionId}
              disabled={savingProfile}
              onChange={(e) => {
                const val = e.target.value
                setProfile((prev) => ({ ...prev, boundVersionId: val }))
                void updateProfileSettings(
                  { boundVersionId: val, minScore: profile.minScore },
                  '已切换全局默认简历版本并同步为 AI 匹配基准。'
                )
              }}
            >
              {profile.versions.length === 0 ? (
                <option value="">暂未核对简历版本（使用 AI 配置中的个人简介）</option>
              ) : (
                profile.versions.map((v) => (
                  <option key={v.id} value={v.id}>
                    {v.label}
                  </option>
                ))
              )}
            </select>
            {profile.resumePreview && (
              <p className="line-clamp-2 text-xs text-muted-foreground">{profile.resumePreview}</p>
            )}
          </div>

          <div className="space-y-2">
            <div className="flex items-center justify-between text-xs">
              <Label htmlFor="global-min-score" className="font-medium">
                AI 最低匹配分门槛：<span className="text-sm font-bold text-primary">{profile.minScore} 分</span>
              </Label>
              <span className="text-muted-foreground">{scoreLevelLabel}</span>
            </div>
            <input
              id="global-min-score"
              type="range"
              min={40}
              max={95}
              step={5}
              value={profile.minScore}
              onChange={(e) => setProfile((prev) => ({ ...prev, minScore: Number(e.target.value) }))}
              onMouseUp={() => void updateProfileSettings({ minScore: profile.minScore }, `全局 AI 最低匹配门槛已设为 ${profile.minScore} 分。`)}
              onTouchEnd={() => void updateProfileSettings({ minScore: profile.minScore }, `全局 AI 最低匹配门槛已设为 ${profile.minScore} 分。`)}
              className="w-full cursor-pointer accent-primary"
            />
            <div className="flex justify-between text-[11px] text-muted-foreground">
              <span>40（宽松）</span>
              <span>70（均衡默认）</span>
              <span>85+（精品严选）</span>
            </div>
          </div>
        </div>

        <div className="flex flex-wrap items-center gap-4 text-xs">
          <label className="flex cursor-pointer items-center gap-2">
            <input
              type="checkbox"
              className="h-4 w-4 accent-primary"
              checked={profile.autoRouteResume}
              onChange={(e) =>
                void updateProfileSettings(
                  { autoRouteResume: e.target.checked },
                  e.target.checked ? '已开启多简历自动匹配路由。' : '已关闭多简历自动路由，统一使用默认绑定版本。'
                )
              }
            />
            <span>
              多简历智能自动路由（当前已核对 <strong>{profile.versions.length}</strong> 份）
            </span>
          </label>
          <label className="flex cursor-pointer items-center gap-2">
            <input
              type="checkbox"
              className="h-4 w-4 accent-primary"
              checked={profile.crossPlatformDedup}
              onChange={(e) =>
                void updateProfileSettings(
                  { crossPlatformDedup: e.target.checked },
                  e.target.checked ? '已开启跨平台同公司同类岗位去重。' : '已关闭跨平台去重。'
                )
              }
            />
            <span>跨平台同公司同类岗自动去重</span>
          </label>
          <Button type="button" size="sm" variant="outline" disabled={recommending} onClick={() => void handleRecommend()}>
            <Sparkles className="mr-1.5 h-3.5 w-3.5" />
            {recommending ? 'AI 正在分析简历…' : 'AI 生成高精准推荐关键词与避坑词'}
          </Button>
        </div>

        {recommendation && (
          <div className="space-y-3 rounded-xl border bg-muted/35 p-3.5 text-xs">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <span className="font-semibold text-foreground">AI 基于你真实简历生成的高命中筛选建议</span>
              <Button
                type="button"
                size="sm"
                disabled={applyingRec}
                onClick={() => void handleApplyRecommendation('all')}
              >
                {applyingRec ? '正在同步…' : '一键同步关键词与屏蔽词到全部 4 平台'}
              </Button>
            </div>
            {recommendation.tracks?.length > 0 && (
              <div className="grid gap-2 md:grid-cols-3">
                {recommendation.tracks.map(t => (
                  <div key={JSON.stringify(t)} className="rounded-lg border bg-background p-2.5">
                    <div className="font-medium text-foreground">{t.name}</div>
                    <p className="mt-1 text-muted-foreground">{t.reason}</p>
                    <div className="mt-1.5 flex flex-wrap gap-1">
                      {t.keywords.map((kw) => (
                        <span key={kw} className="rounded bg-primary/10 px-1.5 py-0.5 text-[11px] text-primary">
                          {kw}
                        </span>
                      ))}
                    </div>
                  </div>
                ))}
              </div>
            )}
            <div className="grid gap-2 md:grid-cols-2">
              <div>
                <span className="font-medium">推荐搜索关键词：</span>
                <span className="text-muted-foreground">{recommendation.keywords.join(' / ')}</span>
              </div>
              <div>
                <span className="font-medium">建议屏蔽职位词：</span>
                <span className="text-muted-foreground">{recommendation.blackJobs.join('、')}</span>
              </div>
            </div>
          </div>
        )}
      </section>

      <section className="ws-panel ws-stack">
        <div className="ws-heading">
          <div>
            <h2>
              <Clock size={19} aria-hidden="true" />
              每日定时定量调度（全渠道统一配额）
            </h2>
            <p>定时点自动叠加 0–12 分钟随机起跑偏移，并在触发人工验证告警或非安全时段时自动避让。</p>
          </div>
          <span className="text-xs text-muted-foreground">
            今日已投 <strong className="text-foreground">{schedule.todayDeliveredCount}</strong> / {schedule.dailyLimit} 条（剩余{' '}
            <strong className="text-primary">{schedule.remainingToday}</strong> 条）
          </span>
        </div>

        <div className="space-y-4 text-xs">
          <label className="flex cursor-pointer items-center gap-2 text-sm font-medium">
            <input
              type="checkbox"
              checked={schedule.enabled}
              onChange={(e) => setSchedule((prev) => ({ ...prev, enabled: e.target.checked }))}
              className="h-4 w-4 accent-primary"
            />
            启用每日定时定量自动任务
          </label>

          <div className="grid gap-4 md:grid-cols-3">
            <div className="space-y-1.5">
              <Label className="text-xs">每天执行时间点（逗号分隔，建议分时段）</Label>
              <Input
                value={schedule.timesText}
                onChange={(e) => setSchedule((prev) => ({ ...prev, timesText: e.target.value }))}
                placeholder="例如：10:00, 15:30"
              />
            </div>
            <div className="space-y-1.5">
              <Label className="text-xs">全渠道每日投递上限（恢复期建议 6–10）</Label>
              <Input
                type="number"
                min={1}
                max={80}
                value={schedule.dailyLimit}
                onChange={(e) => setSchedule((prev) => ({ ...prev, dailyLimit: Number(e.target.value) || 15 }))}
              />
            </div>
            <div className="space-y-1.5">
              <Label className="text-xs">执行模式</Label>
              <select
                className="w-full rounded-md border border-input bg-background px-3 py-2 text-sm"
                value={schedule.mode}
                onChange={(e) =>
                  setSchedule((prev) => ({ ...prev, mode: e.target.value === 'deliver' ? 'deliver' : 'scan' }))
                }
              >
                <option value="scan">定时先抓岗并 AI 打分预览（发通知等你勾选，最护号）</option>
                <option value="deliver">定时定量自动投递（达标高分才投，满额即停）</option>
              </select>
            </div>
          </div>

          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex flex-wrap items-center gap-3">
              <span className="font-medium">参与平台：</span>
              {(['boss', 'liepin', '51job', 'zhilian'] as PlatformKey[]).map((key) => (
                <label key={key} className="flex cursor-pointer items-center gap-1.5">
                  <input
                    type="checkbox"
                    checked={schedule.platforms.includes(key)}
                    onChange={() => toggleSchedulePlatform(key)}
                    className="h-3.5 w-3.5 accent-primary"
                  />
                  {PLATFORM_LABELS[key]}
                </label>
              ))}
            </div>
            <label className="flex cursor-pointer items-center gap-1.5">
              <input
                type="checkbox"
                checked={schedule.weekdaysOnly}
                onChange={(e) => setSchedule((prev) => ({ ...prev, weekdaysOnly: e.target.checked }))}
                className="h-3.5 w-3.5 accent-primary"
              />
              仅工作日执行（周一至周五）
            </label>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <Button type="button" size="sm" disabled={savingSchedule} onClick={() => void handleSaveSchedule()}>
              {savingSchedule ? '保存中…' : '保存定时定量配置'}
            </Button>
            <Button
              type="button"
              size="sm"
              variant="outline"
              disabled={runningScheduleNow || schedule.running}
              onClick={() => void handleRunScheduleNow()}
            >
              <Play className="mr-1 h-3.5 w-3.5" />
              {schedule.running ? '定时任务运行中…' : '立即按此规则试跑一次'}
            </Button>
          </div>

          {schedule.lastRunAt && (
            <p className="rounded-md bg-muted/40 px-3 py-2 text-muted-foreground">
              最近一次执行（{schedule.lastRunAt}）：<span className="text-foreground">{schedule.lastSummary}</span>
            </p>
          )}
        </div>
      </section>

      <section className="ws-panel ws-heading">
        <div>
          <h2>
            <Bot size={18} aria-hidden="true" />
            AI 模型与消息通知
          </h2>
          <p>配置 DeepSeek / 兼容大模型、微信 ClawBot 扫码远程控制、飞书应用机器人与企业微信通知；四个招聘平台请直接从左侧导航进入。</p>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          <Button asChild variant="outline" size="sm">
            <Link href={toolHref('/ai-config', 'channels')} prefetch={false}>
              <Bot size={15} aria-hidden="true" />
              打开 AI 与通知设置
              <ArrowRight size={14} aria-hidden="true" />
            </Link>
          </Button>
          <Button asChild variant="ghost" size="sm">
            <Link href={toolHref('/env-config', 'channels')} prefetch={false}>
              <Radio size={14} aria-hidden="true" />
              旧版环境配置
            </Link>
          </Button>
        </div>
      </section>
    </div>
  )
}
