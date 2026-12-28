'use client'

import { Suspense, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import Link from 'next/link'
import { useSearchParams } from 'next/navigation'
import {
  AlertTriangle,
  Ban,
  BookmarkPlus,
  Building2,
  CircleMinus,
  Copy,
  Download,
  ExternalLink,
  FileText,
  Keyboard,
  Layers,
  Loader2,
  Play,
  RefreshCw,
  RotateCcw,
  Save,
  Search,
  Send,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Square,
  Trash2,
  X,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { API_BASE } from '@/lib/api'
import { beforeDeliveryAttempt, bossDetailBlock, deliveryBlock, isDeliveryStatus, platformAction, postTask, selectedAction, type DeliveryStatus, type SelectedBatch, type TaskReply } from '@/lib/delivery-status'
import { BossCapacity, BossLastRun, OperationUsage, bossBlock, type BossQuota, type BossReport } from '@/app/components/BossStatus'
import CompanyDossierDrawer from '@/app/components/CompanyDossierDrawer'
import DeliveryReviewDialog from '@/app/components/DeliveryReviewDialog'
import SelectedDeliveryPanel from '@/app/components/SelectedDeliveryPanel'
import PageHeader from '@/app/components/PageHeader'
import JevReview from './JevReview'
import CandidateDecision from './CandidateDecision'
import { CandidateLanes, ConditionsDialog, PreferenceDialog, type Lane } from './JobPreferences'
import BlindComparison from './BlindComparison'
import DeliveryAnalyticsPanel, { type DeliveryAnalyticsData } from './DeliveryAnalyticsPanel'
import { initialView, ObservationRadar, type RoundSummary } from './ObservationRadar'
import {
  applyPreferences, emptyPreferences, exclusionReceipt, preferenceKey, readPreferences, type Preferences,
  actionLabel, candidateLink, canRetryCandidate, canReviewCandidate, clearPoolPrompt, clearPoolReceipt, currentMinimum, deliveryRequest, isClosedCandidate,
  isManualReviewCandidate, matchIssue, sameSelection, scoreLabel, transferCandidate, unscoredLabels, verifiedBenefits, type CandidateItem,
} from '@/lib/candidate-pool'
import { workspaceJobHash } from '@/lib/job-advice'
import { exportCsvFile } from '@/lib/utils'
import { localDateKey } from '@/lib/workspace'
import { commitWorkspace } from '@/lib/workspace-store'

type PlatformFilter = 'all' | 'boss' | 'liepin' | '51job' | 'zhilian'
type DecisionFilter = 'all' | 'PENDING' | 'DELIVERED' | 'INTERCEPTED' | 'UNSCORED' | 'SKIP_CLOSED'
type PacePreset = 'recovery' | 'conservative' | 'balanced' | 'fast'

const PAGE_SIZE = 25
const GREETING_LIMIT = 600

function validInsight(value: unknown, limit: number) {
  return typeof value === 'string' && value.length <= limit && /[^\p{Z}\p{Cc}\p{Cf}]/u.test(value)
}

function draftError(reply: { success?: unknown; message?: unknown } | null, fallback: string) {
  return reply?.success === false && typeof reply.message === 'string' && reply.message.trim() ? reply.message : fallback
}

interface RiskStatus extends BossQuota {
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
  todayDelivered: number
  dailyLimit: number
  pendingHighScoreCount: number
  aiFailClosed: boolean
  activeAlert: boolean
  alertId: number
  alertPlatform?: string
  alertReason?: string
  alertAt?: string
}

interface ProfileData {
  noAiKey?: boolean
  previewReserve?: number
  maxCardClicksPerHour?: number
  minScore: number
  pacePreset: PacePreset
  autoRouteResume: boolean
  crossPlatformDedup: boolean
  todayDeliveredCount: number
  versions: Array<{ id: string; label: string }>
}

const PLATFORM_META: Record<string, { label: string; cls: string }> = {
  boss: { label: 'BOSS直聘', cls: 'bg-teal-100 text-teal-800 dark:bg-teal-950/60 dark:text-teal-300' },
  liepin: { label: '猎聘', cls: 'bg-orange-100 text-orange-800 dark:bg-orange-950/60 dark:text-orange-300' },
  '51job': { label: '前程无忧', cls: 'bg-indigo-100 text-indigo-800 dark:bg-indigo-950/60 dark:text-indigo-300' },
  zhilian: { label: '智联招聘', cls: 'bg-blue-100 text-blue-800 dark:bg-blue-950/60 dark:text-blue-300' },
}

const DECISION_META: Record<string, { label: string; cls: string }> = {
  SKIP_CLOSED: { label: '岗位已关闭', cls: 'bg-muted text-muted-foreground' },
  MATCH: { label: 'AI达标', cls: 'bg-emerald-100 text-emerald-800 dark:bg-emerald-950/60 dark:text-emerald-300' },
  SKIP_AI: { label: 'AI 未达标', cls: 'bg-amber-100 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300' },
  SKIP_AI_REJECT: { label: 'AI 判定不符，未给分', cls: 'bg-amber-100 text-amber-800 dark:bg-amber-950/60 dark:text-amber-300' },
  SKIP_OUTSOURCING: { label: '外包/派遣拦截', cls: 'bg-rose-100 text-rose-800 dark:bg-rose-950/60 dark:text-rose-300' },
  SKIP_BLACKLIST: { label: '黑名单拦截', cls: 'bg-slate-200 text-slate-700 dark:bg-slate-800 dark:text-slate-300' },
  SKIP_DUPLICATE: { label: '跨平台去重', cls: 'bg-sky-100 text-sky-800 dark:bg-sky-950/60 dark:text-sky-300' },
  SKIP_SALARY: { label: '薪资不符', cls: 'bg-slate-200 text-slate-700 dark:bg-slate-800 dark:text-slate-300' },
  SKIP_DEAD_HR: { label: 'HR不活跃', cls: 'bg-slate-200 text-slate-700 dark:bg-slate-800 dark:text-slate-300' },
}

const PACE_OPTIONS: Array<{ value: PacePreset; label: string; desc: string }> = [
  { value: 'recovery', label: '养号恢复期', desc: '25–55s · 详情≤25/时 · 每日≤6投 · 停发首图' },
  { value: 'conservative', label: '保守护号', desc: '14–28s · 详情≤45/时 · 12条/时' },
  { value: 'balanced', label: '标准均衡', desc: '8–18s · 详情≤70/时 · 20条/时' },
  { value: 'fast', label: '高效冲刺', desc: '4–10s · 详情≤110/时 · 35条/时' },
]

type PostingChoice = { id: number; revision: number; name: string }

function exportStatus(item: CandidateItem, minimum: number | null) {
  if (item.delivered === 1) return actionLabel(item)
  return matchIssue(item, minimum) || unscoredLabels[item.decision] || DECISION_META[item.decision]?.label || item.decision
}

function spreadsheetText(value: string) {
  const text = value.replace(/\r\n?|\n/g, ' ')
  // Quoting a CSV field alone does not neutralize a spreadsheet formula.
  return /^\s*[=+\-@\t＝＋－＠]/.test(text) ? `'${text}` : text
}

function markdownCell(value?: string) {
  // Preserve scraped text as text; only the validated job URL may introduce a link.
  return (value || '-').replace(/[\r\n\t]+/g, ' ').replace(/[&<>|\\[\]!*_~\x60:@]/g, char => `&#${char.charCodeAt(0)};`)
}

function downloadBlob(filename: string, content: string, mime: string) {
  const blob = new Blob([content], { type: mime })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = filename
  document.body.appendChild(a)
  a.click()
  document.body.removeChild(a)
  URL.revokeObjectURL(url)
}

export default function CandidatesPoolPage() {
  return <Suspense fallback={<p role="status">正在读取本机候选岗位…</p>}><CandidateRoute /></Suspense>
}

function CandidateRoute() {
  const params = useSearchParams()
  return params.get('blind') === '1' ? <BlindComparison /> : <CandidateList key={params.toString()} params={params} />
}

function CandidateList({ params }: { params: ReturnType<typeof useSearchParams> }) {
  const p = params.get('platform')
  const id = params.get('candidateId')
  const [platform, setPlatform] = useState<PlatformFilter>(p === 'boss' || p === 'liepin' || p === '51job' || p === 'zhilian' ? p : 'all')
  const [decision, setDecision] = useState<DecisionFilter>(params.get('verify') === '1' ? 'DELIVERED' : 'all')
  const [view, setView] = useState(params.get('radar') === 'ROUND' ? { ...initialView, radar: 'ROUND', sort: 'SEEN' } : initialView)
  const [round, setRound] = useState<RoundSummary | null>(null)
  const [target, setTarget] = useState(id && /^[1-9]\d*$/.test(id) && Number.isSafeInteger(Number(id)) ? id : '')
  const [chosenLane, setLane] = useState<Lane | null>(target || params.get('radar') === 'ROUND' ? 'ALL'
    : params.get('verify') === '1' ? 'ACTED' : params.get('manual') === 'true' ? 'MANUAL' : null)
  const [prefs, setPrefs] = useState<Preferences | null>(null)
  const [editingPrefs, setEditingPrefs] = useState(false)
  const [conditionTarget, setConditionTarget] = useState<CandidateItem | null>(null)
  const [choiceBusy, setChoiceBusy] = useState<number | null>(null)
  const [choiceResult, setChoiceResult] = useState<{ text: string; undo?: PostingChoice; failed?: boolean } | null>(null)
  const [minScoreFilter, setMinScoreFilter] = useState<number>(0)
  const [queryText, setQueryText] = useState('')
  const [onlyDoubleRest, setOnlyDoubleRest] = useState(false)
  const [hideRedFlags, setHideRedFlags] = useState(false)

  const [candidates, setCandidates] = useState<CandidateItem[]>([])
  const [analytics, setAnalytics] = useState<DeliveryAnalyticsData | null>(null)
  const [riskStatus, setRiskStatus] = useState<RiskStatus | null>(null)
  const [bossStatus, setBossStatus] = useState<{ isRunning?: boolean; lastRun?: BossReport } | null>(null)
  const [ackBusy, setAckBusy] = useState(false)
  const [profile, setProfile] = useState<ProfileData>({
    minScore: 70,
    pacePreset: 'balanced',
    autoRouteResume: true,
    crossPlatformDedup: true,
    todayDeliveredCount: 0,
    versions: [],
  })
  const [schedStatus, setSchedStatus] = useState<DeliveryStatus | null>()
  const noAiKey = profile.noAiKey || schedStatus?.noAiKey
  const lane = chosenLane ?? (noAiKey ? 'MANUAL' : 'READY')
  const manualMode = lane === 'MANUAL'
  const [lastKnownRunning, setLastKnownRunning] = useState(false)
  const [uncertain, setUncertain] = useState(false)

  const [loading, setLoading] = useState(false)
  const [minimum, setMinimum] = useState<number | null>(null)
  const [savingPolicy, setSavingPolicy] = useState(false)
  // 保留勾选时的整份快照。刷新或全选不能自动接受新稿、换附件或缩减批次。
  const [selectedDrafts, setSelectedDrafts] = useState(new Map<number, CandidateItem>())
  const [reviewing, setReviewing] = useState<CandidateItem[] | null>(null)
  const [expandedId, setExpandedId] = useState<number | null>(null)
  const [insightBusyId, setInsightBusyId] = useState<number | null>(null)
  const [greetingDrafts, setGreetingDrafts] = useState<Record<number, { text: string; original: string }>>({})
  const [savingGreetingId, setSavingGreetingId] = useState<number | null>(null)
  const [queueBusy, setQueueBusy] = useState(false)
  const [delivering, setDelivering] = useState(false)
  const [exportAllBusy, setExportAllBusy] = useState(false)
  const [groupByCompany, setGroupByCompany] = useState(false)
  const [activeIndex, setActiveIndex] = useState<number>(-1)
  const [dossierTarget, setDossierTarget] = useState<{ companyName: string; candidateId?: number } | null>(null)
  const [handoff, setHandoff] = useState<{ candidateId: number; jobId: string } | null>(null)
  const [notice, setNotice] = useState<{ text: string; isError: boolean; candidateId?: number; taskReceipt?: 'start' | 'stop' } | null>(null)

  const showNotice = useCallback((text: string, isError = false, candidateId?: number) => {
    setNotice({ text, isError, candidateId })
  }, [])

  const showTaskReply = (reply: TaskReply, action: 'start' | 'stop' = 'start') => {
    if (reply.kind !== 'accepted') return showNotice(reply.text, true)
    setNotice({ text: action === 'stop' ? '已请求停止，请等待当前操作退出。' : reply.text, isError: false, taskReceipt: action })
  }

  const [page, setPage] = useState(1)
  const [total, setTotal] = useState(0)
  const [loadFailed, setLoadFailed] = useState(false)
  const currentRequest = useRef<AbortController | null>(null)
  const draftRevision = useRef(0)
  const pageCount = Math.max(1, Math.ceil(total / PAGE_SIZE))

  const changePage = (next = 1) => {
    currentRequest.current?.abort()
    setSelectedDrafts(new Map())
    setExpandedId(null)
    setCandidates([])
    setPage(next)
  }

  useEffect(() => {
    // 待核实的直达链接不继承偏好条件，不让上次的严格筛选藏起历史。
    if (params.has('candidateId') || params.has('verify') || params.has('radar')) return setPrefs(emptyPreferences)
    try {
      const raw = localStorage.getItem(preferenceKey)
      const restored = readPreferences(raw)
      if (raw && !restored) showNotice('本机偏好格式已变化，暂不按偏好筛选。', true)
      setPrefs(restored ?? emptyPreferences)
    } catch {
      setPrefs(emptyPreferences)
      showNotice('浏览器未允许读取偏好，本次不限制条件。', true)
    }
  }, [params, showNotice])

  const savePreferences = (next: Preferences) => {
    try {
      localStorage.setItem(preferenceKey, JSON.stringify(next))
    } catch {
      showNotice('条件已在本页应用，但浏览器未能记住偏好。', true)
    }
    changePage()
    setPrefs(next)
    setEditingPrefs(false)
  }

  const switchLane = (next: Lane) => {
    if (next === lane && decision === 'all') return
    changePage()
    setLane(next)
    setDecision('all')
    if (next === 'MANUAL') setMinScoreFilter(0)
    if (next === 'EXCLUDED') {
      setPlatform('all')
      setQueryText('')
      setOnlyDoubleRest(false)
      setHideRedFlags(false)
      setMinScoreFilter(0)
    }
    setView({ ...view, radar: 'ALL', roundId: '', signal: 'ALL' })
  }

  const poolQuery = useMemo(() => {
    const params = new URLSearchParams({ platform, lane: manualMode ? 'ALL' : lane })
    if (view.radar !== 'ALL') params.set('radar', view.radar)
    if (target) params.set('candidateId', target)
    if (view.roundId) params.set('roundId', view.roundId)
    if (view.sort !== 'SCORE') params.set('sort', view.sort)
    if (view.signal !== 'ALL') params.set('signal', view.signal)
    if (manualMode) params.set('manual', 'true')
    else if (decision !== 'all') params.set('decision', decision)
    if (!manualMode && minScoreFilter > 0) params.set('minScore', String(minScoreFilter))
    if (queryText.trim()) params.set('q', queryText.trim())
    if (onlyDoubleRest) params.set('onlyDoubleRest', 'true')
    if (hideRedFlags) params.set('hideRedFlags', 'true')
    if (prefs && lane !== 'EXCLUDED') applyPreferences(params, prefs)
    return params
  }, [platform, lane, view, target, decision, manualMode, minScoreFilter, queryText, onlyDoubleRest, hideRedFlags, prefs])

  const loadAll = useCallback(async function refresh(manual = false): Promise<DeliveryStatus | null | undefined> {
    // 保存结束后由下方 effect 按最新筛选重读，期间不让焦点或轮询带回旧门槛。
    if (savingPolicy || prefs === null) return
    currentRequest.current?.abort()
    const controller = new AbortController()
    currentRequest.current = controller
    const revision = draftRevision.current
    const signal = AbortSignal.any([controller.signal, AbortSignal.timeout(15_000)])
    setLoading(true)
    try {
      const params = new URLSearchParams(poolQuery)
      params.set('page', String(page))
      params.set('size', String(PAGE_SIZE))
      params.set('review', 'true')

      const read = async (path: string) => {
        const response = await fetch(`${API_BASE}/api/${path}`, { cache: 'no-store', signal })
        if (response.status === 409 && view.roundId && path.startsWith('match/candidates?')) throw new Error('ROUND_EXPIRED')
        return response.ok ? response.json() : null
      }
      // 先显示已核实的任务进度，不等列表或图表。其余数据到齐前仍锁定操作。
      const scheduleRead = read('match/schedule').catch(() => null).then(schedule => {
        const current = schedule?.success === true && isDeliveryStatus(schedule.data) ? schedule.data : null
        if (!controller.signal.aborted) {
          setSchedStatus(current)
          if (current) setLastKnownRunning(current.busy || current.running)
          setNotice(prev => prev?.taskReceipt === 'start' ||
            (prev?.taskReceipt === 'stop' && current && !current.busy && !current.running) ? null : prev)
        }
        return current
      })
      const bossRead = platform === 'boss' || platform === 'all' ? read('boss/status').catch(() => null) : null
      // 最后一岗可能在本次刷新中解除占位，不能让更早的零额度和已空闲的任务一起停留在页面。
      const riskRead = Promise.all([scheduleRead, bossRead]).then(() => read('risk/status')).catch(() => null)
      const [pool, stats, preferences, current, risk, boss] = await Promise.all([
        read(`match/candidates?${params}`).catch(error => error), read(`match/analytics?platform=${platform}`).catch(() => null),
        read('match/profile').catch(() => null), scheduleRead, riskRead, bossRead,
      ])
      if (controller.signal.aborted) return
      // 保存期间发出的旧列表不能覆盖刚写入的草稿。
      if (revision !== draftRevision.current) return refresh(manual)
      if (pool instanceof Error) throw pool
      if (!pool?.success || !Array.isArray(pool.items) || !Number.isSafeInteger(pool.total)) {
        throw new Error('候选池响应不完整')
      }
      const items: CandidateItem[] = pool.items
      setLoadFailed(false)
      setCandidates(items)
      setRound(pool.round ?? null)
      setTotal(pool.total)
      setPage(pool.page)
      setMinimum(currentMinimum(pool.minScore))
      setAnalytics(stats?.data ?? null)
      if (preferences?.data) {
        const data = preferences.data
        setProfile({
          noAiKey: data.noAiKey === true,
          minScore: pool.minScore,
          previewReserve: data.previewReserve,
          maxCardClicksPerHour: data.maxCardClicksPerHour,
          pacePreset: data.pacePreset || 'balanced',
          autoRouteResume: data.autoRouteResume !== false,
          crossPlatformDedup: data.crossPlatformDedup !== false,
          todayDeliveredCount: data.todayDeliveredCount ?? 0,
          versions: data.versions || [],
        })
      }
      if (manual && current) {
        setUncertain(false)
        setNotice(previous => previous?.candidateId === undefined ? null : previous)
      }
      setRiskStatus(risk?.data ?? null)
      setBossStatus(boss)
      return current
    } catch (failure) {
      if (controller.signal.aborted) return
      setMinimum(null)
      setSelectedDrafts(new Map())
      setCandidates([])
      setTotal(0)
      setRound(null)
      setLoadFailed(true)
      setAnalytics(null)
      setRiskStatus(null)
      setBossStatus(null)
      if (failure instanceof Error && failure.message === 'ROUND_EXPIRED') {
        showNotice('所选轮次已过期或不存在。请点「查看最近一轮」重新核对。', true)
      }
    } finally {
      if (currentRequest.current === controller) {
        currentRequest.current = null
        if (!controller.signal.aborted) setLoading(false)
      }
    }
  }, [platform, page, savingPolicy, view.roundId, prefs, poolQuery, showNotice])

  // 保存、诊断等回执可能比切换平台更晚到达。只允许当前页面的查询重新加载列表和漏斗。
  const activeLoader = useRef<typeof loadAll | null>(null)
  const refreshCurrent = () => { void activeLoader.current?.() }
  useEffect(() => {
    activeLoader.current = loadAll
    void loadAll()
    return () => {
      activeLoader.current = null
      currentRequest.current?.abort()
    }
  }, [loadAll])

  // 后台只重读，不打断未返回的请求，也绝不重放投递/核实。
  const pollProgress = schedStatus === null || schedStatus?.busy || schedStatus?.running || bossStatus?.isRunning
  useEffect(() => {
    const refresh = () => { if (!currentRequest.current) void loadAll() }
    const t = pollProgress ? setInterval(refresh, 5000) : undefined
    const next = Math.min(...[riskStatus?.cardRetryAt, riskStatus?.deliveryRetryAt].filter((v): v is number => !!v && v > Date.now()))
    const retry = !t && Number.isFinite(next) ? setTimeout(refresh, next - Date.now() + 500) : undefined
    window.addEventListener('focus', refresh)
    return () => { clearInterval(t); clearTimeout(retry); window.removeEventListener('focus', refresh) }
  }, [pollProgress, riskStatus, loadAll])

  const updateSettings = async (patch: Partial<ProfileData>) => {
    if (savingPolicy) return
    setSavingPolicy(true)
    try {
      const res = await fetch(`${API_BASE}/api/match/profile`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify(patch),
      })
      const json = await res.json()
      if (res.ok && json?.success && json.data) {
        showNotice('策略已保存。')
      } else {
        showNotice('保存策略设置失败，请核实本机设置。', true)
      }
    } catch {
      showNotice('保存策略设置失败。', true)
    } finally {
      currentRequest.current?.abort()
      setMinimum(null)
      setSavingPolicy(false)
    }
  }

  const targets = platform === 'all' ? Object.keys(PLATFORM_META) : [platform]
  const scopeLabel = platform === 'all' ? '全平台' : PLATFORM_META[platform].label
  const scanLabel = platform === 'all' ? '全平台抓岗预览' : `${scopeLabel} 抓岗预览`
  const executing = !!(schedStatus?.busy || schedStatus?.running || bossStatus?.isRunning)
  const pending = !executing ? schedStatus?.pendingDelivery : null
  const batch = schedStatus?.selectedBatch
  const unfinished = batch?.items.filter(item => item.state === 'WAITING' || item.state === 'CHECKING')
  const hasWaiting = unfinished?.some(item => item.state === 'WAITING')
  const deferred = batch?.items.filter(item => item.state === 'DEFERRED')
  const needsReview = !!deferred?.length
  const batchNeedsAction = needsReview || !!unfinished?.length || !!batch?.items.some(item => item.state === 'UNCERTAIN' || item.state === 'TEXT_UNCERTAIN')
  const clearBlocked = unfinished?.some(item => platform === 'all' || item.platform === platform) ||
    (needsReview && (platform === 'all' || platform === 'boss'))
  const requestBlock = uncertain ? '上次请求结果不明，请先刷新岗位和额度并核实记录' :
    executing ? '已有任务在运行，请等待退出' : riskStatus?.activeAlert ? '请先处理人工接管提醒' :
      loadFailed ? '候选岗位读取失败，请刷新后再操作' : ''
  const sharedBlock = requestBlock || deliveryBlock(schedStatus)
  const previewBlock = requestBlock || deliveryBlock(schedStatus, 0) ||
    (platform === 'boss' ? bossBlock(riskStatus, true, profile.previewReserve) : '')
  const autoBlock = sharedBlock || schedStatus?.aiConfigError || (platform === 'boss' ? bossBlock(riskStatus) : '')
  const bossSkip = platform === 'all' && !sharedBlock ? bossBlock(riskStatus) : ''
  const sending = queueBusy || delivering || savingPolicy || loading || choiceBusy !== null
  const cannotClear = sending || executing || uncertain || !schedStatus || !!pending || loadFailed
  const choiceDisabled = cannotClear || insightBusyId !== null || savingGreetingId !== null || !!reviewing

  const handleRunAll = async (mode: 'scan' | 'deliver') => {
    if (mode === 'deliver' && batchNeedsAction) {
      document.getElementById('selected-delivery')?.focus()
      showNotice('最近定向任务仍有岗位待续投，请在“最近定向任务”中核实并继续或结束本批。', true)
      return
    }
    if (sending || (mode === 'scan' ? previewBlock : noAiKey || selectedDrafts.size || autoBlock)) return
    if (mode === 'deliver' && !window.confirm(
      `确认按已保存的规则重新找岗并${platformAction(platform)}？\n范围：${targets.map(p => PLATFORM_META[p].label).join('、')}。本轮最多操作 ${schedStatus?.deliverySlots} 个岗位。\n不按下方筛选或勾选执行。${bossSkip ? `BOSS 当前受限：${bossSkip}，不符合条件时会跳过。` : ''}未登录的平台会跳过。\nBOSS、猎聘发起沟通；前程无忧、智联招聘申请职位。沟通不等于简历送达。`
    )) return
    setQueueBusy(true)
    const reply = await postTask(`${API_BASE}/api/match/run-all`, mode === 'scan' ? '预览' : platformAction(platform),
      { mode, platforms: targets, maxPerKeyword: 20, confirmed: mode === 'deliver' })
    setUncertain(reply.kind === 'unknown')
    showTaskReply(reply)
    setQueueBusy(false)
    refreshCurrent()
  }

  const handleStopAll = async () => {
    if (queueBusy) return
    setQueueBusy(true)
    const reply = await postTask(`${API_BASE}/api/match/run-all/stop`, '停止')
    if (reply.kind === 'unknown') setUncertain(true)
    showTaskReply(reply, 'stop')
    setQueueBusy(false)
    refreshCurrent()
  }

  const acknowledge = async (continueAfter = false) => {
    const next = continueAfter ? '解除后仅打开剩余岗位核对单，确认前不会启动。' : '只解除本次暂停，不启动任务。'
    if (!pending || sending || uncertain || !window.confirm(`已在${PLATFORM_META[pending.platform].label}逐项核实这 ${pending.candidateIds.length} 个岗位？\n${next}不退还已用额度，不标记为成功，也不会重试。已开启的定时规则将在后续时段继续生效。`)) return
    setQueueBusy(true)
    const reply = await postTask(`${API_BASE}/api/match/ack-delivery`, '解除暂停', { id: pending.id, reviewed: true })
    setUncertain(reply.kind === 'unknown')
    showNotice(reply.text, reply.kind !== 'accepted')
    setQueueBusy(false)
    const current = await activeLoader.current?.()
    return reply.kind === 'accepted' ? current : null
  }

  const recoveryBlock = (items: CandidateItem[], scope: 'resume' | 'new' = 'resume') => {
    const bosses = items.filter(item => item.platform === 'boss').length
    return requestBlock || deliveryBlock(schedStatus, items.length, scope) ||
      (items.some(item => greetingDrafts[item.id] || savingGreetingId === item.id || insightBusyId === item.id)
        ? '有未保存或正在生成的开场白，请返回处理后重新核对' : '') ||
      (bosses ? bossBlock(riskStatus) || bossDetailBlock(bosses, riskStatus) : '')
  }

  const handleRecovery = async (action: 'resume' | 'end' | 'acknowledge', source: SelectedBatch, chosen: CandidateItem[], sameAccount = false, confirmedRetry?: string) => {
    if (!batch || pending || sending || executing || uncertain || batch.id !== source.id || batch.version !== source.version ||
      (action === 'resume' && (!sameAccount || !chosen.length || recoveryBlock(chosen)))) return
    setQueueBusy(true)
    const title = { resume: '继续本批', end: '结束本批', acknowledge: '集中核实' }[action]
    const reply = await postTask(`${API_BASE}/api/match/selected-batch/${action}`, title, {
      batchId: source.id, version: source.version, ...(action === 'acknowledge' ? { reviewed: true } : { confirmed: true }),
      ...(action === 'resume' ? { sameAccount, ...deliveryRequest(chosen, chosen.some(isManualReviewCandidate), confirmedRetry) } : {}),
    })
    setUncertain(reply.kind === 'unknown')
    if (action === 'resume' && reply.kind !== 'rejected') setSelectedDrafts(new Map())
    if (action === 'resume') showTaskReply(reply)
    else showNotice(reply.text, reply.kind !== 'accepted')
    setQueueBusy(false)
    await activeLoader.current?.()
  }

  const visibleCandidates = candidates
  const deliverableItems = useMemo(() => candidates.filter(item => canReviewCandidate(item, minimum, manualMode)), [candidates, minimum, manualMode])

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.ctrlKey || event.metaKey || event.altKey || dossierTarget || reviewing || editingPrefs || conditionTarget || choiceBusy !== null) return
      const el = event.target as HTMLElement | null
      // 续投核对单在独立面板中打开，列表快捷键不能改变遮罩后的勾选或再弹出企业档案。
      if (document.querySelector('dialog[open]')) return
      const isTextInput = !!el && (
        el.tagName === 'TEXTAREA' ||
        el.tagName === 'SELECT' ||
        el.isContentEditable ||
        (el.tagName === 'INPUT' && !['checkbox', 'radio', 'button', 'submit'].includes((el as HTMLInputElement).type))
      )
      if (isTextInput) return
      if (!visibleCandidates.length) return
      const key = event.key.toLowerCase()
      if (key === 'j' || key === 'k') {
        event.preventDefault()
        setActiveIndex(prev => {
          const next = key === 'j'
            ? (prev < 0 ? 0 : Math.min(visibleCandidates.length - 1, prev + 1))
            : (prev <= 0 ? 0 : prev - 1)
          const item = visibleCandidates[next]
          if (item) {
            requestAnimationFrame(() => document.getElementById(`candidate-card-${item.id}`)?.scrollIntoView({ behavior: 'smooth', block: 'center' }))
          }
          return next
        })
      } else if (key === 'e' || key === 'b' || key === 'y') {
        const idx = activeIndex >= 0 && activeIndex < visibleCandidates.length ? activeIndex : 0
        const current = visibleCandidates[idx]
        if (!current) return
        if (activeIndex < 0) setActiveIndex(idx)
        if (key === 'e' && current.companyName?.trim()) {
          event.preventDefault()
          setDossierTarget({ companyName: current.companyName, candidateId: current.id })
        } else if (key === 'b') {
          event.preventDefault()
          setExpandedId(prev => prev === current.id ? null : current.id)
        } else if (key === 'y' && canReviewCandidate(current, minimum, manualMode) && !delivering && !loading && !savingPolicy) {
          event.preventDefault()
          setSelectedDrafts(prev => {
            const next = new Map(prev)
            if (next.has(current.id)) next.delete(current.id)
            else next.set(current.id, current)
            return next
          })
        }
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [visibleCandidates, activeIndex, dossierTarget, reviewing, editingPrefs, conditionTarget, choiceBusy, minimum, manualMode, delivering, loading, savingPolicy])
  const selection = deliverableItems.filter(item => selectedDrafts.has(item.id))
  const incomplete = selection.length !== selectedDrafts.size
  const draftIssue = (item: CandidateItem) => {
    if (savingGreetingId === item.id) return '开场白正在保存'
    if (insightBusyId === item.id) return '正在生成开场白'
    const edit = greetingDrafts[item.id]
    if ((edit?.text ?? item.greetingDraft ?? '').length > GREETING_LIMIT) return '开场白超出字数上限'
    if (edit && edit.original !== (item.greetingDraft ?? '')) return '开场白已在别处更新'
    if (edit) return '开场白尚未保存'
    return !sameSelection(item, selectedDrafts.get(item.id)) ? '岗位、开场白或附件已变化，请核对后重新勾选' : ''
  }
  const blockedDraft = selection.find(draftIssue)
  const bossBusy = bossStatus?.isRunning ? 'BOSS 正在运行，请等待任务结束' : ''
  const sharedSelectionBlock = requestBlock || deliveryBlock(schedStatus, selectedDrafts.size)
  const bossCount = selection.filter(item => item.platform === 'boss').length
  const selectionBlock = selectedDrafts.size ? sharedSelectionBlock ||
    (bossCount ? bossBlock(riskStatus) || bossDetailBlock(bossCount, riskStatus) : '') : ''
  const canDeliver = selectedDrafts.size > 0 && !incomplete && !blockedDraft && !selectionBlock && !sending
  const retryBlock = (item: CandidateItem) => selectedDrafts.size
    ? '请先取消其他勾选，再单独核对这一岗' : recoveryBlock([item], 'new')
  const retryItem = reviewing?.length === 1 && reviewing[0].retryReview ? reviewing[0] : null
  const canConfirm = retryItem
    ? !sending && !retryBlock(retryItem) && candidates.some(row => canRetryCandidate(row, minimum) && sameSelection(row, retryItem))
    : canDeliver && reviewing?.length === selection.length && reviewing.every(item => sameSelection(item, selectedDrafts.get(item.id)))

  const handleAckAlert = async () => {
    if (!riskStatus?.activeAlert || ackBusy || executing || sending) return
    setAckBusy(true)
    try {
      const res = await fetch(`${API_BASE}/api/risk/ack-alert`, { method: 'POST', signal: AbortSignal.timeout(15_000) })
      const json = await res.json()
      if (res.ok && json?.success === true && typeof json.data?.activeAlert === 'boolean') {
        setRiskStatus(json.data)
        if (json.data.activeAlert) showNotice('仍有接管提醒，请先核对原平台提示。未启动投递。', true)
        else showNotice(batchNeedsAction ? '当前无接管提醒。未启动投递，请到「最近定向任务」核对本批。'
          : '当前无接管提醒。未启动投递，仍须核对额度和待核实记录。')
        refreshCurrent()
      } else {
        showNotice('未能确认接管提醒是否已解除，请先刷新核实。', true)
      }
    } catch {
      showNotice('未能确认接管提醒是否已解除，请刷新任务状态，勿重复点击。', true)
    } finally {
      setAckBusy(false)
    }
  }

  const handleAddToPipeline = (item: CandidateItem) => {
    try {
      let message = ''
      let jobId = ''
      commitWorkspace(data => {
        const result = transferCandidate(data, item, new Date().toISOString())
        message = result.message
        jobId = result.jobId
        return { ...data, jobs: result.jobs }
      })
      setHandoff(jobId ? { candidateId: item.id, jobId } : null)
      showNotice(`「${item.companyName} · ${item.jobName}」${message}。`)
    } catch (e) {
      showNotice(e instanceof Error ? e.message : '转入求职进度失败。', true)
    }
  }

  const downloadCandidates = (items: CandidateItem[], label: string) => {
    const headers = ['分数', '平台', '状态', '公司', '岗位', '薪资', '城市', '福利标签', '风险标签', '匹配亮点', '风险/拦截原因', '命中简历', '岗位链接']
    const rows = items.map((c) => [
      scoreLabel(c),
      PLATFORM_META[c.platform]?.label || c.platform,
      exportStatus(c, minimum),
      c.companyName,
      c.jobName,
      c.salary || '',
      c.location || '',
      verifiedBenefits(c),
      c.redFlagTags || '',
      c.matchedEvidence || '',
      c.riskReason || '',
      c.delivered === 1 ? (c.deliveryTrace?.resumeLabel || '未记录') : (c.resumeLabel || ''),
      candidateLink(c),
    ].map(spreadsheetText))
    exportCsvFile(`GetJob-${label}-${localDateKey()}.csv`, headers, rows)
  }

  const handleExportCsv = () => {
    if (visibleCandidates.length === 0) {
      showNotice('当前列表为空，无法导出。', true)
      return
    }
    downloadCandidates(visibleCandidates, '候选岗位')
    showNotice(`已导出 ${visibleCandidates.length} 条候选岗位至 CSV（Excel 可直接打开）。`)
  }

  const handleExportAllCsv = async () => {
    if (total === 0 || exportAllBusy) {
      if (total === 0) showNotice('当前筛选结果为空，无法导出。', true)
      return
    }
    setExportAllBusy(true)
    try {
      const collected: CandidateItem[] = []
      const batchSize = 300
      const pagesToFetch = Math.ceil(total / batchSize)
      if (pagesToFetch > 20) throw new Error('单次最多导出 6,000 条，请缩小筛选范围后再导出。')
      for (let p = 1; p <= pagesToFetch; p++) {
        const params = new URLSearchParams(poolQuery)
        params.set('page', String(p))
        params.set('size', String(batchSize))
        const res = await fetch(`${API_BASE}/api/match/candidates?${params}`, { cache: 'no-store' })
        if (!res.ok) throw new Error('拉取全部候选失败')
        const json = await res.json()
        const chunk: CandidateItem[] = Array.isArray(json?.items) ? json.items : []
        if (!json?.success || json.total !== total || json.page !== p || chunk.length !== Math.min(batchSize, total - collected.length)) {
          throw new Error('候选列表已变化，未导出不完整文件。请刷新后重试。')
        }
        collected.push(...chunk)
      }
      if (new Set(collected.map(item => item.id)).size !== total) throw new Error('候选岗位发生重复，请刷新列表后再导出。')
      if (!collected.length) {
        showNotice('未读取到可导出的候选岗位。', true)
        return
      }
      downloadCandidates(collected, '全部候选')
      showNotice(`已导出全部命中结果共 ${collected.length} 条至 CSV。`)
    } catch (e) {
      showNotice(e instanceof Error ? e.message : '导出全部失败。', true)
    } finally {
      setExportAllBusy(false)
    }
  }

  const handleExportMarkdown = () => {
    if (visibleCandidates.length === 0) {
      showNotice('当前列表为空，无法导出。', true)
      return
    }
    const stamp = localDateKey()
    const lines = [
      `# GetJob 候选岗位清单 (${stamp})`,
      '',
      `当前筛选结果 · 第 ${page} 页 · 本页导出 **${visibleCandidates.length}** 条。操作记录不等同于已收件。`,
      '',
      '| 分数 | 平台 | 状态 | 公司 | 岗位 | 薪资 | 福利/风险 | 匹配亮点 | 链接 |',
      '| --- | --- | --- | --- | --- | --- | --- | --- | --- |',
      ...visibleCandidates.map((c) => {
        const benefits = verifiedBenefits(c)
        const tagText = [benefits ? `福利:${benefits}` : '', c.redFlagTags ? `风险:${c.redFlagTags}` : '']
          .filter(Boolean)
          .join(' / ')
        const url = candidateLink(c)
        const link = url ? `[查看](<${url.replace(/\|/g, '%7C')}>)` : '-'
        const cells = [
          scoreLabel(c), PLATFORM_META[c.platform]?.label || c.platform, exportStatus(c, minimum),
          c.companyName, c.jobName, c.salary, tagText, c.matchedEvidence,
        ].map(markdownCell)
        return `| ${cells.join(' | ')} | ${link} |`
      }),
    ]
    downloadBlob(`GetJob-候选岗位-${stamp}.md`, lines.join('\n'), 'text/markdown;charset=utf-8')
    showNotice(`已导出 ${visibleCandidates.length} 条候选岗位至 Markdown 复盘表。`)
  }

  const selectAllPendingMatched = () => {
    if (incomplete) return
    setSelectedDrafts(prev => new Map(deliverableItems.map(c => [c.id, prev.get(c.id) ?? c])))
  }

  const handleBatchDeliver = async (sameAccount: boolean, confirmedRetry?: string) => {
    if (!sameAccount || !canConfirm || !reviewing || confirmedRetry !== retryItem?.retryReview) return
    setReviewing(null)
    setDelivering(true)
    const reply = await postTask(`${API_BASE}/api/match/deliver-selected`, '定向操作', {
      ...deliveryRequest(reviewing, reviewing.some(isManualReviewCandidate), confirmedRetry), sameAccount,
    })
    if (reply.kind !== 'rejected' || reply.code === 409) setSelectedDrafts(new Map())
    setUncertain(reply.kind === 'unknown')
    showTaskReply(reply)
    setDelivering(false)
    refreshCurrent()
  }

  const handleBlacklistCompany = async (companyName: string) => {
    try {
      const res = await fetch(`${API_BASE}/api/match/blacklist-company`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ companyName }),
      })
      const json = await res.json()
      if (res.ok && json?.success) {
        showNotice(`已将「${companyName}」加入四平台共享黑名单（同步拦截 ${json.data?.updatedCandidates ?? 0} 条待投记录）。`)
        setSelectedDrafts(new Map())
        refreshCurrent()
      } else {
        showNotice(json?.message || '拉黑失败', true)
      }
    } catch {
      showNotice('拉黑请求失败。', true)
    }
  }

  const clearEdit = (id: number) => {
    setGreetingDrafts(prev => {
      const next = { ...prev }
      delete next[id]
      return next
    })
  }

  const acceptSavedDraft = (updated: CandidateItem, inReview = false) => {
    draftRevision.current++
    setCandidates(prev => prev.map(item => item.id === updated.id ? {
      ...item, ...updated, care: updated.care ?? item.care, radar: updated.radar ?? item.radar,
      companyBrief: updated.companyBrief ?? item.companyBrief,
    } : item))
    setSelectedDrafts(prev => {
      if (!prev.has(updated.id)) return prev
      const next = new Map(prev)
      if (canReviewCandidate(updated, minimum, manualMode)) next.set(updated.id, updated)
      else next.delete(updated.id)
      return next
    })
    clearEdit(updated.id)
    // 保存回执不含本次筛选、偏好排名和观察轮次，按当前条件重读。
    if (inReview) setReviewing(prev => prev?.map(item => item.id === updated.id ? updated : item) ?? null)
    else if (updated.care) refreshCurrent()
  }

  // 编辑时锁定首次看到的原稿，后台刷新列表不能把未保存的编辑变成基于新稿的覆盖操作。
  const keepEdit = (item: CandidateItem, text: string) => {
    setGreetingDrafts(prev => ({ ...prev, [item.id]: { text, original: prev[item.id]?.original ?? item.greetingDraft ?? '' } }))
  }

  const handleGenerateInsights = async (item: CandidateItem) => {
    if ((item.greetingDraft || greetingDrafts[item.id] !== undefined) &&
      !window.confirm('生成成功后会替换本岗位的开场白，包括尚未保存的编辑。是否继续？')) return
    setNotice(null)
    setInsightBusyId(item.id)
    const edit = greetingDrafts[item.id]
    keepEdit(item, edit?.text ?? item.greetingDraft ?? '')
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates/${item.id}/insights`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ expectedGreetingDraft: edit?.original ?? item.greetingDraft ?? '' }),
      })
      const json = await res.json()
      const updated: CandidateItem | undefined = json?.data
      if (res.ok && json?.success === true && updated?.id === item.id &&
        validInsight(updated.greetingDraft, GREETING_LIMIT) && validInsight(updated.missingSkills, 600) &&
        validInsight(updated.interviewTips, 800)) {
        acceptSavedDraft(updated)
        showNotice('已生成并保存开场白、差距诊断与面试追问。', false, item.id)
      } else {
        if (res.status === 409) refreshCurrent()
        showNotice(draftError(json, '未收到完整诊断，已保留本次编辑。'), true, item.id)
      }
    } catch {
      showNotice('调用 AI 诊断失败，已保留本次编辑。请检查模型配置和连接。', true, item.id)
    } finally {
      setInsightBusyId(null)
    }
  }

  const handleSaveGreeting = async (item: CandidateItem, text: string) => {
    if (text.length > GREETING_LIMIT) return
    const id = item.id
    const expectedGreetingDraft = greetingDrafts[id]?.original ?? item.greetingDraft ?? ''
    keepEdit(item, text)
    setNotice(null)
    setSavingGreetingId(id)
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates/${id}/greeting`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ greetingDraft: text, expectedGreetingDraft }),
      })
      const json = await res.json()
      if (res.ok && json?.success === true && json.data?.id === id && json.data.greetingDraft === text) {
        acceptSavedDraft(json.data)
        showNotice('开场白已保存。已有操作记录中的草稿不会被改写。', false, id)
      } else {
        if (res.status === 409) refreshCurrent()
        showNotice(draftError(json, '未能确认保存结果，已保留本次编辑。'), true, id)
      }
    } catch {
      showNotice('保存开场白失败，已保留本次编辑。请检查本地服务连接。', true, id)
    } finally {
      setSavingGreetingId(null)
    }
  }

  const handleCopyText = async (id: number, text: string) => {
    try {
      await navigator.clipboard.writeText(text)
      showNotice('已复制到剪贴板。', false, id)
    } catch {
      showNotice('复制失败，请手动选中复制。', true, id)
    }
  }

  const changeExclusion = async (choice: PostingChoice, excluded: boolean) => {
    if (choiceDisabled) return
    const { id, revision, name } = choice
    if (greetingDrafts[id]) {
      setExpandedId(id)
      setChoiceResult({ failed: true, text: '还有未保存的开场白。先保存或放弃草稿，再修改这个岗位。' })
      return
    }
    setChoiceBusy(id)
    setChoiceResult(null)
    try {
      const response = await fetch(`${API_BASE}/api/match/candidates/${id}/exclusion`, {
        method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify({ revision, excluded }),
      })
      if (response.status === 409) {
        setChoiceResult({ failed: true, text: '岗位或任务状态已变化，未覆盖其他操作。请核对刷新后的记录。' })
      } else {
        if (!response.ok) throw new Error('未收到选择回执')
        const archived = exclusionReceipt(await response.json(), revision, excluded)
        setChoiceResult(excluded
          ? { text: `${name} 已移至「已归档 → 不再投递」，重抓会跳过此岗。`, undo: { id, revision: revision + 1, name } }
          : { text: `${name} 已恢复采集。${archived ? '仍保留原有的普通归档。' : '投递前仍需核对岗位与材料。'}` })
        setExpandedId(prev => prev === id ? null : prev)
      }
    } catch {
      setChoiceResult({ failed: true, text: '未能确认修改结果。请检查「已归档 → 不再投递」，不要重复提交。' })
    } finally {
      setSelectedDrafts(prev => {
        const next = new Map(prev)
        next.delete(id)
        return next
      })
      await activeLoader.current?.()
      setChoiceBusy(null)
    }
  }

  const handleClearPool = async () => {
    if (cannotClear || clearBlocked) return
    const scope = platform === 'all' ? '全部平台' : PLATFORM_META[platform].label
    if (!window.confirm(clearPoolPrompt(scope))) return
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates?platform=${platform}`, { method: 'DELETE' })
      if (res.ok) {
        const message = clearPoolReceipt(scope, await res.json())
        setSelectedDrafts(new Map())
        showNotice(message)
        refreshCurrent()
      } else {
        showNotice('未清空候选岗位，请先等待任务退出并核实操作记录。', true)
      }
    } catch {
      showNotice('未能确认清空结果，请刷新候选岗位。', true)
    }
  }

  const totals = analytics?.totals

  return (
    <div className="space-y-4">
      {choiceResult && <div role={choiceResult.failed ? 'alert' : 'status'}
        className="fixed inset-x-3 bottom-4 z-40 mx-auto flex max-w-lg items-center gap-2 rounded-2xl border border-primary/25 bg-card p-3 text-sm shadow-xl">
        <span className="min-w-0 flex-1 [overflow-wrap:anywhere]">{choiceResult.text}</span>
        {choiceResult.undo && <Button type="button" size="sm" disabled={choiceDisabled}
          onClick={() => { if (choiceResult.undo) void changeExclusion(choiceResult.undo, false) }}>
          <RotateCcw className="mr-1 size-3.5" />撤销</Button>}
        <Button size="sm" variant="ghost" aria-label="关闭岗位提示" onClick={() => setChoiceResult(null)}><X className="size-4" /></Button>
      </div>}
      {editingPrefs && prefs && <PreferenceDialog value={prefs} close={() => setEditingPrefs(false)} apply={savePreferences} />}
      {conditionTarget?.care && prefs && <ConditionsDialog item={conditionTarget} care={conditionTarget.care} prefs={prefs}
        disabled={cannotClear} close={() => setConditionTarget(null)} saved={archived => {
          setConditionTarget(null)
          setSelectedDrafts(new Map())
          if (choiceResult?.undo?.id === conditionTarget.id) setChoiceResult(null)
          showNotice(conditionTarget.care?.excluded ? '核实结果已保存。此岗仍不再投递。'
            : archived ? '已保存并归档，可在「已归档」恢复。' : '核实结果已保存，正在按最新条件刷新。')
          refreshCurrent()
        }} />}
      {reviewing && <DeliveryReviewDialog items={reviewing} minimum={minimum} disabled={!canConfirm} onFilled={item => acceptSavedDraft(item, true)}
        onCancel={() => setReviewing(null)} onConfirm={(_, sameAccount, retry) => void handleBatchDeliver(sameAccount, retry)} />}
      {/* 顶部标题与一键全平台队列操作 */}
      <PageHeader title="候选岗位" icon={<Layers />} workspaceSection="个人求职 / 候选总池与漏斗"
        subtitle={<span id="queue-scope">{needsReview && !hasWaiting && !pending && !executing
          ? deferred.every(beforeDeliveryAttempt)
            ? '待核实岗位均未进入发送步骤，不占投递额度。可集中核实，无需逐岗查聊天。'
            : '请按下方清单集中核实。只需对照已开始操作岗位的聊天和图片记录，无需重新投递。'
          : batchNeedsAction
          ? '最近定向任务还未结束。只续投原清单中未开始的岗位，新勾选不会并入本批。'
          : selectedDrafts.size
          ? `已选 ${selectedDrafts.size} 个岗位。只核对这批岗位，取消勾选后才能重新找岗。`
          : schedStatus?.aiConfigError ? schedStatus.aiConfigError
          : noAiKey ? '未接入 AI 也可抓岗。先预览，再到「无 AI · 本人核对」勾选，确认后才会沟通或申请。'
          : `${scopeLabel}按已保存条件重新找岗，不按列表筛选执行。只投指定岗位，请先勾选。`}</span>}
        actions={<>
          <Button
            type="button"
            variant="outline"
            disabled={sending || !!previewBlock}
            onClick={() => void handleRunAll('scan')}
          >
            <Sparkles className="mr-1.5 h-4 w-4 text-orange-500" />
            {scanLabel}
          </Button>
          {batchNeedsAction ? <Button type="button" aria-describedby="queue-scope"
            onClick={() => document.getElementById('selected-delivery')?.focus()}>
            {hasWaiting && !executing ? '继续最近定向任务' : '查看最近定向任务'}
          </Button> : selectedDrafts.size ? <Button type="button" aria-describedby="queue-scope"
            onClick={() => document.getElementById('selection-actions')?.focus()}>
            查看已选与核对条件 ({selectedDrafts.size})
          </Button> : noAiKey ? <Button type="button" aria-describedby="queue-scope"
            onClick={() => { switchLane('MANUAL'); document.getElementById('selection-actions')?.focus() }}>
            查看无 AI 岗位
          </Button> : <Button type="button" aria-describedby="queue-scope"
            disabled={sending || !!autoBlock} onClick={() => void handleRunAll('deliver')}>
            <Play aria-hidden="true" />按规则重新找岗并{platformAction(platform)}
          </Button>}
          {(executing || (schedStatus === null && lastKnownRunning)) && (
            <Button type="button" variant="destructive" disabled={queueBusy} onClick={() => void handleStopAll()}>
              <Square className="mr-1.5 h-3.5 w-3.5" />
              全部停止
            </Button>
          )}
          <Button type="button" variant="ghost" size="icon" disabled={savingPolicy || queueBusy || delivering} onClick={() => void loadAll(true)} title="刷新" aria-label="刷新岗位和额度">
            <RefreshCw className={`h-4 w-4 ${loading ? 'animate-spin' : ''}`} />
          </Button>
        </>} />

      {/* 账号风控与健康度实时护航条（v2.4.0） */}
      {riskStatus && (
        <div
          className={`flex flex-wrap items-center justify-between gap-3 rounded-xl border px-4 py-3 text-xs ${
            riskStatus.healthLevel === 'alert'
              ? 'border-rose-300 bg-rose-50 text-rose-900 dark:border-rose-900 dark:bg-rose-950/40 dark:text-rose-200'
              : riskStatus.healthLevel === 'caution'
                ? 'border-amber-300 bg-amber-50 text-amber-900 dark:border-amber-900 dark:bg-amber-950/40 dark:text-amber-200'
                : 'border-emerald-300 bg-emerald-50/70 text-emerald-900 dark:border-emerald-900 dark:bg-emerald-950/30 dark:text-emerald-200'
          }`}
        >
          <div className="flex flex-wrap items-center gap-2.5">
            {riskStatus.healthLevel === 'alert' ? (
              <ShieldAlert className="h-4 w-4 shrink-0 text-rose-600" />
            ) : riskStatus.healthLevel === 'caution' ? (
              <AlertTriangle className="h-4 w-4 shrink-0 text-amber-600" />
            ) : (
              <ShieldCheck className="h-4 w-4 shrink-0 text-emerald-600" />
            )}
            <span className="font-semibold">{riskStatus.healthLabel}</span>
            {(riskStatus.activeAlert || !riskStatus.withinActiveHours) && <span>{riskStatus.healthSummary}</span>}
            {(platform === 'all' || platform === 'boss') && <BossCapacity quota={riskStatus} reserve={profile.previewReserve} />}
            <OperationUsage status={schedStatus} />
          </div>
          <div className="flex flex-wrap items-center gap-2">
            {riskStatus.activeAlert && (
              <>
                <Button id="takeover-alert" type="button" size="sm" variant="destructive" disabled={ackBusy || executing || sending} onClick={() => void handleAckAlert()}>
                  {ackBusy ? '处理中…' : '已处理平台提示，解除接管提醒'}
                </Button>
                <span>解除提醒不会自动续投，也不会代替岗位核实。</span>
              </>
            )}
            <Link
              href="/#channels"
              prefetch={false}
              className="rounded-md border bg-background/80 px-2.5 py-1 text-[11px] font-medium text-foreground hover:bg-background"
            >
              全局策略与护号
            </Link>
          </div>
          {(platform === 'all' || platform === 'boss') && profile.maxCardClicksPerHour != null && (
            <label id="reserve" className="flex flex-wrap items-center gap-2">BOSS 预留投递复核
              <select className="min-h-8 rounded-lg border bg-background px-2 text-foreground" value={profile.previewReserve ?? 0}
                disabled={savingPolicy || queueBusy || executing}
                onChange={e => void updateSettings({ previewReserve: Number(e.target.value) })}>
                {Array.from({ length: Math.min(999, profile.maxCardClicksPerHour) + 1 }, (_, value) =>
                  <option key={value} value={value}>{value ? `${value} 次` : '不预留'}</option>)}
              </select>
              {bossBlock(riskStatus, true, profile.previewReserve) && <span>{bossBlock(riskStatus, true, profile.previewReserve)}</span>}
            </label>
          )}
          {bossSkip && <p className="w-full">BOSS 当前受限：{bossSkip}。重新找岗时可跳过该平台；含 BOSS 的已选批次不会部分提交。</p>}
          {bossStatus?.lastRun && <div className="w-full text-foreground"><BossLastRun report={bossStatus.lastRun} /></div>}
        </div>
      )}
      {!riskStatus && !loading && <OperationUsage status={schedStatus} />}
      {!riskStatus && !loading && (platform === 'all' || platform === 'boss') && (
        <div className="space-y-3 rounded-xl border bg-card px-4 py-3">
          <BossCapacity quota={null} />
          <BossLastRun report={bossStatus?.lastRun} />
        </div>
      )}

      {/* 队列运行中实时横幅 */}
      {executing && (
        <div className="flex items-center justify-between gap-3 rounded-xl border border-amber-300 bg-amber-50 px-4 py-3 text-sm text-amber-900 dark:border-amber-800 dark:bg-amber-950/40 dark:text-amber-200">
          <div className="flex items-center gap-2 font-medium">
            <Loader2 className="h-4 w-4 animate-spin" />
            <span>队列执行中：{schedStatus?.activeQueueLabel || (bossBusy ? 'BOSS 任务进行中' : '正在处理已登录平台…')}（自动刷新进度）</span>
          </div>
        </div>
      )}

      {notice && notice.candidateId === undefined && (
        <div role={notice.isError ? 'alert' : 'status'}
          className={`rounded-lg border px-4 py-2.5 text-xs font-medium ${
            notice.isError
              ? 'border-rose-300 bg-rose-50 text-rose-800 dark:border-rose-900 dark:bg-rose-950/40 dark:text-rose-200'
              : 'border-teal-300 bg-teal-50 text-teal-900 dark:border-teal-900 dark:bg-teal-950/40 dark:text-teal-200'
          }`}
        >
          {notice.text}
        </div>
      )}

      {batch && schedStatus && <SelectedDeliveryPanel key={batch.id} batch={batch} status={schedStatus}
        takeover={riskStatus?.activeAlert}
        minimum={minimum} disabled={sending || executing || uncertain || !!reviewing} blockFor={recoveryBlock}
        onVerify={acknowledge} onAction={handleRecovery} refresh={refreshCurrent} />}
      {pending && !pending.batchId && <div role="alert" className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-rose-300 bg-rose-50 px-4 py-3 text-sm text-rose-900 dark:border-rose-800 dark:bg-rose-950/40 dark:text-rose-200">
        <div className="space-y-1">
          <strong>结果待核实 · {PLATFORM_META[pending.platform].label} · {pending.startedAt.replace('T', ' ')}</strong>
          <p>已保留 {pending.candidateIds.length} 个岗位的额度。请对照原平台的沟通或申请记录，系统不会自动重试。</p>
          <p>这是按规则找岗，不是勾选清单。解除暂停不会启动任务；重新找岗时会跳过已核实的岗位编号。</p>
          <div className="flex flex-wrap gap-3">{pending.candidateIds.map(id =>
            <a key={id} className="underline underline-offset-2" href={`/candidates?candidateId=${id}`} target="_blank" rel="noopener noreferrer">核对岗位 #{id}</a>)}</div>
        </div>
        <Button type="button" size="sm" variant="outline" disabled={sending || uncertain} onClick={() => void acknowledge()}>我已逐项核实，解除暂停</Button>
      </div>}
      {schedStatus === null && <p role="status" className="text-sm text-amber-800 dark:text-amber-300">
        暂时无法读取任务进度，正在自动重查。不会重复提交，请勿重新启动。
      </p>}
      {schedStatus && !loading && !pending && !uncertain && !executing && !batchNeedsAction && sharedBlock &&
        <p role="status" className="text-sm text-amber-800 dark:text-amber-300">投递暂停：{sharedBlock}</p>}
      {uncertain && <p role="alert" className="text-sm text-rose-700 dark:text-rose-300">上次请求结果不明。已暂停重复操作，请刷新并核实候选岗位与原平台记录。</p>}
      {schedStatus?.lastSummary && !executing && <p className="text-xs text-muted-foreground [overflow-wrap:anywhere]">上次任务记录（非当前状态）：{schedStatus.lastSummary}</p>}
      <details className="group rounded-xl border bg-card">
        <summary className="cursor-pointer px-4 py-3 text-sm font-medium">
          筛选策略与漏斗分析 <span className="ml-2 text-xs font-normal text-muted-foreground">
            {manualMode ? `本人核对 · 当前筛选 ${loading ? '—' : total} 岗，不设 AI 分数门槛`
              : `门槛 ${minimum ?? '—'} 分 · 达标待投 ${totals?.matchPending ?? '—'} · 已操作 ${totals?.delivered ?? '—'}`}
          </span>
        </summary>
        <div className="space-y-3 px-3 pb-3">
      <Card>
        <CardContent className="grid gap-4 pt-5 md:grid-cols-4">
          <div>
            <div className="text-xs text-muted-foreground">AI 最低匹配门槛</div>
            <div className="mt-1.5 flex items-center gap-2">
              <Button
                type="button"
                size="sm"
                variant="outline"
                disabled={savingPolicy || loading || minimum === null || minimum <= 40}
                onClick={() => minimum !== null && void updateSettings({ minScore: Math.max(40, minimum - 5) })}
              >
                -5
              </Button>
              <span className="min-w-[60px] text-center text-base font-bold text-primary">{minimum ?? '—'} 分</span>
              <Button
                type="button"
                size="sm"
                variant="outline"
                disabled={savingPolicy || loading || minimum === null || minimum >= 95}
                onClick={() => minimum !== null && void updateSettings({ minScore: Math.min(95, minimum + 5) })}
              >
                +5
              </Button>
            </div>
          </div>

          <div>
            <div className="text-xs text-muted-foreground">风控节奏预设</div>
            <div className="mt-1.5 flex flex-wrap gap-1.5">
              {PACE_OPTIONS.map((opt) => (
                <button
                  key={opt.value}
                  type="button"
                  title={opt.desc}
                  disabled={savingPolicy || loading}
                  onClick={() => void updateSettings({ pacePreset: opt.value })}
                  className={`rounded-md border px-2.5 py-1 text-xs font-medium transition ${
                    profile.pacePreset === opt.value
                      ? 'border-primary bg-primary text-primary-foreground'
                      : 'border-border bg-background text-muted-foreground hover:text-foreground'
                  }`}
                >
                  {opt.label}
                </button>
              ))}
            </div>
          </div>

          <div className="flex flex-col justify-center gap-2 text-xs">
            <label className="flex cursor-pointer items-center gap-2">
              <input
                type="checkbox"
                className="h-4 w-4 accent-primary"
                disabled={savingPolicy || loading}
                checked={profile.autoRouteResume}
                onChange={(e) => void updateSettings({ autoRouteResume: e.target.checked })}
              />
              <span>
                多简历智能自动路由（当前 <strong>{profile.versions.length}</strong> 份）
              </span>
            </label>
            <label className="flex cursor-pointer items-center gap-2">
              <input
                type="checkbox"
                className="h-4 w-4 accent-primary"
                disabled={savingPolicy || loading}
                checked={profile.crossPlatformDedup}
                onChange={(e) => void updateSettings({ crossPlatformDedup: e.target.checked })}
              />
              <span>跨平台同公司同类岗自动去重</span>
            </label>
          </div>

          <div className="flex flex-col justify-center rounded-lg bg-muted/50 px-3.5 py-2">
            <div className="flex items-center gap-1.5 text-xs text-muted-foreground">
              <ShieldCheck className="h-3.5 w-3.5 text-primary" />
              今日对外操作额度 · 四平台共用
            </div>
            <div className="mt-1 text-lg font-bold">
              {schedStatus?.todayDeliveredCount ?? '—'} <span className="text-xs font-normal text-muted-foreground">/ {schedStatus?.dailyLimit ?? '—'} 次</span>
            </div>
          </div>
        </CardContent>
      </Card>

      <DeliveryAnalyticsPanel analytics={analytics} minimum={minimum} scopeLabel={scopeLabel} />

        </div>
      </details>
      {/* 筛选 + 批量定向投递栏 */}
      <div className="flex flex-wrap justify-between gap-2 text-sm">
        <a href="/candidates?blind=1" target="_blank" rel="noopener noreferrer" className="font-medium text-primary hover:underline">先盲标，再对照 Jev ↗</a>
        <Link href="/#verify" prefetch={false} className="text-primary hover:underline">回到今天 · 核实操作结果</Link>
      </div>
      <ObservationRadar summary={round} view={view} change={next => {
        changePage()
        setView(next)
        if (next.radar !== view.radar || next.roundId !== view.roundId || next.signal !== view.signal) {
          setLane('ALL')
          setDecision('all')
        }
      }} />
      {target && <div className="flex flex-wrap items-center gap-3 rounded-xl border bg-card p-3 text-sm">
        正在核对候选 #{target} · 先核对岗位，再转入进度记录实际结果。
        <Link href="/#verify" prefetch={false} className="text-primary">回到今天核实</Link>
        <Button size="sm" variant="outline" onClick={() => { changePage(); setTarget(''); window.history.replaceState(null, '', '/candidates') }}>查看全部候选</Button>
      </div>}
      <Card>
        <CardContent className="space-y-3 pt-4">
          {!target && <CandidateLanes lane={lane} prefs={prefs ?? emptyPreferences} onLane={switchLane} edit={() => setEditingPrefs(true)} />}
          <div className="flex flex-wrap items-center justify-between gap-3">
            <div className="flex flex-wrap items-center gap-1.5 text-xs">
              {(['all', 'boss', 'liepin', '51job', 'zhilian'] as PlatformFilter[]).map((pk) => (
                <button
                  key={pk}
                  type="button"
                  aria-pressed={platform === pk}
                  onClick={() => { if (pk !== platform) { changePage(); setPlatform(pk); if (decision === 'SKIP_CLOSED') setDecision('all') } }}
                  className={`rounded-md border px-2.5 py-1 transition ${
                    platform === pk
                      ? 'border-primary bg-primary/10 font-semibold text-primary'
                      : 'border-border text-muted-foreground hover:text-foreground'
                  }`}
                >
                  {pk === 'all' ? '全部平台' : PLATFORM_META[pk]?.label}
                </button>
              ))}
              {!manualMode && <select aria-label="筛选评分状态" value={decision} className="h-8 rounded-lg border bg-background px-2 text-xs"
                onChange={e => {
                  const next = e.target.value as DecisionFilter
                  changePage()
                  setLane('ALL')
                  setDecision(next)
                  if (next === 'UNSCORED' || next === 'SKIP_CLOSED') setMinScoreFilter(0)
                }}>
                <option value="all">全部评分状态</option>
                <option value="PENDING">达标待投</option>
                <option value="DELIVERED">已操作记录</option>
                <option value="UNSCORED">未评分待核实</option>
                <option value="INTERCEPTED">已拦截</option>
                {(platform === 'all' || platform === 'boss') && <option value="SKIP_CLOSED">岗位已关闭</option>}
              </select>}
            </div>

            <div className="flex min-w-0 flex-wrap items-center gap-2">
              <div className="relative max-w-full">
                <Search className="pointer-events-none absolute left-2.5 top-2 h-3.5 w-3.5 text-muted-foreground" />
                <Input
                  aria-label="搜索公司、岗位、城市或关键词"
                  value={queryText}
                  onChange={(e) => { changePage(); setQueryText(e.target.value) }}
                  placeholder="搜公司 / 岗位 / 城市 / 关键词"
                  className="h-8 w-52 pl-8 text-xs"
                />
              </div>
              {!manualMode && <select
                aria-label="最低匹配分"
                value={minScoreFilter}
                disabled={decision === 'UNSCORED' || decision === 'SKIP_CLOSED'}
                onChange={(e) => { changePage(); setMinScoreFilter(Number(e.target.value)) }}
                className="h-8 rounded-md border bg-background px-2 text-xs"
              >
                <option value={0}>不限分数</option>
                <option value={60}>≥ 60 分</option>
                <option value={70}>≥ 70 分</option>
                <option value={80}>≥ 80 分</option>
                <option value={85}>≥ 85 分</option>
              </select>}
              <label className="flex cursor-pointer items-center gap-1 rounded-md border px-2 py-1 text-xs">
                <input
                  type="checkbox"
                  className="h-3.5 w-3.5 accent-primary"
                  checked={onlyDoubleRest}
                  onChange={(e) => { changePage(); setOnlyDoubleRest(e.target.checked) }}
                />
                <span>仅看双休</span>
              </label>
              <label className="flex cursor-pointer items-center gap-1 rounded-md border px-2 py-1 text-xs">
                <input
                  type="checkbox"
                  className="h-3.5 w-3.5 accent-primary"
                  checked={hideRedFlags}
                  onChange={(e) => { changePage(); setHideRedFlags(e.target.checked) }}
                />
                <span>隐藏红旗风险</span>
              </label>
              <label className="flex cursor-pointer items-center gap-1 rounded-md border px-2 py-1 text-xs">
                <input
                  type="checkbox"
                  className="h-3.5 w-3.5 accent-primary"
                  checked={groupByCompany}
                  onChange={(e) => setGroupByCompany(e.target.checked)}
                />
                <span>按公司聚类</span>
              </label>
            </div>
          </div>

          <div id="selection-actions" tabIndex={-1} className="flex scroll-mt-8 flex-wrap items-center justify-between gap-2 border-t pt-3 focus-visible:outline-primary">
            <div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
              <span>共 <strong>{total}</strong> 条 · 本页 {visibleCandidates.length} 条 · 可选 {deliverableItems.length} 条 · 已选 {selectedDrafts.size} 条</span>
              <span className="hidden items-center gap-1 rounded-full border border-border/70 bg-muted/40 px-2 py-0.5 text-[11px] lg:inline-flex" title="焦点不在输入框时可用键盘极速审岗">
                <Keyboard className="size-3 text-primary" aria-hidden />
                J/K 切岗 · E 企业风险 · Y 勾选 · B {manualMode || noAiKey ? '手写开场白' : '诊断'}
              </span>
            </div>
            <div className="flex items-center gap-2 text-xs">
              <Button type="button" size="sm" variant="outline" disabled={page <= 1 || loading} onClick={() => changePage(page - 1)}>上一页</Button>
              <span aria-live="polite">第 {page} / {pageCount} 页</span>
              <Button type="button" size="sm" variant="outline" disabled={page >= pageCount || loading} onClick={() => changePage(page + 1)}>下一页</Button>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <Button type="button" size="sm" variant="outline" disabled={delivering || loading || savingPolicy || incomplete || !deliverableItems.length} onClick={selectAllPendingMatched}>
                {manualMode ? '全选本页可核对岗位' : `全选本页达标待投 (≥${minimum ?? '—'}分)`}
              </Button>
              {selectedDrafts.size > 0 && (
                <Button type="button" size="sm" variant="ghost" disabled={delivering} onClick={() => setSelectedDrafts(new Map())}>
                  取消勾选
                </Button>
              )}
              <Button
                type="button"
                size="sm"
                disabled={!canDeliver}
                aria-describedby={blockedDraft ? 'selected-draft-warning' : undefined}
                onClick={() => setReviewing(selection)}
              >
                <Send className="mr-1.5 h-3.5 w-3.5" />
                核对已选岗位 · {selection.length ? selectedAction(selection.map(item => item.platform)) : platformAction(platform)} ({selectedDrafts.size})
              </Button>
              <Button type="button" size="sm" variant="outline" onClick={handleExportCsv}>
                <Download className="mr-1 h-3.5 w-3.5" />
                导出本页 CSV
              </Button>
              {total > PAGE_SIZE && (
                <Button type="button" size="sm" variant="outline" disabled={exportAllBusy || loading} onClick={() => void handleExportAllCsv()}>
                  {exportAllBusy ? <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" /> : <Download className="mr-1 h-3.5 w-3.5" />}
                  导出全部 CSV
                </Button>
              )}
              <Button type="button" size="sm" variant="outline" onClick={handleExportMarkdown}>
                <FileText className="mr-1 h-3.5 w-3.5" />
                导出本页 MD
              </Button>
              {lane !== 'EXCLUDED' && <Button type="button" size="sm" variant="ghost" disabled={cannotClear || clearBlocked}
                title={clearBlocked ? '请先处理余项或结束本批，再清空候选记录' : undefined} onClick={() => void handleClearPool()}>
                <Trash2 className="mr-1 h-3.5 w-3.5" />
                清空当前池
              </Button>}
            </div>
          </div>
          {!loading && !manualMode && minimum === null && <p role="status" className="text-xs">未能核实当前门槛，定向操作已暂停，请刷新。</p>}
          {!loading && incomplete && <p role="status" className="text-xs text-amber-800 dark:text-amber-300">
            {manualMode ? '所选岗位已变化或材料不可用。' : '所选岗位已移除、未达当前门槛或材料不可用。'}本批未启动，请取消勾选后重新核对。
          </p>}
          {selectionBlock && !uncertain && <p role="status" className="text-xs font-medium text-amber-800 dark:text-amber-300">
            {executing ? '暂不能提交' : '本批未启动'}：{selectionBlock}。{!sharedSelectionBlock && '可取消勾选 BOSS 后处理其他平台。'}
          </p>}
          {blockedDraft && <div id="selected-draft-warning" role="status"
            className="mt-3 flex flex-wrap items-center gap-2 text-xs text-amber-800 dark:text-amber-300">
            <span className="min-w-0 [overflow-wrap:anywhere]">「{blockedDraft.companyName} · {blockedDraft.jobName}」{draftIssue(blockedDraft)}。请先处理或取消勾选，本批尚未投递。</span>
            <Button type="button" size="sm" variant="outline" onClick={() => {
              setExpandedId(blockedDraft.id)
              requestAnimationFrame(() => document.getElementById(`greeting-${blockedDraft.id}`)?.focus())
            }}>查看开场白</Button>
          </div>}
        </CardContent>
      </Card>

      {/* 候选岗位列表 */}
      {loadFailed ? (
        <div role="alert" className="rounded-lg border p-5 text-sm">
          暂时无法读取候选岗位，请确认本地服务和访问授权。
          <Button type="button" variant="outline" size="sm" onClick={() => refreshCurrent()}>重新加载</Button>
          {view.roundId && <Button type="button" variant="outline" size="sm"
            onClick={() => { changePage(); setView({ ...view, roundId: '' }); setNotice(null) }}>查看最近一轮</Button>}
        </div>
      ) : loading && !visibleCandidates.length ? (
        <p role="status" className="py-6 text-center text-sm text-muted-foreground">正在筛选岗位…</p>
      ) : visibleCandidates.length === 0 ? (
        <Card>
          <CardContent className="py-12 text-center text-sm text-muted-foreground">
            {manualMode ? '暂时没有待本人核对的无 AI 岗位。可先抓岗预览，或调整平台、城市和福利条件。'
              : lane === 'READY' ? '暂时没有可勾选的岗位。可调整筛选条件，或查看无 AI 岗位。' : '没有符合当前条件的岗位。可调整状态、城市、分数或福利筛选后再试。'}
            {lane === 'READY' && <div className="mt-3"><Button size="sm" onClick={() => switchLane('MANUAL')}>去核对无 AI 岗位</Button></div>}
            {!target && lane !== 'ALL' && <div className="mt-3"><Button variant="outline" size="sm" onClick={() => switchLane('ALL')}>查看全部记录</Button></div>}
          </CardContent>
        </Card>
      ) : (
        <div className="space-y-3">
          {(() => {
            const renderCard = (item: CandidateItem, index: number) => {
            const pMeta = PLATFORM_META[item.platform] || { label: item.platform, cls: 'bg-muted text-foreground' }
            const dMeta = DECISION_META[item.decision] || { label: unscoredLabels[item.decision] || item.decision, cls: 'bg-muted text-muted-foreground' }
            const canSelect = canReviewCandidate(item, minimum, manualMode)
            const canRetry = canRetryCandidate(item, minimum)
            const retryIssue = canRetry ? retryBlock(item) : ''
            const localDraft = manualMode || noAiKey || isManualReviewCandidate(item)
            const issue = matchIssue(item, minimum)
            const checked = selectedDrafts.has(item.id)
            const expanded = expandedId === item.id
            const isKeyboardActive = index === activeIndex
            const edit = greetingDrafts[item.id]
            const saved = item.greetingDraft ?? ''
            const draftVal = edit?.text ?? saved
            const conflict = edit && edit.original !== saved
            const draftBusy = insightBusyId === item.id || savingGreetingId === item.id || (delivering && checked)
            const excess = draftVal.length - GREETING_LIMIT
            const choice = item.care && item.delivered === 0 && !item.deliveryTrace && !item.radar?.actionPending
              ? { id: item.id, revision: item.care.revision, name: `${item.companyName} · ${item.jobName}` } : null
            const excluded = !!item.care?.excluded

            return (
              <Card
                key={item.id}
                id={`candidate-card-${item.id}`}
                className={checked ? 'border-primary ring-1 ring-primary/30' : isKeyboardActive ? 'border-primary/70 ring-2 ring-primary/25' : ''}
              >
                <CardContent className="min-w-0 p-3.5 text-xs sm:p-5">
                  <CandidateDecision item={item} minimum={minimum} selectable={canSelect} platform={pMeta}
                    sourceLabel={issue || dMeta.label} commuteMax={lane === 'EXCLUDED' ? null : prefs?.commuteMax ?? null}
                    editCare={() => setConditionTarget(item)}
                    openCompany={() => setDossierTarget({ companyName: item.companyName, candidateId: item.id })}
                    checkbox={canRetry ? <Button type="button" size="sm" variant="outline" disabled={sending || !!retryIssue}
                      aria-describedby={retryIssue ? `retry-block-${item.id}` : undefined}
                      onClick={() => setReviewing([item])}>单独核对</Button> : canSelect && <label className="flex min-h-9 min-w-9 shrink-0 cursor-pointer items-center justify-center gap-2 rounded-xl border px-2 py-1.5 text-xs font-medium hover:border-primary/50 has-checked:border-primary/40 has-checked:bg-primary/10 has-checked:text-primary sm:px-3">
                      <input type="checkbox" aria-label={`选择 ${item.companyName} · ${item.jobName}`}
                        disabled={delivering || loading || savingPolicy || choiceBusy !== null}
                        checked={checked} className="size-4 cursor-pointer accent-primary"
                        onChange={() => setSelectedDrafts(prev => {
                          const next = new Map(prev)
                          if (next.has(item.id)) next.delete(item.id)
                          else next.set(item.id, item)
                          return next
                        })} />
                      <span className="hidden sm:inline">{checked ? '已选' : '勾选'}</span>
                    </label>}>
                    {!manualMode && !isManualReviewCandidate(item) && minimum !== null && <JevReview key={`${item.id}:${item.updatedAt ?? ''}`} item={item} threshold={minimum} />}
                    <div className="flex flex-wrap items-center gap-2 border-t pt-2">
                      {candidateLink(item) && <a href={candidateLink(item)} target="_blank" rel="noreferrer"
                        className="inline-flex h-8 items-center gap-1 rounded-lg px-2 text-primary hover:bg-primary/5">
                        原JD <ExternalLink className="size-3" />
                      </a>}
                      {item.delivered === 0 && item.decision !== 'SKIP_BLACKLIST' && (
                        <Button type="button" size="sm" variant="ghost" className="text-destructive"
                          onClick={() => void handleBlacklistCompany(item.companyName)}>
                          <Ban className="mr-1 size-3.5" />拉黑公司
                        </Button>
                      )}
                    </div>
                  </CandidateDecision>
                  {retryIssue && <p id={`retry-block-${item.id}`} className="mt-2 text-xs text-amber-800 dark:text-amber-300">{retryIssue}</p>}

                  <div className="mt-1.5 flex flex-wrap items-center gap-1.5 border-t border-border/70 pt-3">
                    <Link href={`/assistant?candidateId=${item.id}`} prefetch={false}
                      className="inline-flex h-8 items-center gap-1.5 rounded-lg bg-primary/10 px-2.5 text-xs font-medium text-primary hover:bg-primary/15"
                      title="带入该岗位至 AI 改简历 / 模拟面试">
                      <Sparkles className="size-3.5" />改简历/面试
                    </Link>
                    <Button type="button" size="sm" variant="ghost"
                      disabled={insightBusyId !== null || savingGreetingId !== null || choiceBusy !== null}
                      aria-expanded={expanded} onClick={() => setExpandedId(expanded ? null : item.id)}>
                      {insightBusyId === item.id ? <Loader2 className="mr-1 size-3.5 animate-spin" /> : <FileText className="mr-1 size-3.5 text-primary" />}
                      {localDraft ? (expanded ? '收起话术' : '手写开场白') : expanded ? '收起诊断' : 'AI 诊断与话术'}
                    </Button>
                    <Button type="button" size="sm" variant="ghost" onClick={() => handleAddToPipeline(item)}
                      disabled={(excluded || isClosedCandidate(item)) && item.delivered !== 1} title="一键写入本地求职进度看板">
                      <BookmarkPlus className="mr-1 size-3.5 text-primary" />转入进度
                    </Button>
                    {handoff?.candidateId === item.id && (
                      <a href={`/${workspaceJobHash(handoff.jobId)}`} className="px-2 font-medium text-primary underline underline-offset-4">
                        查看进度
                      </a>
                    )}
                    {choice && item.care && (item.care.canExclude || excluded
                      ? <Button type="button" size="sm" className="ml-auto" variant={excluded ? 'default' : 'outline'}
                          title={excluded ? '解除本机排除，不会立即投递' : '只跳过这一个岗位，重抓不再记录。可在已归档中恢复。'}
                          disabled={choiceDisabled}
                          onClick={() => void changeExclusion(choice, !excluded)}>
                          {choiceBusy === item.id ? <Loader2 className="mr-1 size-3.5 animate-spin" /> :
                            excluded ? <RotateCcw className="mr-1 size-3.5" /> : <CircleMinus className="mr-1 size-3.5" />}
                          {excluded ? '恢复此岗' : '不投此岗'}
                        </Button>
                      : item.care.canExclude === false && !item.care.archived && !isClosedCandidate(item) &&
                        <Button type="button" size="sm" variant="outline" className="ml-auto"
                          title={item.care.stale ? '长期未观察，重新采集后再判断是否排除' : '无法核对稳定的岗位编号，归档后仍可能再次采集'}
                          onClick={() => setConditionTarget(item)}>
                          仅可普通归档
                        </Button>)}
                  </div>
                  {/* 展开的 AI 深度诊断与可编辑定制开场白 */}
                  {expanded && (
                    <div className="mt-3 space-y-3 rounded-lg border bg-muted/30 p-3.5 [overflow-wrap:anywhere]">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="font-semibold text-foreground">开场白草稿{item.platform === 'boss' && '（BOSS 定向投递将优先使用）'}</span>
                        {!localDraft && <Button
                          type="button"
                          size="sm"
                          variant="ghost"
                          disabled={insightBusyId !== null || savingGreetingId !== null || delivering || conflict}
                          onClick={() => void handleGenerateInsights(item)}
                        >
                          <RefreshCw className={`mr-1 h-3 w-3 ${insightBusyId === item.id ? 'animate-spin' : ''}`} />
                          {insightBusyId === item.id ? '生成中…' : item.missingSkills || item.interviewTips ? '重新生成 AI 诊断' : '生成 AI 诊断'}
                        </Button>}
                      </div>
                      <p className="text-muted-foreground">{localDraft
                        ? item.platform === 'boss' ? '留空会使用 BOSS 默认问候语。保存后，核对单会显示实际使用的文字和附件。' : '仅作本机备忘，不会把这段文字发到平台。'
                        : '生成诊断会将岗位信息和简历摘要交给所选模型。核对版包含工作、项目和教育经历，不读取姓名、电话、邮箱字段。请自行检查正文中的联系方式。'}</p>
                      {conflict && <div className="space-y-1 rounded-md border border-amber-500/60 bg-background p-3">
                        <p className="font-medium">已保存稿在别处发生变化。下方保留了你的编辑，请先核对或复制。</p>
                        <p className="whitespace-pre-wrap">{saved || '（已保存稿为空）'}</p>
                      </div>}
                      <textarea
                        id={`greeting-${item.id}`}
                        rows={3}
                        aria-label="编辑开场白"
                        aria-describedby={`draft-limit-${item.id}`}
                        aria-invalid={excess > 0}
                        disabled={draftBusy}
                        value={draftVal}
                        onChange={(e) => {
                          const text = e.target.value
                          if (notice?.candidateId === item.id) setNotice(null)
                          if (text === saved && !conflict) clearEdit(item.id)
                          else keepEdit(item, text)
                        }}
                        placeholder={localDraft ? '直接编写开场白…' : '直接编写开场白，或点击上方按钮生成 AI 诊断…'}
                        className="w-full rounded-md border bg-background p-2.5 text-xs leading-relaxed focus:outline-none focus:ring-2 focus:ring-primary/40"
                      />
                      <div className="flex flex-wrap items-center gap-2">
                        <Button
                          type="button"
                          size="sm"
                          disabled={excess > 0 || savingGreetingId !== null || insightBusyId !== null || delivering || conflict}
                          onClick={() => void handleSaveGreeting(item, draftVal)}
                        >
                          <Save className="mr-1 h-3.5 w-3.5" />
                          {savingGreetingId === item.id ? '保存中…' : '保存话术'}
                        </Button>
                        <Button type="button" size="sm" variant="outline" onClick={() => void handleCopyText(item.id, draftVal)}>
                          <Copy className="mr-1 h-3.5 w-3.5" />
                          复制话术
                        </Button>
                        {edit && <Button type="button" size="sm" variant="ghost" disabled={draftBusy || loading} onClick={() => {
                          if (!window.confirm('放弃当前编辑，改用候选池中已保存的开场白？')) return
                          acceptSavedDraft(item)
                          setNotice(null)
                        }}>改用已保存稿</Button>}
                        {conflict && <Button type="button" size="sm" variant="outline" disabled={draftBusy || loading} onClick={() => {
                          setGreetingDrafts(prev => ({ ...prev, [item.id]: { text: draftVal, original: saved } }))
                          showNotice('已保留你的编辑。核对后点「保存话术」才会替换已保存稿。', false, item.id)
                        }}>已核对，保留我的编辑</Button>}
                        <span id={`draft-limit-${item.id}`} className={excess > 0 ? 'text-destructive' : 'ml-auto text-muted-foreground'}>
                          {excess > 0 ? `已超出 ${excess} 个字符，请精简后保存（上限 ${GREETING_LIMIT}）。` : `${draftVal.length} / ${GREETING_LIMIT}`}
                        </span>
                      </div>
                      {notice?.candidateId === item.id && <p role={notice.isError ? 'alert' : 'status'}
                        className={notice.isError ? 'text-destructive' : 'text-teal-700 dark:text-teal-400'}>{notice.text}</p>}

                      <div className="grid gap-3 md:grid-cols-2">
                        <div className="rounded-md border bg-background p-2.5">
                          <div className="font-semibold text-amber-700 dark:text-amber-400">JD 差距与缺失项提示</div>
                          <p className="mt-1 whitespace-pre-line text-muted-foreground leading-relaxed">
                            {item.missingSkills || '尚未生成'}
                          </p>
                        </div>
                        <div className="rounded-md border bg-background p-2.5">
                          <div className="font-semibold text-teal-700 dark:text-teal-400">高频面试追问与切入点</div>
                          <p className="mt-1 whitespace-pre-line text-muted-foreground leading-relaxed">
                            {item.interviewTips || '尚未生成'}
                          </p>
                        </div>
                      </div>
                    </div>
                  )}
                </CardContent>
              </Card>
            )
            }

            if (!groupByCompany) {
              return visibleCandidates.map((item, idx) => renderCard(item, idx))
            }

            const grouped = new Map<string, Array<{ item: CandidateItem; idx: number }>>()
            visibleCandidates.forEach((item, idx) => {
              const key = item.companyName?.trim() || '未知公司'
              const list = grouped.get(key) ?? []
              list.push({ item, idx })
              grouped.set(key, list)
            })
            return Array.from(grouped.entries()).map(([company, entries]) => {
              const firstBrief = entries[0]?.item.companyBrief
              return (
                <details key={company} open className="rounded-xl border border-border bg-card/60 p-3">
                  <summary className="flex cursor-pointer flex-wrap items-center justify-between gap-2 text-sm font-semibold">
                    <span className="flex flex-wrap items-center gap-2">
                      <Building2 className="size-4 text-primary" aria-hidden />
                      <span>{company}</span>
                      <span className="rounded-full bg-muted px-2 py-0.5 text-xs font-normal text-muted-foreground">{entries.length} 个岗位</span>
                      {firstBrief && (firstBrief.industry || firstBrief.scale) && (
                        <span className="text-xs font-normal text-muted-foreground">
                          {[firstBrief.industry, firstBrief.scale, firstBrief.financingStage].filter(Boolean).join(' · ')}
                        </span>
                      )}
                    </span>
                    <button
                      type="button"
                      onClick={(e) => { e.preventDefault(); setDossierTarget({ companyName: company, candidateId: entries[0]?.item.id }) }}
                      className="rounded-md border border-primary/30 bg-primary/10 px-2.5 py-1 text-xs font-medium text-primary hover:bg-primary/20"
                    >
                      查看企业档案与风险
                    </button>
                  </summary>
                  <div className="mt-3 space-y-3">
                    {entries.map(({ item, idx }) => renderCard(item, idx))}
                  </div>
                </details>
              )
            })
          })()}
        </div>
      )}
      {dossierTarget && (
        <CompanyDossierDrawer
          companyName={dossierTarget.companyName}
          candidateId={dossierTarget.candidateId}
          onClose={() => setDossierTarget(null)}
          onUpdated={refreshCurrent}
        />
      )}
    </div>
  )
}
