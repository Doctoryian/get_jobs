'use client'

import { Suspense, useCallback, useEffect, useMemo, useRef, useState } from 'react'
import Link from 'next/link'
import { useSearchParams } from 'next/navigation'
import {
  AlertTriangle,
  Ban,
  BarChart3,
  BookmarkPlus,
  Building2,
  ChevronDown,
  ChevronUp,
  Copy,
  Download,
  ExternalLink,
  FileText,
  Keyboard,
  Layers,
  Loader2,
  Play,
  RefreshCw,
  Save,
  Search,
  Send,
  ShieldAlert,
  ShieldCheck,
  Sparkles,
  Square,
  Trash2,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardDescription, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { API_BASE } from '@/lib/api'
import { deliveryBlock, isDeliveryStatus, postTask, type DeliveryStatus } from '@/lib/delivery-status'
import { BossCapacity, BossLastRun, BossSignals, bossBlock, type BossQuota, type BossReport } from '@/app/components/BossStatus'
import CompanyDossierDrawer, { companyStanceLabel } from '@/app/components/CompanyDossierDrawer'
import DeliveryReviewDialog from '@/app/components/DeliveryReviewDialog'
import PageHeader from '@/app/components/PageHeader'
import JevReview from './JevReview'
import BlindComparison from './BlindComparison'
import { initialView, ObservationDetail, ObservationRadar, type RoundSummary } from './ObservationRadar'
import {
  actionLabel, candidateLink, canReviewCandidate, currentMinimum, deliveryRequest, isClosedCandidate, jdLabel,
  matchIssue, sameSelection, scoreLabel, transferCandidate, unscoredLabels, type CandidateItem,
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

interface AnalyticsData {
  totals: {
    total: number
    matched: number
    scoreCount: number
    matchPending: number
    delivered: number
    skipOutsourcing: number
    skipBlacklist: number
    skipDuplicate: number
    skipAi: number
    unscored: number
    intercepted: number
    avgMatchScore: number
    hitRate: number
  }
  byPlatform: Array<{
    platform: string
    scoreCount: number
    label: string
    total: number
    matched: number
    pending: number
    delivered: number
    intercepted: number
    hitRate: number
  }>
  byKeyword: Array<{
    keyword: string
    scoreCount: number
    total: number
    matched: number
    delivered: number
    intercepted: number
    avgScore: number
    hitRate: number
  }>
}

interface ProfileData {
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

function splitTags(raw?: string): string[] {
  if (!raw) return []
  return raw
    .split(/[,，]/)
    .map((s) => s.trim())
    .filter(Boolean)
}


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
  const [minScoreFilter, setMinScoreFilter] = useState<number>(0)
  const [queryText, setQueryText] = useState('')
  const [onlyDoubleRest, setOnlyDoubleRest] = useState(false)
  const [hideRedFlags, setHideRedFlags] = useState(false)
  const [showFunnelTables, setShowFunnelTables] = useState(true)

  const [candidates, setCandidates] = useState<CandidateItem[]>([])
  const [analytics, setAnalytics] = useState<AnalyticsData | null>(null)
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
  const [schedStatus, setSchedStatus] = useState<DeliveryStatus | null>(null)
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
  const [notice, setNotice] = useState<{ text: string; isError: boolean; candidateId?: number } | null>(null)

  const showNotice = useCallback((text: string, isError = false, candidateId?: number) => {
    setNotice({ text, isError, candidateId })
  }, [])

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

  const loadAll = useCallback(async function refresh(manual = false) {
    // 保存结束后由下方 effect 按最新筛选重读，期间不让焦点或轮询带回旧门槛。
    if (savingPolicy) return
    currentRequest.current?.abort()
    const controller = new AbortController()
    currentRequest.current = controller
    const revision = draftRevision.current
    const { signal } = controller
    setLoading(true)
    try {
      const params = new URLSearchParams({ platform, page: String(page), size: String(PAGE_SIZE), review: 'true' })
      if (view.radar !== 'ALL') params.set('radar', view.radar)
      if (target) params.set('candidateId', target)
      if (view.roundId) params.set('roundId', view.roundId)
      if (view.sort !== 'SCORE') params.set('sort', view.sort)
      if (view.signal !== 'ALL') params.set('signal', view.signal)
      if (decision !== 'all') params.set('decision', decision)
      if (minScoreFilter > 0) params.set('minScore', String(minScoreFilter))
      if (queryText.trim()) params.set('q', queryText.trim())
      if (onlyDoubleRest) params.set('onlyDoubleRest', 'true')
      if (hideRedFlags) params.set('hideRedFlags', 'true')

      const read = async (path: string) => {
        const response = await fetch(`${API_BASE}/api/${path}`, { cache: 'no-store', signal })
        if (response.status === 409 && view.roundId && path.startsWith('match/candidates?')) throw new Error('ROUND_EXPIRED')
        return response.ok ? response.json() : null
      }
      const [pool, stats, preferences, schedule, risk, boss] = await Promise.all([
        read(`match/candidates?${params}`), read(`match/analytics?platform=${platform}`),
        read('match/profile'), read('match/schedule').catch(() => null), read('risk/status').catch(() => null),
        platform === 'boss' || platform === 'all' ? read('boss/status') : null,
      ])
      if (signal.aborted) return
      // 保存期间发出的旧列表不能覆盖刚写入的草稿。
      if (revision !== draftRevision.current) return void refresh(manual)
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
      const current = schedule?.success === true && isDeliveryStatus(schedule.data) ? schedule.data : null
      setSchedStatus(current)
      if (manual && current) {
        setUncertain(false)
        setNotice(previous => previous?.candidateId === undefined ? null : previous)
      }
      setRiskStatus(risk?.data ?? null)
      setBossStatus(boss)
    } catch (failure) {
      if (signal.aborted) return
      setMinimum(null)
      setSelectedDrafts(new Map())
      setCandidates([])
      setTotal(0)
      setRound(null)
      setLoadFailed(true)
      setSchedStatus(null)
      if (failure instanceof Error && failure.message === 'ROUND_EXPIRED') {
        showNotice('所选轮次已过期或不存在。请点「查看最近一轮」重新核对。', true)
      }
    } finally {
      if (!signal.aborted) setLoading(false)
    }
  }, [platform, decision, minScoreFilter, queryText, onlyDoubleRest, hideRedFlags, page, savingPolicy, view, target, showNotice])

  useEffect(() => {
    void loadAll()
    return () => currentRequest.current?.abort()
  }, [loadAll])

  // 队列运行时每 5 秒自动刷新进度与新抓到的候选岗
  useEffect(() => {
    const refresh = () => void loadAll()
    const t = schedStatus?.busy || bossStatus?.isRunning ? setInterval(refresh, 5000) : undefined
    const next = Math.min(...[riskStatus?.cardRetryAt, riskStatus?.deliveryRetryAt].filter((v): v is number => !!v && v > Date.now()))
    const retry = !t && Number.isFinite(next) ? setTimeout(refresh, next - Date.now() + 500) : undefined
    window.addEventListener('focus', refresh)
    return () => { clearInterval(t); clearTimeout(retry); window.removeEventListener('focus', refresh) }
  }, [schedStatus?.busy, bossStatus?.isRunning, riskStatus, loadAll])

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
  const requestBlock = uncertain ? '上次请求结果不明，请先刷新岗位和额度并核实记录' :
    executing ? '已有任务在运行，请等待退出' : riskStatus?.activeAlert ? '请先处理人工接管提醒' : ''
  const sharedBlock = requestBlock || deliveryBlock(schedStatus)
  const previewBlock = requestBlock || deliveryBlock(schedStatus, 0) ||
    (platform === 'boss' ? bossBlock(riskStatus, true, profile.previewReserve) : '')
  const autoBlock = sharedBlock || (platform === 'boss' ? bossBlock(riskStatus) : '')
  const sending = queueBusy || delivering || savingPolicy || loading
  const cannotClear = sending || executing || uncertain || !schedStatus || !!pending

  const handleRunAll = async (mode: 'scan' | 'deliver') => {
    if (sending || (mode === 'scan' ? previewBlock : autoBlock)) return
    if (mode === 'deliver' && !window.confirm(
      `确定启动自动投递？\n范围：${targets.map(p => PLATFORM_META[p].label).join('、')}。本轮当前最多可操作 ${schedStatus?.deliverySlots} 个岗位。\n按已保存的条件重新找岗并联系招聘方，不按下方筛选或勾选执行。\n只想投所选岗位，请取消并使用「定向投递」。`
    )) return
    setQueueBusy(true)
    const reply = await postTask(`${API_BASE}/api/match/run-all`, mode === 'scan' ? '预览' : '投递',
      { mode, platforms: targets, maxPerKeyword: 20, confirmed: mode === 'deliver' })
    setUncertain(reply.kind === 'unknown')
    showNotice(reply.text, reply.kind !== 'accepted')
    setQueueBusy(false)
    void loadAll()
  }

  const handleStopAll = async () => {
    if (queueBusy) return
    setQueueBusy(true)
    const reply = await postTask(`${API_BASE}/api/match/run-all/stop`, '停止')
    if (reply.kind === 'unknown') setUncertain(true)
    showNotice(reply.kind === 'accepted' ? '已请求停止，请等待当前操作退出。' : reply.text, reply.kind !== 'accepted')
    setQueueBusy(false)
    void loadAll()
  }

  const acknowledge = async () => {
    if (!pending || sending || uncertain || !window.confirm(`已在${PLATFORM_META[pending.platform].label}逐项核实这 ${pending.candidateIds.length} 个岗位？\n只解除本次暂停，不退还已用额度，不标记为成功，也不会重试。已开启的定时规则将在后续时段继续生效。`)) return
    setQueueBusy(true)
    const reply = await postTask(`${API_BASE}/api/match/ack-delivery`, '解除暂停', { id: pending.id, reviewed: true })
    setUncertain(reply.kind === 'unknown')
    showNotice(reply.text, reply.kind !== 'accepted')
    setQueueBusy(false)
    void loadAll()
  }

  const visibleCandidates = candidates
  const deliverableItems = useMemo(() => candidates.filter(item => canReviewCandidate(item, minimum)), [candidates, minimum])

  useEffect(() => {
    function onKeyDown(event: KeyboardEvent) {
      if (event.ctrlKey || event.metaKey || event.altKey || dossierTarget || reviewing) return
      const el = event.target as HTMLElement | null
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
        } else if (key === 'y' && canReviewCandidate(current, minimum) && !delivering && !loading && !savingPolicy) {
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
  }, [visibleCandidates, activeIndex, dossierTarget, reviewing, minimum, delivering, loading, savingPolicy])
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
  const selectionBlock = selectedDrafts.size ? sharedSelectionBlock ||
    (selection.some(item => item.platform === 'boss') ? bossBlock(riskStatus) : '') : ''
  const canDeliver = selectedDrafts.size > 0 && !incomplete && !blockedDraft && !selectionBlock && !sending
  const canConfirm = canDeliver && reviewing?.length === selection.length &&
    reviewing.every(item => sameSelection(item, selectedDrafts.get(item.id)))

  const handleAckAlert = async () => {
    setAckBusy(true)
    try {
      const res = await fetch(`${API_BASE}/api/risk/ack-alert`, { method: 'POST' })
      const json = await res.json()
      if (res.ok && json?.success) {
        if (json.data) setRiskStatus(json.data)
        showNotice('已解除人工接管告警，投递前仍会核对额度和待核实记录。')
        void loadAll()
      } else {
        showNotice('未能解除人工接管告警，请先刷新核实。', true)
      }
    } catch {
      showNotice('解除告警失败，请检查本地服务连接。', true)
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

  const handleExportCsv = () => {
    if (visibleCandidates.length === 0) {
      showNotice('当前列表为空，无法导出。', true)
      return
    }
    const headers = ['分数', '平台', '状态', '公司', '岗位', '薪资', '城市', '福利标签', '风险标签', '匹配亮点', '风险/拦截原因', '命中简历', '岗位链接']
    const rows = visibleCandidates.map((c) => [
      scoreLabel(c),
      PLATFORM_META[c.platform]?.label || c.platform,
      exportStatus(c, minimum),
      c.companyName,
      c.jobName,
      c.salary || '',
      c.location || '',
      c.benefitTags || '',
      c.redFlagTags || '',
      c.matchedEvidence || '',
      c.riskReason || '',
      c.delivered === 1 ? (c.deliveryTrace?.resumeLabel || '未记录') : (c.resumeLabel || ''),
      candidateLink(c),
    ].map(spreadsheetText))
    exportCsvFile(`GetJob-候选岗位-${localDateKey()}.csv`, headers, rows)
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
      const pagesToFetch = Math.min(20, Math.ceil(total / batchSize))
      for (let p = 1; p <= pagesToFetch; p++) {
        const params = new URLSearchParams({ platform, page: String(p), size: String(batchSize) })
        if (view.radar !== 'ALL') params.set('radar', view.radar)
        if (target) params.set('candidateId', target)
        if (view.roundId) params.set('roundId', view.roundId)
        if (view.sort !== 'SCORE') params.set('sort', view.sort)
        if (view.signal !== 'ALL') params.set('signal', view.signal)
        if (decision !== 'all') params.set('decision', decision)
        if (minScoreFilter > 0) params.set('minScore', String(minScoreFilter))
        if (queryText.trim()) params.set('q', queryText.trim())
        if (onlyDoubleRest) params.set('onlyDoubleRest', 'true')
        if (hideRedFlags) params.set('hideRedFlags', 'true')
        const res = await fetch(`${API_BASE}/api/match/candidates?${params}`, { cache: 'no-store' })
        if (!res.ok) throw new Error('拉取全部候选失败')
        const json = await res.json()
        const chunk: CandidateItem[] = Array.isArray(json?.items) ? json.items : []
        collected.push(...chunk)
        if (chunk.length < batchSize) break
      }
      if (!collected.length) {
        showNotice('未读取到可导出的候选岗位。', true)
        return
      }
      const headers = ['分数', '平台', '状态', '公司', '岗位', '薪资', '城市', '福利标签', '风险标签', '匹配亮点', '风险/拦截原因', '命中简历', '岗位链接']
      const rows = collected.map((c) => [
        scoreLabel(c),
        PLATFORM_META[c.platform]?.label || c.platform,
        exportStatus(c, minimum),
        c.companyName,
        c.jobName,
        c.salary || '',
        c.location || '',
        c.benefitTags || '',
        c.redFlagTags || '',
        c.matchedEvidence || '',
        c.riskReason || '',
        c.delivered === 1 ? (c.deliveryTrace?.resumeLabel || '未记录') : (c.resumeLabel || ''),
        candidateLink(c),
      ].map(spreadsheetText))
      exportCsvFile(`GetJob-全部候选-${localDateKey()}.csv`, headers, rows)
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
        const tagText = [c.benefitTags ? `福利:${c.benefitTags}` : '', c.redFlagTags ? `风险:${c.redFlagTags}` : '']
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

  const handleBatchDeliver = async () => {
    if (!canConfirm || !reviewing) return
    setReviewing(null)
    setDelivering(true)
    const reply = await postTask(`${API_BASE}/api/match/deliver-selected`, '定向操作', deliveryRequest(reviewing))
    if (reply.kind !== 'rejected' || reply.code === 409) setSelectedDrafts(new Map())
    setUncertain(reply.kind === 'unknown')
    showNotice(reply.text, reply.kind !== 'accepted')
    setDelivering(false)
    void loadAll()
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
        void loadAll()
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

  const acceptSavedDraft = (updated: CandidateItem) => {
    draftRevision.current++
    setCandidates(prev => prev.map(item => item.id === updated.id ? { ...item, ...updated } : item))
    setSelectedDrafts(prev => prev.has(updated.id) ? new Map(prev).set(updated.id, updated) : prev)
    clearEdit(updated.id)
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
        if (res.status === 409) void loadAll()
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
        if (res.status === 409) void loadAll()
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

  const handleClearPool = async () => {
    if (cannotClear) return
    const scope = platform === 'all' ? '全部平台' : PLATFORM_META[platform].label
    if (!window.confirm(`清空${scope}的全部候选及操作快照？此操作不限于本页或筛选结果，不能撤销。已转入求职进度的记录不受影响。`)) return
    try {
      const res = await fetch(`${API_BASE}/api/match/candidates?platform=${platform}`, { method: 'DELETE' })
      if (res.ok) {
        setSelectedDrafts(new Map())
        showNotice(`已清空${platform === 'all' ? '全部平台' : PLATFORM_META[platform]?.label}候选记录。`)
        void loadAll()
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
      {reviewing && <DeliveryReviewDialog items={reviewing} disabled={!canConfirm}
        onCancel={() => setReviewing(null)} onConfirm={() => void handleBatchDeliver()} />}
      {/* 顶部标题与一键全平台队列操作 */}
      <PageHeader title="候选岗位" icon={<Layers />} workspaceSection="个人求职 / 候选总池与漏斗"
        subtitle={<span id="queue-scope">{scopeLabel}自动投递会重新找岗，不按下方筛选或勾选执行。只投所选岗位请用「定向投递」。</span>}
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
          <Button
            type="button"
            aria-describedby="queue-scope"
            disabled={sending || !!autoBlock}
            onClick={() => void handleRunAll('deliver')}
          >
            <Play className="mr-1.5 h-4 w-4" />
            启动自动投递
          </Button>
          {executing && (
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
            <span>今日额度已用 {schedStatus?.todayDeliveredCount ?? '—'}/{schedStatus?.dailyLimit ?? '—'}</span>
          </div>
          <div className="flex items-center gap-2">
            {riskStatus.activeAlert && (
              <Button type="button" size="sm" variant="destructive" disabled={ackBusy} onClick={() => void handleAckAlert()}>
                {ackBusy ? '处理中…' : '我已手动处理验证，解除暂停'}
              </Button>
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
                disabled={savingPolicy || queueBusy || !!bossBusy || !!schedStatus?.running}
                onChange={e => void updateSettings({ previewReserve: Number(e.target.value) })}>
                {Array.from({ length: Math.min(999, profile.maxCardClicksPerHour) + 1 }, (_, value) =>
                  <option key={value} value={value}>{value ? `${value} 次` : '不预留'}</option>)}
              </select>
              {bossBlock(riskStatus, true, profile.previewReserve) && <span>{bossBlock(riskStatus, true, profile.previewReserve)}</span>}
            </label>
          )}
          {platform === 'all' && bossBlock(riskStatus) && <p className="w-full">全平台任务仍按各平台条件检查，BOSS 暂不能投递。仅沟通额度用完时仍可抓岗预览。</p>}
          {bossStatus?.lastRun && <div className="w-full text-foreground"><BossLastRun report={bossStatus.lastRun} /></div>}
        </div>
      )}
      {!riskStatus && !loading && (platform === 'all' || platform === 'boss') && (
        <div className="space-y-3 rounded-xl border bg-card px-4 py-3">
          <BossCapacity quota={null} />
          <BossLastRun report={bossStatus?.lastRun} />
        </div>
      )}

      {/* 队列运行中实时横幅 */}
      {(schedStatus?.running || bossStatus?.isRunning) && (
        <div className="flex items-center justify-between gap-3 rounded-xl border border-amber-300 bg-amber-50 px-4 py-3 text-sm text-amber-900 dark:border-amber-800 dark:bg-amber-950/40 dark:text-amber-200">
          <div className="flex items-center gap-2 font-medium">
            <Loader2 className="h-4 w-4 animate-spin" />
            <span>队列执行中：{schedStatus?.activeQueueLabel || '正在串行处理已登录平台…'}（每 5 秒自动刷新列表）</span>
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

      {pending && <div role="alert" className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-rose-300 bg-rose-50 px-4 py-3 text-sm text-rose-900 dark:border-rose-800 dark:bg-rose-950/40 dark:text-rose-200">
        <div className="space-y-1">
          <strong>结果待核实 · {PLATFORM_META[pending.platform].label} · {pending.startedAt.replace('T', ' ')}</strong>
          <p>已保留 {pending.candidateIds.length} 个岗位的额度。请对照原平台的沟通或申请记录，系统不会自动重试。</p>
          <div className="flex flex-wrap gap-3">{pending.candidateIds.map(id =>
            <a key={id} className="underline underline-offset-2" href={`/candidates?candidateId=${id}`} target="_blank" rel="noopener noreferrer">核对岗位 #{id}</a>)}</div>
        </div>
        <Button type="button" size="sm" variant="outline" disabled={sending || uncertain} onClick={() => void acknowledge()}>我已逐项核实，解除暂停</Button>
      </div>}
      {!loading && !pending && !uncertain && !schedStatus?.running && !bossBusy && sharedBlock &&
        <p role="status" className="text-sm text-amber-800 dark:text-amber-300">投递暂停：{sharedBlock}</p>}
      {uncertain && <p role="alert" className="text-sm text-rose-700 dark:text-rose-300">上次请求结果不明。已暂停重复操作，请刷新并核实候选岗位与原平台记录。</p>}
      {bossBusy && <p role="status" className="text-sm text-primary">BOSS 任务进行中 · 每 5 秒刷新候选岗位和余量</p>}
      {schedStatus?.lastSummary && !schedStatus?.running && <p className="text-xs text-muted-foreground [overflow-wrap:anywhere]">{schedStatus?.lastSummary}</p>}
      <details className="group rounded-xl border bg-card">
        <summary className="cursor-pointer px-4 py-3 text-sm font-medium">
          筛选策略与漏斗分析 <span className="ml-2 text-xs font-normal text-muted-foreground">
            门槛 {minimum ?? '—'} 分 · 达标待投 {totals?.matchPending ?? '—'} · 已操作 {totals?.delivered ?? '—'}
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
              今日全渠道统一投递额度
            </div>
            <div className="mt-1 text-lg font-bold">
              {schedStatus?.todayDeliveredCount ?? '—'} <span className="text-xs font-normal text-muted-foreground">/ {schedStatus?.dailyLimit ?? '—'} 条</span>
            </div>
          </div>
        </CardContent>
      </Card>

      {/* 拦截漏斗 KPI 卡片 */}
      <div className="grid grid-cols-2 gap-3 sm:grid-cols-4 lg:grid-cols-8">
        {[
          { label: '累计扫描', value: totals?.total ?? 0, tone: 'text-foreground' },
          { label: '外包拦截', value: totals?.skipOutsourcing ?? 0, tone: 'text-rose-600' },
          { label: '黑名单拦截', value: totals?.skipBlacklist ?? 0, tone: 'text-slate-600' },
          { label: '跨平台去重', value: totals?.skipDuplicate ?? 0, tone: 'text-sky-600' },
          { label: 'AI 未达标', value: totals?.skipAi ?? 0, tone: 'text-amber-600' },
          { label: '达标待投', value: totals?.matchPending ?? 0, tone: 'text-teal-600' },
          { label: '未评分待核实', value: totals?.unscored ?? 0, tone: 'text-amber-600' },
          { label: '已有操作', value: totals?.delivered ?? 0, tone: 'text-emerald-600' },
        ].map((kpi) => (
          <Card key={kpi.label}>
            <CardContent className="p-3.5">
              <div className="text-[11px] text-muted-foreground">{kpi.label}</div>
              <div className={`mt-1 text-xl font-bold ${kpi.tone}`}>{kpi.value}</div>
            </CardContent>
          </Card>
        ))}
      </div>

      {/* 平台对比 & 关键词命中率排行（可折叠） */}
      <Card>
        <CardHeader className="py-3.5">
          <div className="flex items-center justify-between">
            <div>
              <CardTitle className="flex items-center gap-2 text-sm">
                <BarChart3 className="h-4 w-4 text-primary" />
                平台对比与关键词命中率（达标均分 {totals?.matched ? `${totals.avgMatchScore} 分` : '—'} · 综合命中率 {totals?.scoreCount ? `${totals.hitRate}%` : '—'}）
              </CardTitle>
              <CardDescription className="text-xs">命中率按已评分岗位计算；评分失败、资料不足和规则拦截不计入分母。操作记录不等同于已收件。</CardDescription>
            </div>
            <Button type="button" variant="ghost" size="sm" aria-label="展开或收起平台对比" aria-expanded={showFunnelTables} onClick={() => setShowFunnelTables((v) => !v)}>
              {showFunnelTables ? <ChevronUp className="h-4 w-4" /> : <ChevronDown className="h-4 w-4" />}
            </Button>
          </div>
        </CardHeader>
        {showFunnelTables && (
          <CardContent className="grid gap-4 pt-0 lg:grid-cols-2">
            <div className="overflow-x-auto rounded-lg border">
              <table className="w-full text-left text-xs">
                <thead className="bg-muted/50 text-muted-foreground">
                  <tr>
                    <th className="px-3 py-2">平台</th>
                    <th className="px-3 py-2">扫描</th>
                    <th className="px-3 py-2">待投</th>
                    <th className="px-3 py-2">已操作</th>
                    <th className="px-3 py-2">拦截</th>
                    <th className="px-3 py-2">命中率</th>
                  </tr>
                </thead>
                <tbody className="divide-y">
                  {(analytics?.byPlatform || []).map((row) => (
                    <tr key={row.platform}>
                      <td className="px-3 py-2 font-medium">{row.label}</td>
                      <td className="px-3 py-2">{row.total}</td>
                      <td className="px-3 py-2 text-teal-600 font-medium">{row.pending}</td>
                      <td className="px-3 py-2 text-emerald-600 font-medium">{row.delivered}</td>
                      <td className="px-3 py-2 text-muted-foreground">{row.intercepted}</td>
                      <td className="px-3 py-2">
                        <div className="flex items-center gap-2">
                          <div className="h-1.5 w-16 overflow-hidden rounded-full bg-muted">
                            <div className="h-full bg-primary" style={{ width: `${Math.min(100, row.hitRate)}%` }} />
                          </div>
                          <span>{row.scoreCount ? `${row.hitRate}%` : '—'}</span>
                        </div>
                      </td>
                    </tr>
                  ))}
                </tbody>
              </table>
            </div>

            <div className="max-h-52 overflow-auto rounded-lg border">
              <table className="w-full text-left text-xs">
                <thead className="sticky top-0 bg-muted/80 text-muted-foreground backdrop-blur">
                  <tr>
                    <th className="px-3 py-2">搜索关键词</th>
                    <th className="px-3 py-2">扫描</th>
                    <th className="px-3 py-2">达标</th>
                    <th className="px-3 py-2">均分</th>
                    <th className="px-3 py-2">命中率</th>
                  </tr>
                </thead>
                <tbody className="divide-y">
                  {(analytics?.byKeyword || []).length === 0 ? (
                    <tr>
                      <td colSpan={5} className="px-3 py-6 text-center text-muted-foreground">
                        当前范围暂无关键词统计。可使用上方「{scanLabel}」查看匹配结果，不会发送消息。
                      </td>
                    </tr>
                  ) : (
                    (analytics?.byKeyword || []).map((kw) => (
                      <tr key={kw.keyword}>
                        <td className="px-3 py-2 font-medium">{kw.keyword}</td>
                        <td className="px-3 py-2">{kw.total}</td>
                        <td className="px-3 py-2 text-teal-600 font-medium">{kw.matched}</td>
                        <td className="px-3 py-2">{kw.scoreCount ? kw.avgScore : '—'}</td>
                        <td className="px-3 py-2">{kw.scoreCount ? `${kw.hitRate}%` : '—'}</td>
                      </tr>
                    ))
                  )}
                </tbody>
              </table>
            </div>
          </CardContent>
        )}
      </Card>

        </div>
      </details>
      {/* 筛选 + 批量定向投递栏 */}
      <div className="flex flex-wrap justify-between gap-2 text-sm">
        <a href="/candidates?blind=1" target="_blank" rel="noopener noreferrer" className="font-medium text-primary hover:underline">先盲标，再对照 Jev ↗</a>
        <Link href="/#verify" prefetch={false} className="text-primary hover:underline">回到今天 · 核实操作结果</Link>
      </div>
      <ObservationRadar summary={round} view={view} change={next => { changePage(); setView(next) }} />
      {target && <div className="flex flex-wrap items-center gap-3 rounded-xl border bg-card p-3 text-sm">
        正在核对候选 #{target} · 先核对岗位，再转入进度记录实际结果。
        <Link href="/#verify" prefetch={false} className="text-primary">回到今天核实</Link>
        <Button size="sm" variant="outline" onClick={() => { changePage(); setTarget(''); window.history.replaceState(null, '', '/candidates') }}>查看全部候选</Button>
      </div>}
      <Card>
        <CardContent className="space-y-3 pt-4">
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
              <span className="mx-1 text-border">|</span>
              {([
                { key: 'all', label: '全部状态' },
                { key: 'PENDING', label: '达标待投' },
                { key: 'DELIVERED', label: '已有操作' },
                { key: 'UNSCORED', label: '未评分待核实' },
                { key: 'INTERCEPTED', label: '已拦截' },
                ...((platform === 'all' || platform === 'boss') ? [{ key: 'SKIP_CLOSED', label: '岗位已关闭' }] : []),
              ] as Array<{ key: DecisionFilter; label: string }>).map((d) => (
                <button
                  key={d.key}
                  type="button"
                  aria-pressed={d.key === decision}
                  onClick={() => { if (d.key !== decision) { changePage(); setDecision(d.key); if (d.key === 'UNSCORED' || d.key === 'SKIP_CLOSED') setMinScoreFilter(0) } }}
                  className={`rounded-md border px-2.5 py-1 transition ${
                    decision === d.key
                      ? 'border-primary bg-primary/10 font-semibold text-primary'
                      : 'border-border text-muted-foreground hover:text-foreground'
                  }`}
                >
                  {d.label}
                </button>
              ))}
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
              <select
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
              </select>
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

          <div className="flex flex-wrap items-center justify-between gap-2 border-t pt-3">
            <div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
              <span>共 <strong>{total}</strong> 条 · 本页 {visibleCandidates.length} 条 · 可选 {deliverableItems.length} 条 · 已选 {selectedDrafts.size} 条</span>
              <span className="hidden items-center gap-1 rounded-full border border-border/70 bg-muted/40 px-2 py-0.5 text-[11px] lg:inline-flex" title="焦点不在输入框时可用键盘极速审岗">
                <Keyboard className="size-3 text-primary" aria-hidden />
                J/K 切岗 · E 企业风险 · Y 勾选 · B 诊断
              </span>
            </div>
            <div className="flex items-center gap-2 text-xs">
              <Button type="button" size="sm" variant="outline" disabled={page <= 1 || loading} onClick={() => changePage(page - 1)}>上一页</Button>
              <span aria-live="polite">第 {page} / {pageCount} 页</span>
              <Button type="button" size="sm" variant="outline" disabled={page >= pageCount || loading} onClick={() => changePage(page + 1)}>下一页</Button>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <Button type="button" size="sm" variant="outline" disabled={delivering || loading || savingPolicy || incomplete || !deliverableItems.length} onClick={selectAllPendingMatched}>
                全选本页达标待投 (≥{minimum ?? '—'}分)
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
                跨平台批量定向投递 ({selectedDrafts.size})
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
              <Button type="button" size="sm" variant="ghost" disabled={cannotClear} onClick={() => void handleClearPool()}>
                <Trash2 className="mr-1 h-3.5 w-3.5" />
                清空当前池
              </Button>
            </div>
          </div>
          {!loading && minimum === null && <p role="status" className="text-xs">未能核实当前门槛，定向操作已暂停，请刷新。</p>}
          {!loading && incomplete && <p role="status" className="text-xs text-amber-800 dark:text-amber-300">
            所选岗位已移除、未达当前门槛或材料不可用。本批未启动，请取消勾选后重新核对。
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
          <Button type="button" variant="outline" size="sm" onClick={() => void loadAll()}>重新加载</Button>
          {view.roundId && <Button type="button" variant="outline" size="sm"
            onClick={() => { changePage(); setView({ ...view, roundId: '' }); setNotice(null) }}>查看最近一轮</Button>}
        </div>
      ) : loading && !visibleCandidates.length ? (
        <p role="status" className="py-6 text-center text-sm text-muted-foreground">正在筛选岗位…</p>
      ) : visibleCandidates.length === 0 ? (
        <Card>
          <CardContent className="py-12 text-center text-sm text-muted-foreground">
              没有符合当前条件的岗位。可调整状态、城市、分数或福利筛选后再试。
          </CardContent>
        </Card>
      ) : (
        <div className="space-y-3">
          {(() => {
            const renderCard = (item: CandidateItem, index: number) => {
            const pMeta = PLATFORM_META[item.platform] || { label: item.platform, cls: 'bg-muted text-foreground' }
            const dMeta = DECISION_META[item.decision] || { label: unscoredLabels[item.decision] || item.decision, cls: 'bg-muted text-muted-foreground' }
            const canSelect = canReviewCandidate(item, minimum)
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
            const bTags = splitTags(item.benefitTags)
            const rTags = splitTags(item.redFlagTags)
            const brief = item.companyBrief
            const stanceTag = companyStanceLabel(brief?.stance)
            const riskBadgeCls = brief?.riskLevel === 'HIGH'
              ? 'border-rose-300 bg-rose-100 text-rose-800 dark:border-rose-700/60 dark:bg-rose-950/70 dark:text-rose-200'
              : brief?.riskLevel === 'MEDIUM'
                ? 'border-amber-300 bg-amber-100 text-amber-900 dark:border-amber-700/60 dark:bg-amber-950/70 dark:text-amber-200'
                : 'border-emerald-300 bg-emerald-100 text-emerald-800 dark:border-emerald-700/60 dark:bg-emerald-950/70 dark:text-emerald-200'
            const riskLabelText = brief?.riskLevel === 'HIGH' ? '高风险' : brief?.riskLevel === 'MEDIUM' ? '需核实' : '低风险'

            return (
              <Card
                key={item.id}
                id={`candidate-card-${item.id}`}
                className={checked ? 'border-primary ring-1 ring-primary/30' : isKeyboardActive ? 'border-primary/70 ring-2 ring-primary/25' : ''}
              >
                <CardContent className="p-4 text-xs">
                  <div className="flex flex-wrap items-start justify-between gap-3">
                    <div className="flex min-w-0 items-start gap-3">
                      {canSelect && (
                        <input
                          type="checkbox"
                          aria-label={`选择 ${item.companyName} · ${item.jobName}`}
                          disabled={delivering || loading || savingPolicy}
                          checked={checked}
                          onChange={() => setSelectedDrafts(prev => {
                            const next = new Map(prev)
                            if (next.has(item.id)) next.delete(item.id)
                            else next.set(item.id, item)
                            return next
                          })}
                          className="mt-1 h-4 w-4 cursor-pointer accent-primary"
                        />
                      )}
                      <div className="min-w-0 space-y-1.5 [overflow-wrap:anywhere]">
                        <div className="flex flex-wrap items-center gap-1.5">
                          <span className={`rounded px-1.5 py-0.5 text-[11px] font-bold ${canSelect ? 'bg-primary text-primary-foreground' : 'bg-muted text-muted-foreground'}`}>
                            {scoreLabel(item)}
                          </span>
                          <span className={`rounded px-1.5 py-0.5 text-[11px] font-medium ${pMeta.cls}`}>
                            {pMeta.label}
                          </span>
                          <span className={`rounded px-1.5 py-0.5 text-[11px] font-medium ${issue ? 'bg-muted text-muted-foreground' : dMeta.cls}`}>
                            {issue || dMeta.label}
                          </span>
                          {brief && (
                            <button
                              type="button"
                              onClick={() => setDossierTarget({ companyName: item.companyName, candidateId: item.id })}
                              className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[10px] font-semibold transition hover:opacity-85 ${riskBadgeCls}`}
                              title="点击展开站内企业档案与五维风险测评"
                            >
                              企业{riskLabelText} {brief.riskScore}
                            </button>
                          )}
                          {stanceTag && (
                            <span className="rounded-full border border-primary/25 bg-primary/10 px-2 py-0.5 text-[10px] font-semibold text-primary">
                              {stanceTag}
                            </span>
                          )}
                          {item.resumeLabel && (
                            <span className="rounded bg-primary/10 px-1.5 py-0.5 text-[11px] text-primary">
                              命中简历：{item.resumeLabel}
                            </span>
                          )}
                          {item.delivered === 1 && (
                            <span className="rounded bg-muted px-1.5 py-0.5 text-[11px] font-medium">
                              {actionLabel(item)}
                            </span>
                          )}
                          {bTags.map((tag) => (
                            <span key={`b-${tag}`} className="rounded bg-emerald-100 px-1.5 py-0.5 text-[10px] font-medium text-emerald-800 dark:bg-emerald-950/60 dark:text-emerald-300">
                              {tag}
                            </span>
                          ))}
                          {rTags.map((tag) => (
                            <span key={`r-${tag}`} className="rounded bg-rose-100 px-1.5 py-0.5 text-[10px] font-medium text-rose-800 dark:bg-rose-950/60 dark:text-rose-300">
                              风险:{tag}
                            </span>
                          ))}
                        </div>
                        <div className="flex flex-wrap items-baseline gap-2">
                          <h2 className="text-base font-semibold text-foreground">{item.jobName}</h2>
                          {item.salary && <span className="text-base font-semibold text-primary">{item.salary}</span>}
                          <span className="text-muted-foreground">
                            {item.companyName}
                            {item.location ? ` · ${item.location}` : ''}
                            {brief && (brief.industry || brief.scale || brief.financingStage)
                              ? ` · ${[brief.industry, brief.scale, brief.financingStage].filter(Boolean).join(' / ')}`
                              : ''}
                            {brief?.insuredCount ? ` · 参保 ${brief.insuredCount}` : ''}
                            {item.keyword ? ` · 搜索词：${item.keyword}` : ''}
                          </span>
                        </div>
                        <ObservationDetail item={item} />
                        <BossSignals item={item} />
                        {item.deliveryReview?.blockedReason && !isClosedCandidate(item) &&
                          <p className="text-xs text-amber-800 dark:text-amber-300">暂停定向操作：{item.deliveryReview.blockedReason}</p>}
                        <details className="max-w-2xl text-muted-foreground">
                          <summary className="cursor-pointer text-primary">
                            {jdLabel(item)}{item.jdSource !== 'DETAIL' && ' · 建议核实原文'}
                          </summary>
                          <p className="mt-2 max-h-48 overflow-y-auto whitespace-pre-wrap break-words">{item.jdSummary || '可在求职进度中补充职位描述。'}</p>
                          {item.deliveryTrace && <p className="mt-2">{actionLabel(item)} · 匹配简历：{item.deliveryTrace.resumeLabel || '未记录'}</p>}
                        </details>
                        {item.matchedEvidence && (
                          <p className="text-emerald-700 dark:text-emerald-400">
                            <strong>匹配亮点：</strong>{item.matchedEvidence}
                          </p>
                        )}
                        {item.riskReason && item.riskReason !== '无' && (
                          <p className="text-rose-600 dark:text-rose-400">
                            <strong>风险/拦截原因：</strong>{item.riskReason}
                          </p>
                        )}
                      </div>
                    </div>

                    <div className="flex max-w-full flex-wrap items-center gap-1.5">
                      {item.companyName?.trim() && (
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          onClick={() => setDossierTarget({ companyName: item.companyName, candidateId: item.id })}
                          title="在当前页直接查看企业画像、五维风险测评、工商档案与避坑备注"
                        >
                          <Building2 className="mr-1 h-3.5 w-3.5 text-primary" />
                          企业档案与风险
                        </Button>
                      )}
                      <Button
                        type="button"
                        size="sm"
                        variant="outline"
                        onClick={() => handleAddToPipeline(item)}
                        disabled={isClosedCandidate(item) && item.delivered !== 1}
                        title="一键写入本地求职进度看板"
                      >
                        <BookmarkPlus className="mr-1 h-3.5 w-3.5 text-teal-600" />
                        转入进度
                      </Button>
                      {handoff?.candidateId === item.id && (
                        <a href={`/${workspaceJobHash(handoff.jobId)}`} className="px-2 font-medium text-primary underline underline-offset-4">
                          查看进度
                        </a>
                      )}

                      <Link
                        href={`/assistant?candidateId=${item.id}`}
                        prefetch={false}
                        className="inline-flex h-8 items-center gap-1 rounded-md border px-2.5 text-xs font-medium text-foreground hover:bg-muted"
                        title="带入该岗位至 AI 改简历 / 模拟面试"
                      >
                        <Sparkles className="h-3.5 w-3.5 text-orange-500" />
                        改简历/面试
                      </Link>

                      <Button
                        type="button"
                        size="sm"
                        variant="outline"
                        disabled={insightBusyId !== null || savingGreetingId !== null}
                        aria-expanded={expanded}
                        onClick={() => setExpandedId(expanded ? null : item.id)}
                      >
                        {insightBusyId === item.id ? (
                          <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" />
                        ) : (
                          <Sparkles className="mr-1 h-3.5 w-3.5 text-primary" />
                        )}
                        {expanded ? '收起诊断' : 'AI 诊断与话术'}
                      </Button>

                      {item.delivered === 0 && item.decision !== 'SKIP_BLACKLIST' && (
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          className="border-rose-200 text-rose-600 hover:bg-rose-50 hover:text-rose-700"
                          onClick={() => void handleBlacklistCompany(item.companyName)}
                        >
                          <Ban className="mr-1 h-3.5 w-3.5" />
                          拉黑公司
                        </Button>
                      )}

                      {candidateLink(item) && (
                        <a
                          href={candidateLink(item)}
                          target="_blank"
                          rel="noreferrer"
                          className="inline-flex h-8 items-center gap-1 rounded-md border px-2.5 text-xs text-primary hover:bg-primary/5"
                        >
                          原JD <ExternalLink className="h-3 w-3" />
                        </a>
                      )}
                    </div>
                  </div>

                  {minimum !== null && <JevReview key={`${item.id}:${item.updatedAt ?? ''}`} item={item} threshold={minimum} />}
                  {/* 展开的 AI 深度诊断与可编辑定制开场白 */}
                  {expanded && (
                    <div className="mt-3 space-y-3 rounded-lg border bg-muted/30 p-3.5 [overflow-wrap:anywhere]">
                      <div className="flex flex-wrap items-center justify-between gap-2">
                        <span className="font-semibold text-foreground">开场白草稿{item.platform === 'boss' && '（BOSS 定向投递将优先使用）'}</span>
                        <Button
                          type="button"
                          size="sm"
                          variant="ghost"
                          disabled={insightBusyId !== null || savingGreetingId !== null || delivering || conflict}
                          onClick={() => void handleGenerateInsights(item)}
                        >
                          <RefreshCw className={`mr-1 h-3 w-3 ${insightBusyId === item.id ? 'animate-spin' : ''}`} />
                          {insightBusyId === item.id ? '生成中…' : item.missingSkills || item.interviewTips ? '重新生成 AI 诊断' : '生成 AI 诊断'}
                        </Button>
                      </div>
                      <p className="text-muted-foreground">生成诊断会将岗位信息和简历摘要交给所选模型。核对版包含工作、项目和教育经历，不读取姓名、电话、邮箱字段。请自行检查正文中的联系方式。</p>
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
                        placeholder="直接编写开场白，或点击上方按钮生成 AI 诊断…"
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
          onUpdated={() => void loadAll()}
        />
      )}
    </div>
  )
}
