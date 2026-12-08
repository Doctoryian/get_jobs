'use client'

import { useCallback, useEffect, useState } from 'react'
import Link from 'next/link'
import {
  Ban,
  CheckCircle2,
  Clock,
  ExternalLink,
  FileText,
  Filter,
  Layers,
  Play,
  RefreshCw,
  Send,
  Sparkles,
  Trash2,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { API_BASE } from '@/lib/api'

type PlatformKey = 'boss' | 'liepin' | '51job' | 'zhilian'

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
  versions: ResumeVersionItem[]
  resumePreview: string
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

interface CandidateItem {
  id: number
  platform: string
  keyword?: string
  companyName: string
  jobName: string
  salary?: string
  location?: string
  jobUrl?: string
  score: number
  decision: string
  matchedEvidence?: string
  riskReason?: string
  greetingDraft?: string
  resumeLabel?: string
  delivered: number
  updatedAt?: string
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

interface ResumeMatchPanelProps {
  platform: PlatformKey
  isLoggedIn?: boolean
  isDelivering?: boolean
  onConfigUpdated?: () => void
  onDeliveryStateChange?: () => void
}

const PLATFORM_LABELS: Record<PlatformKey, string> = {
  boss: 'BOSS直聘',
  liepin: '猎聘',
  '51job': '51job',
  zhilian: '智联招聘',
}

const DECISION_LABELS: Record<string, { text: string; cls: string }> = {
  MATCH: { text: 'AI达标', cls: 'bg-emerald-100 text-emerald-800 dark:bg-emerald-950/60 dark:text-emerald-300' },
  SKIP_AI: { text: 'AI不符', cls: 'bg-amber-100 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300' },
  SKIP_OUTSOURCING: { text: '外包/派遣拦截', cls: 'bg-rose-100 text-rose-800 dark:bg-rose-950/60 dark:text-rose-300' },
  SKIP_BLACKLIST: { text: '黑名单拦截', cls: 'bg-slate-200 text-slate-700 dark:bg-slate-800 dark:text-slate-300' },
  SKIP_DUPLICATE: { text: '跨平台已投去重', cls: 'bg-sky-100 text-sky-800 dark:bg-sky-950/60 dark:text-sky-300' },
  SKIP_SALARY: { text: '薪资不符', cls: 'bg-slate-200 text-slate-700 dark:bg-slate-800 dark:text-slate-300' },
  SKIP_DEAD_HR: { text: 'HR不活跃', cls: 'bg-slate-200 text-slate-700 dark:bg-slate-800 dark:text-slate-300' },
}

function scoreBadgeClass(score: number): string {
  if (score >= 80) return 'bg-emerald-600 text-white'
  if (score >= 65) return 'bg-amber-500 text-white'
  return 'bg-slate-400 text-white dark:bg-slate-700'
}

export default function ResumeMatchPanel({
  platform,
  isLoggedIn = false,
  isDelivering = false,
  onConfigUpdated,
  onDeliveryStateChange,
}: ResumeMatchPanelProps) {
  const [activeTab, setActiveTab] = useState<'match' | 'candidates' | 'schedule'>('match')
  const [profile, setProfile] = useState<MatchProfile>({
    boundVersionId: '',
    minScore: 70,
    versions: [],
    resumePreview: '',
  })
  const [savingProfile, setSavingProfile] = useState(false)
  const [recommending, setRecommending] = useState(false)
  const [applyingRec, setApplyingRec] = useState(false)
  const [recommendation, setRecommendation] = useState<RecommendationResult | null>(null)

  const [candidates, setCandidates] = useState<CandidateItem[]>([])
  const [loadingCandidates, setLoadingCandidates] = useState(false)
  const [candidateFilter, setCandidateFilter] = useState<'all' | 'matched' | 'undelivered'>('matched')
  const [selectedIds, setSelectedIds] = useState<number[]>([])
  const [scanning, setScanning] = useState(false)
  const [deliveringSelected, setDeliveringSelected] = useState(false)

  const [schedule, setSchedule] = useState<ScheduleState>({
    enabled: false,
    times: ['09:30'],
    timesText: '09:30',
    weekdaysOnly: true,
    platforms: ['boss'],
    dailyLimit: 15,
    mode: 'scan',
    todayDate: '',
    todayDeliveredCount: 0,
    remainingToday: 15,
    running: false,
    lastRunAt: '',
    lastSummary: '',
  })
  const [savingSchedule, setSavingSchedule] = useState(false)
  const [runningScheduleNow, setRunningScheduleNow] = useState(false)
  const [notice, setNotice] = useState<{ text: string; error?: boolean } | null>(null)

  const showNotice = (text: string, error = false) => {
    setNotice({ text, error })
  }

  const loadProfile = useCallback(async () => {
    try {
      const res = await fetch(`${API_BASE}/api/match/profile`, { cache: 'no-store' })
      if (!res.ok) return
      const json = await res.json()
      if (json?.success && json.data) {
        setProfile(json.data)
      }
    } catch {
      // ignore initial load error
    }
  }, [])

  const loadCandidates = useCallback(async () => {
    setLoadingCandidates(true)
    try {
      const params = new URLSearchParams({ platform })
      if (candidateFilter === 'matched') {
        params.set('minScore', String(profile.minScore || 70))
      } else if (candidateFilter === 'undelivered') {
        params.set('onlyUndelivered', 'true')
      }
      const res = await fetch(`${API_BASE}/api/match/candidates?${params.toString()}`, { cache: 'no-store' })
      if (!res.ok) return
      const json = await res.json()
      if (json?.success && Array.isArray(json.items)) {
        setCandidates(json.items)
      }
    } catch {
      // ignore
    } finally {
      setLoadingCandidates(false)
    }
  }, [platform, candidateFilter, profile.minScore])

  const loadSchedule = useCallback(async () => {
    try {
      const res = await fetch(`${API_BASE}/api/match/schedule`, { cache: 'no-store' })
      if (!res.ok) return
      const json = await res.json()
      if (json?.success && json.data) {
        setSchedule(json.data)
      }
    } catch {
      // ignore
    }
  }, [])

  useEffect(() => {
    void loadProfile()
    void loadSchedule()
  }, [loadProfile, loadSchedule])

  useEffect(() => {
    void loadCandidates()
  }, [loadCandidates])

  useEffect(() => {
    if (!isDelivering && !scanning) return
    const timer = window.setInterval(() => {
      void loadCandidates()
      void loadSchedule()
    }, 5000)
    return () => window.clearInterval(timer)
  }, [isDelivering, scanning, loadCandidates, loadSchedule])

  const handleSaveProfile = async (nextVersionId?: string, nextMinScore?: number) => {
    setSavingProfile(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/match/profile`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          boundVersionId: nextVersionId !== undefined ? nextVersionId : profile.boundVersionId,
          minScore: nextMinScore !== undefined ? nextMinScore : profile.minScore,
        }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        setProfile(json.data)
        showNotice(
          json.data?.syncedIntroduce
            ? `已绑定简历版本并同步为 AI 匹配基准（最低门槛 ${json.data.minScore} 分）。`
            : `已保存 AI 匹配门槛：${json.data.minScore} 分。`
        )
      } else {
        showNotice(json?.message || '保存匹配配置失败', true)
      }
    } catch {
      showNotice('保存匹配配置失败，请检查本机服务。', true)
    } finally {
      setSavingProfile(false)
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
        showNotice('已根据你的真实简历生成推荐赛道、搜索关键词与避坑屏蔽词，确认后可一键应用。')
      } else {
        showNotice(json?.message || 'AI 推荐生成失败，请检查 DeepSeek 配置。', true)
      }
    } catch {
      showNotice('AI 推荐请求异常，请稍后重试。', true)
    } finally {
      setRecommending(false)
    }
  }

  const handleApplyRecommendation = async (scope: 'current' | 'all') => {
    if (!recommendation) return
    setApplyingRec(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/match/apply-recommendations`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          scope: scope === 'all' ? 'all' : platform,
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
        showNotice(
          `已回填至 ${(d.updatedPlatforms || []).join(' / ')}（${d.keywordCount} 个精准关键词，新增 ${d.addedBlackJobs} 个职位屏蔽词）。`
        )
        onConfigUpdated?.()
      } else {
        showNotice(json?.message || '应用推荐配置失败', true)
      }
    } catch {
      showNotice('应用推荐配置失败，请检查服务状态。', true)
    } finally {
      setApplyingRec(false)
    }
  }

  const handleStartPlatformScan = async () => {
    setScanning(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/${platform}/scan`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ maxPerKeyword: 20 }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        setActiveTab('candidates')
        showNotice(json.message || `已开始 ${PLATFORM_LABELS[platform]} 抓岗与 AI 打分（仅预览不投递），列表每 5 秒自动刷新。`)
        onDeliveryStateChange?.()
      } else {
        showNotice(json?.message || '无法启动抓岗打分', true)
      }
    } catch {
      showNotice('启动抓岗打分失败，请检查服务。', true)
    } finally {
      setScanning(false)
    }
  }

  const handleDeliverSelected = async () => {
    if (selectedIds.length === 0) return
    setDeliveringSelected(true)
    setNotice(null)
    try {
      const res = await fetch(`${API_BASE}/api/${platform}/deliver-selected`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ candidateIds: selectedIds }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        showNotice(json.message || `已启动精准投递选中的 ${selectedIds.length} 个岗位。`)
        setSelectedIds([])
        onDeliveryStateChange?.()
      } else {
        showNotice(json?.message || '精准投递启动失败', true)
      }
    } catch {
      showNotice('精准投递启动失败，请检查服务。', true)
    } finally {
      setDeliveringSelected(false)
    }
  }

  const handleBlacklistCompany = async (companyName: string) => {
    if (!companyName.trim()) return
    try {
      const res = await fetch(`${API_BASE}/api/match/blacklist-company`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ companyName }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        showNotice(`已将「${companyName}」加入四平台共享黑名单（同步拦截 ${json.data?.updatedCandidates ?? 0} 条待投记录）。`)
        void loadCandidates()
      } else {
        showNotice(json?.message || '拉黑失败', true)
      }
    } catch {
      showNotice('拉黑请求失败，请检查服务。', true)
    }
  }

  const handleClearCandidates = async () => {
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates?platform=${platform}`, { method: 'DELETE' })
      if (res.ok) {
        setCandidates([])
        setSelectedIds([])
        showNotice('已清空本平台候选预览记录。')
      }
    } catch {
      showNotice('清空候选记录失败', true)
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
        showNotice(
          json.data.enabled
            ? `定时定量任务已开启：每天 ${json.data.timesText} 执行，每日上限 ${json.data.dailyLimit} 条（保持 GetJob 在托盘运行即可自动触发）。`
            : '定时定量任务已保存（当前为暂停状态）。'
        )
      } else {
        showNotice(json?.message || '保存定时任务失败', true)
      }
    } catch {
      showNotice('保存定时任务失败，请检查服务。', true)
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
        showNotice(json.message || '已按定时定量规则立即执行，进度与结果将推送至微信通知。')
        onDeliveryStateChange?.()
        void loadSchedule()
      } else {
        showNotice(json?.message || '立即执行失败', true)
      }
    } catch {
      showNotice('立即执行请求失败', true)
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

  const isValidJobUrl = (url?: string) => {
    if (!url || !url.startsWith('https://')) return false
    if (platform === 'boss') return url.includes('zhipin.com')
    if (platform === 'liepin') return url.includes('liepin.com')
    if (platform === '51job') return url.includes('51job.com')
    if (platform === 'zhilian') return url.includes('zhaopin.com')
    return false
  }

  const selectableCandidates = candidates.filter(
    (c) => c.delivered === 0 && isValidJobUrl(c.jobUrl)
  )

  const toggleSelect = (id: number) => {
    setSelectedIds((prev) => (prev.includes(id) ? prev.filter((x) => x !== id) : [...prev, id]))
  }

  const selectAllMatched = () => {
    const ids = selectableCandidates.filter((c) => c.score >= profile.minScore).map((c) => c.id)
    setSelectedIds(ids)
  }

  const scoreLevelLabel =
    profile.minScore >= 80 ? '严选高匹配（少而精）' : profile.minScore >= 65 ? '均衡精准（推荐）' : '宽松探索（扩大候选池）'

  return (
    <Card className="border-primary/25 bg-card/95 shadow-sm">
      <CardHeader className="pb-3">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div>
            <CardTitle className="flex items-center gap-2 text-base">
              <Sparkles className="h-4 w-4 text-primary" />
              简历驱动匹配 · 先筛后投 · 每日定时定量
            </CardTitle>
            <CardDescription className="mt-1">
              直接绑定已核对简历，由 AI 按 0–100 证据分筛掉外包/不符 JD，并支持每日定时定量自动运行。
            </CardDescription>
          </div>
          <div className="flex flex-wrap items-center gap-1.5 rounded-lg bg-muted p-1 text-xs">
            <button
              type="button"
              onClick={() => setActiveTab('match')}
              className={`rounded-md px-3 py-1.5 font-medium transition ${
                activeTab === 'match' ? 'bg-background text-foreground shadow-sm' : 'text-muted-foreground hover:text-foreground'
              }`}
            >
              1. 简历联动与AI推荐
            </button>
            <button
              type="button"
              onClick={() => {
                setActiveTab('candidates')
                void loadCandidates()
              }}
              className={`rounded-md px-3 py-1.5 font-medium transition ${
                activeTab === 'candidates' ? 'bg-background text-foreground shadow-sm' : 'text-muted-foreground hover:text-foreground'
              }`}
            >
              2. 候选JD评分预览 ({candidates.length})
            </button>
            <button
              type="button"
              onClick={() => {
                setActiveTab('schedule')
                void loadSchedule()
              }}
              className={`rounded-md px-3 py-1.5 font-medium transition ${
                activeTab === 'schedule' ? 'bg-background text-foreground shadow-sm' : 'text-muted-foreground hover:text-foreground'
              }`}
            >
              3. 每日定时定量 {schedule.enabled ? '· 已开启' : ''}
            </button>
          </div>
        </div>
        {notice && (
          <div
            className={`mt-2 rounded-md px-3 py-2 text-xs ${
              notice.error
                ? 'bg-destructive/10 text-destructive border border-destructive/20'
                : 'bg-emerald-500/10 text-emerald-700 dark:text-emerald-300 border border-emerald-500/20'
            }`}
          >
            {notice.text}
          </div>
        )}
      </CardHeader>

      <CardContent className="space-y-4">
        {activeTab === 'match' && (
          <div className="space-y-4">
            <div className="grid gap-4 md:grid-cols-2">
              <div className="space-y-1.5">
                <div className="flex items-center justify-between">
                  <Label htmlFor={`resume-bind-${platform}`} className="flex items-center gap-1.5 text-xs font-medium">
                    <FileText className="h-3.5 w-3.5 text-primary" />
                    当前关联已核对简历版本
                  </Label>
                  <Link href="/resume-import" prefetch={false} className="text-xs text-primary hover:underline">
                    管理简历原件 →
                  </Link>
                </div>
                <select
                  id={`resume-bind-${platform}`}
                  className="w-full rounded-md border border-input bg-background px-3 py-2 text-sm"
                  value={profile.boundVersionId}
                  disabled={savingProfile}
                  onChange={(e) => {
                    const val = e.target.value
                    setProfile((prev) => ({ ...prev, boundVersionId: val }))
                    void handleSaveProfile(val, profile.minScore)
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
                  <Label htmlFor={`min-score-${platform}`} className="font-medium">
                    AI 最低匹配分门槛：<span className="text-sm font-bold text-primary">{profile.minScore} 分</span>
                  </Label>
                  <span className="text-muted-foreground">{scoreLevelLabel}</span>
                </div>
                <input
                  id={`min-score-${platform}`}
                  type="range"
                  min={40}
                  max={95}
                  step={5}
                  value={profile.minScore}
                  onChange={(e) => setProfile((prev) => ({ ...prev, minScore: Number(e.target.value) }))}
                  onMouseUp={() => void handleSaveProfile(profile.boundVersionId, profile.minScore)}
                  onTouchEnd={() => void handleSaveProfile(profile.boundVersionId, profile.minScore)}
                  className="w-full accent-primary cursor-pointer"
                />
                <div className="flex justify-between text-[11px] text-muted-foreground">
                  <span>40（宽松）</span>
                  <span>70（均衡默认）</span>
                  <span>85+（精品严选）</span>
                </div>
              </div>
            </div>

            <div className="flex flex-wrap items-center gap-2">
              <Button type="button" size="sm" variant="outline" disabled={recommending} onClick={handleRecommend}>
                <Sparkles className="mr-1.5 h-3.5 w-3.5" />
                {recommending ? 'DeepSeek 正在分析简历…' : 'AI 根据简历生成推荐赛道与筛选词'}
              </Button>
              <Button
                type="button"
                size="sm"
                disabled={!isLoggedIn || isDelivering || scanning}
                onClick={handleStartPlatformScan}
              >
                <Filter className="mr-1.5 h-3.5 w-3.5" />
                {scanning ? '正在启动抓岗打分…' : '先抓 JD 并 AI 打分（不投递）'}
              </Button>
              <Link
                href="/candidates"
                className="inline-flex h-8 items-center gap-1.5 rounded-md border px-2.5 text-xs font-medium text-primary hover:bg-primary/5"
              >
                <Layers className="h-3.5 w-3.5" />
                跨平台总池与漏斗 ↗
              </Link>
              <Button
                type="button"
                size="sm"
                variant="ghost"
                disabled={savingProfile}
                onClick={() => void handleSaveProfile()}
              >
                同步简历至 AI 基准
              </Button>
            </div>

            {recommendation && (
              <div className="space-y-3 rounded-lg border bg-muted/40 p-3 text-xs">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <span className="font-semibold text-foreground">AI 基于你的真实简历反推结果</span>
                  <div className="flex flex-wrap gap-2">
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      disabled={applyingRec}
                      onClick={() => void handleApplyRecommendation('current')}
                    >
                      应用到 {PLATFORM_LABELS[platform]}
                    </Button>
                    <Button
                      type="button"
                      size="sm"
                      disabled={applyingRec}
                      onClick={() => void handleApplyRecommendation('all')}
                    >
                      一键同步到全部 4 个平台
                    </Button>
                  </div>
                </div>
                {recommendation.tracks?.length > 0 && (
                  <div className="grid gap-2 md:grid-cols-3">
                    {recommendation.tracks.map((t, idx) => (
                      <div key={idx} className="rounded-md border bg-background p-2.5">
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
                    <span className="font-medium">建议新增职位屏蔽词：</span>
                    <span className="text-muted-foreground">{recommendation.blackJobs.join('、')}</span>
                  </div>
                </div>
                {recommendation.sayHi && (
                  <div>
                    <span className="font-medium">推荐招呼语：</span>
                    <span className="text-muted-foreground">{recommendation.sayHi}</span>
                  </div>
                )}
              </div>
            )}
          </div>
        )}

        {activeTab === 'candidates' && (
          <div className="space-y-3">
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-1.5 text-xs">
                {(['matched', 'undelivered', 'all'] as const).map((f) => (
                  <button
                    key={f}
                    type="button"
                    onClick={() => setCandidateFilter(f)}
                    className={`rounded-md border px-2.5 py-1 transition ${
                      candidateFilter === f
                        ? 'border-primary bg-primary/10 text-primary font-medium'
                        : 'border-border text-muted-foreground hover:text-foreground'
                    }`}
                  >
                    {f === 'matched' ? `仅达标 (≥${profile.minScore}分)` : f === 'undelivered' ? '仅未投递' : '全部记录'}
                  </button>
                ))}
                <Button type="button" size="sm" variant="ghost" onClick={() => void loadCandidates()}>
                  <RefreshCw className={`mr-1 h-3.5 w-3.5 ${loadingCandidates ? 'animate-spin' : ''}`} />
                  刷新
                </Button>
                <Button type="button" size="sm" variant="ghost" onClick={() => void handleClearCandidates()}>
                  <Trash2 className="mr-1 h-3.5 w-3.5" />
                  清空
                </Button>
              </div>

              <div className="flex flex-wrap items-center gap-2">
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  disabled={!isLoggedIn || isDelivering || scanning}
                  onClick={handleStartPlatformScan}
                >
                  <Filter className="mr-1 h-3.5 w-3.5" />
                  先抓 JD 打分（不投递）
                </Button>
                <Button type="button" size="sm" variant="outline" onClick={selectAllMatched}>
                  全选达标未投
                </Button>
                <Button
                  type="button"
                  size="sm"
                  disabled={!isLoggedIn || isDelivering || deliveringSelected || selectedIds.length === 0}
                  onClick={handleDeliverSelected}
                >
                  <Send className="mr-1 h-3.5 w-3.5" />
                  精准投递已选 ({selectedIds.length})
                </Button>
                <Link
                  href="/candidates"
                  className="inline-flex h-8 items-center gap-1 rounded-md border px-2.5 text-xs text-primary hover:bg-primary/5"
                >
                  总池与AI诊断 ↗
                </Link>
              </div>
            </div>

            {candidates.length === 0 ? (
              <div className="rounded-lg border border-dashed p-6 text-center text-xs text-muted-foreground">
                暂无候选打分记录。点击上方「先抓 JD 打分（不投递）」，即可先抓回 {PLATFORM_LABELS[platform]} 实时岗位并生成 AI 匹配分与理由，再自由勾选投递。
              </div>
            ) : (
              <div className="max-h-96 space-y-2 overflow-y-auto pr-1">
                {candidates.map((item) => {
                  const badge = DECISION_LABELS[item.decision] || { text: item.decision, cls: 'bg-muted text-muted-foreground' }
                  const canSelect = item.delivered === 0 && isValidJobUrl(item.jobUrl)
                  const checked = selectedIds.includes(item.id)
                  return (
                    <div
                      key={item.id}
                      className={`rounded-lg border p-3 text-xs transition ${
                        checked ? 'border-primary bg-primary/5' : 'bg-background'
                      }`}
                    >
                      <div className="flex flex-wrap items-start justify-between gap-2">
                        <div className="flex items-start gap-2.5">
                          {canSelect && (
                            <input
                              type="checkbox"
                              checked={checked}
                              onChange={() => toggleSelect(item.id)}
                              className="mt-1 h-4 w-4 accent-primary cursor-pointer"
                            />
                          )}
                          <div>
                            <div className="flex flex-wrap items-center gap-2">
                              <span className={`rounded px-1.5 py-0.5 text-[11px] font-semibold ${scoreBadgeClass(item.score)}`}>
                                {item.score} 分
                              </span>
                              <span className={`rounded px-1.5 py-0.5 text-[11px] ${badge.cls}`}>{badge.text}</span>
                              {item.resumeLabel && (
                                <span className="rounded bg-primary/10 px-1.5 py-0.5 text-[11px] text-primary">
                                  简历：{item.resumeLabel}
                                </span>
                              )}
                              {item.delivered === 1 && (
                                <span className="inline-flex items-center gap-1 rounded bg-emerald-600/15 px-1.5 py-0.5 text-[11px] text-emerald-700 dark:text-emerald-300">
                                  <CheckCircle2 className="h-3 w-3" /> 已投递
                                </span>
                              )}
                              <span className="font-semibold text-sm text-foreground">{item.jobName}</span>
                              {item.salary && <span className="font-medium text-primary">{item.salary}</span>}
                            </div>
                            <div className="mt-1 text-muted-foreground">
                              {item.companyName}
                              {item.location ? ` · ${item.location}` : ''}
                              {item.keyword ? ` · 词：${item.keyword}` : ''}
                            </div>
                            {item.matchedEvidence && (
                              <p className="mt-1 text-emerald-700 dark:text-emerald-400">
                                匹配证据：{item.matchedEvidence}
                              </p>
                            )}
                            {item.riskReason && item.riskReason !== '无' && (
                              <p className="mt-0.5 text-rose-600 dark:text-rose-400">
                                风险/过滤：{item.riskReason}
                              </p>
                            )}
                          </div>
                        </div>
                        <div className="flex items-center gap-2 shrink-0">
                          {item.delivered === 0 && item.decision !== 'SKIP_BLACKLIST' && (
                            <button
                              type="button"
                              onClick={() => void handleBlacklistCompany(item.companyName)}
                              className="inline-flex items-center gap-1 rounded border border-rose-200 px-2 py-0.5 text-[11px] text-rose-600 hover:bg-rose-50 dark:border-rose-900/60 dark:text-rose-400"
                              title="加入四平台共享黑名单"
                            >
                              <Ban className="h-3 w-3" /> 拉黑公司
                            </button>
                          )}
                          {item.jobUrl && item.jobUrl.startsWith('https://') && (
                            <a
                              href={item.jobUrl}
                              target="_blank"
                              rel="noreferrer"
                              className="inline-flex items-center gap-1 text-xs text-primary hover:underline"
                            >
                              看原JD <ExternalLink className="h-3 w-3" />
                            </a>
                          )}
                        </div>
                      </div>
                    </div>
                  )
                })}
              </div>
            )}
          </div>
        )}

        {activeTab === 'schedule' && (
          <div className="space-y-4 text-xs">
            <div className="flex flex-wrap items-center justify-between gap-3 rounded-lg border bg-muted/30 p-3">
              <label className="flex items-center gap-2 font-medium text-sm cursor-pointer">
                <input
                  type="checkbox"
                  checked={schedule.enabled}
                  onChange={(e) => setSchedule((prev) => ({ ...prev, enabled: e.target.checked }))}
                  className="h-4 w-4 accent-primary"
                />
                启用每日定时定量自动任务
              </label>
              <div className="flex items-center gap-2 text-muted-foreground">
                <Clock className="h-3.5 w-3.5" />
                <span>
                  今日已投 <strong className="text-foreground">{schedule.todayDeliveredCount}</strong> / {schedule.dailyLimit} 条（剩余{' '}
                  <strong className="text-primary">{schedule.remainingToday}</strong> 条）
                </span>
              </div>
            </div>

            <div className="grid gap-4 md:grid-cols-3">
              <div className="space-y-1.5">
                <Label className="text-xs">每天执行时间点（支持多个，逗号分隔）</Label>
                <Input
                  value={schedule.timesText}
                  onChange={(e) => setSchedule((prev) => ({ ...prev, timesText: e.target.value }))}
                  placeholder="例如：09:30, 14:30"
                />
              </div>
              <div className="space-y-1.5">
                <Label className="text-xs">每日定量投递上限（1–50 条/天）</Label>
                <Input
                  type="number"
                  min={1}
                  max={50}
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
                  <option value="scan">定时抓岗并 AI 打分预览（发微信通知等你勾选）</option>
                  <option value="deliver">定时定量自动投递（达标高分才投，满额即停）</option>
                </select>
              </div>
            </div>

            <div className="flex flex-wrap items-center justify-between gap-3">
              <div className="flex flex-wrap items-center gap-3">
                <span className="font-medium">参与平台：</span>
                {(['boss', 'liepin', '51job', 'zhilian'] as PlatformKey[]).map((key) => (
                  <label key={key} className="flex items-center gap-1.5 cursor-pointer">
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
              <label className="flex items-center gap-1.5 cursor-pointer">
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
              <Button type="button" size="sm" disabled={savingSchedule} onClick={handleSaveSchedule}>
                {savingSchedule ? '保存中…' : '保存定时定量配置'}
              </Button>
              <Button
                type="button"
                size="sm"
                variant="outline"
                disabled={runningScheduleNow || schedule.running}
                onClick={handleRunScheduleNow}
              >
                <Play className="mr-1 h-3.5 w-3.5" />
                {schedule.running ? '定时任务运行中…' : '立即按此规则试跑一次'}
              </Button>
            </div>

            <div className="rounded-md bg-muted/40 p-2.5 text-muted-foreground space-y-1">
              <p>提示：保持 GetJob 窗口最小化到任务栏托盘，到达设定时间会自动按上述定量规则运行，并通过微信 ClawBot / 飞书 / 企微发送执行摘要。</p>
              {schedule.lastRunAt && (
                <p className="text-foreground">
                  最近一次执行（{schedule.lastRunAt}）：{schedule.lastSummary}
                </p>
              )}
            </div>
          </div>
        )}
      </CardContent>
    </Card>
  )
}
